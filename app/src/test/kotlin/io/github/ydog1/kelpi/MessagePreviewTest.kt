package io.github.ydog1.kelpi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MessagePreviewTest {
    @Test
    fun `blank drafts cannot be previewed`() {
        assertNull(messagePreview(" \n\t "))
    }

    @Test
    fun `preview trims the edges but preserves the message body`() {
        assertEquals("hello  Kelpi\nsecond line", messagePreview("  hello  Kelpi\nsecond line\t "))
    }
}
