package jp.ydog.kelpi.setup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SshConfigSuggestionsTest {
    @Test
    fun selectionCopiesOnlyEndpointAndInvalidatesChangedHostVerification() {
        val draft =
            SetupDraft().apply {
                host = "old.example"
                port = "22"
                username = "old"
                hostKey = "unchanged"
            }
        val suggestions = parseSshConfigSuggestions("Host demo\n HostName demo.example.test\n Port 2222\n User testuser\n")
        assertEquals("old.example", draft.host)
        assertEquals("old", draft.username)
        draft.applySuggestion(suggestions.single())
        assertEquals("demo.example.test", draft.host)
        assertEquals("2222", draft.port)
        assertEquals("testuser", draft.username)
        assertEquals("unchanged", draft.hostKey)
        assertFalse(draft.confirmed)
        draft.host = "edited.example"
        assertEquals("edited.example", draft.host)
    }

    @Test
    fun unsupportedInputDoesNotChangeDraft() {
        val draft =
            SetupDraft().apply {
                host = "manual.example"
                port = "1234"
                username = "alice"
            }
        for (config in listOf("Include other", "Host *\n User alice", "Host demo\n IdentityFile key", "Host demo\n Port 70000")) {
            assertTrue(parseSshConfigSuggestions(config).isEmpty())
            assertEquals("manual.example", draft.host)
            assertEquals("1234", draft.port)
            assertEquals("alice", draft.username)
        }
    }

    @Test
    fun unreadableDocumentDoesNotChangeDraft() {
        val draft =
            SetupDraft().apply {
                host = "manual.example"
                port = "1234"
                username = "alice"
            }
        val suggestions = loadSshConfigSuggestions { throw java.io.IOException("unreadable") }
        assertEquals(null, suggestions)
        assertEquals("manual.example", draft.host)
        assertEquals("1234", draft.port)
        assertEquals("alice", draft.username)
    }

    @Test
    fun hashInsideATokenIsNotAComment() {
        assertTrue(parseSshConfigSuggestions("Host demo#note\n HostName picked.example").isEmpty())
        assertTrue(parseSshConfigSuggestions("Host demo\n HostName picked.example#note").isEmpty())
        assertEquals("picked.example", parseSshConfigSuggestions("Host demo # note\r\n\tHostName picked.example # note").single().host)
    }

    @Test
    fun defaultsAndAmbiguousEntries() {
        val suggestions = parseSshConfigSuggestions("Host demo\nHost DUP\nHost dup\nHost other\n User bob\n")
        assertEquals(listOf(SshConfigSuggestion("demo", "demo", "22", ""), SshConfigSuggestion("other", "other", "22", "bob")), suggestions)
        assertTrue(readSshConfigSuggestions(ByteArray(65537).inputStream()).isEmpty())
    }
}
