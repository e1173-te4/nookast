package ru.e1173.nookast.core.sync

import ru.e1173.nookast.data.local.boundedDescription
import java.io.IOException
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import ru.e1173.nookast.auth.AuthSession
import ru.e1173.nookast.auth.ServerAddress
import ru.e1173.nookast.core.network.HttpClients
import ru.e1173.nookast.core.network.optText
import ru.e1173.nookast.data.remote.toListEntry
import ru.e1173.nookast.player.PodcastSkip
import ru.e1173.nookast.player.PodcastSkipApi
import ru.e1173.nookast.player.QueueAddPosition
import ru.e1173.nookast.player.QueueAddPositionApi

/** Error taxonomy of docs/SYNC.md §8. */
enum class SyncFailure {
    /** 401/403: stop, ask for a new sign-in, keep data. */
    AUTH,

    /** 500 "no rows returned": a revoked key on endpoints that ignore the key check (S-21). */
    AUTH_SUSPECT,

    /** HTML or a redirect while the network is not validated: captive portal (S54). */
    NETWORK_LOGIN,
    TRANSIENT,
    PERMANENT,
    PROTOCOL,

    /** The app or its database failed, not the network or the server; only in [SyncStatus], never in a report. */
    INTERNAL,
}

class SyncCallException(
    val failure: SyncFailure,
    val httpCode: Int? = null,
    /** Short, sanitized server text for the log; never contains the API key or query strings. */
    val excerpt: String? = null,
    val retryAfterSeconds: Long? = null,
    cause: Throwable? = null,
) : Exception("$failure${httpCode?.let { " HTTP $it" } ?: ""}", cause)

/** Progress of one episode as the server reports it. */
data class ServerEpisode(
    val episodeId: Int,
    val listenSeconds: Long,
    val completed: Boolean,
    val durationSeconds: Long?,
    val queued: Boolean,
    /**
     * The id the server answered for. PinePods 0.9.1+ merged duplicate episodes and points requests
     * carrying the old id at the merged one (EpisodeIDAliases), so this differs from [episodeId] then.
     */
    val currentId: Int = episodeId,
    /** `podcastid` of the answer, when the server sent one. */
    val podcastId: Int? = null,
)

/** A queue row before canonicalisation (§6.2). */
data class ServerQueueRow(
    val episodeId: Int,
    val position: Int,
    val queueDate: String,
    val listenSeconds: Long?,
    val completed: Boolean,
    /** Display data for the queue cache; null in tests that only care about order. */
    val metadata: QueueEpisodeMetadata? = null,
)

data class QueueEpisodeMetadata(
    val title: String,
    val podcastName: String,
    val artworkUrl: String,
    val mediaUrl: String,
    val durationSeconds: Int,
    val description: String,
    val publishedAt: String,
    val downloaded: Boolean,
)

data class ServerLabel(val id: Int, val name: String, val color: String)

data class LabelledEpisode(val labelId: Int, val episodeId: Int)

/**
 * The PinePods calls the synchronization engine makes, with the classification of every answer.
 * Semantics: docs/API.md (verified against PinePods 0.9.0). Blocking; call on an IO dispatcher.
 */
