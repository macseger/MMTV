package com.example.mmtv.database

import androidx.room.*
import com.example.mmtv.model.ContentIdentity
import com.example.mmtv.model.MediaType
import com.example.mmtv.model.identity

@Dao
interface MediaDao {
    // One read-only statement keeps all four diagnostic counts in the same snapshot.
    @Query("SELECT (SELECT COUNT(*) FROM media_items) AS mediaItems, (SELECT COUNT(*) FROM epg_listings) AS epgListings, (SELECT COUNT(*) FROM channel_metadata) AS channelMetadata, (SELECT COUNT(*) FROM picons) AS picons")
    suspend fun getDiagnosticCounts(): DiagnosticCounts

    @Query("SELECT * FROM media_items WHERE LOWER(title) LIKE LOWER(:query)")
    suspend fun searchMedia(query: String): List<MediaEntity>

    @Query("SELECT * FROM category_sync WHERE type=:type")
    suspend fun checkpoints(type: MediaType): List<CategorySync>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun checkpoint(value: CategorySync)

    @Query("DELETE FROM category_sync WHERE type=:type AND categoryId=:id")
    suspend fun forgetCategory(type: MediaType, id: String)

    @Query("DELETE FROM media_items WHERE type=:type AND categoryId=:id")
    suspend fun deleteCategory(type: MediaType, id: String)

    @Transaction
    suspend fun pruneCategories(type: MediaType, selected: Set<String>) {
        getCategoriesByType(type).mapNotNull { it.categoryId }.filterNot(selected::contains).forEach {
            deleteCategory(type, it)
            forgetCategory(type, it)
        }
    }

    // ABORT on a primary-key collision with another category. REPLACE would silently
    // remove a row from an unrelated, possibly still unrefreshed category.
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertCategory(items: List<MediaEntity>)

    @Query(FavoriteStorage.PROJECT + " AND categoryId=:id")
    suspend fun projectCategory(type: MediaType, id: String)

    @Transaction
    suspend fun publishCategory(value: CategorySync, items: List<MediaEntity>) {
        val type = value.type
        val id = value.categoryId
        require(items.all { it.type == type && it.categoryId == id && it.identity().usable() && !it.isFavorite })
        require(value.emptyResponse == items.isEmpty())
        // One unexpected [] must not erase a working snapshot. Confirm on the
        // next scheduled or manual refresh, never with an immediate retry.
        if (items.isNotEmpty() || checkpoints(type).any { it.categoryId == id && it.emptyResponse }) {
            deleteCategory(type, id)
            insertCategory(items)
            projectCategory(type, id)
        }
        checkpoint(value)
    }

