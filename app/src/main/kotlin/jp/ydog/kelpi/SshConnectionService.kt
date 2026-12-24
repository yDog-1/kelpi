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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.UUID

internal class SshConnectionService : Service() {
    private var session: Session? = null
    private var draining: Job? = null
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
                val active = session
                if (active != null && active.request.token == intent.data) {
                    // Android can keep an already-running service's notification hidden after a grant.
                    startForeground(NOTIFICATION_ID, notification(active.action))
                }
            }

            ACTION_DISCONNECT -> {
                val active = session
                if (active != null && active.request.token == intent.data) {
                    Log.i(TAG, "Disconnect requested from notification")
                    retire(active)
                }
            }
        }
        stopIfIdle()
        return START_NOT_STICKY
    }

    private fun acceptStart(intent: Intent) {
        if (session != null) return
        val request = requested?.takeIf { it.token == intent.data }
        var action: PendingIntent? = null
        try {
            action = request?.let(::disconnectAction)
            // Even an expired start intent must satisfy Android's foreground deadline.
            startForeground(NOTIFICATION_ID, notification(action))
        } catch (_: RuntimeException) {
            action?.cancel()
            if (request != null) requested = null
            Log.w(TAG, "Could not promote SSH connection service")
            return
        }
        if (request != null) {
            Log.i(TAG, "SSH connection service entered foreground")
            session = Session(request, checkNotNull(action))
        }
    }

    private inner class Session(
        val request: Request,
        val action: PendingIntent,
    ) {
        var attempted = false

        val work =
            scope.launch {
                try {
                    cleanup?.join()
                    val owner = SavedHostOwner.get(applicationContext)
                    attempted = true
                    owner.connect(request.id)?.first { it.summary.status in terminalStatuses }
                    Log.i(TAG, "SSH connection service reached terminal state")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    Log.w(TAG, "SSH connection service failed")
                } finally {
                    if (session === this@Session) retire(this@Session)
                }
            }
    }

    private fun retire(active: Session) {
        session = null
        requested = null
        active.action.cancel()
        active.work.cancel()
        val previousCleanup = cleanup
        // The owner outlives this service, so teardown must survive onDestroy.
        val shutdown =
            scope.launch {
                try {
                    previousCleanup?.join()
                    active.work.join()
                    if (active.attempted) SavedHostOwner.get(applicationContext).disconnect(active.request.id)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    Log.w(TAG, "SSH connection service cleanup failed")
                } finally {
                    val job = currentCoroutineContext()[Job]
                    if (cleanup === job) cleanup = null
                    if (draining === job) draining = null
                    stopIfIdle()
                }
            }
        cleanup = shutdown
        draining = shutdown
    }

    private fun stopIfIdle() {
        if (destroyed || stopped || requested != null || session != null || draining != null) return
        if (stopSelfResult(latestStartId)) {
            stopped = true
            stopForeground(STOP_FOREGROUND_REMOVE)
            Log.i(TAG, "SSH connection service stopped")
        }
    }

    override fun onDestroy() {
        destroyed = true
        if (!stopped) {
            requested = null
            session?.let(::retire)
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

        // In-memory, main-thread-only admission and teardown for the single saved host.
        private val requests = MutableStateFlow<Request?>(null)
        private var requested: Request?
            get() = requests.value
            set(value) {
                requests.value = value
            }

        val canStart = requests.map { it == null }.distinctUntilChanged()
        private var cleanup: Job? = null

        @MainThread
        fun refreshNotification(context: Context) {
            val request = requested ?: return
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
            if (requested != null) return false
            val request = Request(id)
            requested = request
            try {
                checkNotNull(
                    context.startForegroundService(
                        Intent(context, SshConnectionService::class.java).setAction(ACTION_START).setData(request.token),
                    ),
                )
            } catch (failure: RuntimeException) {
                requested = null
                throw failure
            }
            return true
        }
    }
}
