package jp.ydog.kelpi

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.annotation.MainThread
import jp.ydog.kelpi.hoststorage.SavedHostOwner
import jp.ydog.kelpi.session.ForegroundConnection.Status
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.UUID

internal class SshConnectionService(
    private val connectHost: suspend (Context, UUID) -> Flow<Status>? = { context, id ->
        SavedHostOwner.get(context).connect(id)?.map { it.summary.status }
    },
    private val disconnectHost: suspend (Context, UUID) -> Unit = { context, id ->
        SavedHostOwner.get(context).disconnect(id)
    },
) : Service() {
    private val sessions = linkedMapOf<UUID, Session>()
    private val draining = mutableMapOf<UUID, Job>()
    private var latestStartId = 0
    private var stopped = false
    private var destroyed = false

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        latestStartId = startId
        when (intent?.action) {
            ACTION_START -> {
                acceptStart(intent)
            }

            ACTION_REFRESH_NOTIFICATION -> {
                if (sessions.values.any { it.request.token == intent.data }) {
                    // Android can keep an already-running service's notification hidden after a grant.
                    refreshForeground()
                }
            }

            ACTION_DISCONNECT -> {
                val active = sessions.values.firstOrNull { it.request.token == intent.data }
                if (active != null) {
                    Log.i(TAG, "Disconnect requested from notification")
                    retire(active)
                }
            }
        }
        stopIfIdle()
        return START_NOT_STICKY
    }

    private fun acceptStart(intent: Intent) {
        val request = requests.value.values.firstOrNull { it.token == intent.data && it.id !in sessions }
        var action: PendingIntent? = null
        try {
            action = request?.let(::disconnectAction)
            // Even an expired start intent must satisfy Android's foreground deadline.
            startForeground(NOTIFICATION_ID, notification(sessions.values.firstOrNull()?.action ?: action))
        } catch (_: RuntimeException) {
            action?.cancel()
            if (request != null) forget(request)
            Log.w(TAG, "Could not promote SSH connection service")
            return
        }
        if (request != null) {
            Log.i(TAG, "SSH connection service entered foreground")
            val active = Session(request, checkNotNull(action))
            sessions[request.id] = active
            active.work.start()
        }
    }

    private inner class Session(
        val request: Request,
        val action: PendingIntent,
    ) {
        var attempted = false

        val work =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    cleanup[request.id]?.join()
                    attempted = true
                    connectHost(applicationContext, request.id)?.first { it in terminalStatuses }
                    Log.i(TAG, "SSH connection service reached terminal state")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    Log.w(TAG, "SSH connection service failed")
                } finally {
                    if (sessions[request.id] === this@Session) retire(this@Session)
                }
            }
    }

    private fun retire(active: Session) {
        val id = active.request.id
        val showing = sessions.values.firstOrNull() === active
        sessions.remove(id)
        forget(active.request)
        active.action.cancel()
        active.work.cancel()
        val previousCleanup = cleanup[id]
        // The owner outlives this service, so teardown must survive onDestroy.
        val shutdown =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    previousCleanup?.join()
                    active.work.join()
                    if (active.attempted) disconnectHost(applicationContext, id)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    Log.w(TAG, "SSH connection service cleanup failed")
                } finally {
                    val job = currentCoroutineContext()[Job]
                    if (cleanup[id] === job) cleanup.remove(id)
                    if (draining[id] === job) draining.remove(id)
                    stopIfIdle()
                }
            }
        cleanup[id] = shutdown
        draining[id] = shutdown
        shutdown.start()
        if (showing && !destroyed && sessions.isNotEmpty()) refreshForeground()
    }

    // Keep the existing single notification. Its action always belongs to one live request.
    private fun refreshForeground() {
        try {
            startForeground(NOTIFICATION_ID, notification(sessions.values.firstOrNull()?.action))
        } catch (_: RuntimeException) {
            Log.w(TAG, "Could not refresh the SSH connection notification")
        }
    }

    private fun stopIfIdle() {
        if (destroyed || stopped || requests.value.isNotEmpty() || sessions.isNotEmpty() || draining.isNotEmpty()) return
        if (stopSelfResult(latestStartId)) {
            stopped = true
            stopForeground(STOP_FOREGROUND_REMOVE)
            Log.i(TAG, "SSH connection service stopped")
        }
    }

    override fun onDestroy() {
        destroyed = true
        if (!stopped) {
            requests.value = emptyMap()
            sessions.values.toList().forEach(::retire)
            Log.i(TAG, "SSH connection service destroyed")
        }
        super.onDestroy()
    }

    private fun disconnectAction(request: Request): PendingIntent =
        PendingIntent.getService(
            this,
            0,
            Intent(this, SshConnectionService::class.java).setAction(ACTION_DISCONNECT).setData(request.token),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT,
        )

    private fun notification(action: PendingIntent?): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.ssh_connection_channel), NotificationManager.IMPORTANCE_LOW),
        )
        return Notification
            .Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_ssh_connection)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.ssh_connection_notification))
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOngoing(true)
            .apply {
                if (action != null) {
                    addAction(Notification.Action.Builder(null, getString(R.string.ssh_connection_disconnect), action).build())
                }
            }.build()
    }

    private class Request(
        val id: UUID,
    ) {
        val token: Uri = Uri.fromParts("kelpi-ssh", UUID.randomUUID().toString(), null)
    }

    companion object {
        private const val TAG = "KelpiConnection"
        private const val ACTION_START = "jp.ydog.kelpi.action.START_SSH_CONNECTION"
        private const val ACTION_DISCONNECT = "jp.ydog.kelpi.action.DISCONNECT_SSH_CONNECTION"
        private const val ACTION_REFRESH_NOTIFICATION = "jp.ydog.kelpi.action.REFRESH_SSH_NOTIFICATION"
        private const val CHANNEL_ID = "ssh_connection"
        private const val NOTIFICATION_ID = 1
        private val terminalStatuses = setOf(Status.DISCONNECTED, Status.FAILED, Status.CLOSED)
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

        // Main-thread-only admission and teardown, keyed by saved host rather than by service.
        private val requests = MutableStateFlow<Map<UUID, Request>>(emptyMap())
        val requestedHostIds = requests.map { it.keys }.distinctUntilChanged()
        private val cleanup = mutableMapOf<UUID, Job>()

        private fun forget(request: Request) {
            if (requests.value[request.id] === request) requests.value = requests.value - request.id
        }

        @MainThread
        fun refreshNotification(context: Context) {
            val request = requests.value.values.firstOrNull() ?: return
            try {
                context.startService(
                    Intent(context, SshConnectionService::class.java).setAction(ACTION_REFRESH_NOTIFICATION).setData(request.token),
                )
            } catch (_: IllegalStateException) {
                Log.w(TAG, "Could not refresh the SSH connection notification")
            }
        }

        @MainThread
        fun start(
            context: Context,
            id: UUID,
        ): Boolean {
            if (id in requests.value) return false
            val request = Request(id)
            requests.value = requests.value + (id to request)
            try {
                checkNotNull(
                    context.startForegroundService(
                        Intent(context, SshConnectionService::class.java).setAction(ACTION_START).setData(request.token),
                    ),
                )
            } catch (failure: RuntimeException) {
                forget(request)
                throw failure
            }
            return true
        }
    }
}
