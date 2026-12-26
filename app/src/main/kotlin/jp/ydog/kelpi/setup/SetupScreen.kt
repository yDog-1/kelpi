package jp.ydog.kelpi.setup

import android.content.ActivityNotFoundException
import android.content.ClipData
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import jp.ydog.kelpi.host.SetupInput
import jp.ydog.kelpi.keys.SshKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

/** Internal setup surface. The caller owns the key after submission. */
@Composable
internal fun SetupScreen(
    draft: SetupDraft,
    saving: Boolean = false,
    onConfigPickStarted: () -> Unit,
    onConfigPickFinished: () -> Unit,
    onSubmit: (SetupInput) -> Unit,
    onNotificationSettings: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var operation by remember { mutableStateOf<KeyOperation?>(null) }
    var keyError by remember { mutableStateOf<String?>(null) }
    var suggestions by remember { mutableStateOf<List<SshConfigSuggestion>>(emptyList()) }
    var configLoading by remember { mutableStateOf(false) }
    var configMessage by remember { mutableStateOf<String?>(null) }

    val configPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            onConfigPickFinished()
            if (uri != null) {
                configLoading = true
                scope.launch {
                    try {
                        val loaded =
                            runInterruptible(Dispatchers.IO) {
                                loadSshConfigSuggestions {
                                    context.contentResolver.openInputStream(uri) ?: throw java.io.IOException("Document unavailable")
                                }
                            }
                        suggestions = loaded.orEmpty()
                        configMessage =
                            when {
                                loaded == null -> "Could not read SSH config."
                                loaded.isEmpty() -> "No supported SSH config entries found."
                                else -> null
                            }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        suggestions = emptyList()
                        configMessage = "Could not read SSH config."
                    } finally {
                        configLoading = false
                    }
                }
            }
        }

    fun loadKey(
        error: String,
        load: () -> SshKey,
    ) {
        operation = KeyOperation.Loading
        keyError = null
        scope.launch {
            try {
                draft.credential = runInterruptible(Dispatchers.IO) { load() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                keyError = error
            } finally {
                operation = null
            }
        }
    }

    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            handleKeyPickerResult(
                document = uri,
                operation = operation,
                onImport = { selected ->
                    loadKey("Could not import the private key. Use an unencrypted PKCS#8 PEM RSA key up to 16 KiB.") {
                        val input = requireNotNull(context.contentResolver.openInputStream(selected))
                        input.use { SshKey.import(it) }
                    }
                },
                onCancel = { operation = null },
                onUnmatchedDocument = { keyError = "Setup was reset. Select the private key again." },
            )
        }

    val fingerprint = draft.hostKeyPreview()?.fingerprint
    val validation = draft.validate()
    val errors = (validation as? SetupValidation.Invalid)?.errors.orEmpty()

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
        Text("Save this host and connect using the verified fingerprint.")
        TextButton(
            onClick = onNotificationSettings,
            modifier = Modifier.testTag("notification-settings"),
        ) { Text("Activity notification settings") }
        TextButton(
            onClick = {
                onConfigPickStarted()
                try {
                    configPicker.launch(arrayOf("*/*"))
                } catch (_: ActivityNotFoundException) {
                    onConfigPickFinished()
                    configMessage = "No document picker is available."
                }
            },
            enabled = !saving && !configLoading,
            modifier = Modifier.testTag("setup-import-config"),
        ) { Text("Choose SSH config") }
        if (configLoading) Text("Reading SSH config…")
        configMessage?.let { Text(it) }
        suggestions.forEach { suggestion ->
            TextButton(
                onClick = { draft.applySuggestion(suggestion) },
                enabled = !saving && !configLoading,
            ) { Text(suggestion.alias) }
        }
        OutlinedTextField(
            value = draft.host,
            onValueChange = { draft.host = it },
            label = { Text("Host") },
            enabled = !saving,
            modifier = Modifier.fillMaxWidth().testTag("setup-host"),
        )
        OutlinedTextField(
            value = draft.port,
            onValueChange = { draft.port = it },
            label = { Text("Port") },
            enabled = !saving,
            modifier = Modifier.fillMaxWidth().testTag("setup-port"),
        )
        OutlinedTextField(
            value = draft.username,
            onValueChange = { draft.username = it },
            label = { Text("Username") },
            enabled = !saving,
            modifier = Modifier.fillMaxWidth().testTag("setup-username"),
        )
        if (draft.host.isNotEmpty() && SetupField.Host in errors) {
            Text("Enter a hostname or an IP address without brackets, a port, or a URL.", color = MaterialTheme.colorScheme.error)
        }
        if (SetupField.Port in errors) {
            Text("Enter a port from 1 to 65535.", color = MaterialTheme.colorScheme.error)
        }
        if (draft.username.isNotEmpty() && SetupField.Username in errors) {
            Text("Enter a username without whitespace, @, or a colon.", color = MaterialTheme.colorScheme.error)
        }
        OutlinedTextField(
            value = draft.hostKey,
            onValueChange = { draft.hostKey = it },
            label = { Text("SSH host public key") },
            enabled = !saving,
            modifier = Modifier.fillMaxWidth().testTag("setup-host-key"),
        )
        if (draft.hostKey.isNotBlank() && SetupField.HostKey in errors) {
            Text("Paste one OpenSSH RSA host public key line (ssh-rsa, 2048–8192 bits).", color = MaterialTheme.colorScheme.error)
        }
        Text(
            "Obtain the server RSA public key through a trusted administrator channel. On the server, run ssh-keygen -lf /etc/ssh/ssh_host_rsa_key.pub and compare the fingerprint. Do not use ssh-keyscan as proof. This server key is not Kelpi’s client key for authorized_keys.",
        )
        fingerprint?.let {
            Text("Host fingerprint: $it")
            Row {
                Checkbox(
                    checked = draft.confirmed,
                    enabled = !saving && SetupField.Host !in errors && SetupField.Port !in errors,
                    modifier = Modifier.testTag("setup-confirm-fingerprint"),
                    onCheckedChange = { draft.confirmed = it },
                )
                Text("I verified this fingerprint for this host and port")
            }
        }
        Button(
            onClick = {
                if (operation == null) loadKey("Could not generate a private key.") { SshKey.generate() }
            },
            enabled = !saving && operation == null,
            modifier = Modifier.testTag("setup-generate-key"),
        ) { Text("Generate key") }
        Button(
            onClick = {
                if (operation == null) {
                    operation = KeyOperation.Picking
                    keyError = null
                    try {
                        picker.launch(arrayOf("*/*"))
                    } catch (_: ActivityNotFoundException) {
                        operation = null
                        keyError = "No document picker is available."
                    }
                }
            },
            enabled = !saving && operation == null,
            modifier = Modifier.testTag("setup-import-key"),
        ) { Text("Import private key") }
        Text("Import supports unencrypted PKCS#8 PEM RSA keys.")
        if (operation == KeyOperation.Loading) Text("Preparing key…")
        keyError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        draft.credential?.let { credential ->
            val line = credential.authorizedKey
            Text("Install this public key on the host:")
            SelectionContainer { Text(line) }
            Button(onClick = {
                scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("SSH public key", line))) }
            }) { Text("Copy public key") }
        }
        Button(
            onClick = {
                if (operation == null) draft.consume()?.let(onSubmit)
            },
            enabled = !saving && operation == null && validation is SetupValidation.Valid,
            modifier = Modifier.testTag("save-connect"),
        ) { Text(if (saving) "Saving…" else "Save & Connect") }
    }
}
