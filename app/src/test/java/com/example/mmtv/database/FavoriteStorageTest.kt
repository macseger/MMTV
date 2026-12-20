package com.example.mmtv.database

import com.example.mmtv.model.*
import org.junit.Assert.*
import org.junit.Test
import java.sql.DriverManager
import java.sql.Statement

class FavoriteStorageTest {
    private fun account(test: Statement.() -> Unit) {
        Class.forName("org.sqlite.JDBC")
        DriverManager.getConnection("jdbc:sqlite::memory:").use { db ->
            db.createStatement().use {
                it.execute("""CREATE TABLE media_items(type TEXT,id INTEGER,title TEXT,categoryId TEXT,
                    categoryName TEXT,epgId TEXT,extension TEXT,addedDate INTEGER,isFavorite INTEGER,favoriteDate INTEGER)""")
                it.test()
            }
        }
    }

    private fun Statement.migrate() {
        execute(FavoriteStorage.CREATE)
        execute(FavoriteStorage.IMPORT)
    }

    private fun Statement.number(query: String) = executeQuery(query).use { it.next(); it.getLong(1) }

    @Test fun rollbackRetryAndCategoryReselectionRetainOrderAndRejectReusedIds() {
        account {
            execute("INSERT INTO media_items VALUES ('LIVE',1,'A','7','News',NULL,NULL,0,1,20),('LIVE',2,'B','7','News',NULL,NULL,0,1,10)")
            execute("BEGIN")
            migrate()
            execute("ROLLBACK")
            assertEquals(2L, number("SELECT sum(isFavorite) FROM media_items"))
            migrate()
            migrate()
            execute("DELETE FROM media_items")
            assertEquals(2L, number("SELECT count(*) FROM saved_favorites"))
            execute("INSERT INTO media_items VALUES ('LIVE',1,'New','7','News',NULL,NULL,0,0,0),('MOVIE',2,'B','7','News',NULL,NULL,0,0,0)")
            fun project(type: String) { execute(FavoriteStorage.PROJECT.replace(":type", "'$type'")) }
            project("LIVE")
            project("MOVIE")
            assertEquals(0L, number("SELECT sum(isFavorite) FROM media_items"))
            execute("UPDATE media_items SET title='A' WHERE id=1")
            execute("UPDATE media_items SET type='LIVE' WHERE id=2")
            project("LIVE")
            assertEquals(2L, number("SELECT sum(isFavorite) FROM media_items"))
            assertEquals(2L, number("SELECT id FROM media_items ORDER BY favoriteDate LIMIT 1"))
            assertEquals(20L, number("SELECT favoriteDate FROM media_items WHERE id=1"))
            account {
                migrate()
                assertEquals(0L, number("SELECT count(*) FROM saved_favorites"))
            }
        }
    }

    private val a = ContentIdentity(MediaType.LIVE, 1, "A", "7", "News", "", "", 0)

    @Test fun hiddenFavoriteKeepsItsSlotDuringVisibleReordering() {
        val b = a.copy(id = 2)
        val c = a.copy(id = 3)
        val saved = listOf(SavedFavorite(a, 10), SavedFavorite(b, 20), SavedFavorite(c, 30))
        assertEquals(listOf(SavedFavorite(c, 10), SavedFavorite(a, 30)),
            FavoriteStorage.ordered(saved, setOf(a, c), listOf(c, a), 100))
    }

    @Test fun positionsRequireContentAndEpisodeIdentity() {
        val film = a.copy(type = MediaType.MOVIE)
        assertNotNull(film.playbackKey())
        assertNotEquals(film.playbackKey(), film.copy(title = "Other").playbackKey())
        assertNotEquals(film.playbackKey(), film.copy(movieAdded = 8).playbackKey())
        val series = a.copy(type = MediaType.SERIES)
        val episode = Episode("1", "Pilot", null, 1, null, 1)
        assertNotNull(series.playbackKey(episode))
        assertNotEquals(series.playbackKey(episode), series.playbackKey(episode.copy(title = "Other")))
        assertNotEquals(series.playbackKey(episode), series.copy(id = 2).playbackKey(episode))
        assertNull(series.playbackKey(episode.copy(title = null)))
    }
}
