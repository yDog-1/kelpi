package jp.ydog.kelpi.setup

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import jp.ydog.kelpi.keys.SshKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface KeyState {
    data object Empty : KeyState

    data object Loading : KeyState

    data class Ready(
        val key: SshKey,
    ) : KeyState

    data class Error(
        val message: String,
    ) : KeyState
}

/** Internal setup surface. The caller owns the key after submission. */
@Composable
internal fun SetupScreen(onSubmit: (SetupInput) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("22") }
    var username by remember { mutableStateOf("") }
    var hostKey by remember { mutableStateOf("") }
    var confirmed by remember { mutableStateOf(false) }
    var keyState by remember { mutableStateOf<KeyState>(KeyState.Empty) }
    var job by remember { mutableStateOf<Job?>(null) }
    var generation by remember { mutableStateOf(0) }
    var pickerGeneration by remember { mutableStateOf<Int?>(null) }

    fun clearKey() {
        generation++
        job?.cancel()
        job = null
        keyState = KeyState.Empty
    }

    fun loadKey(load: () -> SshKey) {
        clearKey()
        val current = generation
        keyState = KeyState.Loading
        job =
            scope.launch {
                try {
                    val key = withContext(Dispatchers.IO) { load() }
                    if (current == generation) keyState = KeyState.Ready(key)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (current ==
                        generation
                    ) {
                        keyState = KeyState.Error("Could not load the private key. Use an unencrypted PKCS#8 PEM RSA key.")
                    }
                }
            }
    }

    DisposableEffect(Unit) {
        onDispose { clearKey() }
    }

    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null && pickerGeneration == generation) {
                loadKey {
                    val input = requireNotNull(context.contentResolver.openInputStream(uri))
                    input.use { SshKey.import(it) }
                }
            }
        }

    val draft =
        SetupDraft().apply {
            this.host = host
            this.port = port
            this.username = username
            this.hostKey = hostKey
            credential = (keyState as? KeyState.Ready)?.key
            this.confirmed = confirmed
        }
    val fingerprint = draft.hostKeyPreview()?.fingerprint
    val validation = draft.validate()
    val errors = (validation as? SetupValidation.Invalid)?.errors.orEmpty()
    val validInput = (validation as? SetupValidation.Valid)?.value

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("SSH setup", style = MaterialTheme.typography.headlineMedium)
        Text("This screen prepares setup details only. It does not connect or save a host.")
        OutlinedTextField(value = host, onValueChange = {
            host = it
            confirmed = false
        }, label = { Text("Host") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = port, onValueChange = {
            port = it
            confirmed = false
        }, label = { Text("Port") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            value = username,
            onValueChange = { username = it },
            label = { Text("Username") },
            modifier = Modifier.fillMaxWidth(),
        )
        if ((host.isNotEmpty() && SetupField.Host in errors) || SetupField.Port in errors ||
            (username.isNotEmpty() && SetupField.Username in errors)
        ) {
            Text("Enter a valid host, port (1–65535), and username without whitespace.", color = MaterialTheme.colorScheme.error)
        }
        OutlinedTextField(
            value = hostKey,
            onValueChange = {
                hostKey = it
                confirmed = false
            },
            label = { Text("SSH host public key") },
            modifier = Modifier.fillMaxWidth(),
        )
        if (hostKey.isNotBlank() && SetupField.HostKey in errors) {
            Text("Invalid SSH host public key. Enter a supported OpenSSH public key.", color = MaterialTheme.colorScheme.error)
        }
        Text("Obtain the host key from a trusted source and compare its fingerprint before continuing.")
        fingerprint?.let {
            Text("Host fingerprint: $it")
            androidx.compose.foundation.layout.Row {
                Checkbox(checked = confirmed, onCheckedChange = { confirmed = it })
                Text("I verified this fingerprint")
            }
        }
        Button(onClick = { loadKey { SshKey.generate() } }) { Text("Generate key") }
        Button(onClick = {
            clearKey()
            pickerGeneration = generation
            picker.launch(arrayOf("*/*"))
        }) { Text("Import private key") }
        Text("Import supports unencrypted PKCS#8 PEM RSA keys.")
        when (val state = keyState) {
            KeyState.Empty -> Unit
            KeyState.Loading -> Text("Preparing key…")
            is KeyState.Error -> Text(state.message, color = MaterialTheme.colorScheme.error)
            is KeyState.Ready -> {
                Text("Install this public key on the host:")
                Text(state.key.authorizedKey)
            }
        }
        Button(
            onClick = {
                if (validInput != null) {
                    clearKey()
                    onSubmit(validInput)
                }
            },
            enabled = validInput != null,
        ) { Text("Continue") }
    }
}
