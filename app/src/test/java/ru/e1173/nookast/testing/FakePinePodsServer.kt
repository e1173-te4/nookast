package ru.e1173.nookast.testing

import java.io.Closeable
import kotlin.math.floor
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import ru.e1173.nookast.auth.AuthSession

/**
 * In-process PinePods 0.9.0 for synchronization tests (EXECUTION_PLAN 3.4).
 *
 * Every behaviour here is taken from docs/API.md, which was verified against the server source
 * (tag 0.9.0, commit 5dec6cf) and by writes on the test account. Deliberately reproduced quirks:
 * max-only progress, immediate auto-complete inside `auto_complete_seconds`, invisible queue
 * orphans for deleted episodes, reorder numbering by array index, unstable order on equal
 * positions, 500 "no rows returned" for a revoked key on two endpoints, and per-endpoint answers
 * for deleted episodes.
 *
 * Faults are injected per path with [failNext]. The state is guarded by the instance monitor;
 * tests read it through [snapshot] helpers.
 */
class FakePinePodsServer : Closeable {
    private val server = MockWebServer()
    private val lock = Any()

    private val episodes = linkedMapOf<Int, Episode>()
    private val queue = mutableListOf<QueueRow>()
    private val saved = mutableListOf<Int>()
    private val serverDownloads = linkedSetOf<Int>()

    // Inbox of 0.9.3: what the user took out, podcasts kept out, episodes older than its window,
    // and YouTube videos, whose ids are a separate id space.
    private val inboxDismissed = linkedSetOf<Int>()
    private val inboxOffPodcasts = mutableSetOf<Int>()
    private val inboxTooOld = mutableSetOf<Int>()
    private val inboxVideos = mutableListOf<Int>()
    private val labels = mutableListOf<Label>()
    private val labelled = linkedSetOf<Assignment>()
    private var nextLabelId = 7
    private val keys = mutableMapOf<String, Int>()
    private val revokedKeys = mutableSetOf<String>()
    private val faults = mutableMapOf<String, ArrayDeque<Fault>>()
    private val calls = mutableListOf<Call>()
    private var nextQueueId = 1
    private var queueClock = 0L

    var autoCompleteSeconds: Int = 0
    var version: String = "0.9.0"

    /** `QueueAddPosition` of 0.9.3 (aea1609, handlers/auth.rs, database/user_settings.rs): «bottom» until somebody chose. */
    var queueAddPosition: String = "bottom"

    /**
     * PinePods 0.9.1+ queue (tag 0.9.2, caed396, rust-api/src/database.rs queue_episode,
     * mark_episode_completed): an added episode goes under [nowPlayingElsewhere] or to the top,
     * a completed episode leaves the queue, and `reorder_queue` prefers the type-aware `episodes`.
     */
    var queue091: Boolean = false

    /** The active session anchor of another device (Redis now-playing in 0.9.1+), or null. */
    var nowPlayingElsewhere: Int? = null

    /** Merged-away id to the episode it became (EpisodeIDAliases, 0.9.1+). */
    private val aliases = mutableMapOf<Int, Int>()

    /** Simulates Postgres returning equal positions in a different order on each read. */
    var unstableTieOrder: Boolean = false

    /**
     * PinePods 0.9.3 progress (aea1609, rust-api/src/handlers/progress.rs, database/progress.rs):
     * `record_listen_duration` remembers each key's last report of an episode before the write,
     * skips a report equal to it and takes a lower position when the stored one is that report;
     * `POST /progress` exists and its newest observation wins.
     */
    private val progress093: Boolean get() = version >= "0.9.3"

    /** Labels and the inbox exist from 0.9.3 (aea1609, handlers/inbox.rs, database/inbox.rs). */
    private val labels093: Boolean get() = version >= "0.9.3"

    /**
     * MySQL compares label names by the collation of its database, which takes «е» and «ё» for one letter
     * (`LOWER(Name) = LOWER(?)`, database/inbox.rs:559 at aea1609); PostgreSQL only ignores the case.
     */
    var accentBlindLabels: Boolean = false

    private fun sameLabelName(a: String, b: String): Boolean {
        fun key(name: String) = if (accentBlindLabels) name.replace('ё', 'е').replace('Ё', 'Е') else name
        return key(a).equals(key(b), ignoreCase = true)
    }

    /** Runs once right before the next label is created: another client wins the race. */
    var beforeNextLabel: (() -> Unit)? = null

    /** Last report per key and episode: `REPORTS` in handlers/progress.rs, lost with the process. */
    private val lastReports = mutableMapOf<Pair<String, Int>, Int>()

    /** Time passed in the scenario. Every [SyncDevice] lives in the same time, whatever its date says. */
    @Volatile
    var timeMs: Long = 0

    /** The database clock; a write is never newer than it. */
    private val nowMs: Long get() = 1_000_000_000L + timeMs

    /** Runs once right before the next request to the path is handled: another client gets in between. */
    val beforeNext = java.util.concurrent.ConcurrentHashMap<String, () -> Unit>()

