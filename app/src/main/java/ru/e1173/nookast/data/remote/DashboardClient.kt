package ru.e1173.nookast.data.remote

import ru.e1173.nookast.data.local.boundedDescription
import ru.e1173.nookast.core.network.optText
import ru.e1173.nookast.core.network.HttpClients
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import ru.e1173.nookast.auth.AuthSession
import ru.e1173.nookast.auth.ServerAddress
import ru.e1173.nookast.core.errors.bestEffort
import ru.e1173.nookast.core.sync.keepsListeningReport

data class DashboardSnapshot(
    val analytics: DashboardAnalytics = DashboardAnalytics(),
    val playlists: List<DashboardPlaylist> = emptyList(),
    val savedEpisodes: List<DashboardEpisode> = emptyList(),
    /** Every saved episode; [savedEpisodes] holds only the latest. */
    val savedEpisodeIds: Set<Int> = savedEpisodes.mapTo(mutableSetOf()) { it.episodeId },
    val refreshedAtEpochMs: Long = 0,
)

/**
 * «Your week» (BL-072). The figures come together from one source: the server's listening journal
 * once it holds seven full days, else the listening history and the home overview.
 */
data class DashboardAnalytics(
    /** The server's own weekly total; shown only while there are no [recentDays]. */
    val weeklyListenSeconds: Long = 0,
    val weeklyCompletedEpisodes: Int = 0,
    /** Seven days, oldest first (label = ISO date). */
    val recentDays: List<DashboardDay> = emptyList(),
    val weekPodcastName: String = "",
    val weekPodcastSeconds: Long = 0,
    /** Known from the journal only; null when the podcast left the library. */
    val weekPodcastId: Int? = null,
    val weekPodcastArtworkUrl: String = "",
    val fromJournal: Boolean = false,
)

data class DashboardDay(
    val label: String,
    val listenSeconds: Long,
)

data class DashboardPlaylist(
    val playlistId: Int,
    val name: String,
    val description: String,
    val iconName: String,
    val episodeCount: Int?,
    val includeUnplayed: Boolean,
    val includePartiallyPlayed: Boolean,
    val includePlayed: Boolean,
    val timeFilterHours: Int?,
    val minDurationSeconds: Int?,
    val maxDurationSeconds: Int?,
)

data class DashboardEpisode(
    val episodeId: Int,
    val podcastId: Int?,
    val title: String,
    val podcastName: String,
    val artworkUrl: String,
    val mediaUrl: String,
    val durationSeconds: Int,
    val listenedSeconds: Int,
    val completed: Boolean,
    val downloadedOnServer: Boolean,
    val publishedAt: String = "",
)

