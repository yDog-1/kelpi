package jp.ydog.kelpi.persistence

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import jp.ydog.kelpi.session.PiSessionId

class DraftStoreVerifier : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        try {
            verify(context, intent.action)
            resultCode = 42
        } catch (failure: FixtureMismatch) {
            setResult(43, failure.message, null)
        } catch (failure: Exception) {
            setResult(43, failure.javaClass.simpleName, null)
        }
    }

    private fun verify(
        context: Context,
        action: String?,
    ) {
        val a = DraftKey(HostProfileId("host-a"), PiSessionId("session-1"))
        val b = DraftKey(HostProfileId("host-b"), PiSessionId("session-1"))
        val c = DraftKey(HostProfileId("host-a"), PiSessionId("session-2"))
        DraftStore(context).use { store ->
            when (action) {
                "jp.ydog.kelpi.d01.SEED" -> {
                    expect(store.notificationDisclosure() == NotificationDisclosure.Hidden, "Disclosure default was not Hidden")
                    SQLiteDatabase
                        .openDatabase(
                            context.noBackupFilesDir.resolve("settings-and-drafts.db").path,
                            null,
                            SQLiteDatabase.OPEN_READWRITE,
                        ).use { db ->
                            for (value in listOf("Content", "future-value")) {
                                db.execSQL(
                                    "INSERT OR REPLACE INTO settings (name, value) VALUES (?, ?)",
                                    arrayOf("notification_disclosure", value),
                                )
                                expect(
                                    store.notificationDisclosure() == NotificationDisclosure.Hidden,
                                    "Legacy or unknown disclosure was not hidden",
                                )
                            }
                        }
                    store.setNotificationDisclosure(NotificationDisclosure.Hidden)
                    expect(store.notificationDisclosure() == NotificationDisclosure.Hidden, "Hidden did not round trip")
                    store.setNotificationDisclosure(NotificationDisclosure.Content)
                    expect(store.notificationDisclosure() == NotificationDisclosure.Content, "Event kind did not round trip")
                    store.saveDraft(a, "draft a")
                    store.saveDraft(b, "draft b")
                    store.saveDraft(c, "draft c")
                    store.setNotificationDisclosure(NotificationDisclosure.Content)
                }

                "jp.ydog.kelpi.d01.CHECK" -> {
                    expect(store.draft(a) == "draft a", "Draft a did not survive process restart")
                    expect(store.draft(b) == "draft b", "Draft b did not survive process restart")
                    expect(store.draft(c) == "draft c", "Draft c did not survive process restart")
                    expect(store.notificationDisclosure() == NotificationDisclosure.Content, "Disclosure did not survive process restart")
                    store.clearDraft(a)
                    store.clearDraft(a)
                    expect(store.draft(a) == null, "Draft a was not cleared")
                    expect(store.draft(b) == "draft b", "Clearing draft a changed draft b")
                    expect(store.draft(c) == "draft c", "Clearing draft a changed draft c")
                    try {
                        store.saveDraft(c, "x".repeat(65_537))
                        throw FixtureMismatch("Oversized draft was accepted")
                    } catch (_: IllegalArgumentException) {
                        expect(store.draft(c) == "draft c", "Rejecting the oversized draft changed draft c")
                    }
                }

                "jp.ydog.kelpi.d01.CHECK_CLEARED" -> {
                    expect(store.draft(a) == null, "Cleared draft a returned after reboot")
                    expect(store.draft(b) == "draft b", "Draft b did not survive reboot")
                    expect(store.draft(c) == "draft c", "Draft c did not survive reboot")
                    expect(store.notificationDisclosure() == NotificationDisclosure.Content, "Disclosure did not survive reboot")
                }

                else -> {
                    throw FixtureMismatch("Unknown verification action")
                }
            }
        }
    }

    private fun expect(
        condition: Boolean,
        description: String,
    ) {
        if (!condition) throw FixtureMismatch(description)
    }

    private class FixtureMismatch(
        description: String,
    ) : Exception(description)
}
