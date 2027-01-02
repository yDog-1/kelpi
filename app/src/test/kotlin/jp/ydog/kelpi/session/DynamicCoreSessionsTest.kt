package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.protocol.BinaryFrame
import jp.ydog.herdr.kt.protocol.BinaryFrameCodec
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.kelpi.chat.ChatController
import jp.ydog.kelpi.chat.ChatViewState
import jp.ydog.kelpi.chat.PaneRoute
import jp.ydog.kelpi.chat.Phase
import jp.ydog.kelpi.chat.SpaceScope
import jp.ydog.kelpi.inbox.InboxStatus
import jp.ydog.kelpi.inbox.liveInboxRows
import jp.ydog.kelpi.persistence.DraftController
import jp.ydog.kelpi.persistence.InMemoryDraftPersistence
import jp.ydog.kelpi.terminal.TerminalImage
import jp.ydog.kelpi.terminal.TerminalImageResult
import jp.ydog.kelpi.transport.HostTrustFailure
import jp.ydog.kelpi.transport.HostTrustState
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.Base64
import java.util.PriorityQueue
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume

class DynamicCoreSessionsTest {
    @Test
    fun imageCannotSubmitWhenPaneIsReplacedAfterPrepareEvenInSameSpaceAndOnSamePi() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42)))
            val original =
                """{"spaces":[{"id":"s1","name":"Work","tabs":[{"id":"t","name":"Chat","root":
                {"id":"p","type":"block","content":{"terminal":"t1"}}}]}]}"""
            core.document = original
            val writes = mutableListOf<String>()
            withSessions(
                core,
                setOf(42),
                writes = writes,
                imageCapability = true,
                imageReply = { request ->
                    assertEquals("image-prepare-v1", request["op"]?.jsonPrimitive?.content)
                    core.document = original.replace("\"id\":\"p\"", "\"id\":\"different-pane\"")
                    """{"kind":"image-prepared","version":4,"confirmation":"01234567-1234-4123-8123-0123456789ab"}""" + "\n"
                },
            ) { client ->
                val session = checkNotNull(resolved(client).single().chat)
                withTimeout(2_000) { client.layout.first { it.current } }
                val route = ImageRoute(session, "s1", PaneRoute("s1", "t", "p", session.terminal.id))
                assertTrue(client.supportsImage(route))
                val png = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGP4z8AAAAMBAQDJ/pLvAAAAAElFTkSuQmCC"
                val image = checkNotNull(TerminalImage.read(Base64.getDecoder().decode(png).inputStream()))
                val result = client.sendImage(route, image, "do not send") { error("Retired pane must not claim admission") }
                assertEquals(TerminalImageResult.NotSent, result)
                assertFalse(client.supportsImage(route))
                val operations =
                    writes
                        .map {
                            Json
                                .parseToJsonElement(it)
                                .jsonObject["op"]
                                ?.jsonPrimitive
                                ?.content
                        }.filter {
                            it !=
                                "identity"
                        }
                assertEquals(listOf("image-prepare-v1"), operations)
            }
        }

    @Test
    fun layoutUpdatesWithExternalDocumentAndTerminalMembership() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42).replace("\"labels\":{}", "\"labels\":{\"herdr.space\":\"s1\"}")))
            core.document = """{"spaces":[{"id":"s1","name":"First","tabs":[]}]}"""
            withSessions(core, setOf(42)) { client ->
                resolved(client)
                withTimeout(2_000) {
                    client.layout.first {
                        it.snapshot
                            ?.spaces
                            ?.singleOrNull()
                            ?.name == "First"
                    }
                }
                assertEquals(
                    "First",
                    client.layout.value.snapshot
                        ?.spaces
                        ?.single()
                        ?.name,
                )
                assertEquals(
                    listOf("t1"),
                    client.layout.value.snapshot
                        ?.spaces
                        ?.single()
                        ?.labelOnlyTerminals
                        ?.map { it.address },
                )
                core.document = """{"spaces":[{"id":"s1","name":"Changed","tabs":[]}]}"""
                core.records = listOf(record("t2", 50))
                (client as DynamicCoreSessions).refresh()
                withTimeout(2_000) {
                    client.layout.first {
                        it.snapshot
                            ?.spaces
                            ?.singleOrNull()
                            ?.name == "Changed"
                    }
                }
                assertEquals(
                    "Changed",
                    client.layout.value.snapshot
                        ?.spaces
                        ?.single()
                        ?.name,
                )
                assertEquals(
                    emptyList<String>(),
                    client.layout.value.snapshot
                        ?.spaces
                        ?.single()
                        ?.labelOnlyTerminals
                        ?.map { it.address },
                )
                assertEquals(
                    listOf("t2"),
                    client.layout.value.snapshot
                        ?.unplaced
                        ?.map { it.address },
                )
            }
        }

    @Test
    fun hangingLayoutDoesNotDelayPiDiscovery() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42)))
            core.documentHangs = true
            withSessions(core, setOf(42)) { client ->
                assertEquals(live("t1", 42), withTimeout(1_000) { resolved(client) }.single().chat)
                assertNull(client.layout.value.snapshot)
            }
        }

    @Test
    fun lateDocumentCannotOverwriteNewerLayout() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42)))
            core.document = """{"spaces":[{"id":"s1","name":"Old","tabs":[]}]}"""
            core.documentHangs = true
            withSessions(core, setOf(42)) { client ->
                assertEquals(live("t1", 42), withTimeout(1_000) { resolved(client) }.single().chat)
                withTimeout(1_000) { core.documentHeld.await() }
                core.documentHangs = false
                core.document = """{"spaces":[{"id":"s1","name":"New","tabs":[]}]}"""
                (client as DynamicCoreSessions).refresh()
                withTimeout(2_000) {
                    client.layout.first {
                        it.snapshot
                            ?.spaces
                            ?.singleOrNull()
                            ?.name == "New"
                    }
                }
                core.releaseDocument()
                delay(100)
                assertEquals(
                    "New",
                    client.layout.value.snapshot
                        ?.spaces
                        ?.single()
                        ?.name,
                )
            }
        }

    @Test
    fun transientLayoutFailurePreservesScopedPiSelectionUntilSuccessfulRemoval() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42)))
            core.document =
                """{"spaces":[{"id":"s1","name":"Work","tabs":[{"id":"t","name":"Chat","root":
                {"id":"p","type":"block","content":{"terminal":"t1"}}}]}]}"""
            val writes = mutableListOf<String>()
            withSessions(core, setOf(42), writes = writes) { client ->
                val option = resolved(client).single()
                withTimeout(2_000) { client.layout.first { it.snapshot != null } }
                val session = live("t1", 42)
                assertEquals(session, option.chat)
                val controller = chatController(client)
                val state = controller.state
                val work = state.value.groups.single { it.name == "Work" }
                controller.selectScope(SpaceScope.Flat, work)
                controller.select(work, option)
                val selection =
                    withTimeout(2_000) { state.first { it.option == option && it.selectedScope == work.scope && it.draft?.text == "" } }
                assertTrue(controller.editDraft(session, "draft before parking"))
                withTimeout(2_000) { state.first { it.canSend } }

                core.documentUnavailable = true
                refreshAndAwaitLayoutRead(client as DynamicCoreSessions)
                val unverified = withTimeout(2_000) { state.first { it.membershipUnverified } }
                assertFalse(unverified.canSend)
                assertEquals("draft before parking", unverified.draft?.text)
                assertTrue(unverified.draft?.editable == true)
                controller.send(session)
                assertEquals(emptyList<String>(), promptWrites(writes))
                assertTrue("The same Pi should stay selected in Work", controller.isSelection(selection.selectionEpoch, work.scope, option))

                core.documentUnavailable = false
                core.document = """{"spaces":[{"id":"s1","name":"Work","tabs":[]}]}"""
                client.refresh()
                val removed = withTimeout(2_000) { state.first { it.selectedScope == work.scope && it.option == null } }
                assertEquals(listOf(option), removed.groups.first().sessions)
                assertFalse(controller.isSelection(selection.selectionEpoch, work.scope, option))
                controller.send(session)

                core.document = "null"
                client.refresh()
                val missing = withTimeout(2_000) { state.first { it.selectedScope == SpaceScope.Flat } }
                assertEquals(listOf(option), missing.groups.first().sessions)
                controller.select(missing.groups.first(), option)
                val selected = withTimeout(2_000) { state.first { it.option == option && it.draft?.text == "draft before parking" } }
                assertTrue(selected.canSend)
                assertEquals(emptyList<String>(), promptWrites(writes))
            }
        }

    @Test
    fun scopedSendRequiresFreshMembershipAndKeepsRejectedDraft() = scopedSendRejectsUntilMembershipReturns(changedDocument = null)

    @Test
    fun staleLabelCannotAuthorizeSendAfterThePaneIsRemoved() =
        scopedSendRejectsUntilMembershipReturns("""{"spaces":[{"id":"s1","name":"Work","tabs":[]}]}""")

    @Test
    fun staleLabelCannotAuthorizeSendAfterTheSpaceIsDeleted() = scopedSendRejectsUntilMembershipReturns("""{"spaces":[]}""")

    private fun scopedSendRejectsUntilMembershipReturns(changedDocument: String?) =
        runBlocking {
            val labeled = record("t1", 42).replace("\"labels\":{}", "\"labels\":{\"herdr.space\":\"s1\"}")
            val core = DiscoveryCore(listOf(labeled))
            val inWork =
                """{"spaces":[{"id":"s1","name":"Work","tabs":[{"id":"t","name":"Chat","root":
                {"id":"p","type":"block","content":{"terminal":"t1"}}}]}]}"""
            core.document = inWork
            val writes = mutableListOf<String>()
            withSessions(core, setOf(42), writes = writes) { client ->
                val session = live("t1", 42)
                val option = resolved(client).single()
                withTimeout(2_000) { client.layout.first { it.snapshot != null } }
                val controller = chatController(client)
                val state = controller.state
                val work = state.value.groups.single { it.name == "Work" }
                controller.selectScope(SpaceScope.Flat, work)
                controller.select(work, option)
                withTimeout(2_000) { state.first { it.option == option && it.draft?.text == "" } }

                val draft = "keep my draft"
                assertTrue(controller.editDraft(session, draft))
                withTimeout(2_000) { state.first { it.canSend } }
                if (changedDocument == null) {
                    core.documentHangs = true
                    (client as DynamicCoreSessions).refresh()
                    withTimeout(2_000) { core.documentHeld.await() }
                    core.documentHangs = false
                    core.documentUnavailable = true
                } else {
                    core.document = changedDocument
                }
                controller.send(session)
                val finished = withTimeout(2_000) { state.first { it.phase is Phase.Rejected || it.phase == Phase.Unknown } }
                assertEquals("A stale scoped action must not reach the Pi bridge", emptyList<String>(), promptWrites(writes))
                assertTrue((finished.phase as? Phase.Rejected)?.reason.orEmpty().contains("All terminals"))
                assertEquals(draft, finished.draft?.text)
                assertTrue(finished.draft?.editable == true)
                assertTrue(finished.membershipUnverified)
                assertFalse(finished.canSend)
                controller.send(session)
                assertTrue(promptWrites(writes).isEmpty())
                if (changedDocument == null) {
                    core.releaseDocument()
                    delay(100)
                    assertFalse(state.value.canSend)
                    assertTrue(state.value.membershipUnverified)
                }

                core.documentUnavailable = false
                core.document = inWork
                (client as DynamicCoreSessions).refresh()
                val ready = withTimeout(2_000) { state.first { it.canSend } }
                assertFalse(ready.membershipUnverified)
                assertEquals(draft, ready.draft?.text)
                controller.send(session)
                // The identity-only fake records the prompt but does not acknowledge it.
                withTimeout(2_000) { state.first { it.phase == Phase.Unknown } }
                val prompt = Json.parseToJsonElement(promptWrites(writes).single()).jsonObject
                assertEquals(draft, prompt.getValue("text").jsonPrimitive.content)
            }
        }

    @Test
    fun terminalLabelMoveClearsScopedPiSelectionDuringLayoutFailure() =
        runBlocking {
            fun labeledRecord(space: String) = record("t1", 42).replace("\"labels\":{}", "\"labels\":{\"herdr.space\":\"$space\"}")
            val core = DiscoveryCore(listOf(labeledRecord("a")))
            core.document = """{"spaces":[{"id":"a","name":"Alpha","tabs":[]},{"id":"b","name":"Beta","tabs":[]}]}"""
            withSessions(core, setOf(42)) { client ->
                val option = resolved(client).single()
                withTimeout(2_000) { client.layout.first { it.snapshot != null } }
                val controller = chatController(client)
                val state = controller.state
                val alpha = state.value.groups.single { it.name == "Alpha" }
                controller.selectScope(SpaceScope.Flat, alpha)
                controller.select(alpha, option)
                val selection = withTimeout(2_000) { state.first { it.option == option && it.selectedScope == alpha.scope } }

                core.records = listOf(labeledRecord("b"))
                core.documentUnavailable = true
                refreshAndAwaitLayoutRead(client as DynamicCoreSessions)
                assertFalse(
                    "The moved Pi should no longer be selected in Alpha",
                    controller.isSelection(selection.selectionEpoch, alpha.scope, option),
                )
                val moved = withTimeout(2_000) { state.first { it.selectedScope == alpha.scope && it.option == null } }
                val beta = moved.groups.single { it.name == "Beta" }
                assertEquals(live("t1", 42), beta.sessions.single().chat)
            }
        }

    @Test
    fun labelOnlySelectionAllowsDraftAndRefreshEnablesScopedSend() =
        runBlocking {
            val labeled = record("t1", 42).replace("\"labels\":{}", "\"labels\":{\"herdr.space\":\"s1\"}")
            val core = DiscoveryCore(listOf(labeled))
            core.document = """{"spaces":[{"id":"s1","name":"Work","tabs":[]}]}"""
            val writes = mutableListOf<String>()
            var leaf = "leaf"
            withSessions(core, setOf(42), writes = writes, identityLeaf = { leaf }) { client ->
                val option = resolved(client).single()
                withTimeout(2_000) { client.layout.first { it.snapshot != null } }
                val session = live("t1", 42)
                val controller = chatController(client)
                val state = controller.state
                val work = state.value.groups.single { it.name == "Work" }
                controller.selectScope(SpaceScope.Flat, work)
                controller.select(work, option)
                withTimeout(2_000) { state.first { it.option == option && it.draft?.editable == true } }
                assertTrue(controller.editDraft(session, "keep this draft"))
                val blocked = withTimeout(2_000) { state.first { it.draft?.text == "keep this draft" } }
                assertTrue(blocked.membershipUnverified)
                assertFalse(blocked.canSend)
                controller.send(session)
                assertTrue(promptWrites(writes).isEmpty())

                core.document =
                    """{"spaces":[{"id":"s1","name":"Work","tabs":[{"id":"t","name":"Chat","root":
                    {"id":"p","type":"block","content":{"terminal":"t1"}}}]}]}"""
                leaf = "advanced"
                val refreshed = session.copy(leaf = BranchLeafId("advanced"))
                assertEquals(SendOutcome.Stale, client.sendInSpace("s1", session, RequestId("branch-advanced"), "do not send"))
                (client as DynamicCoreSessions).refresh()
                val ready = state.first { it.canSend && it.option?.chat == refreshed }
                assertFalse(ready.membershipUnverified)
                assertEquals("keep this draft", ready.draft?.text)
                assertEquals(SendOutcome.Stale, client.sendInSpace("s1", session, RequestId("old-leaf"), "do not send"))
                assertTrue(promptWrites(writes).isEmpty())

                controller.send(refreshed)
                state.first { it.phase == Phase.Unknown }
                val prompt = Json.parseToJsonElement(promptWrites(writes).single()).jsonObject
                assertEquals("keep this draft", prompt.getValue("text").jsonPrimitive.content)
                val expected = prompt.getValue("expected").jsonObject
                assertEquals("advanced", expected.getValue("leafId").jsonPrimitive.content)
            }
        }

    @Test
    fun initialLayoutFailureKeepsAllTerminalsUsable() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42)))
            core.documentUnavailable = true
            val writes = mutableListOf<String>()
            withSessions(core, setOf(42), writes = writes) { client ->
                val option = resolved(client).single()
                val session = live("t1", 42)
                val controller = chatController(client)
                val state = controller.state
                val all = state.value.groups.single()
                assertEquals(SpaceScope.Flat, all.scope)
                controller.select(all, option)
                val selected = withTimeout(2_000) { state.first { it.option == option && it.draft?.text == "" } }
                assertEquals(session, selected.option?.chat)
                assertTrue(controller.editDraft(session, "send from All terminals"))
                controller.send(session)
                withTimeout(2_000) { state.first { it.phase == Phase.Unknown } }
                assertEquals(1, promptWrites(writes).size)
            }
        }

    @Test
    fun missingLayoutKeepsLiveTerminalOptions() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42)))
            withSessions(core, setOf(42)) { client ->
                assertEquals(live("t1", 42), resolved(client).single().chat)
                withTimeout(2_000) { client.layout.first { it.snapshot != null } }
                assertEquals(
                    listOf("t1"),
                    client.layout.value.snapshot
                        ?.unplaced
                        ?.map { it.address },
                )
            }
        }

    @Test
    fun coreWorkingDefaultsToFalse() {
        assertFalse(SessionOption(TerminalTarget(TerminalId("t1")), null).coreWorking)
    }

    @Test
    fun coreWorkingIndicatesOnlyWorkingPiStatus() =
        runBlocking {
            val core =
                DiscoveryCore(
                    listOf(
                        recordWithStatus("t1", 42, "working", "pi"),
                        recordWithStatus("t2", 50, "working", "other"),
                        recordWithStatus("t3", 60, "idle", "pi"),
                        record("t4", 70),
                    ),
                )
            withSessions(core, setOf(42, 50, 60, 70)) { client ->
                val options = resolved(client)
                assertEquals(listOf(true, false, false, false), options.map { it.coreWorking })
                assertEquals(listOf(42, 50, 60, 70), options.map { it.chat?.process?.pid })
            }
        }

    @Test
    fun coreWorkingUpdatesAndClearsWhenStatusIsRemovedOnRefresh() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42)))
            withSessions(core, setOf(42)) { client ->
                val initial = resolved(client).single()
                assertFalse(initial.coreWorking)

                core.records = listOf(recordWithStatus("t1", 42, "working", "pi"))
                (client as DynamicCoreSessions).refresh()
                val working = client.sessions.value.single()
                assertTrue(working.coreWorking)
                assertEquals(initial.chat, working.chat)

                core.records = listOf(record("t1", 42))
                client.refresh()
                val cleared = client.sessions.value.single()
                assertFalse(cleared.coreWorking)
                assertEquals(initial.chat, cleared.chat)
            }
        }

    @Test
    fun scheduledStatusRefreshUpdatesWorkingWithoutCatalogChanges() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42)))
            val layout = LayoutState(current = true)
            val catalog = flowOf(currentInventory("t1").copy(layout = layout))
            withSessions(core, setOf(42), inventory = catalog, timeoutMillis = 20_000) { client ->
                val pi = checkNotNull(resolved(client).single().chat)
                val chat = chatController(client)
                chat.select(pi.terminal.id)
                val initial = chat.state.first { it.option?.chat == pi }
                assertFalse(checkNotNull(initial.option).coreWorking)
                assertEquals(Phase.Idle, initial.phase)
                assertEquals(layout, client.layout.value)

                core.records = listOf(recordWithStatus("t1", 42, "working", "pi"))
                val working = chat.state.first { it.option?.coreWorking == true }
                assertEquals(pi, working.option?.chat)
                assertEquals(InventoryFreshness.CURRENT, working.inventoryFreshness)
                assertEquals(Phase.Idle, working.phase)

                core.records = listOf(record("t1", 42))
                val cleared = chat.state.first { it.option?.coreWorking == false }
                assertEquals(pi, cleared.option?.chat)
                assertEquals(InventoryFreshness.CURRENT, cleared.inventoryFreshness)
                assertEquals(Phase.Idle, cleared.phase)
                assertEquals(layout, client.layout.value)
            }
        }

    @Test
    fun coreWorkingClearsWhenPiReportsFailure() =
        runBlocking {
            val core = DiscoveryCore(listOf(recordWithStatus("t1", 42, "working", "pi")))
            withSessions(core, setOf(42)) { client ->
                val working = resolved(client).single()
                assertTrue(working.coreWorking)

                core.records = listOf(recordWithStatus("t1", 42, "error", "pi"))
                (client as DynamicCoreSessions).refresh()
                val failed = client.sessions.value.single()
                assertFalse(failed.coreWorking)
                assertEquals(working.chat, failed.chat)
            }
        }

    @Test
    fun failedRefreshClearsCoreWorkingAndPreservesBinding() =
        runBlocking {
            val core = DiscoveryCore(listOf(recordWithStatus("t1", 42, "working", "pi")))
            withSessions(core, setOf(42)) { client ->
                val working = resolved(client).single()
                assertTrue(working.coreWorking)

                core.listUnavailable = true
                val result = runCatching { (client as DynamicCoreSessions).refresh() }
                assertTrue(result.isFailure)
                val cleared = client.sessions.value.single()
                assertFalse(cleared.coreWorking)
                assertEquals(working.chat, cleared.chat)
            }
        }

    @Test
    fun inboxStatusFollowsVerifiedPiRepliesAndClearsOnFailedInventory() =
        runBlocking {
            val core = DiscoveryCore(listOf(recordWithStatus("t1", 42, "done", "pi"), record("t2", 50)))
            var alphaStatus = JsonPrimitive("idle")
            withSessions(core, setOf(42, 50), identityActivity = { if (it == 42) alphaStatus else null }) { client ->
                val dynamic = client as DynamicCoreSessions
                val initial = resolved(client)
                assertEquals(listOf(InboxStatus.Idle, InboxStatus.Unknown), inboxStatuses(client))
                for ((wire, expected) in listOf(
                    "working" to InboxStatus.Working,
                    "needs_input" to InboxStatus.NeedsYou,
                    "done" to InboxStatus.Done,
                )) {
                    alphaStatus = JsonPrimitive(wire)
                    dynamic.refresh()
                    assertEquals(listOf(expected, InboxStatus.Unknown), inboxStatuses(client))
                    assertEquals(initial.map { it.chat }, client.sessions.value.map { it.chat })
                }
                core.listUnavailable = true
                assertTrue(runCatching { dynamic.refresh() }.isFailure)
                assertEquals(listOf(InboxStatus.Unknown, InboxStatus.Unknown), inboxStatuses(client))
                assertEquals(initial.map { it.chat }, client.sessions.value.map { it.chat })

                core.listUnavailable = false
                alphaStatus = JsonPrimitive("unsupported")
                dynamic.refresh()
                assertEquals(listOf(InboxStatus.Unknown, InboxStatus.Unknown), inboxStatuses(client))
                core.records = listOf(recordWithStatus("t1", 50, "done", "pi"))
                dynamic.refresh()
                assertEquals(listOf(InboxStatus.Unknown), inboxStatuses(client))
                assertEquals(
                    PiProcess(50, "100"),
                    client.sessions.value
                        .single()
                        .chat
                        ?.process,
                )
            }
        }

    private fun inboxStatuses(client: SessionClient) =
        liveInboxRows(client.sessions.value, client.inventoryFreshness.value, emptyMap()).map { it.status }

    @Test
    fun staleInventoryKeepsRowsSelectedPiAndDraftUntilCurrentInventoryOmitsIt() =
        runBlocking {
            val catalog = MutableStateFlow(currentInventory("t1", "t2"))
            val core = DiscoveryCore(listOf(recordWithStatus("t1", 42, "working", "pi"), record("t2", 50)))
            withSessions(core, setOf(42, 50), inventory = catalog) { client ->
                val pi = checkNotNull(resolved(client).first().chat)
                val chat = chatController(client)
                chat.select(pi.terminal.id)
                val initial = chat.state.first { it.option?.coreWorking == true && it.draft?.editable == true }
                assertEquals(InventoryFreshness.CURRENT, initial.inventoryFreshness)
                assertTrue(chat.editDraft(pi, "keep this draft"))
                chat.state.first { it.draft?.text == "keep this draft" }

                catalog.value = CoreInventory(freshness = InventoryFreshness.STALE)
                val stale = chat.state.first { it.inventoryFreshness == InventoryFreshness.STALE && it.option?.coreWorking == false }
                assertEquals(listOf("t1", "t2"), stale.terminalIds())
                assertEquals(pi, stale.option?.chat)
                assertEquals("keep this draft", stale.draft?.text)

                core.records = listOf(record("t2", 50))
                (client as DynamicCoreSessions).refresh()
                assertEquals(listOf("t1", "t2"), client.sessions.value.map { it.terminal.id.value })

                catalog.value = currentInventory("t2")
                val current = chat.state.first { it.inventoryFreshness == InventoryFreshness.CURRENT && it.sessions.size == 1 }
                assertEquals(listOf("t2"), current.terminalIds())
                assertNull(current.option)
                assertNull(current.draft)
            }
        }

    @Test
    fun exactAgentDraftReturnsWithoutReselectionAfterOneTerminalGetFailure() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42), record("t2", 50)))
            val catalog = MutableStateFlow(currentInventory("t1", "t2"))
            val writes = mutableListOf<String>()
            val releaseAlphaRecovery = CompletableDeferred<Unit>()
            var holdAlphaRecovery = false
            withSessions(
                core,
                setOf(42, 50),
                writes = writes,
                identityActivity = { JsonPrimitive("idle") },
                openDelay = { pid -> if (pid == 42 && holdAlphaRecovery) releaseAlphaRecovery.await() },
                inventory = catalog,
            ) { client ->
                val (alpha, beta) = resolved(client).map { checkNotNull(it.chat) }
                val controller = chatController(client)
                val state = controller.state
                assertTrue(controller.selectAgent(alpha.key))
                state.first { it.option?.chat?.key == alpha.key && it.draft?.editable == true }
                val draft = "draft for Alpha only"
                assertTrue(controller.editDraft(alpha, draft))
                state.first { it.canSend && it.draft?.text == draft }

                // An automatic refresh can otherwise restore Alpha before the blocked actions run.
                holdAlphaRecovery = true
                core.failNextTerminalGetFor = alpha.terminal.id.value
                val sessions = client as DynamicCoreSessions
                val sample = async { sessions.refresh() }
                val unverified = state.first { view -> view.sessions.any { it.terminal == alpha.terminal && it.chat == null } }
                assertEquals(InventoryFreshness.CURRENT, unverified.inventoryFreshness)
                assertEquals(listOf(alpha.terminal.id.value, beta.terminal.id.value), unverified.terminalIds())
                assertEquals(listOf(null, beta.key), unverified.sessions.map { it.chat?.key })
                assertNull("An unverified agent route must not expose chat", unverified.option?.chat)
                assertNull("An unverified agent route must not expose the draft", unverified.draft)
                assertFalse(unverified.canSend)
                assertFalse("Cannot edit while Alpha is unverified", controller.editDraft(alpha, "stale edit"))
                controller.send(alpha)
                assertEquals(SendOutcome.Stale, client.send(alpha, RequestId("unverified"), draft))
                assertTrue("No prompt may be written while Alpha is unverified", promptWrites(writes).isEmpty())

                releaseAlphaRecovery.complete(Unit)
                sample.await()
                sessions.refresh()
                val recovered = state.first { view -> view.sessions.any { it.chat?.key == alpha.key } }
                assertEquals(InventoryFreshness.CURRENT, recovered.inventoryFreshness)
                assertTrue("The blocked Send must not reach Pi", promptWrites(writes).isEmpty())
                assertEquals("The already-open route should recover without another tap", alpha.key, recovered.option?.chat?.key)
                assertEquals(draft, recovered.draft?.text)
                assertTrue(recovered.canSend)
            }
        }

    @Test
    fun knownForegroundPiSocketOpenTimeoutHidesInputWithoutLosingExactSelection() =
        runBlocking {
            val alphaTerminal = record("t1", 40, foreground = 42)
            val core = DiscoveryCore(listOf(alphaTerminal))
            val catalog = MutableStateFlow(currentInventory("t1"))
            val writes = mutableListOf<String>()
            var timeoutAlpha = false
            withSessions(
                core,
                setOf(42),
                writes = writes,
                openDelay = { pid ->
                    if (pid == 42 && timeoutAlpha) {
                        timeoutAlpha = false
                        awaitCancellation()
                    }
                },
                inventory = catalog,
                timeoutMillis = 16_000,
            ) { client ->
                val alpha = checkNotNull(resolved(client).single().chat)
                val controller = chatController(client)
                val state = controller.state
                assertTrue(controller.selectAgent(alpha.key))
                state.first { it.option?.chat?.key == alpha.key && it.draft?.editable == true }
                val draft = "draft for the foreground Pi"
                assertTrue(controller.editDraft(alpha, draft))
                state.first { it.canSend && it.draft?.text == draft }

                // A changed shell PID forces discovery without changing the foreground Pi key.
                core.records = listOf(record("t1", 41, foreground = 42), record("t2", 50))
                timeoutAlpha = true
                catalog.value = currentInventory("t1", "t2")
                val unverified = state.first { view -> view.sessions.any { it.terminal == alpha.terminal && it.chat == null } }
                assertEquals(InventoryFreshness.CURRENT, unverified.inventoryFreshness)
                assertNull(unverified.draft)
                assertFalse(unverified.canSend)
                assertEquals(SendOutcome.Stale, client.send(alpha, RequestId("unverified-socket"), draft))
                assertTrue(promptWrites(writes).isEmpty())

                (client as DynamicCoreSessions).refresh()
                val recovered = state.first { view -> view.sessions.any { it.chat?.key == alpha.key } }
                assertEquals("The same Pi must recover without another tap", alpha.key, recovered.option?.chat?.key)
                assertEquals(draft, recovered.draft?.text)
                assertTrue(recovered.canSend)
            }
        }

    @Test
    fun actionCanVerifyTwoHealthyAuthenticatedPhasesLongerThanFiveSeconds() =
        runBlocking {
            val clock = ProbeClock()
            val stages = Channel<String>(Channel.UNLIMITED)
            val core = DiscoveryCore(listOf(record("t1", 42)))
            val writes = mutableListOf<String>()
            var opens = 0
            withSessions(
                core,
                setOf(42),
                writes = writes,
                openDelay = {
                    when (++opens) {
                        2 -> {
                            clock.phase(stages, "path", 3_200)
                            clock.phase(stages, "streamlocal", 2_400)
                        }

                        3 -> {
                            clock.phase(stages, "prompt path", 3_600)
                            clock.phase(stages, "prompt streamlocal", 3_700)
                        }
                    }
                },
            ) { client ->
                val alpha = checkNotNull(resolved(client).single().chat)
                val send = async(clock) { client.send(alpha, RequestId("two-healthy-phases"), "one prompt") }
                stages.receive()
                clock.advanceBy(3_200)
                stages.receive()
                clock.advanceBy(2_400)
                assertEquals("prompt path", stages.receive())
                clock.advanceBy(3_600)
                assertEquals("prompt streamlocal", stages.receive())
                clock.advanceBy(3_700)
                assertEquals("Both verification and the healthy prompt reopen fit the action deadline", SendOutcome.Unknown, send.await())
                assertEquals(1, promptWrites(writes).size)
            }
        }

    @Test
    fun startupRequiresBothFreshPhasesBeforePublishingActionableRows() =
        runBlocking {
            val clock = ProbeClock()
            val stages = Channel<String>(Channel.UNLIMITED)
            val core = DiscoveryCore(listOf(record("t1", 42), record("t2", 50)))
            withSessions(
                core,
                setOf(42, 50),
                nowMillis = { clock.now },
                backgroundDispatcher = clock,
                openDelay = { pid ->
                    clock.phase(stages, "path-$pid", 3_200)
                    clock.phase(stages, "streamlocal-$pid", 2_400)
                },
            ) { client ->
                assertEquals(setOf("path-42", "path-50"), setOf(stages.receive(), stages.receive()))
                assertTrue(client.sessions.value.all { it.chat == null })
                clock.advanceBy(3_200)
                assertEquals(setOf("streamlocal-42", "streamlocal-50"), setOf(stages.receive(), stages.receive()))
                clock.advanceBy(1_900)
                assertTrue(client.sessions.value.all { it.chat == null })
                clock.advanceBy(500)
                assertEquals(listOf(42, 50), resolved(client).map { it.chat?.process?.pid })
            }
        }

    @Test
    fun backgroundWholeProbeCannotPublishAfterItsFiniteDeadline() =
        runBlocking {
            val clock = ProbeClock()
            val stages = Channel<String>(Channel.UNLIMITED)
            val core = DiscoveryCore(listOf(record("t1", 42)))
            withSessions(
                core,
                setOf(42),
                nowMillis = { clock.now },
                backgroundDispatcher = clock,
                openDelay = { clock.phase(stages, "hung probe", 10_001) },
            ) { client ->
                assertEquals("hung probe", stages.receive())
                clock.advanceBy(10_000)
                val unavailable = resolved(client).single()
                assertNull(unavailable.chat)
                assertEquals(ChatUnavailableReason.VERIFICATION_UNAVAILABLE, unavailable.chatUnavailableReason)
                clock.advanceBy(1)
                assertNull(
                    client.sessions.value
                        .single()
                        .chat,
                )
            }
        }

    @Test
    fun hungAuthenticatedPhaseFailsClosedBeforeTheWholeActionDeadline() =
        runBlocking {
            val clock = ProbeClock()
            val stages = Channel<String>(Channel.UNLIMITED)
            val core = DiscoveryCore(listOf(record("t1", 42)))
            val writes = mutableListOf<String>()
            var opens = 0
            withSessions(core, setOf(42), writes = writes, nowMillis = { clock.now }, openDelay = {
                if (++opens == 2) {
                    openVerifiedPiSocket(42) { command ->
                        assertEquals(ForegroundConnection.Command.VerifyPiSocketPath(42), command)
                        clock.phase(stages, "hung path verification", 60_000)
                        error("a hung verifier must not finish")
                    }.close()
                }
            }) { client ->
                val alpha = checkNotNull(resolved(client).single().chat)
                val send = async(clock) { client.send(alpha, RequestId("hung-path"), "must not write") }
                assertEquals("hung path verification", stages.receive())
                clock.advanceBy(5_000)
                assertEquals(SendOutcome.Stale, send.await())
                assertTrue(promptWrites(writes).isEmpty())
                assertEquals(2, opens)
            }
        }

    @Test
    fun promptSocketCannotAdmitAfterTheSharedActionDeadline() =
        runBlocking {
            val clock = ProbeClock()
            val stages = Channel<String>(Channel.UNLIMITED)
            val core = DiscoveryCore(listOf(record("t1", 42)))
            val writes = mutableListOf<String>()
            var opens = 0
            withSessions(core, setOf(42), writes = writes, nowMillis = { clock.now }, openDelay = {
                when (++opens) {
                    2 -> {
                        clock.phase(stages, "identity path", 3_200)
                        clock.phase(stages, "identity streamlocal", 2_400)
                    }

                    3 -> {
                        clock.phase(stages, "prompt verifier", 4_700)
                        clock.phase(stages, "prompt streamlocal", 4_701)
                    }
                }
            }) { client ->
                val alpha = checkNotNull(resolved(client).single().chat)
                val send = async(clock) { client.send(alpha, RequestId("expired-admission"), "must not write") }
                assertEquals("identity path", stages.receive())
                clock.advanceBy(3_200)
                assertEquals("identity streamlocal", stages.receive())
                clock.advanceBy(2_400)
                assertEquals("prompt verifier", stages.receive())
                clock.advanceBy(4_700)
                assertEquals("prompt streamlocal", stages.receive())
                clock.advanceBy(4_701)
                assertEquals(SendOutcome.NotAdmitted, send.await())
                assertTrue(promptWrites(writes).isEmpty())
                assertEquals(3, opens)
            }
        }

    @Test
    fun catalogLockContentionCannotKeepAnUnadmittedSendPastItsDeadline() =
        runBlocking {
            val clock = ProbeClock()
            val core = DiscoveryCore(listOf(record("t1", 42)))
            val writes = mutableListOf<String>()
            val opening = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var opens = 0
            withSessions(core, setOf(42), writes = writes, nowMillis = { clock.now }, openDelay = {
                if (++opens == 3) {
                    opening.complete(Unit)
                    release.await()
                }
            }) { client ->
                val alpha = checkNotNull(resolved(client).single().chat)
                val field = DynamicCoreSessions::class.java.getDeclaredField("stateLock").apply { isAccessible = true }
                val lock = field.get(client) as kotlinx.coroutines.sync.Mutex
                val send = async(clock) { client.send(alpha, RequestId("busy-catalog"), "must not be sent") }
                opening.await()
                lock.lock()
                try {
                    release.complete(Unit)
                    yield()
                    assertFalse(send.isCompleted)
                    clock.advanceBy(15_000)
                    assertTrue("Pending Send must return while the admission lock is still held", send.isCompleted)
                    assertEquals(SendOutcome.NotAdmitted, send.await())
                    assertTrue(promptWrites(writes).isEmpty())
                } finally {
                    send.cancel()
                    lock.unlock()
                }
            }
        }

    @Test
    fun longerRecheckStillRejectsAnOldLease() =
        runBlocking {
            val clock = ProbeClock()
            val stages = Channel<String>(Channel.UNLIMITED)
            val core = DiscoveryCore(listOf(record("t1", 42)))
            val writes = mutableListOf<String>()
            var opens = 0
            withSessions(core, setOf(42), writes = writes, nowMillis = { clock.now }, openDelay = {
                if (++opens == 2) {
                    clock.phase(stages, "identity path", 3_200)
                    clock.phase(stages, "identity streamlocal", 2_400)
                }
            }) { client ->
                val alpha = checkNotNull(resolved(client).single().chat)
                val send = async(clock) { client.send(alpha, RequestId("old-lease"), "must not write") }
                assertEquals("identity path", stages.receive())
                clock.advanceBy(3_200)
                assertEquals("identity streamlocal", stages.receive())
                core.failNextTerminalGetFor = "t1"
                (client as DynamicCoreSessions).refresh()
                assertEquals(
                    alpha.key,
                    client.sessions.value
                        .single()
                        .unverifiedChatKey,
                )
                clock.advanceBy(2_400)
                assertEquals(SendOutcome.Stale, send.await())
                assertTrue(promptWrites(writes).isEmpty())
                assertEquals(2, opens)
            }
        }

    @Test
    fun reservedActionDefersNewDuplicateSocketProbesWithoutBlockingBeta() = assertDuplicateDeferred(holdCore = false)

    @Test
    fun reservedActionDefersKnownDuplicateWhileItsFreshCoreListIsPending() = assertDuplicateDeferred(holdCore = true)

    private fun assertDuplicateDeferred(holdCore: Boolean) =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 41, foreground = 42), record("t2", 50)))
            val openingAlpha = CompletableDeferred<Unit>()
            val releaseAlpha = CompletableDeferred<Unit>()
            val writes = mutableListOf<String>()
            var holdNextAlpha = false
            var failShell = false
            var duplicateShellOpens = 0
            withSessions(
                core,
                setOf(42, 50),
                writes = writes,
                openDelay = { pid ->
                    if (pid == 42 && holdNextAlpha) {
                        holdNextAlpha = false
                        openingAlpha.complete(Unit)
                        releaseAlpha.await()
                    } else if (pid == 41 && failShell) {
                        duplicateShellOpens++
                        throw IOException("temporary SDK capacity failure")
                    }
                },
            ) { client ->
                val (a, b) = resolved(client).map { checkNotNull(it.chat) }
                if (holdCore) core.holdNextListSuccess = true else holdNextAlpha = true
                val action = async { client.send(a, RequestId("foreground-alpha"), "Alpha still writes") }
                try {
                    if (holdCore) core.listSuccessHeld.await() else openingAlpha.await()
                    failShell = true
                    (client as DynamicCoreSessions).refresh()
                    assertEquals(0, duplicateShellOpens)
                    assertEquals(
                        a,
                        client.sessions.value
                            .first()
                            .chat,
                    )
                    assertEquals(SendOutcome.Unknown, client.send(b, RequestId("foreground-beta"), "Beta still writes"))
                    failShell = false
                    if (holdCore) core.releaseListSuccess() else releaseAlpha.complete(Unit)
                    assertEquals(SendOutcome.Unknown, action.await())
                    val prompts = promptWrites(writes)
                    assertEquals(2, prompts.size)
                    assertTrue(prompts.first().contains("Beta still writes"))
                    assertTrue(prompts.last().contains("Alpha still writes"))
                } finally {
                    action.cancelAndJoin()
                    releaseAlpha.complete(Unit)
                }
            }
        }

    @Test
    fun alreadyStartedShellProbeStillRevokesAReservedAction() = assertOverlappingSocketFailure(OverlapPublication.None)

    @Test
    fun deferredRefreshDoesNotSupersedeAlreadyStartedShellFailure() = assertOverlappingSocketFailure(OverlapPublication.Deferred)

    @Test
    fun actualNewerVerificationStillSupersedesAlreadyStartedShellFailure() = assertOverlappingSocketFailure(OverlapPublication.Verified)

    private enum class OverlapPublication { None, Deferred, Verified }

    private fun assertOverlappingSocketFailure(publication: OverlapPublication) =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 41, foreground = 42)))
            val shellStarted = CompletableDeferred<Unit>()
            val failShell = CompletableDeferred<Unit>()
            val actionStarted = CompletableDeferred<Unit>()
            val releaseAction = CompletableDeferred<Unit>()
            val writes = mutableListOf<String>()
            var holdShell = false
            var holdAction = false
            var now = 0L
            withSessions(core, setOf(42), writes = writes, nowMillis = { now }, openDelay = { pid ->
                when {
                    pid == 41 && holdShell -> {
                        holdShell = false
                        shellStarted.complete(Unit)
                        failShell.await()
                        throw IOException("already-started probe became unverified")
                    }

                    pid == 42 && holdAction -> {
                        holdAction = false
                        actionStarted.complete(Unit)
                        releaseAction.await()
                    }
                }
            }) { client ->
                val alpha = checkNotNull(resolved(client).single().chat)
                now = 15_000 // Expire the original positive discovery before starting this refresh.
                holdShell = true
                val sessions = client as DynamicCoreSessions
                val refresh = async { sessions.refresh() }
                try {
                    shellStarted.await()
                    holdAction = true
                    val action = async { client.send(alpha, RequestId("overlapping-failure"), "must not be sent") }
                    actionStarted.await()
                    when (publication) {
                        OverlapPublication.None -> {
                            Unit
                        }

                        OverlapPublication.Deferred -> {
                            sessions.refresh()
                            assertEquals(
                                alpha,
                                client.sessions.value
                                    .single()
                                    .chat,
                            )
                        }

                        OverlapPublication.Verified -> {
                            releaseAction.complete(Unit)
                            assertEquals(SendOutcome.Unknown, action.await())
                        }
                    }
                    failShell.complete(Unit)
                    refresh.await()
                    if (publication == OverlapPublication.Verified) {
                        assertEquals(
                            alpha,
                            client.sessions.value
                                .single()
                                .chat,
                        )
                        assertEquals(1, promptWrites(writes).size)
                        return@withSessions
                    }
                    assertEquals(
                        alpha.key,
                        client.sessions.value
                            .single()
                            .unverifiedChatKey,
                    )
                    releaseAction.complete(Unit)
                    assertEquals(SendOutcome.Stale, action.await())
                    assertTrue(promptWrites(writes).isEmpty())
                } finally {
                    failShell.complete(Unit)
                    releaseAction.complete(Unit)
                }
            }
        }

    @Test
    fun changedRootAndForegroundRolesRevokeBeforeAnyNewSocketVerification() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 41, foreground = 42)))
            val actionOpening = CompletableDeferred<Unit>()
            val releaseAction = CompletableDeferred<Unit>()
            val refreshOpening = CompletableDeferred<Unit>()
            val releaseRefresh = CompletableDeferred<Unit>()
            val writes = mutableListOf<String>()
            var piOpens = 0
            withSessions(core, setOf(42), writes = writes, openDelay = { pid ->
                if (pid == 42) {
                    when (++piOpens) {
                        3 -> {
                            actionOpening.complete(Unit)
                            releaseAction.await()
                        }

                        4 -> {
                            refreshOpening.complete(Unit)
                            releaseRefresh.await()
                        }
                    }
                }
            }) { client ->
                val alpha = checkNotNull(resolved(client).single().chat)
                val action = async { client.send(alpha, RequestId("old-foreground-policy"), "must not be sent") }
                try {
                    actionOpening.await() // Send already verified and is opening its prompt socket.
                    core.records = listOf(record("t1", 42, foreground = 41)) // Same PID set, different authority.
                    val refresh = async { (client as DynamicCoreSessions).refresh() }
                    refreshOpening.await()
                    assertNull(
                        "Core already observed the changed root/foreground roles",
                        client.sessions.value
                            .single()
                            .chat,
                    )
                    releaseAction.complete(Unit)
                    assertEquals(SendOutcome.Stale, action.await())
                    assertTrue(promptWrites(writes).isEmpty())
                    releaseRefresh.complete(Unit)
                    refresh.await()
                } finally {
                    releaseAction.complete(Unit)
                    releaseRefresh.complete(Unit)
                }
            }
        }

    @Test
    fun terminalGetStartedAfterVerificationRevokesEvenFromAnOlderRefresh() =
        assertLateCoreReadRevokes(listOf(record("t1", 42, foreground = 41)), ChatUnavailableReason.VERIFICATION_UNAVAILABLE)

    @Test
    fun nonLiveGetStartedAfterVerificationRevokesEvenFromAnOlderRefresh() =
        assertLateCoreReadRevokes(
            listOf(record("t1", 41, foreground = 42).replace("\"state\":\"live\"", "\"state\":\"exited\"")),
            ChatUnavailableReason.INVALID_BINDING,
        )

    @Test
    fun peerGetStartedAfterVerificationRevokesEvenFromAnOlderRefresh() =
        assertLateCoreReadRevokes(
            listOf(record("t1", 41, foreground = 42), record("t2", 50, foreground = 42)),
            ChatUnavailableReason.AMBIGUOUS,
        )

    private fun assertLateCoreReadRevokes(
        updated: List<String>,
        reason: ChatUnavailableReason,
    ) = runBlocking {
        val core = DiscoveryCore(listOf(record("t1", 41, foreground = 42), record("t2", 50)))
        val promptOpening = CompletableDeferred<Unit>()
        val releasePrompt = CompletableDeferred<Unit>()
        val writes = mutableListOf<String>()
        var piOpens = 0
        withSessions(core, setOf(42, 50), writes = writes, openDelay = { pid ->
            if (pid == 42 && ++piOpens == 3) {
                promptOpening.complete(Unit)
                releasePrompt.await()
            }
        }) { client ->
            val alpha = checkNotNull(resolved(client).first().chat)
            val sessions = client as DynamicCoreSessions
            core.holdNextListSuccess = true
            val refresh = async { sessions.refresh() }
            try {
                core.listSuccessHeld.await()
                val action = async { client.send(alpha, RequestId("newer-core-read"), "must not be sent") }
                promptOpening.await()
                core.records = updated + if (updated.size == 1) listOf(record("t2", 50)) else emptyList()
                core.releaseListSuccess()
                refresh.await()
                assertEquals(
                    reason,
                    client.sessions.value
                        .first { it.terminal == alpha.terminal }
                        .chatUnavailableReason,
                )
                releasePrompt.complete(Unit)
                assertEquals(SendOutcome.Stale, action.await())
                assertTrue(promptWrites(writes).isEmpty())
            } finally {
                releasePrompt.complete(Unit)
            }
        }
    }

    @Test
    fun olderChangedRolesGetResponseDoesNotRevokeNewerVerification() = assertOlderCoreResponseDoesNotRevoke(holdRoster = false)

    @Test
    fun olderMissingRosterResponseDoesNotRevokeNewerVerification() = assertOlderCoreResponseDoesNotRevoke(holdRoster = true)

    private fun assertOlderCoreResponseDoesNotRevoke(holdRoster: Boolean) =
        runBlocking {
            val original = record("t1", 41, foreground = 42)
            val core = DiscoveryCore(listOf(original))
            val opening = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val writes = mutableListOf<String>()
            var piOpens = 0
            withSessions(core, setOf(42), writes = writes, openDelay = { pid ->
                if (pid == 42 && ++piOpens == 3) {
                    opening.complete(Unit)
                    release.await()
                }
            }) { client ->
                val alpha = checkNotNull(resolved(client).single().chat)
                if (holdRoster) {
                    core.records = emptyList()
                    core.holdNextListSuccess = true
                } else {
                    core.records = listOf(record("t1", 42, foreground = 41))
                    core.holdNextTerminalGetSuccessFor = "t1"
                }
                val older = async { (client as DynamicCoreSessions).refresh() }
                try {
                    if (holdRoster) core.listSuccessHeld.await() else core.terminalGetSuccessHeld.await()
                    core.records = listOf(original)
                    val action = async { client.send(alpha, RequestId("verified-after-older-rpc"), "send once") }
                    opening.await()
                    if (holdRoster) core.releaseListSuccess() else core.releaseTerminalGetSuccess()
                    older.await()
                    assertEquals(
                        alpha,
                        client.sessions.value
                            .single()
                            .chat,
                    )
                    release.complete(Unit)
                    assertEquals(SendOutcome.Unknown, action.await())
                    assertEquals(1, promptWrites(writes).size)
                } finally {
                    release.complete(Unit)
                }
            }
        }

    @Test
    fun ordinaryCoreRemovalRevokesReservationBeforeAnUnrelatedSocketProbeFinishes() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42), record("t2", 50)))
            val alphaOpening = CompletableDeferred<Unit>()
            val releaseAlpha = CompletableDeferred<Unit>()
            val betaOpening = CompletableDeferred<Unit>()
            val releaseBeta = CompletableDeferred<Unit>()
            val writes = mutableListOf<String>()
            var hold = 0
            withSessions(core, setOf(42, 50), writes = writes, openDelay = { pid ->
                if (pid == hold) {
                    hold = 0
                    if (pid == 42) {
                        alphaOpening.complete(Unit)
                        releaseAlpha.await()
                    } else {
                        betaOpening.complete(Unit)
                        releaseBeta.await()
                    }
                }
            }) { client ->
                val alpha = checkNotNull(resolved(client).first().chat)
                hold = 42
                val action = async { client.send(alpha, RequestId("absent-alpha"), "must not be sent") }
                alphaOpening.await()
                try {
                    core.records = listOf(record("t2", 50, foreground = 51))
                    hold = 50
                    val refresh = async { (client as DynamicCoreSessions).refresh() }
                    betaOpening.await()
                    assertTrue(client.sessions.value.none { it.terminal == alpha.terminal })
                    releaseAlpha.complete(Unit)
                    assertEquals(SendOutcome.Stale, action.await())
                    assertTrue(promptWrites(writes).isEmpty())
                    releaseBeta.complete(Unit)
                    refresh.await()
                } finally {
                    releaseAlpha.complete(Unit)
                    releaseBeta.complete(Unit)
                }
            }
        }

    @Test
    fun cancellationReleasesDeferralAndRequestsRefresh() = assertDeferralReleased(expire = false)

    @Test
    fun expiryReleasesDeferralAndRequestsRefresh() = assertDeferralReleased(expire = true)

    private fun assertDeferralReleased(expire: Boolean) =
        runBlocking {
            val clock = ProbeClock()
            val core = DiscoveryCore(listOf(record("t1", 42)))
            val actionOpening = CompletableDeferred<Unit>()
            val followUp = CompletableDeferred<Unit>()
            val writes = mutableListOf<String>()
            var opens = 0
            withSessions(core, setOf(42), writes = writes, nowMillis = { clock.now }, openDelay = {
                when (++opens) {
                    2 -> {
                        actionOpening.complete(Unit)
                        awaitCancellation()
                    }

                    3 -> {
                        followUp.complete(Unit)
                    }
                }
            }) { client ->
                val alpha = checkNotNull(resolved(client).single().chat)
                val action = async(clock) { client.send(alpha, RequestId("release-reservation"), "must not be sent") }
                try {
                    actionOpening.await()
                    (client as DynamicCoreSessions).refresh()
                    assertEquals(2, opens)
                    if (expire) {
                        clock.advanceBy(15_000)
                        assertEquals(SendOutcome.NotAdmitted, action.await())
                    } else {
                        action.cancelAndJoin()
                    }
                    withTimeout(2_000) { followUp.await() }
                    assertTrue(promptWrites(writes).isEmpty())
                } finally {
                    action.cancelAndJoin()
                }
            }
        }

    @Test
    fun knownPiSocketTimeoutRevokesSendBeforeTheShellProbeFinishes() = assertKnownPiRevokesSendBeforeTheShellProbeFinishes(absent = false)

    @Test
    fun knownPiSocketAbsenceRevokesSendBeforeTheShellProbeFinishes() = assertKnownPiRevokesSendBeforeTheShellProbeFinishes(absent = true)

    private fun assertKnownPiRevokesSendBeforeTheShellProbeFinishes(absent: Boolean) =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42)))
            val writes = mutableListOf<String>()
            val sendOpening = CompletableDeferred<Unit>()
            val releaseSend = CompletableDeferred<Unit>()
            val shellOpening = CompletableDeferred<Unit>()
            val releaseShell = CompletableDeferred<Unit>()
            val piUnverified = CompletableDeferred<Unit>()
            var sendOpens = 0
            var failPi = false
            withSessions(
                core,
                setOf(42),
                writes = writes,
                openDelay = { pid ->
                    when {
                        pid == 41 -> {
                            shellOpening.complete(Unit)
                            withContext(NonCancellable) { releaseShell.await() }
                        }

                        pid == 42 && failPi -> {
                            failPi = false
                            try {
                                if (absent) throw PiSocketAbsent()
                                awaitCancellation()
                            } finally {
                                piUnverified.complete(Unit)
                            }
                        }

                        pid == 42 && sendOpens > 0 -> {
                            if (--sendOpens == 0) {
                                sendOpening.complete(Unit)
                                releaseSend.await()
                            }
                        }
                    }
                },
                inventory = MutableStateFlow(currentInventory("t1")),
            ) { client ->
                val alpha = checkNotNull(resolved(client).single().chat)
                val sessions = client as DynamicCoreSessions
                sendOpens = 2 // Hold the prompt socket, after Send's identity probe.
                val send = async { sessions.send(alpha, RequestId("older-send"), "must not reach Pi") }
                try {
                    sendOpening.await()
                    core.records = listOf(record("t1", 41, foreground = 42))
                    failPi = true
                    val refresh = async { sessions.refresh() }
                    shellOpening.await()
                    piUnverified.await()
                    yield() // Let the failure unwind from the socket opener to discovery.
                    assertFalse(refresh.isCompleted)
                    releaseSend.complete(Unit)
                    val outcome = send.await()
                    assertFalse("The shell probe must still be held at Send admission", refresh.isCompleted)
                    assertTrue("No prompt may be written after losing verification of the known Pi", promptWrites(writes).isEmpty())
                    assertEquals(SendOutcome.Stale, outcome)
                    val pending = client.sessions.value.single()
                    assertNull(pending.chat)
                    assertEquals(alpha.key, pending.unverifiedChatKey)
                    if (absent) {
                        releaseShell.complete(Unit)
                        refresh.await()
                        val unavailable = client.sessions.value.single()
                        assertEquals(ChatUnavailableReason.EXTENSION_OR_FORWARDING, unavailable.chatUnavailableReason)
                        assertNull(unavailable.unverifiedChatKey)
                    }
                } finally {
                    releaseShell.complete(Unit)
                    releaseSend.complete(Unit)
                }
            }
        }

    @Test
    fun currentInventoryOmissionCannotBeUndoneByAnInFlightPiProbeOrOldSelection() =
        runBlocking {
            val catalog = MutableStateFlow(currentInventory("t1"))
            val core = DiscoveryCore(listOf(record("t1", 42)))
            val probeStarted = CompletableDeferred<Unit>()
            val releaseProbe = CompletableDeferred<Unit>()
            val writes = mutableListOf<String>()
            withSessions(
                core,
                setOf(42, 43),
                writes,
                openDelay = { pid ->
                    if (pid == 43) {
                        probeStarted.complete(Unit)
                        releaseProbe.await()
                    }
                },
                inventory = catalog,
            ) { client ->
                val pi = checkNotNull(resolved(client).single().chat)
                core.records = listOf(record("t1", 43))
                val refresh = async { (client as DynamicCoreSessions).refresh() }
                probeStarted.await()

                catalog.value = currentInventory()
                client.sessions.first { it.isEmpty() }
                releaseProbe.complete(Unit)
                refresh.await()
                assertTrue(client.sessions.value.isEmpty())

                core.records = listOf(record("t1", 42))
                assertEquals(SendOutcome.Stale, client.send(pi, RequestId("removed"), "do not send"))
                assertTrue(client.sessions.value.isEmpty())
                assertTrue(promptWrites(writes).isEmpty())
            }
        }

    @Test
    fun scopedSendCannotWriteAfterWatchOmitsTargetDuringMembershipRead() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42)))
            core.document =
                """{"spaces":[{"id":"s1","name":"Work","tabs":[{"id":"t","name":"Chat","root":
                    {"id":"p","type":"block","content":{"terminal":"t1"}}}]}]}"""
            val catalog = MutableStateFlow(currentInventory("t1"))
            val writes = mutableListOf<String>()
            withSessions(core, setOf(42), writes = writes, inventory = catalog) { client ->
                val pi = checkNotNull(resolved(client).single().chat)
                core.documentHangs = true
                val pending = async { client.sendInSpace("s1", pi, RequestId("removed"), "do not send") }
                withTimeout(2_000) { core.documentHeld.await() }
                catalog.value = currentInventory()
                client.sessions.first { it.isEmpty() }

                core.releaseDocument()
                withTimeout(2_000) { pending.await() }
                assertEquals(
                    "No prompt may cross the bridge after the catalog retires the target",
                    emptyList<String>(),
                    promptWrites(writes),
                )
                assertTrue(client.sessions.value.isEmpty())
            }
        }

    @Test
    fun removedWatchRowCannotDispatchFromASocketThatWasStillOpening() = openingSendRejectsUnverifiedTarget(remove = true)

    @Test
    fun failedTerminalGetCannotDispatchFromASocketThatWasStillOpening() = openingSendRejectsUnverifiedTarget(remove = false)

    private fun openingSendRejectsUnverifiedTarget(remove: Boolean) =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42)))
            core.document =
                """{"spaces":[{"id":"s1","name":"Work","tabs":[{"id":"t","name":"Chat","root":
                    {"id":"p","type":"block","content":{"terminal":"t1"}}}]}]}"""
            val catalog = MutableStateFlow(currentInventory("t1"))
            val socketOpening = CompletableDeferred<Unit>()
            val openSocket = CompletableDeferred<Unit>()
            val writes = mutableListOf<String>()
            withSessions(
                core,
                setOf(42),
                writes = writes,
                openDelay = {
                    if (core.documentHeld.isCompleted) {
                        socketOpening.complete(Unit)
                        openSocket.await()
                    }
                },
                inventory = catalog,
            ) { client ->
                val pi = checkNotNull(resolved(client).single().chat)
                core.documentHangs = true
                val pending = async { client.sendInSpace("s1", pi, RequestId("removed"), "do not send") }
                withTimeout(2_000) { core.documentHeld.await() }
                core.releaseDocument()
                withTimeout(2_000) { socketOpening.await() }

                if (remove) {
                    catalog.value = currentInventory()
                    client.sessions.first { it.isEmpty() }
                } else {
                    core.failNextTerminalGetFor = pi.terminal.id.value
                    (client as DynamicCoreSessions).refresh()
                    assertEquals(InventoryFreshness.CURRENT, client.inventoryFreshness.value)
                    val unverified = client.sessions.value.single()
                    assertNull(unverified.chat)
                }
                openSocket.complete(Unit)
                assertEquals(SendOutcome.Stale, withTimeout(2_000) { pending.await() })
                assertEquals(emptyList<String>(), promptWrites(writes))
            }
        }

    @Test
    fun olderSendProbeCannotRestoreBindingAfterBackgroundVerificationFails() = olderSendProbeIsRevoked(removeAndReturn = false)

    @Test
    fun olderSendProbeStaysRevokedAfterRemovedExactIdentityReturns() = olderSendProbeIsRevoked(removeAndReturn = true)

    private fun olderSendProbeIsRevoked(removeAndReturn: Boolean) =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42)))
            val catalog = MutableStateFlow(currentInventory("t1"))
            val probeStarted = CompletableDeferred<Unit>()
            val releaseProbe = CompletableDeferred<Unit>()
            val writes = mutableListOf<String>()
            var holdProbe = false
            withSessions(
                core,
                setOf(42),
                writes = writes,
                openDelay = {
                    if (holdProbe) {
                        holdProbe = false
                        probeStarted.complete(Unit)
                        releaseProbe.await()
                    }
                },
                inventory = catalog,
            ) { client ->
                val alpha = checkNotNull(resolved(client).single().chat)
                holdProbe = true
                val send = async { client.send(alpha, RequestId("older-probe"), "do not send") }
                probeStarted.await()

                val latest =
                    if (removeAndReturn) {
                        catalog.value = currentInventory()
                        client.sessions.first { it.isEmpty() }
                        catalog.value = currentInventory(alpha.terminal.id.value)
                        client.sessions.first { options -> options.any { it.chat == alpha } }.single()
                    } else {
                        core.failNextTerminalGetFor = alpha.terminal.id.value
                        (client as DynamicCoreSessions).refresh()
                        client.sessions.value.single().also {
                            assertNull(it.chat)
                            assertEquals(alpha.key, it.unverifiedChatKey)
                        }
                    }
                releaseProbe.complete(Unit)

                val outcome = send.await()
                assertEquals("The older probe must not overwrite the latest catalog entry", latest, client.sessions.value.single())
                assertTrue("The older probe must not write a prompt", promptWrites(writes).isEmpty())
                assertEquals(SendOutcome.Stale, outcome)
            }
        }

    @Test
    fun failedGetRevokesAnOlderSendBeforeRefreshWaitsForAPeerBridge() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42), record("t2", 50)))
            val catalog = MutableStateFlow(currentInventory("t1", "t2"))
            val alphaProbing = CompletableDeferred<Unit>()
            val releaseAlpha = CompletableDeferred<Unit>()
            val betaProbing = CompletableDeferred<Unit>()
            val releaseBeta = CompletableDeferred<Unit>()
            val writes = mutableListOf<String>()
            var heldPid = 0
            withSessions(
                core,
                setOf(42, 50),
                writes = writes,
                openDelay = { pid ->
                    if (pid == heldPid) {
                        heldPid = 0
                        if (pid == 42) {
                            alphaProbing.complete(Unit)
                            releaseAlpha.await()
                        } else {
                            betaProbing.complete(Unit)
                            releaseBeta.await()
                        }
                    }
                },
                inventory = catalog,
            ) { client ->
                val (alpha, beta) = resolved(client).map { checkNotNull(it.chat) }
                val sessions = client as DynamicCoreSessions
                heldPid = 42
                val olderSend = async { sessions.send(alpha, RequestId("older-alpha"), "do not send to Alpha") }
                alphaProbing.await()

                core.failNextTerminalGetFor = alpha.terminal.id.value
                core.records = listOf(record("t1", 42), record("t2", 50, foreground = 51))
                heldPid = 50
                val background = async { sessions.refresh() }
                betaProbing.await()
                assertEquals(SendOutcome.Unknown, sessions.send(beta, RequestId("beta"), "Beta's prompt"))
                releaseAlpha.complete(Unit)

                val outcome = olderSend.await()
                val prompts =
                    promptWrites(writes).map {
                        val prompt = Json.parseToJsonElement(it).jsonObject
                        prompt.getValue("text").jsonPrimitive.content
                    }
                assertEquals("Only the unrelated verified Send may write", listOf("Beta's prompt"), prompts)
                assertEquals(SendOutcome.Stale, outcome)
                val unverified = sessions.sessions.value.first { it.terminal == alpha.terminal }
                assertNull(unverified.chat)
                assertEquals(alpha.key, unverified.unverifiedChatKey)
                releaseBeta.complete(Unit)
                background.await()
            }
        }

    @Test
    fun delayedGetFailureCannotRevokeNewerVerificationOfTheSameLeaf() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42)))
            val catalog = MutableStateFlow(CoreInventory(null, InventoryFreshness.UNKNOWN))
            val clock = ProbeClock()
            var probes = 0
            withSessions(
                core,
                setOf(42),
                beforeOpen = { probes += 1 },
                // Activity-bearing identities are sampled afresh, not reused from the positive cache.
                identityActivity = { JsonPrimitive("idle") },
                inventory = catalog,
                backgroundDispatcher = clock,
            ) { client ->
                // Wake the startup sampler once, then reserve the other refreshes for this test.
                catalog.value = currentInventory("t1")
                val verified = resolved(client).single()
                assertEquals(1, probes)
                val sessions = client as DynamicCoreSessions
                core.failNextTerminalGetFor = "t1"
                core.holdNextTerminalGetFailure = true
                val older = async { sessions.refresh() }
                core.terminalGetFailureHeld.await()

                sessions.refresh()
                assertEquals("The newer refresh must verify Pi again", 2, probes)
                core.releaseTerminalGetFailure()
                older.await()
                assertEquals(verified, sessions.sessions.value.single())
            }
        }

    @Test
    fun unchangedRefreshAndPeerSendDoNotRevokeAnOlderSendProbe() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42), record("t2", 50)))
            val catalog = MutableStateFlow(currentInventory("t1", "t2"))
            val probeStarted = CompletableDeferred<Unit>()
            val releaseProbe = CompletableDeferred<Unit>()
            val writes = mutableListOf<String>()
            var holdAlpha = false
            withSessions(
                core,
                setOf(42, 50),
                writes = writes,
                openDelay = { pid ->
                    if (pid == 42 && holdAlpha) {
                        holdAlpha = false
                        probeStarted.complete(Unit)
                        releaseProbe.await()
                    }
                },
                inventory = catalog,
            ) { client ->
                val (alpha, beta) = resolved(client).map { checkNotNull(it.chat) }
                holdAlpha = true
                val alphaSend = async { client.send(alpha, RequestId("alpha"), "Alpha's prompt") }
                probeStarted.await()
                (client as DynamicCoreSessions).refresh()
                assertEquals(SendOutcome.Unknown, client.send(beta, RequestId("beta"), "Beta's prompt"))
                releaseProbe.complete(Unit)
                assertEquals(SendOutcome.Unknown, alphaSend.await())
                val prompts = promptWrites(writes).map { Json.parseToJsonElement(it).jsonObject }
                val recipients =
                    prompts.map {
                        val expected = it.getValue("expected").jsonObject
                        expected.getValue("pid").jsonPrimitive.content
                    }
                val texts = prompts.map { it.getValue("text").jsonPrimitive.content }
                assertEquals(listOf("50" to "Beta's prompt", "42" to "Alpha's prompt"), recipients.zip(texts))
            }
        }

    @Test
    fun failedPeerTerminalGetBlocksSendWithoutLosingExactAgentSelection() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42), record("t2", 50)))
            val catalog = MutableStateFlow(CoreInventory(null, InventoryFreshness.UNKNOWN))
            val writes = mutableListOf<String>()
            val clock = ProbeClock()
            withSessions(core, setOf(42, 50), writes = writes, inventory = catalog, backgroundDispatcher = clock) { client ->
                // Start with no current inventory so the startup refresh parks without sampling.
                // Publishing now wakes it once; the frozen clock prevents a periodic second sample.
                catalog.value = currentInventory("t1", "t2")
                val (alpha, beta) = resolved(client).map { checkNotNull(it.chat) }
                val controller = chatController(client)
                val state = controller.state
                assertTrue(controller.selectAgent(alpha.key))
                state.first { it.option?.chat?.key == alpha.key && it.draft?.editable == true }
                val draft = "keep Alpha's draft"
                assertTrue(controller.editDraft(alpha, draft))
                state.first { it.canSend && it.draft?.text == draft }

                core.failNextTerminalGetFor = beta.terminal.id.value
                assertEquals(SendOutcome.Stale, client.send(alpha, RequestId("peer-unverified"), draft))
                assertNull("Send revalidation must consume the peer error", core.failNextTerminalGetFor)
                val unverified = state.first { view -> view.sessions.any { it.terminal == alpha.terminal && it.chat == null } }
                assertFalse(unverified.canSend)
                assertNull(unverified.draft)
                assertTrue(promptWrites(writes).isEmpty())

                (client as DynamicCoreSessions).refresh()
                val recovered = state.first { view -> view.sessions.any { it.chat?.key == alpha.key } }
                assertEquals("A temporary peer failure must not close Alpha's exact route", alpha.key, recovered.option?.chat?.key)
                assertEquals(draft, recovered.draft?.text)
                assertTrue(recovered.canSend)
            }
        }

    @Test
    fun discoveryTrustFailureDoesNotInvalidateSuccessfulListOrLayout() =
        runBlocking {
            val core = DiscoveryCore(listOf(recordWithStatus("t1", 42, "working", "pi")))
            var blocked = false
            withSessions(core, setOf(42, 43), beforeOpen = {
                if (blocked) throw HostTrustFailure(HostTrustFailure.Reason.entries.first())
            }) { client ->
                assertTrue(resolved(client).single().coreWorking)
                withTimeout(2_000) { client.layout.first { it.current } }
                core.records = listOf(recordWithStatus("t1", 43, "working", "pi"))
                blocked = true
                val result = runCatching { (client as DynamicCoreSessions).refresh() }
                assertTrue(result.exceptionOrNull() is HostTrustFailure)
                val option = client.sessions.value.single()
                assertTrue(option.coreWorking)
                assertTrue(client.layout.value.current)
            }
        }

    @Test
    fun currentListFailureClearsWorkingAfterLocalReconnect() =
        runBlocking {
            val core = DiscoveryCore(listOf(recordWithStatus("t1", 42, "working", "pi")))
            withSessions(core, setOf(42)) { client ->
                val working = resolved(client).single()
                assertTrue(working.coreWorking)
                core.holdNextListFailure = true
                val refresh = async { runCatching { (client as DynamicCoreSessions).refresh() } }
                withTimeout(2_000) { core.listFailureHeld.await() }
                try {
                    client.reconnect(checkNotNull(working.chat))
                } finally {
                    core.releaseListFailure()
                }
                assertTrue(withTimeout(2_000) { refresh.await() }.isFailure)
                val cleared = client.sessions.value.single()
                assertFalse("A current list failure must clear stale working status", cleared.coreWorking)
                assertEquals(working.chat, cleared.chat)
            }
        }

    @Test
    fun currentListSuccessUpdatesWorkingAndLayoutAfterLocalReconnect() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42)))
            withSessions(core, setOf(42)) { client ->
                val initial = resolved(client).single()
                assertFalse(initial.coreWorking)
                withTimeout(2_000) { client.layout.first { it.current } }
                core.records = listOf(recordWithStatus("t1", 42, "working", "pi"))
                core.document = """{"spaces":[{"id":"s1","name":"Updated","tabs":[]}]}"""
                core.holdNextListSuccess = true
                val refresh = async { (client as DynamicCoreSessions).refresh() }
                withTimeout(2_000) { core.listSuccessHeld.await() }
                try {
                    client.reconnect(checkNotNull(initial.chat))
                } finally {
                    core.releaseListSuccess()
                }
                withTimeout(2_000) { refresh.await() }
                val updated = client.sessions.value.single()
                assertTrue(updated.coreWorking)
                assertEquals(initial.chat, updated.chat)
                withTimeout(2_000) {
                    client.layout.first {
                        it.current &&
                            it.snapshot
                                ?.spaces
                                ?.singleOrNull()
                                ?.name == "Updated"
                    }
                }
            }
        }

    @Test
    fun olderListSuccessCannotRestoreWorkingAfterNewerFailure() =
        runBlocking {
            val core = DiscoveryCore(listOf(recordWithStatus("t1", 42, "working", "pi")))
            withSessions(core, setOf(42)) { client ->
                assertTrue(resolved(client).single().coreWorking)
                core.holdNextListSuccess = true
                val older = async { (client as DynamicCoreSessions).refresh() }
                withTimeout(2_000) { core.listSuccessHeld.await() }
                try {
                    core.listUnavailable = true
                    assertTrue(runCatching { (client as DynamicCoreSessions).refresh() }.isFailure)
                    val cleared = client.sessions.value.single()
                    assertFalse(cleared.coreWorking)
                } finally {
                    core.listUnavailable = false
                    core.releaseListSuccess()
                }
                withTimeout(2_000) { older.await() }
                val cleared = client.sessions.value.single()
                assertFalse(cleared.coreWorking)
            }
        }

    @Test
    fun oldWorkingStatusCannotReturnAfterWatchReportsStaleThenCurrent() =
        runBlocking {
            val core = DiscoveryCore(listOf(recordWithStatus("t1", 42, "working", "pi")))
            val catalog = MutableStateFlow(currentInventory("t1"))
            withSessions(core, setOf(42), inventory = catalog) { client ->
                assertTrue(resolved(client).single().coreWorking)
                core.holdNextListSuccess = true
                val older = async { (client as DynamicCoreSessions).refresh() }
                withTimeout(2_000) { core.listSuccessHeld.await() }

                catalog.value = CoreInventory(freshness = InventoryFreshness.STALE)
                client.inventoryFreshness.first { it == InventoryFreshness.STALE }
                assertFalse(
                    client.sessions.value
                        .single()
                        .coreWorking,
                )
                core.records = listOf(record("t1", 42))
                catalog.value = currentInventory("t1")
                client.inventoryFreshness.first { it == InventoryFreshness.CURRENT }

                core.releaseListSuccess()
                older.await()
                assertFalse(
                    "Old status must not restore Working after watcher invalidation",
                    client.sessions.value
                        .single()
                        .coreWorking,
                )
            }
        }

    @Test
    fun staleRefreshFailureCannotClearNewerWorkingStatus() =
        runBlocking {
            val core = DiscoveryCore(listOf(recordWithStatus("t1", 42, "working", "pi")))
            withSessions(core, setOf(42)) { client ->
                assertTrue(resolved(client).single().coreWorking)
                val dynamic = client as DynamicCoreSessions
                core.holdNextListFailure = true
                val older = async { runCatching { dynamic.refresh() } }
                withTimeout(2_000) { core.listFailureHeld.await() }
                try {
                    dynamic.refresh()
                    assertTrue(
                        client.sessions.value
                            .single()
                            .coreWorking,
                    )
                } finally {
                    core.releaseListFailure()
                }
                assertTrue(withTimeout(2_000) { older.await() }.isFailure)
                assertTrue(
                    client.sessions.value
                        .single()
                        .coreWorking,
                )
            }
        }

    @Test
    fun coreWorkingTracksDistinctPiRowsAndRemovesMissingRow() =
        runBlocking {
            val core = DiscoveryCore(listOf(recordWithStatus("t1", 42, "working", "pi"), record("t2", 50)))
            withSessions(core, setOf(42, 50)) { client ->
                val initial = resolved(client).associateBy { it.terminal.id.value }
                assertEquals(setOf("t1", "t2"), initial.keys)
                assertEquals(live("t1", 42), initial.getValue("t1").chat)
                assertEquals(live("t2", 50), initial.getValue("t2").chat)
                assertTrue(initial.getValue("t1").coreWorking)
                assertFalse(initial.getValue("t2").coreWorking)

                core.records = listOf(record("t1", 42), recordWithStatus("t2", 50, "working", "pi"))
                (client as DynamicCoreSessions).refresh()
                val swapped = client.sessions.value.associateBy { it.terminal.id.value }
                assertEquals(setOf("t1", "t2"), swapped.keys)
                assertFalse(swapped.getValue("t1").coreWorking)
                assertTrue(swapped.getValue("t2").coreWorking)
                assertEquals(initial.getValue("t1").chat, swapped.getValue("t1").chat)
                assertEquals(initial.getValue("t2").chat, swapped.getValue("t2").chat)

                core.records = listOf(record("t1", 42))
                client.refresh()
                val remaining = client.sessions.value.single()
                assertEquals(live("t1", 42), remaining.chat)
                assertFalse(remaining.coreWorking)
            }
        }

    @Test
    fun discoversDirectAndForegroundPiProcesses() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42), record("t2", 50, 51)))
            withSessions(core, setOf(42, 51)) { client ->
                val options = resolved(client)
                assertEquals(live("t1", 42), options[0].chat)
                assertEquals(live("t2", 51), options[1].chat)
            }
        }

    @Test
    fun localTerminalIdContainingLettersBinds() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1b", 42)))
            withSessions(core, setOf(42)) { client ->
                assertEquals(live("t1b", 42), resolved(client).single().chat)
            }
        }

    @Test
    fun remoteAndInvalidTerminalsAreNotBound() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("peer/t1", 42), record("t2", 0)))
            withSessions(core, setOf(42)) { client ->
                assertEquals(
                    listOf(ChatUnavailableReason.REMOTE_MACHINE, ChatUnavailableReason.INVALID_BINDING),
                    resolved(client).map { it.chatUnavailableReason },
                )
            }
        }

    @Test
    fun sharedPidAndMultipleAttachmentsAreAmbiguous() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42), record("t2", 42), record("t3", 50, 51)))
            withSessions(core, setOf(42, 50, 51)) { client ->
                assertEquals(List(3) { ChatUnavailableReason.AMBIGUOUS }, resolved(client).map { it.chatUnavailableReason })
            }
        }

    @Test
    fun competingTimeoutBlocksAValidCandidate() =
        runBlocking {
            val clock = ProbeClock()
            val stages = Channel<String>(Channel.UNLIMITED)
            val core = DiscoveryCore(listOf(record("t1", 50, 51)))
            withSessions(
                core,
                setOf(50, 51),
                openDelay = { if (it == 51) clock.phase(stages, "hung competing Pi", 60_000) },
                nowMillis = { clock.now },
                backgroundDispatcher = clock,
            ) { client ->
                assertEquals("hung competing Pi", stages.receive())
                clock.advanceBy(10_000)
                val option = resolved(client).single()
                assertNull(option.chat)
                assertEquals(ChatUnavailableReason.VERIFICATION_UNAVAILABLE, option.chatUnavailableReason)
            }
        }

    @Test
    fun unverifiedCompetitorBlocksSendUntilFreshVerification() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 50, 51)))
            val writes = mutableListOf<String>()
            var failShell = false
            withSessions(
                core,
                setOf(51),
                writes = writes,
                openDelay = { pid -> if (pid == 50 && failShell) throw IOException("transient SSH open failure") },
            ) { client ->
                val known = checkNotNull(resolved(client).single().chat)
                failShell = true
                assertEquals(SendOutcome.Stale, client.send(known, RequestId("uncertain-competitor"), "must not write"))
                assertTrue(promptWrites(writes).isEmpty())
                val unverified = client.sessions.value.single()
                assertEquals(ChatUnavailableReason.VERIFICATION_UNAVAILABLE, unverified.chatUnavailableReason)
                assertNull(unverified.chat)
                assertEquals(known.key, unverified.unverifiedChatKey)
                failShell = false
                (client as DynamicCoreSessions).refresh()
                assertEquals(
                    known,
                    client.sessions.value
                        .single()
                        .chat,
                )
            }
        }

    @Test
    fun foregroundCandidateRequestsForegroundCheckOnPrompt() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 50, 51)))
            val writes = mutableListOf<String>()
            withSessions(core, setOf(51), writes = writes) { client ->
                val session = checkNotNull(resolved(client).single().chat)
                assertEquals(SendOutcome.Unknown, client.send(session, RequestId("request"), "hello"))
                val prompt = Json.parseToJsonElement(promptWrites(writes).single()).jsonObject
                assertEquals("true", prompt.getValue("requireForeground").jsonPrimitive.content)
            }
        }

    @Test
    fun competingMismatchedIdentityBlocksAValidCandidate() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 50, 51)))
            withSessions(core, setOf(50, 51), identityPid = { if (it == 51) 999 else it }) { client ->
                val option = resolved(client).single()
                assertNull(option.chat)
                assertEquals(ChatUnavailableReason.INVALID_BINDING, option.chatUnavailableReason)
            }
        }

    @Test
    fun sendRevalidatesAndRejectsAnOldProcessIdentity() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42)))
            val available = mutableSetOf(42)
            val writes = mutableListOf<String>()
            withSessions(core, available, writes = writes) { client ->
                val session = checkNotNull(resolved(client).single().chat)
                core.records = listOf(record("t1", 43))
                available.add(43)
                assertEquals(SendOutcome.Stale, client.send(session, RequestId("request"), "hello"))
                assertEquals(emptyList<String>(), promptWrites(writes))
                assertEquals(emptyMap<ChatSessionKey, ChatRun>(), client.runs.value)
                assertEquals(
                    live("t1", 43),
                    client.sessions.value
                        .single()
                        .chat,
                )
            }
        }

    @Test
    fun sendRejectsSocketOwnedByAnotherTerminalDespiteUnchangedCoreSample() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42)))
            val writes = mutableListOf<String>()
            var socketTerminal = "t1"
            withSessions(core, setOf(42), writes = writes, identityTerminal = { socketTerminal }) { client ->
                val session = checkNotNull(resolved(client).single().chat)
                socketTerminal = "t2"
                assertEquals(SendOutcome.Stale, client.send(session, RequestId("request"), "hello"))
                assertEquals(emptyList<String>(), promptWrites(writes))
                assertEquals(emptyMap<ChatSessionKey, ChatRun>(), client.runs.value)
            }
        }

    @Test
    fun freshCoreCollisionPreventsSelectedSendBeforeBackgroundRefresh() = confirmedCollisionBlocksSend(peerLookupFails = false)

    @Test
    fun failedPeerLookupDoesNotHideAConfirmedCollision() = confirmedCollisionBlocksSend(peerLookupFails = true)

    private fun confirmedCollisionBlocksSend(peerLookupFails: Boolean) =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42)))
            val writes = mutableListOf<String>()
            withSessions(core, setOf(42), writes = writes) { client ->
                val original = checkNotNull(resolved(client).single().chat)
                core.records = core.records + record("t2", 42)
                if (peerLookupFails) {
                    core.records = core.records + record("t3", 50)
                    core.failNextTerminalGetFor = "t3"
                }

                assertEquals(SendOutcome.Stale, client.send(original, RequestId("request"), "hello"))
                val unavailable = client.sessions.value.single()
                assertEquals(ChatUnavailableReason.AMBIGUOUS, unavailable.chatUnavailableReason)
                assertNull(unavailable.unverifiedChatKey)
                assertEquals(emptyList<String>(), promptWrites(writes))
            }
        }

    @Test
    fun sendPropagatesTrustFailureDuringRevalidation() =
        runBlocking {
            for (reason in HostTrustFailure.Reason.entries) {
                val core = DiscoveryCore(listOf(record("t1", 42)))
                var blocked = false
                val writes = mutableListOf<String>()
                withSessions(core, setOf(42), writes, { if (blocked) throw HostTrustFailure(reason) }) { client ->
                    val session = checkNotNull(resolved(client).single().chat)
                    blocked = true
                    try {
                        client.send(session, RequestId("request"), "hello")
                        fail("Expected host trust failure")
                    } catch (failure: HostTrustFailure) {
                        assertEquals(reason, failure.reason)
                    }
                    assertEquals(
                        session,
                        client.sessions.value
                            .single()
                            .chat,
                    )
                    assertEquals(emptyMap<ChatSessionKey, ChatRun>(), client.runs.value)
                    assertEquals(emptyList<String>(), promptWrites(writes))
                }
            }
        }

    @Test
    fun interruptedRunSurvivesDisappearanceAndDoesNotBlockAnotherSession() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42), record("t2", 50)))
            val writes = mutableListOf<String>()
            var startTicks = "100"
            withSessions(core, setOf(42, 50), writes = writes, identityStartTicks = { startTicks }) { client ->
                val options = resolved(client)
                val a = checkNotNull(options[0].chat)
                val b = checkNotNull(options[1].chat)
                val requestA = RequestId("request-a")
                val requestB = RequestId("request-b")
                assertEquals(SendOutcome.Unknown, client.send(a, requestA, "prompt a"))
                val interruptedA = ChatRun.Interrupted(a, requestA, ChatText(""))
                assertEquals(interruptedA, client.runs.value[a.key])

                core.records = listOf(record("t2", 50))
                assertEquals(SendOutcome.Unknown, client.send(b, requestB, "prompt b"))
                assertEquals(interruptedA, client.runs.value[a.key])
                assertEquals(ChatRun.Interrupted(b, requestB, ChatText("")), client.runs.value[b.key])
                core.records = listOf(record("t2", 50), record("t1", 42))
                startTicks = "101"
                val replacement = a.copy(process = PiProcess(42, "101"))
                client.reconnect(a)
                client.reconnect(replacement)
                assertEquals(interruptedA, client.runs.value[a.key])
                assertNull(client.runs.value[replacement.key])
                assertEquals(
                    listOf("prompt a", "prompt b"),
                    promptWrites(writes).map {
                        Json
                            .parseToJsonElement(it)
                            .jsonObject
                            .getValue("text")
                            .jsonPrimitive.content
                    },
                )
                assertEquals(
                    emptyList<String>(),
                    writes.filter {
                        Json
                            .parseToJsonElement(it)
                            .jsonObject["op"]
                            ?.jsonPrimitive
                            ?.content == "status"
                    },
                )
            }
        }

    @Test
    fun reconnectPropagatesTrustFailureDuringRevalidation() =
        runBlocking {
            for (reason in HostTrustFailure.Reason.entries) {
                val core = DiscoveryCore(listOf(record("t1", 42)))
                val writes = mutableListOf<String>()
                val failure = HostTrustFailure(reason)
                var blocked = false
                withSessions(core, setOf(42), writes, beforeOpen = { if (blocked) throw failure }) { client ->
                    val session = checkNotNull(resolved(client).single().chat)
                    val request = RequestId("request")
                    assertEquals(SendOutcome.Unknown, client.send(session, request, "hello"))

                    blocked = true
                    val result = runCatching { client.reconnect(session) }
                    assertEquals(reason, (result.exceptionOrNull() as? HostTrustFailure)?.reason)
                    assertEquals(ChatRun.Interrupted(session, request, ChatText("")), client.runs.value[session.key])
                    assertEquals(1, promptWrites(writes).size)
                }
            }
        }

    @Test
    fun reconnectPropagatesCallerCancellationDuringRevalidation() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42)))
            val writes = mutableListOf<String>()
            val probeStarted = CompletableDeferred<Unit>()
            var blockProbe = false
            withSessions(core, setOf(42), writes, openDelay = {
                if (blockProbe) {
                    probeStarted.complete(Unit)
                    awaitCancellation()
                }
            }) { client ->
                val session = checkNotNull(resolved(client).single().chat)
                val request = RequestId("request")
                assertEquals(SendOutcome.Unknown, client.send(session, request, "hello"))

                blockProbe = true
                withTimeout(2_000) {
                    val callResult = CompletableDeferred<Result<Unit>>()
                    val reconnect = async { callResult.complete(runCatching { client.reconnect(session) }) }
                    probeStarted.await()
                    reconnect.cancelAndJoin()
                    // Observe the call itself, since the job stays cancelled even if reconnect swallows cancellation.
                    assertTrue(callResult.await().exceptionOrNull() is CancellationException)
                }
                assertEquals(ChatRun.Interrupted(session, request, ChatText("")), client.runs.value[session.key])
                assertEquals(1, promptWrites(writes).size)
            }
        }

    @Test
    fun reconnectChecksOriginalSessionAfterLeafAdvancesWithoutResendingPrompt() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42)))
            val writes = mutableListOf<String>()
            var leaf = "leaf"
            withSessions(core, setOf(42), writes = writes, identityLeaf = { leaf }) { client ->
                val session = checkNotNull(resolved(client).single().chat)
                val request = RequestId("request")
                assertEquals(SendOutcome.Unknown, client.send(session, request, "hello"))
                leaf = "advanced"
                client.reconnect(session)
                assertEquals(ChatRun.Interrupted(session, request, ChatText("")), client.runs.value[session.key])
                assertEquals(
                    1,
                    writes.count {
                        Json
                            .parseToJsonElement(it)
                            .jsonObject["op"]
                            ?.jsonPrimitive
                            ?.content == "status"
                    },
                )
                assertEquals(1, promptWrites(writes).size)
            }
        }

    @Test
    fun completedReplySurvivesAutomaticReconnectButNotExplicitDisconnect() = recoverCompletedReply(watched = false)

    @Test
    fun watchedReconnectUsesNewCatalogAndDoesNotTransferReplyOrDraftToReplacementPi() = recoverCompletedReply(watched = true)

    private fun recoverCompletedReply(watched: Boolean) =
        runBlocking {
            val drafts = DraftController(InMemoryDraftPersistence(), this, Dispatchers.Unconfined)
            val writes = mutableListOf<String>()
            val finishReply = CompletableDeferred<Unit>()
            val cores = List(4) { DiscoveryCore(listOf(record("t1", 42), record("remote/poll-only", 80))) }
            var index = 0

            fun expectedCatalog() = listOf("t1", if (watched) "remote/attempt-$index" else "remote/poll-only")

            val identity = """{"pid":42,"startTicks":"100","sessionId":"pi-42","leafId":"leaf"}"""
            val settledIdentity = identity.replace("\"leaf\"", "\"advanced\"")
            val connection =
                foregroundConnection(
                    drafts,
                    inventorySource = { if (watched) MutableStateFlow(currentInventory("t1", "remote/attempt-$index")) else null },
                ) { command ->
                    when (command) {
                        ForegroundConnection.Command.CORE -> {
                            cores[index]
                        }

                        is ForegroundConnection.Command.PiSocket -> {
                            IdentityReply(
                                42,
                                writes,
                                if (index == 2) "101" else "100",
                                "t1",
                                if (index == 0) "leaf" else "advanced",
                                sessionId = if (index == 2) "replacement-pi" else "pi-42",
                                awaitTurnEnd = { finishReply.await() },
                                turnReply = { request ->
                                    val correlation = """"version":4,"requestId":${request["requestId"]},"token":${request["token"]}"""
                                    """{"kind":"accepted",$correlation}""" + "\n" +
                                        """{"kind":"settled",$correlation,"acceptedIdentity":$identity,""" +
                                        """"settledIdentity":$settledIdentity,"text":"completed reply"}""" + "\n"
                                },
                            )
                        }

                        is ForegroundConnection.Command.VerifyPiSocketPath -> {
                            error("This fixture takes the socket path directly")
                        }

                        is ForegroundConnection.Command.SavedHistory -> {
                            error("Unexpected history read")
                        }

                        is ForegroundConnection.Command.Continuation -> {
                            throw AssertionError("Unexpected staging command")
                        }
                    }
                }
            try {
                withTimeout(5_000) {
                    connection.connect()
                    val (chat, pi) = connection.discoveredChat()
                    assertEquals(expectedCatalog(), chat.state.value.terminalIds())
                    chat.select(pi.terminal.id)
                    chat.state.first { it.draft?.editable == true }
                    assertTrue(chat.editDraft(pi, "original prompt"))
                    chat.send(pi)
                    val accepted = chat.state.first { it.phase == Phase.Awaiting && it.draft?.text == "" }
                    assertTrue(chat.editDraft(checkNotNull(accepted.option?.chat), "new draft"))
                    finishReply.complete(Unit)
                    val completed = chat.state.first { it.phase is Phase.Settled }
                    assertEquals(Phase.Settled("completed reply", TextCompleteness.Unknown), completed.phase)

                    cores[index++].close()
                    val (restoredChat, samePi) = connection.discoveredChat(after = chat)
                    assertEquals(expectedCatalog(), restoredChat.state.value.terminalIds())
                    assertEquals(pi.key, samePi.key)
                    val restored = restoredChat.state.first { it.draft?.editable == true }
                    assertEquals(InventoryFreshness.CURRENT, restored.inventoryFreshness)
                    assertEquals(completed.phase, restored.phase)
                    assertFalse(restored.canReconnect)
                    assertTrue(restored.canSend)
                    assertEquals("new draft", restored.draft?.text)

                    cores[index++].close()
                    val (replacementChat, replacement) = connection.discoveredChat(after = restoredChat)
                    assertFalse(pi.key == replacement.key)
                    assertNull(replacementChat.state.value.option)
                    replacementChat.select(replacement.terminal.id)
                    val replaced = replacementChat.state.first { it.option?.chat == replacement && it.draft?.editable == true }
                    assertEquals(expectedCatalog(), replaced.terminalIds())
                    assertEquals(Phase.Idle, replaced.phase)
                    assertEquals("", replaced.draft?.text)
                    assertFalse(replaced.canSend)
                    assertFalse(replaced.canReconnect)

                    connection.disconnect()
                    index++
                    connection.connect()
                    val (freshChat, originalPi) = connection.discoveredChat(after = replacementChat)
                    assertEquals(expectedCatalog(), freshChat.state.value.terminalIds())
                    assertEquals(pi.key, originalPi.key)
                    assertNull(freshChat.state.value.option)
                    freshChat.select(originalPi.terminal.id)
                    val fresh = freshChat.state.first { it.draft?.editable == true }
                    assertEquals(Phase.Idle, fresh.phase)
                    assertFalse(fresh.canReconnect)
                    assertEquals("new draft", fresh.draft?.text)
                    assertEquals(
                        listOf("prompt-v4"),
                        writes
                            .map {
                                Json
                                    .parseToJsonElement(
                                        it,
                                    ).jsonObject
                                    .getValue("op")
                                    .jsonPrimitive.content
                            }.filter { it != "identity" },
                    )
                }
            } finally {
                connection.disconnect()
                coroutineContext.job.children.forEach { it.cancel() }
            }
        }

    private fun CoroutineScope.foregroundConnection(
        drafts: DraftController,
        inventorySource: (HerdrSession) -> Flow<CoreInventory>? = { null },
        open: suspend (ForegroundConnection.Command) -> ByteStreamTransport,
    ) = ForegroundConnection(
        java.util.UUID.randomUUID(),
        this,
        Dispatchers.Unconfined,
        { drafts },
        connectionFactory = { openTransport ->
            CoreConnection(
                openCore = { openTransport(ForegroundConnection.Command.CORE) },
                openSocket = { pid -> openTransport(ForegroundConnection.Command.PiSocket(pid.toString())) },
                inventorySource = inventorySource,
            )
        },
    ) { _, command -> open(command) }

    private suspend fun ForegroundConnection.discoveredChat(after: ChatController? = null): Pair<ChatController, LiveSession> {
        val chat = checkNotNull(access.first { it.live?.chat?.let { chat -> chat !== after } == true }.live).chat
        val state = chat.state.first { it.sessions.count { row -> row.chat != null } == 1 }
        return chat to checkNotNull(state.sessions.single { it.chat != null }.chat)
    }

    @Test
    fun coreReplacementRecoversOriginalPiTurnWithoutReplayingAndKeepsEditedDraft() = recoverAfterReplacement(streamed = true)

    @Test
    fun coreReplacementChecksAnUnacknowledgedTurnAndClearsItsDraftOnlyAfterStatus() = recoverAfterReplacement(streamed = false)

    private fun recoverAfterReplacement(streamed: Boolean) =
        runBlocking {
            val drafts = DraftController(InMemoryDraftPersistence(), this, Dispatchers.Unconfined)
            val commands = mutableListOf<JsonObject>()
            val writes = mutableListOf<String>()
            val promptWritten = CompletableDeferred<Unit>()
            val originalIdentity = """{"pid":42,"startTicks":"100","sessionId":"pi-42","leafId":"leaf"}"""
            val settledIdentity = originalIdentity.replace("\"leaf\"", "\"advanced\"")
            val reply: (JsonObject) -> String = { request ->
                commands += request
                val correlation = """"version":4,"requestId":${request["requestId"]},"token":${request["token"]}"""
                if (request.getValue("op").jsonPrimitive.content == "prompt-v4") {
                    promptWritten.complete(Unit)
                    if (streamed) {
                        """{"kind":"accepted",$correlation}""" + "\n" +
                            """{"kind":"delta",$correlation,"text":"partial"}""" + "\n"
                    } else {
                        ""
                    }
                } else {
                    """{"kind":"settled",$correlation,"acceptedIdentity":$originalIdentity,""" +
                        """"settledIdentity":$settledIdentity,"text":"partial result"}""" + "\n"
                }
            }

            val identities =
                listOf(
                    Triple("100", "pi-42", "leaf"),
                    Triple("101", "pi-42", "leaf"),
                    Triple("100", "other-session", "leaf"),
                    Triple("100", "pi-42", "advanced"),
                    Triple("100", "pi-42", "advanced"),
                )
            val cores = identities.map { DiscoveryCore(listOf(record("t1", 42))) }
            var index = 0
            val connection =
                foregroundConnection(drafts) { command ->
                    when (command) {
                        ForegroundConnection.Command.CORE -> {
                            cores[index]
                        }

                        is ForegroundConnection.Command.PiSocket -> {
                            val (ticks, sessionId, leaf) = identities[index]
                            IdentityReply(command.path.toInt(), writes, ticks, "t1", leaf, sessionId, index == 0, reply)
                        }

                        is ForegroundConnection.Command.VerifyPiSocketPath -> {
                            error("This fixture takes the socket path directly")
                        }

                        is ForegroundConnection.Command.SavedHistory -> {
                            error("Unexpected history read")
                        }

                        is ForegroundConnection.Command.Continuation -> {
                            throw AssertionError("Unexpected staging command")
                        }
                    }
                }
            var previous: ChatController? = null

            suspend fun generation(action: suspend (ChatController, LiveSession) -> Unit) {
                withTimeout(5_000) {
                    val (chat, pi) = connection.discoveredChat(after = previous)
                    previous = chat
                    action(chat, pi)
                }
                if (index < cores.lastIndex) cores[index++].close()
            }
            try {
                connection.connect()
                generation { chat, pi ->
                    chat.select(pi.terminal.id)
                    chat.state.first { it.draft?.editable == true }
                    assertTrue(chat.editDraft(pi, "original prompt"))
                    chat.send(pi)
                    promptWritten.await()
                    if (streamed) {
                        chat.state.first { it.phase == Phase.Receiving("partial") }
                        assertTrue(chat.editDraft(pi, "new draft"))
                    }
                }
                repeat(2) {
                    generation { chat, pi ->
                        val discovered = chat.state.first { it.sessions.singleOrNull()?.chat == pi }
                        assertNull(discovered.option)
                        assertFalse(discovered.canReconnect)
                    }
                }
                generation { chat, pi ->
                    val restored = chat.state.first { it.canReconnect && it.draft?.editable == true }
                    assertEquals(pi, restored.option?.chat)
                    assertEquals(if (streamed) Phase.Interrupted("partial") else Phase.Unknown, restored.phase)
                    assertEquals(if (streamed) "new draft" else "original prompt", restored.draft?.text)
                    assertFalse(restored.canSend)
                    assertEquals(listOf("prompt-v4"), commands.map { it.getValue("op").jsonPrimitive.content })
                    chat.reconnect(pi)
                    val settled = chat.state.first { !it.reconnecting && it.phase is Phase.Settled }
                    assertEquals(Phase.Settled("partial result", TextCompleteness.Unknown), settled.phase)
                    assertEquals(if (streamed) "new draft" else "", settled.draft?.text)
                }
                generation { chat, _ ->
                    val restored = chat.state.first { it.draft?.editable == true }
                    assertEquals(Phase.Settled("partial result", TextCompleteness.Unknown), restored.phase)
                    assertEquals(if (streamed) "new draft" else "", restored.draft?.text)
                    assertFalse(restored.canReconnect)
                }
                val (prompt, status) = commands
                assertEquals(2, commands.size)
                assertEquals(
                    setOf("op", "version", "requestId", "token"),
                    status.keys,
                )
                assertEquals("status", status.getValue("op").jsonPrimitive.content)
                assertEquals(prompt["requestId"], status["requestId"])
                assertEquals(prompt["token"], status["token"])
            } finally {
                connection.disconnect()
                coroutineContext.job.children.forEach { it.cancel() }
            }
        }

    @Test
    fun interruptedRunDoesNotBlockUnrelatedSessionWithDiscoveryCollision() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42), record("t2", 50), record("t3", 60), record("t4", 60)))
            val writes = mutableListOf<String>()
            val probeStarted = CompletableDeferred<Unit>()
            val releaseProbe = CompletableDeferred<Unit>()
            withSessions(core, setOf(42, 50, 60, 70), writes = writes, openDelay = { pid ->
                if (pid == 70) {
                    probeStarted.complete(Unit)
                    releaseProbe.await()
                }
            }) { client ->
                val options = resolved(client)
                val a = checkNotNull(options[0].chat)
                val b = checkNotNull(options[1].chat)
                assertEquals(ChatUnavailableReason.AMBIGUOUS, options[2].chatUnavailableReason)
                assertEquals(ChatUnavailableReason.AMBIGUOUS, options[3].chatUnavailableReason)
                assertEquals(SendOutcome.Unknown, client.send(a, RequestId("request-a"), "prompt a"))
                core.records = core.records + record("t5", 70)
                probeStarted.await()
                try {
                    assertEquals(SendOutcome.Unknown, client.send(b, RequestId("request-b"), "prompt b"))
                    assertEquals(2, promptWrites(writes).size)
                } finally {
                    releaseProbe.complete(Unit)
                }
            }
        }

    @Test
    fun absentSocketIsRecheckedOnTheNextBackgroundDiscovery() =
        runBlocking {
            val transport = DiscoveryCore(listOf(record("t1", 42)))
            val background = CoroutineScope(coroutineContext + kotlinx.coroutines.Job(coroutineContext[kotlinx.coroutines.Job]))
            var now = 0L
            var opens = 0
            var available = false
            val core = HerdrSession.connect(transport, framed = true)
            try {
                withTimeout(4_000) {
                    val client =
                        DynamicCoreSessions.create(checkNotNull(core), background, nowMillis = { now }) { pid ->
                            opens++
                            if (!available) throw PiSocketAbsent()
                            IdentityReply(pid, mutableListOf(), "100", "t1")
                        }
                    assertEquals(ChatUnavailableReason.EXTENSION_OR_FORWARDING, resolved(client).single().chatUnavailableReason)
                    assertEquals(1, opens)
                    now = 5_000
                    client.refresh()
                    assertEquals(2, opens)
                    assertNull(
                        client.sessions.value
                            .single()
                            .chat,
                    )
                    available = true
                    now = 10_000
                    client.refresh()
                    assertEquals(3, opens)
                    assertEquals(
                        live("t1", 42),
                        client.sessions.value
                            .single()
                            .chat,
                    )
                }
            } finally {
                background.cancel()
                core?.close()
                transport.close()
            }
        }

    @Test
    fun absentOldPidDoesNotHideAReplacementTerminalReusingThatPid() =
        runBlocking {
            val transport = DiscoveryCore(listOf(record("t1", 42)))
            val background = CoroutineScope(coroutineContext + kotlinx.coroutines.Job(coroutineContext[kotlinx.coroutines.Job]))
            val core = HerdrSession.connect(transport, framed = true)
            var terminal: String? = null
            try {
                withTimeout(4_000) {
                    val client =
                        DynamicCoreSessions.create(core, background, nowMillis = { 0L }) { pid ->
                            val identityTerminal = terminal ?: throw PiSocketAbsent()
                            IdentityReply(pid, mutableListOf(), "100", identityTerminal)
                        }
                    assertNull(resolved(client).single().chat)
                    transport.records = emptyList()
                    client.refresh()
                    assertTrue(client.sessions.value.isEmpty())
                    terminal = "t2"
                    transport.records = listOf(record("t2", 42))
                    client.refresh()
                    assertEquals(
                        "A past absence cannot hide a new terminal",
                        live("t2", 42),
                        client.sessions.value
                            .single()
                            .chat,
                    )
                }
            } finally {
                background.cancel()
                core.close()
                transport.close()
            }
        }

    @Test
    fun transientOpenFailureDoesNotHideALivePiUntilTheAbsenceCacheExpires() =
        runBlocking {
            val transport = DiscoveryCore(listOf(record("t1", 42)))
            val background = CoroutineScope(coroutineContext + kotlinx.coroutines.Job(coroutineContext[kotlinx.coroutines.Job]))
            var now = 0L
            var available = false
            val core = HerdrSession.connect(transport, framed = true)
            try {
                withTimeout(4_000) {
                    val client =
                        DynamicCoreSessions.create(core, background, nowMillis = { now }) { pid ->
                            if (!available) throw IOException("transient SSH open failure")
                            IdentityReply(pid, mutableListOf(), "100", "t1")
                        }
                    assertNull(resolved(client).single().chat)
                    available = true
                    now = 5_000
                    client.refresh()
                    assertEquals(
                        "A successful next probe must make the Pi actionable",
                        live("t1", 42),
                        client.sessions.value
                            .single()
                            .chat,
                    )
                }
            } finally {
                background.cancel()
                core.close()
                transport.close()
            }
        }

    @Test
    fun missingShellDoesNotHideForegroundAndSendRechecksCompetitor() =
        runBlocking {
            val transport = DiscoveryCore(listOf(record("t1", 42, 50)))
            val background = CoroutineScope(coroutineContext + kotlinx.coroutines.Job(coroutineContext[kotlinx.coroutines.Job]))
            val writes = mutableListOf<String>()
            val opens = mutableMapOf<Int, Int>()
            var shellAvailable = false
            val core = HerdrSession.connect(transport, framed = true)
            try {
                withTimeout(4_000) {
                    val client =
                        DynamicCoreSessions.create(checkNotNull(core), background, nowMillis = { 0L }) { pid ->
                            opens[pid] = (opens[pid] ?: 0) + 1
                            if (pid == 42 && !shellAvailable) throw PiSocketAbsent()
                            IdentityReply(pid, writes, "100", "t1")
                        }
                    val foreground = checkNotNull(resolved(client).single().chat)
                    assertEquals(live("t1", 50), foreground)
                    assertEquals(1, opens[42])
                    client.refresh()
                    assertEquals(
                        live("t1", 50),
                        client.sessions.value
                            .single()
                            .chat,
                    )
                    assertEquals(1, opens[42])

                    shellAvailable = true
                    assertEquals(SendOutcome.Stale, client.send(foreground, RequestId("request"), "hello"))
                    assertEquals(2, opens[42])
                    assertEquals(emptyList<String>(), promptWrites(writes))
                    client.refresh()
                    assertNull(
                        client.sessions.value
                            .single()
                            .chat,
                    )
                    assertEquals(
                        ChatUnavailableReason.AMBIGUOUS,
                        client.sessions.value
                            .single()
                            .chatUnavailableReason,
                    )
                }
            } finally {
                background.cancel()
                core?.close()
                transport.close()
            }
        }

    @Test
    fun positiveBackgroundProbeIsCachedButAdmissionAndRecoveryRevalidate() =
        runBlocking {
            val transport = DiscoveryCore(listOf(record("t1", 42)))
            val background = CoroutineScope(coroutineContext + kotlinx.coroutines.Job(coroutineContext[kotlinx.coroutines.Job]))
            val writes = mutableListOf<String>()
            val opens = mutableMapOf<Int, Int>()
            var now = 0L
            val core = HerdrSession.connect(transport, framed = true)
            try {
                withTimeout(4_000) {
                    val client =
                        DynamicCoreSessions.create(checkNotNull(core), background, nowMillis = { now }) { pid ->
                            opens[pid] = (opens[pid] ?: 0) + 1
                            IdentityReply(pid, writes, "100", "t1")
                        }
                    val session = checkNotNull(resolved(client).single().chat)
                    assertEquals(1, opens[42])
                    now = 5_000
                    client.refresh()
                    now = 14_999
                    client.refresh()
                    assertEquals(1, opens[42])
                    assertEquals(
                        session,
                        client.sessions.value
                            .single()
                            .chat,
                    )
                    now = 15_000
                    client.refresh()
                    assertEquals(2, opens[42])
                    assertEquals(
                        session,
                        client.sessions.value
                            .single()
                            .chat,
                    )

                    now = 15_001
                    val beforeSend = opens.getValue(42)
                    assertEquals(SendOutcome.Unknown, client.send(session, RequestId("request"), "hello"))
                    assertTrue(opens.getValue(42) >= beforeSend + 2)
                    val beforeReconnect = opens.getValue(42)
                    client.reconnect(session)
                    assertTrue(opens.getValue(42) >= beforeReconnect + 2)
                    assertEquals(
                        1,
                        writes.count {
                            Json
                                .parseToJsonElement(it)
                                .jsonObject["op"]
                                ?.jsonPrimitive
                                ?.content == "status"
                        },
                    )
                    assertEquals(1, promptWrites(writes).size)

                    val beforeChange = opens.getValue(42)
                    transport.records = listOf(record("t1", 42, 50))
                    client.refresh()
                    assertTrue(opens.getValue(42) > beforeChange)
                    assertEquals(1, opens[50])
                    assertEquals(
                        ChatUnavailableReason.AMBIGUOUS,
                        client.sessions.value
                            .single()
                            .chatUnavailableReason,
                    )
                }
            } finally {
                background.cancel()
                core?.close()
                transport.close()
            }
        }

    private suspend fun CoroutineScope.withSessions(
        core: DiscoveryCore,
        available: Set<Int>,
        writes: MutableList<String> = mutableListOf(),
        beforeOpen: () -> Unit = {},
        identityPid: (Int) -> Int = { it },
        identityStartTicks: (Int) -> String = { "100" },
        identityTerminal: (Int) -> String = { core.terminalFor(it) },
        identityLeaf: (Int) -> String = { "leaf" },
        identityActivity: (Int) -> JsonPrimitive? = { null },
        openDelay: suspend (Int) -> Unit = {},
        inventory: Flow<CoreInventory>? = null,
        timeoutMillis: Long = 12_000,
        nowMillis: (() -> Long)? = null,
        backgroundDispatcher: CoroutineDispatcher? = null,
        imageCapability: Boolean = false,
        imageReply: ((JsonObject) -> String)? = null,
        test: suspend CoroutineScope.(SessionClient) -> Unit,
    ) {
        val context = if (backgroundDispatcher == null) coroutineContext else coroutineContext + backgroundDispatcher
        val background = CoroutineScope(context + kotlinx.coroutines.Job(coroutineContext[kotlinx.coroutines.Job]))
        val open: suspend (Int) -> ByteStreamTransport = { pid ->
            beforeOpen()
            openDelay(pid)
            if (pid !in available) throw PiSocketAbsent()
            IdentityReply(
                identityPid(pid),
                writes,
                identityStartTicks(pid),
                identityTerminal(pid),
                identityLeaf(pid),
                activity = identityActivity(pid),
                imageCapability = imageCapability,
                turnReply = imageReply,
            )
        }
        try {
            withTimeout(timeoutMillis) {
                if (nowMillis == null) {
                    CoreConnection(
                        openCore = { core },
                        openSocket = open,
                        inventorySource = { inventory },
                    ).withCore { connected -> background.test(connected.sessions(background)) }
                } else {
                    val framed = HerdrSession.connect(core, framed = true)
                    try {
                        background.test(DynamicCoreSessions.create(framed, background, nowMillis, inventory = inventory, openSocket = open))
                    } finally {
                        framed.close()
                        core.close()
                    }
                }
            }
        } finally {
            background.cancel()
        }
    }

    private suspend fun CoroutineScope.refreshAndAwaitLayoutRead(client: DynamicCoreSessions) {
        val background = coroutineContext.job
        val existingJobs = background.children.toSet()
        client.refresh()
        val refreshJobs = background.children.toSet() - existingJobs
        withTimeout(2_000) { refreshJobs.joinAll() }
    }

    private fun CoroutineScope.chatController(client: SessionClient): ChatController =
        ChatController(
            client,
            DraftController(InMemoryDraftPersistence(), this, Dispatchers.Unconfined, false),
            this,
            MutableStateFlow(HostTrustState.Snapshot()),
        )

    private fun currentInventory(vararg ids: String) = CoreInventory(ids.map { TerminalTarget(TerminalId(it)) }, InventoryFreshness.CURRENT)

    private fun ChatViewState.terminalIds() = sessions.map { it.terminal.id.value }

    private fun promptWrites(writes: List<String>): List<String> =
        writes.filter {
            Json
                .parseToJsonElement(it)
                .jsonObject["op"]
                ?.jsonPrimitive
                ?.content == "prompt-v4"
        }

    private suspend fun resolved(client: SessionClient): List<SessionOption> =
        client.sessions.first { options ->
            options.isNotEmpty() &&
                options.none { it.chatUnavailableReason == ChatUnavailableReason.CHECKING }
        }

    private fun live(
        terminal: String,
        pid: Int,
    ) = LiveSession(TerminalTarget(TerminalId(terminal)), PiProcess(pid, "100"), PiSessionId("pi-$pid"), BranchLeafId("leaf"))

    private fun recordWithStatus(
        address: String,
        pid: Int,
        state: String,
        app: String,
    ): String = record(address, pid).replace("\"labels\":{}", "\"labels\":{},\"status\":{\"state\":\"$state\",\"app\":\"$app\"}")

    private fun record(
        address: String,
        pid: Int,
        foreground: Int? = null,
    ): String {
        val fg = foreground?.let { ",\"foreground\":{\"pid\":$it,\"name\":\"pi\",\"argv\":[],\"cwd\":\"/\"}" }.orEmpty()
        return """{"address":"$address","labels":{},"argv":[],"cwd":"/","state":"live","created_ms":0,"screen":"",""" +
            """"cols":80,"rows":24,"pid":$pid$fg}"""
    }
}

