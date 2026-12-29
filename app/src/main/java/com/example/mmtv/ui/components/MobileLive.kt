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
        Column(Modifier.fillMaxWidth().background(livePanel, RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
            .verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(category, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                Text(clock, style = MaterialTheme.typography.labelMedium)
                IconButton(close) { Icon(Icons.Default.Close, "Stäng") }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AsyncImage(media.resolvedIcon ?: media.icon, null, Modifier.size(44.dp), contentScale = ContentScale.Fit)
                Column(Modifier.weight(1f)) {
                    Text(media.title.orEmpty(), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                    Text(program?.title ?: "Ingen information", style = MaterialTheme.typography.titleSmall)
                    if (timing.isNotBlank()) Text(timing, style = MaterialTheme.typography.bodySmall)
                    if (technical.isNotBlank()) Text(technical, style = MaterialTheme.typography.labelSmall, color = Color.LightGray)
                }
            }
            val start = program?.startTimestamp ?: 0L
            val stop = program?.stopTimestamp ?: 0L
            if (stop > start) LinearProgressIndicator(
                progress = { ((System.currentTimeMillis() / 1000 - start).toFloat() / (stop - start)).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth())
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(guide) { Text("TV-tablå") }
                OutlinedButton({ vm.toggleFavorite(media) }) {
                    Icon(if (favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder, null, Modifier.size(18.dp))
                    Text(" Favorit")
                }
                OutlinedButton(channels) { Text("Kanaler") }
                picture?.let { OutlinedButton(it) { Text("Bildinfo") } }
                subtitles?.let { OutlinedButton(it) { Text("Undertexter") } }
                audio?.let { OutlinedButton(it) { Text("Ljudspråk") } }
            }
            upcoming()
            if (history.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(history) { channel ->
                    TextButton({ play(channel) }) {
                        AsyncImage(channel.icon, null, Modifier.size(30.dp), contentScale = ContentScale.Fit)
                        Text(" " + channel.title.orEmpty())
                    }
                }
            }
        }
    }
}
