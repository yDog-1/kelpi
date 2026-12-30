package jp.ydog.kelpi.setup

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import kotlinx.coroutines.CancellationException

internal data class SshEndpoint(
    val host: String,
    val port: Int,
) {
    override fun toString(): String = if (':' in host) "[$host]:$port" else "$host:$port"
}

internal data class ObservedHostKey(
    val endpoint: SshEndpoint,
    val key: SshHostKey,
)

internal class HostKeyAttempt(
    val endpoint: SshEndpoint,
)

/** An observation can be approved only while its particular check is still active. */
internal class HostKeyCheck {
    var active by mutableStateOf<HostKeyAttempt?>(null)
        private set

    fun start(endpoint: SshEndpoint): HostKeyAttempt = HostKeyAttempt(endpoint).also { active = it }

    fun cancel(attempt: HostKeyAttempt? = active) {
        if (active === attempt) active = null
    }

    fun approve(
        attempt: HostKeyAttempt,
        key: SshHostKey,
    ): ObservedHostKey? {
        if (active !== attempt) return null
        active = null
        return ObservedHostKey(attempt.endpoint, key)
    }
}

@Composable
internal fun HostKeyVerificationDialog(
    check: HostKeyCheck,
    approve: (HostKeyAttempt, SshHostKey) -> Unit,
    previousFingerprint: String? = null,
) {
    val attempt = check.active ?: return
    key(attempt) {
        val lifecycle = LocalView.current.findViewTreeLifecycleOwner()?.lifecycle
        DisposableEffect(check, lifecycle) {
            val observer =
                LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_STOP) check.cancel(attempt)
                }
            lifecycle?.addObserver(observer)
            onDispose {
                lifecycle?.removeObserver(observer)
                check.cancel(attempt)
            }
        }
        HostKeyPrompt(attempt.endpoint, { check.cancel(attempt) }, { approve(attempt, it) }, previousFingerprint)
    }
}

@Composable
private fun HostKeyPrompt(
    endpoint: SshEndpoint,
    dismiss: () -> Unit,
    approve: (SshHostKey) -> Unit,
    previousFingerprint: String?,
) {
    val result by produceState<Result<SshHostKey>?>(null, endpoint) {
        value =
            try {
                Result.success(probeHostKey(endpoint))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Result.failure(failure)
            }
    }
    val observation = result?.getOrNull()
    val unchanged = observation != null && observation.fingerprint == previousFingerprint
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(if (previousFingerprint == null) "Verify SSH host key" else "Replace saved SSH host key?") },
        text = {
            SelectionContainer {
                Text(
                    when {
                        result == null -> {
                            "Checking $endpoint without signing in…"
                        }

                        observation == null -> {
                            "Could not check the host key for $endpoint. Check the address and network, then retry."
                        }

                        unchanged -> {
                            "The presented key for $endpoint matches the saved fingerprint. No replacement is needed."
                        }

                        else -> {
                            buildString {
                                append("$endpoint\n${observation.algorithm}\n${observation.fingerprint}\n\n")
                                append(
                                    "Verify this fingerprint through a trusted channel, such as the server console or your administrator. ",
                                )
                                append("Cancel if you cannot verify it.")
                                if (previousFingerprint != null) {
                                    append("\n\nSaved fingerprint: $previousFingerprint. ")
                                    append("Replacing it clears Pi extension management permission.")
                                }
                            }
                        }
                    },
                )
            }
        },
        confirmButton = {
            if (observation != null && !unchanged) {
                TextButton(onClick = { approve(observation) }) {
                    Text(if (previousFingerprint == null) "Trust and save" else "Trust replacement key")
                }
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
    )
}
