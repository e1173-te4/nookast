package ru.e1173.nookast.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import ru.e1173.nookast.auth.AuthSession
import ru.e1173.nookast.core.errors.bestEffort
import ru.e1173.nookast.core.sync.AccountIdentity
import ru.e1173.nookast.data.remote.PodcastCountDisplay
import ru.e1173.nookast.data.remote.ServerOptionsClient

data class ServerOptionValues(
    /** False when the server's owner turned the podcast search off: podcasts are added by feed link only. */
    val searchEnabled: Boolean = true,
    /** Which number the podcast tiles show; null when the server has no such setting (0.9.2). */
    val podcastCount: PodcastCountDisplay? = null,
)

/**
 * What the server decides for the app (DEC-095), kept per account, so a start without the internet
 * shows the last known answer. A failed read changes nothing.
 */
class ServerOptions(
    context: Context,
    private val client: ServerOptionsClient = ServerOptionsClient(),
) {
    private val preferences: SharedPreferences = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private val lock = Any()
    private var account: String? = null
    private val _values = MutableStateFlow(ServerOptionValues())

    /** The options of the account given to [show] last. */
    val values: StateFlow<ServerOptionValues> = _values.asStateFlow()

    /**
     * Switches [values] to the last known options of [session]'s account. Only the signed-in account
     * is shown: a refresh that outlives a sign-out stores its answer and changes nothing on screen.
     */
    fun show(session: AuthSession): ServerOptionValues = synchronized(lock) {
        val key = AccountIdentity.of(session).fingerprint
        account = key
        read(key).also { _values.value = it }
    }

    /** Asks the server whether it searches. Blocks on the network. */
    fun refreshSearch(session: AuthSession) {
        bestEffort {
            val enabled = client.searchEnabled(session)
            store(session) { key -> putBoolean(SEARCH + key, enabled) }
        }
    }

    /** Asks the server which number the podcast tiles show; returns the last known answer. Blocks on the network. */
    fun refreshPodcastCount(session: AuthSession): PodcastCountDisplay? {
        bestEffort {
            val display = client.podcastCount(session)
            store(session) { key -> if (display == null) remove(COUNT + key) else putString(COUNT + key, display.name) }
        }
        return synchronized(lock) { read(AccountIdentity.of(session).fingerprint) }.podcastCount
    }

    private fun store(session: AuthSession, change: SharedPreferences.Editor.(String) -> Unit) = synchronized(lock) {
        val key = AccountIdentity.of(session).fingerprint
        preferences.edit { change(key) }
        // The user may have signed in to another account while the server was answering.
        if (key == account) _values.value = read(key)
    }

    private fun read(key: String) = ServerOptionValues(
        searchEnabled = preferences.getBoolean(SEARCH + key, true),
        podcastCount = preferences.getString(COUNT + key, null)?.let { name -> PodcastCountDisplay.entries.firstOrNull { it.name == name } },
    )

    private companion object {
        const val FILE = "nookast_server_options"
        const val SEARCH = "search:"
        const val COUNT = "count:"
    }
}
