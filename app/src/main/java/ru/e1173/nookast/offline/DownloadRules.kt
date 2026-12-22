package ru.e1173.nookast.offline

import ru.e1173.nookast.auth.AuthSession
import ru.e1173.nookast.data.remote.MediaSourceCandidates
import ru.e1173.nookast.data.remote.MediaSourceResolver

internal enum class PlayedAutoDownloadAction { KEEP, MARK, FORGET, DELETE }

/** A day after an automatic download was first seen played it goes; marked unplayed it stays. */
internal fun playedAutoDownloadAction(played: Boolean, playedAtMs: Long?, nowMs: Long): PlayedAutoDownloadAction = when {
    !played -> if (playedAtMs != null) PlayedAutoDownloadAction.FORGET else PlayedAutoDownloadAction.KEEP
    playedAtMs == null -> PlayedAutoDownloadAction.MARK
    nowMs - playedAtMs >= PLAYED_AUTO_DOWNLOAD_KEEP_MS -> PlayedAutoDownloadAction.DELETE
    else -> PlayedAutoDownloadAction.KEEP
}

internal const val PLAYED_AUTO_DOWNLOAD_KEEP_MS = 24L * 60 * 60 * 1_000

/**
 * Sources of a list, queue or automatic download. The copy stored on the server comes first
 * (DEC-023): fastest, and it works when the origin is unreachable from the phone. Its URL carries
 * only `user_id`; the worker adds the key at request time, so the key never reaches WorkManager's
 * database.
 */
internal fun downloadSources(
    session: AuthSession?,
    episodeId: Int,
    rssMediaUrl: String?,
    onServer: Boolean,
): MediaSourceCandidates = if (session != null) {
    MediaSourceResolver.sources(
        serverUrl = session.serverUrl,
        episodeId = episodeId,
        rssMediaUrl = rssMediaUrl.orEmpty(),
        userId = session.userId,
        onServer = onServer,
    )
} else {
    MediaSourceCandidates(primaryUrl = rssMediaUrl, fallbackUrl = null)
}

/** `text/html` or XHTML, with or without parameters: a page, never an episode. */
internal fun isHtmlMediaType(contentType: String?): Boolean {
    val type = contentType?.substringBefore(';')?.trim()?.lowercase() ?: return false
    return type == "text/html" || type == "application/xhtml+xml"
}

internal fun isCompletedFileUsable(
    markedComplete: Boolean,
    fileLength: Long,
    expectedBytes: Long?,
): Boolean {
    if (!markedComplete || fileLength <= 0) return false
    return expectedBytes == null || expectedBytes <= 0 || fileLength >= expectedBytes
}
