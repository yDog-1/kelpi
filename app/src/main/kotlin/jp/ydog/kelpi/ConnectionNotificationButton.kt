package jp.ydog.kelpi

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
internal fun ConnectionNotificationButton() {
    val context = LocalContext.current
    val notificationManager = remember(context) { context.getSystemService(NotificationManager::class.java) }
    var notificationsEnabled by rememberSaveable { mutableStateOf(notificationManager.areNotificationsEnabled()) }
    var showDialog by rememberSaveable { mutableStateOf(false) }

    fun updatePermission() {
        val enabled = notificationManager.areNotificationsEnabled()
        if (enabled && !notificationsEnabled) SshConnectionService.refreshNotification(context)
        notificationsEnabled = enabled
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { updatePermission() }
    LifecycleResumeEffect(notificationManager) {
        updatePermission()
        onPauseOrDispose {}
    }
    val title = stringResource(R.string.ssh_connection_notification_control)
    TextButton(onClick = { showDialog = true }) { Text(title) }
    if (showDialog) {
        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text(title) },
            text = {
                Column {
                    Text(stringResource(R.string.ssh_connection_notification_explanation))
                    TextButton(onClick = {
                        context.startActivity(
                            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                        )
                    }) { Text(stringResource(R.string.ssh_connection_notification_settings)) }
                }
            },
            confirmButton = {
                if (!notificationsEnabled) {
                    TextButton(onClick = { permission.launch(Manifest.permission.POST_NOTIFICATIONS) }) {
                        Text(stringResource(R.string.ssh_connection_notification_allow))
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showDialog = false }) { Text(stringResource(R.string.ssh_connection_notification_close)) }
            },
        )
    }
}