    @Query("SELECT * FROM media_items WHERE type = :type AND categoryId IN (:categoryIds) AND LOWER(title) LIKE LOWER(:query) LIMIT :limit")
    suspend fun searchMediaByType(
        query: String,
        type: com.example.mmtv.model.MediaType,
        categoryIds: List<String>,
        limit: Int
    ): List<MediaEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<MediaEntity>)

    @Query("DELETE FROM media_items")
    suspend fun clearAll()

    @Query("SELECT COUNT(*) FROM media_items WHERE type = :type")
    suspend fun getCountByType(type: com.example.mmtv.model.MediaType): Int

    @Query("SELECT * FROM media_items WHERE type = :type ORDER BY categoryOrder ASC, itemOrder ASC")
    suspend fun getMediaByType(type: com.example.mmtv.model.MediaType): List<MediaEntity>

    @Query("SELECT id, epgId FROM media_items WHERE type = :type AND (isFavorite = 1 OR categoryId IN (:categoryIds))")
    suspend fun getEpgScopeRows(type: com.example.mmtv.model.MediaType, categoryIds: List<String>): List<EpgScopeRow>

    @Query(CategorySync.CATEGORIES)
    suspend fun getCategoriesByType(type: com.example.mmtv.model.MediaType): List<CategorySimple>

    @Query("SELECT * FROM media_items WHERE type = :type AND categoryId = :catId ORDER BY itemOrder ASC")
    suspend fun getMediaByCategoryId(type: com.example.mmtv.model.MediaType, catId: String): List<MediaEntity>

    @Query("SELECT * FROM media_items WHERE isFavorite = 1 ORDER BY favoriteDate DESC")
    suspend fun getFavorites(): List<MediaEntity>

    @Query("UPDATE media_items SET isFavorite = :isFav, favoriteDate = :favDate WHERE id = :id AND type = :type")
    suspend fun updateFavoriteWithDate(id: Int, type: com.example.mmtv.model.MediaType, isFav: Boolean, favDate: Long)

    @Query("UPDATE media_items SET resolvedIcon = :icon WHERE id = :id AND type = :type")
    suspend fun updateResolvedIcon(id: Int, type: com.example.mmtv.model.MediaType, icon: String?)

    @Query("SELECT * FROM media_items WHERE id = :id AND type = :type LIMIT 1")
    suspend fun getMediaById(id: Int, type: com.example.mmtv.model.MediaType): MediaEntity?

    @Query("SELECT * FROM saved_favorites ORDER BY favoriteDate")
    suspend fun savedFavorites(): List<SavedFavorite>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveFavorites(entries: List<SavedFavorite>)

    @Delete
    suspend fun removeFavorites(entries: List<SavedFavorite>)

    @Query("DELETE FROM saved_favorites")
    suspend fun deleteFavoriteRecords()

    @Query("UPDATE media_items SET isFavorite = 0, favoriteDate = 0 WHERE type = :type")
    suspend fun clearFavoriteFlags(type: MediaType)

    @Query(FavoriteStorage.PROJECT)
    suspend fun projectFavorites(type: MediaType)

    @Transaction
    suspend fun clearAllFavorites() {
        deleteFavoriteRecords()
        MediaType.entries.forEach { clearFavoriteFlags(it) }
    }

    @Transaction
    suspend fun toggleFavorite(expected: ContentIdentity): Boolean? {
        val item = getMediaById(expected.id, expected.type) ?: return null
        if (!expected.usable() || item.identity() != expected) return null
        val date = if (item.isFavorite) 0L else System.currentTimeMillis()
        val entry = SavedFavorite(expected, date)
        if (item.isFavorite) removeFavorites(listOf(entry)) else saveFavorites(listOf(entry))
        updateFavoriteWithDate(item.id, item.type, !item.isFavorite, date)
        return !item.isFavorite
    }

    @Transaction
    suspend fun updateLiveFavorites(visible: Set<ContentIdentity>, selected: List<ContentIdentity>) {
        require(visible.all { it.type == MediaType.LIVE })
        val saved = savedFavorites()
        val ordered = FavoriteStorage.ordered(saved, visible, selected, System.currentTimeMillis())
        val retained = selected.toSet()
        removeFavorites(saved.filter { it.content in visible && it.content !in retained })
        saveFavorites(ordered)
        clearFavoriteFlags(MediaType.LIVE)
        projectFavorites(MediaType.LIVE)
    }

    @Transaction
    suspend fun importFavorites(entries: List<SavedFavorite>) {
        saveFavorites(entries)
        MediaType.entries.forEach { projectFavorites(it) }
    }

    @Query("SELECT * FROM media_items WHERE type != 'LIVE' ORDER BY addedDate DESC LIMIT 10")
    suspend fun getRecentlyAdded(): List<MediaEntity>

    @Query("DELETE FROM media_items WHERE type = :type")
    suspend fun deleteByType(type: com.example.mmtv.model.MediaType)

    @Transaction
    suspend fun replaceTypePreservingFavorites(type: com.example.mmtv.model.MediaType, items: List<MediaEntity>) {
        require(items.all { it.type == type && it.identity().usable() })
        require(items.distinctBy { it.id }.size == items.size)
        deleteByType(type)
        insertAll(items.map { if (it.isFavorite) it.copy(isFavorite = false, favoriteDate = 0) else it })
        projectFavorites(type)
    }

    // EPG Operations
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEpg(listings: List<EpgEntity>)

    @Query("SELECT DISTINCT epgId FROM epg_listings WHERE stopTimestamp > :currentTime")
    suspend fun getEpgIdsWithListings(currentTime: Long): List<String>

    @Query("DELETE FROM epg_listings WHERE stopTimestamp < :currentTime")
    suspend fun deleteOldEpg(currentTime: Long)

    @Query("SELECT * FROM epg_listings WHERE epgId = :epgId AND stopTimestamp > :currentTime AND startTimestamp < :endLimit ORDER BY startTimestamp ASC")
    suspend fun getEpgForChannelWithLimit(epgId: String, currentTime: Long, endLimit: Long): List<EpgEntity>

    @Query("SELECT * FROM epg_listings WHERE epgId IN (:epgIds) AND stopTimestamp > :currentTime AND startTimestamp < :endLimit ORDER BY epgId, startTimestamp ASC")
    suspend fun getEpgForChannelsWithLimit(epgIds: List<String>, currentTime: Long, endLimit: Long): List<EpgEntity>

    @Query("SELECT * FROM epg_listings WHERE (epgId = :epgId OR epgId LIKE '%' || :nameNoSpaces || '%' OR :nameNoSpaces LIKE '%' || epgId || '%' OR channelName LIKE '%' || :name || '%' OR :name LIKE '%' || channelName || '%') AND stopTimestamp > :currentTime AND startTimestamp < :endLimit GROUP BY startTimestamp ORDER BY startTimestamp ASC LIMIT 50")
    suspend fun findEpgByFuzzyName(name: String, nameNoSpaces: String, epgId: String?, currentTime: Long, endLimit: Long): List<EpgEntity>

    @Query("SELECT icon FROM channel_metadata WHERE epgId = :epgId LIMIT 1")
    suspend fun getIconByEpgId(epgId: String): String?

    @Query("SELECT icon FROM channel_metadata WHERE (displayName LIKE '%' || :name || '%' OR displayName LIKE '%' || :nameNoSpaces || '%' OR epgId LIKE '%' || :name || '%' OR epgId LIKE '%' || :nameNoSpaces || '%') LIMIT 1")
    suspend fun findIconByFuzzyName(name: String, nameNoSpaces: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChannels(channels: List<ChannelEntity>)

    @Query("SELECT COUNT(*) FROM epg_listings")
    suspend fun getEpgCount(): Int

    @Query("DELETE FROM epg_listings WHERE epgId = :epgId")
    suspend fun deleteEpgForId(epgId: String)

    @Query("DELETE FROM channel_metadata")
    suspend fun clearChannelMetadata()

    @Transaction
    suspend fun replaceChannelEpg(epgId: String, listings: List<EpgEntity>) {
        deleteEpgForId(epgId)
        insertEpg(listings)
    }

    @Query("DELETE FROM epg_listings")
    suspend fun clearEpg()

    // Picon Operations
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPicons(picons: List<PiconEntity>)

    @Query("SELECT * FROM picons WHERE name = :name LIMIT 1")
    suspend fun getPiconByName(name: String): PiconEntity?

    @Query("SELECT * FROM picons")
    suspend fun getAllPicons(): List<PiconEntity>

    @Query("DELETE FROM picons")
    suspend fun clearPicons()
}

data class CategorySimple(
    val categoryId: String?,
    val categoryName: String?
)

data class DiagnosticCounts(
    val mediaItems: Long,
    val epgListings: Long,
    val channelMetadata: Long,
    val picons: Long
)

data class EpgScopeRow(
    val id: Int,
    val epgId: String?
)
