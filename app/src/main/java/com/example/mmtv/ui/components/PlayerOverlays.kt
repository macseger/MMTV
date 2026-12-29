package com.example.mmtv.ui.components

import androidx.compose.material.icons.filled.Tv
import com.example.mmtv.ui.broadcastKey
import com.example.mmtv.ui.mobileListings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.mediarouter.app.MediaRouteButton
import com.google.android.gms.cast.framework.CastButtonFactory
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.mmtv.model.EpgListing
import com.example.mmtv.model.GroupedMedia
import com.example.mmtv.model.MediaSource
import com.example.mmtv.model.MediaType
import com.example.mmtv.ui.MediaViewModel
import com.example.mmtv.util.OverlayDiagnostics
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

data class EpgUiItem(
    val id: String,
    val title: String,
    val description: String,
    val startText: String,
    val stopText: String,
    val isCurrent: Boolean,
    val startTimestamp: Long,
    val stopTimestamp: Long,
    val source: EpgListing
)

private val Panel = Color(0xEB141B24)
private val Tile = Color(0xD9202830)
private val Cyan = Color(0xFF20C9F5)
private val Mint = Color(0xFF65D6C1)
private val Secondary = Color(0xFFC1CCD6)
private val Hairline = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f))
private val FocusRing = BorderStroke(2.dp, Cyan)

@Composable
fun CastButton(modifier: Modifier = Modifier) {
    AndroidView(
        factory = { context ->
            // Use a ContextThemeWrapper to provide a non-translucent background theme
            // which MediaRouteButton needs for contrast calculations.
            val themedContext = android.view.ContextThemeWrapper(context, androidx.appcompat.R.style.Theme_AppCompat_NoActionBar)
            MediaRouteButton(themedContext).apply {
                // Call the SDK on main, letting its async overload load Cast on IO.
                CastButtonFactory.setUpMediaRouteButton(themedContext, Dispatchers.IO.asExecutor(), this)
                    .addOnFailureListener { visibility = android.view.View.GONE }
            }
        },
        modifier = modifier
    )
}

