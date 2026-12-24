package jp.ydog.kelpi.notification

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import jp.ydog.kelpi.persistence.NotificationDisclosure

/** Does not request permission or connect to live events. */
class AndroidNotificationPublisher(
    context: Context,
) {
    private val context = context.applicationContext
    private val manager = this.context.getSystemService(NotificationManager::class.java)

    fun build(
        event: NotificationEvent,
        disclosure: NotificationDisclosure,
    ): Notification {
        val text = redactNotification(event, disclosure)
        val publicText = publicNotificationText()
        val publicVersion =
            Notification
                .Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(publicText.title)
                .setContentText(publicText.body)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .build()
        return Notification
            .Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(text.title)
            .setContentText(text.body)
            .setStyle(Notification.BigTextStyle().bigText(text.body))
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setAutoCancel(true)
            .build()
    }

    /**
     * True means the post was submitted, not that Android displayed it (the channel may be blocked).
     * False means permission was denied, notifications were disabled, or the system rejected the post.
     */
    fun publish(
        id: Int,
        event: NotificationEvent,
        disclosure: NotificationDisclosure,
    ): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        if (!manager.areNotificationsEnabled()) return false
        return try {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Activity", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                },
            )
            manager.notify(id, build(event, disclosure))
            true
        } catch (_: SecurityException) {
            false
        }
    }

    fun cancelActivityNotifications() {
        manager.activeNotifications
            .filter { it.notification.channelId == CHANNEL_ID }
            .forEach { manager.cancel(it.tag, it.id) }
    }

    companion object {
        const val CHANNEL_ID = "kelpi_activity"
    }
}