    /** This many position writes fail in the database, after the report was remembered. */
    var failProgressWrites: Int = 0

    /** No route to the server: every request drops before it arrives (CYCLE-1.2.8 §1.5). */
    @Volatile
    var offline: Boolean = false
    private var tieFlip = false

    data class Episode(
        val id: Int,
        val podcastId: Int,
        val durationSeconds: Int?,
        var listenSeconds: Int? = null,
        var completed: Boolean = false,
        val title: String = "Episode $id",
        /** `ListenDate`, in milliseconds: when the stored position was observed. */
        var listenDate: Long? = null,
        /** `ListenedSeconds`: time credited by `/progress`. */
        var creditedSeconds: Int = 0,
    )

    /** Runs once right before the next label is put on or taken off. */
    var beforeNextAssignment: (() -> Unit)? = null

    /** The same for a rename of a label and for the read of all marks. */
    var beforeNextRename: (() -> Unit)? = null
    var beforeNextAssignmentsRead: (() -> Unit)? = null

    data class Label(val id: Int, val owner: Int, var name: String, var color: String = "gray")

    data class Assignment(val labelId: Int, val episodeId: Int, val youtube: Boolean = false)

    data class QueueRow(val queueId: Int, val episodeId: Int, var position: Int, val queueDate: Long)

    /** One HTTP call as the server saw it, for asserting what a client sent. */
    data class Call(val path: String, val body: JSONObject?, val committed: Boolean)

    sealed interface Fault {
        /** The request never reaches the database; the client sees a dropped connection. */
        data object LoseRequest : Fault

        /** The database commits, then the connection drops before the response (S07, S08). */
        data object LoseResponse : Fault

        /** A plain status with an optional body, without touching the state. */
        data class Status(
            val code: Int,
            val body: String = "",
            val contentType: String = "text/plain",
            val headers: Map<String, String> = emptyMap(),
        ) : Fault

        /** A captive portal or proxy page: HTTP 200 with HTML (S16, S54). */
        data object Html200 : Fault

        data class Delay(val millis: Long) : Fault
    }

