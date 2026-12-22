package ru.e1173.nookast.app

import android.content.Context
import androidx.core.content.edit
import ru.e1173.nookast.core.sync.SyncMarks

/** [SyncMarks] that survive app restarts, so a one-off check runs once per account (BL-005). */
internal class PreferenceSyncMarks(context: Context) : SyncMarks {
    private val preferences = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override fun isDone(key: String) = preferences.getBoolean(key, false)

    override fun markDone(key: String) = preferences.edit { putBoolean(key, true) }

    override fun stampedAt(key: String): Long? = STAMP_PREFIX.plus(key).takeIf(preferences::contains)?.let { preferences.getLong(it, 0) }

    override fun stamp(key: String, atMs: Long) = preferences.edit { putLong(STAMP_PREFIX + key, atMs) }

    override fun forget(key: String) = preferences.edit {
        remove(key)
        remove(STAMP_PREFIX + key)
    }

    private companion object {
        const val FILE = "nookast_sync_marks"
        const val STAMP_PREFIX = "at:"
    }
}
