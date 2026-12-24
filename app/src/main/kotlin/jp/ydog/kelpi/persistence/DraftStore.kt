package jp.ydog.kelpi.persistence

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import jp.ydog.kelpi.session.PiSessionId

@JvmInline
value class HostProfileId(
    val value: String,
) {
    init {
        require(value.isNotBlank() && value.length <= 1024)
    }
}

data class DraftKey(
    val host: HostProfileId,
    val session: PiSessionId,
) {
    init {
        require(session.value.isNotBlank() && session.value.length <= 1024)
    }
}

enum class NotificationDisclosure { Hidden, Content }

class DraftStore(
    context: Context,
) : AutoCloseable {
    private val database =
        SQLiteDatabase
            .openOrCreateDatabase(
                context.noBackupFilesDir.resolve("settings-and-drafts.db"),
                null,
            ).also { db ->
                try {
                    db.beginTransaction()
                    try {
                        check(db.version <= 1) { "Unsupported settings and drafts database version" }
                        if (db.version == 0) {
                            db.execSQL(
                                "CREATE TABLE drafts (host TEXT NOT NULL, session TEXT NOT NULL, " +
                                    "body TEXT NOT NULL, PRIMARY KEY(host, session))",
                            )
                            db.execSQL("CREATE TABLE settings (name TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL)")
                            db.version = 1
                        }
                        db.setTransactionSuccessful()
                    } finally {
                        db.endTransaction()
                    }
                } catch (error: Exception) {
                    db.close()
                    throw error
                }
            }

    fun draft(key: DraftKey): String? =
        database
            .rawQuery(
                "SELECT body FROM drafts WHERE host = ? AND session = ?",
                arrayOf(key.host.value, key.session.value),
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }

    fun saveDraft(
        key: DraftKey,
        text: String,
    ) {
        require(text.length <= DRAFT_MAX_LENGTH)
        val values =
            ContentValues().apply {
                put("host", key.host.value)
                put("session", key.session.value)
                put("body", text)
            }
        database
            .insertWithOnConflict("drafts", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            .also { check(it != -1L) { "Could not save draft" } }
    }

    fun clearDraft(key: DraftKey) {
        database.delete("drafts", "host = ? AND session = ?", arrayOf(key.host.value, key.session.value))
    }

    fun clearHostDrafts(host: HostProfileId) {
        database.delete("drafts", "host = ?", arrayOf(host.value))
    }

    fun notificationDisclosure(): NotificationDisclosure =
        database.rawQuery("SELECT value FROM settings WHERE name = ?", arrayOf("notification_disclosure")).use { cursor ->
            val value = if (cursor.moveToFirst()) cursor.getString(0) else null
            parseNotificationDisclosure(value)
        }

    fun setNotificationDisclosure(disclosure: NotificationDisclosure) {
        val values =
            ContentValues().apply {
                put("name", "notification_disclosure")
                put("value", encodeNotificationDisclosure(disclosure))
            }
        database
            .insertWithOnConflict("settings", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            .also { check(it != -1L) { "Could not save setting" } }
    }

    override fun close() = database.close()
}
