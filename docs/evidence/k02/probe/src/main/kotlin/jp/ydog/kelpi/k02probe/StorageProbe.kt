package jp.ydog.kelpi.k02probe

import android.app.Activity
import android.app.Instrumentation
import android.content.ContextWrapper
import android.os.Bundle
import jp.ydog.kelpi.hoststorage.HostProfile
import jp.ydog.kelpi.hoststorage.HostProfileStore
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.UUID

class StorageProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        check(targetContext.packageName == "jp.ydog.kelpi.k02probe")
        val cases: List<Pair<String, Fixture.() -> Unit>> =
            listOf(
                "interrupted first save" to { interruptedFirstSave() },
                "existing record and pending write" to { existingRecord() },
                "legacy backup and pending write" to { legacyBackup() },
                "tampered ciphertext" to { tamperedCiphertext() },
                "ciphertext copied to another UUID" to { copiedCiphertext() },
                "legacy partial first save" to { legacyPartialFirstSave() },
                "missing key with a committed record" to { missingKey() },
                "storage directory I/O failure" to { directoryFailure() },
                "read I/O failure blocks replacement" to { readFailure() },
                "staging and delete I/O failures" to { stagingAndDeleteFailures() },
                "rename I/O failure preserves backup" to { renameFailure() },
            )
        var failures = 0
        val output =
            cases.joinToString("\n", prefix = "\n", postfix = "\n") { (name, test) ->
                val fixture = Fixture()
                try {
                    fixture.test()
                    "PASS $name"
                } catch (failure: Exception) {
                    failures++
                    "FAIL $name: $failure"
                } finally {
                    fixture.close()
                }
            }
        finish(
            if (failures == 0) Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply { putString("stream", "$output${cases.size - failures}/${cases.size} passed\n") },
        )
    }

    private inner class Fixture {
        private val root = Files.createTempDirectory(targetContext.noBackupFilesDir.toPath(), "k02-").toFile()
        private val context =
            object : ContextWrapper(targetContext) {
                override fun getNoBackupFilesDir(): File = root
            }
        private val directory = File(root, "host-profiles-v1")
        private val base = File(directory, "$id")
        private val pending = File(directory, "$id.new")
        private val backup = File(directory, "$id.bak")

        init {
            removeKey()
        }

        fun interruptedFirstSave() {
            check(store().load(id) == null)
            check(store().ids().isEmpty())
            check(directory.mkdir())
            pending.writeBytes(byteArrayOf(1, 2, 3))
            check(store().load(id) == null)
            check(store().ids().isEmpty())
            store().save(id, original)
            checkStored(original)
        }

        fun existingRecord() {
            store().save(id, original)
            pending.writeBytes(byteArrayOf(1, 2, 3))
            check(store().ids() == listOf(id))
            checkStored(original)
            store().save(id, replacement)
            checkStored(replacement)
            store().delete(id)
            check(store().load(id) == null)
            check(store().ids().isEmpty())
        }

        fun legacyBackup() {
            store().save(id, original)
            Files.move(base.toPath(), backup.toPath())
            base.writeBytes(byteArrayOf(1, 2, 3))
            pending.writeBytes(byteArrayOf(4, 5, 6))
            check(store().ids() == listOf(id))
            checkStored(original)
            store().save(id, replacement)
            checkStored(replacement)
            check(store().ids() == listOf(id))
        }

        fun tamperedCiphertext() {
            store().save(id, original)
            val tampered = base.readBytes().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
            for (record in listOf(base, backup)) {
                record.writeBytes(tampered)
                if (record == backup) Files.delete(base.toPath())
                fails<GeneralSecurityException>("load tampered ${record.name}") { store().load(id) }
                fails<GeneralSecurityException>("save over tampered ${record.name}") { store().save(id, replacement) }
                check(record.readBytes().contentEquals(tampered))
            }
        }

        fun copiedCiphertext() {
            store().save(id, original)
            val copied = File(directory, "$otherId")
            val ciphertext = base.readBytes()
            copied.writeBytes(ciphertext)
            fails<GeneralSecurityException>("load ciphertext copied to another UUID") { store().load(otherId) }
            fails<GeneralSecurityException>("save over ciphertext copied to another UUID") { store().save(otherId, replacement) }
            check(copied.readBytes().contentEquals(ciphertext))
            checkStored(original)
        }

        fun legacyPartialFirstSave() {
            store().save(otherId, original)
            val partial = byteArrayOf(1, 2, 3)
            base.writeBytes(partial)
            fails<IllegalArgumentException>("load ambiguous legacy base") { store().load(id) }
            fails<IllegalArgumentException>("save over ambiguous legacy base") { store().save(id, replacement) }
            check(base.readBytes().contentEquals(partial))
            store().delete(id)
            store().save(id, replacement)
            checkStored(replacement)
        }

        fun missingKey() {
            store().save(id, original)
            val ciphertext = base.readBytes()
            Files.move(base.toPath(), backup.toPath())
            pending.writeBytes(byteArrayOf(1, 2, 3))
            removeKey()
            check(store().ids() == listOf(id))
            fails<IllegalStateException>("load without key") { store().load(id) }
            fails<IllegalStateException>("save same UUID without key") { store().save(id, replacement) }
            fails<IllegalStateException>("save another UUID without key") { store().save(otherId, replacement) }
            check(!keyStore().containsAlias(ALIAS))
            check(backup.readBytes().contentEquals(ciphertext))
            store().delete(id)
            store().save(otherId, replacement)
            check(store().load(otherId)?.host == replacement.host)
        }

        fun directoryFailure() {
            directory.writeText("not a directory")
            fails<IOException>("list with invalid storage directory") { store().ids() }
            fails<IOException>("load with invalid storage directory") { store().load(id) }
            fails<IOException>("save with invalid storage directory") { store().save(id, replacement) }
            fails<IOException>("delete with invalid storage directory") { store().delete(id) }
            check(directory.readText() == "not a directory")
            check(!keyStore().containsAlias(ALIAS))
        }

        fun readFailure() {
            store().save(id, original)
            check(base.setReadable(false))
            try {
                fails<IOException>("load unreadable ciphertext") { store().load(id) }
                fails<IOException>("save over unreadable ciphertext") { store().save(id, replacement) }
            } finally {
                check(base.setReadable(true))
            }
            checkStored(original)
        }

        fun stagingAndDeleteFailures() {
            store().save(id, original)
            check(pending.mkdir())
            File(pending, "blocker").writeText("can't delete this directory")
            fails<IOException>("save with blocked staging path") { store().save(id, replacement) }
            checkStored(original)
            fails<IOException>("delete with blocked staging path") { store().delete(id) }
            checkStored(original)
        }

        fun renameFailure() {
            store().save(id, original)
            Files.move(base.toPath(), backup.toPath())
            check(base.mkdir())
            File(base, "blocker").writeText("can't replace this directory")
            fails<IOException>("save with blocked rename") { store().save(id, replacement) }
            checkStored(original)
        }

        private fun checkStored(expected: HostProfile) {
            val actual = checkNotNull(store().load(id))
            check(actual.host == expected.host && actual.port == expected.port && actual.username == expected.username)
            check(actual.acceptsHostKey(expected.trustedHostKey()))
            check(actual.privateKey().contentEquals(expected.privateKey()))
        }

        private fun store() = HostProfileStore(context)

        fun close() {
            root.deleteRecursively()
            removeKey()
        }
    }
}

private const val ALIAS = "jp.ydog.kelpi.hoststorage.v1"
private val id = UUID.fromString("00112233-4455-4677-8899-aabbccddeeff")
private val otherId = UUID.fromString("10112233-4455-4677-8899-aabbccddeeff")
private val original = HostProfile("example.org", 22, "original", byteArrayOf(1, 2), byteArrayOf(3, 4))
private val replacement = HostProfile("example.net", 2222, "replacement", byteArrayOf(5, 6), byteArrayOf(7, 8))

private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

private fun removeKey() = keyStore().deleteEntry(ALIAS)

private inline fun <reified E : Exception> fails(
    label: String,
    block: () -> Unit,
) {
    val failure = runCatching(block).exceptionOrNull()
    check(failure is E) { "$label: expected ${E::class.java.simpleName}, got ${failure ?: "success"}" }
}
