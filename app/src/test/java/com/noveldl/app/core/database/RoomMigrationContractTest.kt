package com.noveldl.app.core.database

import com.noveldl.app.core.database.entity.DownloadChapterStatus
import com.noveldl.app.core.database.entity.DownloadJobStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Characterization tests for the Room schema/migration contract.
 *
 * Full SQLite migration execution requires Android instrumentation or Robolectric; this JVM
 * test locks down the migration wiring and the status-string contract that all 5 DAOs and
 * the persisted schema depend on. (Plan 011)
 */
class RoomMigrationContractTest {

    @Test
    fun databaseVersionAndNameAreStable() {
        assertEquals("noveldl.db", NovelDlDatabase.DATABASE_NAME)
        // Version must match @Database(version = 5) in NovelDlDatabase.
        // The migration chain must cover every step from v1 to the current version.
        assertEquals(1, NovelDlDatabase.MIGRATION_1_2.startVersion)
        assertEquals(2, NovelDlDatabase.MIGRATION_1_2.endVersion)
        assertEquals(2, NovelDlDatabase.MIGRATION_2_3.startVersion)
        assertEquals(3, NovelDlDatabase.MIGRATION_2_3.endVersion)
        assertEquals(3, NovelDlDatabase.MIGRATION_3_4.startVersion)
        assertEquals(4, NovelDlDatabase.MIGRATION_3_4.endVersion)
        assertEquals(4, NovelDlDatabase.MIGRATION_4_5.startVersion)
        assertEquals(5, NovelDlDatabase.MIGRATION_4_5.endVersion)
    }

    @Test
    fun migrationChainIsContiguousFromV1ToV5() {
        val migrations = listOf(
            NovelDlDatabase.MIGRATION_1_2,
            NovelDlDatabase.MIGRATION_2_3,
            NovelDlDatabase.MIGRATION_3_4,
            NovelDlDatabase.MIGRATION_4_5,
        )
        migrations.zipWithNext().forEach { (a, b) ->
            assertEquals("Migration chain must be contiguous", a.endVersion, b.startVersion)
        }
        assertEquals(1, migrations.first().startVersion)
        assertEquals(5, migrations.last().endVersion)
    }

    @Test
    fun downloadJobStatusStoredValuesMatchDaoStringLiterals() {
        // DAO queries use raw string literals (e.g. 'RUNNING'); the enum names are the contract.
        assertEquals("QUEUED", DownloadJobStatus.QUEUED.name)
        assertEquals("RUNNING", DownloadJobStatus.RUNNING.name)
        assertEquals("PAUSED", DownloadJobStatus.PAUSED.name)
        assertEquals("PACKAGING", DownloadJobStatus.PACKAGING.name)
        assertEquals("COMPLETED", DownloadJobStatus.COMPLETED.name)
        assertEquals("FAILED", DownloadJobStatus.FAILED.name)
        assertEquals("CANCELLED", DownloadJobStatus.CANCELLED.name)
    }

    @Test
    fun downloadChapterStatusStoredValuesMatchDaoStringLiterals() {
        assertEquals("PENDING", DownloadChapterStatus.PENDING.name)
        assertEquals("DOWNLOADED", DownloadChapterStatus.DOWNLOADED.name)
        assertEquals("FAILED", DownloadChapterStatus.FAILED.name)
    }

    @Test
    fun downloadJobStatusFromStoredRoundTripsKnownValues() {
        DownloadJobStatus.entries.forEach { status ->
            assertEquals(status, DownloadJobStatus.fromStored(status.name))
            assertEquals(status, DownloadJobStatus.fromStored(status.name.lowercase()))
        }
    }

    @Test
    fun downloadChapterStatusFromStoredRoundTripsKnownValues() {
        DownloadChapterStatus.entries.forEach { status ->
            assertEquals(status, DownloadChapterStatus.fromStored(status.name))
            assertEquals(status, DownloadChapterStatus.fromStored(status.name.lowercase()))
        }
    }

    @Test
    fun downloadJobStatusNullDefaultsToFailed() {
        assertEquals(DownloadJobStatus.FAILED, DownloadJobStatus.fromStored(null))
    }

    @Test
    fun downloadChapterStatusNullDefaultsToPending() {
        assertEquals(DownloadChapterStatus.PENDING, DownloadChapterStatus.fromStored(null))
    }

    @Test
    fun activeAndTerminalJobStatusSetsAreDisjointAndMatchContract() {
        val active = DownloadJobStatus.entries.filter { it.isActive }.toSet()
        val terminal = DownloadJobStatus.entries.filter { it.isTerminal }.toSet()
        val resumable = DownloadJobStatus.entries.toSet() - active - terminal
        assertTrue(active.intersect(terminal).isEmpty())
        assertEquals(
            setOf(DownloadJobStatus.QUEUED, DownloadJobStatus.RUNNING, DownloadJobStatus.PACKAGING),
            active,
        )
        assertEquals(
            setOf(DownloadJobStatus.COMPLETED, DownloadJobStatus.CANCELLED),
            terminal,
        )
        assertEquals(
            setOf(DownloadJobStatus.PAUSED, DownloadJobStatus.FAILED),
            resumable,
        )
    }
}
