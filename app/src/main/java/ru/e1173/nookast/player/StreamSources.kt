package ru.e1173.nookast.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.content.edit
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import javax.net.ssl.SSLException
import ru.e1173.nookast.data.remote.MediaSourceResolver

/**
 * Where an episode's bytes come from. Each kind keeps its own cache entry: PinePods' on-demand
 * download rewrites the tags (PinePods 0.9.2, handlers/episodes.rs:362), so its bytes differ from the
 * host's file and the two must never be spliced into one cached stream.
 */
internal enum class StreamSourceKind(val tag: String) {
    HOST("host"),
    SERVER_DOWNLOAD("pp-download"),
    SERVER_STREAM("pp-stream"),
}

internal object StreamCacheKeys {
    private const val PREFIX = "episode:"

    /**
     * The disk-cache key of [episodeId] on the PinePods server [serverUrl], read from [kind].
     * Episode ids are per server, so the server is part of the key: another server's episode 42
     * never plays from this cache. A host source also carries its file path (without the query), so
     * a rotated token in the enclosure keeps the bytes while a replaced file does not inherit them.
     * The stream key added at request time is never part of it. Null for RSS-only episodes (no
     * stable id): those are keyed by their URL.
     */
    fun key(serverUrl: String, episodeId: Int, kind: StreamSourceKind, hostUrl: String? = null): String? {
        if (episodeId <= 0) return null
        val server = runCatching { Uri.parse(serverUrl.trim()) }.getOrNull()
            ?.let { "${it.scheme}://${it.host?.lowercase()}:${it.port}" } ?: return null
        val path = if (kind == StreamSourceKind.HOST && hostUrl != null) {
            runCatching { Uri.parse(hostUrl) }.getOrNull()?.let { ":" + shortHash("${it.host?.lowercase()}${it.path}") }.orEmpty()
        } else {
            ""
        }
        return "$PREFIX${shortHash(server)}:$episodeId:${kind.tag}$path"
    }

    /** The key for [url] of [episodeId]; null for files on the device and RSS-only episodes. */
    fun forUrl(episodeId: Int, url: String, serverUrl: String?): String? {
        val scheme = url.substringBefore(':').lowercase()
        if (scheme != "http" && scheme != "https") return null
        serverUrl ?: return null
        val kind = when {
            MediaSourceResolver.isPinePodsStreamRequest(serverUrl, url) -> StreamSourceKind.SERVER_STREAM
            MediaSourceResolver.isPinePodsDownloadRequest(serverUrl, url) -> StreamSourceKind.SERVER_DOWNLOAD
            else -> StreamSourceKind.HOST
        }
        return key(serverUrl, episodeId, kind, url)
    }

    /** A host source of an episode the server knows: the only kind PinePods can stand in for. */
    fun isHostKey(key: String?): Boolean =
        key != null && key.startsWith(PREFIX) && key.contains(":${StreamSourceKind.HOST.tag}")