@Composable
fun TechnicalTag(text: String) {
    Surface(
        color = Color.White.copy(alpha = 0.15f),
        shape = RoundedCornerShape(4.dp)
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.8f),
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
fun ActionButton(
    icon: ImageVector,
    label: String,
    focusRequester: FocusRequester,
    onFocus: () -> Unit,
    onBlur: () -> Unit,
    onKeyEvent: (androidx.compose.ui.input.key.KeyEvent) -> Boolean = { false },
    onClick: () -> Unit
) {
    var isFocused by remember { mutableStateOf(false) }
    
    Surface(
        onClick = onClick,
        modifier = Modifier
            .width(132.dp)
            .height(72.dp)
            .focusRequester(focusRequester)
            .onFocusChanged { 
                isFocused = it.isFocused
                if (it.isFocused) onFocus() else onBlur()
            }
            .onKeyEvent(onKeyEvent),
        color = Tile,
        contentColor = Color.White,
        shape = RoundedCornerShape(8.dp),
        border = if (isFocused) FocusRing else Hairline
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(28.dp))
            Spacer(modifier = Modifier.height(4.dp))
            Text(text = label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun RecentChannelButton(
    item: MediaSource,
    viewModel: MediaViewModel,
    width: Dp,
    focusRequester: FocusRequester,
    onFocus: () -> Unit,
    onBlur: () -> Unit,
    onKeyEvent: (androidx.compose.ui.input.key.KeyEvent) -> Boolean = { false },
    onClick: () -> Unit
) {
    var isFocused by remember { mutableStateOf(false) }
    val picon = item.resolvedIcon?.takeIf { it.isNotBlank() }
        ?: item.icon?.takeIf { it.isNotBlank() }
    var piconLoadFailed by remember(picon) { mutableStateOf(false) }
    
    Surface(
        onClick = onClick,
        modifier = Modifier
            .width(width)
            .height(72.dp)
            .focusRequester(focusRequester)
            .onFocusChanged { 
                isFocused = it.isFocused
                if (it.isFocused) onFocus() else onBlur()
            }
            .onKeyEvent(onKeyEvent),
        color = Tile,
        contentColor = Color.White,
        shape = RoundedCornerShape(8.dp),
        border = if (isFocused) FocusRing else Hairline
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            if (picon != null && !piconLoadFailed) {
                AsyncImage(
                    model = picon,
                    contentDescription = null,
                    modifier = Modifier.size(width = 88.dp, height = 56.dp),
                    contentScale = ContentScale.Fit,
                    onError = { piconLoadFailed = true }
                )
            } else {
                Text(
                    text = item.title?.takeIf { it.isNotBlank() } ?: "Kanal",
                    modifier = Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
fun SubtitleOptionItem(label: String, isSelected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var hasFocus by remember { mutableStateOf(false) }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { hasFocus = it.isFocused }
            .clickable { onClick() }, 
        color = if (hasFocus) MaterialTheme.colorScheme.primary.copy(alpha = 0.3f) else Color.Transparent
    ) {
        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = isSelected, onClick = null)
            Spacer(modifier = Modifier.width(16.dp))
            Text(text = label, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

internal fun overlaySystemCategoryIcon(categoryId: String?): ImageVector? = when (categoryId) {
    "ALL_CHANNELS" -> Icons.Default.LiveTv
    "FAVORITES" -> Icons.Default.StarBorder
    else -> null
}

internal fun overlayCategoryDisplayTitle(title: String?, categoryId: String?): String {
    val rawTitle = title ?: ""
    return if (categoryId == "ALL_CHANNELS" || categoryId == "FAVORITES") {
        rawTitle.replaceFirst(Regex("^\\s*(?:📺|⭐)\\s*"), "")
    } else {
        rawTitle
    }
}

@Composable
fun CategoryListItem(
    title: String,
    isSelected: Boolean,
    viewModel: MediaViewModel,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    onClick: () -> Unit
) {
    var hasFocus by remember { mutableStateOf(false) }
    
    // Optimering: Instant feedback
    val backgroundColor = if (hasFocus) viewModel.currentThemeColor.copy(alpha = 0.7f) 
                    else if (isSelected) viewModel.currentThemeColor.copy(alpha = 0.25f) 
                    else Color.Transparent

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(56.dp)
            .onFocusChanged { hasFocus = it.isFocused }
            .graphicsLayer {
                scaleX = if (hasFocus) 1.02f else 1.0f
                scaleY = if (hasFocus) 1.02f else 1.0f
            }
            .clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null,
                onClick = { onClick() }
            ), 
        color = backgroundColor,
        shape = RoundedCornerShape(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(24.dp)
                    .graphicsLayer {
                        clip = true
                        shape = RoundedCornerShape(2.dp)
                        alpha = if (isSelected || hasFocus) 1f else 0f
                    }
                    .background(viewModel.currentThemeColor)
            )
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (hasFocus || isSelected) Color.White else Color.LightGray,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
            }
            Text(
                text = title,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp),
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontWeight = if (isSelected || hasFocus) FontWeight.Bold else FontWeight.Normal,
                    letterSpacing = if (hasFocus) 0.5.sp else 0.sp
                ),
                color = if (hasFocus) Color.White else if (isSelected) Color.White.copy(alpha = 0.9f) else Color.LightGray,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun ChannelListItem(
    item: MediaSource,
    isSelected: Boolean,
    isVisible: Boolean,
    viewModel: MediaViewModel,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var hasFocus by remember { mutableStateOf(false) }
    val context = LocalContext.current

    SideEffect { OverlayDiagnostics.channelRecomposed(item.id) }

    val piconUrl = item.icon

    val imageRequest = remember(piconUrl) {
        ImageRequest.Builder(context)
            .data(piconUrl)
            .crossfade(false) // Snabbare på TV
            .size(100, 100)
            .build()
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(76.dp)
            .onFocusChanged { hasFocus = it.isFocused }
            .clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null,
                onClick = { onClick() }
            ),
        color = if (isSelected) Mint.copy(alpha = 0.13f) else Tile,
        border = if (hasFocus) FocusRing else Hairline,
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(60.dp)
                    .graphicsLayer {
                        clip = true
                        shape = RoundedCornerShape(6.dp)
                    }
                    .background(Color.White.copy(alpha = 0.05f))
                    .padding(4.dp),
                contentAlignment = Alignment.Center
            ) {
                AsyncImage(
                    model = imageRequest,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit
                )
                if (piconUrl == null && item.icon == null) {
                    Icon(Icons.Default.Tv, null, tint = Color.Gray, modifier = Modifier.size(24.dp))
                }
            }
            
            Spacer(modifier = Modifier.width(16.dp))
            
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title ?: "", 
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold), 
                    color = Color.White, 
                    maxLines = 1, 
                    overflow = TextOverflow.Ellipsis
                )
                
                ChannelProgramStatus(item.id, viewModel, hasFocus, isVisible)
            }

            if (item.tvArchive == true) {
                Icon(
                    imageVector = Icons.Default.History,
                    contentDescription = "Archive",
                    tint = Color.White.copy(alpha = 0.55f),
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
internal fun ChannelProgramStatus(
    channelId: Int,
    viewModel: MediaViewModel,
    hasFocus: Boolean,
    isVisible: Boolean
) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis() / 1000) }
    LaunchedEffect(isVisible) {
        if (isVisible) {
            while (true) {
                delay(1000)
                now = System.currentTimeMillis() / 1000
            }
        }
    }

    if (isVisible) LaunchedEffect(channelId) { viewModel.observeGuide(channelId) }
    val epg = viewModel.getCachedCurrentEpgForId(channelId, now)
    if (epg != null) {
        Text(
            text = epg.title ?: "",
            style = if (com.example.mmtv.BuildConfig.IS_DEV) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
            color = if (hasFocus) Color.White else Secondary,
            maxLines = if (com.example.mmtv.BuildConfig.IS_DEV) Int.MAX_VALUE else 1,
            overflow = TextOverflow.Ellipsis
        )

        val start = epg.startTimestamp ?: 0L
        val stop = epg.stopTimestamp ?: 0L
        if (now in start..stop) {
            val progress = (now - start).toFloat() / (stop - start).toFloat()
            LinearProgressIndicator(
                progress = { progress.coerceIn(0f, 1f) },
                modifier = Modifier.padding(top = 6.dp).fillMaxWidth().height(4.dp).clip(CircleShape),
                color = Cyan,
                trackColor = Color.White.copy(alpha = 0.1f)
            )
        }
    } else {
        Text(
            text = "Ingen programinfo",
            style = MaterialTheme.typography.bodySmall,
            color = Secondary,
            maxLines = 1
        )
    }
}

@Composable
fun ModernProgramDetailBox(epg: EpgListing?, channel: MediaSource?, viewModel: MediaViewModel) {
    val context = LocalContext.current
    val timeFormatter = remember { DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault()) }
    
    val piconUrl = channel?.icon

    val imageRequest = remember(piconUrl, epg?.icon) {
        ImageRequest.Builder(context)
            .data(piconUrl ?: epg?.icon)
            .crossfade(300)
            .size(160, 160)
            .build()
    }
    
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = Color.White.copy(alpha = 0.05f),
        shape = RoundedCornerShape(16.dp),
        border = Hairline
    ) {
        Row(modifier = Modifier.padding(24.dp)) {
            if (channel != null) {
                Box(
                    modifier = Modifier
                        .size(80.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.White.copy(alpha = 0.05f))
                        .padding(8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    AsyncImage(
                        model = imageRequest,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit
                    )
                    if (piconUrl == null && epg?.icon == null) {
                        Icon(Icons.Default.Tv, null, tint = Color.Gray, modifier = Modifier.size(40.dp))
                    }
                }
                Spacer(modifier = Modifier.width(24.dp))
            }

            Column(modifier = Modifier.weight(1f)) {
                if (epg != null) {
                    val start = timeFormatter.format(Instant.ofEpochSecond(epg.startTimestamp ?: 0))
                    val stop = timeFormatter.format(Instant.ofEpochSecond(epg.stopTimestamp ?: 0))
                    val duration = ((epg.stopTimestamp ?: 0) - (epg.startTimestamp ?: 0)) / 60

                    Text(
                        text = epg.title ?: "",
                        style = MaterialTheme.typography.headlineMedium,
                        color = Color.White,
                        fontWeight = FontWeight.Black
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
                        Text(text = "$start - $stop", color = Cyan, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.width(16.dp))
                        Text(text = "$duration min", color = Color.Gray)
                        if (channel != null) {
                            Spacer(modifier = Modifier.width(16.dp))
                            Text(text = channel.title ?: "", color = Color.Gray, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    Text(
                        text = epg.description ?: "Ingen beskrivning tillgänglig.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = Secondary,
                        maxLines = 5,
                        overflow = TextOverflow.Ellipsis
                    )
                } else {
                    Text(
                        text = channel?.title ?: "Välj en kanal",
                        style = MaterialTheme.typography.headlineMedium,
                        color = Color.White,
                        fontWeight = FontWeight.Black
                    )
                    Text("Ingen programinfo tillgänglig", color = Color.Gray)
                }
            }
        }
    }
}

@Composable
fun MiniProgramGuideItem(epg: EpgListing, isCurrent: Boolean, themeColor: Color) {
    val timeFormatter = remember { DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault()) }
    val start = timeFormatter.format(Instant.ofEpochSecond(epg.startTimestamp ?: 0))

    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = start,
            style = MaterialTheme.typography.bodyMedium,
            color = if (isCurrent) themeColor else Color.Gray,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.width(64.dp)
        )
        Text(
            text = epg.title ?: "",
            style = MaterialTheme.typography.bodyLarge,
            color = if (isCurrent) Color.White else Secondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal
        )
    }
}

@Composable
private fun QuickGuide(
    listings: List<EpgListing>,
    current: EpgListing?,
    now: Long,
    formatter: DateTimeFormatter,
    modifier: Modifier
) {
    val compact = com.example.mmtv.BuildConfig.IS_DEV
    val ordered = remember(listings) {
        listings.filter { (it.stopTimestamp ?: 0L) > (it.startTimestamp ?: 0L) }
            .sortedBy { it.startTimestamp }
            .distinctBy { it.startTimestamp }
    }
    val upcoming = ordered.asSequence().filter { (it.startTimestamp ?: 0L) > now }.take(3)
    val programs = listOfNotNull(current) + upcoming
    if (programs.isEmpty()) return

    BoxWithConstraints(modifier.fillMaxWidth()) {
        // Lämna alltid plats för kanalinfo och kontroller på låga skärmar.
        if (maxHeight >= 52.dp) {
            val count = if (compact || maxWidth >= 720.dp) 4 else 3
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                programs.take(count).forEach { program ->
                    val live = program === current
                    Surface(
                        modifier = Modifier.weight(1f),
                        color = if (live) Panel else Tile,
                        shape = RoundedCornerShape(10.dp),
                        border = if (live) BorderStroke(1.dp, Mint.copy(alpha = 0.65f)) else Hairline
                    ) {
                        Column(Modifier.padding(horizontal = if (compact) 6.dp else 10.dp, vertical = if (compact) 3.dp else 6.dp)) {
                            val start = formatter.format(Instant.ofEpochSecond(program.startTimestamp ?: 0L))
                            val stop = formatter.format(Instant.ofEpochSecond(program.stopTimestamp ?: 0L))
                            Text(
                                if (live) "NU  $start–$stop" else "$start–$stop",
                                style = if (compact) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = if (live) Mint else Secondary,
                                maxLines = 1
                            )
                            Text(
                                program.title.orEmpty(), color = Color.White,
                                style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun QuickInfoOverlay(
    mobileRate: String? = null,
    pictureFocus: FocusRequester,
    onPicture: (() -> Unit)?,
    media: MediaSource,
    viewModel: MediaViewModel,
    categories: List<GroupedMedia>,
    tvGuideFocusRequester: FocusRequester,
    favoriteButtonFocusRequester: FocusRequester,
    subtitleFocusRequester: FocusRequester,
    audioFocusRequester: FocusRequester,
    recentChannelsFocusRequesters: MutableMap<Int, FocusRequester>,
    videoFormat: androidx.media3.common.Format?,
    audioFormat: androidx.media3.common.Format?,
    favorites: List<MediaSource>,
    showSubtitles: Boolean,
    showAudioTracks: Boolean,
    onTvGuideClick: () -> Unit,
    onRecentChannelClick: (MediaSource) -> Unit,
    onCategoryRequest: () -> Unit,
    onCloseRequest: () -> Unit,
    onSubtitlesClick: () -> Unit,
    onAudioTracksClick: () -> Unit,
    onFocusAction: () -> Unit,
    onBlurAction: () -> Unit
) {
    // Ticker för att uppdatera klocka och framsteg
    var currentTime by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        currentTime = System.currentTimeMillis()
        while (true) {
            delay(1000) // Uppdatera varje sekund för mjuk klocka och framsteg
            currentTime = System.currentTimeMillis()
        }
    }

    val now = currentTime / 1000
    val epg = viewModel.getCachedCurrentEpgForId(media.id, now)
    val piconUrl = media.icon
    
    val timeFormatter = remember { DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault()) }
    val dateFormatter = remember { DateTimeFormatter.ofPattern("EEE d MMM").withLocale(Locale("sv", "SE")).withZone(ZoneId.systemDefault()) }
    val history = remember(viewModel.uiState.history) { 
        viewModel.uiState.history.filter { it.type == MediaType.LIVE }.take(10)
    }

    if (com.example.mmtv.BuildConfig.IS_DEV) {
        val timing = epg?.let {
            val start = it.startTimestamp ?: return@let ""
            val end = it.stopTimestamp ?: return@let ""
            fun time(seconds: Long) = timeFormatter.format(Instant.ofEpochSecond(seconds))
            "${time(start)}–${time(end)} · ${((end - now) / 60).coerceAtLeast(0)} min kvar"
        }.orEmpty()
        val technical = listOfNotNull(
            mobileRate,
            videoFormat?.takeIf { it.height > 0 }?.let { "${it.width}×${it.height}" },
            videoFormat?.frameRate?.takeIf { it > 0 }?.let { "${it.toInt()} FPS" },
            audioFormat?.channelCount?.takeIf { it > 0 }?.let { if (it >= 6) "5.1" else "2.0" }
        ).joinToString(" · ")
        MobileQuickInfo(media, viewModel, categories.getOrNull(viewModel.lastLiveCategoryIndex)?.title.orEmpty(),
            dateFormatter.format(Instant.ofEpochSecond(now)) + "  " + timeFormatter.format(Instant.ofEpochSecond(now)),
            epg, timing, technical, history, favorites.any { it.type == media.type && it.id == media.id },
            onTvGuideClick, onCategoryRequest, onPicture, onSubtitlesClick.takeIf { showSubtitles },
            onAudioTracksClick.takeIf { showAudioTracks }, onRecentChannelClick, onCloseRequest) {
            QuickGuide(viewModel.getCachedFullEpgForId(media.id), epg, now, timeFormatter,
                Modifier.horizontalScroll(rememberScrollState()).width(570.dp))
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp)
    ) {
        // Top Info Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val categoryName = categories.getOrNull(viewModel.lastLiveCategoryIndex)?.title ?: ""
            Text(
                text = categoryName.uppercase(),
                style = MaterialTheme.typography.labelLarge,
                color = Color.White.copy(alpha = 0.6f),
                fontWeight = FontWeight.Bold
            )
            
            Text(
                text = "${dateFormatter.format(Instant.ofEpochMilli(currentTime))}  ${timeFormatter.format(Instant.ofEpochMilli(currentTime))}",
                style = MaterialTheme.typography.labelLarge,
                color = Color.White.copy(alpha = 0.6f),
                fontWeight = FontWeight.Bold
            )
        }

        QuickGuide(
            viewModel.getCachedFullEpgForId(media.id), epg, now, timeFormatter,
            Modifier.weight(1f, fill = false)
        )

        // Main Program Banner
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            color = Panel,
            shape = RoundedCornerShape(12.dp),
            border = Hairline
        ) {
            Row(
                modifier = Modifier.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(70.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.White.copy(alpha = 0.05f))
                        .padding(8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    AsyncImage(
                        model = ImageRequest.Builder(LocalContext.current)
                            .data(piconUrl)
                            .crossfade(true)
                            .build(),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit
                    )
                    if (piconUrl == null) {
                        Icon(Icons.Default.Tv, null, tint = Color.Gray)
                    }
                }
                
                Spacer(modifier = Modifier.width(16.dp))
                
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = media.title ?: "",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White.copy(alpha = 0.7f)
                    )
                    
                    Text(
                        text = epg?.title ?: "Ingen information",
                        style = MaterialTheme.typography.headlineSmall,
                        color = Color.White,
                        fontWeight = FontWeight.Black,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    
                    val localEpg = epg
                    if (localEpg != null) {
                        val start = timeFormatter.format(Instant.ofEpochSecond(localEpg.startTimestamp ?: 0))
                        val stop = timeFormatter.format(Instant.ofEpochSecond(localEpg.stopTimestamp ?: 0))
                        val now = currentTime / 1000
                        val duration = (localEpg.stopTimestamp ?: 0) - (localEpg.startTimestamp ?: 0)
                        val elapsed = now - (localEpg.startTimestamp ?: 0)
                        val remaining = (localEpg.stopTimestamp ?: 0) - now
                        
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "$start - $stop",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Secondary
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Box(modifier = Modifier.width(1.dp).height(12.dp).background(Color.Gray))
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = "${(remaining / 60).coerceAtLeast(0)} min kvar",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Mint
                            )
                        }
                        
                        val progress = if (duration > 0) elapsed.toFloat() / duration.toFloat() else 0f
                        if (progress in 0f..1f) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.1f))
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(progress)
                                        .fillMaxHeight()
                                        .background(Cyan)
                                )
                            }
                        }
                    }
                }
                
                // Technical Tags
                val resolution = when {
                    videoFormat == null || videoFormat.height <= 0 -> ""
                    videoFormat.height >= 2160 -> "4K"
                    videoFormat.height >= 1080 -> "FHD"
                    videoFormat.height >= 720 -> "HD"
                    else -> "SD"
                }
                val fpsVal = videoFormat?.frameRate ?: 0f
                val fps = if (fpsVal > 0) "${fpsVal.toInt()}FPS" else ""
                val audio = if (audioFormat != null && audioFormat.channelCount > 0) {
                    if (audioFormat.channelCount >= 6) "5.1" else "2.0"
                } else ""

                Row(modifier = Modifier.padding(start = 16.dp)) {
                    if (resolution.isNotEmpty()) {
                        TechnicalTag(resolution)
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    if (fps.isNotEmpty()) {
                        TechnicalTag(fps)
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    if (audio.isNotEmpty()) {
                        TechnicalTag(audio)
                    }
                }
            }
        }

        // Action Row
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val elementSpacing = 8.dp
            val actionButtonCount =
                2 + (if (onPicture != null) 1 else 0) + (if (showSubtitles) 1 else 0) + (if (showAudioTracks) 1 else 0)
            val controlsWidth = 132.dp * actionButtonCount.toFloat()
            val interControlSpacing = elementSpacing * (actionButtonCount - 1).toFloat()
            val widthAfterControls = maxWidth - controlsWidth - interControlSpacing
            val visibleHistoryCardCount =
                (widthAfterControls / (112.dp + elementSpacing)).toInt().coerceAtLeast(1)
            val historyCardWidth =
                (widthAfterControls / visibleHistoryCardCount.toFloat() - elementSpacing).let { if (onPicture != null) it.coerceAtLeast(112.dp) else it }

            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .onKeyEvent {
                        it.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_UP ||
                            it.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                    },
                horizontalArrangement = Arrangement.spacedBy(elementSpacing),
                verticalAlignment = Alignment.CenterVertically
            ) {
            item(contentType = "action") {
                ActionButton(
                    icon = Icons.Default.Menu,
                    label = "TV-TABLÅ",
                    focusRequester = tvGuideFocusRequester,
                    onFocus = onFocusAction,
                    onBlur = onBlurAction,
                    onKeyEvent = {
                        when (it.nativeKeyEvent.keyCode) {
                            KeyEvent.KEYCODE_DPAD_LEFT -> {
                                if (it.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) onCategoryRequest()
                                true
                            }
                            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                if (it.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
                                    runCatching { favoriteButtonFocusRequester.requestFocus() }
                                }
                                true
                            }
                            else -> false
                        }
                    },
                    onClick = onTvGuideClick
                )
            }
            
            item(contentType = "action") {
                val isFav = favorites.any { it.id == media.id }
                ActionButton(
                    icon = if (isFav) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    label = "FAVORIT",
                    focusRequester = favoriteButtonFocusRequester,
                    onFocus = onFocusAction,
                    onBlur = onBlurAction,
                    onKeyEvent = {
                        when (it.nativeKeyEvent.keyCode) {
                            KeyEvent.KEYCODE_DPAD_LEFT -> {
                                if (it.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
                                    runCatching { tvGuideFocusRequester.requestFocus() }
                                }
                                true
                            }
                            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                if (it.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
                                    when {
                                        onPicture != null -> runCatching { pictureFocus.requestFocus() }
                                        showSubtitles -> runCatching { subtitleFocusRequester.requestFocus() }
                                        showAudioTracks -> runCatching { audioFocusRequester.requestFocus() }
                                    }
                                }
                                onPicture != null || showSubtitles || showAudioTracks
                            }
                            else -> false
                        }
                    },
                    onClick = { viewModel.toggleFavorite(media) }
                )
            }

            if (onPicture != null) {
                item(contentType = "action") {
                    ActionButton(
                        icon = androidx.compose.material.icons.Icons.Default.Tv,
                        label = "Bildinfo",
                        focusRequester = pictureFocus,
                        onFocus = onFocusAction,
                        onBlur = onBlurAction,
                        onClick = onPicture
                    )
                }
            }

            if (showSubtitles) {
                item(contentType = "action") {
                    ActionButton(
                        icon = Icons.Default.Subtitles,
                        label = "UNDERTEXTER",
                        focusRequester = subtitleFocusRequester,
                        onFocus = onFocusAction,
                        onBlur = onBlurAction,
                        onKeyEvent = {
                            when (it.nativeKeyEvent.keyCode) {
                                KeyEvent.KEYCODE_DPAD_LEFT -> {
                                    if (it.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
                                        runCatching { (if (onPicture != null) pictureFocus else favoriteButtonFocusRequester).requestFocus() }
                                    }
                                    true
                                }
                                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                    if (showAudioTracks && it.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
                                        runCatching { audioFocusRequester.requestFocus() }
                                    }
                                    showAudioTracks
                                }
                                else -> false
                            }
                        },
                        onClick = onSubtitlesClick
                    )
                }
            }

            if (showAudioTracks) {
                item(contentType = "action") {
                    ActionButton(
                        icon = Icons.Default.VolumeUp,
                        label = "LJUDSPRÅK",
                        focusRequester = audioFocusRequester,
                        onFocus = onFocusAction,
                        onBlur = onBlurAction,
                        onKeyEvent = {
                            when (it.nativeKeyEvent.keyCode) {
                                KeyEvent.KEYCODE_DPAD_LEFT -> {
                                    if (it.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
                                        runCatching {
                                            if (showSubtitles) subtitleFocusRequester.requestFocus()
                                            else (if (onPicture != null) pictureFocus else favoriteButtonFocusRequester).requestFocus()
                                        }
                                    }
                                    true
                                }
                                else -> false
                            }
                        },
                        onClick = onAudioTracksClick
                    )
                }
            }

            itemsIndexed(
                items = history, 
                key = { _, item -> "history_${item.id}" },
                contentType = { _, _ -> "recent_channel" }
            ) { index, historyItem ->
                RecentChannelButton(
                    item = historyItem,
                    viewModel = viewModel,
                    width = historyCardWidth,
                    focusRequester = recentChannelsFocusRequesters.getOrPut(historyItem.id) { FocusRequester() },
                    onFocus = onFocusAction,
                    onBlur = onBlurAction,
                    onKeyEvent = {
                        if (index == 0 && it.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                            if (it.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
                                runCatching {
                                    when {
                                        showAudioTracks -> audioFocusRequester.requestFocus()
                                        showSubtitles -> subtitleFocusRequester.requestFocus()
                                        else -> (if (onPicture != null) pictureFocus else favoriteButtonFocusRequester).requestFocus()
                                    }
                                }
                            }
                            true
                        } else false
                    },
                    onClick = { onRecentChannelClick(historyItem) }
                )
            }
            }
        }
    }
}

