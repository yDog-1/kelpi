package jp.ydog.kelpi.hoststorage

import android.content.Context
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.kelpi.persistence.AppDraftOwners
import jp.ydog.kelpi.persistence.DraftController
import jp.ydog.kelpi.persistence.DraftOwners
import jp.ydog.kelpi.persistence.HostProfileId
import jp.ydog.kelpi.persistence.HostRemoval
import jp.ydog.kelpi.session.ForegroundConnection
import jp.ydog.kelpi.session.TerminalId
import jp.ydog.kelpi.session.TerminalTarget
import jp.ydog.kelpi.setup.SetupInput
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

/** The future K03 caller must use this owner for saved-host operations, not the stores directly. */
internal class SavedHostOwner(
    private val profiles: HostProfileStore,
    private val drafts: DraftOwners,
    private val lifetime: CoroutineScope,
    private val open: suspend (HostProfile, ForegroundConnection.Command) -> ByteStreamTransport,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val saveProfile: (UUID, HostProfile) -> Unit = profiles::save,
) {
    private sealed interface Slot {
        data object Unloaded : Slot

        class Empty : Slot

        data class Saved(
            val foreground: ForegroundConnection,
            val chat: Job,
        ) : Slot {
            val id get() = foreground.profileId
        }

        data class Busy(
            val removing: Saved? = null,
        ) : Slot

        data class PendingRemoval(
            val saved: Saved,
        ) : Slot
    }

    private val gate = Mutex()
    private var slot: Slot = Slot.Unloaded
    private val removal = HostRemoval(profiles, drafts, ::stopAndJoinConsumers, dispatcher)

    /** Discover and finish pending removals before publishing the slot. Never opens a connection. */
    suspend fun load(): UUID? {
        val loading = Slot.Busy()
        gate.withLock {
            when (val current = slot) {
                is Slot.Saved -> return current.id
                is Slot.Empty -> return null
                Slot.Unloaded -> slot = loading
                else -> error("Saved host slot is unavailable")
            }
        }
        try {
            for (id in removal.pendingIds()) removal.resume(id)
            val record =
                withContext(dispatcher) {
                    val ids = profiles.ids()
                    check(ids.size <= 1) { "Expected at most one saved host" }
                    ids.singleOrNull()?.let { id -> id to checkNotNull(profiles.load(id)) }
                }
            return gate.withLock {
                slot = if (record == null) Slot.Empty() else newSaved(record.first, record.second)
                record?.first
            }
        } finally {
            withContext(NonCancellable) {
                gate.withLock { if (slot === loading) slot = Slot.Unloaded }
            }
        }
    }

    /** One setup callback for the current vacancy. A failed save requires [load] and a new callback. */
    suspend fun setup(): (suspend (SetupInput) -> UUID?)? =
        gate.withLock {
            val vacancy = slot as? Slot.Empty ?: return null
            val submit: suspend (SetupInput) -> UUID? = { save(vacancy, it) }
            submit
        }

    private suspend fun save(
        vacancy: Slot.Empty,
        input: SetupInput,
    ): UUID? =
        gate.withLock {
            if (slot !== vacancy) return null
            slot = Slot.Unloaded
            val pem = input.credential.privateKeyPem()
            val profile =
                try {
                    HostProfile(
                        input.host,
                        input.port,
                        input.username,
                        input.hostKey.blob(),
                        pem,
                        structuredTerminal = input.structuredTerminal,
                    )
                } finally {
                    pem.fill(0)
                }
            val id = UUID.randomUUID()
            withContext(dispatcher) { saveProfile(id, profile) }
            slot = newSaved(id, profile)
            id
        }

    suspend fun connect(id: UUID): StateFlow<ForegroundConnection.State>? =
        gate.withLock {
            val foreground = admitted(id)?.foreground ?: return null
            foreground.connect()
            foreground.state
        }

    suspend fun retryTrust(id: UUID): Boolean = gate.withLock { admitted(id)?.foreground }?.retryTrust() ?: false

    suspend fun disconnect(id: UUID) {
        gate.withLock { admitted(id)?.foreground }?.disconnect()
    }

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

    /** Invoke outside the registered consumers. Retry with the same ID if removal fails. */
    suspend fun removeConfirmed(id: UUID): Boolean {
        val draining =
            gate.withLock {
                val saved = (slot as? Slot.PendingRemoval)?.saved ?: admitted(id) ?: return false
                if (saved.id != id) return false
                saved.foreground.revoke()
                slot = Slot.Busy(saved)
                saved
            }
        withContext(NonCancellable) {
            try {
                removal.removeConfirmed(id)
            } catch (failure: Exception) {
                stopAndJoinConsumers(id)
                gate.withLock { slot = Slot.PendingRemoval(draining) }
                throw failure
            }
            gate.withLock { slot = Slot.Empty() }
        }
        return true
    }

    private suspend fun stopAndJoinConsumers(id: UUID) {
        val saved = gate.withLock { (slot as? Slot.Busy)?.removing?.takeIf { it.id == id } } ?: return
        saved.chat.cancel()
        saved.foreground.close()
        saved.chat.join()
    }

    private fun admitted(id: UUID): Slot.Saved? = (slot as? Slot.Saved)?.takeIf { it.id == id }

    private fun newSaved(
        id: UUID,
        profile: HostProfile,
    ): Slot.Saved =
        Slot.Saved(
            ForegroundConnection(id, profile, lifetime, profile.structuredTerminal?.let { TerminalTarget(TerminalId(it.value)) }, open),
            SupervisorJob(lifetime.coroutineContext[Job]),
        )

    companion object {
        private var owner: SavedHostOwner? = null

        @Synchronized
        fun get(
            context: Context,
            open: suspend (HostProfile, ForegroundConnection.Command) -> ByteStreamTransport,
        ): SavedHostOwner =
            owner ?: SavedHostOwner(
                HostProfileStore(context.applicationContext),
                AppDraftOwners.get(context.applicationContext),
                CoroutineScope(SupervisorJob() + Dispatchers.Default),
                open,
            ).also { owner = it }
    }
}
