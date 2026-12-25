package jp.ydog.kelpi

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import jp.ydog.kelpi.persistence.DraftStore
import jp.ydog.kelpi.persistence.NotificationDisclosure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun NotificationSettings(
    onDismiss: () -> Unit,
    clearActivityNotifications: (() -> Unit)? = null,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf<NotificationDisclosure?>(null) }
    var busy by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(context) {
        try {
            selected = withContext(Dispatchers.IO) { DraftStore(context).use { it.notificationDisclosure() } }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "Could not load notification settings. Close and try again."
        } finally {
            busy = false
        }
    }

    fun save(value: NotificationDisclosure) {
        if (busy || value == selected) return
        busy = true
        error = null
        scope.launch {
            try {
                if (selected == NotificationDisclosure.Content && value == NotificationDisclosure.Hidden) {
                    clearActivityNotifications?.invoke()
                }
                withContext(Dispatchers.IO) { DraftStore(context).use { it.setNotificationDisclosure(value) } }
                selected = value
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Could not save notification settings. Try again."
            } finally {
                busy = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Notification content") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                Text(
                    if (clearActivityNotifications == null) {
                        "Agent activity delivery is not available yet. Choose what future activity notifications may show. " +
                            "Public lock screen notifications remain generic. If Android allows sensitive notifications " +
                            "on the lock screen, the event kind may appear there. Prompt and tool content is never shown."
                    } else {
                        "Choose what notifications may show. Public lock screen notifications remain generic. " +
                            "If Android allows sensitive notifications on the lock screen, the event kind may appear there. " +
                            "Prompt and tool content is never shown. " +
                            "Switching to generic activity clears existing activity notifications."
                    },
                )
                if (selected == null && error == null) Text("Loading…")
                if (selected != null) {
                    listOf(
                        NotificationDisclosure.Hidden to "Generic activity",
                        NotificationDisclosure.Content to "Event kind",
                    ).forEach { (value, label) ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .selectable(selected = selected == value, enabled = !busy, role = Role.RadioButton) { save(value) }
                                .padding(vertical = 4.dp)
                                .testTag("disclosure-${value.name.lowercase()}"),
                        ) {
                            RadioButton(selected = selected == value, onClick = null, enabled = !busy)
                            Text(label, Modifier.padding(start = 8.dp, top = 12.dp))
                        }
                    }
                }
                error?.let { Text(it) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("Done") } },
    )
}