@Composable
private fun ChannelListPane(
    isVisible: Boolean,
    playlist: List<MediaSource>,
    viewModel: MediaViewModel,
    channelListState: LazyListState,
    channelFocusRequesters: MutableMap<Int, FocusRequester>,
    onFocusedChannelChanged: (MediaSource) -> Unit,
    onOverlayStateChange: (String) -> Unit,
    onMediaSelected: (MediaSource) -> Unit
) {
    LazyColumn(
        state = channelListState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 100.dp)
    ) {
        itemsIndexed(
            items = playlist,
            key = { _, item -> item.id },
            contentType = { _, _ -> "channel" }
        ) { _, item ->
            val focusRequester = channelFocusRequesters.getOrPut(item.id) { FocusRequester() }
            ChannelListItem(
                item = item,
                isSelected = item.id == viewModel.selectedMedia?.id,
                isVisible = isVisible,
                viewModel = viewModel,
                modifier = Modifier
                    .focusRequester(focusRequester)
                    .onFocusChanged {
                        if (it.isFocused) {
                            OverlayDiagnostics.focusEvent("channel", item.id)
                            onFocusedChannelChanged(item)
                        }
                    }
                    .onKeyEvent {
                        if (it.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && it.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
                            onOverlayStateChange("CATEGORIES")
                            true
                        } else false
                    },
                onClick = { onMediaSelected(item) }
            )
        }
    }
}

