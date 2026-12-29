package jp.ydog.kelpi

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Looper
import jp.ydog.kelpi.session.ForegroundConnection.Status
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.LooperMode
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
// This service test does not need Android's crypto provider in the shared JVM test process.
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
class SshConnectionServiceTest {
    @Test
    fun `notification disconnect follows the remaining host and stops only after the last teardown`() {
        val app = RuntimeEnvironment.getApplication()
        val main = shadowOf(Looper.getMainLooper())
        val notifications = app.getSystemService(NotificationManager::class.java)
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        val statuses = mapOf(a to MutableStateFlow(Status.DISCONNECTED), b to MutableStateFlow(Status.DISCONNECTED))
        val disconnected = mutableListOf<UUID>()
        val releaseB = CompletableDeferred<Unit>()
        val service =
            SshConnectionService(
                connectHost = { _, id -> statuses.getValue(id).apply { value = Status.READY } },
                disconnectHost = { _, id ->
                    disconnected += id
                    if (id == b) releaseB.await()
                    statuses.getValue(id).value = Status.DISCONNECTED
                },
            )
        val controller = ServiceController.of(service, Intent(app, SshConnectionService::class.java)).create()
        val lifecycle = shadowOf(service)

        fun deliver(
            intent: Intent,
            startId: Int,
        ) {
            service.onStartCommand(intent, 0, startId)
            main.idle()
        }

        fun deliverNext(startId: Int) = deliver(checkNotNull(shadowOf(app).nextStartedService), startId)

        fun disconnectAction(): PendingIntent {
            val notification = notifications.activeNotifications.single().notification
            return notification.actions.single().actionIntent
        }

        try {
            assertTrue(SshConnectionService.start(app, a))
            assertTrue(SshConnectionService.start(app, b))
            deliverNext(1)
            val actionA = disconnectAction()
            val staleA = Intent(shadowOf(actionA).savedIntent)
            deliverNext(2)
            assertEquals(Status.READY, statuses.getValue(a).value)
            assertEquals(Status.READY, statuses.getValue(b).value)
            assertEquals(actionA, disconnectAction())

            actionA.send()
            deliverNext(3)
            assertEquals(listOf(a), disconnected)
            assertEquals(Status.DISCONNECTED, statuses.getValue(a).value)
            assertEquals(Status.READY, statuses.getValue(b).value)
            assertFalse(lifecycle.isStoppedBySelf)
            assertFalse(lifecycle.isForegroundStopped)
            val actionB = disconnectAction()
            assertNotEquals(actionA, actionB)

            assertThrows(PendingIntent.CanceledException::class.java) { actionA.send() }
            // Even an already delivered intent with A's original token must not act on B.
            deliver(staleA, 4)
            assertEquals(listOf(a), disconnected)
            assertEquals(Status.READY, statuses.getValue(b).value)
            assertEquals(actionB, disconnectAction())
            assertFalse(lifecycle.isStoppedBySelf)

            actionB.send()
            deliverNext(5)
            assertEquals(listOf(a, b), disconnected)
            assertFalse(lifecycle.isStoppedBySelf)
            releaseB.complete(Unit)
            main.idle()
            assertEquals(Status.DISCONNECTED, statuses.getValue(b).value)
            assertTrue(lifecycle.isStoppedBySelf)
            assertEquals(5, lifecycle.stopSelfResultId)
            assertTrue(lifecycle.isForegroundStopped)
            assertTrue(notifications.activeNotifications.isEmpty())
        } finally {
            releaseB.complete(Unit)
            controller.destroy()
        }
    }
}
