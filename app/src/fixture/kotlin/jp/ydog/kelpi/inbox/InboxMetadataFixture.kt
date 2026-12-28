package jp.ydog.kelpi.inbox

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import jp.ydog.kelpi.session.InventoryFreshness
import jp.ydog.kelpi.session.PiActivity
import jp.ydog.kelpi.session.PiProcess
import jp.ydog.kelpi.session.PiSessionId
import jp.ydog.kelpi.session.chatFixtureSessions
import java.util.UUID

// Synthetic snapshots only; no remote host or private account is used.
@Composable
internal fun InboxMetadataFixture(metadata: InboxMetadata) {
    val shared = remember { chatFixtureSessions() }
    val first = shared[0]
    val second = shared[1]
    val firstIdentity = checkNotNull(first.chat)
    val replacement =
        first.copy(chat = firstIdentity.copy(process = PiProcess(333, "44"), session = PiSessionId("replacement")))
    var step by remember { mutableIntStateOf(0) }
    val host = UUID(0, 171)
    val tracker = remember(step >= 3) { InboxTracker(host, metadata) }
    val rows by tracker.rows.collectAsState()
    LaunchedEffect(step) {
        val firstDone = first.copy(piActivity = PiActivity.Done)
        val secondNeedsInput = second.copy(piActivity = PiActivity.NeedsInput)
        val sessions =
            when (step) {
                0 -> {
                    listOf(first.copy(piActivity = PiActivity.Working), second.copy(piActivity = PiActivity.Idle))
                }

                3 -> {
                    listOf(first.copy(piActivity = PiActivity.Unknown), second.copy(piActivity = PiActivity.Unknown))
                }

                5 -> {
                    listOf(secondNeedsInput)
                }

                6 -> {
                    listOf(replacement.copy(piActivity = PiActivity.Done), secondNeedsInput)
                }

                else -> {
                    listOf(firstDone, secondNeedsInput)
                }
            }
        tracker.update(sessions, InventoryFreshness.CURRENT, emptyMap())
    }
    MaterialTheme {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.systemBarsPadding()) {
                val next =
                    listOf(
                        "Finish first and alert second",
                        "Rename first",
                        "Reconnect",
                        "Restore activity",
                        "Remove first",
                        "Replace first",
                    )
                if (step < next.size) TextButton(onClick = { step++ }) { Text(next[step]) }
                InboxScreen(
                    rows = rows,
                    agentName = { key -> if (step >= 2 && key == firstIdentity.key) "Renamed" else "Agent" },
                    onOpen = {},
                    emptyState = InboxEmptyState.ConfirmedEmpty,
                    onTogglePin = tracker::togglePin,
                    onMarkRead = tracker::markRead,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}