class DashboardClient(
    private val httpClient: OkHttpClient = HttpClients.pinePods,
) {
    fun fetch(
        session: AuthSession,
        cached: DashboardSnapshot?,
        refreshedAtEpochMs: Long,
        serverVersion: String?,
        zone: ZoneId = ZoneId.systemDefault(),
    ): DashboardSnapshot {
        val baseUrl = ServerAddress.normalize(session.serverUrl).getOrThrow()
        val failures = mutableListOf<Throwable>()
        var successfulSections = 0

        fun fetchSection(url: HttpUrl): String? = try {
            get(session, url).also { successfulSections++ }
        } catch (error: Exception) {
            failures += error
            null
        }

        val playlists = fetchSection(
            endpoint(baseUrl, "/api/data/get_playlists", session.userId),
        )
        fun savedPage(limit: Int, offset: Int) = fetchSection(
            requireNotNull(baseUrl.resolve("/api/data/saved_episode_list/${session.userId}"))
                .newBuilder()
                .addQueryParameter("limit", limit.toString())
                .addQueryParameter("offset", offset.toString())
                .addQueryParameter("sort_by", "savedate")
                .addQueryParameter("sort_order", "desc")
                .build(),
        )
        val saved = savedPage(SAVED_EPISODE_LIMIT, 0)

        // Your week reads the account's own record, so every device shows the same days
        // (user, 29.10.2026: no device-only statistics).
        val now = Instant.ofEpochMilli(refreshedAtEpochMs)
        var journal: DashboardAnalytics? = null
        var journalFailed = false
        if (keepsListeningReport(serverVersion)) {
            runCatching { journalWeek(now, zone) { from, to -> fetchSection(reportUrl(baseUrl, session.userId, from, to)) } }
                .onSuccess { journal = it }
                .onFailure { journalFailed = true }
        }
        // A journal week that was once shown is kept whole when the server cannot be asked: its
        // figures and the history's do not mix. Only while it still ends today or yesterday, though.
        val cachedJournal = cached?.analytics?.takeIf { it.fromJournal }
        val cachedEnd = cachedJournal?.recentDays?.lastOrNull()?.label
            ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val keepCached = journalFailed && cachedEnd != null &&
            !cachedEnd.isBefore(now.atZone(zone).toLocalDate().minusDays(1))
        var overview: String? = null
        var history: String? = null
        if (journal == null && !keepCached) {
            overview = fetchSection(endpoint(baseUrl, "/api/data/home_overview", session.userId))
            history = fetchSection(
                requireNotNull(baseUrl.resolve("/api/data/user_history/${session.userId}"))
                    .newBuilder()
                    .addQueryParameter("limit", HISTORY_PAGE.toString())
                    .addQueryParameter("offset", "0")
                    .addQueryParameter("sort_by", "date")
                    .addQueryParameter("sort_order", "desc")
                    .build(),
            )
        }

        if (successfulSections == 0) {
            throw failures.firstOrNull() ?: QueueLoadException(QueueLoadError.NETWORK)
        }

        var analytics = journal ?: cached?.analytics ?: DashboardAnalytics()
        // Over a journal week the overview's totals come only with the history's days.
        if (cachedJournal == null || history != null) {
            overview?.let { runCatching { analytics = parseHomeOverview(it, analytics) } }
        }
        history?.let {
            runCatching { parseRecentHistory(it, analytics, now.atZone(zone).toLocalDate(), zone) }
                .onSuccess { parsed -> analytics = parsed }
        }

        val parsedSaved = saved?.let(::parseSavedEpisodes)
        val savedIds = parsedSaved?.podcastEpisodeIds?.toMutableSet()
        if (parsedSaved != null && savedIds != null) {
            var offset = SAVED_EPISODE_LIMIT
            while (offset < parsedSaved.total) {
                val page = savedPage(SAVED_IDS_PAGE, offset)?.let(::parseSavedEpisodes)
                if (page == null || page.episodes.isEmpty()) {
                    // What was known stays: an unread page must not make an episode look unsaved.
                    savedIds += cached?.savedEpisodeIds.orEmpty()
                    break
                }
                savedIds += page.podcastEpisodeIds
                offset += SAVED_IDS_PAGE
            }
        }

        return DashboardSnapshot(
            analytics = analytics,
            playlists = playlists?.let(::parsePlaylists) ?: cached?.playlists.orEmpty(),
            savedEpisodes = parsedSaved?.episodes ?: cached?.savedEpisodes.orEmpty(),
            savedEpisodeIds = savedIds ?: cached?.savedEpisodeIds.orEmpty(),
            refreshedAtEpochMs = refreshedAtEpochMs,
        )
    }

    /**
     * The week from `listening_report`, or null while the journal is younger than seven full days.
     * Its days are the server user's, so «today» is taken in the zone the report names.
     */
    private fun journalWeek(
        now: Instant,
        deviceZone: ZoneId,
        ask: (LocalDate, LocalDate) -> String?,
    ): DashboardAnalytics? {
        fun report(today: LocalDate) = bodyObject(
            ask(today.minusDays(6), today) ?: throw QueueLoadException(QueueLoadError.SERVER),
            unwrapData = false,
        )
        var today = now.atZone(deviceZone).toLocalDate()
        var root = report(today)
        val zone = runCatching { ZoneId.of(root.optStringAny("timezone")) }.getOrDefault(ZoneOffset.UTC)
        val serverToday = now.atZone(zone).toLocalDate()
        // The journal's first day is only partly recorded.
        val since = runCatching { LocalDate.parse(root.optStringAny("recorded_since")) }.getOrNull() ?: return null
        if (serverToday.isBefore(since.plusDays(JOURNAL_AFTER_DAYS))) return null
        if (serverToday != today) {
            today = serverToday
            root = report(today)
        }
        return parseListeningReport(root, today)
    }

    internal fun parseListeningReport(root: JSONObject, today: LocalDate): DashboardAnalytics {
        val daily = root.optJSONArray("daily").objects()
            .associate { it.optStringAny("date") to it.optLongAny("seconds", fallback = 0).coerceAtLeast(0) }
        // The server leaves out the days without listening.
        val days = (6 downTo 0).map { back ->
            val date = today.minusDays(back.toLong()).toString()
            DashboardDay(date, daily[date] ?: 0)
        }
        val top = root.optJSONArray("top_podcasts").objects().firstOrNull()
        return DashboardAnalytics(
            weeklyListenSeconds = days.sumOf { it.listenSeconds },
            weeklyCompletedEpisodes = root.optIntAny("finished", fallback = 0).coerceAtLeast(0),
            recentDays = days,
            weekPodcastName = top?.optStringAny("name").orEmpty(),
            weekPodcastSeconds = top?.optLongAny("seconds", fallback = 0)?.coerceAtLeast(0) ?: 0,
            weekPodcastId = top?.optNullableInt("podcast_id"),
            weekPodcastArtworkUrl = top?.optStringAny("artwork").orEmpty(),
            fromJournal = true,
        )
    }

    internal fun parseHomeOverview(
        body: String,
        previous: DashboardAnalytics = DashboardAnalytics(),
    ): DashboardAnalytics {
        val weekly = bodyObject(body).optObject("weekly_stats") ?: JSONObject()
        return previous.copy(
            weeklyListenSeconds = weekly.optLongAny(
                "seconds_listened",
                "listen_time",
                fallback = previous.weeklyListenSeconds,
            ).coerceAtLeast(0),
            weeklyCompletedEpisodes = weekly.optIntAny(
                "episodes_completed",
                "completed_episodes",
                fallback = previous.weeklyCompletedEpisodes,
            ).coerceAtLeast(0),
            fromJournal = false,
        )
    }

    internal fun parsePlaylists(body: String): List<DashboardPlaylist> {
        val items = bodyArray(body, "playlists", "data")
        return buildList(items.length()) {
            for (index in 0 until items.length()) {
                val item = items.optJSONObject(index) ?: continue
                val id = item.optIntAny("playlist_id", "playlistid", "id", fallback = 0)
                if (id <= 0) continue
                add(
                    DashboardPlaylist(
                        playlistId = id,
                        name = item.optStringAny("name", "playlist_name"),
                        description = item.optStringAny("description").boundedDescription(),
                        iconName = item.optStringAny("icon_name", "icon"),
                        episodeCount = item.optNullableInt(
                            "episode_count",
                            "episodecount",
                            "count",
                        )?.coerceAtLeast(0),
                        includeUnplayed = item.optBoolean("include_unplayed", true),
                        includePartiallyPlayed = item.optBoolean(
                            "include_partially_played",
                            true,
                        ),
                        includePlayed = item.optBoolean("include_played", false),
                        timeFilterHours = item.optNullableInt("time_filter_hours"),
                        minDurationSeconds = item.optNullableInt("min_duration"),
                        maxDurationSeconds = item.optNullableInt("max_duration"),
                    ),
                )
            }
        }
    }

    internal fun parseSavedEpisodes(body: String): SavedEpisodesResult {
        val root = bodyObject(body, unwrapData = false)
        val items = root.optArray("saved_episodes", "episodes", "data") ?: JSONArray()
        val podcastEpisodeIds = mutableSetOf<Int>()
        val episodes = buildList(items.length()) {
            for (index in 0 until items.length()) {
                val item = items.optJSONObject(index) ?: continue
                val episodeId = item.optIntAny("episodeid", "episode_id", fallback = 0)
                if (episodeId <= 0) continue
                if (!item.optBoolean("is_youtube", false)) podcastEpisodeIds += episodeId
                add(
                    DashboardEpisode(
                        episodeId = episodeId,
                        podcastId = item.optNullableInt("podcastid", "podcast_id"),
                        title = item.optStringAny("episodetitle", "episode_title", "title"),
                        podcastName = item.optStringAny("podcastname", "podcast_name"),
                        artworkUrl = item.optStringAny(
                            "episodeartwork",
                            "artworkurl",
                            "artwork_url",
                        ),
                        mediaUrl = item.optStringAny("episodeurl", "episode_url", "url"),
                        durationSeconds = item.optIntAny(
                            "episodeduration",
                            "duration",
                            fallback = 0,
                        ).coerceAtLeast(0),
                        listenedSeconds = item.optIntAny(
                            "listenduration",
                            "listen_duration",
                            fallback = 0,
                        ).coerceAtLeast(0),
                        completed = item.optBoolean("completed", false),
                        downloadedOnServer = item.optBoolean("downloaded", false),
                        publishedAt = item.optStringAny("episodepubdate", "episode_pubdate", "pubdate"),
                    ),
                )
            }
        }
        return SavedEpisodesResult(
            episodes = episodes,
            total = root.optIntAny("total", fallback = episodes.size).coerceAtLeast(0),
            podcastEpisodeIds = podcastEpisodeIds,
        )
    }

    private fun get(session: AuthSession, url: HttpUrl): String {
        val request = Request.Builder()
            .url(url)
            .header("Api-Key", session.apiKey)
            .header("Accept", "application/json")
            .get()
            .build()
        try {
            return httpClient.newCall(request).execute().use { response ->
                when (response.code) {
                    401, 403 -> throw QueueLoadException(QueueLoadError.AUTHENTICATION)
                    in 300..399 -> throw QueueLoadException(QueueLoadError.SERVER)
                }
                if (!response.isSuccessful) throw QueueLoadException(QueueLoadError.SERVER)
                response.body.string()
            }
        } catch (error: QueueLoadException) {
            throw error
        } catch (error: IOException) {
            throw QueueLoadException(QueueLoadError.NETWORK, error)
        }
    }

    private fun endpoint(baseUrl: HttpUrl, path: String, userId: Int): HttpUrl =
        requireNotNull(baseUrl.resolve(path))
            .newBuilder()
            .addQueryParameter("user_id", userId.toString())
            .build()

    private fun reportUrl(baseUrl: HttpUrl, userId: Int, from: LocalDate, to: LocalDate): HttpUrl =
        requireNotNull(baseUrl.resolve("/api/data/listening_report"))
            .newBuilder()
            .addQueryParameter("user_id", userId.toString())
            .addQueryParameter("start", from.toString())
            .addQueryParameter("end", to.toString())
            .build()

    private companion object {
        const val SAVED_EPISODE_LIMIT = 20

        /** The server gives no more at once. */
        const val SAVED_IDS_PAGE = 200

        /** Seven full days after the journal's first, partial one (BL-072). */
        const val JOURNAL_AFTER_DAYS = 8L
    }
}

