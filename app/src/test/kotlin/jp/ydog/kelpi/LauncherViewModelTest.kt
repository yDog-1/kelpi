package jp.ydog.kelpi

import androidx.lifecycle.viewModelScope
import jp.ydog.kelpi.hoststorage.HostProfile
import jp.ydog.kelpi.hoststorage.HostProfileStore
import jp.ydog.kelpi.hoststorage.PiExtensionManager
import jp.ydog.kelpi.hoststorage.PiManagementSetting
import jp.ydog.kelpi.hoststorage.SavedHostOwner
import jp.ydog.kelpi.keys.SshKey
import jp.ydog.kelpi.persistence.DraftOwners
import jp.ydog.kelpi.persistence.InMemoryDraftPersistence
import jp.ydog.kelpi.session.CoreReplies
import jp.ydog.kelpi.session.ForegroundConnection.Command
import jp.ydog.kelpi.session.ForegroundConnection.Status
import jp.ydog.kelpi.session.PiSessionId
import jp.ydog.kelpi.setup.ConfigPickState
import jp.ydog.kelpi.setup.SetupDraft
import jp.ydog.kelpi.setup.applySuggestion
import jp.ydog.kelpi.setup.parseSshConfigSuggestions
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator

class LauncherViewModelTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `Pi permission is persisted for just the confirmed host and disable never opens SSH`() =
        launcherTest {
            val a = saveHost()
            val b = checkNotNull(checkNotNull(owner.setup(addingHost = true))(input))
            val launcher = launcher()
            launcher.settled()
            launcher.selectHost(a)
            launcher.loadPiSetting(a)
            assertNull(launcher.piSettled(a).setting)
            val directory = "/home/user/.pi/agent/extensions"
            val enabled = PiManagementSetting(directory, true)
            launcher.setPiManagement(a, directory, enabled = true)
            assertEquals(enabled, launcher.piSettled(a).setting)
            assertEquals(enabled, profiles.load(a)?.piManagement)
            assertNull(profiles.load(b)?.piManagement)
            assertTrue(opens.isEmpty())

            launcher.selectHost(b)
            launcher.loadPiSetting(b)
            assertNull(launcher.piSettled(b).setting)
            // An action left over from A's dialog must not act on either host.
            launcher.setPiManagement(a, directory, enabled = false)
            assertEquals(enabled, profiles.load(a)?.piManagement)

            val reopened = launcher()
            reopened.settled()
            reopened.selectHost(a)
            reopened.loadPiSetting(a)
            assertEquals(enabled, reopened.piSettled(a).setting)
            reopened.setPiManagement(a, directory, enabled = false)
            val disabled = enabled.copy(enabled = false)
            assertEquals(disabled, reopened.piSettled(a).setting)
            assertEquals(disabled, profiles.load(a)?.piManagement)
            assertTrue(opens.isEmpty())
            assertEquals(PiExtensionManager.Result.NotAuthorized, owner.managePi(a, enabled, SavedHostOwner.PiAction.Install))
            assertEquals(PiExtensionManager.Result.NotAuthorized, owner.managePi(a, disabled, SavedHostOwner.PiAction.Reconcile))
            assertEquals(PiExtensionManager.Result.NotAuthorized, owner.managePi(b, enabled, SavedHostOwner.PiAction.ReviewCleanup))
            assertTrue(piAssetReads.isEmpty())
        }

    @Test
    fun `picker return restores the setup form but a later setup starts empty`() =
        launcherTest {
            val initial = launcher()
            val credential = input.credential
            checkNotNull(initial.settled().setupDraft).apply {
                host = "manual.example"
                port = "2207"
                username = "manual-user"
                hostKey = credential.authorizedKey
                this.credential = credential
                confirmed = true
            }
            initial.beginConfigPick()
            val pickId = checkNotNull(initial.configPickId)

            val restored = launcher(pickId)
            val draft = checkNotNull(restored.settled().setupDraft)
            restored.finishConfigPick()
            assertEquals("manual.example", draft.host)
            assertEquals("2207", draft.port)
            assertEquals("manual-user", draft.username)
            assertEquals(credential.authorizedKey, draft.hostKey)
            assertTrue(draft.confirmed)
            val submitted = checkNotNull(draft.consume())
            assertEquals(credential.authorizedKey, submitted.credential.authorizedKey)

            assertEquals("", checkNotNull(launcher(pickId).settled().setupDraft).host)
            restored.save(submitted) { true }
            val saved = restored.settled()
            assertNull(saved.setupDraft)
            restored.remove(checkNotNull(saved.id))
            val next = checkNotNull(restored.settled().setupDraft)
            assertEquals("", next.host)
            assertEquals("22", next.port)
            assertEquals("", next.username)
            assertEquals("", next.hostKey)
            assertNull(next.credential)
        }

    @Test
    fun `unrelated launchers cannot discard each other's config picks`() =
        launcherTest {
            val first = launcher()
            val firstDraft = checkNotNull(first.settled().setupDraft)
            firstDraft.host = "first.example"
            firstDraft.hostKey = input.credential.authorizedKey
            firstDraft.credential = input.credential
            firstDraft.confirmed = true
            val fingerprint = checkNotNull(firstDraft.hostKeyPreview()).fingerprint
            assertTrue(first.beginConfigPick())
            val firstId = checkNotNull(first.configPickId)

            try {
                assertEquals("", checkNotNull(launcher().settled().setupDraft).host)
                assertEquals("", checkNotNull(launcher("unknown-token").settled().setupDraft).host)
                assertEquals("first.example", checkNotNull(launcher(firstId).settled().setupDraft).host)

                val second = launcher()
                checkNotNull(second.settled().setupDraft).host = "second.example"
                assertTrue(second.beginConfigPick())
                val secondId = checkNotNull(second.configPickId)
                try {
                    assertTrue(firstId != secondId)
                    assertEquals("first.example", checkNotNull(launcher(firstId).settled().setupDraft).host)
                    val restoredSecond = launcher(secondId)
                    assertEquals("second.example", checkNotNull(restoredSecond.settled().setupDraft).host)
                    restoredSecond.configPickReturned(null)
                    assertEquals("", checkNotNull(launcher(secondId).settled().setupDraft).host)

                    val restoredFirst = launcher(firstId)
                    val draft = checkNotNull(restoredFirst.settled().setupDraft)
                    assertEquals("first.example", draft.host)
                    assertEquals(fingerprint, checkNotNull(draft.hostKeyPreview()).fingerprint)
                    assertEquals(input.credential.authorizedKey, draft.credential?.authorizedKey)
                    assertTrue(draft.confirmed)
                    restoredFirst.finishConfigPick()
                    assertEquals("", checkNotNull(launcher(firstId).settled().setupDraft).host)
                } finally {
                    second.finishConfigPick()
                }
            } finally {
                first.finishConfigPick()
            }
        }

    @Test
    fun `a slow config read finishes on the reattached setup form only`() =
        launcherTest {
            val initial = launcher()
            checkNotNull(initial.settled().setupDraft).host = "manual.example"
            assertTrue(initial.beginConfigPick())
            val token = checkNotNull(initial.configPickId)
            val entered = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            try {
                initial.configPickReturned {
                    entered.complete(Unit)
                    check(release.await(10, TimeUnit.SECONDS))
                    parseSshConfigSuggestions("Host demo\n  HostName imported.example\n  User example\n")
                }
                entered.await()
                initial.viewModelScope.cancel()
                val unrelated = launcher()
                assertNull(unrelated.settled().configPick)

                val restored = launcher(token)
                val state = restored.settled()
                val pick = checkNotNull(state.configPick)
                val draft = checkNotNull(state.setupDraft)
                assertEquals("manual.example", draft.host)
                assertEquals(ConfigPickState.Reading, pick.state.value)
                release.countDown()
                val result = pick.state.first { it is ConfigPickState.Result } as ConfigPickState.Result
                assertNull(result.message)
                assertEquals("manual.example", draft.host)
                val suggestion = result.suggestions.single()
                assertEquals("demo", suggestion.alias)
                draft.applySuggestion(suggestion)
                assertEquals("imported.example", draft.host)
                assertEquals("", checkNotNull(unrelated.state.value.setupDraft).host)
                restored.finishConfigPick()
            } finally {
                release.countDown()
                initial.finishConfigPick()
            }
        }

    @Test
    fun `leaving setup releases the token and interrupts the document read`() =
        launcherTest {
            val initial = launcher()
            checkNotNull(initial.settled().setupDraft).host = "manual.example"
            assertTrue(initial.beginConfigPick())
            val token = checkNotNull(initial.configPickId)
            val entered = CompletableDeferred<Unit>()
            val interrupted = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            try {
                initial.configPickReturned {
                    runInterruptible {
                        entered.complete(Unit)
                        try {
                            check(release.await(10, TimeUnit.SECONDS))
                            parseSshConfigSuggestions("Host stale\n")
                        } catch (cancelled: InterruptedException) {
                            interrupted.complete(Unit)
                            throw cancelled
                        }
                    }
                }
                entered.await()
                initial.finishConfigPick()
                interrupted.await()

                val next = launcher(token).settled()
                assertNull(next.configPick)
                assertEquals("", checkNotNull(next.setupDraft).host)
            } finally {
                release.countDown()
                initial.finishConfigPick()
            }
        }

    @Test
    fun `stale removal reveals the replacement without opening it`() =
        launcherTest {
            val initial = saveHost()
            val launcher = launcher()
            assertEquals(initial, launcher.settled().id)
            assertTrue(owner.removeConfirmed(initial))
            val replacement = saveHost()
            draft(replacement).write(session, "keep this draft")

            launcher.remove(initial)

            val state = launcher.settled()
            assertNull(state.pendingRemoval)
            assertNull(state.error)
            assertEquals(replacement, state.id)
            assertEquals(replacement, state.profile?.id)
            assertEquals(Status.DISCONNECTED, state.access?.summary?.status)
            assertEquals("keep this draft", draft(replacement).read(session))

            launcher.retryLoad()
            assertTrue(launcher.state.value.loading)
            launcher.connect(replacement) { owner.connect(it) != null }
            launcher.settled()
            assertEquals(Status.DISCONNECTED, checkNotNull(owner.summary(replacement)).first().status)
            assertTrue(opens.isEmpty())
            launcher.connect(replacement) { owner.connect(it) != null }
            launcher.state.first { it.access?.summary?.status == Status.READY }
            assertEquals(listOf(replacement), opens)
        }

    @Test
    fun `a denied service start leaves the host disconnected until a new connect`() =
        launcherTest {
            val id = saveHost()
            val launcher = launcher()
            assertEquals(id, launcher.settled().id)

            launcher.connect(id) { false }

            val denied = launcher.state.first { it.error != null }
            assertEquals(Status.DISCONNECTED, denied.access?.summary?.status)
            assertTrue(opens.isEmpty())

            launcher.connect(id) { owner.connect(it) != null }

            val connected = launcher.state.first { it.access?.summary?.status == Status.READY }
            assertNull(connected.error)
            assertEquals(listOf(id), opens)
        }

    @Test
    fun `adding and selecting a second host does not connect it or replace the first live host`() =
        launcherTest {
            val first = saveHost()
            val launcher = launcher()
            launcher.settled()
            launcher.connect(first) { owner.connect(it) != null }
            val firstLive =
                launcher.state
                    .first { it.access?.summary?.status == Status.READY }
                    .access
                    ?.live

            launcher.addHost()
            checkNotNull(launcher.state.value.setupDraft).host = "cancelled.example"
            assertTrue(launcher.beginConfigPick())
            val pickId = checkNotNull(launcher.configPickId)
            val restored = launcher(pickId).settled()
            assertEquals(first, restored.id)
            assertEquals("cancelled.example", restored.setupDraft?.host)
            launcher.cancelAddHost()
            assertNull(launcher(pickId).settled().setupDraft)
            assertEquals(first, launcher.state.value.id)
            assertNull(launcher.state.value.setupDraft)
            launcher.addHost()
            val form = checkNotNull(launcher.state.value.setupDraft)
            assertEquals("", form.host)
            form.host = "second.example"
            form.username = input.username
            form.hostKey = input.credential.authorizedKey
            form.credential = input.credential
            form.confirmed = true
            launcher.save(checkNotNull(form.consume())) { error("Saving a second host must not start SSH") }
            val saved = launcher.settled()
            val second = checkNotNull(saved.id)
            assertEquals(setOf(first, second), saved.inboxHosts.keys)
            assertEquals("second.example", saved.profile?.host)
            assertEquals(Status.DISCONNECTED, saved.access?.summary?.status)
            assertEquals(firstLive, saved.inboxHosts[first]?.access?.live)
            assertEquals(listOf(first), opens)

            launcher.connect(second) { owner.connect(it) != null }
            val secondLive =
                launcher.state
                    .first { it.access?.summary?.status == Status.READY }
                    .access
                    ?.live
            launcher.selectHost(first)
            launcher.disconnect(second) // An old control must not disconnect either host after selection changes.
            launcher.disconnect(first)
            val disconnected = launcher.state.first { it.access?.summary?.status == Status.DISCONNECTED }
            assertEquals(
                Status.READY,
                disconnected.inboxHosts[second]
                    ?.access
                    ?.summary
                    ?.status,
            )
            assertEquals(secondLive, disconnected.inboxHosts[second]?.access?.live)
            launcher.selectHost(second)
            assertEquals(
                Status.READY,
                launcher.state.value.access
                    ?.summary
                    ?.status,
            )
            assertEquals(listOf(first, second), opens)
        }

    @Test
    fun `delayed confirmation does not remove the reloaded replacement`() =
        launcherTest {
            val initial = saveHost()
            val launcher = launcher()
            val renderedId = checkNotNull(launcher.settled().id)
            assertEquals(initial, renderedId)
            val confirm = { launcher.remove(renderedId) }
            assertTrue(owner.removeConfirmed(initial))
            val replacement = saveHost()
            draft(replacement).write(session, "keep this draft")
            launcher.retryLoad()
            assertEquals(replacement, launcher.settled().id)

            confirm()

            assertEquals(replacement, launcher.settled().id)
            assertNotNull(profiles.load(replacement))
            assertEquals("keep this draft", draft(replacement).read(session))
            assertTrue(opens.isEmpty())
        }

    @Test
    fun `failed removal shows real pending cleanup and retry purges the host`() =
        launcherTest {
            val id = saveHost()
            draft(id).write(session, "remove this draft")
            val launcher = launcher()
            assertEquals(id, launcher.settled().id)
            val obstruction = Files.createDirectory(directory.resolve("$id.new"))

            launcher.remove(id)

            val pending = launcher.settled()
            assertPending(pending, id)
            assertNull(pending.profile)
            assertNull(pending.access)
            assertEquals(listOf(id), profiles.pendingRemovalIds())
            Files.delete(obstruction)
            launcher.retryRemoval(id)

            assertEmpty(launcher.settled())
            assertTrue(profiles.pendingRemovalIds().isEmpty())
            assertNull(profiles.load(id))
            assertNull(draft(id).read(session))
            assertTrue(opens.isEmpty())
        }

    @Test
    fun `stale retry returns to setup when cleanup already finished`() =
        launcherTest {
            val pending = seedPendingRemoval()
            val launcher = launcher()
            assertPending(launcher.settled(), pending)
            Files.delete(directory.resolve("$pending.new"))
            assertTrue(owner.retryPendingRemoval())

            launcher.retryRemoval(pending)

            assertEmpty(launcher.settled())
            assertTrue(opens.isEmpty())
        }

    @Test
    fun `stale retry does not remove a different pending host`() =
        launcherTest {
            val pending = seedPendingRemoval()
            val launcher = launcher()
            assertPending(launcher.settled(), pending)
            Files.delete(directory.resolve("$pending.new"))
            assertTrue(owner.retryPendingRemoval())
            val next = seedPendingRemoval()
            val current = launcher()
            assertPending(current.settled(), next)
            Files.delete(directory.resolve("$next.new"))

            launcher.retryRemoval(pending)

            assertPending(launcher.settled(), next)
            assertEquals(listOf(next), profiles.pendingRemovalIds())
            assertTrue(opens.isEmpty())
        }

    @Test
    fun `delayed retry does not remove the reloaded pending host`() =
        launcherTest {
            val pending = seedPendingRemoval()
            val launcher = launcher()
            val rendered = launcher.settled()
            assertPending(rendered, pending)
            val renderedId = checkNotNull(rendered.pendingRemoval)
            val retry = { launcher.retryRemoval(renderedId) }
            Files.delete(directory.resolve("$pending.new"))
            assertTrue(owner.retryPendingRemoval())
            val next = seedPendingRemoval()
            launcher.retryLoad()
            assertPending(launcher.settled(), next)
            Files.delete(directory.resolve("$next.new"))

            retry()

            assertPending(launcher.settled(), next)
            assertEquals(listOf(next), profiles.pendingRemovalIds())

            launcher.retryRemoval(next)

            assertEmpty(launcher.settled())
            assertTrue(profiles.pendingRemovalIds().isEmpty())
            assertTrue(opens.isEmpty())
        }

    @Test
    fun `cancelling a launcher does not publish a reload after the owner finishes draining`() =
        launcherTest {
            val id = saveHost()
            val modelJob = Job(scope.coroutineContext[Job])
            val launcher = LauncherViewModel(owner, CoroutineScope(scope.coroutineContext + modelJob))
            assertEquals(id, launcher.settled().id)
            val entered = CompletableDeferred<Unit>()
            val draining = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            checkNotNull(
                owner.launchChat(id) {
                    try {
                        entered.complete(Unit)
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) {
                            draining.complete(Unit)
                            release.await()
                        }
                    }
                },
            )
            try {
                entered.await()
                launcher.remove(id)
                draining.await()
                assertTrue(launcher.state.value.busy)
                modelJob.cancel()
            } finally {
                release.complete(Unit)
            }
            modelJob.join()

            assertTrue(launcher.state.value.busy)
            assertNull(launcher.state.value.error)
            assertNull(profiles.load(id))
            assertTrue(profiles.pendingRemovalIds().isEmpty())
            assertEmpty(launcher().settled())
            assertTrue(opens.isEmpty())
        }

    private suspend fun LauncherViewModel.piSettled(id: UUID): PiHostState = checkNotNull(piHosts.first { it[id]?.busy == false }[id])

    private suspend fun LauncherViewModel.settled() = state.first { !it.loading && !it.busy }

    private fun assertPending(
        state: LauncherState,
        id: UUID,
    ) {
        assertNull(state.id)
        assertEquals(id, state.pendingRemoval)
        assertNotNull(state.error)
    }

    private fun assertEmpty(state: LauncherState) {
        assertNull(state.id)
        assertNull(state.pendingRemoval)
        assertNull(state.error)
    }

    private fun launcherTest(test: suspend Fixture.() -> Unit) =
        runBlocking {
            withTimeout(10_000) {
                val job = Job(coroutineContext[Job])
                try {
                    Fixture(CoroutineScope(coroutineContext + job)).test()
                } finally {
                    job.cancelAndJoin()
                }
            }
        }

    private inner class Fixture(
        val scope: CoroutineScope,
    ) {
        val directory = temp.root.toPath().resolve("profiles")
        private val key = KeyGenerator.getInstance("AES").apply { init(128) }.generateKey()
        val profiles = HostProfileStore(directory, { key }, { key })
        private val stores = mutableMapOf<UUID, InMemoryDraftPersistence>()
        val opens = mutableListOf<UUID>()
        val piAssetReads = mutableListOf<String>()
        val owner =
            SavedHostOwner(
                profiles,
                DraftOwners(scope, Dispatchers.Unconfined) { host -> draft(UUID.fromString(host.value)) },
                scope,
                { id, command ->
                    if (command != Command.CORE) throw IOException("The test terminal has no Pi socket")
                    CoreReplies().also { opens += id }
                },
                dispatcher = Dispatchers.Unconfined,
                chatDispatcher = Dispatchers.Unconfined,
                piManager =
                    PiExtensionManager({ name ->
                        piAssetReads += name
                        error("Unexpected Pi management asset access")
                    }, { _, _ -> error("Unexpected Pi management SSH open") }, { _, _ -> error("Unexpected Pi probe") }),
            )

        fun draft(id: UUID) = stores.getOrPut(id, ::InMemoryDraftPersistence)

        fun launcher(restoredConfigPickId: String? = null) =
            LauncherViewModel(owner, CoroutineScope(scope.coroutineContext + Job(scope.coroutineContext[Job])), restoredConfigPickId)

        suspend fun saveHost(): UUID {
            assertNull(owner.load())
            return checkNotNull(checkNotNull(owner.setup())(input))
        }

        fun seedPendingRemoval(): UUID {
            val id = UUID.randomUUID()
            profiles.save(id, HostProfile("example.org", 22, "user", byteArrayOf(1), byteArrayOf(2)))
            assertTrue(profiles.beginRemoval(id))
            Files.createDirectory(directory.resolve("$id.new"))
            return id
        }
    }

    companion object {
        private val session = PiSessionId("session")
        private val input by lazy {
            val key = SshKey.generate()
            checkNotNull(
                SetupDraft()
                    .apply {
                        host = "example.org"
                        username = "user"
                        hostKey = key.authorizedKey
                        credential = key
                        confirmed = true
                    }.consume(),
            )
        }
    }
}
