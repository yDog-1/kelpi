package jp.ydog.kelpi.probe

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import jp.ydog.herdr.kt.protocol.JsonLineCodec

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val codec = JsonLineCodec()
        val message = "{\"jsonrpc\":\"2.0\"}"
        check(codec.feed(codec.encode(message)).message == message)
        setContent { Text("herdr-kt codec: $message") }
    }
}
