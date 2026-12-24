package jp.ydog.kelpi.terminal

import android.graphics.Typeface
import android.os.Looper
import android.text.TextPaint
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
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

    Box(modifier.onSizeChanged { if (it.width > 0 && it.height > 0) pixels = it }) {
        val initial = viewport() ?: return@Box
        val pane = remember(attach, target) { PaneAttachment(initial) }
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
            Terminal(
                terminalEmulator = pane.emulator,
                modifier = Modifier.fillMaxSize(),
                initialFontSize = fontSize,
                keyboardEnabled = true,
                showSoftKeyboard = showKeyboard,
                forcedSize = pane.renderGrid.rendererSize,
            )
        } else {
            Text(ended)
        }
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
    private var viewport = initial
    private var disposed = false

    val emulator = createRenderer(initial, input)

    suspend fun receive(
        attach: TerminalAttach,
        target: TerminalTarget,
    ) = withContext(Dispatchers.Main.immediate) {
        val owner = TerminalAttachmentOwner(this@PaneAttachment, attach)
        try {
            val attachment = owner.attach(target, initial.columns, initial.rows)
            coroutineScope {
                val writer =
                    launch {
                        input.drain { request ->
                            when (request) {
                                is PaneInput.Keyboard -> attachment.write(request.bytes)
                                is PaneInput.Reply -> attachment.automaticInput(request.bytes)
                                is PaneInput.Viewport -> attachment.viewportResize(request.grid.columns, request.grid.rows)
                            }
                        }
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
        } catch (failed: Exception) {
            ended = "Terminal connection failed (${failed.javaClass.simpleName})"
        } finally {
            input.discard()
            owner.close()
        }
    }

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