    fun start(): FakePinePodsServer = apply {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = handle(request)
        }
        server.start()
    }

    override fun close() = server.close()

    val baseUrl: String get() = server.url("/").toString()

    fun session(userId: Int = USER_ID, apiKey: String = "key-$userId"): AuthSession {
        synchronized(lock) { keys[apiKey] = userId }
        return AuthSession(serverUrl = baseUrl, userId = userId, apiKey = apiKey)
    }

    fun revoke(apiKey: String) = synchronized(lock) {
        keys.remove(apiKey)
        revokedKeys += apiKey
    }

    fun addEpisode(id: Int, podcastId: Int = 1, durationSeconds: Int? = 3_600) = synchronized(lock) {
        episodes[id] = Episode(id, podcastId, durationSeconds)
    }

    fun deleteEpisode(id: Int) = synchronized(lock) { episodes.remove(id) }

    fun clearFaults() = synchronized(lock) { faults.clear() }

    fun failNext(path: String, vararg fault: Fault) = synchronized(lock) {
        faults.getOrPut(path) { ArrayDeque() }.addAll(fault)
    }

    // --- Server-side edits by "another client" (web UI or another device) ---

    /**
     * The 0.9.1 upgrade merge: [old] disappears into [into]; its queue row, progress and saved mark
     * move over, and requests carrying [old] are rewritten by the middleware
     * (rust-api/src/services/episode_aliases.rs follow_merged_episodes).
     */
    fun mergeEpisode(old: Int, into: Int) = synchronized(lock) {
        val gone = episodes.remove(old) ?: return@synchronized
        val target = episodes.getValue(into)
        if ((gone.listenSeconds ?: -1) > (target.listenSeconds ?: -1)) target.listenSeconds = gone.listenSeconds
        target.completed = target.completed || gone.completed
        val row = queue.firstOrNull { it.episodeId == old }
        if (row != null) {
            queue.remove(row)
            if (queue.none { it.episodeId == into }) queue += row.copy(episodeId = into)
        }
        if (saved.remove(old) && into !in saved) saved += into
        labelled.filter { it.episodeId == old && !it.youtube }.forEach { row ->
            labelled.remove(row)
            labelled += row.copy(episodeId = into)
        }
        aliases[old] = into
    }

    fun webLabel(name: String, owner: Int = USER_ID, color: String = "gray"): Int = synchronized(lock) {
        Label(nextLabelId++, owner, name, color).also { labels += it }.id
    }

    fun webAssign(labelId: Int, episodeId: Int, youtube: Boolean = false) = synchronized(lock) {
        labelled += Assignment(labelId, episodeId, youtube)
    }

    fun webUnassign(labelId: Int, episodeId: Int) = synchronized(lock) { labelled -= Assignment(labelId, episodeId) }

    fun webRenameLabel(labelId: Int, name: String) = synchronized(lock) { labels.first { it.id == labelId }.name = name }

    fun webRecolorLabel(labelId: Int, color: String) = synchronized(lock) { labels.first { it.id == labelId }.color = color }

    fun webDeleteLabel(labelId: Int) = synchronized(lock) {
        labels.removeAll { it.id == labelId }
        labelled.removeAll { it.labelId == labelId }
    }

    fun webQueue(episodeId: Int) = synchronized(lock) { queuePod(episodeId) }

    fun webReorder(ids: List<Int>) = synchronized(lock) { reorder(ids) }

    fun webSetProgress(episodeId: Int, seconds: Int) = synchronized(lock) {
        recordListen(episodeId, seconds.toDouble())
    }

    /** The next `/progress` that loses is answered, and the one after it fails. */
    @Volatile
    var failSecondProgress: Boolean = false

    /** Another 0.9.3 client reports a place it sees right now. */
    fun webSetNewest(episodeId: Int, seconds: Int) = synchronized(lock) { store(episodeId, seconds, nowMs) }

    fun webDismiss(episodeId: Int) = synchronized(lock) { inboxDismissed += episodeId }

    fun webRestore(episodeId: Int) = synchronized(lock) { inboxDismissed -= episodeId }

    /** Runs once while an inbox page is on its way: after the server read it, before the app has it. */
    var beforeInboxAnswer: (() -> Unit)? = null

    /** The same for a podcast's switch: after the server took it, before the app knows. */
    var beforePodcastInbox: (() -> Unit)? = null

    /** The podcast's "show in the inbox" switch in the web app. */
    fun webPodcastInbox(podcastId: Int, shown: Boolean) = synchronized(lock) {
        if (shown) inboxOffPodcasts -= podcastId else inboxOffPodcasts += podcastId
    }

    fun podcastInbox(podcastId: Int): Boolean = synchronized(lock) { podcastId !in inboxOffPodcasts }

    /** Published before the inbox window (`InboxDays`). */
    fun outsideInboxWindow(episodeId: Int) = synchronized(lock) { inboxTooOld += episodeId }

    /** A YouTube video in the inbox; its id may equal an episode's. */
    fun addInboxVideo(videoId: Int) = synchronized(lock) { inboxVideos += videoId }

    fun inboxIds(): List<Int> = synchronized(lock) { inbox().map { it.id } }

    fun webMarkCompleted(episodeId: Int) = synchronized(lock) { markCompleted(episodeId) }

    fun webMarkUncompleted(episodeId: Int) = synchronized(lock) { markUncompleted(episodeId) }

    /** Ticks only the nightly task: episodes with progress inside the auto-complete window. */
    fun runNightlyAutoComplete() = synchronized(lock) {
        if (autoCompleteSeconds <= 0) return@synchronized
        episodes.values.filter { episode ->
            val listen = episode.listenSeconds ?: 0
            val duration = episode.durationSeconds ?: return@filter false
            listen > 0 && duration - listen <= autoCompleteSeconds
        }.forEach { markCompleted(it.id) }
    }

    // --- Inspection ---

    fun queueIds(): List<Int> = synchronized(lock) { visibleQueue().map { it.episodeId } }

    fun rawQueue(): List<QueueRow> = synchronized(lock) { queue.map { it.copy() } }

    fun episode(id: Int): Episode? = synchronized(lock) { episodes[id]?.copy() }

    fun labels(owner: Int = USER_ID): List<Label> = synchronized(lock) { labels.filter { it.owner == owner }.map { it.copy() } }

    fun labelledIds(labelId: Int): List<Int> = synchronized(lock) {
        labelled.filter { it.labelId == labelId && !it.youtube }.map { it.episodeId }
    }

    fun dismissedIds(): Set<Int> = synchronized(lock) { inboxDismissed.toSet() }

    fun savedIds(): List<Int> = synchronized(lock) { saved.toList() }

    /** Episodes downloaded on the server (`DownloadedEpisodes`), e.g. by the user in the web UI. */
    fun serverDownload(episodeId: Int) = synchronized(lock) { serverDownloads += episodeId }

    fun serverDownloadIds(): Set<Int> = synchronized(lock) { serverDownloads.toSet() }

    fun calls(): List<Call> = synchronized(lock) { calls.toList() }

    fun callsTo(path: String): List<Call> = calls().filter { it.path == path }

    // --- HTTP ---

    private fun handle(request: RecordedRequest): MockResponse {
        val path = request.url.encodedPath
        if (offline) return dropped()
        beforeNext.remove(path)?.invoke()
        val fault = synchronized(lock) { faults[path]?.removeFirstOrNull() }
        when (fault) {
            Fault.LoseRequest -> {
                record(path, request, committed = false)
                return dropped()
            }
            is Fault.Status -> {
                record(path, request, committed = false)
                return MockResponse.Builder().code(fault.code)
                    .addHeader("Content-Type", fault.contentType)
                    .apply { fault.headers.forEach { (name, value) -> addHeader(name, value) } }
                    .body(fault.body)
                    .build()
            }
            Fault.Html200 -> {
                record(path, request, committed = false)
                return MockResponse.Builder().code(200)
                    .addHeader("Content-Type", "text/html")
                    .body("<html><body>Sign in to Wi-Fi</body></html>")
                    .build()
            }
            is Fault.Delay -> Thread.sleep(fault.millis)
            Fault.LoseResponse, null -> Unit
        }
        val response = synchronized(lock) { route(path, request) }
        record(path, request, committed = true)
        if (path == "/api/data/inbox") beforeInboxAnswer?.also { beforeInboxAnswer = null }?.invoke()
        if (PODCAST_INBOX.matches(path)) beforePodcastInbox?.also { beforePodcastInbox = null }?.invoke()
        return if (fault == Fault.LoseResponse) dropped() else response
    }

    private fun record(path: String, request: RecordedRequest, committed: Boolean) {
        val body = request.body?.utf8()?.takeIf { it.isNotBlank() }
            ?.let { runCatching { JSONObject(it) }.getOrNull() }
        synchronized(lock) { calls += Call(path, body, committed) }
    }

    private fun route(path: String, request: RecordedRequest): MockResponse {
        if (path == "/api/data/get_pinepods_version") return json(200, JSONObject().put("data", version))

        val apiKey = request.headers["Api-Key"] ?: return error(401, "Unauthorized", "Missing API key")
        val keyOwner = keys[apiKey]
        val revoked = apiKey in revokedKeys
        if (keyOwner == null && !revoked) return error(401, "Unauthorized", "Invalid API key")

        val body = request.body?.utf8().orEmpty()
        val json = if (request.method == "POST" || request.method == "PUT") {
            if (request.headers["Content-Type"]?.startsWith("application/json") != true) {
                return text(415, "Expected request with `Content-Type: application/json`")
            }
            try {
                JSONObject(body)
            } catch (_: JSONException) {
                return text(400, "Failed to parse the request body as JSON")
            }
        } else {
            null
        }
        json?.let(::followAliases)

        // record_listen_duration and mark_episode_uncompleted ignore the key check result and then
        // fail on fetch_one: a revoked key surfaces as 500, not 401 (docs/API.md §5).
        if (revoked) {
            return when (path) {
                "/api/data/record_listen_duration", "/api/data/mark_episode_uncompleted" ->
                    error(500, "Database error", "no rows returned by a query that expected to return at least one row")
                else -> error(401, "Unauthorized", "Invalid API key")
            }
        }
        val owner = keyOwner!!

        if (path.startsWith("/api/data/inbox") || PODCAST_INBOX.matches(path)) return inboxRoute(path, request, json)
        if (labels093) labelRoute(path, request.method == "GET", json, owner)?.let { return it }

        return when (path) {
            "/api/data/get_queued_episodes" -> {
                val userId = request.url.queryParameter("user_id")?.toIntOrNull()
                    ?: return text(400, "Failed to deserialize query string: missing field `user_id`")
                if (userId != owner) return error(403, "Forbidden", "You can only view your own queue")
                json(200, JSONObject().put("data", JSONArray(visibleQueue().map(::queueItemJson))))
            }

            "/api/data/get_auto_complete_seconds/$owner" ->
                json(200, JSONObject().put("auto_complete_seconds", autoCompleteSeconds))

            "/api/data/get_queue_add_position/$owner" -> {
                if (version < "0.9.3") return error(404, "Resource not found", "No route for $path")
                json(200, JSONObject().put("user_id", owner).put("position", queueAddPosition))
            }

            "/api/data/update_queue_add_position" -> {
                if (version < "0.9.3") return error(404, "Resource not found", "No route for $path")
                if (json!!.optInt("user_id") != owner) return forbidden()
                val position = json.optString("position")
                if (position != "top" && position != "bottom") return text(422, "position: unknown variant `$position`")
                queueAddPosition = position
                json(200, json)
            }

            "/api/data/get_episode_metadata" -> {
                val id = json!!.requireInt("episode_id") ?: return missingField("episode_id")
                if (json.optInt("user_id") != owner) return forbidden()
                val episode = episodes[id] ?: return error(404, "Resource not found", "Episode not found")
                json(200, JSONObject().put("episode", episodeJson(episode)))
            }

            "/api/data/record_listen_duration" -> {
                val id = json!!.requireInt("episode_id") ?: return missingField("episode_id")
                if (json.optInt("user_id") != owner) return forbidden()
                if (!json.has("listen_duration")) return missingField("listen_duration")
                if (id == 0) return detail("Listen duration for episode ID 0 is ignored.")
                if (episodes[id] == null) return if (progress093) error(404, "Resource not found", "Episode not found") else foreignKeyViolation()
                if (progress093) {
                    if (!recordUntimed(apiKey, id, floor(json.getDouble("listen_duration")).toInt())) {
                        return error(500, "Database error", "connection reset")
                    }
                } else {
                    recordListen(id, json.getDouble("listen_duration"))
                }
                detail("Listen duration recorded.")
            }

            "/api/data/progress" -> {
                if (!progress093) return error(404, "Resource not found", "No route for $path")
                val updates = json!!.optJSONArray("updates") ?: return missingField("updates")
                val sentAt = json.optLong("sent_at", -1).takeIf { it >= 0 }
                val results = JSONArray()
                if (failProgressWrites > 0) {
                    failProgressWrites -= 1
                    return error(500, "Database error", "connection reset")
                }
                for (index in 0 until updates.length()) {
                    val update = updates.getJSONObject(index)
                    val id = update.requireInt("episode_id") ?: return missingField("episode_id")
                    if (!update.has("position")) return missingField("position")
                    val at = update.optLong("at", -1).takeIf { it >= 0 }
                    val age = if (sentAt != null && at != null) ((sentAt - at) / 1_000).coerceAtLeast(0) else 0
                    val applied = episodes[id]?.let { episode ->
                        episode.creditedSeconds += update.optInt("listened", 0)
                        val observed = nowMs - age * 1_000
                        val newest = episode.listenSeconds == null || (episode.listenDate ?: 0) <= observed
                        if (newest) store(id, floor(update.getDouble("position")).toInt(), observed)
                        newest
                    }
                    results.put(
                        JSONObject().put("episode_id", id).put("is_youtube", false).put("found", applied != null)
                            .put("applied", applied == true).put("position", episodes[id]?.listenSeconds ?: 0)
                            .put("completed", episodes[id]?.completed == true)
                            .put("updated_at", episodes[id]?.listenDate?.let { it / 1_000 } ?: JSONObject.NULL),
                    )
                }
                if (failSecondProgress) {
                    failSecondProgress = false
                    failProgressWrites = 1
                }
                json(200, JSONObject().put("results", results))
            }

            "/api/data/mark_episode_completed" -> {
                val id = json!!.requireInt("episode_id") ?: return missingField("episode_id")
                if (json.optInt("user_id") != owner) return forbidden()
                markCompleted(id)
                detail("Episode marked as completed.")
            }

            "/api/data/mark_episode_uncompleted" -> {
                val id = json!!.requireInt("episode_id") ?: return missingField("episode_id")
                if (json.optInt("user_id") != owner) return forbidden()
                markUncompleted(id)
                detail("Episode marked as uncompleted.")
            }

            "/api/data/queue_pod" -> {
                val id = json!!.requireInt("episode_id") ?: return missingField("episode_id")
                if (!json.has("is_youtube")) return missingField("is_youtube")
                if (json.optInt("user_id") != owner) return forbidden()
                // 0.9.2 require_episode_owner (handlers/podcasts.rs:664 at caed396): 404 for an episode
                // outside the user's podcasts; 0.9.0 keeps an invisible orphan row instead.
                if (version >= "0.9.2" && episodes[id] == null) return error(404, "Resource not found", "Episode not found")
                queuePod(id)
                json(200, JSONObject().put("data", "Episode queued successfully"))
            }

            "/api/data/remove_queued_pod" -> {
                val id = json!!.requireInt("episode_id") ?: return missingField("episode_id")
                if (!json.has("is_youtube")) return missingField("is_youtube")
                if (json.optInt("user_id") != owner) return forbidden()
                removeQueued(id)
                json(200, JSONObject().put("data", "Successfully Removed Episode From Queue"))
            }

            "/api/data/download_episode_list" -> {
                if (request.url.queryParameter("user_id")?.toIntOrNull() != owner) return forbidden()
                val rows = serverDownloads.map { id -> JSONObject().put("episodeid", id) }
                json(200, JSONObject().put("downloaded_episodes", JSONArray(rows)))
            }

            "/api/data/delete_episode" -> {
                val id = json!!.requireInt("episode_id") ?: return missingField("episode_id")
                if (json.optInt("user_id") != owner) return forbidden()
                serverDownloads.remove(id)
                detail("Episode deleted")
            }

            "/api/data/clear_queue" -> {
                if (json!!.optInt("user_id") != owner) return forbidden()
                queue.clear()
                json(200, JSONObject().put("data", "Queue cleared successfully"))
            }

            "/api/data/reorder_queue" -> {
                val userId = request.url.queryParameter("user_id")?.toIntOrNull()
                    ?: return text(400, "Failed to deserialize query string: missing field `user_id`")
                if (userId != owner) return forbidden()
                val typed = json!!.optJSONArray("episodes")?.takeIf { queue091 }
                val ids = if (typed != null) {
                    (0 until typed.length()).map { typed.getJSONObject(it).getInt("episode_id") }
                } else {
                    val legacy = json.optJSONArray("episode_ids") ?: return missingField("episode_ids")
                    (0 until legacy.length()).map(legacy::getInt)
                }
                reorder(ids)
                json(200, JSONObject().put("message", "Queue reordered successfully"))
            }

            "/api/data/save_episode" -> {
                val id = json!!.requireInt("episode_id") ?: return missingField("episode_id")
                if (!json.has("is_youtube")) return missingField("is_youtube")
                if (json.optInt("user_id") != owner) return forbidden()
                if (episodes[id] == null) return foreignKeyViolation()
                if (id !in saved) saved += id
                detail("Episode saved!")
            }

            "/api/data/remove_saved_episode" -> {
                val id = json!!.requireInt("episode_id") ?: return missingField("episode_id")
                if (!json.has("is_youtube")) return missingField("is_youtube")
                if (json.optInt("user_id") != owner) return forbidden()
                saved.remove(id)
                detail("Saved episode removed.")
            }

            "/api/data/remove_podcast_id" -> {
                if (json!!.optInt("user_id") != owner) return forbidden()
                val podcastId = json.optInt("podcast_id")
                if (podcastId == 0) return error(400, "Bad request", "Invalid podcast ID")
                val removed = episodes.values.filter { it.podcastId == podcastId }.map { it.id }.toSet()
                removed.forEach(episodes::remove)
                queue.removeAll { it.episodeId in removed } // positions are not compacted
                saved.removeAll { it in removed }
                json(200, JSONObject().put("success", true))
            }

            else -> error(404, "Resource not found", "No route for $path")
        }
    }

    /** Inbox of 0.9.3 (aea1609, rust-api/src/handlers/inbox.rs); an older server has no such routes. */
    private fun inboxRoute(path: String, request: RecordedRequest, json: JSONObject?): MockResponse {
        if (version < "0.9.3") return error(404, "Resource not found", "No route for $path")
        val podcastId = PODCAST_INBOX.matchEntire(path)?.groupValues?.get(1)?.toInt()
        if (podcastId != null) {
            if (episodes.values.none { it.podcastId == podcastId }) return error(404, "Resource not found", "Podcast not found")
            if (request.method == "PUT") {
                if (json?.has("inbox") != true) return missingField("inbox")
                if (json.getBoolean("inbox")) inboxOffPodcasts -= podcastId else inboxOffPodcasts += podcastId
            }
            return json(200, JSONObject().put("inbox", podcastId !in inboxOffPodcasts))
        }
        if (path == "/api/data/inbox/dismiss" || path == "/api/data/inbox/restore") {
            val rows = json?.optJSONArray("episodes") ?: return missingField("episodes")
            if (rows.length() > 5_000) return error(400, "Bad request", "At most 5000 episodes at a time")
            val ids = (0 until rows.length()).map { rows.getJSONObject(it).getInt("episode_id") }
            val changed = ids.count { if (path.endsWith("dismiss")) inboxDismissed.add(it) else inboxDismissed.remove(it) }
            return json(200, JSONObject().put("changed", changed))
        }
        if (path != "/api/data/inbox") return error(404, "Resource not found", "No route for $path")
        val limit = (request.url.queryParameter("limit")?.toInt() ?: 50).coerceIn(1, 200)
        val offset = (request.url.queryParameter("offset")?.toInt() ?: 0).coerceAtLeast(0)
        val rows = inboxVideos.map { id ->
            JSONObject().put("episodeid", id).put("podcastid", 99).put("episodetitle", "Video $id").put("is_youtube", true)
        } + inbox().map { episodeJson(it).put("is_youtube", false) }
        return json(200, JSONObject().put("episodes", JSONArray(rows.drop(offset).take(limit))).put("total", rows.size))
    }

    /** `/labels` and `/inbox` of 0.9.3; null for any other path. */
    private fun labelRoute(path: String, get: Boolean, json: JSONObject?, owner: Int): MockResponse? {
        val mine = labels.filter { it.owner == owner }
        fun ids(youtube: Boolean): List<Int> = json!!.getJSONArray("episodes").let { array ->
            (0 until array.length()).map(array::getJSONObject).filter { it.optBoolean("is_youtube") == youtube }.map { it.getInt("episode_id") }
        }
        fun changed(count: Int) = json(200, JSONObject().put("changed", count))
        fun labelJson(label: Label) = JSONObject().put("label_id", label.id).put("name", label.name).put("color", label.color)
            .put("episode_count", labelled.count { it.labelId == label.id })
        return when {
            path == "/api/data/labels" && get ->
                jsonArray(JSONArray(mine.sortedBy { it.name.lowercase() }.map(::labelJson)))
            path == "/api/data/labels" -> {
                beforeNextLabel?.also { beforeNextLabel = null }?.invoke()
                val name = json!!.getString("name").trim()
                if (name.isEmpty() || name.length > 64) return error(400, "Bad request", "Label name must be 1 to 64 characters")
                if (labels.any { it.owner == owner && sameLabelName(it.name, name) }) {
                    return error(409, "Conflict", "A label with that name already exists")
                }
                json(200, labelJson(Label(nextLabelId++, owner, name, json.optString("color", "blue")).also { labels += it }))
            }
            ONE_LABEL.matches(path) && !get -> {
                beforeNextRename?.also { beforeNextRename = null }?.invoke()
                val id = ONE_LABEL.find(path)!!.groupValues[1].toInt()
                val name = json!!.getString("name").trim()
                val label = mine.firstOrNull { it.id == id } ?: return error(404, "Resource not found", "Not found: Label not found")
                if (mine.any { it.id != id && sameLabelName(it.name, name) }) {
                    return error(409, "Conflict", "A label with that name already exists")
                }
                label.name = name
                label.color = json.optString("color", "blue")
                json(200, JSONObject().put("label_id", id).put("name", name).put("color", label.color))
            }
            path == "/api/data/labels/assignments" && get -> jsonArray(
                JSONArray(
                    labelled.also { beforeNextAssignmentsRead?.also { beforeNextAssignmentsRead = null }?.invoke() }.filter { row -> mine.any { it.id == row.labelId } }.map {
                        JSONObject().put("label_id", it.labelId).put("episode_id", it.episodeId).put("is_youtube", it.youtube)
                    },
                ),
            )
            LABEL_EPISODES.matches(path) -> {
                beforeNextAssignment?.also { beforeNextAssignment = null }?.invoke()
                val label = LABEL_EPISODES.find(path)!!.groupValues[1].toInt()
                if (labels.none { it.id == label }) return error(404, "Resource not found", "Not found: Label not found")
                val rows = ids(youtube = false).map { Assignment(label, it) }
                if (json!!.getBoolean("assigned")) {
                    rows.firstOrNull { episodes[it.episodeId] == null }
                        ?.let { return error(404, "Resource not found", "Not found: Episode ${it.episodeId} not found") }
                    changed(rows.count(labelled::add))
                } else {
                    changed(rows.count(labelled::remove))
                }
            }
            else -> null
        }
    }

    // --- Semantics (callers hold the lock) ---

    /** `inbox_where` of rust-api/src/database/inbox.rs: newest first; ids stand in for dates here. */
    private fun inbox(): List<Episode> = episodes.values.filter { episode ->
        episode.podcastId !in inboxOffPodcasts && episode.id !in inboxTooOld && episode.id !in inboxDismissed &&
            !episode.completed && (episode.listenSeconds ?: 0) <= 0 && episode.id !in saved &&
            episode.id !in serverDownloads && queue.none { it.episodeId == episode.id }
    }.sortedByDescending { it.id }

    private fun recordListen(id: Int, sent: Double) {
        val episode = episodes[id] ?: return
        val value = floor(sent).toInt()
        if (value >= 0 && value > (episode.listenSeconds ?: -1)) episode.listenSeconds = value
        // Immediate auto-complete compares the SENT value, not the stored maximum.
        val duration = episode.durationSeconds ?: 0
        if (autoCompleteSeconds > 0 && duration > 0 &&
            (duration - sent <= autoCompleteSeconds || sent >= duration)
        ) {
            markCompleted(id)
        }
    }

    /** `record_untimed_position` of 0.9.3; false when the database write failed. */
    private fun recordUntimed(apiKey: String, id: Int, position: Int): Boolean {
        if (position < 0) return true
        val previous = lastReports.put(apiKey to id, position)
        if (previous == position) return true
        if (failProgressWrites > 0) {
            failProgressWrites -= 1
            return false
        }
        val stored = episodes.getValue(id).listenSeconds
        if (stored == null || position > stored || stored == previous) {
            // 0.9.3 counts the way from the last report as listening (its limit by time is left out here).
            episodes.getValue(id).creditedSeconds += (position - (previous ?: position)).coerceAtLeast(0)
            store(id, position, nowMs)
        }
        return true
    }

    /** An applied position; near the end the episode completes with it (0.9.3 `write_progress`). */
    private fun store(id: Int, position: Int, observed: Long) {
        val episode = episodes.getValue(id)
        episode.listenSeconds = position
        episode.listenDate = observed
        val duration = episode.durationSeconds ?: 0
        val nearEnd = autoCompleteSeconds > 0 && duration > 0 && position >= duration - autoCompleteSeconds
        if (nearEnd && !episode.completed) markCompleted(id)
    }

    private fun markCompleted(id: Int) {
        val episode = episodes[id] ?: return
        if (queue091) removeQueued(id) // 0.9.1+: before the duration check, for every completion
        val duration = episode.durationSeconds ?: return // NULL duration: silent no-op
        episode.completed = true
        episode.listenSeconds = duration
        episode.listenDate = nowMs
    }

    /** The id-rewriting middleware: `episode_id`, `episodeid`, `episode_ids` at any depth. */
    private fun followAliases(value: Any?) {
        if (aliases.isEmpty()) return
        when (value) {
            is JSONObject -> value.keys().asSequence().toList().forEach { key ->
                val item = value.get(key)
                if (key in ALIAS_KEYS && item is Int) {
                    value.put(key, aliases[item] ?: item)
                } else if (key in ALIAS_KEYS && item is JSONArray) {
                    (0 until item.length()).forEach { index ->
                        val id = item.optInt(index, 0)
                        aliases[id]?.let { item.put(index, it) }
                    }
                } else {
                    followAliases(item)
                }
            }
            is JSONArray -> (0 until value.length()).forEach { followAliases(value.get(it)) }
        }
    }

    private fun markUncompleted(id: Int) {
        val episode = episodes[id] ?: return
        episode.completed = false
        episode.listenSeconds = 0
        episode.listenDate = nowMs
    }

    private fun queuePod(id: Int) {
        // No foreign key on EpisodeQueue: a deleted episode becomes an invisible orphan row.
        if (queue.any { it.episodeId == id }) return
        if (queue091) {
            // Under the anchor, or the top when the anchor is not queued; everything below shifts.
            val anchor = nowPlayingElsewhere?.let { playing -> queue.firstOrNull { it.episodeId == playing }?.position }
            val position = anchor?.plus(1) ?: 1
            queue.filter { it.position >= position }.forEach { it.position += 1 }
            queue += QueueRow(nextQueueId++, id, position, ++queueClock)
            return
        }
        val position = (queue.maxOfOrNull { it.position } ?: 0) + 1
        queue += QueueRow(nextQueueId++, id, position, ++queueClock)
    }

    private fun removeQueued(id: Int) {
        val row = queue.firstOrNull { it.episodeId == id } ?: return
        queue.remove(row)
        queue.filter { it.position > row.position }.forEach { it.position -= 1 }
    }

    private fun reorder(ids: List<Int>) {
        // Positions follow the array index; unknown IDs are skipped but consume their number;
        // a duplicated ID ends with its last index.
        ids.forEachIndexed { index, id ->
            queue.filter { it.episodeId == id }.forEach { it.position = index + 1 }
        }
    }

    private fun visibleQueue(): List<QueueRow> {
        val visible = queue.filter { episodes.containsKey(it.episodeId) } // INNER JOIN Episodes
        val byPosition = visible.groupBy { it.position }.toSortedMap()
        tieFlip = !tieFlip
        return byPosition.values.flatMap { rows ->
            if (unstableTieOrder && tieFlip) rows.reversed() else rows
        }
    }

    private fun queueItemJson(row: QueueRow): JSONObject {
        val episode = episodes.getValue(row.episodeId)
        return episodeJson(episode)
            .put("queueposition", row.position)
            .put("queuedate", "2026-10-24T00:00:%02d".format(row.queueDate % 60))
    }

    private fun episodeJson(episode: Episode): JSONObject = JSONObject()
        .put("episodeid", episode.id)
        .put("podcastid", episode.podcastId)
        .put("episodetitle", episode.title)
        .put("podcastname", "Podcast ${episode.podcastId}")
        .put("episodepubdate", "2026-10-01T00:00:00")
        .put("episodedescription", "")
        .put("episodeartwork", "")
        .put("episodeurl", "https://media.invalid/${episode.id}.mp3")
        .put("episodeduration", episode.durationSeconds ?: JSONObject.NULL)
        .put("listenduration", episode.listenSeconds ?: JSONObject.NULL)
        .put("completed", episode.completed)
        .put("is_queued", queue.any { it.episodeId == episode.id })
        .put("saved", episode.id in saved)
        .put("downloaded", false)

    // --- Responses ---

    private fun detail(message: String) = json(200, JSONObject().put("detail", message))

    private fun forbidden() = error(403, "Forbidden", "You can only access your own data")

    private fun foreignKeyViolation() = error(
        500,
        "Database error",
        "insert or update on table \"UserEpisodeHistory\" violates foreign key constraint " +
            "\"UserEpisodeHistory_episodeid_fkey\"",
    )

    private fun missingField(name: String) = text(
        422,
        "Failed to deserialize the JSON body into the target type: missing field `$name`",
    )

    private fun error(code: Int, error: String, message: String) = json(
        code,
        JSONObject().put("error", error).put("message", message).put("status_code", code),
    )

    private fun json(code: Int, body: JSONObject) = MockResponse.Builder()
        .code(code)
        .addHeader("Content-Type", "application/json")
        .body(body.toString())
        .build()

    private fun jsonArray(body: JSONArray) = MockResponse.Builder()
        .code(200)
        .addHeader("Content-Type", "application/json")
        .body(body.toString())
        .build()

    private fun text(code: Int, body: String) = MockResponse.Builder()
        .code(code)
        .addHeader("Content-Type", "text/plain; charset=utf-8")
        .body(body)
        .build()

    private fun dropped() = MockResponse.Builder()
        .onResponseStart(SocketEffect.CloseSocket())
        .build()

    private fun JSONObject.requireInt(name: String): Int? =
        if (has(name) && !isNull(name)) optInt(name) else null

    companion object {
        const val USER_ID = 2
        private val ONE_LABEL = Regex("/api/data/labels/(\\d+)")
        private val LABEL_EPISODES = Regex("/api/data/labels/(\\d+)/episodes")
        private val ALIAS_KEYS = setOf("episode_id", "episodeid", "episode_ids")
        private val PODCAST_INBOX = Regex("/api/data/podcast/(\\d+)/inbox")
    }
}