private class DiscoveryCore(
    @Volatile var records: List<String>,
) : ByteStreamTransport {
    private val replies = Channel<ByteArray>(Channel.UNLIMITED)
    private val codec = BinaryFrameCodec()
    private var framed = false
    var document = "null"
    var documentUnavailable = false
    var documentHangs = false
    var listUnavailable = false

    @Volatile var failNextTerminalGetFor: String? = null
    var holdNextTerminalGetFailure = false
    var holdNextTerminalGetSuccessFor: String? = null
    var holdNextListFailure = false
    var holdNextListSuccess = false
    val documentHeld = CompletableDeferred<Unit>()
    val listFailureHeld = CompletableDeferred<Unit>()
    val listSuccessHeld = CompletableDeferred<Unit>()
    val terminalGetFailureHeld = CompletableDeferred<Unit>()
    val terminalGetSuccessHeld = CompletableDeferred<Unit>()
    private var heldTerminalGetFailure: ByteArray? = null
    private var heldTerminalGetSuccess: ByteArray? = null
    private var heldDocument: ByteArray? = null
    private var heldListFailure: ByteArray? = null
    private var heldListSuccess: ByteArray? = null

    suspend fun releaseListSuccess() {
        replies.send(checkNotNull(heldListSuccess))
    }

    suspend fun releaseListFailure() {
        replies.send(checkNotNull(heldListFailure))
    }

    suspend fun releaseDocument() {
        replies.send(checkNotNull(heldDocument))
    }

    suspend fun releaseTerminalGetSuccess() {
        replies.send(checkNotNull(heldTerminalGetSuccess))
    }

    suspend fun releaseTerminalGetFailure() {
        replies.send(checkNotNull(heldTerminalGetFailure))
    }

    fun terminalFor(pid: Int): String =
        records.firstNotNullOf { record ->
            val terminal = Json.parseToJsonElement(record).jsonObject
            val foreground =
                terminal["foreground"]
                    ?.jsonObject
                    ?.get("pid")
                    ?.jsonPrimitive
                    ?.content
            if (terminal["pid"]?.jsonPrimitive?.content == pid.toString() || foreground == pid.toString()) {
                terminal.getValue("address").jsonPrimitive.content
            } else {
                null
            }
        }

    override suspend fun write(
        source: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        val payload =
            if (framed) {
                codec
                    .feed(source, offset, length)
                    .single()
                    .payload
                    .decodeToString()
            } else {
                source.decodeToString(
                    offset,
                    offset + length,
                )
            }
        val request = Json.parseToJsonElement(payload).jsonObject
        val method = request.getValue("method").jsonPrimitive.content
        if (method == "terminal.list" && (listUnavailable || holdNextListFailure)) {
            val reply = """{"jsonrpc":"2.0","id":${request.getValue("id")},"error":{"code":-32000,"message":"unavailable"}}"""
            val frame = codec.encode(BinaryFrame(0u, 0u, reply.encodeToByteArray()))
            if (holdNextListFailure) {
                holdNextListFailure = false
                heldListFailure = frame
                listFailureHeld.complete(Unit)
            } else {
                replies.send(frame)
            }
            return length
        }
        if (method == "terminal.list" && holdNextListSuccess) {
            holdNextListSuccess = false
            val result = """{"terminals":[${records.joinToString(",")}],"hidden_finished":0,"machines":[]}"""
            val reply = """{"jsonrpc":"2.0","id":${request.getValue("id")},"result":$result}"""
            heldListSuccess = codec.encode(BinaryFrame(0u, 0u, reply.encodeToByteArray()))
            listSuccessHeld.complete(Unit)
            return length
        }
        if (method == "doc.get" && documentHangs) {
            val reply = """{"jsonrpc":"2.0","id":${request.getValue("id")},"result":{"value":$document,"version":1}}"""
            heldDocument = codec.encode(BinaryFrame(0u, 0u, reply.encodeToByteArray()))
            documentHeld.complete(Unit)
            return length
        }
        if (method == "doc.get" && documentUnavailable) {
            val reply = """{"jsonrpc":"2.0","id":${request.getValue("id")},"error":{"code":-32000,"message":"unavailable"}}"""
            replies.send(codec.encode(BinaryFrame(0u, 0u, reply.encodeToByteArray())))
            return length
        }
        val result =
            when (method) {
                "hello" -> {
                    """{"generation":1,"framed":true,"version":"0.1.23","core":{"id":"c1","name":"n1"},"methods":[],"features":[]}"""
                }

                "terminal.list" -> {
                    """{"terminals":[${records.joinToString(",")}],"hidden_finished":0,"machines":[]}"""
                }

                "doc.get" -> {
                    """{"value":$document,"version":1}"""
                }

                "terminal.get" -> {
                    val target =
                        request
                            .getValue("params")
                            .jsonObject
                            .getValue("terminal")
                            .jsonPrimitive.content
                    if (target == failNextTerminalGetFor) {
                        failNextTerminalGetFor = null
                        val reply = """{"jsonrpc":"2.0","id":${request.getValue("id")},"error":{"code":-32000,"message":"unavailable"}}"""
                        val frame = codec.encode(BinaryFrame(0u, 0u, reply.encodeToByteArray()))
                        if (holdNextTerminalGetFailure) {
                            holdNextTerminalGetFailure = false
                            heldTerminalGetFailure = frame
                            terminalGetFailureHeld.complete(Unit)
                        } else {
                            replies.send(frame)
                        }
                        return length
                    }
                    val terminal =
                        records.single {
                            Json
                                .parseToJsonElement(it)
                                .jsonObject
                                .getValue("address")
                                .jsonPrimitive.content == target
                        }
                    if (target == holdNextTerminalGetSuccessFor) {
                        holdNextTerminalGetSuccessFor = null
                        val reply = """{"jsonrpc":"2.0","id":${request.getValue("id")},"result":$terminal}"""
                        heldTerminalGetSuccess = codec.encode(BinaryFrame(0u, 0u, reply.encodeToByteArray()))
                        terminalGetSuccessHeld.complete(Unit)
                        return length
                    }
                    terminal
                }

                else -> {
                    error("unexpected request: $method")
                }
            }
        val reply = """{"jsonrpc":"2.0","id":${request.getValue("id")},"result":$result}"""
        // A racing RPC must not mask the EOF that drives reconnection in this fixture.
        replies.trySend(if (framed) codec.encode(BinaryFrame(0u, 0u, reply.encodeToByteArray())) else (reply + "\n").encodeToByteArray())
        framed = true
        return length
    }

    override suspend fun read(
        destination: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        val bytes = replies.receiveCatching().getOrNull() ?: return -1
        bytes.copyInto(destination, offset)
        return bytes.size
    }

    override fun close() {
        replies.close()
    }
}

