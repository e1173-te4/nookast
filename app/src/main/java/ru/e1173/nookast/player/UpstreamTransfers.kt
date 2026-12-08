package ru.e1173.nookast.player

import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.util.concurrent.ConcurrentHashMap

/**
 * Which URLs the network delivered bytes for (BL-012). The pill used to take any READY as the host's
 * answer, but a partly cached start (DEC-077 pre-caches about 1 MB) is READY from disk alone. The
 * listener sits on the upstream of the episode cache, so only bytes that crossed the network count;
 * a transfer that failed to open never starts and leaves no mark.
 *
 * The player service forgets a URL when its item is left or fails on the network, so the answer is
 * the current item's, while bytes the player loaded ahead for the next item still count for it.
 */
@OptIn(UnstableApi::class)
internal class UpstreamTransfers(private val now: () -> Long = SystemClock::elapsedRealtime) {
    private val lastByUrl = ConcurrentHashMap<String, Long>()

    private val listener = object : TransferListener {
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit

        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
            if (isNetwork) record(dataSpec.uri)
        }

        override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
            if (isNetwork && bytesTransferred > 0) record(dataSpec.uri)
        }

        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
    }

    /** [upstream] with every source it creates reporting to this record. */
    fun listening(upstream: DataSource.Factory): DataSource.Factory = DataSource.Factory {
        upstream.createDataSource().apply { addTransferListener(listener) }
    }

    /** Whether bytes for [url] came over the network since it was last forgotten. */
    fun answered(url: String?): Boolean = url != null && lastByUrl.containsKey(key(Uri.parse(url)))

    /** The item of [url] was left or failed: its next answer must come anew. */
    fun forget(url: String?) {
        if (url != null) lastByUrl.remove(key(Uri.parse(url)))
    }

    /**
     * The player moved from [previous] to [current]: only the current item and the [next] one it may
     * load ahead keep their answer. The item left, ahead loads the queue dropped, and an item set
     * again ([requeued], same URL) answer anew: a start from the cache proves nothing about the host.
     */
    fun itemChanged(previous: String?, current: String?, next: String?, requeued: Boolean) {
        if (requeued || previous != current) forget(previous)
        val keep = listOfNotNull(current, next).map { key(Uri.parse(it)) }.toSet()
        lastByUrl.keys.retainAll(keep)
    }

    /** The player is gone: a later one in this process starts with no answers. */
    fun clear() = lastByUrl.clear()

    private fun record(uri: Uri) {
        // The original request URI (redirects are not followed here), without the stream key the
        // resolver adds at request time: the item's URL never carries it.
        val key = key(uri)
        if (lastByUrl.size >= MAX_URLS && !lastByUrl.containsKey(key)) {
            lastByUrl.entries.minByOrNull { it.value }?.let { lastByUrl.remove(it.key) }
        }
        lastByUrl[key] = now()
    }

    private fun key(uri: Uri): String {
        if (uri.getQueryParameter(STREAM_KEY_PARAMETER) == null) return uri.toString()
        val builder = uri.buildUpon().clearQuery()
        uri.queryParameterNames.filter { it != STREAM_KEY_PARAMETER }.forEach { name ->
            uri.getQueryParameters(name).forEach { value -> builder.appendQueryParameter(name, value) }
        }
        return builder.build().toString()
    }

    companion object {
        /** The process's record: the player service writes it, the player screen reads it. */
        val shared = UpstreamTransfers()

        private const val STREAM_KEY_PARAMETER = "api_key"

        /** The current item, the next one the player preloads, and a few switched away from. */
        private const val MAX_URLS = 16

        /** Media3's network error codes (2000–2999): the source failed on the way, not in the decoder. */
        fun isNetworkError(errorCode: Int): Boolean = errorCode in 2000..2999
    }
}
