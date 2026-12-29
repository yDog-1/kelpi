package jp.ydog.kelpi

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import jp.ydog.kelpi.host.SetupInput
import jp.ydog.kelpi.hoststorage.SavedHostOwner
import jp.ydog.kelpi.inbox.InboxHost
import jp.ydog.kelpi.session.ForegroundConnection
import jp.ydog.kelpi.setup.ConfigPickState
import jp.ydog.kelpi.setup.SetupConfigPick
import jp.ydog.kelpi.setup.SetupDraft
import jp.ydog.kelpi.setup.SshConfigSuggestion
import jp.ydog.kelpi.terminal.TerminalComposerHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.UUID

internal class LauncherViewModel(
    private val owner: SavedHostOwner,
    scope: CoroutineScope,
    restoredConfigPickId: String? = null,
) : ViewModel(scope) {
    constructor(context: Context, restoredConfigPickId: String?) : this(
        SavedHostOwner.get(context.applicationContext),
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        restoredConfigPickId,
    )

    val terminalComposer = TerminalComposerHost(viewModelScope)
    private val mutableState = MutableStateFlow(LauncherState(configPick = SetupConfigPick.restore(restoredConfigPickId)))
    val state = mutableState.asStateFlow()
    private var observation: Job? = null
    private var submit: (suspend (SetupInput) -> UUID?)? = null
    val configPickId get() = state.value.configPick?.id

    init {
        viewModelScope.launch { reload() }
    }

    private suspend fun reload() {
        currentCoroutineContext().ensureActive()
        observation?.cancel()
        submit = null
        try {
            val id = owner.load()
            val pending = owner.pendingRemovalId()
            val profile = if (id != null) owner.profileSummary(id) else null
            val save = if (id == null && pending == null) owner.setup() else null
            val streams = owner.observeSavedHosts().map { (host, access) -> access.map { InboxHost(host, it) } }
            val hosts = if (streams.isEmpty()) null else combine(streams) { it.associateBy { host -> host.profile.id } }
            val initial = hosts?.first().orEmpty()
            currentCoroutineContext().ensureActive()
            submit = save
            val inSetup = id == null && pending == null
            if (!inSetup) finishConfigPick()
            val configPick = state.value.configPick
            mutableState.value =
                LauncherState(
                    loading = false,
                    id = id,
                    pendingRemoval = pending,
                    profile = profile,
                    inboxHosts = initial,
                    setupDraft = if (inSetup) state.value.setupDraft ?: configPick?.draft ?: SetupDraft() else null,
                    configPick = configPick,
                    error = if (pending != null) REMOVAL_INCOMPLETE else null,
                )
            if (hosts != null) {
                observation =
                    viewModelScope.launch {
                        hosts.collect { current ->
                            mutableState.value = state.value.copy(inboxHosts = current)
                        }
                    }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            val pending = owner.pendingRemovalId()
            currentCoroutineContext().ensureActive()
            finishConfigPick()
            mutableState.value =
                LauncherState(
                    loading = false,
                    pendingRemoval = pending,
                    error = if (pending == null) "Could not load the saved host. Retry." else REMOVAL_INCOMPLETE,
                )
        }
    }

    fun beginConfigPick(): Boolean {
        val current = state.value
        val draft = current.setupDraft ?: return false
        val pick = current.configPick
        val previous = pick?.state?.value
        if (current.busy || previous is ConfigPickState.Picking || previous == ConfigPickState.Reading) return false
        pick?.clear()
        mutableState.value = current.copy(configPick = SetupConfigPick.start(draft, previous as? ConfigPickState.Result))
        return true
    }

    fun configPickReturned(load: (suspend () -> List<SshConfigSuggestion>?)?) {
        val pick = state.value.configPick ?: return
        if (load == null) {
            pick.cancelPicker()
            if (pick.state.value == null) finishConfigPick()
        } else {
            pick.read(load)
        }
    }

    fun configPickerUnavailable() {
        state.value.configPick?.pickerUnavailable()
    }

    fun finishConfigPick() {
        val current = state.value
        val pick = current.configPick ?: return
        pick.clear()
        mutableState.value = current.copy(configPick = null)
    }

    fun retryLoad() {
        if (state.value.loading || state.value.busy) return
        mutableState.value = state.value.copy(loading = true, error = null)
        viewModelScope.launch { reload() }
    }

    fun save(
        input: SetupInput,
        start: suspend (UUID) -> Boolean,
    ) {
        val current = state.value
        if (current.loading || current.busy) return
        val save = submit ?: return
        submit = null
        finishConfigPick()
        mutableState.value = state.value.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                val id = save(input)
                reload()
                if (id != null && state.value.id == id) connect(start)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                reload()
                mutableState.value =
                    state.value.copy(
                        setupDraft = null,
                        error = "Save could not be confirmed. Review the saved host before connecting.",
                    )
            }
        }
    }

    fun connect(start: suspend (UUID) -> Boolean) {
        val current = state.value
        val id = current.id ?: return
        if (current.loading || current.busy || current.pendingRemoval != null) return
        mutableState.value = current.copy(error = null)
        viewModelScope.launch {
            val started =
                try {
                    start(id)
                } catch (_: IllegalStateException) {
                    false
                } catch (_: SecurityException) {
                    false
                }
            if (!started && state.value.id == id) {
                mutableState.value = state.value.copy(error = "Could not start the SSH connection. Open Kelpi and tap Connect to retry.")
            }
        }
    }

    fun retryTrust() {
        val current = state.value
        val id = current.id ?: return
        if (current.loading || current.busy || current.pendingRemoval != null) return
        viewModelScope.launch { owner.retryTrust(id) }
    }

    fun disconnect() {
        val id = state.value.id ?: return
        viewModelScope.launch { owner.disconnect(id) }
    }

    fun remove(expectedId: UUID) = removeHost(expectedId, owner::removeConfirmed)

    fun retryRemoval(expectedId: UUID) = removeHost(expectedId, owner::retryPendingRemoval)

    private fun removeHost(
        expectedId: UUID,
        action: suspend (UUID) -> Boolean,
    ) {
        val current = state.value
        if (current.loading || current.busy) return
        mutableState.value = current.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                action(expectedId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The owner records genuine pending cleanup. Reload even if the action was stale.
            }
            reload()
        }
    }
}

private const val REMOVAL_INCOMPLETE = "Removal incomplete. Retry removal of this host."

internal data class LauncherState(
    val loading: Boolean = true,
    val id: UUID? = null,
    val pendingRemoval: UUID? = null,
    val busy: Boolean = false,
    val profile: SavedHostOwner.ProfileSummary? = null,
    val inboxHosts: Map<UUID, InboxHost> = emptyMap(),
    val setupDraft: SetupDraft? = null,
    val configPick: SetupConfigPick? = null,
    val error: String? = null,
) {
    val access: ForegroundConnection.Access? get() = id?.let { inboxHosts[it]?.access }
}
