package com.example.mmtv.repository

import android.content.Context
import com.example.mmtv.BuildConfig
import com.example.mmtv.util.StartupDiagnostics
import com.example.mmtv.api.XCodesApi
import com.example.mmtv.api.ProviderStop
import com.example.mmtv.api.NetworkDiagnostics
import com.example.mmtv.api.NetworkDiagnostics.Phase
import com.example.mmtv.repository.CatalogProgress.Section
import com.example.mmtv.repository.SyncActivity.Status
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import com.example.mmtv.database.*
import com.example.mmtv.model.*
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.GZIPInputStream
import com.example.mmtv.api.EpgParser
import com.example.mmtv.api.ProviderTraffic
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

enum class ImportIssue(val phase: Phase) {
    METADATA(Phase.INVALID), TRANSPORT(Phase.TRANSPORT), STORAGE(Phase.STORAGE)
}

enum class RefreshStatus {
    SUCCESS,
    PARTIAL,
    FAILURE
}

data class RefreshResult(
    val status: RefreshStatus,
    val successfulUnits: Int = 0,
    val failedUnits: Int = 0,
    val refreshed: Boolean = true,
    val detail: String? = null,
    val issues: Set<ImportIssue> = emptySet(),
    val sections: Map<MediaType, RefreshStatus> = emptyMap()
) {
    val isCompleteSuccess: Boolean get() = status == RefreshStatus.SUCCESS
}

internal fun registerExternalEpgTarget(
    targetsByVariant: MutableMap<String, MutableList<MediaEntity>>,
    variant: String,
    channel: MediaEntity
) {
    if (variant.isEmpty()) return
    val targets = targetsByVariant.getOrPut(variant) { mutableListOf() }
    if (targets.none { it.id == channel.id && it.type == channel.type }) {
        targets.add(channel)
    }
}

internal fun resolveExternalEpgTargets(
    xmlVariants: List<String>,
    targetsByVariant: Map<String, List<MediaEntity>>
): List<MediaEntity> {
    val matchedTargets = xmlVariants.firstNotNullOfOrNull { targetsByVariant[it] }.orEmpty()
    return matchedTargets.distinctBy { it.externalEpgTargetId() }
}

internal fun MediaEntity.externalEpgTargetId(): String =
    epgId?.takeIf(String::isNotBlank) ?: "stream:$id"

fun buildVerifiedCatchupUrl(host: String, user: String, pass: String, streamId: Int, startTimestamp: Long, durationMinutes: Long): String {
    val formatter = SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US).apply { timeZone = TimeZone.getDefault() }
    val startText = formatter.format(java.util.Date(startTimestamp * 1000L))
    return "$host/timeshift/$user/$pass/$durationMinutes/$startText/$streamId.ts"
}

