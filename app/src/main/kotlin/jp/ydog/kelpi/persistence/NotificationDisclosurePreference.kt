package jp.ydog.kelpi.persistence

internal fun parseNotificationDisclosure(value: String?): NotificationDisclosure =
    when (value) {
        "v2:hidden" -> NotificationDisclosure.Hidden
        "v2:content" -> NotificationDisclosure.Content
        else -> NotificationDisclosure.Hidden
    }

internal fun encodeNotificationDisclosure(value: NotificationDisclosure): String =
    when (value) {
        NotificationDisclosure.Hidden -> "v2:hidden"
        NotificationDisclosure.Content -> "v2:content"
    }
