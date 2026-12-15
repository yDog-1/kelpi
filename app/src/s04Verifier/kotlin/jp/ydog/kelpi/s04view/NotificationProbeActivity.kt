package jp.ydog.kelpi.s04view

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.connectbot.terminal.TerminalEmulatorFactory

class NotificationProbeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            val events = mutableListOf<String>()
            val terminal =
                TerminalEmulatorFactory.create(
                    onBell = { events.add("bell") },
                    onClipboardCopy = { events.add("clipboard") },
                    onProgressChange = { _, _ -> events.add("progress") },
                )
            try {
                val cases =
                    listOf(
                        "ordinary" to "hello\r\n",
                        "bel" to "\u0007",
                        "bel-twice" to "\u0007\u0007",
                        "osc9-bel" to "\u001b]9;fixture notification\u0007",
                        "osc9-st" to "\u001b]9;fixture notification\u001b\\",
                        "osc777" to "\u001b]777;notify;title;body\u001b\\",
                        "osc99" to "\u001b]99;i=1;fixture notification\u001b\\",
                        "title-bel" to "\u001b]0;fixture title\u0007",
                        "progress" to "\u001b]9;4;1;50\u001b\\",
                        "hyperlink" to "\u001b]8;;https://example.invalid\u001b\\link\u001b]8;;\u001b\\",
                        "malformed" to "\u001b]not-a-command;data\u001b\\",
                        "control" to "\u001b[31mred\u001b[0m",
                    )
                for ((name, bytes) in cases) {
                    events.clear()
                    terminal.writeInput(bytes.toByteArray())
                    delay(250)
                    Log.i("N02Probe", "$name: ${events.joinToString(",").ifEmpty { "none" }}")
                }
                events.clear()
                terminal.writeInput("\u001b]9;split".toByteArray())
                delay(250)
                Log.i("N02Probe", "split-prefix: ${events.joinToString(",").ifEmpty { "none" }}")
                events.clear()
                terminal.writeInput(" notification\u0007".toByteArray())
                delay(250)
                Log.i("N02Probe", "split-suffix: ${events.joinToString(",").ifEmpty { "none" }}")
                events.clear()
                terminal.writeInput("\u0007".toByteArray())
                terminal.close()
                delay(250)
                Log.i("N02Probe", "close-pending: ${events.joinToString(",").ifEmpty { "none" }}")
                Log.i("N02Probe", "DONE")
            } finally {
                terminal.close()
                finish()
            }
        }
    }
}
