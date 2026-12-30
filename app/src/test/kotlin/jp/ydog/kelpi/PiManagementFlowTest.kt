package jp.ydog.kelpi

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.kelpi.history.HistoryDirection
import jp.ydog.kelpi.history.LiveHistoryResult
import jp.ydog.kelpi.hoststorage.HostProfile
import jp.ydog.kelpi.hoststorage.HostProfileStore
import jp.ydog.kelpi.hoststorage.PiExtensionManager
import jp.ydog.kelpi.hoststorage.PiExtensionManager.Result
import jp.ydog.kelpi.hoststorage.PiManagementTarget
import jp.ydog.kelpi.hoststorage.SavedHostOwner
import jp.ydog.kelpi.hoststorage.SavedHostOwner.PiAction
import jp.ydog.kelpi.hoststorage.piManagementTarget
import jp.ydog.kelpi.persistence.DraftOwners
import jp.ydog.kelpi.persistence.InMemoryDraftPersistence
import jp.ydog.kelpi.session.CoreReplies
import jp.ydog.kelpi.session.ForegroundConnection
import jp.ydog.kelpi.session.ForegroundConnection.Command
import jp.ydog.kelpi.session.TerminalId
import jp.ydog.kelpi.session.terminal
import jp.ydog.kelpi.transport.HostTrustFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.UUID
import javax.crypto.KeyGenerator

class PiManagementFlowTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `only authorized app update stages history for a new Pi without touching the old chat`() =
        fixture {
            val old = connect().select(oldPi)
            model.managePi(id, PiAction.Reconcile, old, automatic = true)
            assertTrue(actions.isEmpty())
            enable()
            model.managePi(id, PiAction.Reconcile, old, automatic = true)
            assertEquals(Result.ReloadRequired, settled().resultFor(old))
            assertEquals(listOf("update"), actions.toList())
            assertSame(
                old.connection,
                model.state.value.access
                    ?.live,
            )
            assertFalse(cores.single().closed)
            assertTrue(old.isCurrent())
            assertEquals(LiveHistoryResult.Unsupported, old.history())

            // Only this new fixture process starts with the staged release; the old socket is unchanged.
            val newPi = Pi("new", 43, history = staged)
            roster = listOf(oldPi, newPi)
            cores.single().closeFirstEventSubscription()
            val fresh = old.connection.select(newPi)
            assertNull(settled().resultFor(fresh))
            model.managePi(id, PiAction.Reconcile, fresh, automatic = true)
            assertEquals(Result.Compatible, settled().resultFor(fresh))
            val page = fresh.history() as LiveHistoryResult.Page
            assertEquals(
                "retained sample",
                page.entries
                    .single()
                    .parts
                    .single()
                    .text,
            )
            assertEquals(listOf("update", "inspect"), actions.toList())
            assertSame(
                old.connection,
                model.state.value.access
                    ?.live,
            )
            assertFalse(cores.single().closed)
        }

    @Test
    fun `late checks never appear for another Pi and an unsuccessful check retries on reselect and reconnect`() =
        fixture {
            val a = oldPi.copy(history = true)
            val b = Pi("other", 43, history = true)
            roster = listOf(a, b)
            staged = true
            val live = connect()
            enable()
            val first = live.select(a)
            model.managePi(id, PiAction.Reconcile, first, automatic = true)
            assertEquals(Result.Compatible, settled().resultFor(first))
            val other = live.select(b)
            assertNull(settled().resultFor(other))

            val held = CompletableDeferred<String>()
            val received = CompletableDeferred<Unit>()
            beforeReply = {
                received.complete(Unit)
                held.await()
            }
            model.managePi(id, PiAction.Reconcile, other, automatic = true)
            received.await()
            val firstAgain = live.select(a)
            assertNotEquals(first, firstAgain)
            assertNull(
                model.piHosts.value
                    .getValue(id)
                    .resultFor(firstAgain),
            )
            held.complete("compatible\n")
            assertNull(settled().resultFor(firstAgain))

            beforeReply = { "failed\n" }
            model.managePi(id, PiAction.Reconcile, firstAgain, automatic = true)
            assertEquals(Result.Failed, settled().resultFor(firstAgain))
            live.select(b)
            val reselected = live.select(a)
            assertNull(settled().resultFor(reselected))
            beforeReply = { "compatible\n" }
            model.managePi(id, PiAction.Reconcile, reselected, automatic = true)
            assertEquals(Result.Compatible, settled().resultFor(reselected))

            model.disconnect(id)
            model.state.first { it.access?.summary?.status == ForegroundConnection.Status.DISCONNECTED }
            assertNull(settled().resultFor(null))
            assertNull(settled().resultFor(reselected))
            val connectedAgain = connect().select(a)
            assertEquals(reselected.session, connectedAgain.session)
            assertNotEquals(reselected, connectedAgain)
            assertNull(settled().resultFor(connectedAgain))
            model.managePi(id, PiAction.Reconcile, connectedAgain, automatic = true)
            assertEquals(Result.Compatible, settled().resultFor(connectedAgain))
            rejectPin = true
            connectedAgain.history()
            model.state.first { it.access?.summary?.trustFailure == HostTrustFailure.Reason.CHANGED }
            assertNull(settled().resultFor(connectedAgain))
            assertEquals(List(5) { "inspect" }, actions.toList())
        }

    private fun fixture(test: suspend Fixture.() -> Unit) =
        runBlocking {
            withTimeout(15_000) {
                val job = Job(coroutineContext[Job])
                try {
                    Fixture(CoroutineScope(coroutineContext + job))
                        .apply {
                            model.state.first { !it.loading }
                            model.loadPiSetting(id)
                            settled()
                        }.test()
                } finally {
                    job.cancelAndJoin()
                }
            }
        }

    private inner class Fixture(
        scope: CoroutineScope,
    ) {
        val id = UUID.randomUUID()
        val oldPi = Pi("old", 42, history = false)

        @Volatile var roster = listOf(oldPi)

        @Volatile var staged = false

        @Volatile var beforeReply: (suspend () -> String)? = null

        @Volatile var rejectPin = false
        val actions = java.util.concurrent.CopyOnWriteArrayList<String>()
        val cores = mutableListOf<CoreReplies>()
        private val profile = HostProfile("fixture.invalid", 22, "tester", byteArrayOf(1), byteArrayOf(2))
        private val directory = "/home/tester/.pi/agent/extensions"
        private val profiles =
            KeyGenerator.getInstance("AES").apply { init(128) }.generateKey().let { key ->
                HostProfileStore(temp.root.toPath(), { key }, { key }).also { it.save(id, profile) }
            }
        private val manager =
            PiExtensionManager(
                { name -> if (name == "pi-release.json") RELEASE else "fixture helper" },
                { permission, command ->
                    assertTrue(permission.matches(profile))
                    assertEquals(id, permission.profileId)
                    assertEquals(listOf("python3", "-I", "-c", "fixture helper"), command)
                    OneRequest { request ->
                        assertEquals(directory, request.text("directory"))
                        assertEquals("a".repeat(64), request.text("sha256"))
                        assertEquals("https://github.com/yDog-1/kelpi/releases/download/v9.0.1/kelpi-bridge-v9.0.1.ts", request.text("url"))
                        assertEquals("branch-page-v1", request.getValue("required").jsonObject.text("history-v1"))
                        val action = request.text("action")
                        actions.add(action)
                        beforeReply?.invoke() ?: when (action) {
                            "update" -> {
                                staged = true
                                "installed\n"
                            }

                            "inspect" -> {
                                if (staged) "compatible\n" else "insufficient\n"
                            }

                            else -> {
                                error("Unexpected writes: $action")
                            }
                        }
                    }
                },
                { _, pid -> roster.single { it.pid == pid }.bridge() },
                { true },
            )
        private val owner =
            SavedHostOwner(
                profiles,
                DraftOwners(scope, Dispatchers.Unconfined) { InMemoryDraftPersistence() },
                scope,
                { _, command ->
                    when (command) {
                        Command.CORE -> {
                            CoreReplies(records = { roster.map(Pi::record) }).also(cores::add)
                        }

                        is Command.VerifyPiSocketPath -> {
                            if (rejectPin) throw HostTrustFailure(HostTrustFailure.Reason.CHANGED)
                            OneRequest.ready("/home/tester/.kelpi-pi/${command.pid}.sock\n")
                        }

                        is Command.PiSocket -> {
                            roster.single { command.path.endsWith("/${it.pid}.sock") }.bridge()
                        }

                        else -> {
                            error("Unexpected channel: $command")
                        }
                    }
                },
                dispatcher = Dispatchers.Unconfined,
                chatDispatcher = Dispatchers.Unconfined,
                piManager = manager,
            )
        val model = LauncherViewModel(owner, scope)

        suspend fun connect(): ForegroundConnection.Live {
            model.connect(id) { owner.connect(it) != null }
            return checkNotNull(
                model.state
                    .first { it.access?.live != null }
                    .access
                    ?.live,
            )
        }

        suspend fun enable() {
            model.setPiManagement(id, directory, enabled = true)
            assertTrue(settled().setting?.enabled == true)
            assertTrue(actions.isEmpty())
        }

        suspend fun settled(): PiHostState = checkNotNull(model.piHosts.first { it[id]?.busy == false }[id])
    }

    private data class Pi(
        val name: String,
        val pid: Int,
        val history: Boolean,
    ) {
        fun record(): String = terminal(name).dropLast(1) + ",\"pid\":$pid}"

        fun bridge() =
            OneRequest { request ->
                val identity = """{"pid":$pid,"startTicks":"100","sessionId":"$name","leafId":"leaf"}"""
                val schema = if (history) "\"branch-page-v1\"" else "false"
                when (request.getValue("op").jsonPrimitive.content) {
                    "identity" -> {
                        """{"kind":"identity","bridge":"kelpi-streamlocal-v1","version":4,"terminal":"$name","identity":$identity,"capabilities":{"history-v1":$schema}}"""
                    }

                    "history-v1" -> {
                        check(history)
                        """{"kind":"history","terminal":"$name","identity":$identity,"epoch":"80000000-0000-4000-8000-000000000000","older":false,"newer":false,"entries":[{"id":"leaf","type":"message","message":{"role":"user","content":"retained sample"}}]}"""
                    }

                    else -> {
                        error("Unexpected Pi operation: $request")
                    }
                } + "\n"
            }
    }

    private class OneRequest(
        private val reply: suspend (JsonObject) -> String,
    ) : ByteStreamTransport {
        private var response: java.io.ByteArrayInputStream? = null

        override suspend fun write(
            source: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            check(response == null)
            response =
                reply(Json.parseToJsonElement(source.decodeToString(offset, offset + length)).jsonObject)
                    .encodeToByteArray()
                    .inputStream()
            return length
        }

        override suspend fun read(
            destination: ByteArray,
            offset: Int,
            length: Int,
        ): Int = checkNotNull(response).read(destination, offset, length)

        override fun close() = Unit

        companion object {
            fun ready(text: String) =
                OneRequest { error("Unexpected socket verifier input") }.also {
                    it.response = text.encodeToByteArray().inputStream()
                }
        }
    }

    private suspend fun ForegroundConnection.Live.select(pi: Pi): PiManagementTarget {
        chat.state.first { view -> view.sessions.any { it.chat?.process?.pid == pi.pid } }
        chat.select(TerminalId(pi.name))
        val view =
            chat.state.first {
                it.option
                    ?.chat
                    ?.process
                    ?.pid == pi.pid
            }
        return checkNotNull(piManagementTarget(view))
    }

    private suspend fun PiManagementTarget.history(): LiveHistoryResult =
        connection.chat.history(
            selectionEpoch,
            checkNotNull(
                connection.chat.state.value.option
                    ?.chat,
            ),
            null,
            HistoryDirection.Older,
        )

    private fun JsonObject.text(field: String) = getValue(field).jsonPrimitive.content

    private companion object {
        val RELEASE = """{"url":"https://github.com/yDog-1/kelpi/releases/download/v9.0.1/kelpi-bridge-v9.0.1.ts","sha256":"${"a".repeat(
            64,
        )}","capabilities":{"history-v1":"branch-page-v1"}}"""
    }
}
