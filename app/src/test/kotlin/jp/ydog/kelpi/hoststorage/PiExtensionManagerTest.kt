package jp.ydog.kelpi.hoststorage

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.kelpi.hoststorage.PiExtensionManager.Result
import jp.ydog.kelpi.pi.PiCompatibility
import jp.ydog.kelpi.pi.PiOperation
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.UUID

class PiExtensionManagerTest {
    private val permission = PiManagementPermission(UUID.randomUUID(), "host", 22, "user", "pin", "/home/user/Pi's extensions")
    private val asset =
        """
        {"url":"https://github.com/yDog-1/kelpi/releases/download/v0.4.1/kelpi-bridge-v0.4.1.ts",
         "sha256":"${"a".repeat(64)}","capabilities":{"history-v1":"branch-page-v1"}}
        """.trimIndent()

    @Test
    fun `no approval invalid directory or unavailable release never opens SSH`() =
        runBlocking {
            val manager = PiExtensionManager({ null }, { _, _ -> error("unexpected SSH open") })
            val missing = PiCompatibility.MissingOrIncompatible
            assertEquals(Result.NotAuthorized, manager.reconcile(null, PiOperation.History, missing))
            assertEquals(
                Result.Unknown,
                manager.reconcile(permission.copy(extensionDirectory = "/home/user/../other"), PiOperation.History, missing),
            )
            assertEquals(Result.NoReleaseAsset, manager.reconcile(permission, PiOperation.History, missing))
            val unpinned = PiExtensionManager({ asset.replace("download/v0.4.1", "download/v0.5.0") }, { _, _ -> error("unfixed asset") })
            assertEquals(Result.Unknown, unpinned.reconcile(permission, PiOperation.History, missing))
        }

    @Test
    fun `fixed command scoped to approval and unknown runtime only inspects disk`() =
        runBlocking {
            val stream = Response("compatible\n")
            val manager = manager(stream)
            assertEquals(Result.ReloadRequired, manager.reconcile(permission, PiOperation.History, PiCompatibility.Unknown))
            val request = Json.parseToJsonElement(stream.input.toString("UTF-8")).jsonObject
            assertEquals(JsonPrimitive(permission.extensionDirectory), request["directory"])
            assertEquals(JsonPrimitive(false), request["write"])
            assertEquals(JsonPrimitive("branch-page-v1"), request["required"]?.jsonObject?.get("history-v1"))
            assertTrue(stream.closed)
        }

    @Test
    fun `only confirmed deficiency allows a write and lost result is not retried`() =
        runBlocking {
            val stream = Response("")
            var opens = 0
            val manager =
                PiExtensionManager({ if (it == "pi-release.json") asset else "fixed" }, { _, _ ->
                    opens++
                    stream
                }, { false })
            assertEquals(Result.Unconfirmed, manager.reconcile(permission, PiOperation.History, PiCompatibility.MissingOrIncompatible))
            val request = Json.parseToJsonElement(stream.input.toString("UTF-8")).jsonObject
            assertEquals(JsonPrimitive(true), request["write"])
            assertEquals(1, opens)
            assertTrue(stream.closed)
        }

    private fun manager(stream: Response) =
        PiExtensionManager({ if (it == "pi-release.json") asset else "fixed script" }, { target, argv ->
            assertEquals(permission, target)
            assertEquals(listOf("python3", "-I", "-c", "fixed script"), argv)
            stream
        }, { true })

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
