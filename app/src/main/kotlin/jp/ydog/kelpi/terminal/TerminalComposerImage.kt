package jp.ydog.kelpi.terminal

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.InputStream
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference

internal fun interface TerminalImageTarget {
    suspend fun send(
        image: TerminalImage,
        caption: String,
        admit: () -> Boolean,
    ): TerminalImageResult
}

internal enum class TerminalImageResult { Sent, NotSent, DeliveryUnknown }

internal fun validImageCaption(caption: String): Boolean =
    caption.length <= 1024 && '\u0000' !in caption && Charsets.UTF_8.newEncoder().canEncode(caption) &&
        caption.encodeToByteArray().size <= 1024

internal class TerminalImage private constructor(
    val pngBase64: String,
) {
    companion object {
        private const val SYNTHETIC_PNG = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGP4z8AAAAMBAQDJ/pLvAAAAAElFTkSuQmCC"
        private val expected = Base64.getDecoder().decode(SYNTHETIC_PNG)

        fun read(
            stream: InputStream,
            fixture: Boolean = true,
        ): TerminalImage? {
            val bytes = ByteArray((if (fixture) expected.size else MAX_PNG_BYTES) + 1)
            var count = 0
            while (count < bytes.size) {
                val read = stream.read(bytes, count, bytes.size - count)
                if (read == -1) break
                if (read == 0) return null
                count += read
            }
            if (fixture) {
                return if (count == expected.size &&
                    expected.indices.all { bytes[it] == expected[it] }
                ) {
                    TerminalImage(SYNTHETIC_PNG)
                } else {
                    null
                }
            }
            if (count > MAX_PNG_BYTES) return null
            val png = bytes.copyOf(count)
            return if (supportedTerminalPng(png)) TerminalImage(Base64.getEncoder().encodeToString(png)) else null
        }
    }
}