private class IdentityReply(
    pid: Int,
    private val writes: MutableList<String>,
    startTicks: String,
    terminal: String,
    leaf: String = "leaf",
    sessionId: String = "pi-$pid",
    private val holdTurnOpen: Boolean = false,
    private val turnReply: ((JsonObject) -> String)? = null,
    private val awaitTurnEnd: suspend () -> Unit = {},
    activity: JsonPrimitive? = null,
    imageCapability: Boolean = false,
) : ByteStreamTransport {
    private val imageFields =
        if (imageCapability) {
            """"attachPermit":"12345678-1234-4123-8123-123456789abc","capabilities":{"image-prompt-v1":"image-prompt-v1"},"""
        } else {
            ""
        }
    private var bytes =
        (
            """{"kind":"identity","bridge":"kelpi-streamlocal-v1","version":4,""" +
                imageFields + (activity?.let { """"activity":$it,""" }.orEmpty()) +
                """"terminal":${JsonPrimitive(terminal)},"identity":{"pid":$pid,"startTicks":"$startTicks",""" +
                """"sessionId":${JsonPrimitive(sessionId)},"leafId":${JsonPrimitive(leaf)}}}""" + "\n"
        ).encodeToByteArray()
    private var index = 0
    private var turn = false

    override suspend fun write(
        source: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        writes.add(source.decodeToString(offset, offset + length).trim())
        val request = Json.parseToJsonElement(source.decodeToString(offset, offset + length).trim())
        if (request.jsonObject["op"]?.jsonPrimitive?.content == "identity") {
            assertEquals(Json.parseToJsonElement("""{"op":"identity","version":4}"""), request)
        } else if (turnReply != null) {
            turn = true
            bytes = turnReply(request.jsonObject).encodeToByteArray()
        }
        return length
    }

    override suspend fun read(
        destination: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        if (index == bytes.size) {
            if (turn) {
                if (holdTurnOpen) awaitCancellation()
                awaitTurnEnd()
            }
            return -1
        }
        val count = minOf(length, bytes.size - index)
        bytes.copyInto(destination, offset, index, index + count)
        index += count
        return count
    }

    override fun close() = Unit
}

