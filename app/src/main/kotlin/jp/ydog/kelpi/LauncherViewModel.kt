package jp.ydog.kelpi

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import jp.ydog.kelpi.host.SetupInput
import jp.ydog.kelpi.hoststorage.PiExtensionManager
import jp.ydog.kelpi.hoststorage.PiManagementSetting
import jp.ydog.kelpi.hoststorage.PiManagementTarget
import jp.ydog.kelpi.hoststorage.SavedHostOwner
import jp.ydog.kelpi.hoststorage.SavedHostOwner.PiAction
import jp.ydog.kelpi.hoststorage.validPiDirectory
import jp.ydog.kelpi.inbox.InboxHost
import jp.ydog.kelpi.session.ForegroundConnection
import jp.ydog.kelpi.setup.ConfigPickState
import jp.ydog.kelpi.setup.ObservedHostKey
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
    private val mutablePiHosts = MutableStateFlow<Map<UUID, PiHostState>>(emptyMap())
    val piHosts = mutablePiHosts.asStateFlow()

    init {
        viewModelScope.launch { reload() }
    }

    private suspend fun reload(preferredId: UUID? = state.value.id) {
        currentCoroutineContext().ensureActive()
        observation?.cancel()
        submit = null
        try {
            val defaultId = owner.load()
            val pending = owner.pendingRemovalId()
            val streams = owner.observeSavedHosts().map { (host, access) -> access.map { InboxHost(host, it) } }
            val hosts = if (streams.isEmpty()) null else combine(streams) { it.associateBy { host -> host.profile.id } }
            val initial = hosts?.first().orEmpty()
            mutablePiHosts.value = mutablePiHosts.value.filterKeys { it in initial }
            val pick = state.value.configPick
            val id = (preferredId ?: pick?.selectedHostId)?.takeIf { pending == null && it in initial } ?: defaultId
            val save = if (pending == null) owner.setup(addingHost = id != null) else null
            currentCoroutineContext().ensureActive()
            submit = save
            val configPick = pick?.takeIf { pending == null && it.selectedHostId == id }
            if (configPick == null) finishConfigPick()
            val inSetup = pending == null && (id == null || configPick != null)
            mutableState.value =
                LauncherState(
                    loading = false,
                    id = id,
                    pendingRemoval = pending,
                    inboxHosts = initial,
                    setupDraft = if (inSetup) configPick?.draft ?: SetupDraft() else null,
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

    fun selectHost(id: UUID) {
        val current = state.value
        if (current.loading || current.busy || current.pendingRemoval != null || current.setupDraft != null) return
        if (id !in current.inboxHosts || id == current.id) return
        mutableState.value = current.copy(id = id, error = null)
    }

    fun addHost() {
        val current = state.value
        if (current.loading || current.busy || current.id == null || current.setupDraft != null || submit == null) return
        mutableState.value = current.copy(setupDraft = SetupDraft(), error = null)
    }

    fun cancelAddHost() {
        val current = state.value
        if (current.busy || current.id == null || current.setupDraft == null) return
        finishConfigPick()
        mutableState.value = state.value.copy(setupDraft = null)
    }

    fun beginConfigPick(): Boolean {
        val current = state.value
        val draft = current.setupDraft ?: return false
        val pick = current.configPick
        val previous = pick?.state?.value
        if (current.busy || previous is ConfigPickState.Picking || previous == ConfigPickState.Reading) return false
        pick?.clear()
        mutableState.value = current.copy(configPick = SetupConfigPick.start(draft, current.id, previous as? ConfigPickState.Result))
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
        if (current.loading || current.busy || current.setupDraft == null) return
        val connectAfterSave = current.id == null
        val save = submit ?: return
        submit = null
        finishConfigPick()
        mutableState.value = state.value.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                val id = save(input)
                reload(preferredId = id ?: current.id)
                if (connectAfterSave && id != null) connect(id, start)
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

    fun connect(
        id: UUID,
        start: suspend (UUID) -> Boolean,
    ) {
        val current = state.value
        if (!current.canActOn(id)) return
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

    fun retryTrust(id: UUID) {
        if (!state.value.canActOn(id)) return
        viewModelScope.launch { owner.retryTrust(id) }
    }

    fun replaceRejectedKey(
        expected: SavedHostOwner.ProfileSummary,
        approved: ObservedHostKey,
    ) {
        val id = expected.id
        val current = state.value
        if (!current.canActOn(id) || current.profile != expected || piHosts.value[id]?.busy == true) return
        mutableState.value = current.copy(busy = true, error = null)
        viewModelScope.launch {
            val error =
                try {
                    if (owner.replaceRejectedKey(expected, approved)) null else "The saved key was not replaced. Review the host and retry."
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    "Could not confirm the replacement. Review the saved fingerprint before connecting."
                }
            mutablePiHosts.value = piHosts.value - id
            reload(preferredId = id)
            if (state.value.id == id && error != null) mutableState.value = state.value.copy(error = error)
            loadPiSetting(id)
        }
    }

    fun disconnect(id: UUID) {
        if (!state.value.canActOn(id)) return
        viewModelScope.launch { owner.disconnect(id) }
    }

    private fun LauncherState.canActOn(id: UUID): Boolean =
        this.id == id && !loading && !busy && pendingRemoval == null && setupDraft == null

    fun loadPiSetting(id: UUID) {
        val previous = piHosts.value[id]
        if (!state.value.canActOn(id) || (previous != null && !previous.settingUnavailable)) return
        putPiState(id, PiHostState(busy = true))
        viewModelScope.launch {
            try {
                putPiState(id, PiHostState(setting = owner.piSetting(id)))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                putPiState(id, PiHostState(settingUnavailable = true))
            }
        }
    }

    fun setPiManagement(
        id: UUID,
        directory: String,
        enabled: Boolean,
    ) {
        val previous = readyPiState(id) ?: return
        if (!validPiDirectory(directory) || (!enabled && previous.setting?.directory != directory)) return
        val setting = PiManagementSetting(directory, enabled)
        runPiAction(id, previous) {
            val saved = owner.setPiSetting(id, previous.setting, setting)
            // Reload from storage even when the confirmation was stale.
            PiHostState(setting = owner.piSetting(id), error = if (saved) null else "Permission change was not saved.")
        }
    }

    fun managePi(
        id: UUID,
        action: PiAction,
        selected: PiManagementTarget?,
        automatic: Boolean = false,
    ) {
        val previous = readyPiState(id) ?: return
        val setting = previous.setting ?: return
        val target = selected.takeIf { action == PiAction.Check || action == PiAction.Reconcile }
        if (target != null && !target.isCurrent()) return
        if (automatic && (!setting.enabled || target == null || previous.attemptedTarget == target)) return
        val attempted = if (action == PiAction.Reconcile) target else previous.attemptedTarget
        runPiAction(id, previous) {
            val result = owner.managePi(id, setting, action, target)
            previous.copy(
                result = result.takeIf { target == null || target.isCurrent() },
                resultTarget = target,
                attemptedTarget = attempted,
                error = null,
            )
        }
    }

    private fun readyPiState(id: UUID): PiHostState? =
        piHosts.value[id]?.takeIf { state.value.canActOn(id) && !it.busy && !it.settingUnavailable }

    private fun runPiAction(
        id: UUID,
        previous: PiHostState,
        action: suspend () -> PiHostState,
    ) {
        putPiState(id, previous.copy(busy = true, result = null, error = null))
        viewModelScope.launch {
            val next =
                try {
                    action()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    PiHostState(settingUnavailable = true, error = "Could not confirm Pi management. Reload the setting before retrying.")
                }
            putPiState(id, next)
        }
    }

    private fun putPiState(
        id: UUID,
        next: PiHostState,
    ) {
        if (id in state.value.inboxHosts) mutablePiHosts.value = piHosts.value + (id to next)
    }

    fun remove(expectedId: UUID) {
        if (piHosts.value[expectedId]?.busy != true) removeHost(expectedId, owner::removeConfirmed)
    }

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

internal data class PiHostState(
    val setting: PiManagementSetting? = null,
    val result: PiExtensionManager.Result? = null,
    val resultTarget: PiManagementTarget? = null,
    val attemptedTarget: PiManagementTarget? = null,
    val busy: Boolean = false,
    val settingUnavailable: Boolean = false,
    val error: String? = null,
) {
    fun resultFor(current: PiManagementTarget?): PiExtensionManager.Result? =
        result.takeIf { resultTarget == null || (resultTarget == current && resultTarget.isCurrent()) }
}

private const val REMOVAL_INCOMPLETE = "Removal incomplete. Retry removal of this host."

internal data class LauncherState(
    val loading: Boolean = true,
    val id: UUID? = null,
    val pendingRemoval: UUID? = null,
    val busy: Boolean = false,
    val inboxHosts: Map<UUID, InboxHost> = emptyMap(),
    val setupDraft: SetupDraft? = null,
    val configPick: SetupConfigPick? = null,
    val error: String? = null,
) {
    val profile: SavedHostOwner.ProfileSummary? get() = id?.let { inboxHosts[it]?.profile }
    val access: ForegroundConnection.Access? get() = id?.let { inboxHosts[it]?.access }
}
