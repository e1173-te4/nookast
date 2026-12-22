package ru.e1173.nookast.core.sync

import ru.e1173.nookast.data.local.QueueListEntry

/** An episode of the server's inbox with the podcast it belongs to. */
data class InboxEpisode(val podcastId: Int, val entry: QueueListEntry) {
    val episodeId: Int get() = entry.episodeId
}

/**
 * The last whole answer of `GET /inbox` (PinePods 0.9.3). [ticket] was reserved before its first page,
 * so anything the server confirmed later than that is unknown to it (docs/SYNC.md §4).
 */
data class InboxSnapshot(val ticket: Long, val episodes: List<InboxEpisode>)

/**
 * A yes-or-no choice made on this device. [confirmed] is the counter taken when the server accepted it,
 * or null while it waits: a list asked for before that moment does not know the choice.
 */
data class InboxChoice(val value: Boolean, val confirmed: Long?) {
    /** Whether this choice still speaks louder than an answer asked for at [ticket]. */
    fun outranks(ticket: Long): Boolean = confirmed == null || confirmed > ticket
}

/** What this device knows beyond the snapshot; every map is keyed by episode unless it says podcast. */
data class InboxLocalState(
    /** true = dismissed, false = put back. */
    val dismissals: Map<Int, InboxChoice> = emptyMap(),
    /** Rows newer answers no longer list, kept while an undo may still need them. */
    val kept: List<InboxEpisode> = emptyList(),
    /** true = taken out of Up Next here, so the inbox may have it again. */
    val unqueued: Map<Int, InboxChoice> = emptyMap(),
    val queued: Set<Int> = emptySet(),
    /** true = saved, false = taken off the saved list. */
    val saves: Map<Int, InboxChoice> = emptyMap(),
    val progress: Map<Int, ProgressState> = emptyMap(),
    /** By podcast: whether its episodes come to the inbox. */
    val podcasts: Map<Int, InboxChoice> = emptyMap(),
    /** Podcasts whose removal waits for the server. */
    val removedPodcasts: Set<Int> = emptySet(),
    /** true = marked "not listening", false = shown again. */
    val hidden: Map<Int, InboxChoice> = emptyMap(),
)

/**
 * The inbox as the user sees it: the server's last list corrected by what happened here since it was
 * asked for, so an old answer never brings back an episode the user has just dealt with.
 */
fun visibleInbox(snapshot: InboxSnapshot, local: InboxLocalState): List<InboxEpisode> {
    val ticket = snapshot.ticket
    val listed = snapshot.episodes.mapTo(HashSet()) { it.episodeId }
    fun Map<Int, InboxChoice>.says(key: Int, value: Boolean) = get(key)?.let { it.value == value && it.outranks(ticket) } == true
    // The answer says nothing about these, so nothing it could know better overrules what is known here.
    val putBack = local.kept.filter { episode ->
        val id = episode.episodeId
        id !in listed && (local.dismissals.says(id, false) || local.hidden.says(id, false) || local.unqueued.says(id, true)) &&
            local.dismissals[id]?.value != true && local.saves[id]?.value != true &&
            local.podcasts[episode.podcastId]?.value != false && !local.progress[id].isStarted()
    }
    return (snapshot.episodes + putBack)
        .distinctBy(InboxEpisode::episodeId)
        .filter { episode ->
            val id = episode.episodeId
            !local.dismissals.says(id, true) &&
                id !in local.queued &&
                !local.saves.says(id, true) &&
                !startedSince(local.progress[id], ticket) &&
                !local.podcasts.says(episode.podcastId, false) &&
                episode.podcastId !in local.removedPodcasts &&
                local.hidden[id]?.value != true
        }
        // ISO-8601 dates sort as text; the id settles episodes published in the same second.
        .sortedWith(compareByDescending<InboxEpisode> { it.entry.publishedAt.orEmpty() }.thenByDescending { it.episodeId })
        .mapIndexed { index, episode -> episode.copy(entry = episode.entry.copy(queuePosition = index)) }
}

/**
 * Listened to or finished, and the list of [ticket] could not know. A clean older row says nothing: the
 * server saw it and lists the episode all the same, for example after "mark as unplayed" elsewhere.
 */
private fun startedSince(progress: ProgressState?, ticket: Long): Boolean {
    if (progress == null || !progress.isStarted()) return false
    return progress.dirty || maxOf(progress.confirmedCounter, progress.serverTicket) > ticket
}

private fun ProgressState?.isStarted(): Boolean = this != null && (completed || positionMs >= 1_000)

/** The inbox for the Feed; [loaded] is false until the server answered once. */
data class InboxList(val available: Boolean = false, val loaded: Boolean = false, val episodes: List<InboxEpisode> = emptyList())

/** The inbox came with PinePods 0.9.3; an unknown version is taken for an older one. */
internal fun keepsInbox(version: String?): Boolean = serverAtLeast(version, 9, 3) ?: false

/** The key of a failed inbox read in reports; no intent waits for it. */
internal const val INBOX_READ = "inbox read"