// En liten, passiv TV-panel. Använder bara befintlig cache och följer
// overlayens befintliga lageranimation även när menyn ligger utanför skärmen.
@Composable
private fun TvSideEpgPanel(
    isVisible: Boolean,
    channel: MediaSource?,
    viewModel: MediaViewModel,
    modifier: Modifier = Modifier
) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis() / 1000) }
    LaunchedEffect(isVisible) {
        if (isVisible) {
            while (true) {
                delay(1000)
                now = System.currentTimeMillis() / 1000
            }
        }
    }
    if (isVisible && channel != null) LaunchedEffect(channel.id) { viewModel.observeGuide(channel.id) }
    val listings = channel?.let { viewModel.getCachedFullEpgForId(it.id) }.orEmpty()
    val upcoming = remember(channel?.id, listings, now) {
        listings.asSequence().filter { (it.stopTimestamp ?: 0) > now }.take(5).toList()
    }
    Column(
        modifier = modifier
            .background(Panel)
            .padding(24.dp)
    ) {
        Text(
            text = channel?.title.orEmpty(),
            style = MaterialTheme.typography.titleLarge,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = "PROGRAMGUIDE",
            style = MaterialTheme.typography.labelLarge,
            color = Cyan
        )
        Spacer(Modifier.height(12.dp))
        if (upcoming.isEmpty()) {
            Text("Ingen programinformation", color = Secondary)
        } else {
            upcoming.forEach { epg ->
                MiniProgramGuideItem(
                    epg = epg,
                    isCurrent = (epg.startTimestamp ?: 0) <= now && (epg.stopTimestamp ?: 0) > now,
                    themeColor = Cyan
                )
            }
        }
    }
}

