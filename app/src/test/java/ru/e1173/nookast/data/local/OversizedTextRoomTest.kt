package ru.e1173.nookast.data.local

import android.app.Application
import android.content.Context
import androidx.room.Room
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Crash of 1.2.6 (user, 27.11.2026): "Couldn't read row 197, col 0 from CursorWindow" in
 * observeEpisodes. One cached episode had show notes larger than a CursorWindow (2 MB), so the
 * podcast screen could never read its episode list. Without the cleanup this read throws
 * SQLiteBlobTooBigException here (checked 5.12.2026).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class OversizedTextRoomTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val opened = mutableListOf<SyncDatabase>()

    @After
    fun tearDown() {
        opened.forEach(SyncDatabase::close)
        context.deleteDatabase(DATABASE)
        preferences().edit().clear().commit()
    }

    @Test
    fun theNextStartCutsAHugeStoredDescriptionSoThePodcastScreenReadsItsEpisodes() = runTest {
        // 1.2.6 stored the notes whole.
        val before = open()
        before.offlineCacheDao().upsertEpisodes(
            (0 until 250).map { index -> episodeRow(index, if (index == 197) HUGE_NOTES else "Notes $index") },
        )
        before.close()
        // 1.2.6 knew nothing of the one-time cleanup: the update starts without its mark.
        preferences().edit().clear().commit()

        val read = open().offlineCacheDao().observeEpisodes(7).first()

        assertEquals(250, read.size)
        assertTrue(read.all { it.description.length <= MAX_STORED_DESCRIPTION_CHARS })
        assertTrue(read.single { it.cacheKey == "rss:7:197" }.description.startsWith("<p>Tracklist</p>"))
    }

    private fun open(): SyncDatabase = Room.databaseBuilder(context, SyncDatabase::class.java, DATABASE)
        .allowMainThreadQueries()
        .addCallback(boundStoredTextsCallback(preferences()))
        .build()
        .also(opened::add)

    private fun preferences() = context.getSharedPreferences(STORED_TEXTS_PREFERENCES, Context.MODE_PRIVATE)

    private fun episodeRow(index: Int, description: String) = PodcastEpisodeCacheEntity(
        cacheKey = "rss:7:$index",
        podcastId = 7,
        pinePodsEpisodeId = null,
        guid = "guid-$index",
        source = PodcastCacheSource.RSS,
        title = "Episode $index",
        description = description,
        publishedAt = "2026-10-%02d".format(1 + index % 28),
        durationSeconds = 600,
        listenedSeconds = 0.0,
        completed = false,
        podcastName = "Podcast",
        artworkUrl = "",
        mediaUrl = "https://cdn.example/$index.mp3",
        downloaded = false,
        refreshedAtEpochMs = 0,
    )

    private companion object {
        const val DATABASE = "oversized-text-test.db"

        /** Show notes with an inline base64 picture, as some feeds publish them: about 3 MB. */
        val HUGE_NOTES = "<p>Tracklist</p><img src=\"data:image/png;base64," + "A".repeat(3_000_000) + "\"/><p>End</p>"
    }
}
