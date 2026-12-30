package com.example.mmtv.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.mmtv.model.*
import com.example.mmtv.repository.*
import androidx.activity.compose.BackHandler
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.flow.first
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.*

private val accent = Color(0xFF36E2D3)
private val muted = Color(0xFFABBCC3)
private val swedish = Locale.forLanguageTag("sv-SE")
private val dateFormat = DateTimeFormatter.ofPattern("EEEE, d MMM", swedish)
private val clockFormat = DateTimeFormatter.ofPattern("HH:mm")
private fun LocalDate.label(today: LocalDate): String {
    val day = format(dateFormat).replaceFirstChar { it.titlecase(swedish) }
    return if (year == today.year) day else "$day $year"
}

@Composable
fun CatchUpScreen(
    viewModel: MediaViewModel,
    isTvMode: Boolean,
    onPlayArchive: (MediaSource, EpgListing, List<MediaSource>) -> Unit,
    onBackPressed: () -> Unit
) {
    val status by viewModel.catalogStatus.collectAsState()
    val selected = viewModel.selectedSyncCategories(MediaType.LIVE)
    var channels by remember(selected) { mutableStateOf<List<MediaSource>>(emptyList()) }
    var reading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var channelId by rememberSaveable { mutableStateOf<Int?>(null) }
    var day by rememberSaveable { mutableLongStateOf(LocalDate.now().toEpochDay()) }
    LaunchedEffect(selected, status[MediaType.LIVE]?.phase, retry) {
        reading = true
        failed = false
        try {
            val catalog = viewModel.getAllLiveChannelsForFavorites()
                .filter { it.tvArchive == true }.distinctBy { it.id }
            viewModel.readCachedArchives(catalog.mapTo(mutableSetOf()) { it.id })
            channels = catalog
            if (catalog.none { it.id == channelId }) channelId = null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        } finally {
            reading = false
        }
    }

    val now by produceState(ZonedDateTime.now()) {
        while (true) {
            delay(60_000)
            value = ZonedDateTime.now()
        }
    }
    val today = now.toLocalDate()
    val cache = viewModel.archiveEpgData.toMap()
    val programs by produceState<List<ArchiveProgram>?>(null, channels, cache, now) {
        if (channels.isEmpty()) return@produceState
        val snapshot = channels
        val instant = now
        value = withContext(Dispatchers.Default) { archivePrograms(snapshot, cache, instant) }
    }
    val channel = channels.firstOrNull { it.id == channelId }
    val scoped = remember(programs, channel, channels) {
        if (channels.isEmpty()) emptyList() else programs.orEmpty().filter {
            channel == null || it.channel.id == channel.id
        }
    }
    val dates = remember(scoped, today, day) {
        (listOf(today, today.minusDays(1), today.minusDays(2), LocalDate.ofEpochDay(day)) +
            scoped.map { it.start.toLocalDate() }).distinct().sortedDescending()
    }
    val visible = remember(scoped, day) { scoped.filter { it.start.toLocalDate().toEpochDay() == day } }
    val loading = reading || (channels.isNotEmpty() && programs == null) ||
        (channel != null && viewModel.isArchiveEpgLoading(channel.id))
    val fetchError = channel != null && viewModel.archiveFailed(channel.id)
    val incomplete = channel == null && channels.any { it.id !in cache || viewModel.archiveFailed(it.id) }

    val menu = rememberLazyListState()
    val list = rememberLazyListState()
    val filters = remember { FocusRequester() }
    val card = remember { FocusRequester() }
    var inFilters by remember { mutableStateOf(false) }
    var savedKey by rememberSaveable { mutableStateOf<String?>(null) }
    var savedIndex by rememberSaveable { mutableIntStateOf(0) }
    var restoring by remember { mutableStateOf(savedKey != null) }
    val target = remember(restoring, visible) {
        if (restoring) savedKey?.let { archiveTarget(visible, it, savedIndex) } else null
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val selection = day to channelId
    var previousSelection by remember { mutableStateOf(selection) }
    LaunchedEffect(selection) {
        if (previousSelection != selection && !restoring && visible.isNotEmpty()) list.scrollToItem(0)
        previousSelection = selection
    }
    LaunchedEffect(Unit) { if (isTvMode && !restoring) filters.requestFocus() }
    LaunchedEffect(target, visible, loading, failed) {
        if (!restoring || loading) return@LaunchedEffect
        lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED }
        if (target == null) {
            filters.requestFocus()
        } else {
            snapshotFlow { list.layoutInfo.totalItemsCount }.first { it == visible.size }
            if (list.layoutInfo.visibleItemsInfo.none { it.key == target.key }) {
                list.scrollToItem(visible.indexOf(target))
            }
            snapshotFlow { list.layoutInfo.visibleItemsInfo }.first { rows -> rows.any { it.key == target.key } }
            card.requestFocus()
        }
        savedKey = null
        restoring = false
    }

    BackHandler { if (inFilters || !isTvMode) onBackPressed() else filters.requestFocus() }
    Row(Modifier.fillMaxSize().background(Color(0xFF090E11)).onPreviewKeyEvent {
        if (!inFilters && it.type == KeyEventType.KeyDown && it.key == Key.DirectionLeft) {
            filters.requestFocus()
            true
        } else false
    }) {
        LazyColumn(
            state = menu,
            modifier = Modifier.width(232.dp).fillMaxHeight().background(Color(0xFF10181D))
                .focusRequester(filters).onFocusChanged { inFilters = it.hasFocus }.focusGroup(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            item { Text("DATUM", color = muted, fontSize = 12.sp) }
            items(dates, key = { "date:$it" }) { date ->
                val label = when (date) {
                    today -> "Idag"
                    today.minusDays(1) -> "Igår"
                    today.minusDays(2) -> "I förrgår"
                    else -> date.label(today)
                }
                Choice(label, date.toEpochDay() == day) { day = date.toEpochDay() }
            }
            item { Text("KANAL", Modifier.padding(top = 10.dp), color = muted, fontSize = 12.sp) }
            item { Choice("Alla kanaler", channelId == null) { channelId = null } }
            items(channels, key = { it.id }) { media ->
                Choice(media.title.orEmpty(), media.id == channelId) {
                    channelId = media.id
                    viewModel.loadArchiveEpg(media)
                }
            }
        }
        Column(Modifier.weight(1f).padding(horizontal = 20.dp, vertical = 10.dp)) {
            Text("Catch-up – TV-arkiv", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 23.sp)
            if (incomplete) {
                Text("Visar hämtade arkivprogram. Välj en kanal för att läsa dess arkiv.",
                    color = muted, fontSize = 13.sp)
            }
            when {
                failed -> Choice("Kunde inte läsa TV-katalogen. Försök igen", false) { retry++ }
                loading -> Text("Läser in arkiv …", color = muted)
                fetchError -> Choice("Kunde inte hämta arkivet. Försök igen", false) {
                    channel?.let(viewModel::loadArchiveEpg)
                }
                visible.isEmpty() -> Text(when {
                    channels.isEmpty() -> "Inga valda kanaler med Catch-up."
                    channel != null && channel.id !in cache -> "Kanalens arkiv har inte hämtats."
                    channel == null && channels.none { it.id in cache } -> "Inga arkiv hämtade ännu."
                    scoped.isEmpty() -> "Inga avslutade program finns tillgängliga i arkivet."
                    else -> "Inga arkivprogram för valt datum."
                }, Modifier.padding(top = 28.dp), color = Color.White)
                else -> Text("${visible.size} program", color = muted, fontSize = 13.sp)
            }
            if (visible.isNotEmpty()) LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(7.dp)) {
                items(visible, key = { it.key }) { program ->
                    val modifier = if (program == target) Modifier.focusRequester(card) else Modifier
                    ProgramCard(program, today, modifier) {
                        if (availableInArchive(program.channel, program.listing, Instant.now().epochSecond)) {
                            if (isTvMode) {
                                savedKey = program.key
                                savedIndex = visible.indexOf(program)
                            }
                            onPlayArchive(program.channel, program.listing, channels)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Panel(modifier: Modifier, selected: Boolean, click: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    Column(modifier.fillMaxWidth().clip(shape)
        .background(if (focused || selected) Color(0xFF123639) else Color(0xFF182229))
        .border(2.dp, if (focused) accent else Color.Transparent, shape)
        .onFocusChanged { focused = it.isFocused }.clickable(onClick = click)
        .padding(horizontal = 12.dp, vertical = 9.dp), content = content)
}

@Composable
private fun Choice(label: String, selected: Boolean, modifier: Modifier = Modifier, click: () -> Unit) {
    Panel(modifier, selected, click) {
        Text(if (selected) "✓  $label" else label, color = if (selected) accent else Color.White, fontSize = 15.sp)
    }
}

@Composable
private fun ProgramCard(program: ArchiveProgram, today: LocalDate, modifier: Modifier, click: () -> Unit) {
    Panel(modifier, false, click) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(program.channel.title.orEmpty(), Modifier.weight(1f), color = accent,
                fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(program.start.toLocalDate().label(today), color = muted, fontSize = 13.sp)
        }
        Row(Modifier.padding(top = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${program.start.format(clockFormat)}–${program.stop.format(clockFormat)}",
                Modifier.width(138.dp), color = Color.White,
                style = TextStyle(fontFeatureSettings = "tnum", fontSize = 20.sp, fontWeight = FontWeight.Bold))
            Text(program.listing.title?.takeIf { it.isNotBlank() } ?: "Program utan titel",
                Modifier.weight(1f), color = Color.White, fontSize = 19.sp, lineHeight = 23.sp)
            Icon(Icons.Default.PlayArrow, "Spela", Modifier.size(22.dp), tint = accent)
        }
        program.listing.description?.takeIf { it.isNotBlank() }?.let {
            Text(it, color = muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