@Composable
fun SideOverlay(
    isVisible: Boolean,
    overlayState: String, // "CHANNELS" or "CATEGORIES"
    categories: List<GroupedMedia>,
    playlist: List<MediaSource>,
    viewModel: MediaViewModel,
    initialFocusedChannel: MediaSource?,
    categoryListState: LazyListState,
    channelListState: LazyListState,
    categoryFocusRequesters: MutableMap<Int, FocusRequester>,
    channelFocusRequesters: MutableMap<Int, FocusRequester>,
    onCategorySelected: (Int) -> Unit,
    onMediaSelected: (MediaSource) -> Unit,
    onOverlayStateChange: (String) -> Unit,
    onDismiss: () -> Unit
) {
    if (com.example.mmtv.BuildConfig.IS_DEV) {
        if (isVisible) {
            LaunchedEffect(Unit) { viewModel.prefetchEpgForCategory(viewModel.lastLiveCategoryIndex) }
            MobileChannelPicker(categories, playlist, viewModel, categoryListState, channelListState,
                overlayState == "CHANNELS", initialFocusedChannel?.id,
                { if (it != viewModel.lastLiveCategoryIndex) onCategorySelected(it) },
                onMediaSelected, onOverlayStateChange, onDismiss)
        }
        return
    }
    SideEffect { OverlayDiagnostics.sideOverlayRecomposed() }

    var focusedChannel by remember { mutableStateOf(initialFocusedChannel) }
    var focusedCategoryIndex by remember { mutableIntStateOf(viewModel.lastLiveCategoryIndex) }
    val updateFocusedChannel: (MediaSource) -> Unit = remember {
        { channel ->
            if (focusedChannel?.id != channel.id || focusedChannel?.type != channel.type) {
                focusedChannel = channel
            }
        }
    }

    fun measuredCategorySelected(index: Int) {
        if (viewModel.lastLiveCategoryIndex == index) return
        val started = OverlayDiagnostics.categorySelectedStart(index)
        onCategorySelected(index)
        OverlayDiagnostics.categorySelectedEnd(index, started)
    }

    if (isVisible) {
        BackHandler {
            if (overlayState == "CHANNELS") {
                onOverlayStateChange("CATEGORIES")
            } else {
                onDismiss()
            }
        }
    }

    LaunchedEffect(isVisible) {
        if (isVisible) {
            // Restore the channel that opened the overlay without exposing focus
            // state to the parent PlayerScreen.
            focusedChannel = initialFocusedChannel
            focusedCategoryIndex = viewModel.lastLiveCategoryIndex
            viewModel.prefetchEpgForCategory(viewModel.lastLiveCategoryIndex)
            while (true) {
                delay(1000)
                OverlayDiagnostics.reportSideOverlaySecond(true)
            }
        }
    }

    // Positionera och fokusera först när rätt lista är synlig. Då försöker inte
    // både listan och en enskild rad flytta fokus samtidigt.
    val selectedChannelId = viewModel.selectedMedia?.id
    val panelSlideProgress by animateFloatAsState(
        targetValue = if (isVisible) 0f else -1f,
        animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing),
        label = "sideOverlaySlide"
    )
    LaunchedEffect(isVisible, overlayState, categories.size) {
        if (isVisible && overlayState == "CATEGORIES" && categories.isNotEmpty()) {
            val categoryIndex = viewModel.lastLiveCategoryIndex.coerceIn(0, categories.lastIndex)
            categoryListState.scrollToItem(categoryIndex)
            withFrameNanos { }
            categoryFocusRequesters[categoryIndex]?.requestFocus()
        }
    }

    LaunchedEffect(isVisible, overlayState, playlist, selectedChannelId) {
        if (isVisible && overlayState == "CHANNELS" && playlist.isNotEmpty()) {
            val channelIndex = playlist.indexOfFirst { it.id == selectedChannelId }
                .takeIf { it >= 0 } ?: 0
            channelListState.scrollToItem(channelIndex)
            withFrameNanos { }
            channelFocusRequesters[playlist[channelIndex].id]?.requestFocus()
        }
    }

    // Overlayn ligger kvar i Compose-trädet när den döljs. Bara dess lager flyttas
    // åt vänster, vilket bevarar LazyColumn-, fokus- och scrollstate mellan öppningar.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
    ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        enabled = isVisible,
                        interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss
                    )
            )

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationX = panelSlideProgress * size.width
                    }
            ) {
                val showCategories = overlayState == "CATEGORIES"
                
                if (showCategories) {
                    LazyColumn(
                        state = categoryListState,
                        modifier = Modifier
                            .fillMaxHeight()
                            .width(280.dp)
                            .background(Panel)
                            .padding(vertical = 16.dp, horizontal = 8.dp)
                    ) {
                        itemsIndexed(
                            items = categories, 
                            key = { index, category -> category.categoryId ?: "cat_$index" },
                            contentType = { _, _ -> "category" }
                        ) { index, category ->
                            // Använd debounced index för visuell feedback om det behövs, 
                            // men lastLiveCategoryIndex är det "bekräftade" valet.
                            val isSelected = focusedCategoryIndex == index
                            CategoryListItem(
                                title = overlayCategoryDisplayTitle(category.title, category.categoryId),
                                icon = overlaySystemCategoryIcon(category.categoryId),
                                isSelected = isSelected,
                                viewModel = viewModel,
                                modifier = Modifier
                                    .focusRequester(categoryFocusRequesters.getOrPut(index) { FocusRequester() })
                                    .onFocusChanged {
                                        if (it.isFocused) {
                                            OverlayDiagnostics.focusEvent("category", index)
                                            focusedCategoryIndex = index
                                        }
                                    }
                                    .onKeyEvent {
                                        if (it.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && it.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
                                            // Tvinga uppdatering direkt vid navigering till höger
                                            measuredCategorySelected(index)
                                            onOverlayStateChange("CHANNELS")
                                            true
                                        } else false
                                    },
                                    onClick = {
                                    measuredCategorySelected(index)
                                    onOverlayStateChange("CHANNELS") 
                                }
                            )
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxHeight()
                        .width(420.dp)
                        .background(Panel)
                ) {
                    val currentCategoryTitle = remember(categories, viewModel.lastLiveCategoryIndex) {
                        categories.getOrNull(viewModel.lastLiveCategoryIndex)?.title ?: ""
                    }
                    val currentCategory = categories.getOrNull(viewModel.lastLiveCategoryIndex)
                    val currentCategoryIcon = overlaySystemCategoryIcon(currentCategory?.categoryId)
                    Row(
                        modifier = Modifier.padding(24.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (currentCategoryIcon != null) {
                            Icon(
                                imageVector = currentCategoryIcon,
                                contentDescription = null,
                                tint = Cyan,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                        }
                        Text(
                            text = overlayCategoryDisplayTitle(currentCategoryTitle, currentCategory?.categoryId).uppercase(),
                            style = MaterialTheme.typography.titleMedium,
                            color = Cyan,
                            fontWeight = FontWeight.Black,
                            letterSpacing = 2.sp
                        )
                    }

                    ChannelListPane(
                        isVisible = isVisible,
                        playlist = playlist,
                        viewModel = viewModel,
                        channelListState = channelListState,
                        channelFocusRequesters = channelFocusRequesters,
                        onFocusedChannelChanged = updateFocusedChannel,
                        onOverlayStateChange = onOverlayStateChange,
                        onMediaSelected = onMediaSelected
                    )
                }

                if (overlayState == "CHANNELS" && viewModel.isTvMode) {
                    TvSideEpgPanel(
                        isVisible = isVisible,
                        channel = focusedChannel,
                        viewModel = viewModel,
                        modifier = Modifier.weight(1f).fillMaxHeight()
                    )
                } else if (overlayState == "CHANNELS" && !viewModel.isTvMode) {
                    var now by remember { mutableLongStateOf(System.currentTimeMillis() / 1000) }
                    LaunchedEffect(isVisible) {
                        if (isVisible) {
                            while (true) {
                                delay(1000)
                                now = System.currentTimeMillis() / 1000
                            }
                        }
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxHeight()
                            .weight(1f)
                            .padding(32.dp)
                    ) {
                        AnimatedContent(
                            targetState = focusedChannel,
                            transitionSpec = {
                                fadeIn(animationSpec = tween(300)) togetherWith 
                                fadeOut(animationSpec = tween(300))
                            },
                            label = "detailAnim"
                        ) { targetChannel ->
                            val currentEpg = targetChannel?.let { viewModel.getCachedCurrentEpgForId(it.id, now) }
                            ModernProgramDetailBox(epg = currentEpg, channel = targetChannel, viewModel = viewModel)
                        }

                        Spacer(modifier = Modifier.height(32.dp))

                        val fullEpg = focusedChannel?.let { viewModel.getCachedFullEpgForId(it.id) } ?: emptyList()
                        
                        val upcomingEpg = remember(fullEpg, focusedChannel, now) { 
                            fullEpg.filter { (it.stopTimestamp ?: 0) > now } 
                        }

                        if (upcomingEpg.isNotEmpty()) {
                            Text(
                                text = "PROGRAMGUIDE",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.Gray,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(bottom = 12.dp)
                            )
                            LazyColumn(modifier = Modifier.fillMaxWidth()) {
                                itemsIndexed(
                                    items = upcomingEpg, 
                                    key = { _, epg -> "${epg.id}_${epg.startTimestamp}" },
                                    contentType = { _, _ -> "mini_epg" }
                                ) { idx, epg ->
                                    MiniProgramGuideItem(
                                        epg = epg,
                                        isCurrent = idx == 0 && (epg.startTimestamp ?: 0) <= now,
                                        themeColor = Cyan
                                    )
                                }
                            }
                        }
                    }
                } else if (overlayState == "CATEGORIES" && !viewModel.isTvMode) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .weight(1f)
                            .padding(32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        focusedChannel?.let { channel ->
                            val piconUrl = channel.icon

                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                AsyncImage(
                                    model = piconUrl,
                                    contentDescription = null,
                                    modifier = Modifier
                                        .size(200.dp)
                                        .alpha(0.5f),
                                    contentScale = ContentScale.Fit
                                )
                                Spacer(modifier = Modifier.height(16.dp))
                                Text(
                                    text = channel.title ?: "",
                                    style = MaterialTheme.typography.headlineMedium,
                                    color = Color.White.copy(alpha = 0.5f),
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
    }
}

@Composable
fun EpgModal(
    media: MediaSource,
    viewModel: MediaViewModel,
    epgListState: LazyListState,
    epgFocusRequester: FocusRequester,
    onClose: () -> Unit,
    onPlayArchive: (EpgListing) -> Unit = {}
) {
    BackHandler { onClose() }
    
    LaunchedEffect(media.id, media.tvArchive) { viewModel.loadArchiveEpg(media) }
    val mobile = com.example.mmtv.BuildConfig.IS_DEV
    val guide = viewModel.getCachedFullEpgForId(media.id)
    val archive = viewModel.getCachedArchiveEpgForId(media.id)
    val fullEpg = remember(guide, archive) {
        if (mobile) mobileListings(guide, archive)
        else (guide + archive).distinctBy { "${it.id}_${it.startTimestamp}" }
    }
    val archiveEpgLoading = viewModel.isArchiveEpgLoading(media.id)
    val timeFormatter = remember { DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault()) }
    val piconUrl = media.icon

    var nowTs by remember { mutableLongStateOf(System.currentTimeMillis() / 1000) }
    LaunchedEffect(Unit) {
        nowTs = System.currentTimeMillis() / 1000
        while (true) {
            delay(1000)
            nowTs = System.currentTimeMillis() / 1000
        }
    }

    // För-beräkna och formatera EPG-data för att undvika tungt jobb i listan
    val formattedEpg = remember(fullEpg, nowTs) {
        fullEpg.filter { (it.startTimestamp ?: 0) > 0 && (it.stopTimestamp ?: 0) > (it.startTimestamp ?: 0) }
            .sortedBy { it.startTimestamp }
            .map { epg ->
            val startTs = epg.startTimestamp ?: 0L
            val stopTs = epg.stopTimestamp ?: 0L
            EpgUiItem(
                id = if (mobile) broadcastKey(epg) else "${epg.id ?: ""}_$startTs",
                title = epg.title ?: "",
                description = epg.description ?: "",
                startText = timeFormatter.format(Instant.ofEpochSecond(startTs)),
                stopText = timeFormatter.format(Instant.ofEpochSecond(stopTs)),
                isCurrent = startTs <= nowTs && stopTs > nowTs,
                startTimestamp = startTs,
                stopTimestamp = stopTs,
                source = epg
            )
        }
    }

    val initialFocusIndex = formattedEpg.indexOfFirst { it.isCurrent }
        .takeIf { it >= 0 }
        ?: formattedEpg.indexOfFirst { it.startTimestamp >= nowTs }.takeIf { it >= 0 }
        ?: formattedEpg.lastIndex.coerceAtLeast(0)

    LaunchedEffect(media.id, formattedEpg.map { it.id }) {
        if (formattedEpg.isNotEmpty()) {
            epgListState.scrollToItem(initialFocusIndex)
            delay(60)
            runCatching { epgFocusRequester.requestFocus() }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f)),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(if (mobile) 0.96f else 0.85f)
                .fillMaxHeight(if (mobile) 0.96f else 0.85f)
                .clickable(enabled = false) {},
            colors = CardDefaults.cardColors(containerColor = Panel),
            shape = MaterialTheme.shapes.large,
            border = Hairline
        ) {
            Column(modifier = Modifier.padding(if (mobile) 9.dp else 24.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier.size(if (mobile) 30.dp else 50.dp).graphicsLayer { clip = true; shape = RoundedCornerShape(8.dp) },
                        contentAlignment = Alignment.Center
                    ) {
                        AsyncImage(
                            model = ImageRequest.Builder(LocalContext.current)
                                .data(piconUrl)
                                .crossfade(true)
                                .build(),
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Fit
                        )
                        if (piconUrl == null) {
                            Icon(Icons.Default.Tv, null, tint = Color.Gray)
                        }
                    }
                    Spacer(modifier = Modifier.width(if (mobile) 8.dp else 16.dp))
                    Column(if (mobile) Modifier.weight(1f) else Modifier) {
                        Text(text = media.title ?: "Programguide", style = if (mobile) MaterialTheme.typography.titleSmall else MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.ExtraBold, color = Color.White)
                        Text(text = "Programtablå", style = if (mobile) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium, color = Cyan)
                    }
                    if (!mobile) Spacer(modifier = Modifier.weight(1f))
                    IconButton(onClick = onClose) { 
                        Icon(Icons.Default.Close, null, tint = Color.White) 
                    }
                }
                
                Spacer(modifier = Modifier.height(if (mobile) 4.dp else 24.dp))

                if (archiveEpgLoading) {
                    Row(
                        modifier = Modifier.padding(bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(modifier = Modifier.width(10.dp))
                        Text("Hämtar tidigare program…", color = Secondary)
                    }
                }
                
                if (fullEpg.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { 
                        CircularProgressIndicator()
                    }
                } else {
                    LazyColumn(
                        state = epgListState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 32.dp)
                    ) {
                        itemsIndexed(
                            items = formattedEpg, 
                            key = { _, item -> item.id },
                            contentType = { _, _ -> "epg_item" }
                        ) { index, epg ->
                            var isItemFocused by remember { mutableStateOf(false) }
                            var expanded by remember(epg.id) { mutableStateOf(false) }
                            val canPlayArchive = media.tvArchive == true && epg.stopTimestamp <= nowTs

                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(if (index == initialFocusIndex) Modifier.focusRequester(epgFocusRequester) else Modifier)
                                    .onFocusChanged { isItemFocused = it.isFocused }
                                    .clickable {
                                        if (canPlayArchive) onPlayArchive(epg.source)
                                        else if (mobile) expanded = !expanded
                                    }
                                    .padding(vertical = if (mobile) 2.dp else 4.dp),
                                color = if (epg.isCurrent) Mint.copy(alpha = 0.10f) else Tile,
                                border = if (isItemFocused) FocusRing else Hairline,
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Row(modifier = Modifier.padding(if (mobile) 7.dp else 16.dp)) {
                                    Column(modifier = Modifier.width(if (mobile) 55.dp else 96.dp)) {
                                        if (epg.isCurrent) {
                                            Text("NU", color = Mint, fontWeight = FontWeight.Bold,
                                                style = MaterialTheme.typography.labelMedium)
                                        }
                                        Text(text = epg.startText, style = if (mobile) MaterialTheme.typography.labelMedium else MaterialTheme.typography.titleMedium, color = Color.White, fontWeight = FontWeight.Bold)
                                        Text(text = epg.stopText, style = MaterialTheme.typography.bodySmall, color = Secondary)
                                        if (epg.isCurrent) {
                                            val progress = (nowTs - epg.startTimestamp).toFloat() /
                                                (epg.stopTimestamp - epg.startTimestamp)
                                            LinearProgressIndicator(
                                                progress = { progress },
                                                modifier = Modifier.padding(top = 6.dp).width(if (mobile) 42.dp else 68.dp)
                                                    .height(3.dp).clip(CircleShape),
                                                color = Cyan,
                                                trackColor = Color.White.copy(alpha = 0.12f)
                                            )
                                        }
                                    }
                                    
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = epg.title, 
                                            style = if (mobile) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleLarge,
                                            fontWeight = if (epg.isCurrent) FontWeight.ExtraBold else FontWeight.Bold,
                                            color = Color.White
                                        )
                                        if (epg.description.isNotBlank()) {
                                            Text(
                                                text = epg.description, 
                                                style = if (mobile) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                                                color = Secondary,
                                                maxLines = if (expanded) Int.MAX_VALUE else if (isItemFocused) 10 else if (mobile) 1 else 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        if (canPlayArchive) {
                                            Surface(
                                                color = Cyan.copy(alpha = if (isItemFocused) 0.24f else 0.12f),
                                                shape = RoundedCornerShape(6.dp)
                                            ) {
                                                Text(
                                                    text = "SPELA FRÅN BÖRJAN",
                                                    modifier = if (mobile) Modifier.padding(horizontal = 6.dp, vertical = 2.dp) else Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                                    style = if (mobile) MaterialTheme.typography.labelSmall else LocalTextStyle.current,
                                                    color = Color.White,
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
    }
}
