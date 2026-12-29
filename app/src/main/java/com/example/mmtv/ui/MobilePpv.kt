package com.example.mmtv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.mmtv.api.NetworkDiagnostics.Phase
import com.example.mmtv.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun MobilePpv(vm: MediaViewModel, play: (MediaSource, List<MediaSource>) -> Unit) {
    val status by vm.catalogStatus.collectAsState()
    val live = status[MediaType.LIVE]
    val selected = vm.selectedSyncCategories(MediaType.LIVE)
    val startup = vm.uiState.isLoading
    val updating = vm.isUpdatingBackground
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var groups by remember(selected) { mutableStateOf<List<GroupedMedia>>(emptyList()) }
    var reading by remember(selected) { mutableStateOf(true) }
    var failed by remember(selected) { mutableStateOf(false) }

    // Display local rows immediately, even during background work. Re-read on completion.
    LaunchedEffect(selected, startup, updating, live?.phase) {
        reading = true
        failed = false
        try {
            groups = vm.readMobilePpv(selected)
            if (groups.none { it.categoryId == selectedId }) selectedId = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        } finally {
            reading = false
        }
    }
    val choices = remember(groups) {
        val all = GroupedMedia("Alla PPV-kanaler", groups.flatMap { it.items }.distinctBy { it.id }, null)
        listOf(all) + groups
    }
    val current = choices.firstOrNull { it.categoryId == selectedId } ?: choices.first()
    val channels = current.items
    val scroll = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var menu by remember(selected) { mutableStateOf<MediaSource?>(null) }
    val favorites by vm.favorites.collectAsState()
    val favoriteIds = remember(favorites) { favorites.filter { it.type == MediaType.LIVE }.map { it.id }.toSet() }

    Column(Modifier.fillMaxSize()) {
        Box(Modifier.padding(horizontal = 12.dp)) {
            MobileCategoryDropdown(choices, current, { it.title.orEmpty() }) {
                selectedId = it.categoryId
                scope.launch { scroll.scrollToItem(0) }
            }
        }
        if (channels.isEmpty()) {
            val waiting = reading || startup || live?.phase == Phase.QUEUED || live?.phase == Phase.PROGRESS
            val message = when {
                failed -> "Det gick inte att läsa in PPV-sändningarna."
                waiting -> "Läser in PPV…"
                live?.phase == Phase.PAUSED -> "Uppdateringen av kanallistan är pausad."
                live?.unfinished == true -> "Kanallistan är ofullständig. ${live.label(0L)}"
                live == null && vm.startupError != null -> "Det gick inte att läsa in kanallistan."
                else -> "Inga tillgängliga PPV-sändningar just nu."
            }
            Box(Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (!failed && waiting) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    Text(message, textAlign = TextAlign.Center)
                }
            }
        } else {
            // The Live-TV observer can request missing guide data online. PPV uses only Room.
            val programs by produceState<Map<String, EpgListing>>(emptyMap(), channels) {
                val keys = channels.map { it.ppvGuideKey() }
                while (true) {
                    val now = System.currentTimeMillis() / 1000
                    try {
                        value = vm.repository.getEpgForChannels(keys, now, now + 1).mapNotNull { (key, rows) ->
                            rows.firstOrNull { (it.startTimestamp ?: 0) <= now && (it.stopTimestamp ?: 0) > now }
                                ?.let { key to it }
                        }.toMap()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        value = emptyMap()
                    }
                    delay(60_000)
                }
            }
            LazyColumn(state = scroll, modifier = Modifier.fillMaxSize()) {
                items(channels, key = { it.id }) { channel ->
                    val row = channel.copy(isFavorite = channel.id in favoriteIds)
                    PpvChannelRow(row, programs[channel.ppvGuideKey()],
                        play = { play(row, channels) }, favorite = { menu = row })
                }
            }
        }
    }
    menu?.let { FavoriteDialog(it, vm::toggleFavorite) { menu = null } }
}

private fun MediaSource.ppvGuideKey() = epgId?.takeIf(String::isNotBlank) ?: "stream:$id"

@Composable
private fun PpvChannelRow(
    channel: MediaSource, program: EpgListing?, play: () -> Unit, favorite: () -> Unit
) {
    val title = channel.title.orEmpty()
    val (heading, event) = remember(title) { ppvTitleParts(title) }
    val context = LocalContext.current
    val icon = channel.resolvedIcon?.takeIf { it.isNotBlank() } ?: channel.icon
    val request = remember(context, icon) {
        ImageRequest.Builder(context).data(icon).networkCachePolicy(CachePolicy.DISABLED).build()
    }
    var missing by remember(icon) { mutableStateOf(icon.isNullOrBlank()) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).clickable(onClick = play).heightIn(min = 52.dp)
            .padding(start = 10.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Box(Modifier.size(34.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF151B20)),
                contentAlignment = Alignment.Center) {
                if (missing) Icon(Icons.Default.LiveTv, null, Modifier.size(18.dp), tint = Color.LightGray)
                else AsyncImage(request, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit,
                    onError = { missing = true })
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (heading != null) Text(heading, fontSize = 11.sp, lineHeight = 14.sp,
                    color = MaterialTheme.colorScheme.primary)
                Text(event, color = Color.White, fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp, lineHeight = 18.sp, softWrap = true)
                program?.title?.takeIf { it.isNotBlank() && it != event && it != title }?.let {
                    Text(it, fontSize = 11.sp, lineHeight = 14.sp, color = Color.LightGray)
                }
                val start = program?.startTimestamp ?: 0L
                val stop = program?.stopTimestamp ?: 0L
                if (stop > start) LinearProgressIndicator(
                    progress = { ((System.currentTimeMillis() / 1000 - start).toFloat() / (stop - start)).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(2.dp))
            }
        }
        IconButton(favorite, Modifier.size(48.dp)) {
            Icon(if (channel.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                if (channel.isFavorite) "Ta bort från favoriter" else "Lägg till i favoriter",
                Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        }
    }
}
