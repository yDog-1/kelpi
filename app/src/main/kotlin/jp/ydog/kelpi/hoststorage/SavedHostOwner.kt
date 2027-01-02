package jp.ydog.kelpi.hoststorage

import android.content.Context
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.kelpi.host.HostRemoval
import jp.ydog.kelpi.host.SetupInput
import jp.ydog.kelpi.inbox.InboxMetadata
import jp.ydog.kelpi.inbox.MemoryInboxMetadata
import jp.ydog.kelpi.inbox.PreferenceInboxMetadata
import jp.ydog.kelpi.persistence.AppDraftOwners
import jp.ydog.kelpi.persistence.DraftController
import jp.ydog.kelpi.persistence.DraftOwners
import jp.ydog.kelpi.persistence.HostProfileId
import jp.ydog.kelpi.pi.PiOperation
import jp.ydog.kelpi.session.ForegroundConnection
import jp.ydog.kelpi.session.piSocketVerificationCommand
import jp.ydog.kelpi.session.savedHistoryContinuationCommand
import jp.ydog.kelpi.session.savedPiHistoryCommand
import jp.ydog.kelpi.setup.ObservedHostKey
import jp.ydog.kelpi.setup.SshEndpoint
import jp.ydog.kelpi.transport.HostTrustFailure
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

internal fun HostProfileStore.removalRecords() =
    HostRemoval.Records(::pendingRemovalIds, ::beginRemoval, ::hasRemovalIntent, ::finishRemoval)

internal fun savedHostOpener(ssh: SavedHostSsh): suspend (UUID, ForegroundConnection.Command) -> ByteStreamTransport =
    { id, command ->
        try {
            when (command) {
                is ForegroundConnection.Command.PiSocket -> ssh.openSocket(id, command.path)
                else -> ssh.open(id, savedHostExecArguments(command))
            }
        } catch (failure: SavedHostOpenException) {
            currentCoroutineContext().ensureActive()
            when (failure.reason) {
                SavedHostOpenException.Reason.HOST_KEY_CHANGED -> throw HostTrustFailure(HostTrustFailure.Reason.CHANGED)
                SavedHostOpenException.Reason.HOST_KEY_UNKNOWN -> throw HostTrustFailure(HostTrustFailure.Reason.UNKNOWN)
                else -> throw failure
            }
        }
    }

internal fun savedHostExecArguments(command: ForegroundConnection.Command): List<String> =
    when (command) {
        ForegroundConnection.Command.CORE -> listOf("hc", "connect")
        is ForegroundConnection.Command.VerifyPiSocketPath -> piSocketVerificationCommand(command.pid)
        is ForegroundConnection.Command.SavedHistory -> savedPiHistoryCommand(command.root, command.file)
        is ForegroundConnection.Command.Continuation -> savedHistoryContinuationCommand(command)
        is ForegroundConnection.Command.PiSocket -> error("Socket channels do not use exec")
    }

