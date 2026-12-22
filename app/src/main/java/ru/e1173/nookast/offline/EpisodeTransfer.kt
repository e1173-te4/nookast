package ru.e1173.nookast.offline

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** Another try of the same address cannot help: gone, refused, or a web page instead of audio. */
internal class PermanentDownloadException(message: String) : IOException(message)

/**
 * What the partial file beside it is a part of (BL-054). A host may replace the file between two
 * tries (new ads, a new cut), and bytes of two versions glued together play as noise from the seam.
 */
internal data class PartialFile(
    /** The address without its text: some feeds carry a personal token in it. */
    val address: Int,
    val totalBytes: Long?,
    /** A strong ETag or Last-Modified, whatever `If-Range` accepts. */
    val validator: String?,
    /** How much the run before this one had, to see whether the runs get anywhere ([mayStart]). */
    val earlierBytes: Long = 0,
) {
    fun write(file: File) = file.writeText("$address\n${totalBytes ?: ""}\n${validator.orEmpty()}\n$earlierBytes")

    companion object {
        fun read(file: File): PartialFile? {
            val lines = if (file.isFile) file.readLines() else return null
            return PartialFile(
                address = lines.getOrNull(0)?.toIntOrNull() ?: return null,
                totalBytes = lines.getOrNull(1)?.toLongOrNull(),
                validator = lines.getOrNull(2)?.takeIf(String::isNotBlank),
                earlierBytes = lines.getOrNull(3)?.toLongOrNull() ?: 0,
            )
        }
    }
}

/** `Content-Range: bytes <start>-<end>/<total or *>`. */
internal data class ContentRange(val start: Long, val totalBytes: Long?) {
    companion object {
        private val FORMAT = Regex("""bytes\s+(\d+)-\d+/(\d+|\*)""", RegexOption.IGNORE_CASE)

        fun parse(header: String?): ContentRange? {
            val match = header?.trim()?.let(FORMAT::matchEntire) ?: return null
            return ContentRange(match.groupValues[1].toLongOrNull() ?: return null, match.groupValues[2].toLongOrNull())
        }
    }
}

/**
 * One try to bring an episode into [destination]: written to `<destination>.part`, renamed only when
 * complete. A [resumable] source goes on from the partial file, but only while it is provably the
 * same file; otherwise the transfer starts again from zero.
 */
