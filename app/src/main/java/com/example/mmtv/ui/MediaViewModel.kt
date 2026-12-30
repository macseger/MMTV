package com.example.mmtv.ui

import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.mmtv.api.SessionManager
import com.example.mmtv.player.PlaybackTraffic
import com.example.mmtv.BuildConfig
import com.example.mmtv.model.*
import com.example.mmtv.api.ApiClient
import com.example.mmtv.api.ProviderTraffic
import com.example.mmtv.api.ProviderStop
import com.example.mmtv.repository.MediaRepository
import com.example.mmtv.repository.guardedSync
import com.example.mmtv.repository.resumableSync
import com.example.mmtv.repository.ImportIssue
import com.example.mmtv.repository.RefreshResult
import com.example.mmtv.repository.TmdbEnrichmentCoordinator
import com.example.mmtv.repository.TmdbLookupRequest
import com.example.mmtv.repository.TmdbMetadataRepository
import com.example.mmtv.repository.DiscoveryRefreshStatus
import com.example.mmtv.repository.SyncActivity
import com.example.mmtv.repository.SyncActivity.Status
import com.example.mmtv.api.TmdbNetwork
import com.example.mmtv.util.StartupDiagnostics
import com.example.mmtv.util.OverlayDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

import com.example.mmtv.database.MediaDatabase
import com.example.mmtv.database.MediaEntity
import com.example.mmtv.player.MmtvPlayer
import androidx.media3.common.Player
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import androidx.palette.graphics.Palette
import android.graphics.drawable.BitmapDrawable
import coil.imageLoader
import coil.request.ImageRequest
import java.util.concurrent.ConcurrentHashMap
import com.example.mmtv.ui.theme.AccentColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb

data class MediaUiState(
    val liveCategories: List<GroupedMedia> = emptyList(),
    val movieCategories: List<GroupedMedia> = emptyList(),
    val seriesCategories: List<GroupedMedia> = emptyList(),
    val ppvCategories: List<GroupedMedia> = emptyList(),
    val isLoading: Boolean = true,
    val history: List<MediaSource> = emptyList()
) {
    val liveStreamsGrouped get() = liveCategories
    val movies get() = movieCategories
    val series get() = seriesCategories
}
enum class FavoriteTimelineStatus {
    IDLE,
    LOADING,
    READY,
    EMPTY,
    ERROR
}

data class FavoriteTimelineCacheKey(
    val orderedFavoriteChannelIds: List<Int>,
    val windowStartTimestamp: Long,
    val windowEndTimestamp: Long,
    val epgRevision: Long
)

data class FavoriteTimelineRow(
    val channel: MediaSource,
    val epgId: String,
    val programs: List<EpgListing>
)

data class FavoriteTimelineState(
    val status: FavoriteTimelineStatus = FavoriteTimelineStatus.IDLE,
    val rows: List<FavoriteTimelineRow> = emptyList(),
    val windowStartTimestamp: Long = 0L,
    val windowEndTimestamp: Long = 0L,
    val epgRevision: Long = 0L,
    val cacheKey: FavoriteTimelineCacheKey? = null,
    val errorMessage: String? = null
)

data class HomeLiveChannel(
    val media: MediaSource,
    val currentProgram: EpgListing? = null
)

data class InitialLivePlaybackSelection(
    val initialChannel: MediaSource,
    val fallbackChannel: MediaSource?,
    val allChannels: List<MediaSource>
)