/**
 * The last week from `user_history` (newest first). PinePods keeps one row per episode with the
 * last listen time and position, so a day's figure is the position reached in episodes last played
 * that day. Rows written in one burst (a history import: 965 episodes at 09:39 on 6.11.2025 made
 * Thursday «1328 h», user 29.10.2026) are not listening and are skipped. Dates are UTC on the server.
 */
internal fun parseRecentHistory(
    body: String,
    previous: DashboardAnalytics,
    today: java.time.LocalDate,
    zone: java.time.ZoneId,
): DashboardAnalytics {
    val root = JSONTokener(body).nextValue()
    val items = when (root) {
        is JSONArray -> root
        is JSONObject -> root.optJSONArray("data") ?: root.optJSONObject("data")?.optJSONArray("episodes")
            ?: root.optJSONArray("episodes") ?: return previous
        else -> return previous
    }
    data class Entry(val raw: String, val at: java.time.LocalDateTime, val seconds: Long, val podcast: String)
    val entries = items.objects().mapNotNull { item ->
        val raw = item.optStringAny("listendate", "listen_date")
        val at = parseServerTime(raw, zone) ?: return@mapNotNull null
        Entry(raw, at, item.optLongAny("listenduration", "listen_duration", fallback = 0).coerceAtLeast(0), item.optStringAny("podcastname", "podcast_name"))
    }
    val bursts = entries.groupingBy { it.raw.take(16) }.eachCount().filterValues { it >= IMPORT_BURST }.keys
    val real = entries.filter { it.raw.take(16) !in bursts }
    val from = today.minusDays(6)
    val week = real.filter { !it.at.toLocalDate().isBefore(from) && !it.at.toLocalDate().isAfter(today) }
    val days = (0..6).map { offset ->
        val date = from.plusDays(offset.toLong())
        DashboardDay(date.toString(), week.filter { it.at.toLocalDate() == date }.sumOf { it.seconds })
    }
    val top = week.filter { it.podcast.isNotBlank() }.groupBy { it.podcast }
        .mapValues { (_, list) -> list.sumOf { it.seconds } }.maxByOrNull { it.value }
    return previous.copy(
        recentDays = days,
        weekPodcastName = top?.key.orEmpty(),
        weekPodcastSeconds = top?.value ?: 0,
        weekPodcastId = null,
        weekPodcastArtworkUrl = "",
        fromJournal = false,
    )
}