    private fun shortHash(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(6).joinToString("") { "%02x".format(it) }
}

/**
 * Hosts that recently could not be reached from this device. The next start of any episode from
 * such a host goes straight to the PinePods source instead of waiting for the host to time out
 * again (user, 22.11.2026). Only a hash of the host name salted per install is stored, never the
 * address (DEC-069). A host is marked only once PinePods played instead, so a dead network (a
 * tunnel, a car park) does not mark every host it touched.
 */
internal class UnreachableHosts(
    private val storage: Storage,
    private val salt: String,
    private val now: () -> Long = System::currentTimeMillis,
    private val ttlMs: Long = TTL_MS,
) {
    interface Storage {
        fun get(key: String): Long
        fun put(key: String, untilMs: Long)
        fun remove(key: String)
    }

    fun markUnreachable(url: String) {
        val key = keyOf(url) ?: return
        storage.put(key, now() + ttlMs)
    }

    fun markReachable(url: String) {
        val key = keyOf(url) ?: return
        if (storage.get(key) != 0L) storage.remove(key)
    }

    fun isUnreachable(url: String): Boolean {
        val key = keyOf(url) ?: return false
        val until = storage.get(key)
        if (until == 0L) return false
        if (now() < until) return true
        storage.remove(key)
        return false
    }

    private fun keyOf(url: String): String? {
        val host = runCatching { Uri.parse(url).host }.getOrNull()?.lowercase()?.takeIf(String::isNotBlank) ?: return null
        val digest = MessageDigest.getInstance("SHA-256").digest("$salt:$host".toByteArray())
        return "host." + digest.take(HASH_BYTES).joinToString("") { "%02x".format(it) }
    }

    companion object {
        /** A commute or an evening: long enough not to wait again, short enough to retry the host daily. */
        const val TTL_MS = 6L * 60 * 60 * 1_000
        private const val HASH_BYTES = 12
        private const val NAME = "unreachable_hosts"
        private const val SALT = "salt"

        fun of(context: Context): UnreachableHosts {
            val preferences = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            val salt = preferences.getString(SALT, null) ?: java.util.UUID.randomUUID().toString()
                .also { preferences.edit { putString(SALT, it) } }
            return UnreachableHosts(
                object : Storage {
                    override fun get(key: String) = preferences.getLong(key, 0L)
                    override fun put(key: String, untilMs: Long) = preferences.edit { putLong(key, untilMs) }
                    override fun remove(key: String) = preferences.edit { remove(key) }
                },
                salt,
            )
        }
    }
}

/**
 * The URL a new item starts with: the primary one, unless its host failed recently and there is a
 * fallback. An episode already cached from the primary still starts there: the cache plays without
 * the host, and the fallback would fetch the whole file again (PinePods 0.9.2 ignores Range).
 * Returns the URL and whether it is the fallback.
 */
internal fun startSource(
    primaryUrl: String?,
    fallbackUrl: String?,
    isHostUnreachable: (String) -> Boolean,
    isCached: (String) -> Boolean = { false },
): Pair<String, Boolean>? {
    if (primaryUrl != null && fallbackUrl != null && isHostUnreachable(primaryUrl) && !isCached(primaryUrl)) {
        return fallbackUrl to true
    }
    return (primaryUrl ?: fallbackUrl)?.let { it to (primaryUrl == null) }
}

/**
 * Whether [error] says the host itself is out of reach from here (network failure, or 403/451: a
 * region block), as opposed to one missing file or a passing server error. Only these mark the host.
 */
@OptIn(UnstableApi::class)
internal fun isHostBlocked(error: Throwable): Boolean {
    if (error is HttpDataSource.InvalidResponseCodeException) return error.responseCode == 403 || error.responseCode == 451
    return isConnectionFailure(error)
}

/**
 * True when [error] means the source could not be opened: DNS, refused or timed-out connection, TLS
 * failure, a proxy that could not open the tunnel, or an HTTP error status. A retry a second later
 * would fail the same way, so with a fallback the player moves on at once. Errors in the middle of a
 * read are not counted.
 */
@OptIn(UnstableApi::class)
internal fun isConnectionFailure(error: Throwable): Boolean {
    if (error is HttpDataSource.InvalidResponseCodeException) return true
    val open = (error as? HttpDataSource.HttpDataSourceException)?.type
    if (open != null && open != HttpDataSource.HttpDataSourceException.TYPE_OPEN) return false
    var cause: Throwable? = error
    while (cause != null) {
        when (cause) {
            is UnknownHostException, is ConnectException, is NoRouteToHostException,
            is SocketTimeoutException, is SSLException -> return true
        }
        // OkHttp through an HTTP proxy: "Unexpected response code for CONNECT: 502".
        if (cause is IOException && cause.message?.contains("CONNECT", ignoreCase = false) == true) return true
        cause = cause.cause
    }
    return false
}

/**
 * Media3 retries a failed load three times with growing delays before the player hears of it; with
 * an unreachable host and a 10 s connect timeout that was 40–80 s before the PinePods fallback. A
 * connection failure on a host source of a server episode ([StreamCacheKeys.isHostKey]: PinePods
 * can stand in) is final at once while the network itself works, so the service switches.
 * Everything else, including PinePods' own sources, RSS-only episodes, a network without internet
 * and errors in the middle of a read, keeps the default retries.
 */
@OptIn(UnstableApi::class)
internal class FastFallbackLoadErrorPolicy(
    private val networkValidated: () -> Boolean,
) : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        if (isConnectionFailure(loadErrorInfo.exception) &&
            StreamCacheKeys.isHostKey(loadErrorInfo.loadEventInfo.dataSpec.key) &&
            networkValidated()
        ) {
            return C.TIME_UNSET
        }
        return super.getRetryDelayMsFor(loadErrorInfo)
    }
}