internal class EpisodeTransfer(
    private val client: OkHttpClient,
    private val request: Request,
    private val destination: File,
    private val resumable: Boolean,
    private val onProgress: (Float) -> Unit,
) {
    private val part = partOf(destination)
    private val tag = tagOf(destination)
    private val address = request.url.toString().hashCode()

    private var earlierBytes = 0L

    /** The size of the finished file. */
    suspend fun run(): Long = coroutineScope {
        // Cancelling a coroutine does not wake a thread that waits for the server, closing the call does.
        val closer = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                running?.cancel()
            }
        }
        try {
            withPartial(destination) { transfer() }
        } catch (error: IOException) {
            // The closed call of a cancelled download is a cancellation, not a network error.
            currentCoroutineContext().ensureActive()
            throw error
        } finally {
            closer.cancel()
        }
    }

    @Volatile
    private var running: Call? = null

    private suspend fun transfer(): Long {
        destination.parentFile?.mkdirs()
        earlierBytes = part.length()
        val saved = if (resumable) usablePart() else null
        if (saved == null) deletePartial(destination)
        if (saved != null && part.length() == saved.totalBytes) return finish(saved.totalBytes)
        return (if (saved != null) fetch(saved) else null)
            ?: run {
                deletePartial(destination)
                fetch(null) ?: throw IOException("range answer without a range request")
            }
    }

    private fun usablePart(): PartialFile? {
        if (!part.isFile || part.length() == 0L) return null
        val saved = PartialFile.read(tag)?.takeIf { it.address == address } ?: return null
        val total = saved.totalBytes
        return saved.takeIf { (it.validator != null || total != null) && (total == null || part.length() <= total) }
    }

    /** Null when the rest of [saved] cannot be had: the caller starts from zero. */
    private suspend fun fetch(saved: PartialFile?): Long? {
        val resumeFrom = if (saved != null) part.length() else 0L
        val asked = request.newBuilder()
            // Not gzip: OkHttp would hide the length, and the ETag would belong to the packed bytes.
            .header("Accept-Encoding", "identity")
            .apply {
                if (saved != null) {
                    header("Range", "bytes=$resumeFrom-")
                    saved.validator?.let { header("If-Range", it) }
                }
            }
            .build()
        val call = client.newCall(asked)
        running = call
        currentCoroutineContext().ensureActive()
        call.execute().use { response ->
            currentCoroutineContext().ensureActive()
            if (response.code in PERMANENT_CODES) throw PermanentDownloadException("HTTP ${response.code}")
            if (response.code == HTTP_RANGE_NOT_SATISFIABLE && saved != null) return null
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            // A captive portal, a login wall or an error page is never saved as the episode: the
            // other source is tried instead (failInApp → switchToFallback).
            if (isHtmlMediaType(response.header("Content-Type"))) throw PermanentDownloadException("html instead of audio")
            if (response.code != HTTP_PARTIAL) return finish(save(response, 0L, response.length()))
            val range = ContentRange.parse(response.header("Content-Range"))
            if (saved == null || range == null || range.start != resumeFrom) return null
            if (range.totalBytes != null && saved.totalBytes != null && range.totalBytes != saved.totalBytes) return null
            // Without a validator only the same known size says that it is the same file.
            if (saved.validator == null && range.totalBytes == null) return null
            return finish(save(response, resumeFrom, range.totalBytes ?: saved.totalBytes))
        }
    }

    private suspend fun save(response: Response, from: Long, total: Long?): Long {
        if (resumable) PartialFile(address, total, validatorOf(response), earlierBytes).write(tag)
        var written = from
        var lastReported = -1
        onProgress(if (total != null) written.toFloat() / total else 0f)
        response.body.byteStream().use { input ->
            FileOutputStream(part, from > 0).use { output ->
                val buffer = ByteArray(BUFFER_BYTES)
                while (true) {
                    val read = input.read(buffer)
                    // After the read, not before: a cancelled job must not write once more.
                    currentCoroutineContext().ensureActive()
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    written += read
                    if (total != null) {
                        val percent = (written * 100 / total).toInt()
                        if (percent != lastReported) {
                            lastReported = percent
                            onProgress(percent / 100f)
                        }
                    }
                }
            }
        }
        if (written <= 0 || (total != null && written < total)) throw IOException("short body")
        return total ?: written
    }

    private fun finish(bytes: Long): Long {
        if (destination.exists() && !destination.delete()) throw IOException("cannot replace")
        if (!part.renameTo(destination)) throw IOException("cannot rename")
        tag.delete()
        return bytes
    }

    private fun Response.length(): Long? = body.contentLength().takeIf { it > 0 }

    companion object {
        private const val BUFFER_BYTES = 64 * 1024
        private const val HTTP_PARTIAL = 206
        private const val HTTP_RANGE_NOT_SATISFIABLE = 416
        private val PERMANENT_CODES = setOf(401, 403, 404, 410)

        fun partOf(destination: File) = File(destination.path + ".part")
        private fun tagOf(destination: File) = File(destination.path + ".part.tag")

        /** One lock per file for the whole process; a handful of downloads never needs them freed. */
        private val writers = ConcurrentHashMap<String, Mutex>()

        /**
         * A replaced download may still be on its way out when the next one of the same episode
         * starts: only one of them may touch the partial file at a time.
         */
        suspend fun <T> withPartial(destination: File, block: suspend () -> T): T =
            writers.getOrPut(destination.path) { Mutex() }.withLock {
                currentCoroutineContext().ensureActive()
                block()
            }

        /** Whether the last run brought the partial file further than the one before; null when no run wrote. */
        fun gained(destination: File): Boolean? = PartialFile.read(tagOf(destination))
            ?.let { partOf(destination).length() - it.earlierBytes >= MIN_GAIN_BYTES }

        fun deletePartial(destination: File) {
            partOf(destination).delete()
            tagOf(destination).delete()
        }

        /** `If-Range` takes a strong ETag; a weak one never matches there (RFC 9110 §13.1.5). */
        fun validatorOf(response: Response): String? =
            response.header("ETag")?.takeIf { it.startsWith("\"") } ?: response.header("Last-Modified")
    }
}

internal enum class DownloadRetry { RETRY, GIVE_UP }

/**
 * After a failed try. A resumable source that gave new bytes is asked again as long as it does: the
 * file is finite. Everything else has [MAX_DOWNLOAD_ATTEMPTS], counted by WorkManager together with
 * the runs the system stopped.
 */
internal fun retryAfter(error: Throwable, attempt: Int, gainedBytes: Long): DownloadRetry = when {
    error !is IOException || error is PermanentDownloadException -> DownloadRetry.GIVE_UP
    // The host cannot be reached at all: the other source at once, not minutes of retries.
    error is java.net.UnknownHostException || error is java.net.ConnectException || error is javax.net.ssl.SSLException ->
        DownloadRetry.GIVE_UP
    gainedBytes >= MIN_GAIN_BYTES || attempt < MAX_DOWNLOAD_ATTEMPTS -> DownloadRetry.RETRY
    else -> DownloadRetry.GIVE_UP
}

/**
 * A run the system stops (time limit, lost Wi-Fi) ends without an error, so the limit is also checked
 * at the start: a transfer that begins from zero each time would otherwise go on for ever. [gained]
 * is [EpisodeTransfer.gained]: many RSS hosts resume, but one that ignores `Range` does not.
 */
internal fun mayStart(attempt: Int, resumable: Boolean, gained: Boolean?): Boolean =
    attempt < MAX_DOWNLOAD_ATTEMPTS || (resumable && gained != false)

internal const val MAX_DOWNLOAD_ATTEMPTS = 5
private const val MIN_GAIN_BYTES = 256L * 1024