class MediaRepository(
    private val mediaDao: MediaDao,
    private val context: Context,
    private val session: com.example.mmtv.api.SessionManager,
    private val progress: CatalogProgress = CatalogProgress()
) {
    private fun checkAccountFailure(error: Exception) {
        ProviderStop.from(error)?.let { throw it }
        if (error is retrofit2.HttpException && error.code() in listOf(401, 403, 429)) throw ProviderStop(error.code())
    }

    private suspend fun ensureCurrent() {
        currentCoroutineContext().ensureActive()
        if (!session.isCurrent()) throw kotlinx.coroutines.CancellationException("Inactive session")
    }

    private fun issue(error: Exception): ImportIssue {
        if (error is kotlinx.coroutines.CancellationException) throw error
        checkAccountFailure(error)
        // A server-wide outage must not cause another request for each remaining category.
        if (error is retrofit2.HttpException && error.code() >= 500) throw error
        return when (error) {
            is CatalogMetadataError, is com.google.gson.JsonParseException,
            is com.google.gson.stream.MalformedJsonException, is IllegalArgumentException -> ImportIssue.METADATA
            is java.io.IOException, is retrofit2.HttpException -> ImportIssue.TRANSPORT
            else -> ImportIssue.STORAGE
        }
    }

    val api: XCodesApi
        get() {
            if (!session.isCurrent()) throw kotlinx.coroutines.CancellationException("Inactive session")
            return com.example.mmtv.api.ApiClient.getClient(
                requireNotNull(session.getLogin()).first, requireNotNull(session.accountId), session.userAgent()
            )
        }

    companion object {
        private val liveSyncMutex = Mutex()
        private val movieSyncMutex = Mutex()
        private val seriesSyncMutex = Mutex()
        private val epgSyncMutex = Mutex()
    }

    private val gson = Gson()
    private val cacheDir = context.cacheDir
    private val swedishGuide by lazy { SwedishGuide(session, cacheDir) }

    internal suspend fun prepareSwedishGuide(): Boolean = withContext(Dispatchers.IO) {
        if (!BuildConfig.IS_DEV || !session.isCurrent() || !session.getUseExternalSwedishEpg()) return@withContext false
        swedishGuide.prepare()
    }

    private val epgParser = EpgParser()
    private var piconFileMap: Map<String, String>? = null
    private val piconMapLock = Any()
    
    // Interna minnescachar för att undvika SQLite LIKE-sökningar vid skroll
    private val epgCache = java.util.Collections.synchronizedMap(mutableMapOf<String, List<EpgListing>>())
    private val iconCache = java.util.Collections.synchronizedMap(mutableMapOf<String, String?>())
    suspend fun getFreshArchiveEpg(streamId: Int): List<EpgListing> = withContext(Dispatchers.IO) {
        val login = session.getLogin() ?: return@withContext emptyList()
        runCatching {
            getCachedOrFetch("channel_epg_archive_$streamId", {
                api.getChannelEpg(login.second, login.third, streamId, limit = 200)
            }, object : TypeToken<EpgResponse>() {}, maxAgeMs = 5 * 60_000L).listings.orEmpty().map { listing ->
                listing.copy(
                    title = decodeEpgText(listing.title),
                    description = decodeEpgText(listing.description)
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun getPiconFileMap(): Map<String, String> {
        synchronized(piconMapLock) {
            if (!session.getUseLocalPicons()) return emptyMap()
            val cache = piconFileMap
            if (cache != null) return cache
            
            val piconsDir = File(context.filesDir, "picons")
            if (!piconsDir.exists()) return emptyMap()

            val map = mutableMapOf<String, String>()
            piconsDir.listFiles()?.forEach { file ->
                val name = file.name
                val lastDot = name.lastIndexOf('.')
                if (lastDot > 0) {
                    val cleanName = name.substring(0, lastDot).lowercase().replace(Regex("[^a-z0-9]"), "")
                    if (cleanName.isNotEmpty()) {
                        map[cleanName] = file.absolutePath
                    }
                }
            }
            piconFileMap = map
            return map
        }
    }

    suspend fun getLiveCategories(user: String, pass: String, forceRefresh: Boolean = false): List<Category> {
        return getCachedOrFetch("live_categories", { api.getLiveCategories(user, pass) }, object : TypeToken<List<Category>>() {}, forceRefresh) { rows ->
            completeCategories(rows, session.getSyncCategories(MediaType.LIVE))
        }
    }

    suspend fun getLiveStreams(user: String, pass: String, categoryId: String? = null, forceRefresh: Boolean = false): List<LiveStream> {
        if (!session.hasSyncSelection()) return emptyList()
        val selected = session.getSyncCategories(MediaType.LIVE)
        if (categoryId == null) return selected.flatMap { getLiveStreams(user, pass, it, forceRefresh) }
        if (categoryId !in selected) return emptyList()
        val cacheKey = "live_streams_${categoryKey(categoryId)}"
        return getCachedOrFetch(cacheKey, {
            api.getLiveStreams(user, pass, categoryId = categoryId)
        }, object : TypeToken<List<LiveStream>>() {}, forceRefresh, RefreshPolicy.lifetime(MediaType.LIVE)) { list ->
            list.all { it.streamId > 0 && !it.name.isNullOrBlank() &&
                (it.categoryId.isNullOrBlank() || it.categoryId == "0" || it.categoryId == categoryId) }
        }
    }

    suspend fun getMovieCategories(user: String, pass: String, forceRefresh: Boolean = false): List<Category> {
        return getCachedOrFetch("movie_categories", { api.getMovieCategories(user, pass) }, object : TypeToken<List<Category>>() {}, forceRefresh) { rows ->
            completeCategories(rows, session.getSyncCategories(MediaType.MOVIE))
        }
    }

    suspend fun getMovies(user: String, pass: String, categoryId: String? = null, forceRefresh: Boolean = false): List<Movie> {
        if (!session.hasSyncSelection()) return emptyList()
        val selected = session.getSyncCategories(MediaType.MOVIE)
        if (categoryId == null) return selected.flatMap { getMovies(user, pass, it, forceRefresh) }
        if (categoryId !in selected) return emptyList()
        val cacheKey = "movies_${categoryKey(categoryId)}"
        return getCachedOrFetch(cacheKey, {
            api.getMovies(user, pass, categoryId = categoryId)
        }, object : TypeToken<List<Movie>>() {}, forceRefresh, RefreshPolicy.lifetime(MediaType.MOVIE)) { list ->
            list.all { it.streamId > 0 && !it.name.isNullOrBlank() &&
                (it.categoryId.isNullOrBlank() || it.categoryId == "0" || it.categoryId == categoryId) }
        }
    }

    suspend fun getSeriesCategories(user: String, pass: String, forceRefresh: Boolean = false): List<Category> {
        return getCachedOrFetch("series_categories", { api.getSeriesCategories(user, pass) }, object : TypeToken<List<Category>>() {}, forceRefresh) { rows ->
            completeCategories(rows, session.getSyncCategories(MediaType.SERIES))
        }
    }

    suspend fun getSeries(user: String, pass: String, categoryId: String? = null, forceRefresh: Boolean = false): List<Series> {
        if (!session.hasSyncSelection()) return emptyList()
        val selected = session.getSyncCategories(MediaType.SERIES)
        if (categoryId == null) return selected.flatMap { getSeries(user, pass, it, forceRefresh) }
        if (categoryId !in selected) return emptyList()
        return verifiedSeries(seriesResponse(user, pass, categoryId, forceRefresh), categoryId)
    }

    private suspend fun seriesResponse(user: String, pass: String, id: String, force: Boolean) =
        getCachedOrFetch("series_${categoryKey(id)}", {
            api.getSeries(user, pass, categoryId = id)
        }, object : TypeToken<List<Series>>() {}, force, RefreshPolicy.lifetime(MediaType.SERIES)) {
            val valid = try { verifiedSeries(it, id) } catch (e: CatalogMetadataError) {
                NetworkDiagnostics.record(NetworkDiagnostics.Kind.SYNC, Phase.INVALID,
                    media = MediaType.SERIES, rows = it.size, invalid = it.size)
                throw e
            }
            if (valid.size < it.size) NetworkDiagnostics.record(NetworkDiagnostics.Kind.SYNC, Phase.INVALID,
                media = MediaType.SERIES, rows = it.size, invalid = it.size - valid.size)
            true
        }

    suspend fun getSeriesInfo(user: String, pass: String, seriesId: Int): SeriesInfoResponse {
        return api.getSeriesInfo(user, pass, seriesId)
    }

    suspend fun getGroupedLive(user: String, pass: String, forceRefresh: Boolean = false): List<GroupedMedia> = withContext(Dispatchers.IO) {
        val categories = getLiveCategories(user, pass, forceRefresh)
        val streams = getLiveStreams(user, pass, forceRefresh = forceRefresh)
        val streamsByCategory = streams.groupBy { it.categoryId }
        
        categories.map { cat ->
            GroupedMedia(
                title = cat.categoryName,
                categoryId = cat.categoryId,
                items = streamsByCategory[cat.categoryId].orEmpty().map {
                    MediaSource(
                        id = it.streamId,
                        title = it.name,
                        icon = it.streamIcon,
                        type = MediaType.LIVE,
                        epgId = it.epgId,
                        serverChannelNumber = it.num,
                        tvArchive = it.tvArchive,
                        tvArchiveDuration = it.tvArchiveDuration
                    )
                }
            )
        }.filter { it.items.isNotEmpty() }
    }

    suspend fun getGroupedMovies(user: String, pass: String, forceRefresh: Boolean = false): List<GroupedMedia> = withContext(Dispatchers.IO) {
        val categories = getMovieCategories(user, pass, forceRefresh)
        val movies = getMovies(user, pass, forceRefresh = forceRefresh)
        val moviesByCategory = movies.groupBy { it.categoryId }
        
        categories.map { cat ->
            GroupedMedia(
                title = cat.categoryName,
                categoryId = cat.categoryId,
                items = moviesByCategory[cat.categoryId].orEmpty().map {
                    MediaSource(
                        id = it.streamId,
                        title = it.name,
                        icon = it.streamIcon,
                        type = MediaType.MOVIE,
                        extension = it.containerExtension,
                        rating = it.rating,
                        addedDate = parseDateToUnix(it.added)
                    )
                }
            )
        }.filter { it.items.isNotEmpty() }
    }

    suspend fun getGroupedSeries(user: String, pass: String, forceRefresh: Boolean = false): List<GroupedMedia> = withContext(Dispatchers.IO) {
        val categories = getSeriesCategories(user, pass, forceRefresh)
        val series = getSeries(user, pass, forceRefresh = forceRefresh)
        val seriesByCategory = series.groupBy { it.categoryId }
        
        categories.map { cat ->
            GroupedMedia(
                title = cat.categoryName,
                categoryId = cat.categoryId,
                items = seriesByCategory[cat.categoryId].orEmpty().map {
                    MediaSource(
                        id = it.seriesId,
                        title = it.name,
                        icon = it.cover,
                        type = MediaType.SERIES,
                        plot = it.plot,
                        rating = it.rating,
                        director = it.director,
                        genre = it.genre,
                        cast = it.cast,
                        addedDate = parseDateToUnix(it.lastModified)
                    )
                }
            )
        }.filter { it.items.isNotEmpty() }
    }

    suspend fun getJustCategories(type: MediaType, user: String, pass: String, forceRefresh: Boolean = false, includeUnselected: Boolean = false): List<GroupedMedia> = withContext(Dispatchers.IO) {
        try {
            val categories = when (type) {
                MediaType.LIVE -> getLiveCategories(user, pass, forceRefresh)
                MediaType.MOVIE -> getMovieCategories(user, pass, forceRefresh)
                MediaType.SERIES -> getSeriesCategories(user, pass, forceRefresh)
            }
            categories.filter { includeUnselected || it.categoryId in session.getSyncCategories(type) }.map { GroupedMedia(title = it.categoryName, categoryId = it.categoryId, items = emptyList()) }
        } catch (e: Exception) {
            throw e
        }
    }

    suspend fun getMediaForCategory(type: MediaType, categoryId: String): List<MediaSource> = withContext(Dispatchers.IO) {
        if (categoryId !in session.getSyncCategories(type)) return@withContext emptyList()
        val entities = mediaDao.getMediaByCategoryId(type, categoryId)
        if (type == MediaType.LIVE) {
            entities.map { it.toMediaSource() }
        } else {
            // Sortera ALLTID VOD efter addedDate (nyaste först)
            entities.sortedByDescending { it.addedDate }.map { it.toMediaSource() }
        }
    }

    private fun MediaEntity.toMediaSource(): MediaSource {
        val displayResolvedIcon = resolvedIcon.takeUnless {
            !session.getUseLocalPicons() && it?.startsWith("file://") == true
        }
        return MediaSource(
        id = id,
        title = title,
        icon = displayResolvedIcon ?: icon,
        resolvedIcon = displayResolvedIcon,
        type = type,
        categoryId = categoryId,
        categoryName = categoryName,
        extension = extension,
        plot = plot,
        rating = rating,
        director = director,
        genre = genre,
        cast = cast,
        epgId = epgId,
        serverChannelNumber = serverChannelNumber,
        tvArchive = tvArchive,
        tvArchiveDuration = tvArchiveDuration,
        isFavorite = isFavorite,
        favoriteDate = favoriteDate,
        addedDate = addedDate
        )
    }

    // Database methods
    suspend fun getAllMediaByType(type: MediaType): List<MediaEntity> = withContext(Dispatchers.IO) {
        mediaDao.getMediaByType(type)
    }

    suspend fun getCategoriesByType(type: MediaType): List<CategorySimple> = withContext(Dispatchers.IO) {
        mediaDao.getCategoriesByType(type)
    }

    suspend fun getMediaByCategoryId(type: MediaType, catId: String): List<MediaEntity> = withContext(Dispatchers.IO) {
        mediaDao.getMediaByCategoryId(type, catId)
    }

    suspend fun getFavorites(): List<MediaEntity> = withContext(Dispatchers.IO) {
        mediaDao.getFavorites()
    }

    suspend fun clearAllFavorites() = withContext(Dispatchers.IO) {
        mediaDao.clearAllFavorites()
    }

    suspend fun getRecentlyAdded(): List<MediaEntity> = withContext(Dispatchers.IO) {
        mediaDao.getRecentlyAdded()
    }

    suspend fun searchMedia(query: String): List<MediaEntity> = withContext(Dispatchers.IO) {
        if (query.length < 2) return@withContext emptyList()
        mediaDao.searchMedia("%$query%")
    }

    suspend fun extractPiconsIfNeeded(rematchExisting: Boolean = true): Boolean = withContext(Dispatchers.IO) {
        StartupDiagnostics.timed("picon_extraction_check") {
        val piconsDir = File(context.filesDir, "picons")
        val zipFileInAssets = "picons.zip"
        
        try {
            if (!session.getUseLocalPicons()) return@withContext false
            // Kontrollera om vi har filen i assets
            val assets = context.assets.list("") ?: emptyArray()
            if (!assets.contains(zipFileInAssets)) {
                android.util.Log.e("Picons", "Hittade inte picons.zip i assets!")
                return@withContext false
            }

            // Startup uses persisted resolved icons. Explicit extraction can still rematch them.
            val lastExtractionFile = File(piconsDir, ".last_extracted")
            if (piconsDir.exists() && piconsDir.list()?.isNotEmpty() == true && lastExtractionFile.exists()) {
                if (rematchExisting) resolveAndStoreLiveIcons()
                return@withContext rematchExisting
            }

            if (!piconsDir.exists()) piconsDir.mkdirs()

            android.util.Log.d("Picons", "Börjar extrahera ikoner...")
            context.assets.open(zipFileInAssets).use { inputStream ->
                java.util.zip.ZipInputStream(inputStream).use { zipInput ->
                    var entry = zipInput.nextEntry
                    var count = 0
                    while (entry != null) {
                        if (!entry.isDirectory) {
                            val fileName = File(entry.name).name.lowercase()
                            if (fileName.endsWith(".png") || fileName.endsWith(".jpg")) {
                                val outFile = File(piconsDir, fileName)
                                outFile.outputStream().use { output ->
                                    zipInput.copyTo(output)
                                }
                                count++
                            }
                        }
                        zipInput.closeEntry()
                        entry = zipInput.nextEntry
                    }
                    android.util.Log.d("Picons", "Extraherade $count ikoner.")
                    lastExtractionFile.createNewFile() // Markera att vi är klara
                    invalidatePiconCaches() // Rensa cacharna så de läses om nästa gång
                    resolveAndStoreLiveIcons()
                }
            }
            true
        } catch (e: Exception) {
            android.util.Log.e("Picons", "Fel vid extrahering: ${e.javaClass.simpleName}")
            false
        }
        }
    }

    suspend fun prepareLocalPiconsAfterLiveReplacement(): Boolean {
        if (!session.getUseLocalPicons()) return false
        return extractPiconsIfNeeded(rematchExisting = true)
    }

    fun invalidatePiconCaches() {
        synchronized(piconMapLock) { piconFileMap = null }
        iconCache.clear()
    }

    private suspend fun remaining(type: MediaType, selected: Set<String>) = remainingCategories(
        type, selected, mediaDao.checkpoints(type).associate { it.categoryId to it.checkedAt },
        session.requestedRefresh(type)
    )

    suspend fun needsSync(type: MediaType): Boolean {
        val selected = session.getSyncCategories(type)
        return session.requestedRefresh(type) > 0 || remaining(type, selected).isNotEmpty() ||
            mediaDao.getCategoriesByType(type).any { it.categoryId !in selected }
    }

    suspend fun needsLibrarySync() = session.isSyncSelectionPending() || MediaType.entries.any { needsSync(it) }

    private suspend fun categoryItems(
        type: MediaType, category: Category, order: Int, user: String, pass: String
    ): List<MediaEntity> {
        val id = category.categoryId
        val name = category.categoryName
        // Room is the freshness authority. Never renew a checkpoint from an older file.
        return when (type) {
            MediaType.LIVE -> getLiveStreams(user, pass, id, true).mapIndexed { index, row ->
                MediaEntity(row.streamId, row.name.orEmpty(), row.streamIcon, type = type,
                    categoryId = id, categoryName = name, epgId = row.epgId, serverChannelNumber = row.num,
                    tvArchive = row.tvArchive, tvArchiveDuration = row.tvArchiveDuration,
                    categoryOrder = order, itemOrder = index, addedDate = 0L)
            }
            MediaType.MOVIE -> getMovies(user, pass, id, true).mapIndexed { index, row ->
                MediaEntity(row.streamId, row.name.orEmpty(), row.streamIcon, type = type,
                    categoryId = id, categoryName = name, extension = row.containerExtension ?: "mp4",
                    categoryOrder = order, itemOrder = index, addedDate = parseDateToUnix(row.added))
            }
            MediaType.SERIES -> {
                val response = seriesResponse(user, pass, id, true)
                val valid = verifiedSeries(response, id)
                val items = valid.mapIndexed { index, row ->
                    MediaEntity(row.seriesId, row.name.orEmpty(), row.cover, type = type,
                        categoryId = id, categoryName = name, categoryOrder = order,
                        itemOrder = index, addedDate = parseDateToUnix(row.lastModified))
                }
                if (valid.size == response.size) items else {
                    // An incomplete snapshot cannot prove that omitted identities disappeared.
                    val ids = items.mapTo(hashSetOf()) { it.id }
                    val retained = mediaDao.getMediaByCategoryId(type, id).filterNot { it.id in ids }
                    items + retained.map { it.copy(isFavorite = false, favoriteDate = 0) }
                }
            }
        }
    }

    private suspend fun importType(type: MediaType, user: String, pass: String): RefreshResult {
        val mutex = when (type) {
            MediaType.LIVE -> liveSyncMutex
            MediaType.MOVIE -> movieSyncMutex
            MediaType.SERIES -> seriesSyncMutex
        }
        return mutex.withLock {
            var completed = 0
            val issues = mutableSetOf<ImportIssue>()
            var failures = 0
            try {
                ensureCurrent()
                check(session.hasSyncSelection())
                val selected = session.getSyncCategories(type)
                val due = remaining(type, selected)
                val requested = session.requestedRefresh(type)
                if (due.isEmpty() && requested == 0L && !needsSync(type))
                    return@withLock RefreshResult(RefreshStatus.SUCCESS, refreshed = false)
                val initial = selected.size - due.size
                progress.report(type, Section(Phase.PROGRESS, initial, selected.size))
                val forceLists = requested > 0 && due == selected
                val categories = when {
                    due.isEmpty() -> emptyList()
                    type == MediaType.LIVE -> getLiveCategories(user, pass, forceLists)
                    type == MediaType.MOVIE -> getMovieCategories(user, pass, forceLists)
                    else -> getSeriesCategories(user, pass, forceLists)
                }
                for ((order, category) in categories.withIndex()) {
                    val id = category.categoryId
                    if (id !in due) continue
                    try {
                        val items = categoryItems(type, category, order, user, pass)
                        ensureCurrent()
                        if (selected != session.getSyncCategories(type)) throw kotlinx.coroutines.CancellationException()
                        mediaDao.publishCategory(CategorySync(type, id, category.categoryName,
                            System.currentTimeMillis(), order, items.isEmpty()), items)
                        completed++
                        progress.report(type, Section(Phase.PROGRESS, initial + completed, selected.size), items.size)
                    } catch (e: Exception) {
                        val kind = issue(e)
                        NetworkDiagnostics.record(NetworkDiagnostics.Kind.SYNC, kind.phase,
                            media = type, done = initial + completed, total = selected.size)
                        issues.add(kind)
                        failures++
                        if (kind == ImportIssue.TRANSPORT) break
                    }
                }
                ensureCurrent()
                check(selected == session.getSyncCategories(type))
                if (failures == 0 && completed == due.size) {
                    mediaDao.pruneCategories(type, selected)
                    ensureCurrent()
                    when (type) {
                        MediaType.LIVE -> session.markLiveRefreshSuccessful()
                        MediaType.MOVIE -> session.markMovieRefreshSuccessful()
                        MediaType.SERIES -> session.markSeriesRefreshSuccessful()
                    }
                    session.finishRefresh(type)
                } else if (failures == 0) {
                    throw CatalogMetadataError()
                }
                if (completed > 0 && type == MediaType.LIVE) prepareLocalPiconsAfterLiveReplacement()
            } catch (e: Exception) {
                issues.add(issue(e))
                failures++
            }
            val status = when {
                failures == 0 -> RefreshStatus.SUCCESS
                completed > 0 -> RefreshStatus.PARTIAL
                else -> RefreshStatus.FAILURE
            }
            RefreshResult(status, completed, failures, detail = type.name, issues = issues)
        }
    }

    private suspend fun syncTypes(types: List<MediaType>, user: String, pass: String, force: Boolean) =
        withContext(Dispatchers.IO) {
            ensureCurrent()
            if (force && !(session.isSyncSelectionPending() && types.any { needsSync(it) })) session.requestRefresh(types)
            val results = try {
                for (type in types) {
                    val selected = session.getSyncCategories(type)
                    val count = remaining(type, selected).size
                    progress.report(type, Section(if (count == 0) Phase.COMPLETE else Phase.QUEUED,
                        selected.size - count, selected.size))
                }
                types.map { type ->
                    val result = importType(type, user, pass)
                    val section = progress.state.value.getValue(type)
                    progress.report(type, section.copy(phase = result.issues.firstOrNull()?.phase ?: Phase.COMPLETE))
                    result
                }
            } catch (e: Exception) {
                val code = ProviderStop.from(e)?.status ?: (e as? retrofit2.HttpException)?.code() ?: 0
                val phase = when {
                    e is com.example.mmtv.api.SessionManager.PlaybackPriority -> Phase.PAUSED
                    code > 0 -> Phase.BLOCKED
                    else -> Phase.INCOMPLETE
                }
                progress.interrupt(types, phase, code, session.getLogin()?.let { ProviderTraffic.cooldown(it.first) } ?: 0)
                throw e
            }
            val status = when {
                results.all { it.isCompleteSuccess } -> RefreshStatus.SUCCESS
                results.all { it.status == RefreshStatus.FAILURE } -> RefreshStatus.FAILURE
                else -> RefreshStatus.PARTIAL
            }
            RefreshResult(status, results.sumOf { it.successfulUnits }, results.sumOf { it.failedUnits },
                results.any { it.refreshed }, issues = results.flatMap { it.issues }.toSet(),
                sections = types.zip(results.map { it.status }).toMap())
        }

    suspend fun syncLiveChannels(user: String, pass: String, force: Boolean = false) =
        syncTypes(listOf(MediaType.LIVE), user, pass, force)

    suspend fun syncVodLibrary(user: String, pass: String, force: Boolean = false) =
        syncTypes(listOf(MediaType.MOVIE, MediaType.SERIES), user, pass, force)

    suspend fun syncLibrary(user: String, pass: String, force: Boolean = false, retryOnly: Boolean = false): RefreshResult {
        val selection = MediaType.entries.associateWith(session::getSyncCategories)
        val types = listOf(MediaType.LIVE, MediaType.MOVIE, MediaType.SERIES)
        val pending = progress.state.value.filterValues { it.unfinished }.keys
        val targets = if (retryOnly && pending.isNotEmpty()) types.filter { it in pending } else types
        val result = syncTypes(targets, user, pass, force && !retryOnly)
        if (result.isCompleteSuccess) {
            ensureCurrent()
            session.markSyncSelectionComplete(selection)
        }
        return result
    }

    suspend fun resolveLiveIcons() = resolveAndStoreLiveIcons()

    /** Körs enbart under kanaluppdateringen. Overlayen ska aldrig behöva matcha picons. */
    private suspend fun resolveAndStoreLiveIcons() = withContext(Dispatchers.IO) {
        StartupDiagnostics.timed("resolve_live_icons") {
        iconCache.clear()
        mediaDao.getMediaByType(MediaType.LIVE).forEach { channel ->
            val resolved = getIconForChannel(channel.epgId, channel.title)
            val existingLocal = channel.resolvedIcon
                ?.takeIf { it.startsWith("file://") }
                ?.removePrefix("file://")
                ?.let(::File)
                ?.takeIf { it.exists() }
                ?.let { "file://${it.absolutePath}" }
            val icon = resolved ?: existingLocal ?: channel.icon
            if (icon != channel.resolvedIcon) {
                mediaDao.updateResolvedIcon(channel.id, MediaType.LIVE, icon)
            }
        }
        }
    }

    suspend fun fetchAndStoreEpg(user: String, pass: String, forceRefresh: Boolean = false): RefreshResult = withContext(Dispatchers.IO) {
        StartupDiagnostics.timed("epg_refresh_including_mutex_wait") {
        epgSyncMutex.withLock {
            StartupDiagnostics.event("epg_lock_acquired", "force=$forceRefresh pending=${session.isSyncSelectionPending()}")
            StartupDiagnostics.rows(mediaDao, "epg_before")
            try {
                if (!session.hasSyncSelection()) {
                    StartupDiagnostics.event("epg_skip", "reason=no_selection")
                    return@withContext RefreshResult(RefreshStatus.FAILURE, failedUnits = 1, detail = "No sync selection")
                }
                val selectedCategories = session.getSyncCategories(MediaType.LIVE).toList()
                val scopeRows = StartupDiagnostics.timed("epg_scope_query", "selected_categories=${selectedCategories.size}") {
                    mediaDao.getEpgScopeRows(MediaType.LIVE, selectedCategories)
                }
                val scope = scopeRows.map { "${it.id}:${it.epgId}" }.sorted().joinToString("|") + session.getUseExternalSwedishEpg()
                val lastSuccessfulRefresh = session.getLastSuccessfulEpgRefresh()
                val scopeChanged = session.getEpgScopeFingerprint() != scope
                val refreshInterval = 3 * 60 * 60 * 1000L
                if (!forceRefresh && !scopeChanged && System.currentTimeMillis() - lastSuccessfulRefresh < refreshInterval) {
                    StartupDiagnostics.event("epg_skip", "reason=fresh_scope age_ms=${System.currentTimeMillis() - lastSuccessfulRefresh}")
                    return@withContext RefreshResult(RefreshStatus.SUCCESS, refreshed = false, detail = "EPG already fresh")
                }
                StartupDiagnostics.event("epg_refresh", "reason=${if (forceRefresh) "forced" else if (scopeChanged) "scope_changed_or_missing" else "scope_expired"} selected_live=${scopeRows.size}")
                epgCache.clear()
                if (scopeRows.isEmpty()) {
                    StartupDiagnostics.event("epg_skip", "reason=no_selected_live")
                    session.markEpgRefreshSuccessful(scope)
                    return@withContext RefreshResult(RefreshStatus.SUCCESS, detail = "No selected live channels")
                }

                // Bounded requests: only the selected stream IDs, with account-scoped disk caching.
                val selectedLive = mediaDao.getMediaByType(MediaType.LIVE)
                    .filter { it.isFavorite || it.categoryId in selectedCategories }
                val channelResult = fetchSelectedChannelEpg(user, pass, selectedLive, forceRefresh)
                StartupDiagnostics.event("epg_channel_api", "usable=${channelResult.hasListings} successes=${channelResult.successfulRequests} failures=${channelResult.failedRequests}")
                var fallbackSucceeded = false
                if (!channelResult.hasListings || channelResult.failedRequests > 0) {
                    try {
                        val xmlFile = File(cacheDir, "${accountCacheKey()}_full_epg.xml")
                        val stale = !xmlFile.exists() || System.currentTimeMillis() - xmlFile.lastModified() > 24 * 60 * 60 * 1000L
                        if (forceRefresh || stale) downloadEpgFile(xmlFile) { api.getFullEpg(user, pass) }
                        val importedProgrammes = parseAndStore(xmlFile, true)
                        fallbackSucceeded = importedProgrammes > 0
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        checkAccountFailure(e)
                        android.util.Log.e("MediaRepository", "Kunde inte ladda full EPG: ${e.javaClass.simpleName}")
                    }
                }
                val externalEnabled = session.getUseExternalSwedishEpg()
                var externalSucceeded = !externalEnabled
                if (externalEnabled && BuildConfig.IS_DEV) {
                    // A forced provider refresh never bypasses the independent 24-hour XMLTV cache.
                    externalSucceeded = prepareSwedishGuide()
                } else if (externalEnabled) {
                    try {
                        val xmlFile = File(cacheDir, "swedish_epg.xml")
                        val stale = !xmlFile.exists() || System.currentTimeMillis() - xmlFile.lastModified() > 24 * 60 * 60 * 1000L
                        if (forceRefresh || stale) downloadEpgFile(xmlFile) {
                            api.getExternalEpg("https://iptv-epg.org/files/epg-se.xml")
                        }

                        val now = System.currentTimeMillis() / 1000
                        val existingEpgIds = mediaDao.getEpgIdsWithListings(now).toSet()
                        val channelsNeedingEpg = selectedLive.filter { channel ->
                            val epgId = channel.epgId?.takeIf(String::isNotBlank) ?: "stream:${channel.id}"
                            epgId !in existingEpgIds
                        }

                        externalSucceeded = if (channelsNeedingEpg.isEmpty()) {
                            true
                        } else {
                            parseAndStoreExternalEpg(xmlFile, channelsNeedingEpg) > 0
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        android.util.Log.e("MediaRepository", "Kunde inte ladda extern SE EPG: ${e.javaClass.simpleName}")
                    }
                }
                StartupDiagnostics.timed("delete_old_epg", "trigger=epg_refresh") {
                    mediaDao.deleteOldEpg(System.currentTimeMillis() / 1000)
                }
                val primarySucceeded = fallbackSucceeded ||
                    (channelResult.hasListings && channelResult.failedRequests == 0)
                val status = when {
                    primarySucceeded && externalSucceeded -> RefreshStatus.SUCCESS
                    channelResult.successfulRequests > 0 || fallbackSucceeded || (externalEnabled && externalSucceeded) -> RefreshStatus.PARTIAL
                    else -> RefreshStatus.FAILURE
                }
                val result = RefreshResult(
                    status = status,
                    successfulUnits = channelResult.successfulRequests +
                        (if (fallbackSucceeded) 1 else 0) +
                        (if (externalEnabled && externalSucceeded) 1 else 0),
                    failedUnits = channelResult.failedRequests +
                        (if (!primarySucceeded) 1 else 0) +
                        (if (!externalSucceeded) 1 else 0),
                    detail = "EPG refresh"
                )
                if (result.isCompleteSuccess) session.markEpgRefreshSuccessful(scope)
                epgCache.clear()
                syncPiconsFromGithub(forceRefresh)
                result
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                checkAccountFailure(e)
                android.util.Log.e("MediaRepository", "EPG-synk fel: ${e.javaClass.simpleName}")
                RefreshResult(RefreshStatus.FAILURE, failedUnits = 1, detail = "EPG refresh failed")
            } finally {
                StartupDiagnostics.rows(mediaDao, "epg_after")
            }
        }
        }
    }

    // Keep at most one visible row waiting in the provider queue. The player bypasses
    // this lane, but still shares the same channel lock and provider rate limit.
    val guideActivity = SyncActivity()
    private val guideDemand = GuideDemand()
    @Volatile private var guideDenied = false

    suspend fun visibleGuide(id: Int, current: Boolean): Pair<String, List<EpgListing>>? =
        withContext(Dispatchers.IO) {
            val login = session.getLogin() ?: return@withContext null
            val channel = mediaDao.getMediaById(id, MediaType.LIVE) ?: return@withContext null
            if (channel.categoryId !in session.getSyncCategories(MediaType.LIVE)) return@withContext null
            val key = channel.externalEpgTargetId()
            suspend fun read(): List<EpgListing> {
                val now = System.currentTimeMillis() / 1000
                return mediaDao.getEpgForChannelWithLimit(key, now, now + 48 * 3600)
                    .map { it.toEpgListing() }
            }
            fun coversNow(rows: List<EpgListing>) =
                rows.any { (it.startTimestamp ?: Long.MAX_VALUE) <= System.currentTimeMillis() / 1000 }

            val cached = read()
            if (coversNow(cached)) return@withContext key to cached
            guideDemand.request(key, current) {
                // A manual XMLTV refresh also writes these rows. Recheck after waiting.
                epgSyncMutex.withLock {
                    if (!session.isCurrent()) return@withLock false
                    if (guideDenied || ProviderTraffic.limited(login.first)) {
                        return@withLock guideActivity.observe { finish ->
                            finish(if (guideDenied) Status.ERROR else Status.LIMITED)
                            false
                        }
                    }
                    if (coversNow(read())) return@withLock true
                    guideActivity.observe { finish ->
                        try {
                            val result = fetchSelectedChannelEpg(login.second, login.third, listOf(channel), false)
                            finish(when {
                                result.failedRequests > 0 -> Status.ERROR
                                result.hasListings -> Status.COMPLETE
                                else -> Status.EMPTY
                            })
                            result.hasListings
                        } catch (stop: ProviderStop) {
                            if (stop.status == 401 || stop.status == 403) guideDenied = true
                            finish(if (ProviderTraffic.limited(login.first)) Status.LIMITED else Status.ERROR)
                            false
                        }
                    }
                }
            }
            val primary = read().ifEmpty { cached }
            val listings = if (BuildConfig.IS_DEV && session.isCurrent() && session.getUseExternalSwedishEpg()) {
                // Outside the provider lock: a slow XMLTV host must not hold up the player.
                swedishGuide.fill(key, channel.title, primary)
            } else primary
            key to listings
        }

    private data class ChannelEpgResult(
        val successfulRequests: Int,
        val failedRequests: Int,
        val hasListings: Boolean
    )

    private suspend fun fetchSelectedChannelEpg(user: String, pass: String, channels: List<MediaEntity>, forceRefresh: Boolean): ChannelEpgResult {
        var hasListings = false
        var successfulRequests = 0
        var failedRequests = 0
        for (chunk in channels.distinctBy { it.epgId?.takeIf(String::isNotBlank) ?: "stream:${it.id}" }.chunked(4)) {
            val results = chunk.map { channel ->
                try {
                    val response = kotlinx.coroutines.withTimeoutOrNull(15_000) {
                        getCachedOrFetch("channel_epg_${channel.id}", { api.getChannelEpg(user, pass, channel.id) }, object : TypeToken<EpgResponse>() {}, forceRefresh, maxAgeMs = RefreshPolicy.GUIDE)
                    } ?: return@map null
                    val listings = response.listings ?: return@map null
                    val epgId = channel.epgId?.takeIf(String::isNotBlank) ?: "stream:${channel.id}"
                    val now = System.currentTimeMillis() / 1000
                    val entities = listings.mapNotNull { listing ->
                        val start = listing.startTimestamp ?: return@mapNotNull null
                        val stop = listing.stopTimestamp ?: return@mapNotNull null
                        if (stop <= now || start >= now + 7 * 24 * 60 * 60) return@mapNotNull null
                        EpgEntity(epgId = epgId, channelName = channel.title,
                            title = decodeEpgText(listing.title), description = decodeEpgText(listing.description),
                            startTimestamp = start, stopTimestamp = stop)
                    }
                    if (entities.isNotEmpty()) {
                        mediaDao.replaceChannelEpg(epgId, entities)
                        epgCache.remove(epgId)
                    }
                    entities.isNotEmpty()
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { checkAccountFailure(e); null }
            }
            successfulRequests += results.count { it != null }
            failedRequests += results.count { it == null }
            if (failedRequests > 0) return ChannelEpgResult(successfulRequests, failedRequests, hasListings)
            hasListings = hasListings || results.any { it == true }
            // Unsupported servers should not incur hundreds of failing requests.
            if (!hasListings) return ChannelEpgResult(successfulRequests, failedRequests, false)
        }
        return ChannelEpgResult(successfulRequests, failedRequests, hasListings)
    }

    private suspend fun downloadEpgFile(file: File, fetch: suspend () -> okhttp3.ResponseBody) {
        val temporary = File(file.path + ".tmp")
        try {
            fetch().use { response ->
                response.byteStream().buffered().use { input ->
                    input.mark(2)
                    val gzip = input.read() == 0x1f && input.read() == 0x8b
                    input.reset()
                    val decoded = if (gzip) GZIPInputStream(input) else input
                    temporary.outputStream().use { output ->
                        val buffer = ByteArray(32 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = decoded.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            check(temporary.length() > 0 && temporary.renameTo(file)) { "Kunde inte spara EPG" }
        } finally { temporary.delete() }
    }

    private fun categoryKey(id: String) = java.security.MessageDigest.getInstance("SHA-256")
        .digest(id.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun accountCacheKey(): String {
        if (session.storageSuffix.isNotEmpty()) return session.storageSuffix
        val account = session.getLogin()?.let { "${it.first}|${it.second}" }.orEmpty()
        return java.security.MessageDigest.getInstance("SHA-256")
            .digest(account.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
    }

    suspend fun performInitialProvisioning(user: String, pass: String, onProgress: (String) -> Unit) = withContext(Dispatchers.IO) {
        onProgress("Synkar Live...")
        syncLibrary(user, pass)
        onProgress("Synk klar!")
    }

    private suspend fun syncPiconsFromGithub(forceRefresh: Boolean) = withContext(Dispatchers.IO) {
        StartupDiagnostics.timed("picon_github") {
        if (!forceRefresh && mediaDao.getAllPicons().isNotEmpty()) return@withContext

        try {
            val githubUrl = "https://api.github.com/repos/tv-logo/tv-logos/contents/countries/nordic/sweden"
            val files = api.getGithubFiles(githubUrl)
            
            val piconEntities = files.filter { it.name.endsWith(".png", true) || it.name.endsWith(".jpg", true) }.map { file ->
                val cleanName = file.name.substringBeforeLast(".")
                    .lowercase()
                    .replace(" ", "")
                    .replace("-", "")
                    .replace("_", "")
                    .replace(".", "")
                
                com.example.mmtv.database.PiconEntity(
                    name = cleanName,
                    url = file.downloadUrl ?: ""
                )
            }
            
            if (piconEntities.isNotEmpty()) {
                mediaDao.insertPicons(piconEntities)
            }
        } catch (e: Exception) {
            android.util.Log.w("MediaRepository", e.javaClass.simpleName)
        }
        }
    }

    private suspend fun parseAndStore(file: File, isClearFirst: Boolean): Int = withContext(Dispatchers.IO) {
        val batch = mutableListOf<EpgEntity>()
        val channels = mutableListOf<ChannelEntity>()
        val channelNamesMap = mutableMapOf<String, String>()
        var importedProgrammes = 0
        var isFirstBatch = true
        val selectedChannels = mediaDao.getMediaByType(MediaType.LIVE)
            .filter { it.categoryId in session.getSyncCategories(MediaType.LIVE) }
        val allowedIds = selectedChannels.mapNotNull { it.epgId?.takeIf(String::isNotBlank) }.toMutableSet()
        val allowedNames = selectedChannels.map { normalizeEpgChannelName(it.title) }.filter { it.isNotEmpty() }.toSet()
        val now = System.currentTimeMillis() / 1000
        val endLimit = now + 7 * 24 * 60 * 60

        file.inputStream().use { input ->
            epgParser.parseStreaming(
                input,
                onChannelParsed = { id, displayName, icon ->
                    if (id in allowedIds || normalizeEpgChannelName(displayName.orEmpty()) in allowedNames) {
                        allowedIds.add(id)
                        channels.add(ChannelEntity(id, displayName, icon))
                        if (displayName != null) channelNamesMap[id] = displayName
                        if (channels.size >= 100) {
                            mediaDao.insertChannels(ArrayList(channels))
                            channels.clear()
                        }
                    }
                },
                acceptChannel = { it in allowedIds },
                onProgrammeParsed = { epgId, it ->
                    if ((it.stopTimestamp ?: 0L) > now && (it.startTimestamp ?: 0L) < endLimit) {
                        batch.add(EpgEntity(
                            epgId = epgId,
                            channelName = channelNamesMap[epgId],
                            title = it.title,
                            description = it.description,
                            startTimestamp = it.startTimestamp ?: 0L,
                            stopTimestamp = it.stopTimestamp ?: 0L,
                            icon = it.icon
                        ))
                        importedProgrammes++

                        if (batch.size >= 500) {
                            if (isFirstBatch && isClearFirst) {
                                mediaDao.clearEpg()
                            }
                            isFirstBatch = false
                            mediaDao.insertEpg(ArrayList(batch))
                            batch.clear()
                        }
                    }
                }
            )
        }

        if (channels.isNotEmpty()) mediaDao.insertChannels(channels)
        if (batch.isNotEmpty()) {
            if (isFirstBatch && isClearFirst) mediaDao.clearEpg()
            mediaDao.insertEpg(batch)
        }
        importedProgrammes
    }

    private suspend fun parseAndStoreExternalEpg(file: File, targetChannels: List<MediaEntity>): Int = withContext(Dispatchers.IO) {
        if (targetChannels.isEmpty() || !file.exists()) return@withContext 0

        // Bygg variant-mappning för kanaler som saknar EPG
        val variantToChannelMap = mutableMapOf<String, MutableList<MediaEntity>>()
        for (channel in targetChannels) {
            val variants = getSearchVariants(channel.title)
            val epgId = channel.epgId?.takeIf(String::isNotBlank)
            if (epgId != null) {
                val cleanEpgId = epgId.lowercase().substringBefore(".").replace(Regex("[^a-z0-9]"), "")
                if (cleanEpgId.isNotEmpty()) {
                    registerExternalEpgTarget(variantToChannelMap, cleanEpgId, channel)
                    registerExternalEpgTarget(variantToChannelMap, "${cleanEpgId}se", channel)
                }
            }
            for (variant in variants) {
                registerExternalEpgTarget(variantToChannelMap, variant, channel)
            }
        }

        val xmlChannelToMediaMap = mutableMapOf<String, List<MediaEntity>>()
        val batch = mutableListOf<EpgEntity>()
        var importedProgrammes = 0
        val now = System.currentTimeMillis() / 1000
        val endLimit = now + 7 * 24 * 60 * 60

        file.inputStream().use { input ->
            epgParser.parseStreaming(
                input,
                onChannelParsed = { xmlId, displayName, icon ->
                    val xmlVariants = (getSearchVariants(displayName.orEmpty()) + getSearchVariants(xmlId)).distinct()
                    val matchedChannels = resolveExternalEpgTargets(xmlVariants, variantToChannelMap)
                    if (matchedChannels.isNotEmpty()) {
                        xmlChannelToMediaMap[xmlId] = matchedChannels
                    }
                },
                acceptChannel = { xmlId -> xmlId in xmlChannelToMediaMap },
                onProgrammeParsed = { xmlId, it ->
                    val matchedChannels = xmlChannelToMediaMap[xmlId].orEmpty()
                    if (matchedChannels.isNotEmpty() && (it.stopTimestamp ?: 0L) > now && (it.startTimestamp ?: 0L) < endLimit) {
                        for (media in matchedChannels) {
                            batch.add(EpgEntity(
                                epgId = media.externalEpgTargetId(),
                                channelName = media.title,
                                title = decodeEpgText(it.title),
                                description = decodeEpgText(it.description),
                                startTimestamp = it.startTimestamp ?: 0L,
                                stopTimestamp = it.stopTimestamp ?: 0L,
                                icon = it.icon
                            ))
                            importedProgrammes++

                            if (batch.size >= 500) {
                                mediaDao.insertEpg(ArrayList(batch))
                                batch.clear()
                            }
                        }
                    }
                }
            )
        }

        if (batch.isNotEmpty()) {
            mediaDao.insertEpg(batch)
        }
        importedProgrammes
    }

    suspend fun getEpgForChannel(epgId: String?, channelName: String? = null): List<EpgListing> = withContext(Dispatchers.IO) {
        val cacheKey = epgId ?: channelName ?: return@withContext emptyList<EpgListing>()
        epgCache[cacheKey]?.let { return@withContext it }

        val now = System.currentTimeMillis() / 1000
        val endLimit = now + (48 * 60 * 60) // Öka till 48h för att vara säkrare vid tidszonsskillnader
        
        if (epgId != null) {
            val exactMatch = mediaDao.getEpgForChannelWithLimit(epgId, now - 3600, endLimit) // -1h för marginal
            if (exactMatch.isNotEmpty()) {
                val result = exactMatch.map { it.toEpgListing() }
                epgCache[cacheKey] = result
                return@withContext result
            }
        }

        if (channelName != null) {
            val searchName = getSearchName(channelName)
            val fuzzyMatch = mediaDao.findEpgByFuzzyName(channelName, searchName, epgId, now - 3600, endLimit)
            if (fuzzyMatch.isNotEmpty()) {
                val result = fuzzyMatch.map { it.toEpgListing() }
                epgCache[cacheKey] = result
                return@withContext result
            }
        }
        
        emptyList<EpgListing>()
    }

    /**
     * Hämtar en hel kanalgrupp i några få indexerade SQLite-frågor. Detta körs när
     * kategorin laddas, aldrig när användaren flyttar fokus i overlayen.
     */
    suspend fun getEpgForChannels(epgIds: Collection<String>): Map<String, List<EpgListing>> = withContext(Dispatchers.IO) {
        if (epgIds.isEmpty()) return@withContext emptyMap()
        val now = System.currentTimeMillis() / 1000
        val endLimit = now + (48 * 60 * 60)
        epgIds.distinct().chunked(900)
            .flatMap { mediaDao.getEpgForChannelsWithLimit(it, now - 3600, endLimit) }
            .groupBy { it.epgId }
            .mapValues { (_, entities) -> entities.map { it.toEpgListing() } }
    }

    suspend fun getEpgForChannels(
        epgIds: Collection<String>,
        windowStartTimestamp: Long,
        windowEndTimestamp: Long
    ): Map<String, List<EpgListing>> = withContext(Dispatchers.IO) {
        if (epgIds.isEmpty() || windowEndTimestamp <= windowStartTimestamp) {
            return@withContext emptyMap()
        }
        epgIds.distinct().chunked(900)
            .flatMap {
                mediaDao.getEpgForChannelsWithLimit(
                    epgIds = it,
                    currentTime = windowStartTimestamp,
                    endLimit = windowEndTimestamp
                )
            }
            .groupBy { it.epgId }
            .mapValues { (_, entities) -> entities.map { it.toEpgListing() } }
    }

    suspend fun getIconForChannel(epgId: String?, channelName: String?): String? = withContext(Dispatchers.IO) {
        val cacheKey = epgId ?: channelName ?: return@withContext null
        if (iconCache.containsKey(cacheKey)) return@withContext iconCache[cacheKey]

        val piconMap = getPiconFileMap()

        fun findLocalPath(target: String): String? {
            if (target.isEmpty()) return null
            piconMap[target]?.let { return "file://$it" }
            return null
        }

        var result: String? = null

        // 1. Kolla lokalt via kanalnamn med alla sökkombinationer
        if (session.getUseLocalPicons() && channelName != null) {
            val variants = getSearchVariants(channelName)
            for (variant in variants) {
                result = findLocalPath(variant)
                if (result != null) break
            }
        }

        // 2. Kolla lokalt via EPG-ID (t.ex. "SVT1.se" -> "svt1", "svt1se")
        if (session.getUseLocalPicons() && result == null && epgId != null) {
            val cleanEpgId = epgId.lowercase().substringBefore(".").replace(Regex("[^a-z0-9]"), "")
            if (cleanEpgId.isNotEmpty()) {
                val epgVariants = listOf(cleanEpgId, "${cleanEpgId}se", "${cleanEpgId}sweden")
                for (variant in epgVariants) {
                    result = findLocalPath(variant)
                    if (result != null) break
                }
            }
        }

        // 3. Fallback till GitHub Picons
        if (result == null && channelName != null) {
            val variants = getSearchVariants(channelName)
            for (variant in variants) {
                val githubPicon = mediaDao.getPiconByName(variant)
                if (githubPicon != null && githubPicon.url.isNotBlank()) {
                    result = githubPicon.url
                    break
                }
            }
        }

        if (result == null && epgId != null) {
            val cleanEpgId = epgId.lowercase().substringBefore(".").replace(Regex("[^a-z0-9]"), "")
            if (cleanEpgId.isNotEmpty()) {
                val githubPicon = mediaDao.getPiconByName(cleanEpgId)
                if (githubPicon != null && githubPicon.url.isNotBlank()) {
                    result = githubPicon.url
                }
            }
        }

        // 4. Sista utväg: Serverns egen ikon
        if (result == null && epgId != null) {
            val icon = mediaDao.getIconByEpgId(epgId)
            if (icon != null && icon.isNotBlank()) result = icon
        }

        iconCache[cacheKey] = result
        result
    }

    private fun cleanChannelName(name: String): String {
        var cleaned = name
            .replace(Regex("\\(.*?\\)"), "")
            .replace(Regex("\\[.*?\\]"), "")
            .replace("|", "")
            .replace(".", " ")

        val prefixRegex = Regex("(?i)^([a-z]{1,3}\\s?[:|\\-]\\s?|SE\\s+|SWE\\s+)")
        cleaned = cleaned.replace(prefixRegex, "")

        return cleaned.trim()
    }

    private fun getSearchName(name: String): String {
        val variants = getSearchVariants(name)
        return variants.firstOrNull() ?: name.lowercase().replace(Regex("[^a-z0-9]"), "")
    }

    private fun getSearchVariants(name: String): List<String> {
        if (name.isBlank()) return emptyList()

        val variants = mutableListOf<String>()

        // 1. Ta bort allt inom parenteser eller hakparenteser, t.ex. (SE), [SWE], (1080p)
        var cleaned = name
            .replace(Regex("\\(.*?\\)"), " ")
            .replace(Regex("\\[.*?\\]"), " ")

        // 2. Ta bort vanliga IPTV-prefix i början av namnet (t.ex. "SE:", "SE :", "SE |", "SE -", "SWE:", "SVERIGE:", "NO:", "DK:", "FI:", "VIP:", "PPV:")
        val prefixRegex = Regex("(?i)^([a-z]{1,3}\\s*[:|\\-_]\\s*|SVERIGE\\s*[:|\\-_]\\s*|SWEDEN\\s*[:|\\-_]\\s*|VIP\\s*[:|\\-_]\\s*|PPV\\s*[:|\\-_]\\s*)")
        cleaned = cleaned.replace(prefixRegex, " ").trim()

        // 3. Ta bort kvalitetstaggar och vanliga IPTV-suffix (t.ex. FHD, HD, UHD, 4K, SD, RAW, HEVC, H265, 50FPS, 1080P, 720P, BACKUP, ALT)
        val qualityRegex = Regex("(?i)\\b(FHD|HD|UHD|4K|SD|RAW|HEVC|H265|50FPS|1080P|720P|BACKUP|ALT|BACK|SWEDEN|SE|SWE)\\b")
        val withoutQuality = cleaned.replace(qualityRegex, " ").trim()

        fun toCleanKey(s: String): String = s.lowercase().replace(Regex("[^a-z0-9]"), "")

        val keyBasic = toCleanKey(cleaned)
        val keyNoQuality = toCleanKey(withoutQuality)

        if (keyNoQuality.isNotEmpty()) {
            variants.add(keyNoQuality)
            variants.add("${keyNoQuality}se")
            variants.add("${keyNoQuality}sweden")
        }

        if (keyBasic.isNotEmpty() && keyBasic != keyNoQuality) {
            variants.add(keyBasic)
            variants.add("${keyBasic}se")
            variants.add("${keyBasic}sweden")
        }

        // Hantera specialfall för svenska kanaler
        if (keyNoQuality.contains("svtbarn") || keyNoQuality.contains("barnkanalen")) {
            variants.add("barnkanalen")
            variants.add("svtbarn")
            variants.add("svtbarnkanalen")
            variants.add("svtbarnse")
        }

        if (keyNoQuality.contains("sjuan")) {
            variants.add("sjuan")
            variants.add("sjuan7")
            variants.add("sjuanse")
            variants.add("sjuan7sweden")
        }

        return variants.distinct()
    }

    private fun EpgEntity.toEpgListing() = EpgListing(
        id = id.toString(),
        epgId = epgId,
        title = title,
        description = description,
        start = null,
        end = null,
        startTimestamp = startTimestamp,
        stopTimestamp = stopTimestamp,
        icon = icon
    )

    private fun parseDateToUnix(dateStr: String?): Long {
        if (dateStr.isNullOrBlank()) return 0L
        val formats = listOf(
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd",
            "yyyyMMddHHmmss"
        )
        for (format in formats) {
            try {
                val sdf = java.text.SimpleDateFormat(format, java.util.Locale.US)
                val date = sdf.parse(dateStr)
                if (date != null) return date.time / 1000L
            } catch (e: Exception) {}
        }
        return dateStr.toLongOrNull() ?: 0L
    }

    private suspend fun <T> getCachedOrFetch(
        cacheKey: String, 
        fetcher: suspend () -> T, 
        typeToken: TypeToken<T>, 
        forceRefresh: Boolean = false,
        maxAgeMs: Long = RefreshPolicy.CATEGORIES,
        valid: (T) -> Boolean = { true }
    ): T = withContext(Dispatchers.IO) {
        val kind = if (cacheKey.startsWith("channel_epg_")) NetworkDiagnostics.Kind.EPG else NetworkDiagnostics.Kind.CATALOG
        val cacheFile = File(cacheDir, "${accountCacheKey()}_$cacheKey.json")
        val now = System.currentTimeMillis()
        if (!forceRefresh && cacheFile.exists() && RefreshPolicy.fresh(cacheFile.lastModified(), maxAgeMs, now)) {
            try {
                val json = cacheFile.bufferedReader().use { it.readText() }
                val cached = gson.fromJson<T>(json, typeToken.type)
                val usable = when (cached) {
                    is List<*> -> cached.isNotEmpty()
                    is EpgResponse -> cached.listings.orEmpty().any { (it.stopTimestamp ?: 0L) > now / 1000 }
                    else -> cached != null
                }
                if (usable && valid(cached)) {
                    NetworkDiagnostics.record(kind, NetworkDiagnostics.Phase.CACHE_HIT)
                    return@withContext cached
                }
            } catch (e: Exception) {
                android.util.Log.w("MediaRepository", e.javaClass.simpleName)
            }
        }
        NetworkDiagnostics.record(kind, NetworkDiagnostics.Phase.CACHE_MISS)
        val data = fetcher()
        ensureCurrent()
        if (!valid(data)) throw CatalogMetadataError()
        if (data is EpgResponse && data.listings.isNullOrEmpty()) return@withContext data
        if (data is List<*> && data.isEmpty()) return@withContext data
        try {
            val temp = File.createTempFile("catalog", ".tmp", cacheDir)
            try {
                temp.bufferedWriter().use { out -> gson.toJson(data, typeToken.type, out) }
                ensureCurrent()
                check(temp.renameTo(cacheFile))
            } finally {
                temp.delete()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("MediaRepository", e.javaClass.simpleName)
        }
        data
    }
}