/** Process owner for saved-host admission, connections, and removal. */
internal class SavedHostOwner(
    private val profiles: HostProfileStore,
    private val drafts: DraftOwners,
    private val lifetime: CoroutineScope,
    private val open: suspend (UUID, ForegroundConnection.Command) -> ByteStreamTransport,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val saveProfile: (UUID, HostProfile) -> Unit = profiles::save,
    private val chatDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val inboxMetadata: InboxMetadata = MemoryInboxMetadata(),
    private val piManager: PiExtensionManager? = null,
) {
    data class ProfileSummary(
        val id: UUID,
        val host: String,
        val port: Int,
        val username: String,
        val fingerprint: String,
    )

    private sealed interface Slot {
        data object Unloaded : Slot

        class Loaded : Slot

        data class Busy(
            val removing: Saved? = null,
        ) : Slot

        data class PendingRemoval(
            val id: UUID,
        ) : Slot
    }

    private data class Saved(
        val profile: ProfileSummary,
        val foreground: ForegroundConnection,
        val chat: Job,
        val piManagement: Mutex = Mutex(),
    )

    private val gate = Mutex()
    private var slot: Slot = Slot.Unloaded

    // Other admitted hosts remain usable while one host's removal drains.
    private val savedHosts = linkedMapOf<UUID, Saved>()
    private val removal =
        HostRemoval(
            profiles.removalRecords(),
            { id ->
                drafts.removeHost(HostProfileId(id.toString()))
                withContext(dispatcher) { inboxMetadata.removeHost(id) }
            },
            ::stopAndJoinConsumers,
            dispatcher,
        )

    /** Admit saved profiles after startup cleanup and return the default host. */
    suspend fun load(): UUID? {
        val loading = Slot.Busy()
        gate.withLock {
            when (val current = slot) {
                is Slot.Loaded -> return savedHosts.keys.firstOrNull()
                is Slot.PendingRemoval -> return null
                Slot.Unloaded -> slot = loading
                else -> error("Saved host slot is unavailable")
            }
        }
        try {
            for (id in removal.pendingIds()) {
                try {
                    removal.resume(id)
                } catch (failure: Exception) {
                    withContext(NonCancellable) { gate.withLock { slot = Slot.PendingRemoval(id) } }
                    throw failure
                }
            }
            val records =
                withContext(dispatcher) {
                    profiles.ids().sorted().associateWith { id -> checkNotNull(profiles.load(id)) }
                }
            return gate.withLock {
                // An unconfirmed add may have persisted its record. Reconcile it without replacing live hosts.
                records.forEach { (id, profile) -> savedHosts.getOrPut(id) { newSaved(id, profile) } }
                slot = Slot.Loaded()
                savedHosts.keys.firstOrNull()
            }
        } finally {
            withContext(NonCancellable) {
                gate.withLock { if (slot === loading) slot = Slot.Unloaded }
            }
        }
    }

    /** One setup callback for the current loaded slot. A failed save requires [load] and a new callback. */
    suspend fun setup(addingHost: Boolean = false): (suspend (SetupInput) -> UUID?)? =
        gate.withLock {
            val loaded = slot as? Slot.Loaded ?: return null
            if (savedHosts.isNotEmpty() != addingHost) return null
            val submit: suspend (SetupInput) -> UUID? = { save(loaded, it) }
            submit
        }

    private suspend fun save(
        loaded: Slot.Loaded,
        input: SetupInput,
    ): UUID? =
        gate.withLock {
            if (slot !== loaded) return null
            slot = Slot.Unloaded
            val pem = input.credential.privateKeyPem()
            val profile =
                try {
                    HostProfile(
                        input.host,
                        input.port,
                        input.username,
                        input.hostKeyBlob(),
                        pem,
                    )
                } finally {
                    pem.fill(0)
                }
            val id = UUID.randomUUID()
            withContext(dispatcher) { saveProfile(id, profile) }
            savedHosts[id] = newSaved(id, profile)
            slot = Slot.Loaded()
            id
        }

    suspend fun profileSummary(id: UUID): ProfileSummary? = gate.withLock { admitted(id)?.profile }

    /** Snapshot the admitted profiles and their independent read-only connection streams. */
    suspend fun observeSavedHosts(): Map<ProfileSummary, Flow<ForegroundConnection.Access>> =
        gate.withLock { savedHosts.values.associate { it.profile to it.foreground.access } }

    suspend fun summary(id: UUID): Flow<ForegroundConnection.Summary>? = gate.withLock { admitted(id)?.foreground?.summary }

    /** Observe an admitted host without opening a transport, even after Core EOF. */
    suspend fun observe(id: UUID): Flow<ForegroundConnection.Access>? = gate.withLock { admitted(id)?.foreground?.access }

    suspend fun connect(id: UUID): Flow<ForegroundConnection.Access>? =
        gate.withLock {
            val foreground = admitted(id)?.foreground ?: return null
            foreground.connect()
            foreground.access
        }

    suspend fun retryTrust(id: UUID): Boolean = gate.withLock { admitted(id)?.foreground }?.retryTrust() ?: false

    suspend fun disconnect(id: UUID) {
        gate.withLock { admitted(id)?.foreground }?.disconnect()
    }

    /** Replace a rejected pin only after explicit approval for this exact saved profile and endpoint. */
    suspend fun replaceRejectedKey(
        expected: ProfileSummary,
        approved: ObservedHostKey,
    ): Boolean =
        withPiProfile(expected.id) { saved, profile ->
            gate.withLock {
                val connection = saved.foreground.state.value
                if (slot !is Slot.Loaded || admitted(expected.id) !== saved || saved.profile != expected ||
                    approved.endpoint != SshEndpoint(profile.host, profile.port) || connection.trustFailure == null ||
                    connection.phase != ForegroundConnection.Phase.Disconnected
                ) {
                    return@withLock false
                }
                val key = approved.key.blob()
                if (profile.acceptsHostKey(key)) return@withLock false
                val replacement = profile.withReplacementKey(key)
                // Fails closed if persistence cannot be confirmed. load() reconciles the on-disk record.
                saved.foreground.revoke()
                saved.chat.cancel()
                savedHosts.remove(expected.id)
                slot = Slot.Unloaded
                withContext(dispatcher) { saveProfile(expected.id, replacement) }
                savedHosts[expected.id] = newSaved(expected.id, replacement)
                slot = Slot.Loaded()
                true
            }
        } ?: false

    suspend fun launchChat(
        id: UUID,
        block: suspend CoroutineScope.(DraftController) -> Unit,
    ): Job? {
        val job =
            gate.withLock {
                val saved = admitted(id) ?: return null
                CoroutineScope(lifetime.coroutineContext + saved.chat).launch(start = CoroutineStart.LAZY) {
                    val controller =
                        gate.withLock {
                            if (admitted(id) !== saved) return@launch
                            drafts.forHost(HostProfileId(id.toString()))
                        }
                    block(controller)
                }
            }
        job.start()
        return job
    }

    enum class PiAction { Check, Reconcile, Install, ReviewCleanup }

    suspend fun piSetting(id: UUID): PiManagementSetting? = withPiProfile(id) { _, profile -> profile.piManagement }

    suspend fun setPiSetting(
        id: UUID,
        previous: PiManagementSetting?,
        setting: PiManagementSetting,
    ): Boolean =
        withPiProfile(id) { _, profile ->
            if (profile.piManagement != previous) return@withPiProfile false
            withContext(dispatcher) { profiles.save(id, profile.withPiManagement(setting)) }
            true
        } ?: false

    suspend fun managePi(
        id: UUID,
        confirmed: PiManagementSetting,
        action: PiAction,
        trigger: PiManagementTarget? = null,
    ): PiExtensionManager.Result =
        withPiProfile(id) { saved, profile ->
            val manager = piManager ?: return@withPiProfile PiExtensionManager.Result.Unknown
            if (profile.piManagement != confirmed ||
                (!confirmed.enabled && (action == PiAction.Reconcile || action == PiAction.Install))
            ) {
                return@withPiProfile PiExtensionManager.Result.NotAuthorized
            }
            val permission = with(saved.profile) { PiManagementPermission(id, host, port, username, fingerprint, confirmed.directory) }
            val live = (saved.foreground.state.value.phase as? ForegroundConnection.Phase.Ready)?.live
            val view = live?.chat?.state?.value
            val selected =
                if (trigger != null && view != null && live.piManagementTarget(view) == trigger) view.option?.chat else null
            when (action) {
                PiAction.Check -> {
                    manager.inspect(permission, PiOperation.History, selected)
                }

                PiAction.Reconcile -> {
                    if (selected == null || trigger == null) return@withPiProfile PiExtensionManager.Result.Unknown
                    val result = manager.reconcile(permission, PiOperation.History, selected, trigger::isCurrent)
                    if (result == PiExtensionManager.Result.NoReleaseAsset) {
                        manager.inspect(permission, PiOperation.History, selected)
                    } else {
                        result
                    }
                }

                PiAction.Install -> {
                    manager.installFirst(permission, PiOperation.History)
                }

                PiAction.ReviewCleanup -> {
                    manager.reviewCleanup(permission)
                }
            }
        } ?: PiExtensionManager.Result.NotAuthorized

    private suspend fun <T> withPiProfile(
        id: UUID,
        block: suspend (Saved, HostProfile) -> T,
    ): T? {
        val saved = gate.withLock { admitted(id) } ?: return null
        return saved.piManagement.withLock {
            if (gate.withLock { admitted(id) !== saved }) return@withLock null
            val profile = withContext(dispatcher) { profiles.load(id) } ?: return@withLock null
            val summary = saved.profile
            if (summary.host != profile.host || summary.port != profile.port || summary.username != profile.username ||
                summary.fingerprint != profile.pinFingerprint()
            ) {
                return@withLock null
            }
            block(saved, profile)
        }
    }

    suspend fun pendingRemovalId(): UUID? = gate.withLock { (slot as? Slot.PendingRemoval)?.id }

    /** Invoke outside the registered consumers. */
    suspend fun removeConfirmed(id: UUID): Boolean {
        val saved = gate.withLock { admitted(id) }
        return if (saved == null) remove(id, pendingOnly = false) else saved.piManagement.withLock { remove(id, pendingOnly = false) }
    }

    /** Retry pending cleanup, optionally requiring the displayed host ID. Call [load] after success. */
    suspend fun retryPendingRemoval(expectedId: UUID? = null): Boolean = remove(expectedId, pendingOnly = true)

    private suspend fun remove(
        expectedId: UUID?,
        pendingOnly: Boolean,
    ): Boolean {
        val (id, draining) =
            gate.withLock {
                val current = slot
                val claim =
                    when (current) {
                        is Slot.Loaded -> {
                            if (pendingOnly || expectedId == null) return false
                            val saved = savedHosts.remove(expectedId) ?: return false
                            saved.foreground.revoke()
                            expectedId to saved
                        }

                        is Slot.PendingRemoval -> {
                            if (expectedId != null && current.id != expectedId) return false
                            current.id to null
                        }

                        else -> {
                            return false
                        }
                    }
                slot = Slot.Busy(claim.second)
                claim
            }
        withContext(NonCancellable) {
            try {
                removal.removeConfirmed(id)
            } catch (failure: Exception) {
                stopAndJoinConsumers(id)
                gate.withLock { slot = Slot.PendingRemoval(id) }
                throw failure
            }
            gate.withLock { slot = if (draining == null && savedHosts.isEmpty()) Slot.Unloaded else Slot.Loaded() }
        }
        return true
    }

    private suspend fun stopAndJoinConsumers(id: UUID) {
        val saved = gate.withLock { (slot as? Slot.Busy)?.removing?.takeIf { it.profile.id == id } } ?: return
        saved.chat.cancel()
        saved.foreground.close()
        saved.chat.join()
    }

    private fun admitted(id: UUID): Saved? = savedHosts[id]

    private fun newSaved(
        id: UUID,
        profile: HostProfile,
    ): Saved =
        Saved(
            ProfileSummary(id, profile.host, profile.port, profile.username, profile.pinFingerprint()),
            ForegroundConnection(
                id,
                lifetime,
                chatDispatcher,
                { drafts.forHost(HostProfileId(id.toString())) },
                inboxMetadata = inboxMetadata,
                open = open,
            ),
            SupervisorJob(lifetime.coroutineContext[Job]),
        )

    companion object {
        private var owner: SavedHostOwner? = null

        @Synchronized
        fun get(context: Context): SavedHostOwner =
            owner ?: SavedHostOwner(
                HostProfileStore(context.applicationContext),
                AppDraftOwners.get(context.applicationContext),
                CoroutineScope(SupervisorJob() + Dispatchers.Default),
                savedHostOpener(SavedHostSsh(context.applicationContext)),
                inboxMetadata = PreferenceInboxMetadata(context.applicationContext),
                piManager = PiExtensionManager(context.applicationContext, SavedHostSsh(context.applicationContext)),
            ).also { owner = it }
    }
}
