package com.example.mmtv.database

import androidx.room.Entity
import com.example.mmtv.model.MediaType

// Stored in the same account database and transaction as the category's rows.
@Entity(tableName = "category_sync", primaryKeys = ["type", "categoryId"])
data class CategorySync(
    val type: MediaType,
    val categoryId: String,
    val categoryName: String,
    val checkedAt: Long,
    val categoryOrder: Int,
    val emptyResponse: Boolean
) {
    companion object {
        const val CATEGORIES = """SELECT categoryId, categoryName FROM (
        SELECT categoryId, categoryName, categoryOrder FROM category_sync WHERE type=:type
        UNION ALL
        SELECT DISTINCT categoryId, categoryName, categoryOrder FROM media_items m WHERE type=:type
        AND NOT EXISTS (SELECT 1 FROM category_sync s WHERE s.type=m.type AND s.categoryId=m.categoryId)
        ) ORDER BY categoryOrder"""

        const val CREATE = """CREATE TABLE IF NOT EXISTS category_sync (
            type TEXT NOT NULL, categoryId TEXT NOT NULL, categoryName TEXT NOT NULL,
            checkedAt INTEGER NOT NULL, categoryOrder INTEGER NOT NULL, emptyResponse INTEGER NOT NULL,
            PRIMARY KEY(type,categoryId))"""
    }
}
