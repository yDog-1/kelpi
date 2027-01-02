package jp.ydog.kelpi.terminal

import android.graphics.Typeface
import android.os.Looper
import android.text.TextPaint
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import jp.ydog.kelpi.chat.PaneUnavailable
import jp.ydog.kelpi.session.TerminalAttach
import jp.ydog.kelpi.session.TerminalAttachmentOwner
import jp.ydog.kelpi.session.TerminalEngine
import jp.ydog.kelpi.session.TerminalTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.connectbot.terminal.Terminal
import org.connectbot.terminal.TerminalEmulatorFactory
import org.connectbot.terminal.TerminalOutputOrigin
import kotlin.math.ceil

private const val MAX_COLUMNS = 512
private const val MAX_ROWS = 256
private val fontSize = 14.sp

@Composable
internal fun TerminalPane(
    attach: TerminalAttach,
    target: TerminalTarget,
    modifier: Modifier = Modifier,
    showKeyboard: Boolean = false,
    ownerScope: CoroutineScope? = null,
    openComposer: (TerminalComposerTarget) -> Unit = {},
    toolbar: @Composable ((() -> Unit)?, ((TerminalShortcut) -> Unit)?) -> Unit = { _, _ -> },
) {
    val textPixels = with(LocalDensity.current) { fontSize.toPx() }
    val paint =
        remember(textPixels) {
            TextPaint().apply {
                typeface = Typeface.MONOSPACE
                textSize = textPixels
            }
        }
    var pixels by remember { mutableStateOf(IntSize.Zero) }

    fun viewport(): Grid? =
        if (pixels.width == 0 || pixels.height == 0) {
            null
        } else {
            val metrics = paint.fontMetrics
            Grid(
                columns = (pixels.width / paint.measureText("M")).toInt().coerceIn(1, MAX_COLUMNS).toUShort(),
                rows = (pixels.height / ceil(metrics.descent - metrics.ascent)).toInt().coerceIn(1, MAX_ROWS).toUShort(),
            )
        }

    val initial = viewport()
    val pane = if (initial == null) null else remember(attach, target) { PaneAttachment(initial) }
    Column(modifier) {
        if (pane?.ready == true) {
            toolbar({ openComposer(TerminalComposerTarget({ pane.ready }, pane::paste)) }, pane::sendShortcut)
        } else {
            toolbar(null, null)
        }
        Box(Modifier.weight(1f).fillMaxWidth().onSizeChanged { if (it.width > 0 && it.height > 0) pixels = it }) {
            if (pane != null) {
                key(pane) {
                    AttachedTerminal(pane, attach, target, textPixels, ::viewport, showKeyboard, ownerScope)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AttachedTerminal(
    pane: PaneAttachment,
    attach: TerminalAttach,
    target: TerminalTarget,
    textPixels: Float,
    viewport: () -> Grid?,
    showKeyboard: Boolean,
    ownerScope: CoroutineScope?,
) {
    DisposableEffect(pane) {
        onDispose { pane.dispose() }
    }
    LaunchedEffect(pane, textPixels) {
        snapshotFlow { viewport() }.filterNotNull().collect { pane.resizeViewport(it) }
    }
    LaunchedEffect(pane, ownerScope) {
        if (ownerScope == null) {
            pane.receive(attach, target)
        } else {
            val job = ownerScope.launch { pane.receive(attach, target) }
            try {
                job.join()
            } finally {
                job.cancelAndJoin()
            }
        }
    }
    val ended = pane.ended
    if (ended == null) {
        var imeView by remember { mutableStateOf<TerminalImeInputView?>(null) }
        val keyboardRequested = rememberUpdatedState(showKeyboard)
        val keyboardVisible = rememberUpdatedState(WindowInsets.isImeVisible)
        LaunchedEffect(imeView) {
            val view = imeView ?: return@LaunchedEffect
            var wasRequested = keyboardRequested.value
            var wasVisible = keyboardVisible.value
            snapshotFlow { keyboardRequested.value to keyboardVisible.value }.collect { (requested, visible) ->
                if ((wasRequested && !requested) || (wasVisible && !visible)) view.discardComposition()
                wasRequested = requested
                wasVisible = visible
            }
        }
        Terminal(
            terminalEmulator = pane.emulator,
            modifier = Modifier.fillMaxSize(),
            initialFontSize = fontSize,
            keyboardEnabled = pane.ready,
            showSoftKeyboard = showKeyboard,
            forcedSize = pane.renderGrid.rendererSize,
            imeViewFactory = { context, dispatchKey ->
                TerminalImeInputView(context, pane.ime, dispatchKey).also { imeView = it }
            },
        )
        if (pane.preedit.isNotEmpty()) {
            Box(Modifier.fillMaxSize()) {
                Surface(Modifier.align(Alignment.TopStart)) {
                    Text(
                        pane.preedit,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    } else {
        Text(ended)
    }
}

internal class PaneAttachment(
    private val initial: Grid,
) : TerminalEngine {
    init {
        checkMainThread()
    }

    private val input = PaneInputQueue()
    var renderGrid by mutableStateOf(initial)
        private set
    var ended by mutableStateOf<String?>(null)
        private set
    var ready by mutableStateOf(false)
        private set
    private var viewport = initial
    private var disposed = false

    var preedit by mutableStateOf("")
        private set
    val ime =
        TerminalImeSession(
            sendText = { if (ready) input.offer(PaneInput.Keyboard(it)) },
            showPreedit = { preedit = it },
        )
    val emulator = createRenderer(initial, input)

    suspend fun receive(
        attach: TerminalAttach,
        target: TerminalTarget,
    ) = withContext(Dispatchers.Main.immediate) {
        val owner = TerminalAttachmentOwner(this@PaneAttachment, attach)
        try {
            val attachment = owner.attach(target, initial.columns, initial.rows)
            ready = true
            coroutineScope {
                val writer =
                    launch {
                        input.drain(
                            pasteBytes = { paste -> paste.encode(bracketed = emulator.bracketedPasteEnabled) },
                            write = attachment::write,
                            pasteWrite = { bytes -> ready && attachment.write(bytes) },
                            reply = attachment::automaticInput,
                            resize = { attachment.viewportResize(it.columns, it.rows) },
                        )
                    }
                try {
                    attachment.receive()
                } finally {
                    writer.cancel()
                }
            }
            ended = "Terminal detached"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: PaneUnavailable) {
            ended = "Pane unavailable. Return to chat and reopen the pane map."
        } catch (failed: Exception) {
            ended = "Terminal connection failed (${failed.javaClass.simpleName})"
        } finally {
            ready = false
            ime.invalidate()
            input.discard()
            owner.close()
        }
    }

    fun sendShortcut(shortcut: TerminalShortcut) {
        checkMainThread()
        if (ready) input.offer(PaneInput.Keyboard(shortcut.bytes()))
    }

    suspend fun paste(text: String): TerminalPasteResult = if (ready) input.paste(text) else TerminalPasteResult.NotSent

    fun resizeViewport(grid: Grid) {
        checkMainThread()
        if (disposed || grid == viewport) return
        viewport = grid
        resizeRenderer(grid)
        input.offer(PaneInput.Viewport(grid))
    }

    override fun output(bytes: ByteArray) {
        checkMainThread()
        if (!disposed) emulator.writeInput(bytes)
    }

    override fun remoteResize(
        cols: UShort,
        rows: UShort,
    ) {
        checkMainThread()
        if (disposed || cols.toInt() !in 1..MAX_COLUMNS || rows.toInt() !in 1..MAX_ROWS) return
        resizeRenderer(Grid(cols, rows))
    }

    private fun resizeRenderer(grid: Grid) {
        emulator.resize(grid.rows.toInt(), grid.columns.toInt())
        renderGrid = grid
    }

    fun dispose() {
        checkMainThread()
        if (disposed) return
        disposed = true
        ready = false
        ime.invalidate()
        input.discard()
        emulator.close()
    }
}

private fun checkMainThread() {
    check(Looper.myLooper() === Looper.getMainLooper()) { "Terminal renderer must be used on the Android main thread" }
}

private fun createRenderer(
    initial: Grid,
    input: PaneInputQueue,
) = TerminalEmulatorFactory.create(
    initialRows = initial.rows.toInt(),
    initialCols = initial.columns.toInt(),
    onOutput = { bytes, origin ->
        input.offer(
            when (origin) {
                TerminalOutputOrigin.Keyboard -> PaneInput.Keyboard(bytes)
                TerminalOutputOrigin.TerminalReply -> PaneInput.Reply(bytes)
            },
        )
    },
)