private const val IMPORT_BURST = 5
private const val HISTORY_PAGE = 200

private fun parseServerTime(raw: String, zone: java.time.ZoneId): java.time.LocalDateTime? {
    if (raw.isBlank()) return null
    bestEffort { return java.time.OffsetDateTime.parse(raw).atZoneSameInstant(zone).toLocalDateTime() }
    return runCatching {
        java.time.LocalDateTime.parse(raw.replace(' ', 'T').take(19))
            .atZone(java.time.ZoneOffset.UTC).withZoneSameInstant(zone).toLocalDateTime()
    }.getOrNull()
}

data class SavedEpisodesResult(
    val episodes: List<DashboardEpisode>,
    val total: Int,
    /** Without YouTube videos: the server counts those apart, so a video may share its id with an episode. */
    val podcastEpisodeIds: Set<Int>,
)

internal fun DashboardSnapshot.toCacheJson(): String = JSONObject().apply {
    put("refreshed_at", refreshedAtEpochMs)
    put("analytics", analytics.toJson())
    put("playlists", JSONArray().apply { playlists.forEach { put(it.toJson()) } })
    put("saved_ids", JSONArray(savedEpisodeIds))
    put("saved_episodes", JSONArray().apply { savedEpisodes.forEach { put(it.toJson()) } })
}.toString()

