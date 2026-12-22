package ru.e1173.nookast.core.sync

import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import ru.e1173.nookast.data.local.InboxDismissalEntity
import ru.e1173.nookast.data.local.InboxEpisodeEntity
import ru.e1173.nookast.data.local.InboxQueueRow
import ru.e1173.nookast.data.local.InboxSaveEntity
import ru.e1173.nookast.data.local.InboxStateEntity
import ru.e1173.nookast.data.local.InboxUnqueuedEntity
import ru.e1173.nookast.data.local.PodcastInboxEntity
import ru.e1173.nookast.data.local.QueueListEntry
import ru.e1173.nookast.data.local.SyncDatabase

/**
 * The inbox of PinePods 0.9.3 on this device (docs/SYNC.md §7.2): the last whole answer, the choices
 * made here and what other actions here mean for the list. The rules of [SyncRepository] apply: an
 * intent and its effect are one transaction, confirmations are conditional, answers carry a ticket.
 */
class InboxRepository(private val database: SyncDatabase, private val sync: SyncRepository) {
    private val dao = database.inboxDao()
    private val hiddenDao = database.hiddenEpisodeDao()

    fun observe(): Flow<InboxList> {
        val choices = combine(dao.observeDismissals(), dao.observePodcasts(), hiddenDao.observeAll()) { dismissals, podcasts, hidden ->
            val (removing, chosen) = podcasts.partition { it.removing }
            InboxLocalState(
                dismissals = dismissals.associate { it.episodeId to InboxChoice(it.dismissed, it.confirmedCounter.takeUnless { _ -> it.dirty }) },
                podcasts = chosen.associate { it.podcastId to InboxChoice(it.shown, it.confirmed) },
                removedPodcasts = removing.mapTo(HashSet()) { it.podcastId },
                hidden = hidden.associate { it.episodeId to InboxChoice(it.hidden, it.confirmedCounter.takeUnless { _ -> it.dirty }) },
            )
        }
        val queue = dao.observeQueueRows().map { rows ->
            val queued = rows.episodes("LOCAL")
            val gone = rows.filter { it.place == "GONE" }.associate { it.episodeId to InboxChoice(true, it.counter) }
            // Still queued on the server and no longer here: the removal has yet to get there.
            val waiting = (rows.episodes("SERVER") + rows.episodes("REMOVING")).associateWith { InboxChoice(true, null) }
            queued to (gone + waiting).filterKeys { it !in queued }
        }.distinctUntilChanged()
        val saves = dao.observeSaves().map { rows -> rows.associate { it.episodeId to InboxChoice(it.saved, it.confirmed) } }
        val progress = dao.observeProgress().map { rows -> rows.associate { it.episodeId to it.toState() } }
        val local = combine(choices, queue, saves, progress) { made, (queued, unqueued), saved, listened ->
            made.copy(queued = queued, unqueued = unqueued, saves = saved, progress = listened)
        }
        return combine(dao.observeAnswer(), local, database.syncV8Dao().observeServerVersion()) { rows, known, version ->
            val ticket = rows.firstOrNull()?.ticket
            when {
                !keepsInbox(version) -> InboxList()
                ticket == null -> InboxList(available = true)
                else -> {
                    val (listed, kept) = rows.mapNotNull { it.episode }.partition { it.listed }
                    val snapshot = InboxSnapshot(ticket, listed.map { it.toEpisode() })
                    InboxList(available = true, loaded = true, visibleInbox(snapshot, known.copy(kept = kept.map { it.toEpisode() })))
                }
            }
        }.distinctUntilChanged()
    }

    private fun List<InboxQueueRow>.episodes(place: String): Set<Int> = filter { it.place == place }.mapTo(HashSet()) { it.episodeId }

    suspend fun visible(): List<Int> = observe().first().episodes.map { it.episodeId }

    // --- The server's list ---

