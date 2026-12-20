package com.example.mmtv.repository

import com.example.mmtv.api.SessionManager
import com.example.mmtv.database.CategorySync
import com.example.mmtv.model.MediaType
import com.example.mmtv.model.Series
import com.google.gson.Gson
import java.sql.DriverManager
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class CatalogResumeTest {
    @Test fun onlyIncompleteOrExpiredCategoriesAreDueAcrossRestarts() {
        val now = 40 * RefreshPolicy.HOUR
        val ids = setOf("empty", "old", "new")
        val stamps = mapOf("empty" to now, "old" to now - 23 * RefreshPolicy.HOUR)
        for (type in listOf(MediaType.MOVIE, MediaType.SERIES)) {
            assertEquals(setOf("new"), remainingCategories(type, ids, stamps, 0, now))
            assertEquals(setOf("old", "new"), remainingCategories(type, ids, stamps, now - 1, now))
            assertEquals(setOf("old", "new"), remainingCategories(type, ids, stamps, 0, now + RefreshPolicy.HOUR))
        }
        assertEquals(setOf("old", "new"), remainingCategories(MediaType.LIVE, ids, stamps, 0, now))
    }

    @Test fun badMetadataDoesNotPoisonOtherRowsOrMasqueradeAsEmpty() {
        val rows = Gson().fromJson("""[
            {"series_id":1,"name":"A","category_id":"7","num":{},"rating":[]},
            {"series_id":2,"name":"","category_id":"7"},
            {"series_id":3,"name":"B","category_id":"8"},
            {"series_id":4,"name":"C"},{"series_id":4,"name":"D"},null
        ]""", Array<Series?>::class.java).toList()
        assertEquals(listOf(1), verifiedSeries(rows, "7").map { it.seriesId })
        assertTrue(verifiedSeries(emptyList(), "7").isEmpty())
        assertThrows(CatalogMetadataError::class.java) { verifiedSeries(rows.drop(1), "7") }
    }

    @Test fun roomMigrationKeepsLegacyRowsAndEmptyCheckpointsAndRollsBackConflicts() {
        Class.forName("org.sqlite.JDBC")
        DriverManager.getConnection("jdbc:sqlite::memory:").use { db ->
            db.createStatement().use { sql ->
                sql.execute("""CREATE TABLE media_items(type TEXT,id INTEGER,categoryId TEXT,
                    categoryName TEXT,categoryOrder INTEGER, PRIMARY KEY(id,type))""")
                sql.execute("INSERT INTO media_items VALUES ('SERIES',1,'a','A',0),('SERIES',2,'b','B',1)")
                sql.execute(CategorySync.CREATE)
                sql.execute("INSERT INTO category_sync VALUES ('SERIES','a','A',1,0,0),('SERIES','c','C',1,2,1)")
                sql.execute("BEGIN")
                sql.execute("DELETE FROM media_items WHERE categoryId='a'")
                assertThrows(java.sql.SQLException::class.java) {
                    sql.execute("INSERT INTO media_items VALUES ('SERIES',2,'a','A',0)")
                }
                sql.execute("ROLLBACK")
                val ids = mutableListOf<String>()
                sql.executeQuery(CategorySync.CATEGORIES.replace(":type", "'SERIES'")).use {
                    while (it.next()) ids.add(it.getString(1))
                }
                assertEquals(listOf("a", "b", "c"), ids)
                sql.executeQuery("SELECT count(*) FROM media_items").use { assertTrue(it.next()); assertEquals(2, it.getInt(1)) }
            }
        }
    }

    @Test fun cancelledChildResumesAfterPlaybackAndCooldownOnly() = runBlocking {
        var playing = false
        var limited = false
        val entered = CompletableDeferred<Job>()
        val waiting = CompletableDeferred<Unit>()
        var attempts = 0
        val sync = async {
            resumableSync({ true }, { playing }, { if (limited) 1L else 0L }, {
                if (attempts > 0) waiting.complete(Unit)
            }) { resuming ->
                attempts++
                if (!resuming) {
                    entered.complete(currentCoroutineContext().job)
                    awaitCancellation()
                }
                "complete"
            }
        }
        withTimeout(3000) {
            val child = entered.await()
            playing = true
            limited = true
            child.cancel(SessionManager.PlaybackPriority())
            waiting.await()
            assertEquals(1, attempts)
            playing = false
            delay(300)
            assertEquals(1, attempts)
            limited = false
            assertEquals("complete", sync.await())
            assertEquals(2, attempts)
        }
    }

    @Test fun serverChangeCancellationCannotRestartOldCatalog() = runBlocking {
        var calls = 0
        val sync = launch {
            resumableSync({ true }, { false }, { 0L }, {}) {
                calls++
                throw CancellationException("Server change")
            }
        }
        sync.join()
        assertTrue(sync.isCancelled)
        assertEquals(1, calls)
    }
}
