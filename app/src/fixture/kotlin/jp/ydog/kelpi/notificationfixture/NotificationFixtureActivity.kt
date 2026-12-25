package jp.ydog.kelpi.notificationfixture

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import jp.ydog.kelpi.NotificationSettings
import jp.ydog.kelpi.notification.AndroidNotificationPublisher
import jp.ydog.kelpi.notification.NotificationEvent
import jp.ydog.kelpi.notification.NotificationEventKind
import jp.ydog.kelpi.persistence.DraftStore
import jp.ydog.kelpi.persistence.NotificationDisclosure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class NotificationFixtureActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val publisher = AndroidNotificationPublisher(this)
        setContent {
            var settingsOpen by remember { mutableStateOf(false) }
            var reload by remember { mutableStateOf(0) }
            var disclosure by remember { mutableStateOf<NotificationDisclosure?>(null) }
            var busy by remember { mutableStateOf(true) }
            var status by remember { mutableStateOf("Loading setting") }
            var activeSnapshot by remember { mutableStateOf("Not inspected yet") }
            val permission =
                rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                    status = if (granted) "Permission granted" else "Permission denied"
                }
            LaunchedEffect(reload) {
                busy = true
                disclosure = null
                try {
                    disclosure =
                        withContext(Dispatchers.IO) {
                            DraftStore(applicationContext).use { it.notificationDisclosure() }
                        }
                    status = "Setting loaded"
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    status = "Could not load setting"
                } finally {
                    busy = false
                }
            }
            MaterialTheme {
                Column(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState())) {
                    Text("Synthetic notifications only. No host or live events are connected.")
                    Text("Disclosure: ${disclosure?.name ?: "unavailable"}")
                    Text(status)
                    Button(onClick = {
                        if (Build.VERSION.SDK_INT >= 33) {
                            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            status = "Runtime notification permission is not required on this Android version"
                        }
                    }) { Text("Request notification permission") }
                    Button(enabled = !busy, onClick = { settingsOpen = true }) { Text("Notification settings") }
                    if (settingsOpen) {
                        NotificationSettings(
                            onDismiss = {
                                settingsOpen = false
                                busy = true
                                reload++
                            },
                            clearActivityNotifications = { publisher.cancelActivityNotifications() },
                        )
                    }
                    Button(onClick = {
                        activeSnapshot =
                            try {
                                val active = getSystemService(NotificationManager::class.java).activeNotifications
                                if (active.isEmpty()) {
                                    "No active notifications"
                                } else {
                                    active.joinToString("\n\n") { entry ->
                                        val notification = entry.notification
                                        val public = notification.publicVersion
                                        "id=${entry.id} tag=${entry.tag} key=${entry.key} " +
                                            "posted=${entry.postTime} channel=${notification.channelId}\n" +
                                            "title=${notification.extras.getCharSequence(Notification.EXTRA_TITLE)}\n" +
                                            "text=${notification.extras.getCharSequence(Notification.EXTRA_TEXT)}\n" +
                                            "bigText=${notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)}\n" +
                                            "public title=${public?.extras?.getCharSequence(Notification.EXTRA_TITLE)}\n" +
                                            "public text=${public?.extras?.getCharSequence(Notification.EXTRA_TEXT)}\n" +
                                            "public bigText=${public?.extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)}"
                                    }
                                }
                            } catch (error: Exception) {
                                "Inspection failed: ${error.javaClass.simpleName}"
                            }
                    }) { Text("Inspect active notifications") }
                    Text("Active notifications snapshot: $activeSnapshot")
                    Button(onClick = {
                        val valid =
                            NotificationDisclosure.entries.all { choice ->
                                NotificationEventKind.entries.all { kind ->
                                    val notification = publisher.build(NotificationEvent(kind), choice)
                                    val public = notification.publicVersion
                                    val expected = if (choice == NotificationDisclosure.Hidden) "New activity" else kind.summary
                                    notification.visibility == Notification.VISIBILITY_PRIVATE &&
                                        notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() == "Kelpi" &&
                                        notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() == expected &&
                                        notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString() == expected &&
                                        public != null &&
                                        public.visibility == Notification.VISIBILITY_PUBLIC &&
                                        public.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() == "Kelpi" &&
                                        public.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() == "New activity" &&
                                        public.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().let {
                                            it == null || it == "New activity"
                                        }
                                }
                            }
                        status = if (valid) "Built notification checks passed" else "Built notification checks failed"
                    }) { Text("Check built notifications") }
                    NotificationEventKind.entries.forEach { kind ->
                        Button(
                            enabled = !busy && disclosure != null,
                            onClick = {
                                val event = NotificationEvent(kind)
                                val posted = publisher.publish(1, event, checkNotNull(disclosure))
                                status =
                                    if (posted) {
                                        "Submitted: ${kind.summary}. Display is not confirmed."
                                    } else {
                                        "Not submitted. Check Android notification settings."
                                    }
                            },
                        ) { Text("Post ${kind.summary}") }
                    }
                }
            }
        }
    }
}
