package jp.ydog.kelpi.k02backup

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import java.io.File
import java.util.UUID
import jp.ydog.kelpi.hoststorage.HostProfile
import jp.ydog.kelpi.hoststorage.HostProfileStore

class BackupFixture : Instrumentation() {
    private var phase: String? = null
    private var nonce: String? = null

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        phase = arguments?.getString("phase")
        nonce = arguments?.getString("nonce")
        start()
    }

    override fun onStart() {
        val result = runCatching {
            check(targetContext.packageName == "jp.ydog.kelpi.k02backup")
            val runNonce = requireNotNull(nonce)
            check(runNonce.matches(Regex("[0-9a-f]{32}")))
            val positive = File(targetContext.filesDir, "k02-positive.txt")
            val negative = File(targetContext.noBackupFilesDir, "k02-negative.txt")
            val record = File(targetContext.noBackupFilesDir, "host-profiles-v1/$id")
            val store = HostProfileStore(targetContext)
            when (phase) {
                "seed" -> {
                    check(!positive.exists() && !negative.exists() && !record.exists())
                    positive.writeText(runNonce)
                    negative.writeText(canary)
                    store.save(id, HostProfile("synthetic.invalid", 22, "fixture", byteArrayOf(1, 2), byteArrayOf(3, 4)))
                    check(store.load(id)?.host == "synthetic.invalid")
                    check(record.isFile && negative.readText() == canary)
                    "SEED_PASS"
                }
                "fresh" -> {
                    check(!positive.exists() && !negative.exists() && !record.exists() && store.ids().isEmpty())
                    "FRESH_PASS"
                }
                "verify" -> {
                    check(positive.readText() == runNonce) { "positive filesDir canary missing or changed" }
                    check(!negative.exists()) { "noBackup canary restored" }
                    check(!record.exists() && store.ids().isEmpty()) { "noBackup profile restored" }
                    "RESTORE_PASS"
                }
                else -> error("phase must be seed, fresh, or verify")
            }
        }
        finish(
            if (result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply { putString("stream", "\n${result.getOrElse { "FAIL: $it" }}\n") },
        )
    }
}

private val id = UUID.fromString("00112233-4455-4677-8899-aabbccddeeff")
private const val canary = "K02 synthetic backup control v1"