@OptIn(InternalCoroutinesApi::class)
private class ProbeClock :
    CoroutineDispatcher(),
    Delay {
    private class Task(
        val time: Long,
        val sequence: Long,
        val block: Runnable,
    )

    private val tasks = PriorityQueue<Task>(compareBy({ it.time }, { it.sequence }))
    private var sequence = 0L

    @Volatile var now = 0L
        private set

    override fun isDispatchNeeded(context: CoroutineContext): Boolean = false

    override fun dispatch(
        context: CoroutineContext,
        block: Runnable,
    ) = block.run()

    override fun invokeOnTimeout(
        timeMillis: Long,
        block: Runnable,
        context: CoroutineContext,
    ): DisposableHandle =
        synchronized(tasks) {
            val task = Task(now + timeMillis, sequence++, block)
            tasks.add(task)
            DisposableHandle { synchronized(tasks) { tasks.remove(task) } }
        }

    override fun scheduleResumeAfterDelay(
        timeMillis: Long,
        continuation: CancellableContinuation<Unit>,
    ) {
        val handle = invokeOnTimeout(timeMillis, Runnable { continuation.resume(Unit) }, continuation.context)
        continuation.invokeOnCancellation { handle.dispose() }
    }

    suspend fun phase(
        stages: Channel<String>,
        stage: String,
        millis: Long,
    ) = suspendCancellableCoroutine { continuation ->
        scheduleResumeAfterDelay(millis, continuation)
        check(stages.trySend(stage).isSuccess)
    }

    fun advanceBy(millis: Long) {
        val end = synchronized(tasks) { now + millis }
        while (true) {
            val task =
                synchronized(tasks) {
                    val next = tasks.peek()
                    if (next == null || next.time > end) {
                        now = end
                        return
                    }
                    tasks.remove().also { now = it.time }
                }
            task.block.run()
        }
    }
}
