package ru.e1173.nookast.core.network

import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/** What answers at an address: PinePods itself, something else, or nothing to judge by. */
enum class PinePodsPresence { PINEPODS, OTHER, SILENT }

/**
 * What PinePods says about its own database and cache (PP-04). Only [DATABASE_DOWN] and [STUCK] stop
 * sign-in and synchronization: without Redis PinePods reads keys from the database and lets sign-ins
 * through (0.9.2, caed396: handlers/mod.rs:47, handlers/auth.rs:45, handlers/podcasts.rs:676).
 */
enum class ServerHealth {
    HEALTHY,
    DATABASE_DOWN,
    CACHE_DOWN,

    /** The instance answers, its health check does not: the database pool waits up to 30 s (database.rs:282). */
    STUCK,

    /** No such route, an answer that is not health, or the connection broke in between: nothing is claimed. */
    UNKNOWN,
    ;

    val stopsSync: Boolean get() = this == DATABASE_DOWN || this == STUCK
}

/**
 * `/api/pinepods_check` (static, touches nothing) and `/api/health` (database and Redis). Health
 * answers 200 even when unhealthy, so only its body counts (0.9.2, caed396: handlers/health.rs:37).
 * Both need no key and none is sent. Blocking; call on an IO dispatcher.
 */
class PinePodsHealthClient(
    private val httpClient: OkHttpClient = HttpClients.probe(followRedirects = false),
    /** PinePods reconnecting to Redis holds the answer for over 6 s (redis-rs, six growing pauses): that is not a stuck server. */
    private val patienceMs: Long = 12_000,
) {
    private val patient by lazy {
        httpClient.newBuilder().readTimeout(patienceMs, TimeUnit.MILLISECONDS).callTimeout(patienceMs, TimeUnit.MILLISECONDS).build()
    }

    fun presence(server: HttpUrl): PinePodsPresence = try {
        get(httpClient, server, CHECK_PATH) { code, body ->
            when {
                code in 200..299 && body.json()?.opt("pinepods_instance") == true -> PinePodsPresence.PINEPODS
                code in 200..299 || code == 404 -> PinePodsPresence.OTHER
                // A proxy whose PinePods is down or restarting says nothing about the address.
                else -> PinePodsPresence.SILENT
            }
        }
    } catch (_: IOException) {
        PinePodsPresence.SILENT
    }

    /** The health of a server whose instance check has just passed. */
    fun health(server: HttpUrl): ServerHealth = try {
        get(patient, server, HEALTH_PATH) { code, body ->
            when (code) {
                in 200..299 -> parse(body)
                in 500..599 -> ServerHealth.STUCK
                else -> ServerHealth.UNKNOWN
            }
        }
    } catch (_: InterruptedIOException) {
        // Silence means a stuck server only while the instance itself still answers; else the network went.
        if (presence(server) == PinePodsPresence.PINEPODS) ServerHealth.STUCK else ServerHealth.UNKNOWN
    } catch (_: IOException) {
        ServerHealth.UNKNOWN
    }

    internal fun parse(body: String): ServerHealth {
        val json = body.json() ?: return ServerHealth.UNKNOWN
        val database = json.opt("database") as? Boolean ?: return ServerHealth.UNKNOWN
        return when {
            !database -> ServerHealth.DATABASE_DOWN
            json.opt("redis") == false -> ServerHealth.CACHE_DOWN
            else -> ServerHealth.HEALTHY
        }
    }

    private fun <T> get(client: OkHttpClient, server: HttpUrl, path: String, read: (Int, String) -> T): T {
        val request = Request.Builder()
            .url(requireNotNull(server.resolve(path)))
            .header("Accept", "application/json")
            .header("Cache-Control", "no-cache")
            .get()
            .build()
        return client.newCall(request).execute().use { read(it.code, it.body.string()) }
    }

    private fun String.json(): JSONObject? = runCatching { JSONObject(this) }.getOrNull()

    companion object {
        const val CHECK_PATH = "/api/pinepods_check"
        const val HEALTH_PATH = "/api/health"
    }
}
