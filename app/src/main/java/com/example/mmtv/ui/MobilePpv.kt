package com.example.mmtv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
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
    var day by rememberSaveable { mutableIntStateOf(-1) }
    var reserves by rememberSaveable { mutableStateOf(false) }
    var played by rememberSaveable { mutableStateOf<Int?>(null) }
    val scroll = rememberLazyListState()
    var restoring by remember { mutableStateOf(played != null) }
    val choices = remember(groups) {
        listOf(GroupedMedia("Alla leverantörer", emptyList(), null)) + groups
    }
    val current = choices.firstOrNull { it.categoryId == selectedId } ?: choices.first()

    // Only read cached guide data. The Live TV observer can initiate network requests.
    val mappings = vm.channelToEpgMap.toMap()
    val guides = vm.fullEpgData.toMap()
    val catalog by produceState<MobileCatalog?>(null, groups, mappings, guides) {
        val rows = groups
        val keys = rows.flatMap { it.items }.map { mappings[it.id] ?: it.ppvGuideKey() }.distinct()
        while (true) {
            val now = ZonedDateTime.now()
            val local = try {
                vm.repository.getEpgForChannels(keys)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyMap()
            }
            value = withContext(Dispatchers.Default) {
                val programs = mutableMapOf<Int, EpgListing>()
                val events = rows.flatMap { group ->
                    group.items.map { media ->
                        val key = mappings[media.id] ?: media.ppvGuideKey()
                        val guide = local[key].orEmpty() + guides[key].orEmpty()
                        guide.firstOrNull {
                            (it.startTimestamp ?: 0) <= now.toEpochSecond() &&
                                (it.stopTimestamp ?: 0) > now.toEpochSecond()
                        }?.let { programs[media.id] = it }
                        ppvEvent(media, group.title.orEmpty(), now, guide)
                    }
                }.sortedWith(ppvOrder)
                MobileCatalog(rows, now, events, programs)
            }
            delay(60_000)
        }
    }
    val ready = catalog?.takeIf { it.groups == groups }
    val date = if (day < 0) null else ready?.now?.toLocalDate()?.plusDays(day.toLong())
    val events = remember(ready, selectedId, date, reserves) {
        ready?.events.orEmpty().mobileEvents(selectedId, date, reserves)
    }
    val channels = remember(events) { events.map { it.media } }
    val filters = Triple(selectedId, day, reserves)
    var previous by remember { mutableStateOf(filters) }
    LaunchedEffect(filters) {
        if (filters != previous) {
            restoring = false
            played = null
            scroll.scrollToItem(0)
            previous = filters
        }
    }
    // Navigation saves the first row and pixel offset. Only move if the event has shifted out of view.
    LaunchedEffect(events, reading) {
        if (!restoring || reading || events.isEmpty()) return@LaunchedEffect
        val index = events.indexOfFirst { it.media.id == played }
        if (index >= 0) {
            snapshotFlow { scroll.layoutInfo.totalItemsCount }.first { it == events.size }
            if (scroll.layoutInfo.visibleItemsInfo.none { it.key == played }) scroll.scrollToItem(index)
        }
        restoring = false
    }
    var menu by remember(selected) { mutableStateOf<MediaSource?>(null) }
    val favorites by vm.favorites.collectAsState()
    val favoriteIds = remember(favorites) { favorites.filter { it.type == MediaType.LIVE }.map { it.id }.toSet() }

    Column(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            val dates: @Composable () -> Unit = {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("Alla datum", "Idag", "Imorgon").forEachIndexed { index, label ->
                        FilterChip(day == index - 1, { day = index - 1 }, { Text(label) })
                    }
                }
            }
            val provider: @Composable () -> Unit = {
                MobileCategoryDropdown(choices, current, { it.title.orEmpty() }) { selectedId = it.categoryId }
            }
            val toggle: @Composable () -> Unit = {
                Row(Modifier.toggleable(reserves, role = Role.Checkbox) { reserves = it }.heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(reserves, null)
                    Text("Visa även reservkanaler", Modifier.padding(start = 6.dp), fontSize = 12.sp, lineHeight = 15.sp)
                }
            }
            if (maxWidth >= 700.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.weight(1f)) { dates() }
                    Box(Modifier.weight(1f)) { provider() }
                    Box(Modifier.width(180.dp)) { toggle() }
                }
            } else {
                Column {
                    dates()
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(Modifier.weight(1.3f)) { provider() }
                        Box(Modifier.weight(1f)) { toggle() }
                    }
                }
            }
        }
        if (channels.isEmpty()) {
            val waiting = ready == null || reading || startup || live?.phase == Phase.QUEUED || live?.phase == Phase.PROGRESS
            val message = when {
                failed -> "Det gick inte att läsa in PPV-sändningarna."
                waiting -> "Läser in PPV…"
                live?.phase == Phase.PAUSED -> "Uppdateringen av kanallistan är pausad."
                live?.unfinished == true -> "Kanallistan är ofullständig. ${live.label(0L)}"
                live == null && vm.startupError != null -> "Det gick inte att läsa in kanallistan."
                day >= 0 -> "Inga evenemang för dagen. Välj Alla datum för att se även odaterade sändningar."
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
            LazyColumn(state = scroll, modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(10.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                items(events, key = { it.media.id }) { event ->
                    val row = event.media.copy(isFavorite = event.media.id in favoriteIds)
                    PpvChannelRow(row, event, ready?.programs?.get(row.id),
                        play = { played = row.id; play(row, channels) }, favorite = { menu = row })
                }
            }
        }
    }
    menu?.let { FavoriteDialog(it, vm::toggleFavorite) { menu = null } }
}

private fun MediaSource.ppvGuideKey() = epgId?.takeIf(String::isNotBlank) ?: "stream:$id"

private data class MobileCatalog(
    val groups: List<GroupedMedia>, val now: ZonedDateTime,
    val events: List<PpvEvent>, val programs: Map<Int, EpgListing>
)

private val turquoise = Color(0xFF36E2D3)
private val dateFormat = DateTimeFormatter.ofPattern("EEE d MMM", Locale.forLanguageTag("sv-SE"))
private val clockFormat = DateTimeFormatter.ofPattern("HH:mm")

@Composable
private fun PpvChannelRow(
    channel: MediaSource, event: PpvEvent, program: EpgListing?, play: () -> Unit, favorite: () -> Unit
) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp)).background(Color(0xFF151F25)),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).clickable(onClick = play).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Default.PlayArrow, "Spela", Modifier.size(24.dp), tint = turquoise)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                val heading = listOfNotNull(event.provider, event.date?.format(dateFormat),
                    if (event.reserve) "Reservkanal" else null).joinToString("  ·  ")
                Text(heading, fontSize = 12.sp, lineHeight = 16.sp, color = turquoise)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    event.time?.let {
                        Text(it.format(clockFormat), color = Color(0xFF79ED98), fontWeight = FontWeight.Bold,
                            fontSize = 15.sp, lineHeight = 20.sp)
                    }
                    Text(event.name, color = Color.White, fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp, lineHeight = 20.sp)
                }
                program?.title?.takeIf { it.isNotBlank() && it != event.name && it != channel.title }?.let {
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
