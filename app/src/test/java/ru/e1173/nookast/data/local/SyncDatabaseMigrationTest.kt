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

    private companion object {
        const val TEST_DATABASE = "sync-migration-test"
    }
}
