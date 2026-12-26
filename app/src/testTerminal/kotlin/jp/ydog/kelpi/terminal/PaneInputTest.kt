package jp.ydog.kelpi.terminal

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

class PaneInputTest {
    @Test
    fun discardedGenerationDropsPendingAndLateCallbacksWithoutFeedingReplacement() =
        runBlocking {
            val detached = PaneInputQueue()
            val replacement = PaneInputQueue()
            val lateReply = { detached.offer(PaneInput.Reply(byteArrayOf(42))) }
            detached.offer(PaneInput.Keyboard(byteArrayOf(1)))
            detached.discard()
            lateReply()
            replacement.offer(PaneInput.Keyboard(byteArrayOf(7)))

            val sent = mutableListOf<Byte>()
            val oldWriter = launch { detached.recordKeyboard(sent) }
            val newWriter = launch { replacement.recordKeyboard(sent) }
            yield()
            replacement.discard()
            oldWriter.join()
            newWriter.join()
            assertEquals(listOf(7.toByte()), sent)
        }

    @Test
    fun multilinePasteIsOneBracketedWriteAndDoesNotSubmit() =
        runBlocking {
            val queue = PaneInputQueue()
            val keyboardWrites = mutableListOf<String>()
            val terminalReplies = mutableListOf<String>()
            val writer =
                launch {
                    queue.drain(
                        pasteBytes = { it.encode(bracketed = true) },
                        write = { keyboardWrites.add(it.decodeToString()) },
                        reply = { terminalReplies.add(it.decodeToString()) },
                        resize = {},
                    )
                }
            queue.offer(PaneInput.Reply("reply".encodeToByteArray()))
            assertEquals(TerminalPasteResult.Sent, queue.paste("日本語\r\nsecond\rlast"))
            queue.discard()
            writer.join()
            assertEquals(listOf("\u001b[200~日本語\nsecond\nlast\u001b[201~"), keyboardWrites)
            assertEquals(listOf("reply"), terminalReplies)
        }

    @Test
    fun unbracketedMultilineAndEscapeAreRejectedWithoutWriting() =
        runBlocking {
            val queue = PaneInputQueue()
            val sent = mutableListOf<Byte>()
            val writer = launch { queue.recordKeyboard(sent) }
            assertEquals(TerminalPasteResult.MultilineUnsupported, queue.paste("one\ntwo"))
            assertEquals(TerminalPasteResult.InvalidText, queue.paste("one\u001b[201~two"))
            assertEquals(emptyList<Byte>(), sent)
            assertEquals(TerminalPasteResult.Sent, queue.paste("日本語"))
            assertEquals("日本語".encodeToByteArray().toList(), sent)
            queue.discard()
            writer.join()
        }

    @Test
    fun discardedPasteDoesNotReachReplacementPane() =
        runBlocking {
            val detached = PaneInputQueue()
            val replacement = PaneInputQueue()
            val pending = async { detached.paste("draft") }
            yield()
            detached.discard()
            val sent = mutableListOf<Byte>()
            val writer = launch { replacement.recordKeyboard(sent) }
            assertEquals(TerminalPasteResult.NotSent, pending.await())
            assertEquals(TerminalPasteResult.NotSent, detached.paste("draft"))
            replacement.discard()
            writer.join()
            assertEquals(emptyList<Byte>(), sent)
        }

    @Test
    fun failedWriteIsUnknownAndIsNotReplayed() =
        runBlocking {
            val queue = PaneInputQueue()
            val attempts = mutableListOf<String>()
            val writer =
                launch {
                    try {
                        queue.drain(
                            pasteBytes = { it.encode(bracketed = false) },
                            write = {
                                attempts += it.decodeToString()
                                error("Disconnected during write")
                            },
                            reply = {},
                            resize = {},
                        )
                    } catch (_: IllegalStateException) {
                        queue.discard()
                    }
                }
            assertEquals(TerminalPasteResult.DeliveryUnknown, queue.paste("draft"))
            assertEquals(TerminalPasteResult.NotSent, queue.paste("draft"))
            writer.join()
            assertEquals(listOf("draft"), attempts)
        }

    @Test
    fun expiredQueuedPasteIsNeverWritten() =
        runBlocking {
            val queue = PaneInputQueue(pasteWaitMillis = 25)
            assertEquals(TerminalPasteResult.NotSent, queue.paste("expired"))
            val sent = mutableListOf<Byte>()
            queue.offer(PaneInput.Keyboard(byteArrayOf(42)))
            val writer = launch { queue.recordKeyboard(sent) }
            yield()
            queue.discard()
            writer.join()
            assertEquals(listOf(42.toByte()), sent)
        }

    @Test
    fun expiredInFlightPasteIsNotSafeToRetry() =
        runBlocking(Dispatchers.Unconfined) {
            val queue = PaneInputQueue(pasteWaitMillis = 25)
            val attempts = mutableListOf<String>()
            val writer =
                launch {
                    queue.drain(
                        pasteBytes = { it.encode(bracketed = false) },
                        write = {
                            attempts += it.decodeToString()
                            awaitCancellation()
                        },
                        reply = {},
                        resize = {},
                    )
                }
            assertEquals(TerminalPasteResult.DeliveryUnknown, queue.paste("draft"))
            writer.cancelAndJoin()
            queue.discard()
            assertEquals(listOf("draft"), attempts)
        }

    @Test
    fun timedOutWriteBlocksNewPasteUntilWriteFinishes() =
        runBlocking {
            val queue = PaneInputQueue(pasteWaitMillis = 25)
            val finish = CompletableDeferred<Unit>()
            val attempts = mutableListOf<String>()
            val writer =
                launch {
                    queue.drain(
                        pasteBytes = { it.encode(bracketed = false) },
                        write = {
                            attempts += it.decodeToString()
                            finish.await()
                            true
                        },
                        reply = {},
                        resize = {},
                    )
                }
            assertEquals(TerminalPasteResult.DeliveryUnknown, queue.paste("first"))
            assertEquals(TerminalPasteResult.NotSent, queue.paste("second"))
            assertEquals(listOf("first"), attempts)
            finish.complete(Unit)
            yield()
            assertEquals(TerminalPasteResult.Sent, queue.paste("third"))
            queue.discard()
            writer.join()
            assertEquals(listOf("first", "third"), attempts)
        }

    private suspend fun PaneInputQueue.recordKeyboard(sent: MutableList<Byte>) =
        drain(
            pasteBytes = { it.encode(bracketed = false) },
            write = { sent.addAll(it.toList()) },
            reply = {},
            resize = {},
        )
}
