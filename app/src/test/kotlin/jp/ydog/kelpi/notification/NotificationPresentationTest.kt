package jp.ydog.kelpi.notification

import jp.ydog.kelpi.persistence.NotificationDisclosure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class NotificationPresentationTest {
    @Test
    fun hiddenNeverIncludesEventDataForAnyKind() {
        for (kind in NotificationEventKind.entries) {
            val event = NotificationEvent(kind)
            val text = redactNotification(event, NotificationDisclosure.Hidden)
            assertEquals(NotificationText("Kelpi", "New activity"), text)
            assertFalse(text.toString().contains(kind.summary))
        }
    }

    @Test
    fun contentIncludesOnlyKindForEveryEvent() {
        val summaries =
            mapOf(
                NotificationEventKind.TASK_COMPLETED to "Task completed",
                NotificationEventKind.INPUT_NEEDED to "Input needed",
                NotificationEventKind.ERROR to "Processing interrupted",
                NotificationEventKind.SESSION_ENDED to "Session ended",
                NotificationEventKind.TERMINAL_BELL to "Terminal bell",
                NotificationEventKind.TERMINAL_NOTIFICATION to "Terminal notification",
            )
        for ((kind, summary) in summaries) {
            val event = NotificationEvent(kind)
            assertEquals(
                NotificationText("Kelpi", summary),
                redactNotification(event, NotificationDisclosure.Content),
            )
        }
        assertEquals(NotificationEventKind.entries.toSet(), summaries.keys)
    }

    @Test
    fun publicTextIsAlwaysGeneric() {
        for (disclosure in NotificationDisclosure.entries) {
            val event = NotificationEvent(NotificationEventKind.ERROR)
            redactNotification(event, disclosure)
            assertEquals(NotificationText("Kelpi", "New activity"), publicNotificationText())
        }
    }
}