class MediaViewModel(
    private val _repository: MediaRepository,
    private val sessionManager: SessionManager, 
    private val database: MediaDatabase,
    private val context: android.content.Context,
    private val tmdbMetadataRepository: TmdbMetadataRepository?
) : ViewModel() {

    private companion object {
        const val SEARCH_RESULTS_PER_TYPE = 100
        const val FAVORITE_TIMELINE_BUCKET_SECONDS = 30 * 60L
        const val FAVORITE_TIMELINE_WINDOW_SECONDS = 4 * 60 * 60L

    }

    internal val videoDiagnostics = VideoDiagnostics()
    private val playerFactory = MmtvPlayer(context)
    var exoPlayer: ExoPlayer? = null
        private set
    private var playerUsesLiveProfile: Boolean? = null

    // Stage B foundation: populated from cached Room data after catalog publication.
    // The number map excludes missing, non-positive, and duplicate provider numbers.
    private val cachedLiveChannelsByNumber = ConcurrentHashMap<Int, MediaSource>()
    private val cachedLiveCategoryPlaylists = ConcurrentHashMap<String, List<MediaSource>>()
    private var cachedLiveLookupJob: Job? = null
    private var homeLiveChannelsJob: Job? = null

    var isInPipMode by mutableStateOf(false)
    var isTvMode by mutableStateOf(sessionManager.getTvMode())

    fun toggleTvMode(enabled: Boolean) {
        isTvMode = enabled
        sessionManager.setTvMode(enabled)
    }

    private var playerAgent: String? = null
    private var streamOwner by mutableStateOf<PlaybackTraffic?>(null)

    internal fun ownsPlayback(owner: PlaybackTraffic) = streamOwner === owner

    private var activePositionKey: String? = null

    private fun saveActivePosition() {
        val key = activePositionKey ?: return
        activePositionKey = null
        val player = exoPlayer ?: return
        if (!sessionManager.isCurrent() || player.currentMediaItem == null) return
        val position = player.currentPosition
        val duration = player.duration
        val unknown = androidx.media3.common.C.TIME_UNSET
        if (position > 10_000 && (duration == unknown || position < duration - 5_000)) {
            sessionManager.savePlaybackPosition(key, position, duration)
        } else if (duration != unknown && position >= duration - 5_000) {
            sessionManager.clearPlaybackPosition(key)
        }
    }

    internal fun beginPlayback(owner: PlaybackTraffic) {
        if (!sessionManager.isCurrent()) return
        saveActivePosition()
        streamOwner?.stop()
        streamOwner = owner
        ProviderTraffic.begin(owner)
        sessionManager.interruptSyncForPlayback()
        exoPlayer?.stop()
        exoPlayer?.clearMediaItems()
    }

    internal fun preparePlayback(owner: PlaybackTraffic, item: MediaItem, key: String?) {
        if (!ownsPlayback(owner)) return
        exoPlayer?.setMediaSource(playerFactory.source(item, owner))
        activePositionKey = key
    }

    internal fun endPlayback(owner: PlaybackTraffic) {
        if (ownsPlayback(owner)) stopAndResetPlayer()
    }

    fun allowFallback(error: Throwable): Boolean {
        val host = sessionManager.getLogin()?.first ?: return false
        return ProviderStop.from(error) == null && !ProviderTraffic.limited(host)
    }

    fun getOrInitializePlayer(isLive: Boolean): ExoPlayer {
        val agent = sessionManager.userAgent()
        if (exoPlayer == null || playerUsesLiveProfile != isLive || playerAgent != agent) {
            stopAndResetPlayer()
            playerAgent = agent
            // LoadControl kan inte ändras i efterhand. Byt därför bara spelare när
            // användaren går mellan live-TV och VOD, aldrig vid vanligt kanalbyte.
            exoPlayer?.release()
            exoPlayer = playerFactory.createPlayer(isLive).apply {
                repeatMode = Player.REPEAT_MODE_OFF
            }
            playerUsesLiveProfile = isLive
        }
        return exoPlayer!!
    }

    fun enableVodStereoDownmix(inputChannelCount: Int): Boolean {
        return playerFactory.enableVodStereoDownmix(inputChannelCount)
    }

    fun disableVodStereoDownmix() {
        playerFactory.disableVodStereoDownmix()
    }

    fun stopAndResetPlayer() {
        saveActivePosition()
        streamOwner?.stop()
        streamOwner?.let(ProviderTraffic::end)
        streamOwner = null
        themeColorJob?.cancel()
        exoPlayer?.stop()
        exoPlayer?.clearMediaItems()
    }

    override fun onCleared() {
        stopAndResetPlayer()
        updateManager?.detach()
        super.onCleared()
        exoPlayer?.release()
        exoPlayer = null
        playerUsesLiveProfile = null
    }

    val repository: MediaRepository get() = _repository

    var uiState by mutableStateOf(MediaUiState())
        private set

    var syncCategoryOptions by mutableStateOf<Map<MediaType, List<GroupedMedia>>>(emptyMap())
        private set
    var showSyncSelection by mutableStateOf(false)
        private set
    var isLoadingSyncCategories by mutableStateOf(false)
        private set
    var showTvFavoritesDialog by mutableStateOf(false)
        private set

    fun openTvFavoritesDialog() {
        showTvFavoritesDialog = true
    }

    fun dismissTvFavoritesDialog() {
        showTvFavoritesDialog = false
    }

    suspend fun getAllLiveChannelsForFavorites(): List<MediaSource> = withContext(Dispatchers.IO) {
        mediaDao.getMediaByType(MediaType.LIVE)
            .filter { it.identity().usable() && it.categoryId in sessionManager.getSyncCategories(MediaType.LIVE) }
            .map { it.toMediaSource() }
    }

    fun saveLiveFavorites(channels: List<MediaSource>, orderedIds: List<Int>) {
        viewModelScope.launch(Dispatchers.IO) {
            if (!sessionManager.isCurrent()) return@launch
            val visible = channels.associate { it.id to it.identity() }
            mediaDao.updateLiveFavorites(visible.values.toSet(), orderedIds.map(visible::getValue))
            val updatedFavs = mediaDao.getFavorites()
                .filter { it.categoryId in sessionManager.getSyncCategories(it.type) }
                .map { it.toMediaSource() }

            withContext(Dispatchers.Main) {
                updateFavorites(updatedFavs)
                showTvFavoritesDialog = false

                val selectedSet = orderedIds.toSet()
                val favsForLive = updatedFavs.filter { it.type == MediaType.LIVE }.sortedBy { it.favoriteDate }
                favsForLive.forEach { item ->
                    val epgId = item.epgId?.takeIf { it.isNotBlank() } ?: "stream:${item.id}"
                    channelToEpgMap[item.id] = epgId
                }

                uiState = uiState.copy(
                    liveCategories = uiState.liveCategories.map { group ->
                        if (group.categoryId == "FAVORITES") {
                            group.copy(items = favsForLive)
                        } else {
                            group.copy(items = group.items.map { item ->
                                item.copy(isFavorite = item.id in selectedSet)
                            })
                        }
                    }
                )

                val favIndex = uiState.liveCategories.indexOfFirst { it.categoryId == "FAVORITES" }
                if (favIndex >= 0) {
                    preparedEpgCategoryIds.remove("FAVORITES")
                    prefetchEpgForCategory(favIndex)
                }

                showStatusMessage("Favoritlistan för TV har uppdaterats")
            }
        }
    }

    var startupError by mutableStateOf<String?>(null)
        private set
    var syncSelectionError by mutableStateOf<String?>(null)
        private set
    val requiresSyncSelection get() = !sessionManager.hasSyncSelection()
    fun selectedSyncCategories(type: MediaType) = sessionManager.getSyncCategories(type)

    fun openSyncSelection() {
        if (isFetching || isUpdatingBackground || isLoadingSyncCategories) return
        showSyncSelection = true
        syncSelectionError = null
        launchSync(picker = true) {
            try {
                val login = sessionManager.getLogin() ?: return@launchSync
                syncCategoryOptions = loadSyncCategoryOptions(login.second, login.third)
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (e is kotlinx.coroutines.CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
                syncSelectionError = catalogError(e)
            }
        }
    }

    private suspend fun loadSyncCategoryOptions(user: String, pass: String) =
        loadCategoryCatalog { type ->
            val options = _repository.getJustCategories(type, user, pass, includeUnselected = true)
            val ids = options.mapNotNull { it.categoryId }.toSet()
            check(ids.containsAll(sessionManager.getSyncCategories(type)))
            options
        }

    fun dismissStartupError() { startupError = null }

    fun dismissSyncSelection() { if (!requiresSyncSelection) showSyncSelection = false }

    fun saveSyncSelection(selection: Map<MediaType, Set<String>>) {
        if (isLoadingSyncCategories || syncSelectionError != null || selection.values.all { it.isEmpty() }) return
        val availableSelection = MediaType.entries.associateWith { type ->
            val options = syncCategoryOptions[type].orEmpty()
            if (options.isEmpty()) sessionManager.getSyncCategories(type)
            else selection[type].orEmpty().intersect(options.mapNotNull { it.categoryId }.toSet())
        }
        if (availableSelection.values.all { it.isEmpty() }) return
        sessionManager.saveSyncSelection(availableSelection)
        showSyncSelection = false
        updateFavorites(emptyList())
        _recentlyAdded.value = emptyList()
        _dbSearchResults.value = emptyList()
        lastLiveCategoryIndex = 0
        lastPpvCategoryIndex = 0
        lastMovieCategoryIndex = 0
        lastSeriesCategoryIndex = 0
        lastMovieCategoryKey = VodCategoryKey.All
        lastSeriesCategoryKey = VodCategoryKey.All
        vodMetadataIndexes.clear()
        vodMetadataIndexFingerprints.clear()
        uiState = MediaUiState()
        refreshDataManually()
    }

    var loginError by mutableStateOf<String?>(null)
        private set

    private var isFetching = false
    private var lastLoadedSeries: ContentIdentity? = null
    private var seriesDetailsRequestId = 0
    private var movieDetailsRequestId = 0
    private var movieDetailsJob: Job? = null
    private var activeTmdbDetailKey: DetailMetadataKey? = null
    private var tmdbDetailsJob: Job? = null
    private var discoveryJob: Job? = null
    var metadataSource by mutableStateOf(sessionManager.getMetadataSource())
        private set
    private val tmdbEnrichmentCoordinator = TmdbEnrichmentCoordinator(metadataSource)

    // Caches för Compose-reaktivitet utan suspending-overhead i UI-loopen
    val fullEpgData = mutableStateMapOf<String, List<EpgListing>>()
    val archiveEpgData = mutableStateMapOf<Int, List<EpgListing>>()
    private val archiveEpgLoading = mutableStateMapOf<Int, Boolean>()
    private val fetchingArchiveEpgIds = ConcurrentHashMap.newKeySet<Int>()
    private val prefetchingCategoryIds = ConcurrentHashMap.newKeySet<String>()
    private val preparedEpgCategoryIds = ConcurrentHashMap.newKeySet<String>()
    private val loadedFullEpgIds = ConcurrentHashMap.newKeySet<String>()
    private val categoryLoadJobs = mutableMapOf<MediaType, Job>()
    private val vodMetadataIndexes = mutableStateMapOf<MediaType, VodMetadataIndex>()
    private val vodMetadataIndexFingerprints = mutableMapOf<MediaType, Int>()
    var loadingCategory by mutableStateOf<Pair<MediaType, String?>?>(null)
        private set
    
    // Cache för nuvarande program och ikoner
    private val piconCache = mutableMapOf<String, String?>()
    val channelToEpgMap = mutableStateMapOf<Int, String>()

    var lastLiveCategoryIndex by mutableIntStateOf(0)
    internal suspend fun readPpv(selected: Set<String>) = withContext(Dispatchers.IO) {
        val categories = mediaDao.getCategoriesByType(MediaType.LIVE)
            .filter { it.categoryId in selected && isPpvCategory(it.categoryName) }
            .map { GroupedMedia(it.categoryName, emptyList(), it.categoryId) }
        val ids = categories.mapNotNull { it.categoryId }.toSet()
        val rows = if (ids.isEmpty()) emptyList() else mediaDao.getMediaByType(MediaType.LIVE)
            .filter { it.categoryId in ids }.map { it.toMediaSource() }
        ppvGroups(categories, rows, selected)
    }

    var lastPpvCategoryIndex by mutableIntStateOf(0)
    var lastMovieCategoryIndex by mutableIntStateOf(0)
    var lastSeriesCategoryIndex by mutableIntStateOf(0)
    var lastMovieCategoryKey by mutableStateOf<VodCategoryKey>(VodCategoryKey.All)
    var lastSeriesCategoryKey by mutableStateOf<VodCategoryKey>(VodCategoryKey.All)

    var selectedMedia by mutableStateOf<MediaSource?>(null)
    var playingEpisode by mutableStateOf<Episode?>(null)
    var currentPlaylist by mutableStateOf<List<MediaSource>>(emptyList())

    var homeLiveChannels by mutableStateOf<List<HomeLiveChannel>>(emptyList())
        private set

    var selectedSeriesInfo by mutableStateOf<SeriesInfoResponse?>(null)
    var selectedMovieInfo by mutableStateOf<MovieInfoResponse?>(null)
    private var keyedTmdbDetailMetadata by mutableStateOf<KeyedDetailMetadata?>(null)
    var discoveryMovies by mutableStateOf<List<HomeDiscoveryItem>>(emptyList())
        private set
    var discoverySeries by mutableStateOf<List<HomeDiscoveryItem>>(emptyList())
        private set
    var isDetailsLoading by mutableStateOf(false)

    var searchQuery by mutableStateOf("")

    var currentThemeColor by mutableStateOf(AccentColor)
        private set
    private var themeColorJob: kotlinx.coroutines.Job? = null

    fun updateThemeColorFromIcon(iconUrl: String?) {
        themeColorJob?.cancel()
        // Use a readable turquoise until a valid picon supplies its own color.
        currentThemeColor = AccentColor
        if (iconUrl.isNullOrBlank()) return

        themeColorJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val request = ImageRequest.Builder(context).data(iconUrl)
                    .size(128).allowHardware(false).build()
                val bitmap = (context.imageLoader.execute(request).drawable as? BitmapDrawable)?.bitmap
                    ?: return@launch
                val color = Palette.from(bitmap).generate().getVibrantColor(AccentColor.toArgb())
                withContext(Dispatchers.Main) { currentThemeColor = Color(color) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                // Missing/unreadable picons keep the turquoise fallback.
            }
        }
    }

    var updateStatus by mutableStateOf<String?>(null)
        private set

    private var updateStatusJob: kotlinx.coroutines.Job? = null

    fun showStatusMessage(message: String?, durationMs: Long = 5000L) {
        updateStatusJob?.cancel()
        updateStatus = message
        if (message != null && durationMs > 0) {
            updateStatusJob = viewModelScope.launch {
                delay(durationMs)
                if (updateStatus == message) {
                    updateStatus = null
                }
            }
        }
    }
    
    var isUpdatingBackground by mutableStateOf(false)
        private set

    private val mediaDao = database.mediaDao()
    private val _dbSearchResults = MutableStateFlow<List<MediaSource>>(emptyList())
    val dbSearchResults: StateFlow<List<MediaSource>> = _dbSearchResults.asStateFlow()

    private val _recentlyAdded = MutableStateFlow<List<MediaSource>>(emptyList())
    val recentlyAdded: StateFlow<List<MediaSource>> = _recentlyAdded.asStateFlow()

    private val _favorites = MutableStateFlow<List<MediaSource>>(emptyList())
    val favorites: StateFlow<List<MediaSource>> = _favorites.asStateFlow()
    private val favoriteTimelineLock = Any()
    private var favoriteTimelineGeneration = 0L
    private var favoriteTimelineEpgRevision = 0L
    private var favoriteTimelinePreparationJob: Job? = null
    private val _favoriteTimelineState = MutableStateFlow(FavoriteTimelineState())
    val favoriteTimelineState: StateFlow<FavoriteTimelineState> = _favoriteTimelineState.asStateFlow()

    private fun favoriteTimelineWindow(referenceTimestamp: Long): Pair<Long, Long> {
        val start = referenceTimestamp - (referenceTimestamp % FAVORITE_TIMELINE_BUCKET_SECONDS)
        return start to (start + FAVORITE_TIMELINE_WINDOW_SECONDS)
    }

    private fun orderedLiveFavoriteIds(items: List<MediaSource>): List<Int> =
        items.asSequence()
            .filter { it.type == MediaType.LIVE }
            .sortedBy { it.favoriteDate }
            .map { it.id }
            .toList()

    private fun updateFavorites(items: List<MediaSource>) {
        val referenceTimestamp = System.currentTimeMillis() / 1000
        val (windowStart, windowEnd) = favoriteTimelineWindow(referenceTimestamp)
        val newOrderedIds = orderedLiveFavoriteIds(items)

        synchronized(favoriteTimelineLock) {
            val oldOrderedIds = orderedLiveFavoriteIds(_favorites.value)
            if (oldOrderedIds != newOrderedIds) {
                favoriteTimelineGeneration++
                favoriteTimelinePreparationJob?.cancel()
                favoriteTimelinePreparationJob = null
                _favoriteTimelineState.value = FavoriteTimelineState(
                    epgRevision = favoriteTimelineEpgRevision
                )
            }
            _favorites.value = items

            if (newOrderedIds.isEmpty()) {
                favoriteTimelineGeneration++
                favoriteTimelinePreparationJob?.cancel()
                favoriteTimelinePreparationJob = null
                val key = FavoriteTimelineCacheKey(
                    orderedFavoriteChannelIds = emptyList(),
                    windowStartTimestamp = windowStart,
                    windowEndTimestamp = windowEnd,
                    epgRevision = favoriteTimelineEpgRevision
                )
                _favoriteTimelineState.value = FavoriteTimelineState(
                    status = FavoriteTimelineStatus.EMPTY,
                    windowStartTimestamp = windowStart,
                    windowEndTimestamp = windowEnd,
                    epgRevision = favoriteTimelineEpgRevision,
                    cacheKey = key
                )
            }
        }
    }

    private fun invalidateFavoriteTimeline(epgChanged: Boolean = false) {
        synchronized(favoriteTimelineLock) {
            favoriteTimelineGeneration++
            if (epgChanged) favoriteTimelineEpgRevision++
            favoriteTimelinePreparationJob?.cancel()
            favoriteTimelinePreparationJob = null
            _favoriteTimelineState.value = FavoriteTimelineState(
                epgRevision = favoriteTimelineEpgRevision
            )
        }
    }

    private fun publishFavoriteTimelineIfCurrent(
        generation: Long,
        state: FavoriteTimelineState
    ): Boolean = synchronized(favoriteTimelineLock) {
        if (generation != favoriteTimelineGeneration) {
            false
        } else {
            _favoriteTimelineState.value = state
            true
        }
    }

    fun prepareFavoriteTimeline(referenceTimestamp: Long = System.currentTimeMillis() / 1000) {
        val (windowStart, windowEnd) = favoriteTimelineWindow(referenceTimestamp)
        val favoritesSnapshot: List<MediaSource>
        val generation: Long
        val epgRevision: Long

        synchronized(favoriteTimelineLock) {
            favoriteTimelineGeneration++
            generation = favoriteTimelineGeneration
            epgRevision = favoriteTimelineEpgRevision
            favoriteTimelinePreparationJob?.cancel()
            favoritesSnapshot = _favorites.value
        }

        val preparationJob = viewModelScope.launch(Dispatchers.Default) {
            var cacheKey: FavoriteTimelineCacheKey? = null
            try {
                val orderedFavorites = favoritesSnapshot
                    .filter { it.type == MediaType.LIVE }
                    .sortedBy { it.favoriteDate }
                cacheKey = FavoriteTimelineCacheKey(
                    orderedFavoriteChannelIds = orderedFavorites.map { it.id },
                    windowStartTimestamp = windowStart,
                    windowEndTimestamp = windowEnd,
                    epgRevision = epgRevision
                )
                val hasWarmSnapshot = synchronized(favoriteTimelineLock) {
                    generation == favoriteTimelineGeneration &&
                        _favoriteTimelineState.value.cacheKey == cacheKey &&
                        (_favoriteTimelineState.value.status == FavoriteTimelineStatus.READY ||
                            _favoriteTimelineState.value.status == FavoriteTimelineStatus.EMPTY)
                }
                if (hasWarmSnapshot) return@launch

                if (!publishFavoriteTimelineIfCurrent(
                        generation,
                        FavoriteTimelineState(
                            status = FavoriteTimelineStatus.LOADING,
                            windowStartTimestamp = windowStart,
                            windowEndTimestamp = windowEnd,
                            epgRevision = epgRevision,
                            cacheKey = cacheKey
                        )
                    )
                ) return@launch

                if (orderedFavorites.isEmpty()) {
                    publishFavoriteTimelineIfCurrent(
                        generation,
                        FavoriteTimelineState(
                            status = FavoriteTimelineStatus.EMPTY,
                            windowStartTimestamp = windowStart,
                            windowEndTimestamp = windowEnd,
                            epgRevision = epgRevision,
                            cacheKey = cacheKey
                        )
                    )
                    return@launch
                }

                currentCoroutineContext().ensureActive()
                val epgIdsByChannel = orderedFavorites.associate { channel ->
                    channel.id to (
                        channelToEpgMap[channel.id]?.takeIf { it.isNotBlank() }
                            ?: channel.epgId?.takeIf { it.isNotBlank() }
                            ?: "stream:${channel.id}"
                    )
                }
                val epgById = _repository.getEpgForChannels(
                    epgIds = epgIdsByChannel.values,
                    windowStartTimestamp = windowStart,
                    windowEndTimestamp = windowEnd
                )
                currentCoroutineContext().ensureActive()

                val rows = orderedFavorites.map { channel ->
                    currentCoroutineContext().ensureActive()
                    val epgId = epgIdsByChannel.getValue(channel.id)
                    FavoriteTimelineRow(
                        channel = channel,
                        epgId = epgId,
                        programs = epgById[epgId].orEmpty().toList()
                    )
                }.toList()

                currentCoroutineContext().ensureActive()
                publishFavoriteTimelineIfCurrent(
                    generation,
                    FavoriteTimelineState(
                        status = FavoriteTimelineStatus.READY,
                        rows = rows,
                        windowStartTimestamp = windowStart,
                        windowEndTimestamp = windowEnd,
                        epgRevision = epgRevision,
                        cacheKey = cacheKey
                    )
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                publishFavoriteTimelineIfCurrent(
                    generation,
                    FavoriteTimelineState(
                        status = FavoriteTimelineStatus.ERROR,
                        windowStartTimestamp = windowStart,
                        windowEndTimestamp = windowEnd,
                        epgRevision = epgRevision,
                        cacheKey = cacheKey,
                        errorMessage = e.message ?: "Kunde inte läsa in favoriternas TV-tablå"
                    )
                )
            }
        }

        synchronized(favoriteTimelineLock) {
            if (generation == favoriteTimelineGeneration) {
                favoriteTimelinePreparationJob = preparationJob
            } else {
                preparationJob.cancel()
            }
        }
    }

    init {
        viewModelScope.launch {
            snapshotFlow { searchQuery }.collectLatest { query ->
                if (query.length < 2) {
                    _dbSearchResults.value = emptyList()
                    return@collectLatest
                }

                try {
                    delay(250)
                    val queryPattern = "%$query%"
                    val entities = withContext(Dispatchers.IO) {
                        val selectedCategories = MediaType.entries.associateWith { type ->
                            sessionManager.getSyncCategories(type).toList()
                        }
                        buildList {
                            for (type in MediaType.entries) {
                                currentCoroutineContext().ensureActive()
                                val categoryIds = selectedCategories.getValue(type)
                                if (categoryIds.isNotEmpty()) {
                                    addAll(
                                        mediaDao.searchMediaByType(
                                            query = queryPattern,
                                            type = type,
                                            categoryIds = categoryIds,
                                            limit = SEARCH_RESULTS_PER_TYPE
                                        )
                                    )
                                }
                            }
                        }
                    }
                    val results = withContext(Dispatchers.Default) {
                        val searchContext = currentCoroutineContext()
                        entities.map { entity ->
                            searchContext.ensureActive()
                            entity.toMediaSource()
                        }
                    }
                    currentCoroutineContext().ensureActive()
                    _dbSearchResults.value = results
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _dbSearchResults.value = emptyList()
                }
            }
        }
        
        viewModelScope.launch(Dispatchers.IO) {
            val favs = mediaDao.getFavorites()
            updateFavorites(favs.filter { it.categoryId in sessionManager.getSyncCategories(it.type) }.map { it.toMediaSource() })
        }
        
        viewModelScope.launch(Dispatchers.IO) {
            val recent = mediaDao.getRecentlyAdded()
            _recentlyAdded.value = recent.filter { it.categoryId in sessionManager.getSyncCategories(it.type) }.map { it.toMediaSource() }
        }
        
        viewModelScope.launch(Dispatchers.IO) {
            val now = System.currentTimeMillis() / 1000
            StartupDiagnostics.timed("delete_old_epg", "trigger=viewmodel_init") {
                mediaDao.deleteOldEpg(now)
            }
        }
    }

    private fun MediaEntity.toMediaSource(): MediaSource {
        val displayResolvedIcon = resolvedIcon.takeUnless {
            !sessionManager.getUseLocalPicons() && it?.startsWith("file://") == true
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

    /** Builds the Home Live row from canonical Room rows and a single batched EPG read. */
    fun loadHomeLiveChannels(history: List<MediaSource>) {
        homeLiveChannelsJob?.cancel()
        homeLiveChannelsJob = viewModelScope.launch(Dispatchers.IO) {
            val selectedCategories = sessionManager.getSyncCategories(MediaType.LIVE)
            val canonical = mediaDao.getMediaByType(MediaType.LIVE)
                .asSequence()
                .filter { it.id > 0 && it.categoryId in selectedCategories }
                .map { it.id to it.toMediaSource() }
                .toMap()

            val orderedIds = buildList {
                history.asSequence()
                    .filter { it.type == MediaType.LIVE && canonical[it.id]?.identity() == it.identity() }
                    .map { it.id }
                    .distinct()
                    .forEach { id -> if (canonical.containsKey(id)) add(id) }
            }.take(20)

            val media = orderedIds.mapNotNull { canonical[it] }
            val epgIds = media.associate { item ->
                item.id to (item.epgId?.takeIf { it.isNotBlank() } ?: "stream:${item.id}")
            }
            val epgById = _repository.getEpgForChannels(epgIds.values)
            val now = System.currentTimeMillis() / 1000
            val currentByMediaId = media.associate { item ->
                item.id to epgById[epgIds.getValue(item.id)].orEmpty().find {
                    (it.startTimestamp ?: 0L) <= now && (it.stopTimestamp ?: 0L) > now
                }
            }

            withContext(Dispatchers.Main) {
                channelToEpgMap.putAll(epgIds)
                epgById.forEach { (epgId, listings) -> fullEpgData[epgId] = listings }
                homeLiveChannels = media.map { HomeLiveChannel(it, currentByMediaId[it.id]) }
            }
        }
    }

    /** Resolves the bounded TopBar Live start from canonical Room rows in provider order. */
    suspend fun resolveInitialLivePlayback(history: List<MediaSource>): InitialLivePlaybackSelection? =
        withContext(Dispatchers.IO) {
            val selectedCategories = sessionManager.getSyncCategories(MediaType.LIVE)
            val allChannels = mediaDao.getMediaByType(MediaType.LIVE)
                .asSequence()
                .filter { it.id > 0 && it.categoryId in selectedCategories }
                .map { it.toMediaSource() }
                .distinctBy { it.id }
                .toList()
            if (allChannels.isEmpty()) return@withContext null

            val canonicalById = allChannels.associateBy { it.id }
            val latestHistoryChannel = history.asSequence()
                .filter { it.type == MediaType.LIVE && canonicalById[it.id]?.identity() == it.identity() }
                .map { it.id }
                .distinct()
                .mapNotNull(canonicalById::get)
                .firstOrNull()
            val initialChannel = latestHistoryChannel ?: allChannels.first()
            val initialIndex = allChannels.indexOfFirst { it.id == initialChannel.id }
            val fallbackChannel = if (allChannels.size > 1 && initialIndex >= 0) {
                allChannels[(initialIndex + 1) % allChannels.size]
                    .takeIf { it.id != initialChannel.id }
            } else {
                null
            }

            InitialLivePlaybackSelection(initialChannel, fallbackChannel, allChannels)
        }

    private var loggingIn = false

    suspend fun login(h: String, u: String, p: String, agent: String?): Boolean {
        if (loggingIn) return false
        loginError = null
        val host = ApiClient.normalizeHost(h)
        val user = u.trim()
        val pass = p.trim()
        if (host == null || user.isEmpty() || pass.isEmpty()) {
            loginError = "Ange en giltig serveradress, användarnamn och lösenord"
            return false
        }
        loggingIn = true
        return try {
            val id = SessionManager.fingerprint(host, user)
            val api = ApiClient.getClient(host, id, agent?.ifBlank { com.example.mmtv.api.ProviderAgent.default }
                ?: sessionManager.userAgent(id), login = true)
            val info = api.login(user, pass).userInfo
            loginError = ApiClient.accountError(info)
            if (loginError == null) sessionManager.saveLogin(host, user, pass, agent)
            loginError == null
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: ProviderStop) {
            loginError = when (e.status) {
                401, 403 -> "Leverantören nekade åtkomst."
                429, 503 -> "Leverantören begränsar anropen. Försök igen senare."
                else -> "Servern kunde inte slutföra inloggningen."
            }
            false
        } catch (_: Exception) {
            loginError = "Kunde inte logga in. Kontrollera serveradressen och anslutningen."
            false
        } finally {
            loggingIn = false
        }
    }

    fun logout() {
        stopAndResetPlayer()
        sessionManager.logout()
        startupError = null
        showSyncSelection = false
        syncCategoryOptions = emptyMap()
        uiState = MediaUiState()
        invalidateFavoriteTimeline(epgChanged = true)
        updateFavorites(emptyList())
        fullEpgData.clear()
        channelToEpgMap.clear()
        preparedEpgCategoryIds.clear()
        loadedFullEpgIds.clear()
        _dbSearchResults.value = emptyList()
    }

    fun refreshLists() {
        val creds = sessionManager.getLogin()
        if (creds != null) {
            fetchData(creds.second, creds.third, forceRefresh = true)
        }
    }

    fun setLiveCategoryByMediaId(mediaId: Int) {
        uiState.liveCategories.indexOfFirst { category ->
            category.items.any { it.id == mediaId }
        }.takeIf { it >= 0 }?.let { index ->
            lastLiveCategoryIndex = index
        }
    }

    private suspend fun loadSelectedRoomCatalog(): Map<MediaType, List<GroupedMedia>> =
        withContext(Dispatchers.IO) {
            MediaType.entries.associateWith { type ->
                val selected = sessionManager.getSyncCategories(type)
                StartupDiagnostics.timed("room_categories", "type=$type") {
                    mediaDao.getCategoriesByType(type)
                }.filter { it.categoryId in selected }
                    .distinctBy { it.categoryId }
                    .map { GroupedMedia(it.categoryName, emptyList(), it.categoryId) }
            }
        }

    private suspend fun visibleHistory(): List<MediaSource> = withContext(Dispatchers.IO) {
        sessionManager.getHistory().mapNotNull { saved ->
            if (saved.categoryId !in sessionManager.getSyncCategories(saved.type)) return@mapNotNull null
            val row = mediaDao.getMediaById(saved.id, saved.type) ?: return@mapNotNull null
            if (row.identity() != saved.identity()) return@mapNotNull null
            row.toMediaSource().copy(title = saved.title, catalogTitle = row.title)
        }
    }

    private suspend fun publishStartupCatalog(catalog: Map<MediaType, List<GroupedMedia>>) {
        val selection = MediaType.entries.associateWith(sessionManager::getSyncCategories)
        val allFavs = withContext(Dispatchers.IO) { mediaDao.getFavorites() }
        val history = visibleHistory()

        fun groups(type: MediaType, previous: List<GroupedMedia>): List<GroupedMedia> {
            val categories = catalog[type].orEmpty().filter { it.categoryId in selection.getValue(type) }
            val retained = mergeStartupCategories(
                previous.filter { it.categoryId in selection.getValue(type) },
                categories
            )
            val favorites = allFavs.filter {
                it.type == type && it.categoryId in selection.getValue(type)
            }.map { it.toMediaSource() }.let { items ->
                if (type == MediaType.LIVE) items.sortedBy { it.favoriteDate } else items
            }
            val first = if (type == MediaType.LIVE) {
                GroupedMedia("📺 ALLA KANALER",
                    previous.firstOrNull { it.categoryId == "ALL_CHANNELS" }?.items.orEmpty(), "ALL_CHANNELS")
            } else {
                GroupedMedia("🕒 HISTORIK",
                    history.filter { it.type == type && it.categoryId in selection.getValue(type) },
                    "HISTORY")
            }
            return listOf(first, GroupedMedia("⭐ FAVORITER", favorites, "FAVORITES")) + retained
        }

        val oldState = uiState
        val live = groups(MediaType.LIVE, oldState.liveCategories)
        val movies = groups(MediaType.MOVIE, oldState.movieCategories)
        val series = groups(MediaType.SERIES, oldState.seriesCategories)
        val ppv = live.filter { category ->
            listOf("TV4 Play", "Viaplay", "Svensk Hockey.tv", "Telia play").any {
                category.title?.contains(it, ignoreCase = true) == true
            }
        }
        fun restoredIndex(old: List<GroupedMedia>, index: Int, updated: List<GroupedMedia>, fallback: Int = 0): Int {
            if (index < 0) return -1
            val id = old.getOrNull(index)?.categoryId
            return updated.indexOfFirst { id != null && it.categoryId == id }
                .takeIf { it >= 0 } ?: fallback.coerceIn(0, updated.lastIndex.coerceAtLeast(0))
        }
        val liveDefault = live.indexOfFirst { it.categoryId == "FAVORITES" && it.items.isNotEmpty() }
            .takeIf { it >= 0 } ?: if (live.size > 2) 2 else 0
        uiState = oldState.copy(
            history = history, liveCategories = live, movieCategories = movies, seriesCategories = series,
            ppvCategories = ppv
        )
        lastLiveCategoryIndex = restoredIndex(oldState.liveCategories, lastLiveCategoryIndex, live, liveDefault)
        lastMovieCategoryIndex = restoredIndex(oldState.movieCategories, lastMovieCategoryIndex, movies)
        lastSeriesCategoryIndex = restoredIndex(oldState.seriesCategories, lastSeriesCategoryIndex, series)
        lastPpvCategoryIndex = restoredIndex(oldState.ppvCategories, lastPpvCategoryIndex, ppv)
        updateFavorites(allFavs.filter { it.categoryId in selection.getValue(it.type) }.map { it.toMediaSource() })
    }

    private fun scheduleCachedLiveLookupRebuild() {
        cachedLiveLookupJob?.cancel()
        cachedLiveLookupJob = viewModelScope.launch(Dispatchers.IO) {
            val selected = sessionManager.getSyncCategories(MediaType.LIVE)
            val sources = mediaDao.getMediaByType(MediaType.LIVE)
                .filter { it.categoryId in selected }
                .map { it.toMediaSource() }

            val byNumber = sources
                .filter { it.serverChannelNumber != null && it.serverChannelNumber > 0 }
                .groupBy { it.serverChannelNumber!! }
                .filterValues { it.size == 1 }
                .mapValues { it.value.single() }
            val byCategory = sources
                .filter { !it.categoryId.isNullOrBlank() }
                .groupBy { it.categoryId!! }

            currentCoroutineContext().ensureActive()
            cachedLiveChannelsByNumber.clear()
            cachedLiveChannelsByNumber.putAll(byNumber)
            cachedLiveCategoryPlaylists.clear()
            cachedLiveCategoryPlaylists.putAll(byCategory)
        }
    }

    /** Cached-only lookup foundation for future global numeric channel entry. */
    fun getCachedLiveChannelByNumber(number: Int): MediaSource? =
        cachedLiveChannelsByNumber[number]

    /** Cached category playlist context for future global numeric channel jumps. */
    fun getCachedLiveCategoryPlaylist(categoryId: String): List<MediaSource> =
        cachedLiveCategoryPlaylists[categoryId].orEmpty()

    private suspend fun loadStartupItems(reload: Boolean = false) {
        StartupDiagnostics.timed("startup_items", "reload=$reload") {
        val initialRequests = listOf(
            MediaType.LIVE to uiState.liveCategories.getOrNull(lastLiveCategoryIndex),
            MediaType.LIVE to uiState.liveCategories.getOrNull(2),
            MediaType.LIVE to uiState.ppvCategories.getOrNull(lastPpvCategoryIndex),
            MediaType.MOVIE to uiState.movieCategories.getOrNull(lastMovieCategoryIndex),
            MediaType.MOVIE to uiState.movieCategories.getOrNull(2),
            MediaType.SERIES to uiState.seriesCategories.getOrNull(lastSeriesCategoryIndex),
            MediaType.SERIES to uiState.seriesCategories.getOrNull(2)
        )
        val loadedRequests = if (reload) {
            listOf(
                MediaType.LIVE to (uiState.liveCategories + uiState.ppvCategories),
                MediaType.MOVIE to uiState.movieCategories,
                MediaType.SERIES to uiState.seriesCategories
            ).flatMap { (type, groups) -> groups.filter { it.items.isNotEmpty() }.map { type to it } }
        } else emptyList()
        val requests = (initialRequests + loadedRequests).distinctBy { (type, group) -> type to group?.categoryId }
        for ((type, group) in requests) {
            if (group != null && (reload || group.items.isEmpty())) {
                loadCategoryItems(type, group.categoryId, prefetchEpg = false)
            }
        }
        }
    }

    val catalogStatus = database.catalogProgress.state
    private var syncCount = 0
    private var started = false

    fun startCatalog(user: String, pass: String, freshStart: Boolean) {
        if (started) return
        started = true
        fetchData(user, pass, diagnosticTrigger = if (freshStart) "process_startup" else "restore")
    }

    private fun RefreshResult.requireComplete() {
        if (isCompleteSuccess) return
        if (ImportIssue.TRANSPORT in issues) throw java.io.IOException()
        if (ImportIssue.METADATA in issues) throw com.example.mmtv.repository.CatalogMetadataError()
        error("Catalog storage failed")
    }

    private fun launchSync(
        context: kotlin.coroutines.CoroutineContext = kotlin.coroutines.EmptyCoroutineContext,
        picker: Boolean = false,
        startup: Boolean = false,
        catalog: Boolean = startup,
        block: suspend (Boolean) -> Unit
    ) = viewModelScope.launch(context, start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
        if (picker) isLoadingSyncCategories = true
        if (startup) isFetching = true
        syncCount++
        isUpdatingBackground = true
        try {
            guardedSync(database.syncMutex, sessionManager::isCurrent, {
                if (picker) isLoadingSyncCategories = false
                if (startup) {
                    isFetching = false
                    uiState = uiState.copy(isLoading = false)
                }
                syncCount--
                isUpdatingBackground = syncCount > 0
            }) {
                if (catalog) {
                    val host = sessionManager.getLogin()?.first ?: return@guardedSync
                    resumableSync(sessionManager::isCurrent, ProviderTraffic::playing,
                        { ProviderTraffic.cooldown(host) }, sessionManager::trackSync, block)
                } else {
                    while (ProviderTraffic.playing()) delay(250)
                    sessionManager.trackSync()
                    if (ProviderTraffic.playing()) throw SessionManager.PlaybackPriority()
                    currentCoroutineContext().ensureActive()
                    block(false)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            if (picker) showSyncSelection = false
            if (sessionManager.isCurrent() && syncCount == 0) showStatusMessage(null)
            throw e
        } catch (e: Exception) {
            if (sessionManager.isCurrent()) showStatusMessage(catalogError(e))
        }
    }

    fun fetchData(user: String, pass: String, forceRefresh: Boolean = false, onComplete: ((Boolean) -> Unit)? = null, diagnosticTrigger: String = "fetchData") {
        if (isFetching) {
            StartupDiagnostics.event("startup_skip", "reason=already_fetching trigger=$diagnosticTrigger force=$forceRefresh")
            return
        }
        startupError = null

        launchSync(StartupDiagnostics.Trigger("foreground:$diagnosticTrigger"), startup = true) { resuming ->
            val diagnosticSpan = StartupDiagnostics.start("foreground_startup", "force=$forceRefresh pending=${sessionManager.isSyncSelectionPending()}")
            var diagnosticOutcome = "returned"
            var contentAvailable = false
            var completionReported = false
            fun reportReady(success: Boolean) {
                if (!completionReported) {
                    completionReported = true
                    StartupDiagnostics.event("startup_ready", "span=${diagnosticSpan.id} success=$success elapsed_ms=${android.os.SystemClock.elapsedRealtime() - diagnosticSpan.started}")
                    onComplete?.invoke(success)
                }
            }
            uiState = uiState.copy(isLoading = true)
            try {
                StartupDiagnostics.rows(mediaDao, "startup_before")
                // Returning users can browse Room content before any catalog/network work.
                val hasSyncSelection = sessionManager.hasSyncSelection()
                val localCatalog = if (hasSyncSelection) loadSelectedRoomCatalog() else emptyMap()
                val roomCatalogUsable = localCatalog.values.any { it.isNotEmpty() }
                val catalogOwnerMatches = hasSyncSelection && (sessionManager.isCatalogOwnedByCurrentAccount() ||
                    MediaType.entries.any { mediaDao.checkpoints(it).isNotEmpty() })
                StartupDiagnostics.event(
                    "cached_ready_gate",
                    "syncSelection=$hasSyncSelection roomUsable=$roomCatalogUsable " +
                        "ownerMatch=$catalogOwnerMatches force=$forceRefresh"
                )
                if (hasSyncSelection && roomCatalogUsable && catalogOwnerMatches) {
                    publishStartupCatalog(localCatalog)
                    loadStartupItems()
                    contentAvailable = true
                    if (!forceRefresh && !sessionManager.isSyncSelectionPending()) {
                        // Cached returning users are ready once the Room-backed catalog and
                        // initial visible items are published. Network and maintenance work
                        // below remains owned by this ViewModel coroutine.
                        uiState = uiState.copy(isLoading = false)
                        StartupDiagnostics.event("startup_ready_cached", "span=${diagnosticSpan.id}")
                        reportReady(true)
                        scheduleCachedLiveLookupRebuild()
                        refreshHomeDiscovery()
                    }
                }

                // Existing selections are rendered from Room. Only the picker needs all categories.
                syncCategoryOptions = if (hasSyncSelection) localCatalog else {
                    showStatusMessage("Hämtar kategorier...")
                    loadSyncCategoryOptions(user, pass)
                }
                if (!hasSyncSelection && syncCategoryOptions.values.all { it.isEmpty() }) {
                    startupError = "Kunde inte hämta några kategorier från servern. Kontrollera server-URL och anslutningen."
                    showStatusMessage(null)
                    reportReady(false)
                    return@launchSync
                }
                if (!sessionManager.hasSyncSelection()) {
                    showSyncSelection = true
                    showStatusMessage(null)
                    reportReady(true)
                    return@launchSync
                }

                // Explicit refresh bypasses cache. Saving a selection reuses the picker response.

                val manual = forceRefresh && !resuming && !sessionManager.isSyncSelectionPending()
                val needsLibrarySync = manual || _repository.needsLibrarySync()
                StartupDiagnostics.event("library_decision", "sync=$needsLibrarySync force=$forceRefresh pending=${sessionManager.isSyncSelectionPending()}")
                if (needsLibrarySync) {
                    showStatusMessage("Synkar valda kategorier...")
                    val libraryResult = try {
                        _repository.syncLibrary(user, pass, manual, retryOnly = diagnosticTrigger == "retry")
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val partial = loadSelectedRoomCatalog()
                        if (partial.values.any { it.isNotEmpty() }) {
                            contentAvailable = true
                            publishStartupCatalog(partial)
                            loadStartupItems(reload = true)
                        }
                        throw e
                    }
                    // Room is authoritative after the import. Publish its category
                    // snapshot before loading items so first-login UI sees every group.
                    val displayCatalog = loadSelectedRoomCatalog()
                    contentAvailable = displayCatalog.values.any { it.isNotEmpty() }
                    if (!contentAvailable) libraryResult.requireComplete()
                    publishStartupCatalog(displayCatalog)
                    loadStartupItems(reload = true)
                    libraryResult.requireComplete()
                    scheduleCachedLiveLookupRebuild()
                    uiState = uiState.copy(isLoading = false)
                    reportReady(true)
                }

                // Local picons are prepared only after cached READY; this keeps the fast path unchanged.
                val iconsChanged = _repository.extractPiconsIfNeeded(
                    rematchExisting = sessionManager.getUseLocalPicons()
                )
                invalidateFavoriteTimeline()
                if (needsLibrarySync) _repository.resolveLiveIcons()

                if (needsLibrarySync || iconsChanged) {
                    // Refresh displayed data after icon changes without discarding other loaded lists.
                    val loadedLiveIds = (uiState.liveCategories + uiState.ppvCategories)
                        .filter { it.items.isNotEmpty() }.mapNotNull { it.categoryId }.distinct()
                    for (id in loadedLiveIds) {
                        loadCategoryItems(MediaType.LIVE, id, prefetchEpg = false)
                    }
                    val selected = MediaType.entries.associateWith(sessionManager::getSyncCategories)
                    _recentlyAdded.value = withContext(Dispatchers.IO) {
                        mediaDao.getRecentlyAdded().filter { it.categoryId in selected.getValue(it.type) }
                            .map { it.toMediaSource() }
                    }
                }
                prefetchEpgForCategory(lastLiveCategoryIndex)
                if (needsLibrarySync) showStatusMessage("Innehållet är uppdaterat")
                reportReady(true)
                scheduleCachedLiveLookupRebuild()
                refreshHomeDiscovery()
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                startupError = catalogError(e)
                showStatusMessage(null)
                reportReady(false)
            } catch (e: kotlinx.coroutines.CancellationException) {
                if (e is SessionManager.PlaybackPriority) showStatusMessage(null)
                diagnosticOutcome = "cancelled"
                throw e
            } catch (e: Exception) {
                diagnosticOutcome = "caught_${e.javaClass.simpleName}"
                if (!contentAvailable) {
                    startupError = catalogError(e)
                    showStatusMessage(null)
                } else {
                    showStatusMessage(catalogError(e))
                }
                reportReady(false)
            } finally {
                try {
                    StartupDiagnostics.rows(mediaDao, "startup_after")
                    StartupDiagnostics.event("startup_state_end", "pending=${sessionManager.isSyncSelectionPending()}")
                } finally {
                    StartupDiagnostics.end(diagnosticSpan, diagnosticOutcome)
                }
            }
        }
    }

    fun loadItemsForCategory(type: MediaType, categoryId: String?): Job {
        categoryLoadJobs[type]?.cancel()
        val loadingKey = type to categoryId
        return viewModelScope.launch {
            loadingCategory = loadingKey
            try {
                loadCategoryItems(type, categoryId)
            } finally {
                if (loadingCategory == loadingKey) loadingCategory = null
            }
        }.also { categoryLoadJobs[type] = it }
    }

    /** Loads the real VOD categories used by the UI's synthetic "all" filter. */
    fun loadAllItemsForType(type: MediaType): Job {
        val loadingKey = type to "__ALL_VOD__"
        categoryLoadJobs[type]
            ?.takeIf { it.isActive && loadingCategory == loadingKey }
            ?.let { return it }
        categoryLoadJobs[type]?.cancel()
        return viewModelScope.launch {
            val groups = when (type) {
                MediaType.MOVIE -> uiState.movieCategories
                MediaType.SERIES -> uiState.seriesCategories
                MediaType.LIVE -> emptyList()
            }.filter {
                it.categoryId != null && it.categoryId != "HISTORY" && it.categoryId != "FAVORITES"
            }
            if (groups.isEmpty()) return@launch
            if (groups.all { it.items.isNotEmpty() }) {
                updateVodMetadataIndex(type, groups.flatMap { it.items })
                return@launch
            }

            loadingCategory = loadingKey
            try {
                val categoryIds = groups.mapNotNull { it.categoryId }.toSet()
                val itemsByCategory = withContext(Dispatchers.IO) {
                    mediaDao.getMediaByType(type)
                        .asSequence()
                        .filter { it.categoryId in categoryIds }
                        .map { it.toMediaSource() }
                        .groupBy { it.categoryId }
                        .mapValues { (_, items) -> items.sortedByDescending { it.addedDate } }
                }
                currentCoroutineContext().ensureActive()

                uiState = when (type) {
                    MediaType.MOVIE -> uiState.copy(
                        movieCategories = uiState.movieCategories.map { group ->
                            group.categoryId?.takeIf(categoryIds::contains)
                                ?.let { group.copy(items = itemsByCategory[it].orEmpty()) }
                                ?: group
                        }
                    )
                    MediaType.SERIES -> uiState.copy(
                        seriesCategories = uiState.seriesCategories.map { group ->
                            group.categoryId?.takeIf(categoryIds::contains)
                                ?.let { group.copy(items = itemsByCategory[it].orEmpty()) }
                                ?: group
                        }
                    )
                    MediaType.LIVE -> uiState
                }
                updateVodMetadataIndex(type, itemsByCategory.values.flatten())
            } finally {
                if (loadingCategory == loadingKey) loadingCategory = null
            }
        }.also { categoryLoadJobs[type] = it }
    }

    fun vodMetadataIndexFor(type: MediaType): VodMetadataIndex =
        vodMetadataIndexes[type] ?: VodMetadataIndex.Empty

    fun selectVodCategory(type: MediaType, key: VodCategoryKey) {
        if (type == MediaType.LIVE) return
        val groups = if (type == MediaType.MOVIE) uiState.movieCategories else uiState.seriesCategories
        when (type) {
            MediaType.MOVIE -> lastMovieCategoryKey = key
            MediaType.SERIES -> lastSeriesCategoryKey = key
            MediaType.LIVE -> Unit
        }
        when (key) {
            VodCategoryKey.All -> {
                if (type == MediaType.MOVIE) lastMovieCategoryIndex = -1 else lastSeriesCategoryIndex = -1
                loadAllItemsForType(type)
            }
            VodCategoryKey.History -> {
                val index = groups.indexOfFirst { it.categoryId == "HISTORY" }
                if (type == MediaType.MOVIE) lastMovieCategoryIndex = index else lastSeriesCategoryIndex = index
            }
            VodCategoryKey.Favorites -> {
                val index = groups.indexOfFirst { it.categoryId == "FAVORITES" }
                if (type == MediaType.MOVIE) lastMovieCategoryIndex = index else lastSeriesCategoryIndex = index
            }
            is VodCategoryKey.Provider -> {
                val index = groups.indexOfFirst { it.categoryId == key.categoryId }
                if (index >= 0) {
                    if (type == MediaType.MOVIE) lastMovieCategoryIndex = index else lastSeriesCategoryIndex = index
                    if (groups[index].items.isEmpty()) loadItemsForCategory(type, key.categoryId)
                }
            }
            VodCategoryKey.New, is VodCategoryKey.Genre -> Unit
        }
    }

    private suspend fun updateVodMetadataIndex(type: MediaType, media: List<MediaSource>) {
        if (type == MediaType.LIVE) return
        val distinctMedia = media.distinctBy { it.id }
        val fingerprint = distinctMedia.fold(1) { result, item ->
            31 * result + (31 * item.id + item.genre.hashCode())
        }
        if (vodMetadataIndexFingerprints[type] == fingerprint) return
        val index = withContext(Dispatchers.Default) { VodMetadataIndex.build(distinctMedia) }
        vodMetadataIndexFingerprints[type] = fingerprint
        vodMetadataIndexes[type] = index
    }

    private suspend fun loadCategoryItems(
        type: MediaType,
        categoryId: String?,
        prefetchEpg: Boolean = true
    ) {
        if (categoryId == null) return

        // Returnera tidigt för specialkategorier (Favoriter/Historik) som inte hämtas från API/DB-kategorier
        if (categoryId == "FAVORITES" || categoryId == "HISTORY") return

        val items = StartupDiagnostics.timed("room_category_items", "type=$type all_channels=${categoryId == "ALL_CHANNELS"}") {
        if (categoryId == "ALL_CHANNELS") {
            withContext(Dispatchers.IO) {
                val selected = sessionManager.getSyncCategories(MediaType.LIVE)
                mediaDao.getMediaByType(MediaType.LIVE).filter { it.categoryId in selected }.map { it.toMediaSource() }
            }
        } else {
            _repository.getMediaForCategory(type, categoryId)
        }
        }
        StartupDiagnostics.event("category_items_loaded", "type=$type count=${items.size}")
        currentCoroutineContext().ensureActive()

        // Mappa kanal-ID till EPG-ID direkt (Optimering: använd batch-uppdatering)
        if (type == MediaType.LIVE) {
            preparedEpgCategoryIds.remove(categoryId)
            val newMappings = withContext(Dispatchers.Default) {
                HashMap<Int, String>(items.size).apply {
                    items.forEach { item ->
                        item.epgId?.let { epgId -> put(item.id, epgId) }
                    }
                }
            }
            if (newMappings.isNotEmpty()) {
                channelToEpgMap.putAll(newMappings)
            }

            // Om detta är den aktuella spellistan i PlayerScreen, uppdatera den
            if (uiState.liveCategories.getOrNull(lastLiveCategoryIndex)?.categoryId == categoryId) {
                currentPlaylist = items
            }
        }

        uiState = when (type) {
            MediaType.LIVE -> uiState.copy(
                liveCategories = uiState.liveCategories.map {
                    if (it.categoryId == categoryId) it.copy(items = items) else it
                },
                ppvCategories = uiState.ppvCategories.map {
                    if (it.categoryId == categoryId) it.copy(items = items) else it
                }
            )
            MediaType.MOVIE -> uiState.copy(movieCategories = uiState.movieCategories.map {
                if (it.categoryId == categoryId) it.copy(items = items) else it
            })
            MediaType.SERIES -> uiState.copy(seriesCategories = uiState.seriesCategories.map {
                if (it.categoryId == categoryId) it.copy(items = items) else it
            })
        }

        // Kategorin måste finnas i uiState innan batchcachen kan byggas.
        if (prefetchEpg && type == MediaType.LIVE &&
            uiState.liveCategories.getOrNull(lastLiveCategoryIndex)?.categoryId == categoryId
        ) {
            prefetchEpgForCategory(lastLiveCategoryIndex)
        }
    }

    fun toggleFavorite(media: MediaSource) {
        viewModelScope.launch(Dispatchers.IO) {
            if (!sessionManager.isCurrent()) return@launch
            val newFavStatus = mediaDao.toggleFavorite(media.identity()) ?: return@launch
            withContext(Dispatchers.Main) {
                // Uppdatera selectedMedia om det är det vi tittar på
                if (selectedMedia?.identity() == media.identity()) {
                    selectedMedia = selectedMedia?.copy(isFavorite = newFavStatus)
                }

                // Uppdatera uiState-kategorier för att reflektera ändringen i listorna
                uiState = uiState.copy(
                    liveCategories = if (media.type == MediaType.LIVE) uiState.liveCategories.updateFavoriteInCategory(media, newFavStatus) else uiState.liveCategories,
                    movieCategories = if (media.type == MediaType.MOVIE) uiState.movieCategories.updateFavoriteInCategory(media, newFavStatus) else uiState.movieCategories,
                    seriesCategories = if (media.type == MediaType.SERIES) uiState.seriesCategories.updateFavoriteInCategory(media, newFavStatus) else uiState.seriesCategories
                )
                if (media.type == MediaType.LIVE) {
                    preparedEpgCategoryIds.remove("FAVORITES")
                }

                // Uppdatera favorites Flow för att trigga andra lyssnare (t.ex. sökning)
                val updatedFavs = mediaDao.getFavorites().filter { it.categoryId in sessionManager.getSyncCategories(it.type) }.map { it.toMediaSource() }
                updateFavorites(updatedFavs)
            }
        }
    }

    private fun List<GroupedMedia>.updateFavoriteInCategory(media: MediaSource, isFav: Boolean): List<GroupedMedia> {
        val updatedList = this.map { group ->
            group.copy(items = group.items.map { if (it.identity() == media.identity()) it.copy(isFavorite = isFav) else it })
        }

        // Uppdatera den dedikerade "FAVORITER"-kategorin om den finns
        return updatedList.map { group ->
            if (group.categoryId == "FAVORITES") {
                val currentItems = group.items.toMutableList()
                if (isFav) {
                    // Om det inte redan finns i Favoriter (och matchar typen), lägg till det
                    val itemToAdd = updatedList.flatMap { it.items }.find { it.identity() == media.identity() }
                    if (itemToAdd != null && currentItems.none { it.identity() == media.identity() }) {
                        if (media.type == MediaType.LIVE) currentItems.add(itemToAdd)
                        else currentItems.add(0, itemToAdd)
                    }
                } else {
                    currentItems.removeAll { it.identity() == media.identity() }
                }
                group.copy(items = currentItems)
            } else {
                group
            }
        }
    }

    fun prefetchEpgForCategory(categoryIndex: Int) {
        val category = uiState.liveStreamsGrouped.getOrNull(categoryIndex) ?: return
        val categoryKey = category.categoryId ?: "category_$categoryIndex"
        val itemsToPrefetch = category.items

        if (itemsToPrefetch.isEmpty() || preparedEpgCategoryIds.contains(categoryKey)) return
        if (!prefetchingCategoryIds.add(categoryKey)) return

        viewModelScope.launch(Dispatchers.Default) {
            val mappings = HashMap<Int, String>(itemsToPrefetch.size)
            val epgIds = LinkedHashSet<String>(itemsToPrefetch.size)
            itemsToPrefetch.forEach { item ->
                val epgId = item.epgId?.takeIf { it.isNotBlank() } ?: "stream:${item.id}"
                mappings[item.id] = epgId
                epgIds.add(epgId)
            }
            val missingEpgIds = epgIds.filterNot { loadedFullEpgIds.contains(it) }
            val diagnosticStart = OverlayDiagnostics.prefetchStart(
                categoryIndex,
                category.categoryId,
                itemsToPrefetch.size,
                mappings.size
            )
            var putAllEntries = 0

            try {
                withContext(Dispatchers.Main) {
                    channelToEpgMap.putAll(mappings)
                }

                if (missingEpgIds.isEmpty()) {
                    preparedEpgCategoryIds.add(categoryKey)
                    return@launch
                }

                val epgByChannel = _repository.getEpgForChannels(missingEpgIds)
                putAllEntries = epgByChannel.size
                withContext(Dispatchers.Main) {
                    epgByChannel.forEach { (key, data) -> if (key !in fullEpgData) fullEpgData[key] = data }
                    loadedFullEpgIds.addAll(missingEpgIds)
                }
                preparedEpgCategoryIds.add(categoryKey)
            } finally {
                OverlayDiagnostics.prefetchEnd(
                    categoryIndex,
                    diagnosticStart,
                    missingEpgIds.size,
                    putAllEntries
                )
                prefetchingCategoryIds.remove(categoryKey)
            }
        }
    }
    /** Läsning utan sidoeffekter; säker att anropa från en Composable. */
    fun getCachedFullEpgForId(id: Int): List<EpgListing> {
        val epgId = channelToEpgMap[id] ?: return emptyList()
        return fullEpgData[epgId].orEmpty()
    }

    fun getCachedArchiveEpgForId(id: Int): List<EpgListing> = archiveEpgData[id].orEmpty()

    fun isArchiveEpgLoading(id: Int): Boolean = archiveEpgLoading[id] == true

    private val archiveErrors = mutableStateMapOf<Int, Boolean>()
    fun archiveFailed(id: Int) = archiveErrors[id] == true

    internal suspend fun readCachedArchives(ids: Set<Int>) {
        val cached = _repository.cachedArchives(ids)
        cached.forEach { (id, rows) ->
            if (!isArchiveEpgLoading(id)) archiveEpgData[id] = rows
        }
    }

    fun loadArchiveEpg(media: MediaSource) {
        if (media.type != MediaType.LIVE || media.tvArchive != true ||
            !fetchingArchiveEpgIds.add(media.id)) return
        archiveErrors.remove(media.id)
        archiveEpgLoading[media.id] = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val listings = _repository.getFreshArchiveEpg(media.id)
                withContext(Dispatchers.Main) { archiveEpgData[media.id] = listings }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                withContext(Dispatchers.Main) { archiveErrors[media.id] = true }
            } finally {
                withContext(Dispatchers.Main + kotlinx.coroutines.NonCancellable) {
                    archiveEpgLoading[media.id] = false
                    fetchingArchiveEpgIds.remove(media.id)
                }
            }
        }
    }

    /** Ren cacheläsning för overlayen; startar aldrig databas eller nätverk. */
    fun getCachedCurrentEpgForId(id: Int, currentTime: Long = System.currentTimeMillis() / 1000): EpgListing? {
        return getCachedFullEpgForId(id).find {
            (it.startTimestamp ?: 0) <= currentTime && (it.stopTimestamp ?: 0) > currentTime
        }
    }

    /** Läsning utan sidoeffekter; säker att anropa från en Composable. */
    fun getCachedIconForId(id: Int, type: MediaType): String? =
        piconCache["${type}_$id"]

    /**
     * Bakåtkompatibel ingång för äldre Composables. Kanaldata förbereds per kategori
     * och får inte starta enskilda databas- eller nätverksuppslag medan en rad ritas.
     */
    fun loadChannelAssets(id: Int, type: MediaType, name: String? = null) {
        // Avsiktligt tom. EPG fylls med prefetchEpgForCategory och ikoner sparas vid
        // uppdatering av kanallistan. Parametrarna behålls tills alla gamla anrop är borta.
    }

    // Owned by LaunchedEffect, so scrolling or changing channel cancels queued work.
    suspend fun observeGuide(id: Int, current: Boolean = false) {
        delay(if (current) 200 else 450)
        while (sessionManager.isCurrent()) {
            try {
                val (key, listings) = _repository.visibleGuide(id, current) ?: return
                if (!sessionManager.isCurrent()) return
                channelToEpgMap[id] = key
                if (listings.isNotEmpty()) {
                    fullEpgData[key] = listings
                    synchronized(favoriteTimelineLock) {
                        val state = _favoriteTimelineState.value
                        if (state.rows.any { it.epgId == key }) {
                            _favoriteTimelineState.value = state.copy(rows = state.rows.map {
                                if (it.epgId == key) it.copy(programs = listings) else it
                            })
                        }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("Guide", e.javaClass.simpleName)
            }
            delay(5 * 60_000L)
        }
    }

    fun getEpgForId(id: Int, type: MediaType, name: String? = null): EpgListing? =
        if (type == MediaType.LIVE) getCachedCurrentEpgForId(id) else null

    fun getNextEpgForId(id: Int, type: MediaType, name: String? = null): EpgListing? {
        val current = getEpgForId(id, type, name) ?: return null
        
        val epgId = channelToEpgMap[id] ?: return null
        val listings = fullEpgData[epgId] ?: return null
        
        return listings.find { it.startTimestamp == current.stopTimestamp }
    }

    fun getIconForId(id: Int, type: MediaType, name: String? = null): String? {
        // Ikoner är färdigmatchade och sparade när användaren uppdaterar kanallistan.
        // UI:t använder alltid MediaSource.icon och gör aldrig namn-/databasuppslag här.
        return null
    }

    suspend fun getIconForChannel(id: Int, type: MediaType, name: String? = null): String? {
        return null
    }

    fun refreshDataManually() {
        val creds = sessionManager.getLogin() ?: return
        if (isUpdatingBackground || ProviderTraffic.limited(creds.first)) return
        fetchData(creds.second, creds.third, diagnosticTrigger = "retry")
    }

    fun refreshTvChannels() {
        if (isUpdatingBackground) return
        if (requiresSyncSelection) { openSyncSelection(); return }
        launchSync(catalog = true) { resuming ->
            try {
                val creds = sessionManager.getLogin() ?: return@launchSync
                showStatusMessage("Uppdaterar TV-kanaler...")

                withContext(Dispatchers.IO) {
                    val liveResult = _repository.syncLiveChannels(creds.second, creds.third, force = !resuming)
                    invalidateFavoriteTimeline()
                    _repository.resolveLiveIcons()

                    val liveData = loadSelectedRoomCatalog().getValue(MediaType.LIVE)
                    val allFavs = mediaDao.getFavorites()

                    withContext(Dispatchers.Main) {
                        val favsForType = allFavs.filter { it.type == MediaType.LIVE && it.categoryId in sessionManager.getSyncCategories(MediaType.LIVE) }.map { it.toMediaSource() }.sortedBy { it.favoriteDate }
                        uiState = uiState.copy(
                            liveCategories = listOf(
                                GroupedMedia(title = "📺 ALLA KANALER", categoryId = "ALL_CHANNELS", items = emptyList()),
                                GroupedMedia(title = "⭐ FAVORITER", categoryId = "FAVORITES", items = favsForType)
                            ) + liveData
                        )
                        loadItemsForCategory(MediaType.LIVE, liveData.firstOrNull()?.categoryId)
                    }
                    scheduleCachedLiveLookupRebuild()
                    liveResult.requireComplete()
                }

                showStatusMessage("Spellista för TV-Kanaler uppdaterades")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                showStatusMessage(catalogError(e))
            }
        }
    }

    fun refreshVodLibrary() {
        if (isUpdatingBackground) return
        if (requiresSyncSelection) { openSyncSelection(); return }
        launchSync(catalog = true) { resuming ->
            try {
                val creds = sessionManager.getLogin() ?: return@launchSync
                showStatusMessage("Uppdaterar film & serier...")

                withContext(Dispatchers.IO) {
                    val vodResult = _repository.syncVodLibrary(creds.second, creds.third, force = !resuming)
                    val catalog = loadSelectedRoomCatalog()
                    val movieData = catalog.getValue(MediaType.MOVIE)
                    val seriesData = catalog.getValue(MediaType.SERIES)
                    val allFavs = mediaDao.getFavorites()
                    val history = visibleHistory()

                    withContext(Dispatchers.Main) {
                        fun List<GroupedMedia>.withExtras(type: MediaType): List<GroupedMedia> {
                            val favsForType = allFavs.filter { it.type == type && it.categoryId in sessionManager.getSyncCategories(type) }.map { it.toMediaSource() }.let { if (type == MediaType.LIVE) it.sortedBy { item -> item.favoriteDate } else it }
                            val historyForType = history.filter { it.type == type && it.categoryId in sessionManager.getSyncCategories(type) }
                            return listOf(
                                GroupedMedia(title = "🕒 HISTORIK", categoryId = "HISTORY", items = historyForType),
                                GroupedMedia(title = "⭐ FAVORITER", categoryId = "FAVORITES", items = favsForType)
                            ) + this
                        }

                        uiState = uiState.copy(
                            history = history,
                            movieCategories = movieData.withExtras(MediaType.MOVIE),
                            seriesCategories = seriesData.withExtras(MediaType.SERIES)
                        )

                        loadItemsForCategory(MediaType.MOVIE, movieData.firstOrNull()?.categoryId)
                        loadItemsForCategory(MediaType.SERIES, seriesData.firstOrNull()?.categoryId)

                        _recentlyAdded.value = mediaDao.getRecentlyAdded().filter { it.categoryId in sessionManager.getSyncCategories(it.type) }.map { it.toMediaSource() }
                    }
                    vodResult.requireComplete()
                }

                showStatusMessage("Spellista för Film/Serier uppdaterades")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                showStatusMessage(catalogError(e))
            }
        }
    }

    val manualGuide = SyncActivity()
    val detailActivity = tmdbMetadataRepository?.detailActivity ?: SyncActivity()
    val trends = SyncActivity()

    internal fun swedishGuideChanged(enabled: Boolean) {
        invalidateFavoriteTimeline(epgChanged = true)
        fullEpgData.clear()
        preparedEpgCategoryIds.clear()
        loadedFullEpgIds.clear()
        if (enabled) viewModelScope.launch {
            if (!_repository.prepareSwedishGuide() && sessionManager.isCurrent() &&
                sessionManager.getUseExternalSwedishEpg() && !ProviderTraffic.playing()) {
                showStatusMessage("Svensk EPG är inte tillgänglig just nu")
            }
        }
    }

    fun refreshEpgOnly() {
        if (isUpdatingBackground) return
        if (requiresSyncSelection) { openSyncSelection(); return }
        launchSync {
            try {
                val creds = sessionManager.getLogin() ?: return@launchSync
                showStatusMessage("Uppdaterar tablåer...")
                invalidateFavoriteTimeline()
                manualGuide.observe { finish ->
                    check(_repository.fetchAndStoreEpg(creds.second, creds.third, forceRefresh = true).isCompleteSuccess)
                    finish(Status.COMPLETE)
                }
                invalidateFavoriteTimeline(epgChanged = true)
                fullEpgData.clear()
                preparedEpgCategoryIds.clear()
                loadedFullEpgIds.clear()
                showStatusMessage("TV-Tablån är uppdaterad")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                showStatusMessage(catalogError(e))
            }
        }
    }

    fun performOptimization() {
        launchSync {
            showStatusMessage("Optimerar databas...")
            withContext(Dispatchers.IO) {
                database.openHelper.writableDatabase.execSQL("VACUUM")
                mediaDao.deleteOldEpg(System.currentTimeMillis() / 1000)
            }
            showStatusMessage("Databasen har optimerats")
        }
    }

    fun setUseLocalPicons(enabled: Boolean) {
        sessionManager.setUseLocalPicons(enabled)
        piconCache.clear()
        _repository.invalidatePiconCaches()
        launchSync {
            showStatusMessage(if (enabled) "Lokala ikoner aktiveras..." else "Lokala ikoner avaktiveras...")
            if (enabled) {
                withContext(Dispatchers.IO) {
                    _repository.prepareLocalPiconsAfterLiveReplacement()
                }
            }
            publishStartupCatalog(loadSelectedRoomCatalog())
            loadStartupItems(reload = true)
            withContext(Dispatchers.Main) {
                showStatusMessage(if (enabled) "Lokala ikoner aktiverade" else "Lokala ikoner avaktiverade")
            }
        }
    }

    fun deleteFavorites() {
        viewModelScope.launch(Dispatchers.IO) {
            mediaDao.clearAllFavorites()
            withContext(Dispatchers.Main) {
                uiState = uiState.copy(
                    liveCategories = uiState.liveCategories.map { group ->
                        if (group.categoryId == "FAVORITES") group.copy(items = emptyList())
                        else group.copy(items = group.items.map { it.copy(isFavorite = false) })
                    },
                    movieCategories = uiState.movieCategories.map { group ->
                        if (group.categoryId == "FAVORITES") group.copy(items = emptyList())
                        else group.copy(items = group.items.map { it.copy(isFavorite = false) })
                    },
                    seriesCategories = uiState.seriesCategories.map { group ->
                        if (group.categoryId == "FAVORITES") group.copy(items = emptyList())
                        else group.copy(items = group.items.map { it.copy(isFavorite = false) })
                    }
                )
                updateFavorites(emptyList())
                // Uppdatera även selectedMedia om det är en favorit
                selectedMedia?.let {
                    if (it.isFavorite) {
                        selectedMedia = it.copy(isFavorite = false)
                    }
                }
            }
        }
    }

    fun loadSeriesInfo(media: MediaSource) {
        val seriesId = media.id
        if (lastLoadedSeries == media.identity() && selectedSeriesInfo != null) {
            offerSeriesTmdbYear(seriesId, selectedSeriesInfo)
            return
        }
        val requestId = ++seriesDetailsRequestId
        selectedSeriesInfo = null
        isDetailsLoading = true
        viewModelScope.launch {
            try {
                val creds = sessionManager.getLogin() ?: return@launch
                val info = _repository.api.getSeriesInfo(creds.second, creds.third, seriesId)
                if (requestId == seriesDetailsRequestId) {
                    sessionManager.restoreEpisodes(media, info.episodes.orEmpty().values.flatten())
                    selectedSeriesInfo = info
                    lastLoadedSeries = media.identity()
                    offerSeriesTmdbYear(seriesId, info)
                }
            } catch (e: Exception) {
                android.util.Log.w("MediaDetails", e.javaClass.simpleName)
            } finally {
                if (requestId == seriesDetailsRequestId) {
                    isDetailsLoading = false
                }
            }
        }
    }

    fun clearHistory() {
        sessionManager.clearHistory()
        uiState = uiState.copy(
            history = emptyList(),
            movieCategories = uiState.movieCategories.updateHistoryInCategory(emptyList(), MediaType.MOVIE),
            seriesCategories = uiState.seriesCategories.updateHistoryInCategory(emptyList(), MediaType.SERIES)
        )
    }

    fun clearAllFavorites() {
        deleteFavorites()
    }

    fun loadMovieInfo(movieId: Int) {
        val requestId = ++movieDetailsRequestId
        movieDetailsJob?.cancel()
        selectedMovieInfo = null
        isDetailsLoading = true
        movieDetailsJob = viewModelScope.launch {
            try {
                val creds = sessionManager.getLogin() ?: return@launch
                val info = _repository.api.getMovieInfo(creds.second, creds.third, movieId)
                if (requestId == movieDetailsRequestId) {
                    selectedMovieInfo = info
                    offerMovieTmdbYear(movieId, info)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("MediaDetails", e.javaClass.simpleName)
            } finally {
                if (requestId == movieDetailsRequestId) {
                    isDetailsLoading = false
                }
            }
        }
    }

    fun beginTmdbDetailEnrichment(media: MediaSource) {
        if (metadataSource != MetadataSource.TMDB) {
            clearTmdbEnrichmentState()
            return
        }
        val key = DetailMetadataKey(media.type, media.id)
        activeTmdbDetailKey = key
        tmdbDetailsJob?.cancel()
        keyedTmdbDetailMetadata = null
        val catalogTitle = media.title?.takeIf { it.isNotBlank() } ?: return
        tmdbEnrichmentCoordinator.begin(key, catalogTitle)?.let(::launchTmdbLookup)
    }

    /** Refreshes ranked TMDB discovery while returning only canonical local media. */
    fun refreshHomeDiscovery() {
        val discoveryRepository = tmdbMetadataRepository ?: run {
            discoveryMovies = emptyList()
            discoverySeries = emptyList()
            return
        }
        discoveryJob?.cancel()
        discoveryJob = viewModelScope.launch(Dispatchers.IO) {
            val selected = sessionManager.getSyncCategories(MediaType.MOVIE)
            val selectedSeries = sessionManager.getSyncCategories(MediaType.SERIES)
            val localMovies = mediaDao.getMediaByType(MediaType.MOVIE)
                .filter { it.categoryId in selected }
                .map { it.toMediaSource() }
            val localSeries = mediaDao.getMediaByType(MediaType.SERIES)
                .filter { it.categoryId in selectedSeries }
                .map { it.toMediaSource() }

            val persistent = discoveryRepository.loadPersistentDiscovery(localMovies, localSeries)
            withContext(Dispatchers.Main) {
                discoveryMovies = persistent.movies
                discoverySeries = persistent.series
            }

            val moviesFresh = discoveryRepository.isDiscoveryFresh(
                persistent.moviesCachedAt, persistent.savedMovies, persistent.movies.size
            )
            val seriesFresh = discoveryRepository.isDiscoveryFresh(
                persistent.seriesCachedAt, persistent.savedSeries, persistent.series.size
            )
            TmdbNetwork.diagnostic("movies fresh=$moviesFresh valid=${persistent.movies.size}/${persistent.savedMovies}")
            TmdbNetwork.diagnostic("series fresh=$seriesFresh valid=${persistent.series.size}/${persistent.savedSeries}")
            val moviesDue = !moviesFresh && localMovies.isNotEmpty()
            val seriesDue = !seriesFresh && localSeries.isNotEmpty()
            if (!moviesDue && !seriesDue) return@launch
            trends.observe { finish ->
                val results = listOfNotNull(
                    if (moviesDue) discoveryRepository.refreshMovies(localMovies).also {
                        if (it.status == DiscoveryRefreshStatus.SUCCESS) {
                            withContext(Dispatchers.Main) { discoveryMovies = it.items }
                        }
                    } else null,
                    if (seriesDue) discoveryRepository.refreshSeries(localSeries).also {
                        if (it.status == DiscoveryRefreshStatus.SUCCESS) {
                            withContext(Dispatchers.Main) { discoverySeries = it.items }
                        }
                    } else null
                )
                finish(when {
                    results.any { it.status == DiscoveryRefreshStatus.LIMITED } -> Status.LIMITED
                    results.any { it.status == DiscoveryRefreshStatus.FAILURE } -> Status.ERROR
                    results.all { it.items.isEmpty() } -> Status.EMPTY
                    else -> Status.COMPLETE
                })
            }
        }
    }

    fun tmdbDetailMetadataFor(type: MediaType, mediaId: Int): DetailMetadata? {
        val expectedKey = DetailMetadataKey(type, mediaId)
        return keyedTmdbDetailMetadata?.takeIf { it.key == expectedKey }?.metadata
    }

    suspend fun resolveMediaForDetails(media: MediaSource): MediaSource {
        if (media.type != MediaType.SERIES) return media
        val canonicalMedia = withContext(Dispatchers.IO) {
            mediaDao.getMediaById(media.id, MediaType.SERIES)?.takeIf { it.identity() == media.identity() }?.toMediaSource()
        }
        return resolveCanonicalSeriesDetailsMedia(media, canonicalMedia)
    }

    fun updateMetadataSource(source: MetadataSource) {
        sessionManager.setMetadataSource(source)
        metadataSource = source
        tmdbEnrichmentCoordinator.setMetadataSource(source)
        if (source == MetadataSource.PROVIDER) clearTmdbEnrichmentState()
    }

    private fun clearTmdbEnrichmentState() {
        tmdbDetailsJob?.cancel()
        tmdbDetailsJob = null
        activeTmdbDetailKey = null
        keyedTmdbDetailMetadata = null
        tmdbEnrichmentCoordinator.setMetadataSource(metadataSource)
    }

    private fun offerMovieTmdbYear(movieId: Int, info: MovieInfoResponse?) {
        val request = tmdbEnrichmentCoordinator.offerRefinedYear(
            DetailMetadataKey(MediaType.MOVIE, movieId),
            info?.info?.releaseDate
        )
        if (request != null) launchTmdbLookup(request)
    }

    private fun offerSeriesTmdbYear(seriesId: Int, info: SeriesInfoResponse?) {
        val request = tmdbEnrichmentCoordinator.offerRefinedYear(
            DetailMetadataKey(MediaType.SERIES, seriesId),
            info?.info?.releaseDate
        )
        if (request != null) launchTmdbLookup(request)
    }

    private fun launchTmdbLookup(request: TmdbLookupRequest) {
        val repository = tmdbMetadataRepository ?: return
        if (activeTmdbDetailKey != request.key || !tmdbEnrichmentCoordinator.isActive(request.key)) return

        tmdbDetailsJob = viewModelScope.launch {
            try {
                val metadata = repository.getMetadata(request)
                val completion = tmdbEnrichmentCoordinator.complete(request, metadata != null)
                if (completion.shouldPublish && activeTmdbDetailKey == request.key && metadata != null) {
                    keyedTmdbDetailMetadata = KeyedDetailMetadata(request.key, metadata)
                }
                completion.refinedRequest?.let(::launchTmdbLookup)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            }
        }
    }

    fun addToHistory(media: MediaSource, episode: Episode? = null) {
        sessionManager.addToHistory(media, episode)
        val latest = sessionManager.getHistory().firstOrNull() ?: return
        if (latest.identity() != media.identity()) return
        val newHistory = (listOf(latest) + uiState.history.filterNot {
            it.type == media.type && it.id == media.id
        }).take(50)
        uiState = uiState.copy(
            history = newHistory.filter { it.categoryId in sessionManager.getSyncCategories(it.type) },
            movieCategories = uiState.movieCategories.updateHistoryInCategory(newHistory, MediaType.MOVIE),
            seriesCategories = uiState.seriesCategories.updateHistoryInCategory(newHistory, MediaType.SERIES)
        )
    }

    private fun List<GroupedMedia>.updateHistoryInCategory(history: List<MediaSource>, type: MediaType): List<GroupedMedia> {
        return this.map { group ->
            if (group.categoryId == "HISTORY") {
                group.copy(items = history.filter { it.type == type && it.categoryId in sessionManager.getSyncCategories(type) })
            } else {
                group
            }
        }
    }

    // Nya fält för app-uppdatering
    var isCheckingForAppUpdate by mutableStateOf(false)
    var appUpdateInfo by mutableStateOf<com.example.mmtv.util.UpdateInfo?>(null)
    var isAppUpToDate by mutableStateOf(false)
    var appUpdateError by mutableStateOf<String?>(null)
    var isDownloadingAppUpdate by mutableStateOf(false)

    private val updateManager = if (BuildConfig.IS_DEV) null else com.example.mmtv.util.UpdateManager(context.applicationContext)

    fun restoreAppUpdate(onResult: (com.example.mmtv.util.UpdateInstallResult) -> Unit) {
        if (updateManager?.hasPendingDownload() == true) startAppUpdate(onResult)
    }

    fun checkForAppUpdate() {
        val manager = updateManager ?: return
        viewModelScope.launch {
            isCheckingForAppUpdate = true
            isAppUpToDate = false
            appUpdateError = null
            val result = manager.checkForUpdates(BuildConfig.VERSION_NAME)
            appUpdateInfo = result.updateInfo
            isAppUpToDate = result.isUpToDate
            appUpdateError = result.errorMessage
            isCheckingForAppUpdate = false
        }
    }

    fun startAppUpdate(
        onResult: (com.example.mmtv.util.UpdateInstallResult) -> Unit = {}
    ) {
        if (updateManager == null || isDownloadingAppUpdate) return
        val info = appUpdateInfo
        if (info == null && !updateManager.hasPendingDownload()) return
        isDownloadingAppUpdate = true
        appUpdateError = null
        val finished: (com.example.mmtv.util.UpdateInstallResult) -> Unit = { result ->
            isDownloadingAppUpdate = false
            when (result) {
                com.example.mmtv.util.UpdateInstallResult.Started -> {
                    appUpdateInfo = null
                    appUpdateError = null
                }
                com.example.mmtv.util.UpdateInstallResult.PermissionRequired -> {
                    appUpdateError = "MMTV behöver tillåtelse att installera appuppdateringar"
                }
                is com.example.mmtv.util.UpdateInstallResult.Failed -> {
                    appUpdateError = result.message
                }
            }
            onResult(result)
        }
        if (updateManager.hasPendingDownload()) {
            updateManager.restoreDownload(finished)
        } else if (info != null) {
            updateManager.downloadAndInstall(info.apkUrl, info.assetSize, finished)
        }
    }
}
