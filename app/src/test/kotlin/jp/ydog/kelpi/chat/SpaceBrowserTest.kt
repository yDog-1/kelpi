package jp.ydog.kelpi.chat

import jp.ydog.herdr.kt.compat.herdrapp.DocumentSource
import jp.ydog.herdr.kt.compat.herdrapp.HerdrAppLayout
import jp.ydog.herdr.kt.compat.herdrapp.LayoutNode
import jp.ydog.herdr.kt.compat.herdrapp.LayoutSnapshot
import jp.ydog.herdr.kt.compat.herdrapp.LayoutSpace
import jp.ydog.herdr.kt.compat.herdrapp.LayoutTab
import jp.ydog.herdr.kt.compat.herdrapp.PaneId
import jp.ydog.herdr.kt.compat.herdrapp.TerminalAddress
import jp.ydog.herdr.kt.rpc.generated.Terminal
import jp.ydog.kelpi.persistence.DraftController
import jp.ydog.kelpi.persistence.InMemoryDraftPersistence
import jp.ydog.kelpi.session.ChatRun
import jp.ydog.kelpi.session.ChatSessionKey
import jp.ydog.kelpi.session.LayoutState
import jp.ydog.kelpi.session.LiveSession
import jp.ydog.kelpi.session.PiProcess
import jp.ydog.kelpi.session.PiSessionId
import jp.ydog.kelpi.session.RequestId
import jp.ydog.kelpi.session.SendOutcome
import jp.ydog.kelpi.session.SessionClient
import jp.ydog.kelpi.session.SessionOption
import jp.ydog.kelpi.session.TerminalAttach
import jp.ydog.kelpi.session.TerminalEvent
import jp.ydog.kelpi.session.TerminalId
import jp.ydog.kelpi.session.TerminalStream
import jp.ydog.kelpi.session.TerminalTarget
import jp.ydog.kelpi.transport.HostTrustState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpaceBrowserTest {
    private val one = SessionOption(TerminalTarget(TerminalId("one")), null)
    private val two = SessionOption(TerminalTarget(TerminalId("two")), null)

    @Test
    fun spacesFollowDocumentOrderAndKeepUnplacedAccessible() {
        val layout = snapshot(listOf(space("b", "Beta", "one"), space("a", "Alpha", null)), listOf("two"))
        val groups = browserGroups(layout, listOf(one, two))
        assertEquals(listOf("All terminals", "Beta", "Alpha", "Unplaced"), groups.map { it.name })
        assertEquals(listOf(one), groups[1].sessions)
        assertEquals(listOf(two), groups[3].sessions)
        assertEquals(listOf(one, two), browserGroups(null, listOf(one, two)).single().sessions)
        for (source in listOf(DocumentSource.ABSENT, DocumentSource.UNSUPPORTED)) {
            val fallback =
                layout.copy(
                    source = source,
                    spaces = listOf(LayoutSpace("b", "Beta", emptyList(), listOf(terminal("one"))), layout.spaces[1]),
                )
            assertEquals(listOf("All terminals", "Beta", "Alpha", "Unplaced"), browserGroups(fallback, listOf(one, two)).map { it.name })
            assertEquals(listOf(one), browserGroups(fallback, listOf(one, two))[1].sessions)
            assertEquals(listOf(one, two), browserGroups(fallback.copy(spaces = emptyList()), listOf(one, two)).single().sessions)
        }
        val remote = SessionOption(TerminalTarget(TerminalId("remote")), null)
        val withRemote = browserGroups(layout, listOf(one, two, remote))
        assertEquals(listOf(one, two, remote), withRemote.first().sessions)
        assertEquals(listOf(two), withRemote.last().sessions)
    }

    @Test
    fun staleCallbacksCannotSelectMovedTerminalOrActInOldScope() =
        runBlocking {
            val scope = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
            try {
                val client = Client()
                client.sessions.value = listOf(one, two)
                client.layout.value = LayoutState(snapshot(listOf(space("a", "Alpha", "one"), space("b", "Beta", "two"))), current = true)
                val controller =
                    ChatController(
                        client,
                        DraftController(InMemoryDraftPersistence(), scope, Dispatchers.Unconfined, false),
                        scope,
                        MutableStateFlow(HostTrustState.Snapshot()),
                    )
                val alpha = controller.state.value.groups[1]
                controller.selectScope(SpaceScope.Flat, alpha)
                controller.select(alpha, one)
                withTimeout(5_000) { controller.state.first { it.option == one } }
                assertEquals(one, controller.state.value.option)
                client.layout.value = LayoutState(snapshot(listOf(space("a", "Alpha", null), space("b", "Beta", "one"))), current = true)
                withTimeout(5_000) { controller.state.first { it.option == null } }
                controller.select(alpha, one)
                assertFalse(controller.isSelection(controller.state.value.selectionEpoch, alpha.scope, one))
                assertNull(controller.state.value.option)
                val beta = controller.state.value.groups[2]
                controller.selectScope(alpha.scope, beta)
                controller.select(beta, one)
                withTimeout(5_000) { controller.state.first { it.option == one && it.selectedScope == beta.scope } }
                controller.select(alpha, one)
                assertFalse(controller.isSelection(controller.state.value.selectionEpoch, alpha.scope, one))
                assertEquals(beta.scope, controller.state.value.selectedScope)
                val oldEpoch = controller.state.value.selectionEpoch
                val all =
                    controller.state.value.groups
                        .first()
                controller.selectScope(beta.scope, all)
                withTimeout(5_000) { controller.state.first { it.selectedScope == SpaceScope.Flat } }
                controller.selectScope(SpaceScope.Flat, beta)
                controller.select(beta, one)
                withTimeout(5_000) { controller.state.first { it.option == one && it.selectedScope == beta.scope } }
                assertFalse(controller.isSelection(oldEpoch, beta.scope, one))
                controller.select(beta, two, oldEpoch)
                assertEquals(one, controller.state.value.option)
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun ambiguousSpaceIdsDoNotHideTerminalsOrCreateDuplicateChoices() {
        val layout =
            HerdrAppLayout.resolve(
                listOf(terminal("one"), terminal("two")),
                Json.parseToJsonElement(
                    """{"spaces":[{"id":"a","name":"Alpha"},{"id":"a","name":"Duplicate"},{"id":"b","name":"Beta"}]}""",
                ),
            )
        val groups = browserGroups(layout, listOf(one, two))
        assertEquals(listOf("All terminals", "Beta", "Unplaced"), groups.map { it.name })
        assertEquals(listOf(one, two), groups.first().sessions)
    }

    @Test
    fun scopedSelectionDoesNotFollowAReplacementAtTheSameAddress() =
        runBlocking {
            val scope = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
            try {
                val original = LiveSession(one.terminal, PiProcess(42, "1"), PiSessionId("original"), null)
                val replacement = original.copy(process = PiProcess(43, "2"), session = PiSessionId("replacement"))
                val originalRow = one.copy(chat = original)
                val replacementRow = one.copy(chat = replacement)
                val client = Client()
                client.sessions.value = listOf(one, two)
                client.layout.value =
                    LayoutState(
                        snapshot(listOf(space("a", "Alpha", "one").copy(labelOnlyTerminals = listOf(terminal("two"))))),
                        current = true,
                    )
                val controller =
                    ChatController(
                        client,
                        DraftController(InMemoryDraftPersistence(), scope, Dispatchers.Unconfined, false),
                        scope,
                        MutableStateFlow(HostTrustState.Snapshot()),
                    )
                val alpha = controller.state.value.groups[1]
                controller.selectScope(SpaceScope.Flat, alpha)
                withTimeout(5_000) { controller.state.first { it.selectedScope == alpha.scope } }
                client.sessions.value = listOf(one)
                controller.select(alpha, one)
                withTimeout(5_000) { controller.state.first { it.option == one } }
                client.sessions.value = listOf(originalRow)
                val selected = withTimeout(5_000) { controller.state.first { it.option == originalRow } }

                client.sessions.value = listOf(one)
                withTimeout(5_000) { controller.state.first { it.option == one } }
                client.sessions.value = listOf(replacementRow)
                controller.send(replacement)
                val cleared =
                    withTimeout(5_000) { controller.state.first { it.option == null && it.selectionEpoch > selected.selectionEpoch } }
                assertTrue(client.scopedSends.isEmpty())
                assertTrue(client.sends.isEmpty())
                controller.select(alpha, originalRow, cleared.selectionEpoch)
                assertFalse(controller.isSelection(cleared.selectionEpoch, alpha.scope, replacementRow))

                controller.select(alpha, replacementRow, cleared.selectionEpoch)
                withTimeout(5_000) { controller.state.first { it.option == replacementRow && it.draft?.editable == true } }
                assertTrue(controller.editDraft(replacement, "fresh prompt"))
                controller.send(replacement)
                withTimeout(5_000) { controller.state.first { it.phase == Phase.Awaiting } }
                assertEquals(listOf("a" to replacement), client.scopedSends)
                assertTrue(client.sends.isEmpty())
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun paneMapDistinguishesLabelOnlyAndDoesNotNavigateRemoteAddresses() {
        val remote = SessionOption(TerminalTarget(TerminalId("machine/t1")), null)
        val remoteSpace = space("a", "Alpha", "machine/t1").copy(labelOnlyTerminals = listOf(terminal("t2")))
        val rows = paneMap(snapshot(listOf(remoteSpace)), listOf(remote))
        assertEquals(2, rows.size)
        assertTrue(rows[0].description.contains("Remote"))
        assertNull(rows[0].route)
        assertTrue(rows[1].description.contains("Label only"))
        assertNull(rows[1].route)
        assertTrue(paneMap(snapshot(listOf(remoteSpace)).copy(source = DocumentSource.UNSUPPORTED), listOf(remote)).isEmpty())
    }

    @Test
    fun paneMapAcceptsOnlyCanonicalLocalAddressesInCurrentInventory() {
        val addresses = listOf("t1b", "t12", "t0", "t1a", "t1l", "t1u", "shell", "machine/t1b", "t2z")
        val sessions = addresses.dropLast(1).map { SessionOption(TerminalTarget(TerminalId(it)), null) }
        val layout = snapshot(addresses.mapIndexed { index, id -> space("space-$index", "Space", id) })

        assertEquals(listOf(TerminalId("t1b"), TerminalId("t12")), paneMap(layout, sessions).mapNotNull { it.route?.terminal })
    }

    @Test
    fun paneMapRejectsRemovedAndReboundRoutesWithoutChangingDraftOnRefresh() =
        runBlocking {
            val one = SessionOption(TerminalTarget(TerminalId("t1b")), null)
            val two = SessionOption(TerminalTarget(TerminalId("t2")), null)
            val scope = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
            try {
                val session = LiveSession(one.terminal, PiProcess(42, "1"), PiSessionId("original"), null)
                val row = one.copy(chat = session)
                val client = Client()
                client.sessions.value = listOf(row, two)
                client.layout.value = LayoutState(snapshot(listOf(space("a", "Alpha", "t1b"))), current = true)
                val controller =
                    ChatController(
                        client,
                        DraftController(InMemoryDraftPersistence(), scope, Dispatchers.Unconfined, false),
                        scope,
                        MutableStateFlow(HostTrustState.Snapshot()),
                    )
                controller.select(one.terminal.id)
                withTimeout(5_000) { controller.state.first { it.option == row && it.draft?.editable == true } }
                assertTrue(controller.editDraft(session, "unsent draft"))
                val before = withTimeout(5_000) { controller.state.first { it.draft?.text == "unsent draft" } }
                val destination = TerminalDestination.Pane(requireNotNull(before.paneRows.single().route))
                val opened = mutableListOf<TerminalTarget>()
                val stream = ClosedStream()
                val attach =
                    TerminalAttach { target, _, _ ->
                        opened.add(target)
                        stream
                    }
                val requestedAttach = controller.terminalAttachFor(destination, attach)
                assertTrue(opened.isEmpty())

                client.layout.value = LayoutState(snapshot(listOf(space("a", "Renamed", "t1b"))), current = true)
                val refreshed = withTimeout(5_000) { controller.state.first { it.paneRows.single().space == "Renamed" } }
                assertEquals(before.selectionEpoch, refreshed.selectionEpoch)
                assertEquals(row, refreshed.option)
                assertEquals("unsent draft", refreshed.draft?.text)

                client.layout.value = LayoutState(snapshot(listOf(space("a", "Alpha", null), space("b", "Beta", "t1b"))), current = true)
                val removed = runCatching { requestedAttach.open(destination.target, 80u, 24u) }
                assertEquals(emptyList<TerminalTarget>(), opened)
                assertTrue(removed.exceptionOrNull() is PaneUnavailable)

                client.layout.value = LayoutState(snapshot(listOf(space("a", "Alpha", "t2"), space("b", "Beta", "t1b"))), current = true)
                val rebound = runCatching { requestedAttach.open(destination.target, 80u, 24u) }
                assertEquals(emptyList<TerminalTarget>(), opened)
                assertTrue(rebound.exceptionOrNull() is PaneUnavailable)

                val direct = TerminalDestination.Direct(one.terminal)
                assertEquals(stream, controller.terminalAttachFor(direct, attach).open(direct.target, 80u, 24u))
                assertEquals(listOf(one.terminal), opened)

                client.layout.value = LayoutState(snapshot(listOf(space("a", "Restored", "t1b"))), current = true)
                val restored = withTimeout(5_000) { controller.state.first { it.paneRows.singleOrNull()?.space == "Restored" } }
                val newDestination = TerminalDestination.Pane(requireNotNull(restored.paneRows.single().route))
                val newAttach = controller.terminalAttachFor(newDestination, attach)
                client.sessions.value = listOf(one, two)
                assertEquals(stream, newAttach.open(newDestination.target, 80u, 24u))
                assertEquals(listOf(one.terminal, one.terminal), opened)
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun labelOnlyMembershipKeepsDraftEditableButCannotSend() =
        runBlocking {
            val scope = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
            try {
                val session = LiveSession(one.terminal, PiProcess(42, "1"), PiSessionId("original"), null)
                val row = one.copy(chat = session)
                val client = Client()
                client.sessions.value = listOf(row)
                client.layout.value =
                    LayoutState(snapshot(listOf(LayoutSpace("a", "Alpha", emptyList(), listOf(terminal("one"))))), current = true)
                val controller =
                    ChatController(
                        client,
                        DraftController(InMemoryDraftPersistence(), scope, Dispatchers.Unconfined, false),
                        scope,
                        MutableStateFlow(HostTrustState.Snapshot()),
                    )
                val group = controller.state.value.groups[1]
                controller.selectScope(SpaceScope.Flat, group)
                controller.select(group, row)
                withTimeout(5_000) { controller.state.first { it.option == row && it.draft?.editable == true } }
                assertTrue(controller.editDraft(session, "draft"))
                val view = withTimeout(5_000) { controller.state.first { it.draft?.text == "draft" } }
                assertFalse(view.canSend)
                controller.send(session)
                assertTrue(client.scopedSends.isEmpty())
            } finally {
                scope.cancel()
            }
        }

    private fun snapshot(
        spaces: List<LayoutSpace>,
        unplaced: List<String> = emptyList(),
    ) = LayoutSnapshot(spaces, unplaced.map(::terminal), DocumentSource.SUPPORTED, emptyList())

    private fun terminal(address: String) = Terminal(address, emptyMap(), emptyList(), "/", "live", 0uL, "", 80u, 24u)

    private fun space(
        id: String,
        name: String,
        address: String?,
    ): LayoutSpace {
        if (address == null) return LayoutSpace(id, name, emptyList(), emptyList())
        val root = LayoutNode.TerminalPane(PaneId("pane-$id"), TerminalAddress(address), terminal(address), emptyList())
        return LayoutSpace(id, name, listOf(LayoutTab("tab-$id", "Tab", root, emptyList())), emptyList())
    }

    private class ClosedStream : TerminalStream {
        override suspend fun receive() = TerminalEvent.Closed

        override suspend fun write(bytes: ByteArray) = Unit

        override suspend fun writeAutomaticInput(bytes: ByteArray) = Unit

        override suspend fun resize(
            cols: UShort,
            rows: UShort,
        ) = Unit

        override suspend fun close() = Unit
    }

    private class Client : SessionClient {
        override val sessions = MutableStateFlow<List<SessionOption>>(emptyList())
        override val layout = MutableStateFlow(LayoutState())
        override val runs = MutableStateFlow<Map<ChatSessionKey, ChatRun>>(emptyMap())
        val sends = mutableListOf<LiveSession>()
        val scopedSends = mutableListOf<Pair<String, LiveSession>>()

        override suspend fun send(
            session: LiveSession,
            request: RequestId,
            text: String,
        ): SendOutcome {
            sends.add(session)
            return SendOutcome.Accepted
        }

        override suspend fun sendInSpace(
            spaceId: String,
            session: LiveSession,
            request: RequestId,
            text: String,
        ): SendOutcome {
            scopedSends.add(spaceId to session)
            return SendOutcome.Accepted
        }

        override suspend fun reconnect(session: LiveSession) = Unit
    }
}
