package ru.e1173.nookast.data.local

import android.content.SharedPreferences
import android.util.Log
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Longest description, in chars, that the app keeps for one episode or podcast. Android reads a
 * query result through a CursorWindow (2 MB by default, less on some devices) and cannot read a
 * row that does not fit into it: 1.2.6 crashed on a podcast whose show notes carried an inline
 * picture of several megabytes (user, 27.11.2026). 20 000 chars stay under 60 KB even in UTF-8
 * Cyrillic and still hold long show notes with their timestamps.
 */
const val MAX_STORED_DESCRIPTION_CHARS = 20_000

/** A cached dashboard larger than this is dropped on open and read again from the server. */
internal const val MAX_STORED_DASHBOARD_CHARS = 500_000

private const val BASE64_MARK = ";base64,"

// No whitespace in the payload: in plain-text notes the words after a picture must stay. A
// picture wrapped over lines is only partly removed; the length cap below is the real guarantee.
private val INLINE_DATA_URI = Regex("""data:[\w.+-]+/[\w.+-]+;base64,[A-Za-z0-9+/]+={0,2}""")

/**
 * The description as the app stores and shows it: inline base64 pictures removed (the app never
 * draws them) and the text cut to [MAX_STORED_DESCRIPTION_CHARS]. Every parser of a server or
 * feed description passes through here before the text can reach Room.
 */
fun String.boundedDescription(): String {
    val stripped = if (contains(BASE64_MARK)) INLINE_DATA_URI.replace(this, "") else this
    if (stripped.length <= MAX_STORED_DESCRIPTION_CHARS) return stripped
    var end = MAX_STORED_DESCRIPTION_CHARS
    if (Character.isHighSurrogate(stripped[end - 1])) end--
    return stripped.substring(0, end)
}

/**
 * Cuts descriptions that an earlier version already stored (1.2.6 kept them whole) so their rows
 * fit a CursorWindow again. Episode rows keep their first chars: the next refresh rewrites them.
 * A podcast description is emptied instead, because the merge keeps a non-blank stored one over
 * the server's and a cut one may end in a dangling inline picture.
 */
internal fun boundStoredTexts(db: SupportSQLiteDatabase) {
    val max = MAX_STORED_DESCRIPTION_CHARS
    for (table in listOf("podcast_episode_cache", "queue_episode_cache", "current_playback_context")) {
        db.execSQL("UPDATE $table SET description = substr(description, 1, $max) WHERE length(description) > $max")
    }
    for (table in listOf("podcast_details_cache", "podcast_subscriptions")) {
        db.execSQL("UPDATE $table SET description = '' WHERE length(description) > $max")
    }
    db.execSQL("DELETE FROM dashboard_cache WHERE length(payload_json) > $MAX_STORED_DASHBOARD_CHARS")
}

/**
 * Runs [boundStoredTexts] once per install: length() reads every stored text, which a cold start
 * should not pay each time. A failure is logged and retried on the next open, never thrown: the
 * database must open even if the cleanup cannot run (a full disk, say).
 */
internal fun boundStoredTextsCallback(preferences: SharedPreferences): RoomDatabase.Callback =
    object : RoomDatabase.Callback() {
        override fun onOpen(db: SupportSQLiteDatabase) {
            if (preferences.getBoolean(STORED_TEXTS_BOUNDED_KEY, false)) return
            runCatching { boundStoredTexts(db) }
                .onSuccess { preferences.edit().putBoolean(STORED_TEXTS_BOUNDED_KEY, true).apply() }
                .onFailure { Log.w("StoredText", "Could not bound stored texts", it) }
        }
    }

internal const val STORED_TEXTS_PREFERENCES = "stored_texts"
private const val STORED_TEXTS_BOUNDED_KEY = "bounded_v1"
