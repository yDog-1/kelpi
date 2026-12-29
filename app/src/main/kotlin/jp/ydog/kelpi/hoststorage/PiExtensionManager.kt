package jp.ydog.kelpi.hoststorage

import android.content.Context
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.ssh.SshExecTransport
import jp.ydog.kelpi.pi.PiCompatibility
import jp.ydog.kelpi.pi.PiOperation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.util.UUID

/** Create only after explicit approval of this saved account, pin and exact Pi directory. */
internal data class PiManagementPermission(
    val profileId: UUID,
    val host: String,
    val port: Int,
    val username: String,
    val fingerprint: String,
    val extensionDirectory: String,
) {
    internal fun matches(profile: HostProfile): Boolean =
        host == profile.host && port == profile.port && username == profile.username && fingerprint == profile.pinFingerprint()

    internal fun hasValidDirectory(): Boolean =
        extensionDirectory.length in 2..1024 && extensionDirectory.startsWith('/') &&
            extensionDirectory.drop(1).split('/').all { part ->
                part.isNotEmpty() && part != "." && part != ".." && part.none(Char::isISOControl)
            }
}

/** One explicit attempt. Does not start Pi, trigger reload, retry, or drive any live channel. */
internal class PiExtensionManager(
    private val readAsset: (String) -> String?,
    private val open: suspend (PiManagementPermission, List<String>) -> ByteStreamTransport,
    private val exitOk: suspend (ByteStreamTransport) -> Boolean = { (it as SshExecTransport).awaitExit() == 0 },
) {
    constructor(context: Context, ssh: SavedHostSsh) : this(
        { name ->
            try {
                context.assets
                    .open(name)
                    .bufferedReader()
                    .use { it.readText() }
            } catch (_: java.io.FileNotFoundException) {
                null
            }
        },
        ssh::openForPiManagement,
    )

    enum class Result {
        NotAuthorized,
        NoReleaseAsset,
        Missing,
        Compatible,
        Insufficient,
        ReloadRequired,
        External,
        Unknown,
        Conflict,
        Failed,
        Unconfirmed,
    }

    /** [live] must refer to this host and operation; a discovery or transport failure is Unknown, not a missing capability. */
    suspend fun reconcile(
        permission: PiManagementPermission?,
        operation: PiOperation,
        live: PiCompatibility,
    ): Result =
        withContext(Dispatchers.IO) {
            if (permission == null) return@withContext Result.NotAuthorized
            if (!permission.hasValidDirectory()) return@withContext Result.Unknown
            var started = false
            try {
                val metadata = readAsset("pi-release.json") ?: return@withContext Result.NoReleaseAsset
                val request = request(metadata, permission.extensionDirectory, operation, live) ?: return@withContext Result.Unknown
                val script = readAsset("pi-management.py") ?: return@withContext Result.Unknown
                withTimeoutOrNull(45_000) {
                    // The command contains only bundled code; all per-call values travel on stdin.
                    val transport = open(permission, listOf("python3", "-I", "-c", script))
                    try {
                        started = true
                        var offset = 0
                        while (offset < request.size) {
                            val count = transport.write(request, offset, request.size - offset)
                            check(count in 1..(request.size - offset))
                            offset += count
                        }
                        val response = ByteArrayOutputStream()
                        val buffer = ByteArray(64)
                        while (true) {
                            val count = transport.read(buffer, 0, buffer.size)
                            if (count == -1) break
                            check(count in 1..buffer.size && response.size() + count <= buffer.size)
                            response.write(buffer, 0, count)
                        }
                        check(exitOk(transport))
                        when (response.toString("UTF-8")) {
                            "compatible\n" -> if (live == PiCompatibility.Supported) Result.Compatible else Result.ReloadRequired
                            "installed\n" -> Result.ReloadRequired
                            "missing\n" -> Result.Missing
                            "insufficient\n" -> Result.Insufficient
                            "external\n" -> Result.External
                            "unknown\n" -> Result.Unknown
                            "conflict\n" -> Result.Conflict
                            "failed\n" -> Result.Failed
                            else -> Result.Unconfirmed
                        }
                    } finally {
                        transport.close()
                    }
                } ?: if (started) Result.Unconfirmed else Result.Failed
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: PiManagementNotAuthorized) {
                Result.NotAuthorized
            } catch (_: Exception) {
                if (started) Result.Unconfirmed else Result.Failed
            }
        }
}

internal class PiManagementNotAuthorized : Exception()

private val tag = "v(?:0|[1-9][0-9]{0,8})(?:\\.(?:0|[1-9][0-9]{0,8})){2}"
private val releaseUrl = Regex("https://github\\.com/yDog-1/kelpi/releases/download/($tag)/kelpi-bridge-\\1\\.ts")
private val releaseDigest = Regex("[a-f0-9]{64}")

private fun request(
    encoded: String,
    path: String,
    operation: PiOperation,
    live: PiCompatibility,
): ByteArray? {
    val asset = runCatching { Json.parseToJsonElement(encoded) as? JsonObject }.getOrNull() ?: return null
    if (asset.keys != setOf("url", "sha256", "capabilities")) return null
    val url = (asset["url"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
    val digest = (asset["sha256"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
    val schemas = asset["capabilities"] as? JsonObject ?: return null
    if (!releaseUrl.matches(url) || !releaseDigest.matches(digest) || schemas.isEmpty() ||
        schemas.any { (key, schema) -> key.isBlank() || schema !is JsonPrimitive || !schema.isString || schema.content.isBlank() }
    ) {
        return null
    }
    val required = setOf(PiOperation.Identity, PiOperation.Prompt, PiOperation.Status, operation)
    return (
        buildJsonObject {
            put("directory", path)
            put("url", url)
            put("sha256", digest)
            put("capabilities", schemas)
            put("required", buildJsonObject { required.forEach { put(it.wireName, it.schema) } })
            put("write", live == PiCompatibility.MissingOrIncompatible)
        }.toString() + "\n"
    ).encodeToByteArray().takeIf { it.size <= 8192 }
}
