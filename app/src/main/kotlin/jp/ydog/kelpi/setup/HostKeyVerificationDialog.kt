package jp.ydog.kelpi.setup

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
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

@Composable
internal fun HostKeyVerificationDialog(
    endpoint: SshEndpoint,
    dismiss: () -> Unit,
    approve: (ObservedHostKey) -> Unit,
    previousFingerprint: String? = null,
) {
    val result by produceState<Result<ObservedHostKey>?>(null, endpoint, previousFingerprint) {
        value =
            try {
                Result.success(ObservedHostKey(endpoint, probeHostKey(endpoint)))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Result.failure(failure)
            }
    }
    val observation = result?.getOrNull()
    val unchanged = observation != null && observation.key.fingerprint == previousFingerprint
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
                                append("$endpoint\n${observation.key.algorithm}\n${observation.key.fingerprint}\n\n")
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
