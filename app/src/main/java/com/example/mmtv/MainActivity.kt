package com.example.mmtv

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.view.doOnPreDraw
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.provider.Settings
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.mmtv.api.SessionManager
import com.example.mmtv.api.ProviderTraffic
import com.example.mmtv.api.NetworkDiagnostics.Phase
import com.example.mmtv.api.TmdbClient
import com.example.mmtv.repository.SyncActivity.Status
import com.example.mmtv.database.MediaDatabase
import com.example.mmtv.model.MediaType
import com.example.mmtv.model.MediaSource
import com.example.mmtv.model.playbackKey
import com.example.mmtv.model.EpgListing
import com.example.mmtv.repository.MediaRepository
import com.example.mmtv.repository.TmdbMetadataRepository
import com.example.mmtv.repository.buildVerifiedCatchupUrl
import com.example.mmtv.util.UpdateInstallResult
import com.example.mmtv.util.UpdateManager
import androidx.navigation.compose.currentBackStackEntryAsState
import com.example.mmtv.ui.*
import com.example.mmtv.ui.theme.MMTVTheme
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.KeyEventType
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.work.*
import com.example.mmtv.repository.DataSyncWorker
import java.util.concurrent.TimeUnit

private data class InitialLiveStartState(
    val playlist: List<MediaSource>,
    val fallbackChannel: MediaSource?,
    val currentAttemptChannelId: Int,
    val attemptCount: Int
)

class MainActivity : AppCompatActivity() {

    private lateinit var sharedViewModel: MediaViewModel

    private var stopped = false

    override fun onStart() {
        super.onStart()
        stopped = false
    }

    override fun onStop() {
        stopped = true
        super.onStop()
        // Also cover a navigation transition where the player entry already stopped.
        if (::sharedViewModel.isInitialized && !isInPictureInPictureMode && !isChangingConfigurations) {
            sharedViewModel.stopAndResetPlayer()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (::sharedViewModel.isInitialized) {
            sharedViewModel.isInPipMode = isInPictureInPictureMode
            if (stopped && !isInPictureInPictureMode) sharedViewModel.stopAndResetPlayer()
        }
    }

    private var activityGeneration = -1L

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong("mmtv_session_generation", activityGeneration)
    }

    private val launchTime = SystemClock.elapsedRealtime()
    private var firstFocus = true

    private fun markStartup(phase: String) {
        if (Log.isLoggable("MMTVStart", Log.DEBUG)) {
            Log.d("MMTVStart", "$phase elapsed_ms=${SystemClock.elapsedRealtime() - launchTime}")
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && firstFocus) {
            firstFocus = false
            markStartup("window_focus")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        markStartup("create")
        installSplashScreen()
        // Validate saved routes before Android restores them. Cold starts have no
        // routes to validate and can open encrypted preferences off the UI thread.
        val restored = savedInstanceState?.let { SessionManager(applicationContext) }
        if (restored != null) activityGeneration = restored.generation
        super.onCreate(savedInstanceState?.takeIf {
            it.getLong("mmtv_session_generation", -1L) == activityGeneration
        })
        enableEdgeToEdge()

        // Keep the existing splash artwork in a real, focusable app window.
        val launchView = FrameLayout(this).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            val size = (192 * resources.displayMetrics.density).toInt()
            addView(ImageView(context).apply { setImageResource(R.drawable.mmtv_icon) },
                FrameLayout.LayoutParams(size, size, android.view.Gravity.CENTER))
        }
        setContentView(launchView)
        launchView.doOnPreDraw { view ->
            view.post {
                if (isFinishing || isDestroyed) return@post
                markStartup("launch_frame")
                lifecycleScope.launch {
                    val session = restored ?: withContext(Dispatchers.IO) { SessionManager(applicationContext) }
                    activityGeneration = session.generation
                    markStartup("session_ready")
                    val database = withContext(Dispatchers.IO) {
                        MediaDatabase.getDatabase(applicationContext, session.storageSuffix)
                    }
                    markStartup("room_ready")
                    if (isFinishing) return@launch
                    showContent(session, database, savedInstanceState == null)
                    window.decorView.doOnPreDraw { markStartup("content_pre_draw") }
                }
            }
        }
    }

