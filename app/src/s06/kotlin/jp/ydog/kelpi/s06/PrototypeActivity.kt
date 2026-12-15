package jp.ydog.kelpi.s06

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import jp.ydog.kelpi.persistence.HostProfileId
import jp.ydog.kelpi.s05.DevelopmentConnection
import jp.ydog.kelpi.s05.HostConfig
import java.util.Properties
import java.util.UUID

class PrototypeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                DevelopmentConnection("One-host development prototype", fixture = false) {
                    val properties = Properties().apply { filesDir.resolve("s06.properties").inputStream().use { load(it) } }
                    HostConfig(
                        host = requireNotNull(properties.getProperty("host")),
                        port = requireNotNull(properties.getProperty("port")).toInt(),
                        user = requireNotNull(properties.getProperty("user")),
                        hostKey = requireNotNull(properties.getProperty("hostKey")),
                        structuredTerminal = properties.getProperty("structuredTerminal"),
                        key = filesDir.resolve("s06-client-key"),
                        draftProfileId =
                            properties.getProperty("draftProfileId")?.let {
                                val uuid = UUID.fromString(it)
                                require(uuid.toString().equals(it, ignoreCase = true)) { "Invalid draftProfileId" }
                                HostProfileId(uuid.toString())
                            },
                    )
                }
            }
        }
    }
}
