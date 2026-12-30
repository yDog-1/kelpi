package jp.ydog.kelpi.hoststorage

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import jp.ydog.herdr.kt.transport.ssh.SshHostKeyVerification
import jp.ydog.herdr.kt.transport.ssh.UnknownHostKeyPolicy
import jp.ydog.kelpi.hoststorage.PiExtensionManager.Result
import jp.ydog.kelpi.pi.PiOperation
import jp.ydog.kelpi.session.LiveSession
import jp.ydog.kelpi.session.PiProcess
import jp.ydog.kelpi.session.PiSessionId
import jp.ydog.kelpi.session.TerminalId
import jp.ydog.kelpi.session.TerminalTarget
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.nio.ByteBuffer
import java.util.UUID
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class PiExtensionManagerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val a = Endpoint("a", 22, "alice", "a-session", 1)
    private val b = Endpoint("b", 2222, "bob", "b-session", 2)
    private val asset =
        """
        {"url":"https://github.com/yDog-1/kelpi/releases/download/v0.4.1/kelpi-bridge-v0.4.1.ts",
         "sha256":"${"a".repeat(64)}","capabilities":{"history-v1":"branch-page-v1"}}
        """.trimIndent()

    @Test
    fun `no approval invalid directory or unavailable release never opens SSH`() =
        runBlocking {
            val manager = PiExtensionManager({ null }, { _, _ -> error("unexpected SSH open") }, { _, _ -> error("unexpected probe") })
            assertEquals(Result.NotAuthorized, manager.reconcile(null, PiOperation.History, a.session))
            assertEquals(Result.NotAuthorized, manager.installFirst(null, PiOperation.History))
            assertEquals(
                Result.Unknown,
                manager.reconcile(a.permission.copy(extensionDirectory = "/home/user/../other"), PiOperation.History, a.session),
            )
            assertEquals(Result.NoReleaseAsset, manager.reconcile(a.permission, PiOperation.History, a.session))
            val unpinned =
                PiExtensionManager({
                    asset.replace("download/v0.4.1", "download/v0.5.0")
                }, { _, _ -> error("unfixed asset") }, { _, _ -> error("unexpected probe") })
            assertEquals(Result.Unknown, unpinned.reconcile(a.permission, PiOperation.History, a.session))
        }

    @Test
    fun `debug can inspect and review cleanup but cannot install without release metadata`() =
        runBlocking {
            val ssh = ssh()
            val manager =
                PiExtensionManager(
                    { if (it == "pi-management.py") "fixed script" else null },
                    ssh::openForPiManagement,
                    ssh::openPiManagementProbe,
                    { true },
                )
            assertEquals(Result.NoReleaseAsset, manager.installFirst(a.permission, PiOperation.History))
            assertEquals(Result.NotAuthorized, manager.reviewCleanup(null))
            assertTrue(a.management.isEmpty())
            a.managementReply = "external\n"
            assertEquals(Result.External, manager.inspect(a.permission, PiOperation.History, a.session))
            assertRequest(a, false)
            assertEquals(Result.External, manager.reviewCleanup(a.permission))
            assertRequest(a, false, action = "review-cleanup")
            a.managementReply = "manual-cleanup\n"
            assertEquals(Result.ManualCleanup, manager.reviewCleanup(a.permission))
            assertTrue(a.management.all { "sha256" !in Json.parseToJsonElement(it.input.toString("UTF-8")).jsonObject })
            assertEquals(1, a.probes.size)
            assertTrue(b.management.isEmpty())
        }

    @Test
    fun `only explicit first install can publish without a bridge probe`() =
        runBlocking {
            val manager = manager(ssh())
            a.managementReply = "missing\n"
            assertEquals(Result.Missing, manager.reconcile(a.permission, PiOperation.History, null))
            assertRequest(a, false)
            a.managementReply = "installed\n"
            assertEquals(Result.ReloadRequired, manager.installFirst(a.permission, PiOperation.History))
            assertRequest(a, false, action = "first-install")
            assertTrue(a.probes.isEmpty())
        }

    @Test
    fun `an unavailable bridge cannot turn inspection into first install or update`() =
        runBlocking {
            val manager = manager(ssh())
            b.probeResponse = "" // No production identity was returned.
            b.managementReply = "external\n"
            assertEquals(Result.External, manager.reconcile(b.permission, PiOperation.History, b.session))
            assertRequest(b, false)
            b.managementReply = "insufficient\n"
            assertEquals(Result.Insufficient, manager.reconcile(b.permission, PiOperation.History, b.session))
            assertRequest(b, false)
            b.managementReply = "conflict\n"
            assertEquals(Result.Conflict, manager.installFirst(b.permission, PiOperation.History))
            assertRequest(b, false, action = "first-install")
        }

    @Test
    fun `fresh discovery checks the selected pinned host session and operation before admitting writes`() =
        runBlocking {
            val ssh = ssh()
            val manager = manager(ssh)
            assertEquals(Result.ReloadRequired, manager.reconcile(a.permission, PiOperation.History, a.session))
            assertRequest(a, true)
            assertEquals(Result.Compatible, manager.reconcile(b.permission, PiOperation.History, b.session))
            assertRequest(b, false)
            // Same terminal and PID as A, but a different Pi session on a separately pinned host.
            assertEquals(Result.ReloadRequired, manager.reconcile(a.permission, PiOperation.History, b.session))
            assertRequest(a, false)
            assertEquals(Result.Compatible, manager.reconcile(a.permission, PiOperation.Activity, a.session))
            assertRequest(a, false, PiOperation.Activity)
            assertEquals(
                Result.NotAuthorized,
                manager.reconcile(a.permission.copy(profileId = b.permission.profileId), PiOperation.History, a.session),
            )
            assertEquals(3, a.management.size)
            assertEquals(1, b.management.size)
            assertTrue((a.probes + b.probes).all { it.closed && it.input.toString("UTF-8") == "{\"op\":\"identity\",\"version\":4}\n" })
        }

    @Test
    fun `a confirmed incompatible schema names only the selected operation for repair`() =
        runBlocking {
            a.probeResponse = a.identity("\"branch-page-old\"")
            val manager = manager(ssh())
            assertEquals(Result.ReloadRequired, manager.reconcile(a.permission, PiOperation.History, a.session))
            assertRequest(a, true)
        }

    @Test
    fun `stale unknown and newly compatible sessions do not reuse earlier write eligibility`() =
        runBlocking {
            val manager = manager(ssh())
            assertEquals(Result.ReloadRequired, manager.reconcile(a.permission, PiOperation.History, a.session))
            assertRequest(a, true)
            val stale = a.session.copy(process = PiProcess(42, "99"))
            assertEquals(Result.ReloadRequired, manager.reconcile(a.permission, PiOperation.History, stale))
            assertRequest(a, false)
            a.probeResponse = "broken response\n"
            assertEquals(Result.ReloadRequired, manager.reconcile(a.permission, PiOperation.History, a.session))
            assertRequest(a, false)
            a.probeResponse = a.identity("\"branch-page-v1\"")
            assertEquals(Result.Compatible, manager.reconcile(a.permission, PiOperation.History, a.session))
            assertRequest(a, false)
        }

    @Test
    fun `lost command result is not retried`() =
        runBlocking {
            a.managementReply = ""
            val manager = manager(ssh(), exitOk = false)
            assertEquals(Result.Unconfirmed, manager.reconcile(a.permission, PiOperation.History, a.session))
            assertRequest(a, true)
            assertEquals(1, a.management.size)
        }

    @Test
    fun `changing the selected session while opening the write channel permits only inspection`() =
        runBlocking {
            var stillSelected = true
            val manager = manager(ssh { stillSelected = false })
            assertEquals(Result.ReloadRequired, manager.reconcile(a.permission, PiOperation.History, a.session) { stillSelected })
            assertRequest(a, false)
        }

    @Test
    fun `proof expires if opening the management channel stalls`() =
        runBlocking {
            val clock = TestTimeSource()
            val ssh = ssh { clock += 6.seconds }
            val manager =
                PiExtensionManager(
                    { if (it == "pi-release.json") asset else "fixed script" },
                    ssh::openForPiManagement,
                    ssh::openPiManagementProbe,
                    { true },
                    clock,
                )
            assertEquals(Result.ReloadRequired, manager.reconcile(a.permission, PiOperation.History, a.session))
            assertRequest(a, false)
        }

    private fun manager(
        ssh: SavedHostSsh,
        exitOk: Boolean = true,
    ) = PiExtensionManager({
        if (it ==
            "pi-release.json"
        ) {
            asset
        } else {
            "fixed script"
        }
    }, ssh::openForPiManagement, ssh::openPiManagementProbe, { exitOk })

    private fun ssh(onManagementOpen: () -> Unit = {}): SavedHostSsh {
        val endpoints = listOf(a, b)
        return SavedHostSsh(
            folder.root.toPath(),
            { id -> endpoints.single { it.permission.profileId == id }.profile },
            HostResolver { listOf(InetAddress.getLoopbackAddress()) },
            connectSocket = { config, _, _, _ ->
                val endpoint = endpoints.single { it.profile.host == config.host }
                endpoint.checkPin(config.port, config.user, config.hostKeys)
                assertEquals("/home/${config.user}/.kelpi-pi/42.sock", config.socketPath)
                Response(endpoint.probeResponse).also { endpoint.probes += it }
            },
            connect = { config, _, _, _ ->
                val endpoint = endpoints.single { it.profile.host == config.host }
                endpoint.checkPin(config.port, config.user, config.hostKeys)
                if (config.remoteCommand.first() == "sh") {
                    assertEquals(listOf("kelpi-verify-pi-socket", "42"), config.remoteCommand.takeLast(2))
                    Response("/home/${config.user}/.kelpi-pi/42.sock\n")
                } else {
                    assertEquals(listOf("python3", "-I", "-c", "fixed script"), config.remoteCommand)
                    onManagementOpen()
                    Response(endpoint.managementReply).also { endpoint.management += it }
                }
            },
        )
    }

    private fun assertRequest(
        endpoint: Endpoint,
        write: Boolean,
        operation: PiOperation = PiOperation.History,
        action: String = if (write) "update" else "inspect",
    ) {
        val stream = endpoint.management.last()
        val request = Json.parseToJsonElement(stream.input.toString("UTF-8")).jsonObject
        assertEquals(JsonPrimitive(endpoint.permission.extensionDirectory), request["directory"])
        assertEquals(JsonPrimitive(operation.wireName), request["operation"])
        assertEquals(JsonPrimitive(operation.schema), request.getValue("required").jsonObject[operation.wireName])
        assertEquals(JsonPrimitive(action), request["action"])
        assertTrue(stream.closed)
    }

    private class Endpoint(
        host: String,
        port: Int,
        user: String,
        sessionId: String,
        keyByte: Byte,
    ) {
        private val pin =
            ByteBuffer
                .allocate(51)
                .putInt(11)
                .put("ssh-ed25519".encodeToByteArray())
                .putInt(32)
                .put(Ed25519PrivateKeyParameters(ByteArray(32) { keyByte }, 0).generatePublicKey().encoded)
                .array()
        val profile = HostProfile(host, port, user, pin, byteArrayOf(1))
        val permission =
            PiManagementPermission(UUID.randomUUID(), host, port, user, profile.pinFingerprint(), "/home/$user/Pi's extensions")
        val session = LiveSession(TerminalTarget(TerminalId("term")), PiProcess(42, "1"), PiSessionId(sessionId), null)
        val management = mutableListOf<Response>()
        val probes = mutableListOf<Response>()
        var managementReply = "compatible\n"
        var probeResponse = identity(if (host == "a") "false" else "\"branch-page-v1\"")

        fun identity(history: String): String =
            """{"kind":"identity","bridge":"kelpi-streamlocal-v1","version":4,"terminal":"term",""" +
                """"identity":{"pid":42,"startTicks":"1","sessionId":"${session.session.value}","leafId":null},""" +
                """"capabilities":{"history-v1":$history,"activity":"pi-activity-v1"}}""" + "\n"

        fun checkPin(
            port: Int,
            user: String,
            keys: SshHostKeyVerification,
        ) {
            assertEquals(profile.port, port)
            assertEquals(profile.username, user)
            assertEquals(UnknownHostKeyPolicy.REJECT, keys.unknownKeyPolicy)
            assertEquals(listOf(SshHostKey.fromBlob(pin)), keys.store.keys(profile.host, port))
        }
    }

    private class Response(
        text: String,
    ) : ByteStreamTransport {
        val input = ByteArrayOutputStream()
        private val bytes = text.encodeToByteArray().inputStream()
        var closed = false

        override suspend fun read(
            destination: ByteArray,
            offset: Int,
            length: Int,
        ): Int = bytes.read(destination, offset, length)

        override suspend fun write(
            source: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            val count = minOf(8, length)
            input.write(source, offset, count)
            return count
        }

        override fun close() {
            closed = true
        }
    }
}
