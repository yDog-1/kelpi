package jp.ydog.kelpi.hoststorage

import android.content.Context
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.ssh.SshExecTransport
import jp.ydog.kelpi.history.HistoryDirection
import jp.ydog.kelpi.pi.PiBridgeHost
import jp.ydog.kelpi.pi.PiCapabilityMetadata
import jp.ydog.kelpi.pi.PiCompatibility
import jp.ydog.kelpi.pi.PiHistoryEvidence
import jp.ydog.kelpi.pi.PiOperation
import jp.ydog.kelpi.pi.discoverPiAttachment
import jp.ydog.kelpi.pi.piCompatibility
import jp.ydog.kelpi.session.LiveSession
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
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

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

    internal fun hasValidDirectory(): Boolean = validPiDirectory(extensionDirectory)
}

private enum class PiManagementAction(
    val wireName: String,
) {
    Inspect("inspect"),
    FirstInstall("first-install"),
    Update("update"),
    ReviewCleanup("review-cleanup"),
}

/** One explicit attempt. Never starts or reloads Pi. */
internal class PiExtensionManager(
    private val readAsset: (String) -> String?,
    private val open: suspend (PiManagementPermission, List<String>) -> ByteStreamTransport,
    private val openProbe: suspend (PiManagementPermission, Int) -> ByteStreamTransport,
    private val exitOk: suspend (ByteStreamTransport) -> Boolean = { (it as SshExecTransport).awaitExit() == 0 },
    private val clock: TimeSource = TimeSource.Monotonic,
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
        ssh::openPiManagementProbe,
    )

    enum class Result {
        NotAuthorized,
        NoReleaseAsset,
        Missing,
        Compatible,
        Insufficient,
        UpdateUnavailable,
        ReloadRequired,
        External,
        Unknown,
        Conflict,
        Failed,
        Unconfirmed,
        ManualCleanup,
    }

    /** [expected] is only a session selector, not evidence. Never accept a caller's compatibility observation. */
    suspend fun reconcile(
        permission: PiManagementPermission?,
        operation: PiOperation,
        expected: LiveSession?,
        stillSelected: () -> Boolean = { true },
    ): Result = manage(permission, operation, expected, requested = null, stillSelected = stillSelected)

    suspend fun inspect(
        permission: PiManagementPermission?,
        operation: PiOperation,
        expected: LiveSession?,
    ): Result = manage(permission, operation, expected, PiManagementAction.Inspect)

    /** Read-only review; it cannot delete files or authorize a later pathname-based deletion. */
    suspend fun reviewCleanup(permission: PiManagementPermission?): Result =
        manage(permission, PiOperation.History, expected = null, PiManagementAction.ReviewCleanup)

    /** Call only after explicit first-install confirmation for this approved account and directory. */
    suspend fun installFirst(
        permission: PiManagementPermission?,
        operation: PiOperation,
    ): Result = manage(permission, operation, expected = null, PiManagementAction.FirstInstall)

    private suspend fun manage(
        permission: PiManagementPermission?,
        operation: PiOperation,
        expected: LiveSession?,
        requested: PiManagementAction?,
        stillSelected: () -> Boolean = { true },
    ): Result =
        withContext(Dispatchers.IO) {
            if (permission == null) return@withContext Result.NotAuthorized
            if (!permission.hasValidDirectory()) return@withContext Result.Unknown
            var started = false
            try {
                val request =
                    if (requested == PiManagementAction.Inspect || requested == PiManagementAction.ReviewCleanup) {
                        request(permission.extensionDirectory, operation)
                    } else {
                        val metadata = readAsset("pi-release.json") ?: return@withContext Result.NoReleaseAsset
                        request(permission.extensionDirectory, operation, metadata) ?: return@withContext Result.Unknown
                    }
                val script = readAsset("pi-management.py") ?: return@withContext Result.Unknown
                // No cached evidence: both channels recheck the exact approved account and pin.
                val live = expected?.let { freshCompatibility(permission, operation, it) } ?: PiCompatibility.Unknown
                val expires = clock.markNow() + 5.seconds
                withTimeoutOrNull(45_000) {
                    // The command contains only bundled code; all per-call values travel on stdin.
                    val transport = open(permission, listOf("python3", "-I", "-c", script))
                    try {
                        val current = if (expires.hasPassedNow() || !stillSelected()) PiCompatibility.Unknown else live
                        val action =
                            requested ?: if (current == PiCompatibility.MissingOrIncompatible) {
                                PiManagementAction.Update
                            } else {
                                PiManagementAction.Inspect
                            }
                        val message = request(action) ?: return@withTimeoutOrNull Result.Unknown
                        started = true
                        var offset = 0
                        while (offset < message.size) {
                            val count = transport.write(message, offset, message.size - offset)
                            check(count in 1..(message.size - offset))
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
                            "compatible\n" -> {
                                if (current == PiCompatibility.Supported) Result.Compatible else Result.ReloadRequired
                            }

                            "installed\n" -> {
                                if (action == PiManagementAction.FirstInstall || action == PiManagementAction.Update) {
                                    Result.ReloadRequired
                                } else {
                                    Result.Unconfirmed
                                }
                            }

                            "manual-cleanup\n" -> {
                                if (action == PiManagementAction.ReviewCleanup) Result.ManualCleanup else Result.Unconfirmed
                            }

                            "missing\n" -> {
                                Result.Missing
                            }

                            "insufficient\n" -> {
                                Result.Insufficient
                            }

                            "update-unavailable\n" -> {
                                Result.UpdateUnavailable
                            }

                            "external\n" -> {
                                Result.External
                            }

                            "unknown\n" -> {
                                Result.Unknown
                            }

                            "conflict\n" -> {
                                Result.Conflict
                            }

                            "failed\n" -> {
                                Result.Failed
                            }

                            else -> {
                                Result.Unconfirmed
                            }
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

    private suspend fun freshCompatibility(
        permission: PiManagementPermission,
        operation: PiOperation,
        expected: LiveSession,
    ): PiCompatibility =
        try {
            withTimeoutOrNull(20_000) {
                val host = PiBridgeHost { pid -> openProbe(permission, pid) }
                val attachment =
                    discoverPiAttachment(expected.terminal, requireProductionIdentity = true, host = host) {
                        host.openSocket(expected.process.pid)
                    }
                if (attachment.session.key != expected.key) return@withTimeoutOrNull PiCompatibility.Unknown
                val history =
                    if (operation == PiOperation.History && attachment.capabilities == PiCapabilityMetadata.Absent) {
                        PiHistoryEvidence.read(host, attachment.session, null, HistoryDirection.Older, attachment).evidence
                    } else {
                        null
                    }
                piCompatibility(operation, attachment, history)
            } ?: PiCompatibility.Unknown
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (denied: PiManagementNotAuthorized) {
            throw denied
        } catch (_: Exception) {
            PiCompatibility.Unknown
        }
}

internal class PiManagementNotAuthorized : Exception()

private val tag = "v(?:0|[1-9][0-9]{0,8})(?:\\.(?:0|[1-9][0-9]{0,8})){2}"
private val releaseUrl = Regex("https://github\\.com/yDog-1/kelpi/releases/download/($tag)/kelpi-bridge-\\1\\.ts")
private val releaseDigest = Regex("[a-f0-9]{64}")

private fun request(
    path: String,
    operation: PiOperation,
): (PiManagementAction) -> ByteArray? = { action -> managementRequest(path, operation, action) }

private fun request(
    path: String,
    operation: PiOperation,
    encoded: String,
): ((PiManagementAction) -> ByteArray?)? {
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
    return { action -> managementRequest(path, operation, action, asset) }
}

private fun managementRequest(
    path: String,
    operation: PiOperation,
    action: PiManagementAction,
    asset: JsonObject = JsonObject(emptyMap()),
): ByteArray? {
    val required = setOf(PiOperation.Identity, PiOperation.Prompt, PiOperation.Status, operation)
    return (
        buildJsonObject {
            asset.forEach { (key, value) -> put(key, value) }
            put("directory", path)
            put("operation", operation.wireName)
            put("required", buildJsonObject { required.forEach { put(it.wireName, it.schema) } })
            put("action", action.wireName)
        }.toString() + "\n"
    ).encodeToByteArray().takeIf { it.size <= 8192 }
}
