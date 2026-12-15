package jp.ydog.kelpi.s05

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme

class LiveFixtureActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                DevelopmentConnection("S05 test fixture · one send", fixture = true) {
                    HostConfig(
                        "127.0.0.1",
                        intent.getIntExtra("port", 0),
                        requireNotNull(intent.getStringExtra("user")),
                        requireNotNull(intent.getStringExtra("hostKey")),
                        intent.getStringExtra("structuredTerminal"),
                        cacheDir.resolve("s05-client-key"),
                    )
                }
            }
        }
    }
}