    private fun showContent(sessionManager: SessionManager, database: MediaDatabase, freshStart: Boolean) {
        setContent {
            MMTVTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    val context = LocalContext.current
                    val tmdbMetadataRepository = remember {
                        TmdbMetadataRepository(
                            apiFactory = { TmdbClient.create(BuildConfig.TMDB_READ_TOKEN) },
                            context = context.applicationContext,
                            storageSuffix = sessionManager.storageSuffix
                        )
                    }
                    val navController = rememberNavController()
                    
                    val loginInfo = sessionManager.getLogin()
                    val startDest = remember { if (loginInfo != null) "home" else "login" }

                    val repository = remember(sessionManager) {
                        MediaRepository(
                            database.mediaDao(),
                            context,
                            sessionManager,
                            database.catalogProgress
                        )
                    }
                    sharedViewModel = viewModel(
                        factory = MediaViewModelFactory(
                            repository = repository,
                            sessionManager = sessionManager,
                            database = database,
                            context = context,
                            tmdbMetadataRepository = tmdbMetadataRepository
                        )
                    )

                    var isProvisioning by remember { mutableStateOf(false) }
                    var provisioningStatus by remember { mutableStateOf("") }
                    var sectionEntryToken by remember { mutableIntStateOf(0) }
                    var explicitSectionRoute by remember { mutableStateOf<String?>(null) }
                    var initialLiveStartToken by remember { mutableIntStateOf(0) }
                    var initialLiveStartState by remember { mutableStateOf<InitialLiveStartState?>(null) }

                    LaunchedEffect(Unit) {
                        if (loginInfo != null) {
                            val (_, u, p) = loginInfo
                            sharedViewModel.startCatalog(u, p, freshStart = freshStart)
                            scheduleDataSync(context)
                        }
                    }

                    Box(modifier = Modifier.fillMaxSize()) {
                        val navBackStackEntry by navController.currentBackStackEntryAsState()
                        val currentRoute = navBackStackEntry?.destination?.route
                        val sections by sharedViewModel.catalogStatus.collectAsState()
                        val guide = sharedViewModel.manualGuide.recent()
                        val demand = sharedViewModel.repository.guideActivity.recent()
                        val epg = if (demand == Status.ACTIVE) demand else guide ?: demand
                        var waitSeconds by remember { mutableLongStateOf(0L) }
                        LaunchedEffect(sections, epg, sharedViewModel.startupError, sharedViewModel.updateStatus, currentRoute) {
                            val host = loginInfo?.first ?: return@LaunchedEffect
                            do {
                                val ms = ProviderTraffic.cooldown(host)
                                waitSeconds = ms / 1000 + if (ms % 1000 > 0) 1 else 0
                                if (ms > 0) kotlinx.coroutines.delay(minOf(ms, 1000L))
                            } while (ms > 0)
                        }
                        val syncText = sections.entries.joinToString("\n") { (type, section) ->
                            val name = when (type) {
                                MediaType.LIVE -> "Live"
                                MediaType.MOVIE -> "Filmer"
                                MediaType.SERIES -> "Serier"
                            }
                            "$name  ·  ${section.label(waitSeconds)}"
                        }
                        val paused = sections.values.any { it.phase == Phase.PAUSED }
                        var pauseNotice by remember { mutableStateOf(false) }
                        LaunchedEffect(paused) {
                            pauseNotice = paused
                            if (paused) {
                                kotlinx.coroutines.delay(3000)
                                pauseNotice = false
                            }
                        }
                        val incomplete = sections.values.any { it.unfinished }
                        val syncing = sections.values.any { it.phase == Phase.PROGRESS || it.phase == Phase.QUEUED }
                        val canRetry = waitSeconds == 0L && !sharedViewModel.isUpdatingBackground && !syncing
                        val showTopBar = currentRoute != "login" && currentRoute != "player/{url}" && currentRoute != "details"

                        val topBarHomeFocusRequester = remember { FocusRequester() }
                        val topBarLiveFocusRequester = remember { FocusRequester() }
                        
                        // Keep this outside the top bar so returning from playback cannot reclaim focus.
                        var initialHomeFocus by rememberSaveable {
                            mutableStateOf(freshStart && startDest == "home" && sharedViewModel.isTvMode)
                        }

                        var showExitDialog by remember { mutableStateOf(false) }
                        var showInstallPermissionDialog by remember { mutableStateOf(false) }
                        var installPermissionMessage by remember {
                            mutableStateOf("MMTV behöver tillåtelse att installera appuppdateringar.")
                        }
                        var updateErrorDialogMessage by remember { mutableStateOf<String?>(null) }
                        var waitingForInstallPermission by rememberSaveable { mutableStateOf(false) }

                        fun handleUpdateResult(result: UpdateInstallResult) {
                            when (result) {
                                UpdateInstallResult.Started -> {
                                    showInstallPermissionDialog = false
                                    updateErrorDialogMessage = null
                                }
                                UpdateInstallResult.PermissionRequired -> {
                                    installPermissionMessage = "MMTV behöver tillåtelse att installera appuppdateringar."
                                    showInstallPermissionDialog = true
                                }
                                is UpdateInstallResult.Failed -> {
                                    updateErrorDialogMessage = result.message
                                }
                            }
                        }

                        LaunchedEffect(sharedViewModel) {
                            sharedViewModel.restoreAppUpdate(::handleUpdateResult)
                        }

                        fun startPendingUpdate() {
                            sharedViewModel.startAppUpdate(::handleUpdateResult)
                        }

                        val installPermissionLauncher = rememberLauncherForActivityResult(
                            ActivityResultContracts.StartActivityForResult()
                        ) {
                            if (waitingForInstallPermission) {
                                waitingForInstallPermission = false
                                if (UpdateManager(context).canRequestPackageInstalls()) {
                                    startPendingUpdate()
                                } else {
                                    installPermissionMessage = "Installationsbehörighet saknas fortfarande. Aktivera den och försök igen."
                                    showInstallPermissionDialog = true
                                }
                            }
                        }

                        if (showExitDialog) {
                            AlertDialog(
                                onDismissRequest = { showExitDialog = false },
                                title = { Text("AVSLUTA MMTV", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Black) },
                                text = { Text("Vill du verkligen avsluta?", color = Color.White, style = MaterialTheme.typography.bodyLarge) },
                                containerColor = Color(0xFF1A1A1A),
                                shape = RoundedCornerShape(16.dp),
                                confirmButton = {
                                    var isExitFocused by remember { mutableStateOf(false) }
                                    Button(
                                        onClick = {
                                            if (::sharedViewModel.isInitialized) {
                                                sharedViewModel.stopAndResetPlayer()
                                            }
                                            (context as? android.app.Activity)?.finishAffinity()
                                        },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (isExitFocused) Color.Red else Color.Gray.copy(alpha = 0.2f),
                                            contentColor = if (isExitFocused) Color.White else Color.LightGray
                                        ),
                                        modifier = Modifier.onFocusChanged { state -> isExitFocused = state.isFocused }
                                    ) {
                                        Text("AVSLUTA", fontWeight = FontWeight.Bold)
                                    }
                                },
                                dismissButton = {
                                    var isCancelFocused by remember { mutableStateOf(false) }
                                    TextButton(
                                        onClick = { showExitDialog = false },
                                        modifier = Modifier.onFocusChanged { state -> isCancelFocused = state.isFocused },
                                        colors = ButtonDefaults.textButtonColors(
                                            contentColor = if (isCancelFocused) MaterialTheme.colorScheme.primary else Color.Gray
                                        )
                                    ) {
                                        Text("AVBRYT", fontWeight = FontWeight.Bold)
                                    }
                                }
                            )
                        }

                        if (showInstallPermissionDialog) {
                            AlertDialog(
                                onDismissRequest = { showInstallPermissionDialog = false },
                                title = {
                                    Text(
                                        "TILLÅT APPUPPDATERING",
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.Black
                                    )
                                },
                                text = {
                                    Text(
                                        installPermissionMessage,
                                        color = Color.White,
                                        style = MaterialTheme.typography.bodyLarge
                                    )
                                },
                                containerColor = Color(0xFF1A1A1A),
                                shape = RoundedCornerShape(16.dp),
                                confirmButton = {
                                    Button(
                                        onClick = {
                                            try {
                                                waitingForInstallPermission = true
                                                installPermissionLauncher.launch(
                                                    Intent(
                                                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                                        Uri.parse("package:${context.packageName}")
                                                    )
                                                )
                                                showInstallPermissionDialog = false
                                            } catch (e: ActivityNotFoundException) {
                                                waitingForInstallPermission = false
                                                installPermissionMessage = "Android kunde inte öppna inställningarna för appinstallationer."
                                                showInstallPermissionDialog = true
                                            } catch (e: SecurityException) {
                                                waitingForInstallPermission = false
                                                installPermissionMessage = "Android nekade åtkomst till inställningarna för appinstallationer."
                                                showInstallPermissionDialog = true
                                            } catch (e: Exception) {
                                                waitingForInstallPermission = false
                                                installPermissionMessage = "Android kunde inte öppna inställningarna för appinstallationer."
                                                showInstallPermissionDialog = true
                                            }
                                        }
                                    ) {
                                        Text("ÖPPNA INSTÄLLNINGAR", fontWeight = FontWeight.Bold)
                                    }
                                },
                                dismissButton = {
                                    TextButton(onClick = { showInstallPermissionDialog = false }) {
                                        Text("AVBRYT", fontWeight = FontWeight.Bold)
                                    }
                                }
                            )
                        }

                        updateErrorDialogMessage?.let { message ->
                            AlertDialog(
                                onDismissRequest = { updateErrorDialogMessage = null },
                                title = {
                                    Text(
                                        "UPPDATERING MISSLYCKADES",
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.Black
                                    )
                                },
                                text = { Text(message, color = Color.White, style = MaterialTheme.typography.bodyLarge) },
                                containerColor = Color(0xFF1A1A1A),
                                shape = RoundedCornerShape(16.dp),
                                confirmButton = {
                                    Button(onClick = { updateErrorDialogMessage = null }) {
                                        Text("OK", fontWeight = FontWeight.Bold)
                                    }
                                }
                            )
                        }

                        val navigateSection: (String) -> Unit = { dest ->
                            if (dest == "home" || dest == "live" || dest == "movies" || dest == "series") {
                                explicitSectionRoute = dest
                                sectionEntryToken++
                                when (dest) {
                                    "live" -> sharedViewModel.lastLiveCategoryIndex = 0
                                    "movies" -> {
                                        sharedViewModel.lastMovieCategoryIndex = -1
                                        sharedViewModel.lastMovieCategoryKey = VodCategoryKey.All
                                    }
                                    "series" -> {
                                        sharedViewModel.lastSeriesCategoryIndex = -1
                                        sharedViewModel.lastSeriesCategoryKey = VodCategoryKey.All
                                    }
                                }
                            }
                            navController.navigate(dest) {
                                popUpTo("home") { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        }
                        val startLive: () -> Unit = {
                            val entryToken = ++initialLiveStartToken
                            lifecycleScope.launch {
                                val selection = sharedViewModel.resolveInitialLivePlayback(
                                    sharedViewModel.uiState.history
                                ) ?: return@launch
                                if (entryToken != initialLiveStartToken) return@launch

                                sharedViewModel.lastLiveCategoryIndex = 0
                                initialLiveStartState = InitialLiveStartState(
                                    playlist = selection.allChannels,
                                    fallbackChannel = selection.fallbackChannel,
                                    currentAttemptChannelId = selection.initialChannel.id,
                                    attemptCount = 1
                                )
                                playMedia(
                                    navController,
                                    selection.initialChannel,
                                    sessionManager,
                                    sharedViewModel,
                                    selection.allChannels
                                )
                            }
                        }
                        val mobileBars = BuildConfig.IS_DEV && showTopBar && currentRoute != null
                        Scaffold(
                            modifier = Modifier.onKeyEvent { 
                                if (it.key == Key.Back && it.type == KeyEventType.KeyDown) {
                                    if (currentRoute == "home" || currentRoute == "login") {
                                        showExitDialog = true
                                        true
                                    } else false
                                } else false
                            },
                            topBar = {
                                if (mobileBars) {
                                    MobileHeader(currentRoute, navigateSection, sharedViewModel::refreshTvChannels, startLive)
                                } else if (!BuildConfig.IS_DEV && showTopBar) {
                                    TopBar(
                                        onRefreshTv = if (currentRoute == "home") {
                                            sharedViewModel::refreshTvChannels
                                        } else null,
                                        onNavigate = navigateSection,
                                        onLiveTvClick = startLive,
                                        searchQuery = sharedViewModel.searchQuery,
                                        onSearchQueryChange = { sharedViewModel.searchQuery = it },
                                        homeModifier = Modifier
                                            .focusRequester(topBarHomeFocusRequester)
                                            .then(if (initialHomeFocus) {
                                                Modifier.onGloballyPositioned { coordinates ->
                                                    if (initialHomeFocus && coordinates.isAttached) {
                                                        initialHomeFocus = false
                                                        if (navController.currentDestination?.route == "home") {
                                                            topBarHomeFocusRequester.requestFocus()
                                                        }
                                                    }
                                                }
                                            } else Modifier),
                                        liveTvFocusRequester = topBarLiveFocusRequester
                                    )
                                }
                            },
                            bottomBar = {
                                if (mobileBars) MobileTabs(currentRoute, navigateSection, topBarHomeFocusRequester)
                            },
                            containerColor = Color.Black
                        ) { paddingValues ->
                            val body = Modifier.fillMaxSize().padding(paddingValues)
                            Box(modifier = if (BuildConfig.IS_DEV) body.consumeWindowInsets(paddingValues) else body) {
                                NavHost(navController = navController, startDestination = startDest) {
                                    // ... composables ...
                                    composable("login") {
                                        LoginScreen(
                                            viewModel = sharedViewModel,
                                            onLogin = { h, u, p, agent ->
                                                lifecycleScope.launch {
                                                    if (sharedViewModel.login(h, u, p, agent)) restartSession()
                                                }
                                            },
                                            isProvisioning = isProvisioning,
                                            provisioningStatus = provisioningStatus
                                        )
                                    }
                                    
                                    val selectHomeMedia: (com.example.mmtv.model.MediaSource) -> Unit = { media ->
                                        sharedViewModel.addToHistory(media)
                                        if (media.type == MediaType.LIVE) {
                                            // Hitta kanalens original-kategori och sätt den som aktiv
                                            sharedViewModel.setLiveCategoryByMediaId(media.id)

                                            val currentPlaylist = sharedViewModel.uiState.liveStreamsGrouped.getOrNull(sharedViewModel.lastLiveCategoryIndex)?.items ?: emptyList()
                                            playMedia(navController, media, sessionManager, sharedViewModel, currentPlaylist)
                                        } else if (media.type == MediaType.SERIES) {
                                            lifecycleScope.launch {
                                                sharedViewModel.selectedMedia = sharedViewModel.resolveMediaForDetails(media)
                                                navController.navigate("details")
                                            }
                                        } else {
                                            sharedViewModel.selectedMedia = media
                                            navController.navigate("details")
                                        }
                                    }
                                    if (BuildConfig.IS_DEV) {
                                        composable("favorites") {
                                            MobileFavorites(sharedViewModel, selectHomeMedia)
                                        }
                                    }
                                    composable("home") {
                                        val reset = if (explicitSectionRoute == "home") sectionEntryToken else 0
                                        if (BuildConfig.IS_DEV) {
                                            MobileHome(sharedViewModel, reset, selectHomeMedia, navigateSection)
                                        } else {
                                            HomeScreen(
                                                viewModel = sharedViewModel,
                                                onNavigate = { dest -> navController.navigate(dest) },
                                                resetToTopToken = reset,
                                                onMediaSelected = selectHomeMedia,
                                                topBarFocusRequester = topBarHomeFocusRequester
                                            )
                                        }
                                    }

                                    composable("ppv") {
                                        val ppvCategories = sharedViewModel.uiState.ppvCategories
                                        
                                        PpvScreen(
                                            groupedList = ppvCategories,
                                            viewModel = sharedViewModel,
                                            initialCategoryIndex = sharedViewModel.lastPpvCategoryIndex,
                                            isTvMode = sharedViewModel.isTvMode,
                                            onCategoryChanged = { index ->
                                                sharedViewModel.lastPpvCategoryIndex = index
                                                val category = ppvCategories.getOrNull(index)
                                                if (category != null && category.items.isEmpty()) {
                                                    sharedViewModel.loadItemsForCategory(MediaType.LIVE, category.categoryId)
                                                }
                                            },
                                            onMediaSelected = { media -> 
                                                sharedViewModel.addToHistory(media)
                                                val currentPlaylist = sharedViewModel.uiState.ppvCategories.getOrNull(sharedViewModel.lastPpvCategoryIndex)?.items ?: emptyList()
                                                playMedia(navController, media, sessionManager, sharedViewModel, currentPlaylist)
                                            },
                                            topBarFocusRequester = topBarHomeFocusRequester
                                        )
                                    }

                                    composable("live") {
                                        val liveStreamsGrouped = sharedViewModel.uiState.liveStreamsGrouped
                                        
                                        MediaListScreen(
                                            groupedList = liveStreamsGrouped,
                                            viewModel = sharedViewModel,
                                            initialCategoryIndex = sharedViewModel.lastLiveCategoryIndex,
                                            initialMediaId = sharedViewModel.selectedMedia?.takeIf { it.type == MediaType.LIVE }?.id,
                                            isLive = true,
                                            isTvMode = sharedViewModel.isTvMode,
                                            resetToAllToken = if (explicitSectionRoute == "live") sectionEntryToken else 0,
                                            onCategoryChanged = { index ->
                                                sharedViewModel.lastLiveCategoryIndex = index
                                                val category = liveStreamsGrouped.getOrNull(index)
                                                if (category?.items?.isEmpty() == true) {
                                                    sharedViewModel.loadItemsForCategory(MediaType.LIVE, category.categoryId)
                                                }
                                                sharedViewModel.prefetchEpgForCategory(index)
                                            },
                                            onToggleFavorite = { sharedViewModel.toggleFavorite(it) },
                                            onMediaSelected = { media -> 
                                                sharedViewModel.addToHistory(media)
                                                val currentPlaylist = sharedViewModel.uiState.liveStreamsGrouped.getOrNull(sharedViewModel.lastLiveCategoryIndex)?.items ?: emptyList()
                                                playMedia(navController, media, sessionManager, sharedViewModel, currentPlaylist)
                                            },
                                            onBackPressed = { navController.popBackStack() },
                                            topBarFocusRequester = topBarHomeFocusRequester
                                        )
                                    }

                                    composable("catchup") {
                                        CatchUpScreen(
                                            viewModel = sharedViewModel,
                                            isTvMode = sharedViewModel.isTvMode,
                                            onPlayArchive = { media, listing, playlist ->
                                                playArchiveMedia(
                                                    navController = navController,
                                                    media = media,
                                                    listing = listing,
                                                    sessionManager = sessionManager,
                                                    viewModel = sharedViewModel,
                                                    playlist = playlist
                                                )
                                            },
                                            onBackPressed = { navController.popBackStack() }
                                        )
                                    }

                                    composable("ppv") {
                                        val ppvCategories = sharedViewModel.uiState.ppvCategories
                                        
                                        PpvScreen(
                                            groupedList = ppvCategories,
                                            viewModel = sharedViewModel,
                                            initialCategoryIndex = sharedViewModel.lastPpvCategoryIndex,
                                            isTvMode = sharedViewModel.isTvMode,
                                            onCategoryChanged = { index ->
                                                sharedViewModel.lastPpvCategoryIndex = index
                                                val category = ppvCategories.getOrNull(index)
                                                if (category != null && category.items.isEmpty()) {
                                                    sharedViewModel.loadItemsForCategory(MediaType.LIVE, category.categoryId)
                                                }
                                            },
                                            onMediaSelected = { media -> 
                                                sharedViewModel.addToHistory(media)
                                                val currentPlaylist = sharedViewModel.uiState.ppvCategories.getOrNull(sharedViewModel.lastPpvCategoryIndex)?.items ?: emptyList()
                                                playMedia(navController, media, sessionManager, sharedViewModel, currentPlaylist)
                                            },
                                            topBarFocusRequester = topBarHomeFocusRequester
                                        )
                                    }

                                    composable("movies") {
                                        // Om vi är på index 0 (Historik) och det är tomt, hoppa till index 1
                                        val movies = sharedViewModel.uiState.movies
                                        val initialIndex = if (sharedViewModel.lastMovieCategoryIndex == 0 && 
                                            movies.firstOrNull()?.items?.isEmpty() == true) {
                                            if (movies.size > 1) 1 else 0
                                        } else {
                                            sharedViewModel.lastMovieCategoryIndex
                                        }
                                            
                                        MediaListScreen(
                                            groupedList = movies,
                                            viewModel = sharedViewModel,
                                            initialCategoryIndex = sharedViewModel.lastMovieCategoryIndex,
                                            initialMediaId = sharedViewModel.selectedMedia?.takeIf { it.type == MediaType.MOVIE }?.id,
                                            isLive = false,
                                            isTvMode = sharedViewModel.isTvMode,
                                            mediaType = MediaType.MOVIE,
                                            initialVodCategoryKey = sharedViewModel.lastMovieCategoryKey,
                                            resetToAllToken = if (explicitSectionRoute == "movies") sectionEntryToken else 0,
                                            syntheticAllTitle = "ALLA FILMER",
                                            onVodCategorySelected = { key ->
                                                sharedViewModel.selectVodCategory(MediaType.MOVIE, key)
                                            },
                                            onCategoryChanged = { index -> 
                                                sharedViewModel.lastMovieCategoryIndex = index 
                                                val category = movies.getOrNull(index)
                                                if (category?.items?.isEmpty() == true) {
                                                    sharedViewModel.loadItemsForCategory(MediaType.MOVIE, category.categoryId)
                                                }
                                            },
                                            onToggleFavorite = { sharedViewModel.toggleFavorite(it) },
                                            onMediaSelected = { media ->
                                                sharedViewModel.selectedMedia = media
                                                navController.navigate("details")
                                            },
                                            onBackPressed = { navController.popBackStack() },
                                            topBarFocusRequester = topBarHomeFocusRequester
                                        )
                                    }

                                    composable("ppv") {
                                        val ppvCategories = sharedViewModel.uiState.ppvCategories
                                        
                                        PpvScreen(
                                            groupedList = ppvCategories,
                                            viewModel = sharedViewModel,
                                            initialCategoryIndex = sharedViewModel.lastPpvCategoryIndex,
                                            isTvMode = sharedViewModel.isTvMode,
                                            onCategoryChanged = { index ->
                                                sharedViewModel.lastPpvCategoryIndex = index
                                                val category = ppvCategories.getOrNull(index)
                                                if (category != null && category.items.isEmpty()) {
                                                    sharedViewModel.loadItemsForCategory(MediaType.LIVE, category.categoryId)
                                                }
                                            },
                                            onMediaSelected = { media -> 
                                                sharedViewModel.addToHistory(media)
                                                val currentPlaylist = sharedViewModel.uiState.ppvCategories.getOrNull(sharedViewModel.lastPpvCategoryIndex)?.items ?: emptyList()
                                                playMedia(navController, media, sessionManager, sharedViewModel, currentPlaylist)
                                            },
                                            topBarFocusRequester = topBarHomeFocusRequester
                                        )
                                    }

                                    composable("series") {
                                        // Om vi är på index 0 (Historik) och det är tomt, hoppa till index 1
                                        val series = sharedViewModel.uiState.series
                                        val initialIndex = if (sharedViewModel.lastSeriesCategoryIndex == 0 && 
                                            series.firstOrNull()?.items?.isEmpty() == true) {
                                            if (series.size > 1) 1 else 0
                                        } else {
                                            sharedViewModel.lastSeriesCategoryIndex
                                        }

                                        MediaListScreen(
                                            groupedList = series,
                                            viewModel = sharedViewModel,
                                            initialCategoryIndex = sharedViewModel.lastSeriesCategoryIndex,
                                            initialMediaId = sharedViewModel.selectedMedia?.takeIf { it.type == MediaType.SERIES }?.id,
                                            isLive = false,
                                            isTvMode = sharedViewModel.isTvMode,
                                            mediaType = MediaType.SERIES,
                                            initialVodCategoryKey = sharedViewModel.lastSeriesCategoryKey,
                                            resetToAllToken = if (explicitSectionRoute == "series") sectionEntryToken else 0,
                                            syntheticAllTitle = "ALLA SERIER",
                                            onVodCategorySelected = { key ->
                                                sharedViewModel.selectVodCategory(MediaType.SERIES, key)
                                            },
                                            onCategoryChanged = { index -> 
                                                sharedViewModel.lastSeriesCategoryIndex = index 
                                                val category = series.getOrNull(index)
                                                if (category?.items?.isEmpty() == true) {
                                                    sharedViewModel.loadItemsForCategory(MediaType.SERIES, category.categoryId)
                                                }
                                            },
                                            onToggleFavorite = { sharedViewModel.toggleFavorite(it) },
                                            onMediaSelected = { media ->
                                                val fromHistory = sharedViewModel.lastSeriesCategoryKey == VodCategoryKey.History
                                                if (fromHistory) {
                                                    lifecycleScope.launch {
                                                        sharedViewModel.selectedMedia = sharedViewModel.resolveMediaForDetails(media)
                                                        navController.navigate("details")
                                                    }
                                                } else {
                                                    sharedViewModel.selectedMedia = media
                                                    navController.navigate("details")
                                                }
                                            },
                                            onBackPressed = { navController.popBackStack() },
                                            topBarFocusRequester = topBarHomeFocusRequester
                                        )
                                    }

                                    composable("ppv") {
                                        val ppvCategories = sharedViewModel.uiState.ppvCategories
                                        
                                        PpvScreen(
                                            groupedList = ppvCategories,
                                            viewModel = sharedViewModel,
                                            initialCategoryIndex = sharedViewModel.lastPpvCategoryIndex,
                                            isTvMode = sharedViewModel.isTvMode,
                                            onCategoryChanged = { index ->
                                                sharedViewModel.lastPpvCategoryIndex = index
                                                val category = ppvCategories.getOrNull(index)
                                                if (category != null && category.items.isEmpty()) {
                                                    sharedViewModel.loadItemsForCategory(MediaType.LIVE, category.categoryId)
                                                }
                                            },
                                            onMediaSelected = { media -> 
                                                sharedViewModel.addToHistory(media)
                                                val currentPlaylist = sharedViewModel.uiState.ppvCategories.getOrNull(sharedViewModel.lastPpvCategoryIndex)?.items ?: emptyList()
                                                playMedia(navController, media, sessionManager, sharedViewModel, currentPlaylist)
                                            },
                                            topBarFocusRequester = topBarHomeFocusRequester
                                        )
                                    }

                                    composable("details") {
                                        sharedViewModel.selectedMedia?.let { media ->
                                            DetailsScreen(
                                                media = media,
                                                onPlayMovie = { m, resume ->
                                                    sharedViewModel.addToHistory(m)
                                                    playMedia(navController, m, sessionManager, sharedViewModel, emptyList(), resume)
                                                },
                                                onPlayEpisode = { ep, resume ->
                                                    sharedViewModel.addToHistory(media, ep)
                                                    sessionManager.getLogin()?.let { login ->
                                                        val (h, u, p) = login
                                                        val streamUrl = "${h}/series/${u}/${p}/${ep.id}.${ep.containerExtension ?: "mp4"}"
                                                        val encodedUrl = URLEncoder.encode(streamUrl, StandardCharsets.UTF_8.toString())
                                                        
                                                        // VIKTIGT: Vi sparar vilket avsnitt som spelas i ViewModel
                                                        // men vi låter selectedMedia vara kvar som serien så att
                                                        // DetailsScreen inte tappar bort sig vid bakåtnavigering.
                                                        sharedViewModel.playingEpisode = ep
                                                        
                                                        if (!resume) {
                                                            media.playbackKey(ep)?.let(sessionManager::clearPlaybackPosition)
                                                        }
                                                        
                                                        navController.navigate("player/$encodedUrl")
                                                    }
                                                },
                                                onToggleFavorite = { sharedViewModel.toggleFavorite(it) },
                                                viewModel = sharedViewModel
                                            )
                                        }
                                    }

                                    composable("settings") {
                                        val loginInfo = sessionManager.getLogin()
                                        var autoPlayEnabled by remember { mutableStateOf(sessionManager.getAutoPlayNext()) }
                                        var useLocalPicons by remember { mutableStateOf(sessionManager.getUseLocalPicons()) }
                                        var useExternalEpg by remember { mutableStateOf(sessionManager.getUseExternalSwedishEpg()) }
                                        var showPlaybackDetails by remember { mutableStateOf(sessionManager.getShowPlaybackDetails()) }
                                        var useTunneling by remember { mutableStateOf(sessionManager.getUseTunneling()) }
                                        
                                        SettingsScreen(
                                            videoDiagnostics = sharedViewModel.videoDiagnostics,
                                            syncText = syncText,
                                            onRetry = if (incomplete && canRetry) sharedViewModel::refreshDataManually else null,
                                            username = loginInfo?.second ?: "Okänd",
                                            host = loginInfo?.first ?: "",
                                            autoPlayEnabled = autoPlayEnabled,
                                            useLocalPicons = useLocalPicons,
                                            useExternalEpg = useExternalEpg,
                                            useTunneling = useTunneling,
                                            showPlaybackDetails = showPlaybackDetails,
                                            metadataSource = sharedViewModel.metadataSource,
                                            onMetadataSourceChanged = sharedViewModel::updateMetadataSource,
                                            onTogglePlaybackDetails = { enabled ->
                                                showPlaybackDetails = enabled
                                                sessionManager.setShowPlaybackDetails(enabled)
                                            },
                                            isTvMode = sharedViewModel.isTvMode,
                                            isUpdating = sharedViewModel.isUpdatingBackground,
                                            isSyncCategoryDialogOpen = sharedViewModel.showSyncSelection,
                                            isContentLoading = sharedViewModel.uiState.isLoading,
                                            isCheckingForAppUpdate = sharedViewModel.isCheckingForAppUpdate || sharedViewModel.isDownloadingAppUpdate,
                                            isAppUpToDate = sharedViewModel.isAppUpToDate,
                                            appUpdateVersion = sharedViewModel.appUpdateInfo?.let { info ->
                                                listOfNotNull(info.versionName, info.releaseName?.takeIf { it.isNotBlank() })
                                                    .joinToString(" – ")
                                            },
                                            appUpdateError = sharedViewModel.appUpdateError,
                                            onCheckForUpdate = { sharedViewModel.checkForAppUpdate() },
                                            onStartUpdate = { startPendingUpdate() },
                                            session = sessionManager,
                                            onChangeServer = { server, status, choose ->
                                                com.example.mmtv.repository.ServerMigration(context.applicationContext, sessionManager, database)
                                                    .run(server, status, choose, sharedViewModel::stopAndResetPlayer) { unmatched ->
                                                        val message = if (unmatched == 0) "Serveradressen har ändrats."
                                                        else "Servern byttes. $unmatched favoriter eller historikposter saknade säker matchning och finns kvar i den gamla kontodatan."
                                                        android.widget.Toast.makeText(context.applicationContext, message, android.widget.Toast.LENGTH_LONG).show()
                                                        restartSession()
                                                    }
                                            },
                                            onLogout = {
                                                WorkManager.getInstance(context).cancelUniqueWork("MMTVDataSync")
                                                sharedViewModel.logout()
                                                restartSession()
                                            },
                                            onSelectSyncCategories = { sharedViewModel.openSyncSelection() },
                                            onOpenTvFavorites = { sharedViewModel.openTvFavoritesDialog() },
                                            onRefreshLibrary = { sharedViewModel.refreshVodLibrary() },
                                            onRefreshTv = { sharedViewModel.refreshTvChannels() },
                                            onRefreshEpg = { sharedViewModel.refreshEpgOnly() },
                                            onToggleLocalPicons = { enabled ->
                                                useLocalPicons = enabled
                                                sharedViewModel.setUseLocalPicons(enabled)
                                            },
                                            onOptimizeLibrary = { sharedViewModel.performOptimization() },
                                            onClearFavorites = { sharedViewModel.clearAllFavorites() },
                                            onClearHistory = { sharedViewModel.clearHistory() },
                                            onToggleAutoPlay = { enabled ->
                                                autoPlayEnabled = enabled
                                                sessionManager.setAutoPlayNext(enabled)
                                            },
                                            onToggleExternalEpg = { enabled ->
                                                useExternalEpg = enabled
                                                sessionManager.setUseExternalSwedishEpg(enabled)
                                                sharedViewModel.swedishGuideChanged(enabled)
                                            },
                                            onToggleTunneling = { enabled ->
                                                useTunneling = enabled
                                                sessionManager.setUseTunneling(enabled)
                                            },
                                            onToggleTvMode = { enabled ->
                                                sharedViewModel.toggleTvMode(enabled)
                                            }
                                        )
                                    }
                                    
                                    composable("search") {
                                        SearchScreen(
                                            viewModel = sharedViewModel,
                                            onMediaSelected = { media ->
                                                sharedViewModel.addToHistory(media)
                                                if (media.type == MediaType.LIVE) {
                                                    sharedViewModel.setLiveCategoryByMediaId(media.id)
                                                    val currentPlaylist = sharedViewModel.uiState.liveStreamsGrouped.getOrNull(sharedViewModel.lastLiveCategoryIndex)?.items ?: emptyList()
                                                    playMedia(navController, media, sessionManager, sharedViewModel, currentPlaylist)
                                                } else {
                                                    sharedViewModel.selectedMedia = media
                                                    navController.navigate("details")
                                                }
                                            }
                                        )
                                    }

                                    composable("player/{url}") { backStackEntry ->
                                        val url = backStackEntry.arguments?.getString("url") ?: ""
                                        val playerMedia = sharedViewModel.selectedMedia
                                        val isInitialLiveAttempt = initialLiveStartState
                                            ?.takeIf { state ->
                                                playerMedia?.type == MediaType.LIVE &&
                                                    state.currentAttemptChannelId == playerMedia.id
                                            }
                                        PlayerScreen(
                                            url = url,
                                            media = playerMedia,
                                            playlist = sharedViewModel.currentPlaylist,
                                            categories = sharedViewModel.uiState.liveStreamsGrouped,
                                            onMediaSelected = { newMedia ->
                                                initialLiveStartState = null
                                                sharedViewModel.addToHistory(newMedia)
                                                playMedia(navController, newMedia, sessionManager, sharedViewModel, sharedViewModel.currentPlaylist)
                                            },
                                            onCategorySelected = { index ->
                                                sharedViewModel.lastLiveCategoryIndex = index
                                                val category = sharedViewModel.uiState.liveStreamsGrouped.getOrNull(index)
                                                sharedViewModel.currentPlaylist = category?.items.orEmpty()
                                                if (category?.items?.isEmpty() == true) {
                                                    sharedViewModel.loadItemsForCategory(MediaType.LIVE, category.categoryId)
                                                } else {
                                                    sharedViewModel.prefetchEpgForCategory(index)
                                                }
                                            },
                                            onBackPressed = {
                                                initialLiveStartState = null
                                                navController.popBackStack()
                                            },
                                            onBackgrounded = {
                                                initialLiveStartState = null
                                                navController.navigate("home") {
                                                    popUpTo("home") { inclusive = false }
                                                    launchSingleTop = true
                                                }
                                            },
                                            onPlayNextEpisode = { ep ->
                                                initialLiveStartState = null
                                                sessionManager.getLogin()?.let { login ->
                                                    val (h, u, p) = login
                                                    val streamUrl = "${h}/series/${u}/${p}/${ep.id}.${ep.containerExtension ?: "mp4"}"
                                                    val encodedUrl = URLEncoder.encode(streamUrl, StandardCharsets.UTF_8.toString())
                                                    
                                                    // Behåll selectedMedia (Serien), men uppdatera spelade avsnittet
                                                    sharedViewModel.playingEpisode = ep
                                                    
                                                    playerMedia?.playbackKey(ep)?.let(sessionManager::clearPlaybackPosition)
                                                    
                                                    navController.navigate("player/$encodedUrl") {
                                                        popUpTo("player/{url}") { inclusive = true }
                                                    }
                                                }
                                            },
                                            onArchiveSelected = { listing ->
                                                initialLiveStartState = null
                                                val selected = sharedViewModel.selectedMedia
                                                val login = sessionManager.getLogin()
                                                val start = listing.startTimestamp
                                                val stop = listing.stopTimestamp
                                                if (selected?.type == MediaType.LIVE && selected.tvArchive == true &&
                                                    login != null && start != null && stop != null && stop > start) {
                                                    val (h, u, p) = login
                                                    val durationMinutes = ((stop - start) / 60L).coerceAtLeast(1L)
                                                    val archiveUrl = buildVerifiedCatchupUrl(h, u, p, selected.id, start, durationMinutes)
                                                    android.util.Log.i("MMTV_CATCHUP", "selected stream_id=${selected.id} start=$start durationMinutes=$durationMinutes")
                                                    val encodedUrl = URLEncoder.encode(archiveUrl, StandardCharsets.UTF_8.toString())
                                                    navController.navigate("player/$encodedUrl") {
                                                        popUpTo(navController.currentDestination?.route ?: "player/{url}") { inclusive = true }
                                                        launchSingleTop = true
                                                    }
                                                }
                                            },
                                            onReturnToLive = {
                                                initialLiveStartState = null
                                                val selected = sharedViewModel.selectedMedia
                                                val login = sessionManager.getLogin()
                                                if (selected?.type == MediaType.LIVE && login != null) {
                                                    val (h, u, p) = login
                                                    val liveUrl = "$h/live/$u/$p/${selected.id}.ts"
                                                    android.util.Log.i("MMTV_CATCHUP", "return_to_live stream_id=${selected.id}")
                                                    val encodedUrl = URLEncoder.encode(liveUrl, StandardCharsets.UTF_8.toString())
                                                    navController.navigate("player/$encodedUrl") {
                                                        popUpTo(navController.currentDestination?.route ?: "player/{url}") { inclusive = true }
                                                        launchSingleTop = true
                                                    }
                                                }
                                            },
                                            openLiveOverlayInitially = isInitialLiveAttempt != null,
                                            onInitialLivePlaybackReady = { mediaId ->
                                                if (initialLiveStartState?.currentAttemptChannelId == mediaId) {
                                                    initialLiveStartState = null
                                                }
                                            },
                                            onInitialLivePlaybackError = { mediaId ->
                                                val state = initialLiveStartState
                                                if (state != null &&
                                                    state.currentAttemptChannelId == mediaId &&
                                                    state.attemptCount == 1
                                                ) {
                                                    val fallback = state.fallbackChannel
                                                    if (fallback != null && fallback.id != mediaId) {
                                                        initialLiveStartState = state.copy(
                                                            fallbackChannel = null,
                                                            currentAttemptChannelId = fallback.id,
                                                            attemptCount = 2
                                                        )
                                                        playMedia(
                                                            navController,
                                                            fallback,
                                                            sessionManager,
                                                            sharedViewModel,
                                                            state.playlist
                                                        )
                                                    } else {
                                                        initialLiveStartState = state.copy(attemptCount = 2)
                                                    }
                                                }
                                            },
                                            viewModel = sharedViewModel
                                        )
                                    }
                                }
                                
                                if (sharedViewModel.uiState.isLoading && loginInfo != null && currentRoute != "player/{url}") {
                                    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                            CircularProgressIndicator()
                                            Text(if (sessionManager.hasSyncSelection()) "Synkar biblioteket…" else "Hämtar kategorier…", color = Color.White)
                                            if (syncText.isNotEmpty()) Text(syncText, color = Color.LightGray)
                                        }
                                    }
                                }
                                sharedViewModel.startupError?.let { message ->
                                    AlertDialog(
                                        onDismissRequest = { sharedViewModel.dismissStartupError() },
                                        title = { Text("Synkroniseringen är ofullständig") },
                                        text = { Text(listOf(message, syncText).filter { it.isNotBlank() }.joinToString("\n\n")) },
                                        dismissButton = { TextButton(onClick = sharedViewModel::dismissStartupError) { Text("Stäng") } },
                                        confirmButton = {
                                            Button(enabled = canRetry, onClick = sharedViewModel::refreshDataManually) {
                                                Text(if (waitSeconds > 0) "Vänta $waitSeconds s" else "Testa igen")
                                            }
                                        }
                                    )
                                }

                                if (sharedViewModel.showSyncSelection) {
                                    com.example.mmtv.ui.SyncCategoryDialog(sharedViewModel)
                                }

                                if (sharedViewModel.showTvFavoritesDialog) {
                                    TvFavoritesDialog(sharedViewModel)
                                }

                                // Briefly retain terminal states, including fast failures.
                                var recentCatalog by remember { mutableStateOf(false) }
                                LaunchedEffect(sections) {
                                    recentCatalog = sections.isNotEmpty()
                                    if (!syncing) {
                                        kotlinx.coroutines.delay(3000)
                                        recentCatalog = false
                                    }
                                }
                                // Avoid flashing the panel for every channel while scrolling.
                                var showDemand by remember { mutableStateOf(false) }
                                LaunchedEffect(demand) {
                                    if (demand == Status.ACTIVE) {
                                        kotlinx.coroutines.delay(750)
                                        showDemand = true
                                    } else if (demand == null) {
                                        showDemand = false
                                    }
                                }
                                val player = currentRoute == "player/{url}"
                                TmdbNotice(
                                    activity = sharedViewModel.trends,
                                    hidden = player || sharedViewModel.isInPipMode || currentRoute == "login",
                                    modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp)
                                )
                                val showPanel = if (player) pauseNotice else
                                    syncing || recentCatalog || guide != null || showDemand ||
                                        demand == Status.LIMITED || demand == Status.ERROR
                                val banner = sharedViewModel.updateStatus
                                AnimatedVisibility(
                                    visible = (showPanel || banner != null) && !sharedViewModel.isInPipMode &&
                                        !sharedViewModel.uiState.isLoading && currentRoute != "login",
                                    enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
                                    exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .padding(16.dp)
                                ) {
                                    var lastPanel by remember { mutableStateOf(showPanel) }
                                    if (showPanel || banner != null) SideEffect { lastPanel = showPanel }
                                    if (showPanel || (banner == null && lastPanel)) {
                                        SyncPanel(sections, waitSeconds, epg)
                                        return@AnimatedVisibility
                                    }
                                    val statusText = banner.orEmpty()
                                    val isProgress = syncing || statusText.startsWith("Uppdaterar") ||
                                                    statusText.startsWith("Synkar") || 
                                                    statusText.startsWith("Hämtar") || 
                                                    statusText.startsWith("Kollar") || 
                                                    statusText.startsWith("Optimerar") || 
                                                    statusText.startsWith("Extraherar")

                                    Surface(
                                        color = Color.Black.copy(alpha = 0.85f),
                                        shape = RoundedCornerShape(8.dp),
                                        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                                        modifier = Modifier.clip(RoundedCornerShape(8.dp))
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                                        ) {
                                            if (isProgress) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(20.dp),
                                                    strokeWidth = 2.dp,
                                                    color = MaterialTheme.colorScheme.primary
                                                )
                                            } else if (!incomplete && sharedViewModel.startupError == null) {
                                                Icon(
                                                    imageVector = Icons.Default.CheckCircle,
                                                    contentDescription = null,
                                                    tint = Color(0xFF4CAF50),
                                                    modifier = Modifier.size(20.dp)
                                                )
                                            }
                                            Text(
                                                text = statusText,
                                                color = Color.White,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Discard the navigation stack and all activity-scoped catalog/player state.
    private fun restartSession() {
        startActivity(Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        })
    }

    private fun scheduleDataSync(context: android.content.Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()

        val syncRequest = PeriodicWorkRequestBuilder<DataSyncWorker>(12, TimeUnit.HOURS)
            .setInitialDelay(1, TimeUnit.HOURS)
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .build()

        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            "MMTVDataSync",
            ExistingPeriodicWorkPolicy.KEEP,
            syncRequest
        )
        com.example.mmtv.util.StartupDiagnostics.event("worker_enqueue_requested", "name=MMTVDataSync policy=KEEP requested_id=${syncRequest.id}")
    }

    private fun playMedia(
        navController: NavHostController, 
        media: MediaSource, 
        sessionManager: SessionManager,
        viewModel: MediaViewModel,
        playlist: List<MediaSource>,
        resume: Boolean = false
    ) {
        // Ett klick på den kanal som redan spelas ska aldrig skapa en ny player-route.
        // Det skulle annars starta om strömmen trots att bilden redan visas.
        val current = viewModel.selectedMedia
        if (ProviderTraffic.playing() && current?.id == media.id && current.type == media.type &&
            navController.currentDestination?.route?.startsWith("player/") == true
        ) {
            return
        }

        viewModel.selectedMedia = media
        viewModel.currentPlaylist = playlist

        val login = sessionManager.getLogin() ?: return
        val (host, user, pass) = login
        val type = media.type.name.lowercase()
        val ext = media.extension ?: "ts"
        val streamUrl = if (media.type == MediaType.LIVE) {
            "$host/live/$user/$pass/${media.id}.ts"
        } else {
            "$host/$type/$user/$pass/${media.id}.$ext"
        }
        val encodedUrl = URLEncoder.encode(streamUrl, StandardCharsets.UTF_8.toString())
        
        if (!resume && media.type != MediaType.LIVE) {
            media.playbackKey()?.let(sessionManager::clearPlaybackPosition)
        }

        navController.navigate("player/$encodedUrl") {
            // Om vi redan är i spelaren, rensa bort den förra så vi inte staplar kanaler på varandra
            if (navController.currentDestination?.route?.startsWith("player/") == true) {
                popUpTo(navController.currentDestination?.route!!) { inclusive = true }
            }
            launchSingleTop = true
        }
    }

    private fun playArchiveMedia(
        navController: NavHostController,
        media: MediaSource,
        listing: EpgListing,
        sessionManager: SessionManager,
        viewModel: MediaViewModel,
        playlist: List<MediaSource>? = null
    ) {
        val login = sessionManager.getLogin()
        val start = listing.startTimestamp
        val stop = listing.stopTimestamp
        if (media.type != MediaType.LIVE || media.tvArchive != true ||
            login == null || start == null || stop == null || stop <= start) return

        viewModel.selectedMedia = media
        playlist?.let { viewModel.currentPlaylist = it }

        val (host, user, pass) = login
        val durationMinutes = ((stop - start) / 60L).coerceAtLeast(1L)
        val archiveUrl = buildVerifiedCatchupUrl(host, user, pass, media.id, start, durationMinutes)
        android.util.Log.i("MMTV_CATCHUP", "selected stream_id=${media.id} start=$start durationMinutes=$durationMinutes")
        val encodedUrl = URLEncoder.encode(archiveUrl, StandardCharsets.UTF_8.toString())
        navController.navigate("player/$encodedUrl") {
            if (navController.currentDestination?.route?.startsWith("player/") == true) {
                popUpTo(navController.currentDestination?.route!!) { inclusive = true }
            }
            launchSingleTop = true
        }
    }
}