internal class TerminalComposerImages(
    private val scope: CoroutineScope,
) {
    private var serial = 0L
    var session by mutableStateOf<Session?>(null)
        private set
    val sending get() = session?.sending == true
    val blocksPaste get() = session?.blocksPaste == true
    val showCaption get() = session?.showCaption == true
    val caption get() = session?.caption.orEmpty()
    val editable get() = session?.editable == true
    val canSend get() = session?.canSend == true
    val message get() = session?.message

    fun open(
        destination: TerminalImageTarget,
        available: () -> Boolean,
        fixture: Boolean = true,
    ) {
        session = Session(++serial, destination, available, scope, fixture)
    }

    fun close() {
        session?.invalidate()
        session = null
    }

    fun invalidate() = session?.invalidate()

    fun editCaption(text: String) {
        session?.editCaption(text)
    }

    fun send() {
        session?.send()
    }

    internal class Session(
        val serial: Long,
        private val destination: TerminalImageTarget,
        private val available: () -> Boolean,
        private val scope: CoroutineScope,
        val fixture: Boolean,
    ) {
        private var reading: Job? = null
        private val current get() = !invalidated && available()
        private var invalidated by mutableStateOf(false)
        private var selection by mutableStateOf<Selection>(Selection.Empty)
        private var notice by mutableStateOf<String?>(null)
        var caption by mutableStateOf("")
            private set
        val sending get() = selection is Selection.Sending
        val blocksPaste get() =
            when (selection) {
                Selection.Empty, Selection.Sent, Selection.UnconfirmedText -> false
                else -> true
            }
        val showCaption get() = selection is Selection.Attached || sending || selection == Selection.Unconfirmed
        val editable get() = selection is Selection.Attached && current
        private val captionFits get() = validImageCaption(caption)
        val canSend get() = editable && captionFits
        val canPick get() = current && selection == Selection.Empty
        val message: String?
            get() =
                when {
                    sending -> {
                        "Sending image…"
                    }

                    selection == Selection.Unconfirmed || selection == Selection.UnconfirmedText -> {
                        "Image delivery could not be confirmed. Check the original Pi; this image cannot be resent here."
                    }

                    selection == Selection.Sent -> {
                        "Image sent. Reopen the composer to select another image."
                    }

                    invalidated -> {
                        notice ?: "Image target changed. Reopen the composer to select an image."
                    }

                    editable && !captionFits -> {
                        "Use valid text without NUL and at most 1,024 UTF-8 bytes for the caption."
                    }

                    else -> {
                        notice
                    }
                }

        fun invalidate() {
            (selection as? Selection.Sending)?.revoke()
            reading?.cancel()
            invalidated = true
            when (selection) {
                is Selection.Sending, Selection.Unconfirmed, Selection.UnconfirmedText, Selection.Sent -> {
                    Unit
                }

                else -> {
                    clearSelection()
                    notice = null
                }
            }
        }

        fun beginPick(): Boolean {
            if (!canPick) return false
            notice = null
            selection = Selection.Picking
            return true
        }

        fun pickerUnavailable() {
            if (selection != Selection.Picking) return
            selection = Selection.Empty
            notice = "Photo picker is unavailable. No image was sent."
        }

        fun finishPick(load: (suspend () -> TerminalImage?)?) {
            if (selection != Selection.Picking) return
            if (!current) {
                invalidate()
                return
            }
            if (load == null) {
                selection = Selection.Empty
                return
            }
            selection = Selection.Reading
            reading =
                scope.launch {
                    val image = load()
                    if (selection != Selection.Reading) return@launch
                    if (!current) {
                        invalidate()
                        return@launch
                    }
                    if (image == null) {
                        selection = Selection.Empty
                        notice =
                            if (fixture) {
                                "Only the fixture’s synthetic PNG is accepted. No image was sent."
                            } else {
                                "Use a metadata-free RGB or RGBA PNG (up to 40 KiB and 1,024 × 1,024). No image was sent."
                            }
                    } else {
                        selection = Selection.Attached(image)
                    }
                }
        }

        fun editCaption(text: String) {
            if (!editable) return
            caption = text
            notice = null
        }

        fun remove() {
            if (!editable) return
            clearSelection()
            notice = null
        }

        fun backToText() {
            if (selection != Selection.Unconfirmed) return
            caption = ""
            selection = Selection.UnconfirmedText
        }

        private fun clearSelection() {
            selection = Selection.Empty
            caption = ""
        }

        fun send() {
            val selected = selection as? Selection.Attached ?: return
            if (!canSend) return
            val text = caption
            val attempt = Selection.Sending()
            selection = attempt
            scope.launch {
                val result =
                    try {
                        if (!current) {
                            TerminalImageResult.NotSent
                        } else {
                            destination.send(selected.image, text) { current && attempt.claim() }
                        }
                    } catch (_: CancellationException) {
                        currentCoroutineContext().ensureActive()
                        attempt.failure()
                    } catch (_: Exception) {
                        attempt.failure()
                    }
                when (result) {
                    TerminalImageResult.Sent -> {
                        caption = ""
                        selection = Selection.Sent
                    }

                    TerminalImageResult.NotSent -> {
                        if (current) selection = selected else clearSelection()
                        notice = if (current) "Image was not sent." else "Image target changed. This image was not sent."
                    }

                    TerminalImageResult.DeliveryUnknown -> {
                        selection = Selection.Unconfirmed
                    }
                }
            }
        }
    }

    private sealed interface Selection {
        data object Empty : Selection

        data object Picking : Selection

        data object Reading : Selection

        data class Attached(
            val image: TerminalImage,
        ) : Selection

        class Sending : Selection {
            // A claim and invalidation contend on the same pending attempt.
            private enum class Claim { Pending, Claimed, Revoked }

            private val claim = AtomicReference(Claim.Pending)

            fun claim() = claim.compareAndSet(Claim.Pending, Claim.Claimed)

            fun revoke() = claim.compareAndSet(Claim.Pending, Claim.Revoked)

            fun failure() = if (claim.get() == Claim.Claimed) TerminalImageResult.DeliveryUnknown else TerminalImageResult.NotSent
        }

        data object Sent : Selection

        data object Unconfirmed : Selection

        data object UnconfirmedText : Selection
    }
}

@Composable
internal fun TerminalComposerImagePicker(
    session: TerminalComposerImages.Session,
    enabled: Boolean,
) {
    val resolver = LocalContext.current.applicationContext.contentResolver
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            session.finishPick(
                uri?.let {
                    {
                        withTimeoutOrNull(5_000) {
                            runInterruptible(Dispatchers.IO) {
                                try {
                                    resolver.openInputStream(uri)?.use { TerminalImage.read(it, session.fixture) }
                                } catch (_: IOException) {
                                    null
                                } catch (_: SecurityException) {
                                    null
                                }
                            }
                        }
                    }
                },
            )
        }
    if (session.showCaption) {
        Text(if (session.fixture) "Fixture PNG" else "Selected PNG")
        if (session.editable) TextButton(onClick = session::remove) { Text("Remove image") }
        if (!session.editable && !session.sending) TextButton(onClick = session::backToText) { Text("Back to text") }
    } else {
        TextButton(
            enabled = enabled && session.canPick,
            onClick = {
                if (session.beginPick()) {
                    try {
                        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    } catch (_: ActivityNotFoundException) {
                        session.pickerUnavailable()
                    }
                }
            },
        ) { Text("Choose image") }
    }
}
