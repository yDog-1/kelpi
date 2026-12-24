package jp.ydog.kelpi.notification

import jp.ydog.kelpi.persistence.NotificationDisclosure

enum class NotificationEventKind(
    val summary: String,
) {
    TASK_COMPLETED("Task completed"),
    INPUT_NEEDED("Input needed"),
    ERROR("Processing interrupted"),
    SESSION_ENDED("Session ended"),
    TERMINAL_BELL("Terminal bell"),
    TERMINAL_NOTIFICATION("Terminal notification"),
}

/** Synthetic presentation input; no event source is connected here. */
data class NotificationEvent(
    val kind: NotificationEventKind,
)

data class NotificationText(
    val title: String,
    val body: String,
)

private val genericText = NotificationText("Kelpi", "New activity")

fun redactNotification(
    event: NotificationEvent,
    disclosure: NotificationDisclosure,
): NotificationText =
    when (disclosure) {
        NotificationDisclosure.Hidden -> genericText
        NotificationDisclosure.Content -> NotificationText("Kelpi", event.kind.summary)
    }

fun publicNotificationText(): NotificationText = genericText