internal fun dashboardSnapshotFromCacheJson(value: String): DashboardSnapshot? = runCatching {
    val root = JSONObject(value)
    val snapshot = DashboardSnapshot(
        analytics = dashboardAnalyticsFromJson(root.optJSONObject("analytics") ?: JSONObject()),
        playlists = root.optJSONArray("playlists").objects().map(::dashboardPlaylistFromJson),
        savedEpisodes = root.optJSONArray("saved_episodes").objects()
            .map(::dashboardEpisodeFromJson),
        refreshedAtEpochMs = root.optLong("refreshed_at", 0),
    )
    root.optJSONArray("saved_ids")?.let { ids -> snapshot.copy(savedEpisodeIds = (0 until ids.length()).mapTo(mutableSetOf(), ids::getInt)) }
        ?: snapshot
}.getOrNull()

private fun DashboardAnalytics.toJson(): JSONObject = JSONObject().apply {
    put("weekly_listen_seconds", weeklyListenSeconds)
    put("weekly_completed", weeklyCompletedEpisodes)
    put("recent_days", JSONArray().apply { recentDays.forEach { put(it.toJson()) } })
    put("week_podcast", weekPodcastName)
    put("week_podcast_seconds", weekPodcastSeconds)
    weekPodcastId?.let { put("week_podcast_id", it) }
    put("week_podcast_artwork", weekPodcastArtworkUrl)
    put("from_journal", fromJournal)
}

private fun DashboardDay.toJson(): JSONObject = JSONObject()
    .put("label", label)
    .put("seconds", listenSeconds)

private fun DashboardPlaylist.toJson(): JSONObject = JSONObject().apply {
    put("id", playlistId)
    put("name", name)
    put("description", description)
    put("icon", iconName)
    episodeCount?.let { put("count", it) }
    put("unplayed", includeUnplayed)
    put("partial", includePartiallyPlayed)
    put("played", includePlayed)
    timeFilterHours?.let { put("hours", it) }
    minDurationSeconds?.let { put("min_duration", it) }
    maxDurationSeconds?.let { put("max_duration", it) }
}

private fun DashboardEpisode.toJson(): JSONObject = JSONObject().apply {
    put("id", episodeId)
    podcastId?.let { put("podcast_id", it) }
    put("title", title)
    put("podcast", podcastName)
    put("artwork", artworkUrl)
    put("media", mediaUrl)
    put("duration", durationSeconds)
    put("listened", listenedSeconds)
    put("completed", completed)
    put("downloaded", downloadedOnServer)
    put("published", publishedAt)
}

