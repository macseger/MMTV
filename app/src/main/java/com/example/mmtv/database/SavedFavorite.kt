package com.example.mmtv.database

import androidx.room.Embedded
import androidx.room.Entity
import com.example.mmtv.model.ContentIdentity

// No foreign key to media_items: a refresh may remove every row from the catalog.
@Entity(tableName = "saved_favorites", primaryKeys = [
    "type", "id", "title", "categoryId", "categoryName", "epgId", "extension", "movieAdded"
])
data class SavedFavorite(@Embedded val content: ContentIdentity, val favoriteDate: Long)

internal object FavoriteStorage {
    const val CREATE = """CREATE TABLE IF NOT EXISTS saved_favorites (
        type TEXT NOT NULL, id INTEGER NOT NULL, title TEXT NOT NULL,
        categoryId TEXT NOT NULL, categoryName TEXT NOT NULL, epgId TEXT NOT NULL,
        extension TEXT NOT NULL, movieAdded INTEGER NOT NULL, favoriteDate INTEGER NOT NULL,
        PRIMARY KEY(type,id,title,categoryId,categoryName,epgId,extension,movieAdded))"""

    const val IMPORT = """INSERT OR IGNORE INTO saved_favorites
        (type,id,title,categoryId,categoryName,epgId,extension,movieAdded,favoriteDate)
        SELECT type,id,title,ifnull(categoryId,''),ifnull(categoryName,''),ifnull(epgId,''),
        ifnull(extension,''),CASE WHEN type='MOVIE' THEN addedDate ELSE 0 END,favoriteDate
        FROM media_items WHERE isFavorite=1"""

    // The catalog flags are just a read-optimized projection. Never project an unknown title.
    const val PROJECT = """UPDATE media_items SET isFavorite=1,
        favoriteDate=(SELECT f.favoriteDate FROM saved_favorites f WHERE
            f.type=media_items.type AND f.id=media_items.id AND f.title=media_items.title
            AND f.categoryId=ifnull(media_items.categoryId,'')
            AND f.categoryName=ifnull(media_items.categoryName,'')
            AND f.epgId=ifnull(media_items.epgId,'') AND f.extension=ifnull(media_items.extension,'')
            AND f.movieAdded=CASE WHEN media_items.type='MOVIE' THEN media_items.addedDate ELSE 0 END)
        WHERE type=:type AND id>0 AND trim(title) NOT IN ('','Okänd') AND trim(categoryId)!=''
        AND EXISTS (SELECT 1 FROM saved_favorites f WHERE
            f.type=media_items.type AND f.id=media_items.id AND f.title=media_items.title
            AND f.categoryId=ifnull(media_items.categoryId,'')
            AND f.categoryName=ifnull(media_items.categoryName,'')
            AND f.epgId=ifnull(media_items.epgId,'') AND f.extension=ifnull(media_items.extension,'')
            AND f.movieAdded=CASE WHEN media_items.type='MOVIE' THEN media_items.addedDate ELSE 0 END)"""

    // Reuse visible order slots so hidden favorites retain their place when they return.
    fun ordered(saved: List<SavedFavorite>, visible: Set<ContentIdentity>, selected: List<ContentIdentity>,
                now: Long): List<SavedFavorite> {
        require(selected.distinct().size == selected.size && selected.all { it in visible && it.usable() })
        val slots = saved.filter { it.content in visible }.map { it.favoriteDate }.sorted()
        val end = maxOf(now, (saved.maxOfOrNull { it.favoriteDate } ?: 0L) + 1)
        return selected.mapIndexed { i, content -> SavedFavorite(content, slots.getOrNull(i) ?: end + i) }
    }
}