    /**
     * Replaces the list with an answer asked for at [ticket]. Refused when a newer one is already here or
     * when the database went to another account during the request.
     */
    suspend fun observeInbox(ticket: Long, accountFingerprint: String, episodes: List<InboxEpisode>): Boolean = database.withTransaction {
        if (sync.quarantined || sync.account()?.fingerprint != accountFingerprint) return@withTransaction false
        val previous = dao.state()?.observedTicket ?: 0L
        // Newer than the counter itself: asked for before the database was cleared.
        if (ticket <= previous || ticket > sync.currentCounter()) return@withTransaction false
        val listed = episodes.mapTo(HashSet()) { it.episodeId }
        // What only the answer before this one did not know. Marks it settles stay until the next, or a
        // screen that got their removal first would show the episode for a moment.
        dao.trimDismissals(previous, KEPT_DISMISSALS)
        dao.deleteSavesKnownTo(previous)
        dao.deleteUnqueuedKnownTo(previous)
        // An undo, a removal from Up Next or «Not listening» taken back may still bring these back, with or without a network.
        val undoable = dao.dismissals().mapTo(HashSet()) { it.episodeId } +
            hiddenDao.all().map { it.episodeId } +
            dao.queueRows().filter { it.place != "GONE" || it.counter > ticket }.map { it.episodeId }
        val kept = dao.episodes().filter { it.episodeId !in listed && it.episodeId in undoable }.map { it.copy(listed = false) }
        dao.clearEpisodes()
        dao.insertEpisodes(kept + episodes.map { it.toEntity() })
        dao.upsertState(InboxStateEntity(observedTicket = ticket))
        true
    }

    suspend fun isLoaded(): Boolean = dao.state() != null

    /** Whether the list here was asked for before [counter]. */
    internal suspend fun isOlderThan(counter: Long): Boolean = dao.state()?.let { it.observedTicket < counter } == true

    // --- Dismissing and putting back ---

    /** Takes the episodes out of the inbox; false when nothing was written. */
    suspend fun dismiss(episodeIds: Collection<Int>): Boolean = choose(episodeIds, true)

    suspend fun restore(episodeIds: Collection<Int>): Boolean = choose(episodeIds, false)

    private suspend fun choose(episodeIds: Collection<Int>, dismissed: Boolean): Boolean = database.withTransaction {
        val ids = episodeIds.filter { it > 0 }.distinct()
        if (sync.quarantined || ids.isEmpty()) return@withTransaction false
        val counter = sync.nextCounter()
        dao.upsertDismissals(
            ids.map { InboxDismissalEntity(it, dismissed, dirty = true, intentCounter = counter, confirmedCounter = 0) },
        )
        true
    }

    suspend fun pendingDismissals(): List<InboxDismissalEntity> = dao.pendingDismissals()

    suspend fun confirmDismissals(sent: List<InboxDismissalEntity>, generation: Int) = database.withTransaction {
        if (generation != sync.databaseGeneration) return@withTransaction
        val counter = sync.nextCounter()
        sent.forEach { dao.confirmDismissal(it.episodeId, it.intentCounter, counter) }
    }

    /** The server refused for good: its own list counts again. */
    suspend fun dropDismissals(sent: List<InboxDismissalEntity>) = database.withTransaction {
        sent.forEach { dao.deleteDismissalIfCurrent(it.episodeId, it.intentCounter) }
    }

    // --- Podcasts kept out of the inbox ---

    /** Whether the podcast's episodes come to the inbox; null while the server was not asked. */
    fun observePodcast(podcastId: Int): Flow<Boolean?> = dao.observePodcast(podcastId).map { it?.shown }.distinctUntilChanged()

    suspend fun choosePodcast(podcastId: Int, shown: Boolean): Boolean = database.withTransaction {
        if (sync.quarantined || podcastId <= 0) return@withTransaction false
        dao.upsertPodcast(PodcastInboxEntity(podcastId, shown, dirty = true, intentCounter = sync.nextCounter(), confirmedCounter = 0))
        true
    }

    suspend fun pendingCount(): Int = pendingDismissals().size + pendingPodcasts().size

    /** Those of [pendingCount] this server can take: the rest must not keep a worker retrying. */
    suspend fun deliverableCount(): Int = if (keepsInbox(sync.serverVersion())) pendingCount() else 0

    suspend fun pendingPodcast(podcastId: Int): PodcastInboxEntity? = dao.podcast(podcastId)?.takeIf { it.dirty }

    suspend fun pendingPodcasts(): List<PodcastInboxEntity> = dao.pendingPodcasts()

    suspend fun confirmPodcast(sent: PodcastInboxEntity, generation: Int) = database.withTransaction {
        if (generation != sync.databaseGeneration) return@withTransaction
        dao.confirmPodcast(sent.podcastId, sent.intentCounter, sync.nextCounter())
    }

    suspend fun dropPodcast(sent: PodcastInboxEntity) = dao.deletePodcastIfCurrent(sent.podcastId, sent.intentCounter)