private fun dashboardAnalyticsFromJson(value: JSONObject) = DashboardAnalytics(
    weeklyListenSeconds = value.optLong("weekly_listen_seconds", 0),
    weeklyCompletedEpisodes = value.optInt("weekly_completed", 0),
    recentDays = value.optJSONArray("recent_days").objects().map { item ->
        DashboardDay(item.optText("label"), item.optLong("seconds"))
    },
    weekPodcastName = value.optText("week_podcast"),
    weekPodcastSeconds = value.optLong("week_podcast_seconds"),
    weekPodcastId = value.optNullableInt("week_podcast_id"),
    weekPodcastArtworkUrl = value.optText("week_podcast_artwork"),
    fromJournal = value.optBoolean("from_journal"),
)

private fun dashboardPlaylistFromJson(value: JSONObject) = DashboardPlaylist(
    playlistId = value.optInt("id"),
    name = value.optText("name"),
    description = value.optText("description").boundedDescription(),
    iconName = value.optText("icon"),
    episodeCount = value.optNullableInt("count"),
    includeUnplayed = value.optBoolean("unplayed"),
    includePartiallyPlayed = value.optBoolean("partial"),
    includePlayed = value.optBoolean("played"),
    timeFilterHours = value.optNullableInt("hours"),
    minDurationSeconds = value.optNullableInt("min_duration"),
    maxDurationSeconds = value.optNullableInt("max_duration"),
)

private fun dashboardEpisodeFromJson(value: JSONObject) = DashboardEpisode(
    episodeId = value.optInt("id"),
    podcastId = value.optNullableInt("podcast_id"),
    title = value.optText("title"),
    podcastName = value.optText("podcast"),
    artworkUrl = value.optText("artwork"),
    mediaUrl = value.optText("media"),
    durationSeconds = value.optInt("duration"),
    listenedSeconds = value.optInt("listened"),
    completed = value.optBoolean("completed"),
    downloadedOnServer = value.optBoolean("downloaded"),
    publishedAt = value.optText("published"),
)

private fun bodyObject(body: String, unwrapData: Boolean = true): JSONObject {
    val root = JSONTokener(body).nextValue()
    if (root !is JSONObject) throw QueueLoadException(QueueLoadError.INVALID_RESPONSE)
    if (!unwrapData) return root
    return root.optJSONObject("data") ?: root
}

private fun bodyArray(body: String, vararg keys: String): JSONArray {
    return when (val root = JSONTokener(body).nextValue()) {
        is JSONArray -> root
        is JSONObject -> keys.firstNotNullOfOrNull(root::optJSONArray)
            ?: throw QueueLoadException(QueueLoadError.INVALID_RESPONSE)
        else -> throw QueueLoadException(QueueLoadError.INVALID_RESPONSE)
    }
}

private fun JSONObject.optArray(vararg names: String): JSONArray? =
    names.firstNotNullOfOrNull(::optJSONArray)

private fun JSONObject.optObject(vararg names: String): JSONObject? =
    names.firstNotNullOfOrNull(::optJSONObject)

private fun JSONObject.optStringAny(vararg names: String): String = names.firstNotNullOfOrNull {
    name -> if (has(name) && !isNull(name)) optString(name).takeIf(String::isNotBlank) else null
}.orEmpty()

private fun JSONObject.optIntAny(vararg names: String, fallback: Int): Int =
    names.firstNotNullOfOrNull { name ->
        if (has(name) && !isNull(name)) optInt(name) else null
    } ?: fallback

private fun JSONObject.optLongAny(vararg names: String, fallback: Long): Long =
    names.firstNotNullOfOrNull { name ->
        if (has(name) && !isNull(name)) optLong(name) else null
    } ?: fallback

private fun JSONObject.optNullableInt(vararg names: String): Int? =
    names.firstNotNullOfOrNull { name ->
        if (has(name) && !isNull(name)) optInt(name) else null
    }

private fun JSONArray?.objects(): List<JSONObject> {
    if (this == null) return emptyList()
    return buildList(length()) {
        for (index in 0 until length()) optJSONObject(index)?.let(::add)
    }
}
