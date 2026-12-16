package jp.ydog.kelpi

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import jp.ydog.kelpi.hoststorage.SavedHostOwner
import jp.ydog.kelpi.session.ForegroundConnection
import jp.ydog.kelpi.setup.SetupInput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.UUID

internal class LauncherViewModel(
    context: Context,
) : ViewModel() {
    private val owner = SavedHostOwner.get(context.applicationContext)
    private val mutableState = MutableStateFlow(LauncherState())
    val state = mutableState.asStateFlow()
    private var observation: Job? = null
    private var submit: (suspend (SetupInput) -> UUID?)? = null

    init {
        viewModelScope.launch { reload() }
    }

    private suspend fun reload() {
        try {
            val id = owner.load()
            val pending = owner.pendingRemovalId()
            val profile = if (id != null) owner.profileSummary() else null
            submit = if (id == null && pending == null) owner.setup() else null
            observation?.cancel()
            val access = if (id != null) owner.observe(id) else null
            val initial = access?.first()
            mutableState.value = LauncherState(loading = false, id = id, pendingRemoval = pending, profile = profile, access = initial)
            if (access != null) {
                observation =
                    viewModelScope.launch {
                        access.collect { current -> mutableState.value = state.value.copy(access = current) }
                    }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            val pending = owner.pendingRemovalId()
            mutableState.value =
                LauncherState(
                    loading = false,
                    pendingRemoval = pending,
                    error =
                        if (pending ==
                            null
                        ) {
                            "Could not load the saved host. Retry."
                        } else {
                            "Removal incomplete. Retry removal of this host."
                        },
                )
        }
    }

    fun retryLoad() {
        if (state.value.loading || state.value.busy) return
        mutableState.value = state.value.copy(loading = true, error = null)
        viewModelScope.launch { reload() }
    }

    fun save(input: SetupInput) {
        val save = submit ?: return
        submit = null
        mutableState.value = state.value.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                val id = save(input)
                reload()
                if (id != null && state.value.id == id) connect()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                reload()
                mutableState.value = state.value.copy(error = "Save could not be confirmed. Review the saved host before connecting.")
            }
        }
    }

    fun connect() {
        val current = state.value
        val id = current.id ?: return
        if (current.pendingRemoval != null || current.busy) return
        viewModelScope.launch { owner.connect(id) }
    }

    fun retryTrust() {
        val id = state.value.id ?: return
        viewModelScope.launch { owner.retryTrust(id) }
    }

    fun disconnect() {
        val id = state.value.id ?: return
        viewModelScope.launch { owner.disconnect(id) }
    }

    fun remove() {
        val id = state.value.id ?: return
        if (state.value.busy) return
        mutableState.value = state.value.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                if (owner.removeConfirmed(id)) reload() else removalFailed(id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                removalFailed(id)
            }
        }
    }

    fun retryRemoval() {
        if (state.value.pendingRemoval == null || state.value.busy) return
        mutableState.value = state.value.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                if (owner.retryPendingRemoval()) reload() else removalFailed(state.value.pendingRemoval)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                removalFailed(state.value.pendingRemoval)
            }
        }
    }

    private fun removalFailed(id: UUID?) {
        observation?.cancel()
        mutableState.value =
            state.value.copy(
                busy = false,
                id = null,
                pendingRemoval = id,
                access = null,
                error = "Removal incomplete. Retry removal of this host.",
            )
    }
}

internal data class LauncherState(
    val loading: Boolean = true,
    val id: UUID? = null,
    val pendingRemoval: UUID? = null,
    val busy: Boolean = false,
    val profile: SavedHostOwner.ProfileSummary? = null,
    val access: ForegroundConnection.Access? = null,
    val error: String? = null,
)
