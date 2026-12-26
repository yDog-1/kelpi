package jp.ydog.kelpi.setup

import android.content.ContentResolver
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.os.CancellationSignal
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal suspend fun readSshConfigDocument(
    resolver: ContentResolver,
    uri: Uri,
): List<SshConfigSuggestion>? =
    suspendCancellableCoroutine { read ->
        val signal = CancellationSignal()
        val opened = AtomicReference<AssetFileDescriptor>()
        read.invokeOnCancellation {
            try {
                signal.cancel()
            } finally {
                opened.getAndSet(null)?.closeDocument()
            }
        }
        try {
            val suggestions =
                loadSshConfigSuggestions {
                    val descriptor = resolver.openAssetFileDescriptor(uri, "r", signal) ?: throw IOException("Document unavailable")
                    opened.set(descriptor)
                    signal.throwIfCanceled()
                    descriptor.createInputStream()
                }
            read.resume(suggestions)
        } catch (e: Exception) {
            read.resumeWithException(e)
        } finally {
            opened.getAndSet(null)?.closeDocument()
        }
    }

private fun AssetFileDescriptor.closeDocument() {
    try {
        close()
    } catch (_: IOException) {
    }
}
