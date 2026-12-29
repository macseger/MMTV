package com.example.mmtv.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.vector.ImageVector
import coil.compose.AsyncImage
import com.example.mmtv.model.*
import com.example.mmtv.ui.MediaViewModel
import kotlin.math.abs

@Composable
internal fun LiveTouchSurface(
    info: () -> Unit, channels: () -> Unit, timeline: () -> Unit, change: (Int) -> Unit
) {
    val tap by rememberUpdatedState(info)
    val swipe by rememberUpdatedState<(Offset) -> Unit>({ delta ->
        if (abs(delta.x) > abs(delta.y)) {
            if (delta.x > 0) channels() else timeline()
        } else change(if (delta.y > 0) -1 else 1)
    })
    Box(Modifier.fillMaxSize()
        .pointerInput(Unit) { detectTapGestures(onTap = { tap() }) }
        .pointerInput(Unit) {
            var distance = Offset.Zero
            detectDragGestures(
                onDragStart = { distance = Offset.Zero },
                onDragEnd = {
                    if (maxOf(abs(distance.x), abs(distance.y)) > 100f) swipe(distance)
                }
            ) { event, movement ->
                event.consume()
                distance += movement
            }
        })
}

private val livePanel = Color(0xF5121921)

@Composable
internal fun MobileChannelPicker(
    categories: List<GroupedMedia>, playlist: List<MediaSource>, vm: MediaViewModel,
    categoryState: LazyListState, channelState: LazyListState,
    showChannels: Boolean, currentId: Int?, selectCategory: (Int) -> Unit,
    selectChannel: (MediaSource) -> Unit, switchPane: (String) -> Unit, close: () -> Unit
) {
    val selected = vm.lastLiveCategoryIndex
    val current = categories.getOrNull(selected)
    BoxWithConstraints(Modifier.fillMaxSize().background(livePanel).padding(horizontal = 10.dp)) {
        val wide = maxWidth > maxHeight
        val back = !wide && showChannels
        BackHandler { if (back) switchPane("CATEGORIES") else close() }
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (back) TextButton({ switchPane("CATEGORIES") }) { Text("‹ Kategorier") }
                Text(if (showChannels || wide) overlayCategoryDisplayTitle(current?.title, current?.categoryId)
                    else "Kategorier", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                IconButton(close) { Icon(Icons.Default.Close, "Stäng") }
            }
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (wide || !showChannels) {
                    LaunchedEffect(selected, categories.size) {
                        if (selected in categories.indices && categoryState.layoutInfo.visibleItemsInfo.none { it.index == selected })
                            categoryState.scrollToItem(selected)
                    }
                    LazyColumn(Modifier.weight(if (wide) 0.36f else 1f), state = categoryState,
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        itemsIndexed(categories) { index, group ->
                            Surface(onClick = { selectCategory(index); switchPane("CHANNELS") },
                                color = if (index == selected) Color(0xFF214451) else Color(0xFF202830),
                                shape = RoundedCornerShape(10.dp)) {
                                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    overlaySystemCategoryIcon(group.categoryId)?.let {
                                        Icon(it, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                                        Spacer(Modifier.width(6.dp))
                                    }
                                    Text(overlayCategoryDisplayTitle(group.title, group.categoryId),
                                        style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                    }
                }
                if (wide || showChannels) {
                    LaunchedEffect(selected, playlist.isEmpty(), currentId) {
                        if (playlist.isNotEmpty()) channelState.scrollToItem(
                            playlist.indexOfFirst { it.id == currentId }.coerceAtLeast(0))
                    }
                    LazyColumn(Modifier.weight(if (wide) 0.64f else 1f), state = channelState,
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(playlist, key = { it.id }) { channel ->
                            Surface(onClick = { selectChannel(channel) }, shape = RoundedCornerShape(10.dp),
                                color = if (currentId == channel.id) Color(0xFF214451) else Color(0xFF202830)) {
                                Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    AsyncImage(channel.resolvedIcon?.takeIf { it.isNotBlank() } ?: channel.icon,
                                        null, Modifier.size(34.dp), contentScale = ContentScale.Fit)
                                    Column(Modifier.weight(1f)) {
                                        Text(channel.title.orEmpty(), style = MaterialTheme.typography.labelLarge)
                                        ChannelProgramStatus(channel.id, vm, currentId == channel.id, true)
                                    }
                                    if (channel.tvArchive == true) Icon(Icons.Default.History, "Arkiv", Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun MobileQuickInfo(
    media: MediaSource, vm: MediaViewModel, category: String, clock: String, program: EpgListing?,
    timing: String, technical: String, history: List<MediaSource>, favorite: Boolean,
    guide: () -> Unit, channels: () -> Unit, picture: (() -> Unit)?, subtitles: (() -> Unit)?,
    audio: (() -> Unit)?, play: (MediaSource) -> Unit, close: () -> Unit,
    upcoming: @Composable () -> Unit
) {
    BackHandler(onBack = close)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        Box(Modifier.matchParentSize().clickable { close() })
        Column(Modifier.fillMaxWidth().background(livePanel, RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp))
            .verticalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 3.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AsyncImage(media.resolvedIcon ?: media.icon, null, Modifier.size(32.dp), contentScale = ContentScale.Fit)
                Column(Modifier.weight(1f)) {
                    Text(listOf(category, media.title.orEmpty(), clock).filter { it.isNotBlank() }.joinToString(" · "),
                        color = MaterialTheme.colorScheme.primary, fontSize = 11.sp, lineHeight = 14.sp)
                    Text(program?.title ?: "Ingen information", fontWeight = FontWeight.Bold,
                        fontSize = 14.sp, lineHeight = 17.sp)
                    Text(listOf(timing, technical).filter { it.isNotBlank() }.joinToString("  ·  "),
                        color = Color.LightGray, fontSize = 10.sp, lineHeight = 13.sp)
                }
                IconButton(close) { Icon(Icons.Default.Close, "Stäng", Modifier.size(18.dp)) }
            }
            val start = program?.startTimestamp ?: 0L
            val stop = program?.stopTimestamp ?: 0L
            if (stop > start) LinearProgressIndicator(
                progress = { ((System.currentTimeMillis() / 1000 - start).toFloat() / (stop - start)).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(3.dp))
            val actions = listOfNotNull(
                Triple("TV-tablå", Icons.Default.DateRange, guide),
                Triple("Favorit", if (favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    { vm.toggleFavorite(media) }),
                Triple("Kanaler", Icons.Default.LiveTv, channels),
                picture?.let { Triple("Bildinfo", Icons.Default.Tv, it) },
                subtitles?.let { Triple("Text", Icons.Default.Subtitles, it) },
                audio?.let { Triple("Ljud", Icons.Default.Headphones, it) }
            )
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val count = if (maxWidth < 54.dp * actions.size) 4 else actions.size
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    actions.chunked(count).forEach { group ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            group.forEach { (name, icon, action) ->
                                LiveAction(name, icon, action)
                            }
                        }
                    }
                }
            }
            upcoming()
            if (history.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(history) { channel ->
                    Row(Modifier.clickable { play(channel) }.heightIn(min = 40.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        AsyncImage(channel.icon, null, Modifier.size(24.dp), contentScale = ContentScale.Fit)
                        Text(" " + channel.title.orEmpty(), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun RowScope.LiveAction(name: String, icon: ImageVector, action: () -> Unit) {
    Surface(onClick = action, modifier = Modifier.weight(1f), color = Color(0xFF202C37),
        shape = RoundedCornerShape(10.dp)) {
        Column(Modifier.heightIn(min = 48.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            Text(name, fontSize = 10.sp, lineHeight = 13.sp)
        }
    }
}
