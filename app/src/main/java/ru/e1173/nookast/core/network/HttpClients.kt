package ru.e1173.nookast.core.network

import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import ru.e1173.nookast.BuildConfig

/**
 * Process-wide HTTP stack. Every client derives from one base [OkHttpClient] via newBuilder(), so
 * they share one connection pool, dispatcher and TLS session cache (previously ~13 independent
 * clients, finding N-08).
 */
object HttpClients {
    const val API_KEY_HEADER = "Api-Key"
    const val MEDIA_CONNECT_TIMEOUT_SECONDS = 4L

    /**
     * The app's own User-Agent on every request that does not set one (BL-038). Some podcast hosts
     * refuse OkHttp's default `okhttp/<version>` with 403 (buzzsprout, 14.12.2026) and the player then
     * fell back to the PinePods copy for no reason.
     */
    val USER_AGENT: String = "Nookast/${BuildConfig.VERSION_NAME}"

    private val base: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .addInterceptor(DefaultUserAgent)
            .addNetworkInterceptor(CredentialOriginGuard)
            .build()
    }

    /**
     * A new network or a lost one (Q-32): idle kept-alive connections belong to the old route and
     * would hang until their read timeout, so the next request opens a fresh one. Connections in use
     * are left alone.
     */
    fun evictIdleConnections() {
        base.connectionPool.evictAll()
    }

    /** Authenticated PinePods JSON API: never follows redirects (the key must not move hosts). */
    val pinePods: OkHttpClient by lazy {
        base.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    /**
     * Playback streams: redirects allowed; the origin guard strips the key on a foreign hop. Connect
     * timeout 4 s (Q-29): reachable podcast hosts connected in 0.04–0.24 s and finished TLS within
     * 0.65 s in the measurement of 5.12.2026; an unreachable one never answers, so a longer wait only
     * delays the PinePods fallback.
     */
    val media: OkHttpClient by lazy {
        base.newBuilder()
            .connectTimeout(MEDIA_CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    /** PinePods' on-demand download: the first byte comes after the server fetched everything. */
    val mediaSlow: OkHttpClient by lazy {
        media.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build()
    }

    /** Public feeds and other unauthenticated resources: redirects allowed. */
    val public: OkHttpClient by lazy {
        base.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    /** Artwork downloads; [followRedirects] is false for requests that carry the API key. */
    fun artwork(followRedirects: Boolean): OkHttpClient =
        if (followRedirects) artworkPublic else artworkPinePods

    /** Short-timeout reachability and media-metadata probes. */
    fun probe(followRedirects: Boolean): OkHttpClient =
        if (followRedirects) probePublic else probePinePods

    private val artworkPublic by lazy { artworkBuilder(true) }
    private val artworkPinePods by lazy { artworkBuilder(false) }
    private val probePublic by lazy { probeBuilder(true) }
    private val probePinePods by lazy { probeBuilder(false) }

    private fun artworkBuilder(followRedirects: Boolean) = base.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .followRedirects(followRedirects)
        .followSslRedirects(followRedirects)
        .build()

    private fun probeBuilder(followRedirects: Boolean) = base.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS)
        .followRedirects(followRedirects)
        .followSslRedirects(followRedirects)
        .build()
}

/**
 * Defense in depth for finding X-01: a network interceptor sees every hop, including redirects.
 * If a hop targets a different origin (scheme, host or port) than the request the caller made,
 * the API key header is removed before it leaves the device.
 */
internal object CredentialOriginGuard : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val original = chain.call().request().url
        if (request.header(HttpClients.API_KEY_HEADER) != null && !sameOrigin(original, request.url)) {
            return chain.proceed(request.newBuilder().removeHeader(HttpClients.API_KEY_HEADER).build())
        }
        return chain.proceed(request)
    }

    internal fun sameOrigin(a: HttpUrl, b: HttpUrl): Boolean =
        a.scheme == b.scheme && a.host.equals(b.host, ignoreCase = true) && a.port == b.port
}

/** Puts [HttpClients.USER_AGENT] on a request without its own User-Agent, before OkHttp adds its default. */
internal object DefaultUserAgent : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.header(USER_AGENT_HEADER) != null) return chain.proceed(request)
        return chain.proceed(request.newBuilder().header(USER_AGENT_HEADER, HttpClients.USER_AGENT).build())
    }

    private const val USER_AGENT_HEADER = "User-Agent"
}
