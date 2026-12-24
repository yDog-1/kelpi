package jp.ydog.kelpi.persistence

import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationDisclosurePreferenceTest {
    @Test
    fun defaultLegacyAndUnknownValuesAreHidden() {
        for (value in listOf(null, "Hidden", "Content", "FULL", "v2:summary", "unexpected")) {
            assertEquals(NotificationDisclosure.Hidden, parseNotificationDisclosure(value))
        }
    }

    @Test
    fun explicitChoicesRoundTrip() {
        assertEquals(
            NotificationDisclosure.Hidden,
            parseNotificationDisclosure(encodeNotificationDisclosure(NotificationDisclosure.Hidden)),
        )
        assertEquals(
            NotificationDisclosure.Content,
            parseNotificationDisclosure(encodeNotificationDisclosure(NotificationDisclosure.Content)),
        )
    }
}
