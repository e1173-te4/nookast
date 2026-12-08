package ru.e1173.nookast.app

import android.content.Context
import androidx.core.content.edit
import ru.e1173.nookast.core.sync.SyncMarks

/** [SyncMarks] that survive app restarts, so a one-off check runs once per account (BL-005). */
internal class PreferenceSyncMarks(context: Context) : SyncMarks {
    private val preferences = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override fun isDone(key: String) = preferences.getBoolean(key, false)

    override fun markDone(key: String) = preferences.edit { putBoolean(key, true) }

    private companion object {
        const val FILE = "nookast_sync_marks"
    }
}
