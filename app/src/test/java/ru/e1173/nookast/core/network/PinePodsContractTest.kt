package ru.e1173.nookast.core.network

import android.app.Application
import java.io.File
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.e1173.nookast.auth.AuthSession
import ru.e1173.nookast.auth.LoginClient
import ru.e1173.nookast.core.sync.PinePodsSyncApi
import ru.e1173.nookast.testing.OpenApiContract

/**
 * PP-02: the requests the real clients send for sign-in, progress, the queue and health are checked
 * against PinePods' own description. The description is GPL and lives in the private `docs/`, so in
 * the public repository these tests are skipped. `NOOKAST_OPENAPI_SPEC` points them at another
 * server's `/api/openapi.json`; nothing is downloaded here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PinePodsContractTest {
    private val server = MockWebServer()

    private class Sent(val method: String, val path: String, val query: Set<String>, val body: JSONObject?)

    private val sent = mutableListOf<Sent>()

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.url.encodedPath
                val body = request.body?.utf8()?.takeIf(String::isNotBlank)?.let(::JSONObject)
                synchronized(sent) { sent += Sent(request.method, path, request.url.queryParameterNames, body) }
                val answer = JSONObject(ANSWER)
                if (path.endsWith("get_queued_episodes") || path.contains("user_history")) answer.put("data", JSONArray())
                return MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(answer.toString()).build()
            }
        }
        server.start()
    }

    @After
    fun tearDown() = server.close()

    private fun specText(): String {
        val file = System.getenv("NOOKAST_OPENAPI_SPEC")?.let(::File) ?: sequenceOf("../docs", "docs").map { File(it, SPEC) }.firstOrNull(File::exists)
        val docs = File("../docs").isDirectory || File("docs").isDirectory
        assumeTrue("No docs/ here: the public repository", file != null || docs)
        return requireNotNull(file) { "docs/$SPEC is missing" }.readText()
    }

    /** Every request of sign-in, progress and the queue, made by the production clients. */
    private fun requests(): List<Sent> {
        synchronized(sent) { sent.clear() }
        val url = server.url("/")
        val session = AuthSession(url.toString(), 2, "key")
        val api = PinePodsSyncApi()
        LoginClient().login(url.toString(), "user", "password")
        LoginClient().verifyMfa(url.toString(), 2, "token", "123456")
        PinePodsHealthClient().run { presence(url); health(url) }
        api.recordListen(session, 5, 90)
        api.setPosition(session, 5, 90)
        api.reportProgress(session, 5, 95, ageMs = 60_000, listened = 5)
        api.markCompleted(session, 5)
        api.markUncompleted(session, 5)
        api.episode(session, 5)
        ru.e1173.nookast.core.errors.bestEffort { api.listened(session) }
        api.autoCompleteSeconds(session)
        api.version(session)
        api.reportDuration(session, 5, 1_800)
        api.queue(session)
        api.queuePod(session, 5)
        api.removeQueued(session, 5)
        api.reorder(session, listOf(5, 6))
        api.saveEpisode(session, 5)
        api.removeSavedEpisode(session, 5)
        api.inbox(session)
        api.dismissFromInbox(session, listOf(5))
        api.restoreToInbox(session, listOf(5))
        api.podcastInbox(session, 3)
        api.setPodcastInbox(session, 3, true)
        api.queueAddPosition(session)
        api.setQueueAddPosition(session, ru.e1173.nookast.player.QueueAddPosition.TOP)
        return synchronized(sent) { sent.toList() }
    }

    private fun problems(contract: OpenApiContract): List<String> {
        // Older servers do not know the type-aware list and ignore it: `episode_ids` is sent beside it.
        val known = if (contract.version < "0.9.1") setOf("POST /api/data/reorder_queue: body «episodes» is unknown to the server") else emptySet()
        // Routes of 0.9.3: an older server answers 404 or is not asked (BL-062, BL-070).
        val known093 = contract.version >= "0.9.3"
        val ofRequests = requests().filterNot { !known093 && isSince093(it.path) }.flatMap { contract.problemsOfRequest(it.method, it.path, it.query, it.body) }
        val ofAnswers = ANSWERS.filterKeys { known093 || !isSince093(it.substringAfter(" ")) }.flatMap { (route, fields) -> route.split(" ").let { (method, path) -> contract.problemsOfAnswer(method, path, fields) } }
        return ofRequests + ofAnswers - known
    }

    @Test
    fun `what the app sends and reads matches the server's description`() {
        val contract = OpenApiContract(JSONObject(specText()))
        val found = problems(contract)
        assertTrue("PinePods ${contract.version}:\n" + found.joinToString("\n"), found.isEmpty())
    }

    /** These answers are described as anything; docs/API.md §0 says so, and the source is the only witness. */
    @Test
    fun `the answers the description leaves open are known`() {
        assumeTrue(System.getenv("NOOKAST_OPENAPI_SPEC") == null)
        val contract = OpenApiContract(JSONObject(specText()))
        val open = requests().filter { !isSince093(it.path) && contract.answerIsUndescribed(it.method, it.path) }.map { it.path.substringAfterLast("data/") }.toSortedSet()
        assertEquals(
            sortedSetOf(
                "get_auto_complete_seconds/2",
                "get_episode_metadata",
                "get_pinepods_version",
                "mark_episode_completed",
                "mark_episode_uncompleted",
                "record_listen_duration",
                "update_episode_duration",
                "user_history/2",
            ),
            open,
        )
    }

    @Test
    fun `a changed contract is named`() {
        val text = specText()
        fun after(change: (JSONObject) -> Unit) = problems(OpenApiContract(JSONObject(text).also(change)))
        fun JSONObject.path(name: String) = getJSONObject("paths").getJSONObject("/api/data/$name")
        fun JSONObject.schema(name: String) = getJSONObject("components").getJSONObject("schemas").getJSONObject(name)
        fun JSONObject.bodyOf(name: String) = path(name).getJSONObject("post").getJSONObject("requestBody").getJSONObject("content")
            .getJSONObject("application/json").getJSONObject("schema").getString("\$ref").substringAfterLast("/").let(::schema)

        assertEquals(listOf("POST /api/data/queue_pod: no such route", "POST /api/data/queue_pod: no described answer"), after { it.getJSONObject("paths").remove("/api/data/queue_pod") })
        assertEquals(
            listOf("POST /api/data/mark_episode_completed: the route has no POST"),
            after { spec -> spec.path("mark_episode_completed").let { it.put("put", it.remove("post")) } },
        )
        assertEquals(
            listOf("POST /api/data/record_listen_duration: body «device_id» is required and not sent"),
            after { it.bodyOf("record_listen_duration").getJSONArray("required").put("device_id") },
        )
        assertEquals(
            listOf("POST /api/data/record_listen_duration: body «listen_duration» is integer, the server wants [string]"),
            after { it.bodyOf("record_listen_duration").getJSONObject("properties").getJSONObject("listen_duration").put("type", "string") },
        )
        assertEquals(
            listOf("GET /api/data/get_queued_episodes: answer «data[].listenduration» is gone"),
            after { it.schema("QueuedEpisode").getJSONObject("properties").remove("listenduration") },
        )
        assertEquals(
            listOf("GET /api/data/get_key: answer «user_id» is [string], the app reads integer"),
            after { it.schema("LoginResponse").getJSONObject("properties").getJSONObject("user_id").put("type", "string") },
        )
    }

    private fun isSince093(path: String) = path == PROGRESS || path.contains("/inbox") || path.contains("queue_add_position")

    private companion object {
        const val SPEC = "pinepods-openapi.snapshot.json"
        const val PROGRESS = "/api/data/progress"

        /** One answer that satisfies every parser; what it says does not matter here. */
        const val ANSWER = """{"status":"success","data":"x","detail":"x","message":"x","user_id":2,"retrieved_key":"key","verified":true,
            "auto_complete_seconds":0,"episodes":[],"total":0,"changed":0,"inbox":true,"pinepods_instance":true,"database":true,"redis":true,"episode":{"episodeid":5},
            "results":[{"found":true}],"position":"top"}"""

        /** What the parsers read, where the description says anything about the answer. */
        val ANSWERS = mapOf(
            "GET /api/data/get_key" to mapOf("user_id" to "integer", "retrieved_key" to "string", "mfa_required" to "boolean", "mfa_session_token" to "string"),
            "POST /api/data/verify_mfa_and_get_key" to mapOf("verified" to "boolean", "retrieved_key" to "string"),
            "POST $PROGRESS" to mapOf("results[].found" to "boolean"),
            "GET /api/data/inbox" to mapOf(
                "episodes[].episodeid" to "integer",
                "episodes[].podcastid" to "integer",
                "episodes[].is_youtube" to "boolean",
                "episodes[].episodetitle" to "string",
                "episodes[].podcastname" to "string",
                "episodes[].episodeartwork" to "string",
                "episodes[].episodeurl" to "string",
                "episodes[].episodeduration" to "integer",
                "episodes[].episodedescription" to "string",
                "episodes[].episodepubdate" to "string",
                "total" to "integer",
            ),
            "GET /api/health" to mapOf("database" to "boolean", "redis" to "boolean"),
            "GET /api/pinepods_check" to mapOf("pinepods_instance" to "boolean"),
            "GET /api/data/get_queued_episodes" to mapOf(
                "data[].episodeid" to "integer",
                "data[].queueposition" to "integer",
                "data[].queuedate" to "string",
                "data[].listenduration" to "integer",
                "data[].completed" to "boolean",
                "data[].episodetitle" to "string",
                "data[].podcastname" to "string",
                "data[].episodeartwork" to "string",
                "data[].episodeurl" to "string",
                "data[].episodeduration" to "integer",
                "data[].episodedescription" to "string",
                "data[].episodepubdate" to "string",
                "data[].downloaded" to "boolean",
            ),
            "POST /api/data/queue_pod" to mapOf("data" to "string"),
            "POST /api/data/remove_queued_pod" to mapOf("data" to "string"),
            "POST /api/data/reorder_queue" to mapOf("message" to "string"),
            "POST /api/data/save_episode" to mapOf("detail" to "string"),
            "POST /api/data/remove_saved_episode" to mapOf("detail" to "string"),
        )
    }
}
