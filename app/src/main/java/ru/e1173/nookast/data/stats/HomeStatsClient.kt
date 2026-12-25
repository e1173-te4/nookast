package ru.e1173.nookast.data.stats

import java.io.IOException
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import ru.e1173.nookast.auth.AuthSession
import ru.e1173.nookast.auth.ServerAddress
import ru.e1173.nookast.core.network.HttpClients
import ru.e1173.nookast.core.network.optText
import ru.e1173.nookast.data.remote.QueueLoadError
import ru.e1173.nookast.data.remote.QueueLoadException

/** Reads what Home's statistics are made of (BL-119). It only asks: nothing here changes the server. */
class HomeStatsClient(
    private val httpClient: OkHttpClient = HttpClients.pinePods,
) {
    /**
     * The whole history, page by page, and the account's totals. The history and the total are
     * required; without the rest a phrase or an offer is missing, not the sections.
     */
    fun fetch(session: AuthSession, now: LocalDateTime, zone: ZoneId): HomeStats {
        val base = ServerAddress.normalize(session.serverUrl).getOrThrow()
        val history = buildList {
            var offset = 0
            while (offset < MAX_ROWS) {
                val page = parseHistoryPage(
                    get(
                        session,
                        url(base, "/api/data/user_history/${session.userId}") {
                            addQueryParameter("limit", PAGE.toString())
                            addQueryParameter("offset", offset.toString())
                            addQueryParameter("sort_by", "date")
                            addQueryParameter("sort_order", "desc")
                        },
                    ),
                    zone,
                )
                addAll(page.rows)
                offset += PAGE
                if (page.size == 0 || offset >= page.total) break
            }
        }
        val userId = session.userId.toString()
        val stats = JSONObject(get(session, url(base, "/api/data/get_stats") { addQueryParameter("user_id", userId) }))
        val extended = optional { JSONObject(get(session, url(base, "/api/data/get_extended_stats") { addQueryParameter("user_id", userId) })) }
        val untouched = optional { parseUntouched(get(session, url(base, "/api/data/return_pods_extra/$userId") {}), history) }
        return homeStats(history, accountTotals(stats, extended, untouched.orEmpty(), zone), now)
    }

    private fun url(base: HttpUrl, path: String, query: HttpUrl.Builder.() -> Unit): HttpUrl =
        requireNotNull(base.resolve(path)).newBuilder().apply(query).build()

    /** An older server may not have the section. A lost connection still fails the whole pass: it is tried again. */
    private fun <T> optional(read: () -> T): T? = try {
        read()
    } catch (error: QueueLoadException) {
        if (error.reason != QueueLoadError.SERVER) throw error
        null
    } catch (_: org.json.JSONException) {
        null
    }

    private fun get(session: AuthSession, url: HttpUrl): String {
        val request = Request.Builder().url(url).header("Api-Key", session.apiKey).header("Accept", "application/json").get().build()
        try {
            return httpClient.newCall(request).execute().use { response ->
                if (response.code == 401 || response.code == 403) throw QueueLoadException(QueueLoadError.AUTHENTICATION)
                if (!response.isSuccessful) throw QueueLoadException(QueueLoadError.SERVER)
                response.body.string()
            }
        } catch (error: QueueLoadException) {
            throw error
        } catch (error: IOException) {
            throw QueueLoadException(QueueLoadError.NETWORK, error)
        }
    }

    private companion object {
        /** The server gives no more at once. */
        const val PAGE = 200

        /** A guard against a server that never ends its pages. */
        const val MAX_ROWS = 40_000
    }
}

internal class HistoryPage(val rows: List<HistoryListen>, val size: Int, val total: Int)

internal fun parseHistoryPage(body: String, zone: ZoneId): HistoryPage {
    val root = JSONObject(body)
    val items = root.optJSONArray("data") ?: JSONArray()
    val rows = (0 until items.length()).mapNotNull { items.optJSONObject(it) }.mapNotNull { item ->
        val id = item.optInt("episodeid", 0).takeIf { it > 0 } ?: return@mapNotNull null
        val listened = item.optText("listendate")
        HistoryListen(
            episodeId = id,
            podcast = item.optText("podcastname").trim(),
            title = item.optText("episodetitle").trim(),
            serverMinute = listened.replace(' ', 'T').take(MINUTE_CHARS),
            at = serverTime(listened, zone),
            publishedAt = serverTime(item.optText("episodepubdate"), zone),
            seconds = item.optLong("listenduration", 0).coerceAtLeast(0),
            video = item.optBoolean("is_youtube", false),
        )
    }
    return HistoryPage(rows, items.length(), root.optInt("total", items.length()))
}

/**
 * Podcasts nobody has played: the server counts no played episode, and the history has none either.
 * A row without the count says nothing about playing, so it is not offered.
 */
internal fun parseUntouched(body: String, history: List<HistoryListen>): List<UntouchedPodcast> {
    val items = when (val root = JSONTokener(body).nextValue()) {
        is JSONArray -> root
        is JSONObject -> root.optJSONArray("pods") ?: root.optJSONArray("data") ?: JSONArray()
        else -> JSONArray()
    }
    val heard = history.mapTo(mutableSetOf()) { it.podcast.lowercase() }
    return (0 until items.length()).mapNotNull { items.optJSONObject(it) }.mapNotNull { item ->
        val name = item.optText("podcastname").trim()
        UntouchedPodcast(item.optInt("podcastid", 0), name).takeIf {
            it.podcastId > 0 && name.isNotEmpty() && !item.optBoolean("is_youtube", false) &&
                item.optInt("episodes_played", -1) == 0 && item.optInt("episodecount", 0) >= TRIAL_EPISODES && name.lowercase() !in heard
        }
    }
}

internal fun accountTotals(stats: JSONObject, extended: JSONObject?, untouched: List<UntouchedPodcast>, zone: ZoneId) = AccountTotals(
    listenedMinutes = stats.optLong("TimeListened", 0).coerceAtLeast(0),
    userSince = serverTime(stats.optText("UserCreated"), zone)?.toLocalDate(),
    backlogSeconds = extended?.takeIf { it.has("backlog_seconds") }?.optLong("backlog_seconds", 0)?.takeIf { it > 0 },
    untouched = untouched,
)

/** The server writes UTC, mostly without saying so. */
private fun serverTime(raw: String, zone: ZoneId): LocalDateTime? {
    if (raw.isBlank()) return null
    val text = raw.replace(' ', 'T')
    return runCatching { OffsetDateTime.parse(text).atZoneSameInstant(zone).toLocalDateTime() }
        .recoverCatching { LocalDateTime.parse(text.take(SECOND_CHARS)).atZone(ZoneOffset.UTC).withZoneSameInstant(zone).toLocalDateTime() }
        .getOrNull()
}

private const val MINUTE_CHARS = 16
private const val SECOND_CHARS = 19
private const val TRIAL_EPISODES = 3
