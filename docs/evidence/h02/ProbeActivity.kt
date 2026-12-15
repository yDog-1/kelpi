package probe

import android.app.Activity
import android.content.ContextWrapper
import android.os.Build
import android.os.Bundle
import android.util.Log
import jp.ydog.kelpi.history.appPrivateHistoryReader
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

class ProbeActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        try {
            probe()
            Log.i(TAG, "PASS")
        } catch (failure: Exception) {
            Log.e(TAG, "FAIL", failure)
        }
    }

    private fun probe() {
        val base = filesDir.toPath()
        val canonicalBase = base.toRealPath()
        val parents = Files.createTempDirectory(base, "h02-")
        val root = Files.createDirectory(parents.resolve("history"))
        val outside = Files.createTempDirectory(cacheDir.toPath(), "h02-outside-")
        val secret = outside.resolve("secret.jsonl")
        val payload = fixture("synthetic", "expected synthetic text")
        Files.write(root.resolve("ok.jsonl"), payload)
        Files.write(secret, fixture("secret", "must not read"))
        Files.createSymbolicLink(root.resolve("outside.jsonl"), secret)
        Files.createSymbolicLink(root.resolve("inside.jsonl"), Paths.get("ok.jsonl"))
        Files.createSymbolicLink(parents.resolve("outside-parent"), outside.parent)
        Files.createSymbolicLink(parents.resolve("inside-root"), root)

        val prefix = parents.fileName.toString()
        val request = "$prefix/history"
        val outsideRequest = "$prefix/outside-parent/${outside.fileName}"
        val insideRequest = "$prefix/inside-root"
        val requests = listOf(request, outsideRequest, insideRequest)
        val result = appPrivateHistoryReader(this, "test", requests).browse()
        val provider = Files.newDirectoryStream(root).use { it.javaClass.name }
        val slash = runCatching { Files.newDirectoryStream(Paths.get("/")).use { } }.exceptionOrNull()
        Log.i(TAG, "api=${Build.VERSION.SDK_INT} provider=$provider slash=${slash?.javaClass?.simpleName}")
        Log.i(TAG, "conversations=${result.conversations} rejected=${result.rejected.sorted()} bytes=${result.bytesRead}")
        val conversation = result.conversations.single()
        check(conversation.id.root == canonicalBase.resolve(request) && conversation.id.file == "ok.jsonl")
        check(conversation.messages.single().text == "expected synthetic text")
        check(result.bytesRead == payload.size.toLong())
        check(result.rejected.size == 4)
        check(
            result.rejected.map { it.substringBefore(": ") }.toSet() ==
                setOf("$request/outside.jsonl", "$request/inside.jsonl", outsideRequest, insideRequest)
                    .map { canonicalBase.resolve(it).toString() }.toSet(),
        )

        fun checkAlias(alias: Path) {
            val context = object : ContextWrapper(this) {
                override fun getFilesDir() = alias.toFile()
            }
            val aliased = appPrivateHistoryReader(context, "test", requests).browse()
            check(aliased.copy(rejected = aliased.rejected.sorted()) == result.copy(rejected = result.rejected.sorted()))
        }
        checkAlias(Files.createSymbolicLink(outside.resolve("files-alias"), base))
        val androidAlias = Paths.get("/data/data", packageName, "files")
        if (androidAlias != base && Files.isSameFile(androidAlias, base)) {
            checkAlias(androidAlias)
            Log.i(TAG, "Context alias $base = $androidAlias, canonical=$canonicalBase")
        }
        check(runCatching { appPrivateHistoryReader(this, "test", listOf("../cache")) }.exceptionOrNull() is IllegalArgumentException)
        Log.i(TAG, "Trusted base alias preserves results; ../cache rejected")
    }

    private fun fixture(id: String, text: String) = (
        """{"type":"session","version":3,"id":"$id"}""" + "\n" +
            """{"type":"message","message":{"role":"user","content":"$text"}}""" + "\n"
    ).toByteArray()

    private companion object {
        const val TAG = "H02PROBE"
    }
}
