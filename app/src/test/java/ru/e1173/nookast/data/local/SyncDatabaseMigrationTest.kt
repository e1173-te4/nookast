package ru.e1173.nookast.data.local

import android.app.Application
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], application = Application::class)
class SyncDatabaseMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        SyncDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory(),
    )

    @Test
    fun migrationSixToSevenPreservesExistingDataAndCreatesDeferredIntentTable() {
        val databasePath = RuntimeEnvironment.getApplication()
            .getDatabasePath(TEST_DATABASE)
            .absolutePath
        helper.createDatabase(databasePath, 6).apply {
            execSQL(
                """
                INSERT INTO podcast_episode_cache (
                    cache_key, podcast_id, pinepods_episode_id, guid, source, title,
                    description, published_at, duration_seconds, listened_seconds,
                    completed, podcast_name, artwork_url, media_url, downloaded,
                    refreshed_at_epoch_ms
                ) VALUES (
                    'pinepods:42', 12, 42, 'guid', 'PINEPODS', 'Episode',
                    'Description', '2026-10-18', 120, 0, 0, 'Show', '', '', 0, 100
                )
                """.trimIndent(),
            )
            close()
        }

        helper.runMigrationsAndValidate(
            databasePath,
            7,
            true,
            SyncDatabase.MIGRATION_6_7,
        ).use { migrated ->
            migrated.query("SELECT COUNT(*) FROM podcast_episode_cache").use { cursor ->
                cursor.moveToFirst()
                assertEquals(1, cursor.getInt(0))
            }
            migrated.query(
                "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='deferred_episode_intents'",
            ).use { cursor ->
                cursor.moveToFirst()
                assertEquals(1, cursor.getInt(0))
            }
        }
    }

    /** BL-060: the update from 1.2.7 keeps what waits and adds an empty table. */
    @Test
    fun migrationTenToElevenKeepsWaitingChangesAndAddsLocalChoices() {
        val databasePath = RuntimeEnvironment.getApplication().getDatabasePath(TEST_DATABASE).absolutePath
        helper.createDatabase(databasePath, 10).apply {
            execSQL(
                "INSERT INTO saved_episode_outbox (episode_id, desired_saved, sequence, created_at_epoch_ms, " +
                    "attempt_count, next_attempt_at_epoch_ms) VALUES (42, 1, 7, 100, 0, 0)",
            )
            close()
        }

        helper.runMigrationsAndValidate(databasePath, 11, true, SyncDatabase.MIGRATION_10_11).use { migrated ->
            migrated.query("SELECT sequence, (SELECT COUNT(*) FROM local_choices) FROM saved_episode_outbox").use { cursor ->
                cursor.moveToFirst()
                assertEquals(7, cursor.getInt(0))
                assertEquals(0, cursor.getInt(1))
            }
        }
    }

    /** BL-071: the tables of «Not listening» start empty, what waits stays. */
    @Test
    fun migrationElevenToTwelveKeepsWaitingChangesAndAddsHiddenEpisodes() {
        val databasePath = RuntimeEnvironment.getApplication().getDatabasePath(TEST_DATABASE).absolutePath
        helper.createDatabase(databasePath, 11).apply {
            execSQL("INSERT INTO local_choices (episode_id, kind, counter) VALUES (42, 'QUEUE', 7)")
            close()
        }

        helper.runMigrationsAndValidate(databasePath, 12, true, SyncDatabase.MIGRATION_11_12).use { migrated ->
            migrated.query(
                "SELECT counter, (SELECT COUNT(*) FROM hidden_episodes), (SELECT COUNT(*) FROM hidden_label) FROM local_choices",
            ).use { cursor ->
                cursor.moveToFirst()
                assertEquals(listOf(7, 0, 0), listOf(cursor.getInt(0), cursor.getInt(1), cursor.getInt(2)))
            }
        }
    }

    /** BL-070: the tables of the inbox start empty, marks and waiting changes stay. */
    @Test
    fun migrationTwelveToThirteenKeepsHiddenEpisodesAndAddsTheInbox() {
        val databasePath = RuntimeEnvironment.getApplication().getDatabasePath(TEST_DATABASE).absolutePath
        helper.createDatabase(databasePath, 12).apply {
            execSQL("INSERT INTO hidden_episodes (episode_id, hidden, dirty, intent_counter, confirmed_counter) VALUES (42, 1, 1, 7, 0)")
            close()
        }

        helper.runMigrationsAndValidate(databasePath, 13, true, SyncDatabase.MIGRATION_12_13).use { migrated ->
            migrated.query("SELECT intent_counter, (SELECT COUNT(*) FROM inbox_state), (SELECT COUNT(*) FROM inbox_dismissals) FROM hidden_episodes").use { cursor ->
                cursor.moveToFirst()
                assertEquals(listOf(7, 0, 0), listOf(cursor.getInt(0), cursor.getInt(1), cursor.getInt(2)))
            }
        }
    }

    /** BL-064: a waiting place stays as it is; when it was made is unknown and stays unknown. */
    @Test
    fun migrationThirteenToFourteenKeepsWaitingPlacesAndInventsNoTime() {
        val databasePath = RuntimeEnvironment.getApplication().getDatabasePath(TEST_DATABASE).absolutePath
        helper.createDatabase(databasePath, 13).apply {
            execSQL(
                "INSERT INTO playback_progress (episode_id, position_ms, completed, cause, local_sequence, updated_at_epoch_ms, dirty, intent_kind, " +
                    "intent_counter, confirmed_counter, rewind_phase, max_sent_position_ms, migrated) " +
                    "VALUES (42, 90000, 0, 'PERIODIC', 1, 5, 1, 'PASSIVE', 7, 3, 0, 0, 0)",
            )
            close()
        }

        helper.runMigrationsAndValidate(databasePath, 14, true, SyncDatabase.MIGRATION_13_14).use { migrated ->
            migrated.query(
                "SELECT position_ms, dirty, intent_counter, listened_ms, " +
                    "observed_at_epoch_ms IS NULL AND observed_elapsed_ms IS NULL AND observed_boot IS NULL FROM playback_progress",
            ).use { cursor ->
                cursor.moveToFirst()
                assertEquals(listOf(90_000, 1, 7, 0, 1), (0..4).map(cursor::getInt))
            }
        }
    }

    /** BL-081: the table of labels starts empty, marks stay. */
    @Test
    fun migrationFourteenToFifteenKeepsHiddenEpisodesAndAddsLabels() {
        val databasePath = RuntimeEnvironment.getApplication().getDatabasePath(TEST_DATABASE).absolutePath
        helper.createDatabase(databasePath, 14).apply {
            execSQL("INSERT INTO hidden_episodes (episode_id, hidden, dirty, intent_counter, confirmed_counter) VALUES (42, 1, 1, 7, 0)")
            close()
        }

        helper.runMigrationsAndValidate(databasePath, 15, true, SyncDatabase.MIGRATION_14_15).use { migrated ->
            migrated.query("SELECT intent_counter, (SELECT COUNT(*) FROM episode_labels) FROM hidden_episodes").use { cursor ->
                cursor.moveToFirst()
                assertEquals(listOf(7, 0), listOf(cursor.getInt(0), cursor.getInt(1)))
            }
        }
    }

    /** From 1.2.8 straight to the version with timed places and labels. */
    @Test
    fun migrationThirteenToFifteenRunsBothSteps() {
        val databasePath = RuntimeEnvironment.getApplication().getDatabasePath(TEST_DATABASE).absolutePath
        helper.createDatabase(databasePath, 13).close()

        helper.runMigrationsAndValidate(databasePath, 15, true, SyncDatabase.MIGRATION_13_14, SyncDatabase.MIGRATION_14_15).close()
    }

    /** BL-080: a rename that waits goes on, with no text to look for. */
    @Test
    fun migrationFifteenToSixteenKeepsAWaitingRename() {
        val databasePath = RuntimeEnvironment.getApplication().getDatabasePath(TEST_DATABASE).absolutePath
        helper.createDatabase(databasePath, 15).apply {
            execSQL("INSERT INTO hidden_label (singleton_id, label_id, observed_ticket, name, rename_from) VALUES (1, NULL, 5, 'Second', 0)")
            close()
        }

        helper.runMigrationsAndValidate(databasePath, 16, true, SyncDatabase.MIGRATION_15_16).use { migrated ->
            migrated.query("SELECT name, rename_from, rename_from_names IS NULL FROM hidden_label").use { cursor ->
                cursor.moveToFirst()
                assertEquals(listOf("Second", "0", "1"), (0..2).map(cursor::getString))
            }
        }
    }

    private companion object {

        const val TEST_DATABASE = "sync-migration-test"
    }
}
