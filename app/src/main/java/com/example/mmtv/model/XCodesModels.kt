package com.example.mmtv.model

import com.google.gson.*
import com.google.gson.annotations.JsonAdapter
import com.google.gson.annotations.SerializedName
import java.lang.reflect.Type

private class XtreamArchiveFlagAdapter : JsonDeserializer<Boolean?> {
    override fun deserialize(json: JsonElement?, typeOfT: Type?, context: JsonDeserializationContext?): Boolean? {
        if (json == null || json.isJsonNull) return null
        if (json.isJsonPrimitive && json.asJsonPrimitive.isBoolean) return json.asBoolean

        val value = runCatching { json.asString.trim().lowercase() }.getOrNull() ?: return null
        return when (value) {
            "true", "yes" -> true
            "false", "no" -> false
            else -> value.toDoubleOrNull()?.let { it > 0.0 }
        }
    }
}

private class XtreamArchiveValueAdapter : JsonDeserializer<Int?> {
    override fun deserialize(json: JsonElement?, typeOfT: Type?, context: JsonDeserializationContext?): Int? {
        if (json == null || json.isJsonNull) return null
        return json.asString.trim().toDoubleOrNull()?.toInt()
    }
}

private class MovieInfoAdapter : JsonDeserializer<MovieInfo?> {
    override fun deserialize(
        json: JsonElement?,
        typeOfT: Type?,
        context: JsonDeserializationContext?
    ): MovieInfo? {
        if (json == null || json.isJsonNull) return null
        if (json.isJsonArray && json.asJsonArray.size() == 0) return null
        if (!json.isJsonObject) throw JsonParseException("Expected Movie info object or empty array")
        return context?.deserialize(json, MovieInfo::class.java)
    }
}

data class LoginResponse(
    @SerializedName("user_info") val userInfo: UserInfo?,
    @SerializedName("server_info") val serverInfo: ServerInfo?
)

data class UserInfo(
    val username: String?,
    val status: String?,
    @SerializedName("auth") val auth: Any? = null,
    @SerializedName("exp_date") val expDate: String?,
    @SerializedName("active_cons") val activeCons: String?,
    @SerializedName("max_connections") val maxConnections: String?
)

data class ServerInfo(
    val url: String?,
    val port: String?,
    @SerializedName("https_port") val httpsPort: String?,
    @SerializedName("server_protocol") val serverProtocol: String?
)

data class Category(
    @SerializedName("category_id") val categoryId: String,
    @SerializedName("category_name") val categoryName: String
)

data class LiveStream(
    @SerializedName("num") val num: Int?,
    @SerializedName("name") val name: String?,
    @SerializedName("stream_type") val streamType: String?,
    @SerializedName("stream_id") val streamId: Int,
    @SerializedName("stream_icon") val streamIcon: String?,
    @SerializedName("category_id") val categoryId: String?,
    @SerializedName("epg_channel_id") val epgId: String? = null,
    @SerializedName("tv_archive") @JsonAdapter(XtreamArchiveFlagAdapter::class)
    val tvArchive: Boolean? = null,
    @SerializedName("tv_archive_duration") @JsonAdapter(XtreamArchiveValueAdapter::class)
    val tvArchiveDuration: Int? = null
)

data class Movie(
    @SerializedName("num") val num: Int?,
    @SerializedName("name") val name: String?,
    @SerializedName("stream_id") val streamId: Int,
    @SerializedName("stream_icon") val streamIcon: String?,
    @SerializedName("category_id") val categoryId: String?,
    @SerializedName("rating") val rating: String?,
    @SerializedName("added") val added: String?,
    @SerializedName("container_extension") val containerExtension: String?
)

