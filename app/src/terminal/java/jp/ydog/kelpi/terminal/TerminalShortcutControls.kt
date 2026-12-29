package jp.ydog.kelpi.terminal

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun TerminalShortcutRow(
    layout: TerminalShortcutLayout,
    send: ((TerminalShortcut) -> Unit)?,
    onEdit: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
            layout.entries.filter { it.visible }.forEach { (key) ->
                key(key) {
                    TextButton(onClick = { send?.invoke(key) }, enabled = send != null) { Text(key.label) }
                }
            }
        }
        TextButton(onClick = onEdit) { Text("Edit keys") }
    }
}

@Composable
internal fun TerminalShortcutEditor(
    layout: TerminalShortcutLayout,
    onChange: (TerminalShortcutLayout) -> Unit,
    onDone: () -> Unit,
) {
    BackHandler(onBack = onDone)
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
            Text("Terminal shortcuts", style = MaterialTheme.typography.titleLarge)
            Text("Choose which keys to show and use the arrows to change their order. Changes save automatically.")
            layout.entries.forEachIndexed { index, (key, visible) ->
                key(key) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            Modifier.weight(1f).toggleable(visible, role = Role.Checkbox) { onChange(layout.setVisible(key, it)) },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = visible, onCheckedChange = null)
                            Text(key.label, Modifier.padding(8.dp))
                        }
                        MoveKeyButton(key, earlier = true, enabled = index > 0) { onChange(layout.move(key, -1)) }
                        MoveKeyButton(key, earlier = false, enabled = index < layout.entries.lastIndex) {
                            onChange(layout.move(key, 1))
                        }
                    }
                }
            }
            Row {
                TextButton(onClick = { onChange(TerminalShortcutLayout.Default) }) { Text("Reset to defaults") }
                TextButton(onClick = onDone) { Text("Done") }
            }
        }
    }
}

@Composable
private fun MoveKeyButton(
    key: TerminalShortcut,
    earlier: Boolean,
    enabled: Boolean,
    move: () -> Unit,
) {
    val direction = if (earlier) "earlier" else "later"
    TextButton(
        onClick = move,
        modifier = Modifier.semantics { contentDescription = "Move ${key.label} $direction" },
        enabled = enabled,
    ) {
        Text(if (earlier) "↑" else "↓")
    }
}
