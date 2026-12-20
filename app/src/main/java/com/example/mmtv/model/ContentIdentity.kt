package com.example.mmtv.model

import com.example.mmtv.database.MediaEntity

// Scoped by the account's database / encrypted preferences. Provider IDs alone are reusable.
data class ContentIdentity(
    val type: MediaType, val id: Int, val title: String, val categoryId: String,
    val categoryName: String, val epgId: String, val extension: String, val movieAdded: Long
) {
    fun usable() = id > 0 && title.isNotBlank() && title != "Okänd" && categoryId.isNotBlank()

    // Length prefixes keep arbitrary provider titles and identifiers unambiguous.
    fun key(): String = encode(type.name, id, title, categoryId, categoryName, epgId, extension, movieAdded)

    fun playbackKey(episode: Episode? = null): String? {
        if (!usable()) return null
        if (type == MediaType.MOVIE && episode == null) return "v2-movie:" + key()
        if (type != MediaType.SERIES || episode == null || episode.id.isNullOrBlank() ||
            episode.title.isNullOrBlank()) return null
        return "v2-episode:" + key() + encode(episode.id, episode.title, episode.seasonNumber, episode.episodeNumber)
    }

    private fun encode(vararg fields: Any?) = fields.joinToString("") {
        val text = it?.toString().orEmpty()
        "${text.length}:$text"
    }
}

fun MediaEntity.identity() = ContentIdentity(type, id, title, categoryId.orEmpty(), categoryName.orEmpty(),
    epgId.orEmpty(), extension.orEmpty(), if (type == MediaType.MOVIE) addedDate else 0L)

fun MediaSource.identity() = ContentIdentity(type, id, catalogTitle ?: title.orEmpty(), categoryId.orEmpty(),
    categoryName.orEmpty(), epgId.orEmpty(), extension.orEmpty(), if (type == MediaType.MOVIE) addedDate else 0L)

fun MediaSource.playbackKey(episode: Episode? = null) = identity().playbackKey(episode)
