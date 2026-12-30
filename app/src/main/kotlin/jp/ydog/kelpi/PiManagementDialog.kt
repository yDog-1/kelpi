package jp.ydog.kelpi

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import jp.ydog.kelpi.hoststorage.PiExtensionManager.Result
import jp.ydog.kelpi.hoststorage.SavedHostOwner.PiAction
import jp.ydog.kelpi.hoststorage.SavedHostOwner.ProfileSummary
import jp.ydog.kelpi.hoststorage.validPiDirectory

@Composable
internal fun PiManagementDialog(
    profile: ProfileSummary,
    state: PiHostState?,
    selectedPi: Boolean,
    setManagement: (String, Boolean) -> Unit,
    run: (PiAction) -> Unit,
    reload: () -> Unit,
    dismiss: () -> Unit,
) {
    val setting = state?.setting
    val enabled = setting?.enabled == true
    val ready = state != null && !state.busy && !state.settingUnavailable
    var directory by remember(setting) { mutableStateOf(setting?.directory.orEmpty()) }
    var confirmation by remember(setting) { mutableStateOf<PiAction?>(null) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Pi extension management") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${profile.username}@${profile.host}:${profile.port}\nHost fingerprint: ${profile.fingerprint}")
                state?.error?.let { Text(it) }
                if (state?.settingUnavailable == true) {
                    Text("Could not read the saved permission.")
                    TextButton(onClick = reload) { Text("Reload setting") }
                } else if (state == null) {
                    Text("Loading setting…")
                } else {
                    Text(if (enabled) "Management enabled for this host" else "Automatic updates off", Modifier.testTag("pi-permission"))
                    if (setting != null) Text("Approved directory: ${setting.directory}")
                    if (!enabled) {
                        OutlinedTextField(
                            value = directory,
                            onValueChange = { if (it.length <= 1024) directory = it },
                            enabled = ready,
                            singleLine = true,
                            label = { Text("Absolute Pi extensions directory") },
                            modifier = Modifier.testTag("pi-directory"),
                        )
                    }
                    Text(
                        "Confirm the existing extensions directory this SSH account actually uses. " +
                            "Kelpi may install or update only its bridge there, for chat and history in new Pi sessions. " +
                            "It does not reload or stop Pi, type into the terminal, or disconnect chat. " +
                            "Disabling management leaves files in place.",
                    )
                    if (state.busy) Text("Pi management in progress…")
                    state.result?.let { Text(it.description(), Modifier.testTag("pi-management-result")) }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (enabled) {
                            TextButton(onClick = { setManagement(setting.directory, false) }, enabled = ready) {
                                Text("Disable management")
                            }
                        } else {
                            TextButton(onClick = { setManagement(directory, true) }, enabled = ready && validPiDirectory(directory)) {
                                Text("Enable management")
                            }
                        }
                        if (setting != null) {
                            TextButton(onClick = { run(PiAction.Check) }, enabled = ready) { Text("Check status") }
                            if (enabled) {
                                TextButton(onClick = { run(PiAction.Reconcile) }, enabled = ready && selectedPi) {
                                    Text("Check for update")
                                }
                                TextButton(onClick = { confirmation = PiAction.Install }, enabled = ready) { Text("Install bridge…") }
                            }
                            TextButton(onClick = { confirmation = PiAction.Delete }, enabled = ready) { Text("Delete managed files…") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("Close") } },
    )
    val action = confirmation
    if (action != null && setting != null) {
        val deleting = action == PiAction.Delete
        AlertDialog(
            onDismissRequest = { confirmation = null },
            title = { Text(if (deleting) "Delete managed Pi files?" else "Install the Pi bridge?") },
            text = {
                Text(
                    "${profile.username}@${profile.host}:${profile.port}\n${setting.directory}\n\n" +
                        if (deleting) {
                            "Only verified, unmodified Kelpi bridge files can be deleted. Existing Pi processes are left running. " +
                                "New Pi sessions will no longer load the deleted bridge. Avoid starting Pi or editing these files during deletion."
                        } else {
                            "Download the pinned Kelpi bridge for new Pi sessions. This will not replace an existing installation."
                        },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmation = null
                    run(action)
                }, enabled = ready) { Text(if (deleting) "Delete files" else "Install") }
            },
            dismissButton = { TextButton(onClick = { confirmation = null }) { Text("Cancel") } },
        )
    }
}

private fun Result.description(): String =
    when (this) {
        Result.NotAuthorized -> {
            "Pi management is not authorized for this host and directory."
        }

        Result.NoReleaseAsset -> {
            "Installation and updates are unavailable: this APK has no pinned Pi release asset."
        }

        Result.Missing -> {
            "No managed Pi bridge is installed in this directory."
        }

        Result.Compatible -> {
            "The installed bridge and selected running Pi support history."
        }

        Result.Insufficient -> {
            "The installed or available bridge lacks the required history interface."
        }

        Result.UpdateUnavailable -> {
            "This installation cannot be updated in place. No files were replaced."
        }

        Result.ReloadRequired -> {
            "A compatible bridge is installed. History in running Pi is not confirmed; open a new Pi or reload it yourself when idle."
        }

        Result.External -> {
            "The bridge is externally managed or modified. Kelpi will not overwrite or delete it."
        }

        Result.Unknown -> {
            "Pi bridge status could not be determined. Check the directory and SSH connection."
        }

        Result.Conflict -> {
            "Pi management refused: the directory or files are busy, changed, or could not be verified."
        }

        Result.Failed -> {
            "Pi management failed. Check the status before retrying."
        }

        Result.Unconfirmed -> {
            "The result could not be confirmed. Check the status before retrying."
        }

        Result.Removed -> {
            "Verified managed Pi bridge files were deleted. Running Pi sessions were not stopped."
        }
    }
