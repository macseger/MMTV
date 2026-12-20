package com.example.mmtv.api

import com.example.mmtv.database.MediaEntity
import com.example.mmtv.model.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl.Companion.toHttpUrl

internal class ChangeRejected(val messageForUser: String) : Exception()

internal object ServerChange {
    fun normalize(input: String): String? {
        val raw = input.trim()
        if (!raw.startsWith("https://", true) && !raw.startsWith("http://", true)) return null
        if (raw.any { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }) return null
        val host = ApiClient.normalizeHost(raw) ?: return null
        val url = host.toHttpUrl()
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        return host
    }

    suspend fun verify(server: String, user: String, pass: String, agent: String) {
        require(normalize(server) == server)
        val info = ApiClient.probe(server, agent).login(user, pass).userInfo
        ApiClient.accountError(info)?.let { throw ChangeRejected(it) }
        if (!info?.username.isNullOrBlank() && info?.username != user)
            throw ChangeRejected("Servern svarade med ett annat användarnamn.")
        currentCoroutineContext().ensureActive()
    }

    fun checkOwner(existing: String?, source: String, occupied: Boolean) {
        if (existing != null && existing != source || existing == null && occupied)
            throw ChangeRejected("Adressen tillhör redan ett annat sparat konto. Inga data har slagits ihop.")
    }

    fun publish(
        source: String, destination: String, owner: String, server: String, suffix: String,
        generation: Long, read: (String) -> String?, commit: (Map<String, String?>, Long) -> Boolean
    ) {
        val updates = mapOf(
            "lineage_$source" to owner, "lineage_$destination" to owner,
            "binding_$destination" to suffix, "ua_$destination" to read("ua_$source"),
            "host" to server, "pending_move" to null
        )
        val previous = updates.keys.associateWith(read)
        if (!commit(updates, generation + 1)) {
            // SharedPreferences also changes its in-memory map on failed writes.
            commit(previous, generation)
            error("Server change not persisted")
        }
    }

    fun movieProgress(values: Map<String, *>, source: ContentIdentity, target: ContentIdentity): Map<String, Long> =
        buildMap {
            if (source.type != MediaType.MOVIE || target.type != source.type || source.title != target.title) return@buildMap
            val before = source.playbackKey() ?: return@buildMap
            val after = target.playbackKey() ?: return@buildMap
            for (prefix in listOf("pos_", "duration_")) {
                val value = values["$prefix$before"] as? Long ?: continue
                put("$prefix$after", value)
            }
        }

    fun categoryPlan(type: MediaType, selected: Set<String>, names: Map<String, String?>,
                     options: List<GroupedMedia>): CategoryPlan {
        val available = options.filter { !it.categoryId.isNullOrBlank() && !it.title.isNullOrBlank() }
            .groupBy { requireNotNull(it.categoryId) }
            .filterValues { rows -> rows.map { it.title }.distinct().size == 1 }
            .mapValues { requireNotNull(it.value.first().title).trim() }
        val candidates = selected.associateWith { id ->
            val name = names[id]?.trim()?.takeIf { it.isNotEmpty() && it != "Okänd" }
            val ids = available.filterValues { it == name }.keys
            id.takeIf { it in ids } ?: ids.singleOrNull()
        }
        val counts = candidates.values.groupingBy { it }.eachCount()
        val automatic = candidates.mapNotNull { (id, match) ->
            if (match != null && counts[match] == 1) id to match else null
        }.toMap()
        val missing = (selected - automatic.keys).associateWith { names[it].orEmpty().ifBlank { "Kategori $it" } }
        val unused = available - automatic.values.toSet()
        if (unused.size < missing.size)
            throw ChangeRejected("Den nya servern saknar tillräckligt många separata kategorier för urvalet.")
        return CategoryPlan(type, automatic, missing, unused)
    }

    // IDs can be reassigned. Require corroborating catalog data and one-to-one
    // identity in both snapshots. Never carry old artwork or stream metadata.
    fun matches(old: List<MediaEntity>, fresh: List<MediaEntity>, categories: Map<String, String>, manual: Boolean = false): Map<Int, MediaEntity> {
        fun identity(item: MediaEntity, category: String?) =
            Triple(item.type, category, item.title.trim())
        val before = old.groupBy { identity(it, categories[it.categoryId]) }
        val after = fresh.groupBy { identity(it, it.categoryId) }
        return buildMap {
            for ((key, group) in before) {
                val source = group.singleOrNull() ?: continue
                val target = after[key]?.singleOrNull() ?: continue
                if (key.second == null || key.third.isBlank() || key.third == "Okänd") continue
                if (source.type == MediaType.MOVIE && source.extension != target.extension) continue
                if (source.type == MediaType.LIVE && !source.epgId.isNullOrBlank() && source.epgId != target.epgId) continue
                // A manual category choice authorizes the selection, not an identity claim.
                if (manual && source.id != target.id &&
                    (source.type != MediaType.LIVE || source.epgId.isNullOrBlank())) continue
                put(source.id, target.copy(isFavorite = source.isFavorite, favoriteDate = source.favoriteDate))
            }
        }
    }

    fun history(history: List<MediaSource>, links: Map<ContentIdentity, MediaEntity>): List<MediaSource> =
        history.mapNotNull { item ->
            val target = links[item.identity()] ?: return@mapNotNull null
            val episode = item.type == MediaType.SERIES && item.title?.startsWith(target.title + " - ") == true
            if (!episode && item.title?.trim() != target.title.trim()) return@mapNotNull null
            MediaSource(target.id, if (episode) item.title else target.title, target.icon,
                type = target.type, categoryId = target.categoryId, categoryName = target.categoryName,
                extension = target.extension, epgId = target.epgId, isFavorite = target.isFavorite,
                favoriteDate = target.favoriteDate, tvArchive = target.tvArchive,
                tvArchiveDuration = target.tvArchiveDuration, serverChannelNumber = target.serverChannelNumber,
                addedDate = target.addedDate, catalogTitle = target.title)
        }
}

internal data class CategoryPlan(
    val type: MediaType,
    val automatic: Map<String, String>,
    val missing: Map<String, String>,
    val unused: Map<String, String>
) {
    fun resolve(choices: Map<String, String>): Map<String, String> {
        if (choices.keys != missing.keys || choices.values.any { it !in unused } ||
            choices.values.toSet().size != choices.size)
            throw ChangeRejected("Välj en egen ersättningskategori för varje kategori som saknas.")
        return automatic + choices
    }
}

internal typealias ChooseCategories = suspend (List<CategoryPlan>) -> Map<MediaType, Map<String, String>>
