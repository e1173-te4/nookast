package ru.e1173.nookast.data.remote

import java.io.IOException
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import ru.e1173.nookast.auth.AuthSession
import ru.e1173.nookast.auth.ServerAddress
import ru.e1173.nookast.core.network.HttpClients

/** Which episode count the podcast tiles show (`podcast_count_display` of the account). */
enum class PodcastCountDisplay { TOTAL, UNPLAYED }

/** Reads what the server decides for the app (PinePods 0.9.3+). Throws when the server did not answer. */
class ServerOptionsClient(
    private val httpClient: OkHttpClient = HttpClients.pinePods,
) {
    /** `SEARCH_ENABLED` of the server; true on 0.9.2 and older, whose answer has no such field. */
    fun searchEnabled(session: AuthSession): Boolean =
        (get(session, "/api/data/config") ?: throw IOException("no server config")).optBoolean("search_enabled", true)

    /** The account's choice for the tiles; null on 0.9.2 and older, which have no such route. */
    fun podcastCount(session: AuthSession): PodcastCountDisplay? =
        when (get(session, "/api/data/get_podcast_count_display/${session.userId}")?.optString("display")) {
            "total" -> PodcastCountDisplay.TOTAL
            "unplayed" -> PodcastCountDisplay.UNPLAYED
            else -> null
        }

    /** The answer, or null when the server has no such route. */
    private fun get(session: AuthSession, path: String): JSONObject? {
        val request = Request.Builder()
            .url(requireNotNull(ServerAddress.normalize(session.serverUrl).getOrThrow().resolve(path)))
            .header("Api-Key", session.apiKey)
            .header("Accept", "application/json")
            .get()
            .build()
        return httpClient.newCall(request).execute().use { response ->
            when {
                response.code == 404 -> null
                !response.isSuccessful -> throw IOException("$path: ${response.code}")
                else -> JSONObject(response.body.string())
            }
        }
    }
}
