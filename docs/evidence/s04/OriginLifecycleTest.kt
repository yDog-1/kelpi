package org.connectbot.terminal

import android.os.Handler
import android.os.HandlerThread
import android.test.InstrumentationTestCase
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class OriginLifecycleTest : InstrumentationTestCase() {
    fun testDsrAndKeyboardQueuedBeforeDispatch() {
        val thread = HandlerThread("blocked-output").apply { start() }
        val blocked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val received = CountDownLatch(2)
        val events = mutableListOf<Pair<String, TerminalOutputOrigin>>()
        Handler(thread.looper).post { blocked.countDown(); release.await(10, TimeUnit.SECONDS) }
        assertTrue(blocked.await(5, TimeUnit.SECONDS))
        val terminal = TerminalEmulatorFactory.create(looper = thread.looper, onOutput = { bytes, origin ->
            synchronized(events) { events.add(bytes.toString(Charsets.UTF_8) to origin) }
            received.countDown()
        })
        try {
            terminal.writeInput("\u001b[6n".toByteArray())
            terminal.dispatchCharacter(0, 'x'.code)
            synchronized(events) { assertTrue(events.isEmpty()) }
            release.countDown()
            assertTrue("callbacks timed out", received.await(10, TimeUnit.SECONDS))
            synchronized(events) {
                assertEquals(listOf("\u001b[1;1R" to TerminalOutputOrigin.TerminalReply, "x" to TerminalOutputOrigin.Keyboard), events)
            }
        } finally { release.countDown(); terminal.close(); thread.quitSafely() }
    }

    fun testCloseDoesNotWaitForRunningOutputCallback() {
        val thread = HandlerThread("running-output").apply { start() }
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val terminal = TerminalEmulatorFactory.create(looper = thread.looper, onOutput = { _, _ ->
            entered.countDown()
            release.await(10, TimeUnit.SECONDS)
            finished.countDown()
        })
        try {
            terminal.dispatchCharacter(0, 'x'.code)
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val closer = Thread { terminal.close() }
            closer.start()
            closer.join(5000)
            assertFalse("close waited for callback", closer.isAlive)
            assertEquals(1L, finished.count)
            release.countDown()
            assertTrue(finished.await(5, TimeUnit.SECONDS))
        } finally { release.countDown(); terminal.close(); thread.quitSafely() }
    }

    fun testCloseBeforeLazyInitializationAndRepeatedClose() {
        val terminal = TerminalEmulatorFactory.create()
        terminal.close()
        terminal.close()
        try { terminal.writeInput("a".toByteArray()); fail("closed terminal accepted input") }
        catch (_: IllegalStateException) { }
    }

    fun testResizeAndReplyReflectNativeDimensions() {
        val replies = mutableListOf<String>()
        val done = CountDownLatch(1)
        val terminal = TerminalEmulatorFactory.create(onOutput = { data, origin ->
            if (origin == TerminalOutputOrigin.TerminalReply) { synchronized(replies) { replies.add(data.toString(Charsets.UTF_8)) }; done.countDown() }
        })
        try {
            terminal.resize(10, 20)
            assertEquals(10, terminal.dimensions.rows)
            assertEquals(20, terminal.dimensions.columns)
            terminal.writeInput("\u001b[99;99H\u001b[6n".toByteArray())
            assertTrue(done.await(10, TimeUnit.SECONDS))
            synchronized(replies) { assertEquals(listOf("\u001b[10;20R"), replies) }
        } finally { terminal.close() }
    }

    fun testConcurrentNativeUseAndClose() {
        repeat(30) {
            val terminal = TerminalEmulatorFactory.create()
            terminal.writeInput("warm".toByteArray())
            val start = CountDownLatch(1)
            val failure = AtomicReference<Throwable>()
            val writer = Thread {
                try {
                    start.await()
                    repeat(100) { terminal.writeInput("a".toByteArray()) }
                } catch (_: IllegalStateException) {
                } catch (t: Throwable) { failure.set(t) }
            }
            val closer = Thread {
                try { start.await(); terminal.close(); terminal.close() }
                catch (t: Throwable) { failure.set(t) }
            }
            writer.start(); closer.start(); start.countDown()
            writer.join(10000); closer.join(10000)
            assertFalse("writer stuck", writer.isAlive)
            assertFalse("closer stuck", closer.isAlive)
            failure.get()?.let { throw AssertionError(it) }
            try { terminal.writeInput("a".toByteArray()); fail("closed terminal accepted input") }
            catch (_: IllegalStateException) { }
        }
    }
}