    suspend fun observePodcastInbox(ticket: Long, accountFingerprint: String, podcastId: Int, shown: Boolean): Boolean = database.withTransaction {
        if (sync.quarantined || sync.account()?.fingerprint != accountFingerprint) return@withTransaction false
        val row = dao.podcast(podcastId)
        if (row != null && (row.dirty || ticket <= row.confirmedCounter)) return@withTransaction false
        dao.upsertPodcast(PodcastInboxEntity(podcastId, shown, dirty = false, intentCounter = row?.intentCounter ?: 0, confirmedCounter = ticket))
        true
    }

    // --- What other actions mean for the inbox (called inside their transactions) ---

    internal suspend fun onSaveConfirmed(episodeId: Int, saved: Boolean, counter: Long) {
        if (saved) dao.upsertSave(InboxSaveEntity(episodeId, counter)) else dao.deleteSave(episodeId)
    }

    /** [episodeIds] were in the server's queue and are not any more, because of what was done here. */
    internal suspend fun onQueueLeft(episodeIds: Collection<Int>, counter: Long) {
        if (episodeIds.isNotEmpty()) dao.upsertUnqueued(episodeIds.map { InboxUnqueuedEntity(it, counter) })
    }

    /** Whether an episode came back from Up Next and the last answer was asked for before that. */
    suspend fun missesUnqueued(): Boolean = dao.unqueuedMissing() > 0

    /** «Not listening» sets or drops the server's dismissal itself, so an earlier choice is settled (§7.1). */
    internal suspend fun forgetDismissal(episodeId: Int) = dao.deleteDismissal(episodeId)

    /** Whether the episode was dismissed after the choice numbered [counter]. */
    suspend fun dismissedSince(episodeId: Int, counter: Long): Boolean =
        dao.dismissal(episodeId)?.let { it.dismissed && it.intentCounter > counter } == true

    /** An answer asked for before the removal still lists the podcast's episodes. */
    internal suspend fun onPodcastRemoved(podcastId: Int, counter: Long) {
        if (podcastId > 0) dao.upsertPodcast(PodcastInboxEntity(podcastId, shown = false, dirty = false, intentCounter = 0, confirmedCounter = counter))
    }

    /** Merged ids (PinePods 0.9.1+): the newer choice wins, the list keeps one row. */
    internal suspend fun remap(aliases: Map<Int, Int>) {
        val rows = dao.episodes().associateBy { it.episodeId }
        aliases.forEach { (old, new) ->
            rows[old]?.let { row ->
                dao.deleteEpisode(old)
                if (new !in rows) dao.insertEpisodes(listOf(row.copy(episodeId = new)))
            }
            dao.dismissal(old)?.let { previous ->
                dao.deleteDismissal(old)
                val current = dao.dismissal(new)
                if (current == null || previous.intentCounter > current.intentCounter) dao.upsertDismissals(listOf(previous.copy(episodeId = new)))
            }
            dao.save(old)?.let { previous ->
                dao.deleteSave(old)
                dao.upsertSave(InboxSaveEntity(new, maxOf(previous.confirmedCounter, dao.save(new)?.confirmedCounter ?: 0L)))
            }
            dao.unqueued(old)?.let { previous ->
                dao.deleteUnqueued(old)
                dao.upsertUnqueued(listOf(InboxUnqueuedEntity(new, maxOf(previous.confirmedCounter, dao.unqueued(new)?.confirmedCounter ?: 0L))))
            }
        }
    }

    private companion object {
        /** Delivered choices remembered for «Undo» after a newer answer; far more than one "clear all". */
        const val KEPT_DISMISSALS = 2_000
    }
}

private fun InboxEpisode.toEntity() = InboxEpisodeEntity(
    episodeId = episodeId,
    podcastId = podcastId,
    title = entry.episodeTitle,
    podcastName = entry.podcastName,
    artworkUrl = entry.artworkUrl,
    mediaUrl = entry.mediaUrl,
    durationSeconds = entry.durationSeconds,
    description = entry.description,
    publishedAt = entry.publishedAt,
    listed = true,
)

private fun InboxEpisodeEntity.toEpisode() = InboxEpisode(
    podcastId,
    QueueListEntry(
        episodeId = episodeId,
        queuePosition = 0,
        episodeTitle = title,
        podcastName = podcastName,
        artworkUrl = artworkUrl,
        mediaUrl = mediaUrl,
        durationSeconds = durationSeconds,
        listenDurationSeconds = null,
        completed = false,
        description = description,
        publishedAt = publishedAt,
        downloaded = false,
        refreshedAtEpochMs = null,
    ),
)