// Decode optional provider metadata independently. Objects or arrays in optional
// fields cannot invalidate otherwise identifiable series in the same response.
private class SeriesAdapter : JsonDeserializer<Series> {
    override fun deserialize(json: JsonElement, typeOfT: Type, context: JsonDeserializationContext): Series {
        val row = json.takeIf { it.isJsonObject }?.asJsonObject
        fun field(key: String) = row?.get(key)?.takeIf { it.isJsonPrimitive && !it.asJsonPrimitive.isBoolean }?.asString
        val category = row?.get("category_id")
        val malformedCategory = category != null && !category.isJsonNull && field("category_id") == null
        return Series(field("num")?.toIntOrNull(), field("name"),
            if (malformedCategory) 0 else field("series_id")?.toIntOrNull() ?: 0,
            field("cover"), field("plot"), field("cast"), field("director"), field("genre"),
            field("releaseDate"), field("last_modified"), field("rating"), field("category_id"))
    }
}

@JsonAdapter(SeriesAdapter::class)
data class Series(
    @SerializedName("num") val num: Int?,
    @SerializedName("name") val name: String?,
    @SerializedName("series_id") val seriesId: Int,
    @SerializedName("cover") val cover: String?,
    @SerializedName("plot") val plot: String?,
    @SerializedName("cast") val cast: String?,
    @SerializedName("director") val director: String?,
    @SerializedName("genre") val genre: String?,
    @SerializedName("releaseDate") val releaseDate: String?,
    @SerializedName("last_modified") val lastModified: String?,
    @SerializedName("rating") val rating: String?,
    @SerializedName("category_id") val categoryId: String?
)

data class MovieInfoResponse(
    @JsonAdapter(MovieInfoAdapter::class) val info: MovieInfo?,
    @SerializedName("movie_data") val movieData: Movie?
)

data class MovieInfo(
    val plot: String?,
    val genre: String?,
    val cast: String?,
    val director: String?,
    val rating: String?,
    @SerializedName("releasedate") val releaseDate: String?,
    @SerializedName("movie_image") val movieImage: String?,
    val duration: String?
)

// För att hantera säsonger och avsnitt
data class SeriesInfoResponse(
    val info: Series?,
    val seasons: List<Season>?,
    val episodes: Map<String, List<Episode>>?
)

data class Season(
    @SerializedName("season_number") val seasonNumber: Int,
    val name: String?
)

data class Episode(
    val id: String?,
    val title: String?,
    @SerializedName("container_extension") val containerExtension: String?,
    @SerializedName("season") val seasonNumber: Int?,
    val info: EpisodeInfo?,
    @SerializedName("episode_num") val episodeNumber: Int? = null
)

data class EpisodeInfo(
    val plot: String?,
    val duration: String?,
    @SerializedName("movie_image") val icon: String?
)

data class EpgResponse(
    @SerializedName("epg_listings") val listings: List<EpgListing>?
)

data class EpgListing(
    val id: String?,
    @SerializedName("epg_id") val epgId: String?,
    val title: String?,
    @SerializedName(value = "dec", alternate = ["description"]) val description: String?,
    val start: String?,
    val end: String?,
    @SerializedName("start_timestamp") val startTimestamp: Long?,
    @SerializedName("stop_timestamp") val stopTimestamp: Long?,
    val icon: String? = null,
    @SerializedName("has_archive") @JsonAdapter(XtreamArchiveFlagAdapter::class)
    val hasArchive: Boolean? = null
)

data class GroupedMedia(
    val title: String?,
    val items: List<MediaSource>,
    val categoryId: String? = null
)

data class MediaSource(
    val id: Int,
    val title: String?,
    val icon: String?,
    val resolvedIcon: String? = null,
    val type: MediaType,
    val categoryId: String? = null,
    val categoryName: String? = null,
    val extension: String? = null,
    val epgId: String? = null,
    val plot: String? = null,
    val rating: String? = null,
    val director: String? = null,
    val genre: String? = null,
    val cast: String? = null,
    val serverChannelNumber: Int? = null,
    val isFavorite: Boolean = false,
    val favoriteDate: Long = 0L,
    val addedDate: Long = 0L,
    val tvArchive: Boolean? = null,
    val tvArchiveDuration: Int? = null,
    val catalogTitle: String? = null
)

enum class MediaType {
    LIVE, MOVIE, SERIES
}
