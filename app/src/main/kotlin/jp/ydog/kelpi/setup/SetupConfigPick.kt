package jp.ydog.kelpi.setup

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal class SetupConfigPick private constructor(
    val draft: SetupDraft,
    val selectedHostId: UUID?,
    previous: ConfigPickState.Result?,
) {
    val id = UUID.randomUUID().toString()
    private val scope = CoroutineScope(Dispatchers.IO)
    private val mutableState = MutableStateFlow<ConfigPickState?>(ConfigPickState.Picking(previous))
    val state = mutableState.asStateFlow()

    fun cancelPicker() {
        val picking = state.value as? ConfigPickState.Picking ?: return
        mutableState.value = picking.previous
    }

    fun pickerUnavailable() {
        val picking = state.value as? ConfigPickState.Picking ?: return
        mutableState.value = ConfigPickState.Result(picking.previous?.suggestions.orEmpty(), "No document picker is available.")
    }

    fun read(load: suspend () -> List<SshConfigSuggestion>?) {
        val picking = state.value as? ConfigPickState.Picking ?: return
        val resultState = mutableState
        if (!resultState.compareAndSet(picking, ConfigPickState.Reading)) return
        scope.launch {
            val result =
                try {
                    val loaded = load()
                    when {
                        loaded == null -> ConfigPickState.Result(message = "Could not read SSH config.")
                        loaded.isEmpty() -> ConfigPickState.Result(message = "No supported SSH config entries found.")
                        else -> ConfigPickState.Result(suggestions = loaded)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    ConfigPickState.Result(message = "Could not read SSH config.")
                }
            resultState.compareAndSet(ConfigPickState.Reading, result)
        }
    }

    fun clear() {
        pending.remove(id, this)
        mutableState.value = null
        scope.cancel()
    }

    companion object {
        private val pending = ConcurrentHashMap<String, SetupConfigPick>()

        fun start(
            draft: SetupDraft,
            selectedHostId: UUID?,
            previous: ConfigPickState.Result?,
        ): SetupConfigPick = SetupConfigPick(draft, selectedHostId, previous).also { pending[it.id] = it }

        fun restore(id: String?): SetupConfigPick? = id?.let(pending::get)
    }
}

internal sealed interface ConfigPickState {
    data class Picking(
        val previous: Result?,
    ) : ConfigPickState

    data object Reading : ConfigPickState

    data class Result(
        val suggestions: List<SshConfigSuggestion> = emptyList(),
        val message: String? = null,
    ) : ConfigPickState
}