class PinePodsSyncApi(
    private val client: OkHttpClient = HttpClients.pinePods,
    /** Whether the current network passed Android's validation; false suggests a captive portal. */
    private val networkValidated: () -> Boolean = { true },
) : PodcastSkipApi, QueueAddPositionApi {
    fun recordListen(session: AuthSession, episodeId: Int, seconds: Long) {
        require(episodeId > 0) { "RSS-only playback IDs are never sent to the server" }
        post(session, "record_listen_duration", episodeBody(session, episodeId).put("listen_duration", seconds), "detail")
    }

    /** What the server holds after a [reportProgress]. */
    data class ProgressAnswer(
        /** Whether the reported place became the stored one: an older observation does not. */
        val applied: Boolean,
        val position: Long,
        val completed: Boolean,
        /** When the stored place was observed, by the server's clock (unix seconds). */
        val updatedAt: Long?,
    )

    /**
     * `POST /progress` (PinePods 0.9.3): the episode was at [seconds] [ageMs] ago, or is there now when
     * that is null. The newest observation wins. The server compares `at` only with `sent_at`, so the
     * device's date does not matter. It adds [listened] on every delivery, also when the place loses:
     * such a request is never repeated by the HTTP client. Null when the server has no such endpoint.
     */
    fun reportProgress(session: AuthSession, episodeId: Int, seconds: Long, ageMs: Long?, listened: Long): ProgressAnswer? {
        require(episodeId > 0) { "RSS-only playback IDs are never sent to the server" }
        val update = JSONObject().put("episode_id", episodeId).put("is_youtube", false).put("position", seconds).put("listened", listened)
        val body = JSONObject().put("client", "android").put("updates", JSONArray().put(update))
        if (ageMs != null) {
            val now = System.currentTimeMillis()
            body.put("sent_at", now)
            update.put("at", (now - ageMs).coerceAtLeast(0))
        }
        val json = try {
            call(session, request(session, "progress").post(body.toJsonBody().let { if (listened > 0) OneShot(it) else it }))
        } catch (error: SyncCallException) {
            if (error.httpCode == 404) return null
            throw error
        }
        val result = json.optJSONArray("results")?.optJSONObject(0) ?: throw protocol("no progress result")
        if (!result.optBoolean("found")) throw SyncCallException(SyncFailure.PERMANENT, 404, SyncEngine.EPISODE_DELETED)
        return ProgressAnswer(
            applied = result.optBoolean("applied"),
            position = result.optLong("position"),
            completed = result.optBoolean("completed"),
            updatedAt = result.optLong("updated_at", -1).takeIf { it >= 0 },
        )
    }

    /** A body OkHttp may not send again by itself after a broken connection or a 503. */
    private class OneShot(private val body: RequestBody) : RequestBody() {
        override fun contentType() = body.contentType()
        override fun contentLength() = body.contentLength()
        override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
        override fun isOneShot() = true
    }

    /** Puts the episode at [seconds] as of now; an older server without the endpoint is left as it is. */
    fun setPosition(session: AuthSession, episodeId: Int, seconds: Long) {
        reportProgress(session, episodeId, seconds, ageMs = null, listened = 0)
    }

    fun markCompleted(session: AuthSession, episodeId: Int) =
        post(session, "mark_episode_completed", episodeBody(session, episodeId), "detail")

    fun markUncompleted(session: AuthSession, episodeId: Int) =
        post(session, "mark_episode_uncompleted", episodeBody(session, episodeId), "detail")

    /** Control read (I5). Null when the server answers 404 (deleted or not the user's episode). */
    fun episode(session: AuthSession, episodeId: Int): ServerEpisode? {
        val body = episodeBody(session, episodeId).put("person_episode", false)
        val json = try {
            call(session, request(session, "get_episode_metadata").post(body.toJsonBody()))
        } catch (error: SyncCallException) {
            if (error.httpCode == 404) return null
            throw error
        }
        val episode = json.optJSONObject("episode") ?: throw protocol("no episode object")
        return ServerEpisode(
            episodeId = episodeId,
            listenSeconds = episode.optLongOrNull("listenduration") ?: 0,
            completed = episode.optBoolean("completed"),
            durationSeconds = episode.optLongOrNull("episodeduration"),
            queued = episode.optBoolean("is_queued"),
            currentId = episode.optInt("episodeid", 0).takeIf { it > 0 } ?: episodeId,
            podcastId = episode.optInt("podcastid", 0).takeIf { it > 0 },
        )
    }

    /** The server's listening history, newest first ([ServerNowPlaying]). */
    fun listened(session: AuthSession): List<ListenedRow> {
        val url = endpoint(session, "user_history/${session.userId}")
        val body = client.newCall(authorized(session, url).get().build()).execute().use { response ->
            if (!response.isSuccessful) throw SyncCallException(SyncFailure.TRANSIENT, httpCode = response.code, excerpt = "history ${response.code}")
            response.body.string()
        }
        return ServerNowPlaying.parse(body)
    }

    fun queue(session: AuthSession): List<ServerQueueRow> {
        val url = endpoint(session, "get_queued_episodes").newBuilder()
            .addQueryParameter("user_id", session.userId.toString())
            .build()
        val json = call(session, authorized(session, url).get())
        val data = json.optJSONArray("data") ?: throw protocol("no data array")
        return (0 until data.length()).mapNotNull { index ->
            val item = data.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optInt("episodeid", 0).takeIf { it > 0 } ?: return@mapNotNull null
            ServerQueueRow(
                episodeId = id,
                position = item.optInt("queueposition", Int.MAX_VALUE),
                queueDate = item.optText("queuedate"),
                listenSeconds = item.optLongOrNull("listenduration"),
                completed = item.optBoolean("completed"),
                metadata = QueueEpisodeMetadata(
                    title = item.optText("episodetitle"),
                    podcastName = item.optText("podcastname"),
                    artworkUrl = item.optText("episodeartwork"),
                    mediaUrl = item.optText("episodeurl"),
                    durationSeconds = item.optInt("episodeduration", 0).coerceAtLeast(0),
                    description = item.optText("episodedescription").boundedDescription(),
                    publishedAt = item.optText("episodepubdate"),
                    downloaded = item.optBoolean("downloaded"),
                ),
            )
        }
    }

    fun queuePod(session: AuthSession, episodeId: Int) =
        post(session, "queue_pod", episodeBody(session, episodeId), "data")

    fun removeQueued(session: AuthSession, episodeId: Int) =
        post(session, "remove_queued_pod", episodeBody(session, episodeId), "data")

    /**
     * Always the complete desired list: partial lists duplicate positions on the server. The server
     * only renumbers rows that exist (0.9.2 `reorder_queue` is UPDATE-only), so an episode that left
     * the queue meanwhile (finished: 0.9.1+ removes it) is never put back by this call. `episodes`
     * is the type-aware form of 0.9.1+; `episode_ids` stays for 0.9.0, which ignores the other.
     */
    fun reorder(session: AuthSession, episodeIds: List<Int>) {
        require(episodeIds.all { it > 0 } && episodeIds.distinct().size == episodeIds.size)
        val url = endpoint(session, "reorder_queue").newBuilder()
            .addQueryParameter("user_id", session.userId.toString())
            .build()
        val episodes = JSONArray(episodeIds.map { JSONObject().put("episode_id", it).put("is_youtube", false) })
        val body = JSONObject().put("episodes", episodes).put("episode_ids", JSONArray(episodeIds))
        val json = call(session, authorized(session, url).post(body.toJsonBody()))
        acknowledge(json, "message")
    }

    fun saveEpisode(session: AuthSession, episodeId: Int) =
        post(session, "save_episode", episodeBody(session, episodeId), "detail")

    fun removeSavedEpisode(session: AuthSession, episodeId: Int) =
        post(session, "remove_saved_episode", episodeBody(session, episodeId), "detail")

    // --- Labels and the inbox (PinePods 0.9.3, docs/API.md) ---

    fun labels(session: AuthSession): List<ServerLabel> =
        rows(callForArray(session, request(session, "labels").get())) { row ->
            ServerLabel(row.optInt("label_id", 0), row.optText("name"), row.optText("color"))
        }.filter { it.id > 0 }

    /** The new label's id; HTTP 409 when the user already has one with this name in any case. */
    fun createLabel(session: AuthSession, name: String, color: String): Int {
        val json = call(session, request(session, "labels").post(JSONObject().put("name", name).put("color", color).toJsonBody()))
        return json.optInt("label_id", 0).takeIf { it > 0 } ?: throw protocol("no label_id")
    }

    /** Sends the color too: the server takes a missing one for blue. HTTP 409 when the name is taken. */
    fun renameLabel(session: AuthSession, label: ServerLabel, name: String) = post(
        session,
        "labels/${label.id}",
        JSONObject().put("name", name).put("color", label.color.ifBlank { HIDDEN_LABEL_COLOR }),
        "label_id",
        method = "PUT",
    )

    /** Every labelled podcast episode of the user, whatever the label. */
    fun labelledEpisodes(session: AuthSession): List<LabelledEpisode> =
        rows(callForArray(session, request(session, "labels/assignments").get())) { row ->
            LabelledEpisode(row.optInt("label_id", 0), row.optInt("episode_id", 0)).takeUnless { row.optBoolean("is_youtube") }
        }.filterNotNull().filter { it.labelId > 0 && it.episodeId > 0 }

    fun setLabelled(session: AuthSession, labelId: Int, episodeIds: List<Int>, assigned: Boolean) =
        post(session, "labels/$labelId/episodes", episodesBody(episodeIds).put("assigned", assigned), "changed")

    private fun episodesBody(episodeIds: List<Int>) = JSONObject()
        .put("episodes", JSONArray(episodeIds.map { JSONObject().put("episode_id", it).put("is_youtube", false) }))

    private fun <T> rows(array: JSONArray, read: (JSONObject) -> T): List<T> =
        (0 until array.length()).map { read(array.optJSONObject(it) ?: throw protocol("not an object in the list")) }

    /**
     * The whole inbox of PinePods 0.9.3, page by page: all or nothing, so a lost page never shortens the
     * list. Pages are cut by offset, and an episode that leaves in between would hide another one, so a
     * changed total starts over. YouTube videos are left out: their ids are not episode ids.
     */
    fun inbox(session: AuthSession): List<InboxEpisode> {
        repeat(INBOX_ATTEMPTS - 1) { inboxPages(session, settled = true)?.let { return it } }
        return requireNotNull(inboxPages(session, settled = false))
    }

    private fun inboxPages(session: AuthSession, settled: Boolean): List<InboxEpisode>? {
        val result = LinkedHashMap<Int, InboxEpisode>()
        var offset = 0
        var expected: Int? = null
        while (true) {
            val url = endpoint(session, "inbox").newBuilder()
                .addQueryParameter("limit", INBOX_PAGE.toString())
                .addQueryParameter("offset", offset.toString())
                .build()
            val json = call(session, authorized(session, url).get())
            val rows = json.optJSONArray("episodes") ?: throw protocol("no episodes array")
            if (!json.has("total")) throw protocol("no total")
            val total = json.optInt("total")
            if (settled && expected != null && total != expected) return null
            expected = total
            for (index in 0 until rows.length()) {
                val item = rows.optJSONObject(index) ?: continue
                val podcastId = item.optInt("podcastid", 0)
                val entry = item.takeUnless { it.optBoolean("is_youtube") }?.toListEntry() ?: continue
                result.putIfAbsent(entry.episodeId, InboxEpisode(podcastId, entry))
            }
            offset += rows.length()
            if (rows.length() == 0 || offset >= total) return result.values.toList()
        }
    }

    fun dismissFromInbox(session: AuthSession, episodeIds: List<Int>) = post(session, "inbox/dismiss", episodesBody(episodeIds), "changed")

    fun restoreToInbox(session: AuthSession, episodeIds: List<Int>) = post(session, "inbox/restore", episodesBody(episodeIds), "changed")

    /** Whether new episodes of the podcast come to the inbox. */
    fun podcastInbox(session: AuthSession, podcastId: Int): Boolean =
        inboxFlag(call(session, request(session, "podcast/$podcastId/inbox").get()))

    fun setPodcastInbox(session: AuthSession, podcastId: Int, shown: Boolean) {
        val body = JSONObject().put("inbox", shown)
        inboxFlag(call(session, request(session, "podcast/$podcastId/inbox").put(body.toJsonBody())))
    }

    private fun inboxFlag(json: JSONObject): Boolean {
        if (!json.has("inbox")) throw protocol("no inbox flag")
        return json.optBoolean("inbox")
    }

    fun removePodcast(session: AuthSession, podcastId: Int) = post(
        session,
        "remove_podcast_id",
        JSONObject().put("user_id", session.userId).put("podcast_id", podcastId).put("is_youtube", false),
        "success",
    )

    /** The podcast's skips: `get_play_episode_details`, never `get_podcast_details`, which carries the feed's password. */
    override fun podcastSkip(session: AuthSession, podcastId: Int): PodcastSkip {
        val json = call(session, request(session, "get_play_episode_details").post(JSONObject().put("user_id", session.userId).put("podcast_id", podcastId).toJsonBody()))
        if (!json.has("start_skip") || !json.has("end_skip")) throw protocol("no skips")
        return PodcastSkip(json.optInt("start_skip", 0), json.optInt("end_skip", 0)).normalized()
    }

    override fun setPodcastSkip(session: AuthSession, podcastId: Int, skip: PodcastSkip) = post(
        session,
        "adjust_skip_times",
        JSONObject().put("podcast_id", podcastId).put("user_id", session.userId).put("start_skip", skip.startSeconds).put("end_skip", skip.endSeconds),
        "detail",
    )

    override fun queueAddPosition(session: AuthSession): QueueAddPosition {
        val json = call(session, authorized(session, endpoint(session, "get_queue_add_position/${session.userId}")).get())
        return QueueAddPosition.fromWire(json.optText("position")) ?: throw protocol("no queue position")
    }

    override fun setQueueAddPosition(session: AuthSession, position: QueueAddPosition) = post(
        session,
        "update_queue_add_position",
        JSONObject().put("user_id", session.userId).put("position", position.wire),
        "position",
        method = "PUT",
    )

    fun autoCompleteSeconds(session: AuthSession): Int {
        val json = call(session, authorized(session, endpoint(session, "get_auto_complete_seconds/${session.userId}")).get())
        if (!json.has("auto_complete_seconds")) throw protocol("no auto_complete_seconds")
        return json.optInt("auto_complete_seconds", 0)
    }

    /** Server version, or null when the answer is not the expected JSON (used by PROTOCOL, §8). */
    fun version(session: AuthSession): String? = runCatching {
        call(session, request(session, "get_pinepods_version").get())
            .optText("data").takeIf(String::isNotBlank)
    }.getOrNull()

    /**
     * The real length of an episode whose feed gave none or 0 (PinePods 0.9.1+ corrects it from what
     * clients decode): progress percentages and statistics then add up. Best effort.
     */
    fun reportDuration(session: AuthSession, episodeId: Int, seconds: Int) {
        val body = JSONObject().put("episode_id", episodeId).put("new_duration", seconds).put("is_youtube", false)
        call(session, request(session, "update_episode_duration").post(body.toJsonBody()))
    }

    // --- HTTP ---

    private fun post(session: AuthSession, path: String, body: JSONObject, ackField: String, method: String = "POST") {
        acknowledge(call(session, request(session, path).method(method, body.toJsonBody())), ackField)
    }

    private fun acknowledge(json: JSONObject, field: String) {
        if (!json.has(field) || json.isNull(field)) throw protocol("missing $field")
        if (field == "success" && !json.optBoolean(field)) throw protocol("success=false")
    }

    private fun episodeBody(session: AuthSession, episodeId: Int) = JSONObject()
        .put("episode_id", episodeId)
        .put("user_id", session.userId)
        .put("is_youtube", false)

    private fun endpoint(session: AuthSession, path: String): HttpUrl {
        val base = ServerAddress.normalize(session.serverUrl).getOrElse {
            throw SyncCallException(SyncFailure.PERMANENT, excerpt = "invalid server address", cause = it)
        }
        return requireNotNull(base.resolve("/api/data/$path"))
    }

    private fun request(session: AuthSession, path: String) = authorized(session, endpoint(session, path))

    private fun authorized(session: AuthSession, url: HttpUrl) = Request.Builder()
        .url(url)
        .header(HttpClients.API_KEY_HEADER, session.apiKey)
        .header("Accept", "application/json")

    private fun call(session: AuthSession, builder: Request.Builder): JSONObject =
        execute(builder) { text -> runCatching { JSONObject(text) }.getOrNull() }

    private fun callForArray(session: AuthSession, builder: Request.Builder): JSONArray =
        execute(builder) { text -> runCatching { JSONArray(text) }.getOrNull() }

    private fun <T : Any> execute(builder: Request.Builder, parse: (String) -> T?): T {
        val response = try {
            client.newCall(builder.build()).execute()
        } catch (error: IOException) {
            throw SyncCallException(SyncFailure.TRANSIENT, excerpt = error.javaClass.simpleName, cause = error)
        }
        return response.use { classify(it, parse) }
    }

    private fun <T : Any> classify(response: Response, parse: (String) -> T?): T {
        val code = response.code
        val contentType = response.header("Content-Type").orEmpty()
        val text = runCatching { response.body.string() }.getOrElse {
            throw SyncCallException(SyncFailure.TRANSIENT, code, "body read failed", cause = it)
        }
        val json = runCatching { JSONObject(text) }.getOrNull()
        val message = json?.optText("message").orEmpty()
        val excerpt = sanitize(message.ifBlank { text })
        when {
            code in 200..299 -> {
                parse(text)?.let { return it }
                val looksLikePortal = contentType.contains("html", ignoreCase = true) ||
                    text.trimStart().startsWith("<")
                throw SyncCallException(
                    if (looksLikePortal && !networkValidated()) SyncFailure.NETWORK_LOGIN else SyncFailure.PROTOCOL,
                    code,
                    excerpt,
                )
            }
            code in 300..399 -> throw SyncCallException(
                if (!networkValidated()) SyncFailure.NETWORK_LOGIN else SyncFailure.PROTOCOL,
                code,
                excerpt,
            )
            code == 401 || code == 403 -> throw SyncCallException(SyncFailure.AUTH, code, excerpt)
            code == 404 -> throw SyncCallException(SyncFailure.PERMANENT, code, excerpt)
            code == 400 && message.contains("Invalid podcast ID") ->
                throw SyncCallException(SyncFailure.PERMANENT, code, excerpt)
            code == 400 || code == 415 || code == 422 -> throw SyncCallException(SyncFailure.PROTOCOL, code, excerpt)
            code == 500 && message.contains("no rows returned", ignoreCase = true) ->
                throw SyncCallException(SyncFailure.AUTH_SUSPECT, code, excerpt)
            code == 500 && message.contains("foreign key", ignoreCase = true) ->
                throw SyncCallException(SyncFailure.PERMANENT, code, excerpt)
            else -> throw SyncCallException(
                SyncFailure.TRANSIENT,
                code,
                excerpt,
                retryAfterSeconds = response.header("Retry-After")?.trim()?.toLongOrNull(),
            )
        }
    }

    private fun protocol(detail: String) = SyncCallException(SyncFailure.PROTOCOL, excerpt = detail)

    private fun JSONObject.toJsonBody() = toString().toRequestBody(JSON)

    private fun JSONObject.optLongOrNull(name: String): Long? =
        if (!has(name) || isNull(name)) null else optDouble(name).takeUnless(Double::isNaN)?.toLong()

    private companion object {
        /** The server's largest page. */
        const val INBOX_PAGE = 200
        const val INBOX_ATTEMPTS = 3

        val JSON = "application/json; charset=utf-8".toMediaType()

        /** Keeps a short excerpt for the sync log without keys or query strings. */
        fun sanitize(text: String): String = text
            .replace(Regex("(?i)(api[_-]?key[=: \"]+)[^&\\s\"]+"), "$1<redacted>")
            .replace(Regex("\\?[^\\s\"]*"), "?…")
            .take(160)
    }
}
