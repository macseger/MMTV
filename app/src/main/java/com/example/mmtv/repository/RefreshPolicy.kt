package com.example.mmtv.repository

import com.example.mmtv.model.MediaType

internal object RefreshPolicy {
    const val HOUR = 3_600_000L
    const val GUIDE = 3 * HOUR
    const val CATEGORIES = 24 * HOUR

    fun lifetime(type: MediaType) = if (type == MediaType.LIVE) HOUR else 24 * HOUR

    fun fresh(timestamp: Long, lifetime: Long, now: Long = System.currentTimeMillis()) =
        timestamp > 0 && now - timestamp in 0 until lifetime

    fun needsImport(selected: Set<String>, stored: Set<String>, owned: Boolean, fresh: Boolean) =
        if (selected.isEmpty()) stored.isNotEmpty()
        else !owned || !fresh || selected != stored
}

internal fun completeCategories(rows: List<com.example.mmtv.model.Category>, selected: Set<String>): Boolean {
    val ids = HashSet<String>()
    return rows.all { it.categoryId.isNotBlank() && it.categoryName.isNotBlank() && ids.add(it.categoryId) } &&
        ids.containsAll(selected)
}

internal fun remainingCategories(
    type: MediaType, selected: Set<String>, checked: Map<String, Long>,
    requested: Long, now: Long = System.currentTimeMillis()
): Set<String> = selected.filterTo(mutableSetOf()) { id ->
    val stamp = checked[id] ?: 0L
    stamp < requested || !RefreshPolicy.fresh(stamp, RefreshPolicy.lifetime(type), now)
}

internal class CatalogMetadataError : Exception()

internal fun verifiedSeries(
    rows: List<com.example.mmtv.model.Series?>, category: String
): List<com.example.mmtv.model.Series> {
    val valid = rows.filterNotNull().filter { item ->
        item.seriesId > 0 && !item.name.isNullOrBlank() && item.name != "Okänd" &&
            (item.categoryId.isNullOrBlank() || item.categoryId == "0" || item.categoryId == category)
    }
    val unique = valid.groupBy { it.seriesId }.values.mapNotNull { group ->
        group.first().takeIf { first -> group.all { it.name == first.name } }
    }
    if (rows.isNotEmpty() && unique.isEmpty()) throw CatalogMetadataError()
    return unique
}
