package com.example.mmtv.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.mmtv.model.*
import kotlinx.coroutines.delay

@Composable
internal fun MobileHome(vm: MediaViewModel, reset: Int, select: (MediaSource) -> Unit, navigate: (String) -> Unit) {
    val recent by vm.recentlyAdded.collectAsState()
    val favorites by vm.favorites.collectAsState()
    val state = vm.uiState
    val channels = vm.homeLiveChannels
    val history = state.history.filter { it.type != MediaType.LIVE }.take(15)
    val scroll = rememberLazyListState()
    var applied by rememberSaveable { mutableIntStateOf(0) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis() / 1000) }
    LaunchedEffect(reset) {
        if (reset > 0 && reset != applied) {
            scroll.scrollToItem(0)
            applied = reset
        }
    }
    LaunchedEffect(state.history, state.isLoading, state.liveCategories) { vm.loadHomeLiveChannels(state.history) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            now = System.currentTimeMillis() / 1000
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = ((maxWidth - 44.dp) / 3).coerceIn(88.dp, 150.dp)
        LazyColumn(Modifier.fillMaxSize(), state = scroll, contentPadding = PaddingValues(vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item("shortcuts") {
                LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { OutlinedButton({ navigate("catchup") }) { Text("Catch-up") } }
                    item { OutlinedButton({ navigate("ppv") }) { Text("PPV") } }
                }
            }
            if (channels.isNotEmpty()) {
                item("live") {
                    Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Senaste livekanaler", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                        if (channels.size > 3) TextButton({ expanded = !expanded }) {
                            Text(if (expanded) "Visa färre" else "Visa alla")
                        }
                    }
                }
                items(if (expanded) channels else channels.take(3), key = { "live-${it.media.id}" }) { entry ->
                    val channel = entry.media
                    LaunchedEffect(channel.id) { vm.observeGuide(channel.id) }
                    val current = vm.getCachedCurrentEpgForId(channel.id, now) ?: entry.currentProgram
                    ChannelRow(channel, current, now) { select(channel) }
                }
            }
            if (history.isNotEmpty()) item("continue") {
                Shelf("Fortsätt titta", history) { media ->
                    HistoryCard(media, vm, Modifier.width(width * 1.4f), onClick = { select(media) })
                }
            }
            fun LazyListScope.trends(title: String, data: List<HomeDiscoveryItem>) {
                if (data.isNotEmpty()) item(title) {
                    Shelf(title, data.take(10)) { entry ->
                        val media = entry.media
                        val poster = media.copy(title = entry.title, icon = entry.posterUrl?.takeIf { it.isNotBlank() } ?: media.icon)
                        MediaCard(poster, vm, cardWidth = width, onClick = { select(media) },
                            onToggleFavorite = { vm.toggleFavorite(media) })
                    }
                }
            }
            trends("Trendar – filmer", vm.discoveryMovies)
            trends("Trendar – serier", vm.discoverySeries)
            fun LazyListScope.posters(title: String, data: List<MediaSource>) {
                if (data.isNotEmpty()) item(title) {
                    Shelf(title, data) { media ->
                        MediaCard(media, vm, cardWidth = width, onClick = { select(media) },
                            onToggleFavorite = { vm.toggleFavorite(media) })
                    }
                }
            }
            posters("Nyligen tillagt", recent)
            posters("Favoriter – filmer", favorites.filter { it.type == MediaType.MOVIE })
            posters("Favoriter – serier", favorites.filter { it.type == MediaType.SERIES })
        }
        if (state.isLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
private fun <T> Shelf(title: String, data: List<T>, card: @Composable (T) -> Unit) {
    Text(title, Modifier.padding(horizontal = 14.dp, vertical = 8.dp), style = MaterialTheme.typography.titleSmall)
    LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(data) { card(it) }
    }
}

@Composable
private fun ChannelRow(media: MediaSource, program: EpgListing?, now: Long, play: () -> Unit) {
    var open by remember(program?.startTimestamp) { mutableStateOf(false) }
    val description = program?.description.orEmpty()
    Surface(Modifier.padding(horizontal = 12.dp).fillMaxWidth(), shape = RoundedCornerShape(16.dp),
        color = Color(0xFF151B20)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).clickable(onClick = play).padding(10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AsyncImage(media.resolvedIcon?.takeIf { it.isNotBlank() } ?: media.icon, null,
                    Modifier.size(42.dp), contentScale = ContentScale.Fit)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(media.title.orEmpty(), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(program?.title.orEmpty().ifBlank { "Programinfo saknas" }, style = MaterialTheme.typography.bodySmall,
                        color = Color.LightGray, maxLines = if (open) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis)
                    val start = program?.startTimestamp ?: 0L
                    val stop = program?.stopTimestamp ?: 0L
                    if (stop > start) LinearProgressIndicator(
                        progress = { ((now - start).toFloat() / (stop - start)).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(3.dp))
                    if (description.isNotBlank()) Text(description, color = Color(0xFFA8B5BD),
                        style = MaterialTheme.typography.bodySmall, maxLines = if (open) Int.MAX_VALUE else 1,
                        overflow = TextOverflow.Ellipsis)
                }
            }
            if (description.isNotBlank()) IconButton({ open = !open }) {
                Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    if (open) "Dölj beskrivning" else "Visa beskrivning")
            }
        }
    }
}

@Composable
internal fun MobileFavorites(vm: MediaViewModel, select: (MediaSource) -> Unit) {
    val favorites by vm.favorites.collectAsState()
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Text("Favoriter", Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.titleLarge)
        if (favorites.isEmpty()) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
                Icon(Icons.Default.FavoriteBorder, null, Modifier.size(52.dp), tint = MaterialTheme.colorScheme.primary)
                Text("Inga favoriter ännu", style = MaterialTheme.typography.titleMedium)
                Text("Tryck på hjärtat i kanallistan eller välj Favorit i spelarens infopanel. För filmer och serier hittar du hjärtat på detaljsidan.",
                    color = Color.LightGray, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
            return@Column
        }
        LazyVerticalGrid(GridCells.Adaptive(104.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(favorites) { media ->
                if (media.type == MediaType.LIVE) {
                    HistoryCard(media, vm, onClick = { select(media) }, onToggleFavorite = { vm.toggleFavorite(media) })
                } else MediaCard(media, vm, onClick = { select(media) }, onToggleFavorite = { vm.toggleFavorite(media) })
            }
        }
    }
}

@Composable
internal fun MobileCategories(count: Int, selected: Int, title: (Int) -> String, choose: (Int) -> Unit) {
    val tabs = rememberLazyListState()
    LaunchedEffect(selected, count) {
        if (selected in 0 until count && tabs.layoutInfo.visibleItemsInfo.none { it.index == selected }) {
            tabs.scrollToItem(selected)
        }
    }
    LazyRow(state = tabs, contentPadding = PaddingValues(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(count) { index ->
            FilterChip(selected == index, { choose(index) }, label = { Text(title(index), maxLines = 1) })
        }
    }
}
