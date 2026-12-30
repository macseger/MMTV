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
internal fun PpvScreen(
    viewModel: MediaViewModel,
    onMediaSelected: (MediaSource, List<MediaSource>) -> Unit,
    topBarFocusRequester: FocusRequester?
) {
    val status by viewModel.catalogStatus.collectAsState()
    val selected = viewModel.selectedSyncCategories(MediaType.LIVE)
    var groups by remember(selected) { mutableStateOf<List<GroupedMedia>?>(null) }
    var provider by rememberSaveable { mutableStateOf<String?>(null) }
    var day by rememberSaveable { mutableIntStateOf(-1) }
    var reserves by rememberSaveable { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    val startup = viewModel.uiState.isLoading
    val updating = viewModel.isUpdatingBackground
    LaunchedEffect(selected, startup, updating, status[MediaType.LIVE]?.phase, retry) {
        loading = true
        failed = false
        try {
            groups = viewModel.readPpv(selected)
            if (groups.orEmpty().none { it.categoryId == provider }) provider = null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        } finally {
            loading = false
        }
    }

    val now by produceState(ZonedDateTime.now()) {
        while (true) {
            delay(60_000)
            value = ZonedDateTime.now()
        }
    }
    val today = now.toLocalDate()
    val mappings = viewModel.channelToEpgMap.toMap()
    val guides = viewModel.fullEpgData.toMap()
    val parsed by produceState<List<PpvEvent>?>(null, groups, mappings, guides, now) {
        val catalog = groups ?: return@produceState
        val instant = now
        value = withContext(Dispatchers.Default) {
            catalog.flatMap { group ->
                group.items.map { media ->
                    val key = mappings[media.id] ?: media.epgId
                    ppvEvent(media, group.title.orEmpty(), instant, guides[key].orEmpty())
                }
            }.sortedWith(ppvOrder)
        }
    }
    val events = parsed.orEmpty()
    val scoped = remember(events, provider) { events.filter { provider == null || it.media.categoryId == provider } }
    val hidden = if (reserves) 0 else scoped.count { it.reserve }
    val visible = remember(scoped, day, reserves, today) {
        scoped.filter { (reserves || !it.reserve) && (day < 0 || it.date == today.plusDays(day.toLong())) }
            .distinctBy { it.media.id }
    }
    val playlist = remember(visible) { visible.map { it.media } }
    val sections = remember(visible) { visible.groupBy { it.date } }
    val list = rememberLazyListState()
    val filters = remember { FocusRequester() }
    var inFilters by remember { mutableStateOf(false) }
    // Only restore a selection saved by the previous composition, never on the way to playback.
    var savedId by rememberSaveable { mutableStateOf<Int?>(null) }
    var savedIndex by rememberSaveable { mutableIntStateOf(0) }
    var restoring by remember { mutableStateOf(savedId != null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val cardFocus = remember { FocusRequester() }
    val target = remember(restoring, visible) {
        if (!restoring) null else visible.firstOrNull { it.media.id == savedId }
            ?: visible.getOrNull(savedIndex.coerceAtMost(visible.lastIndex))
    }

    // rememberLazyListState already saves the first visible row and its pixel offset.
    val selection = Triple(provider, day, reserves)
    var previousSelection by remember { mutableStateOf(selection) }
    LaunchedEffect(selection) {
        if (previousSelection != selection && !restoring) list.scrollToItem(0)
        previousSelection = selection
    }
    LaunchedEffect(Unit) {
        if (viewModel.isTvMode && !restoring) filters.requestFocus()
    }
    LaunchedEffect(target, sections, failed, parsed != null, loading, startup, updating) {
        if (!restoring || loading || (parsed == null && !failed)) return@LaunchedEffect
        if (target == null && !failed && (startup || updating)) return@LaunchedEffect
        lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED }
        if (target == null) {
            filters.requestFocus()
        } else {
            // Include the date headers when translating the event position to a lazy list row.
            val row = visible.indexOf(target) + sections.keys.indexOf(target.date) + 1
            snapshotFlow { list.layoutInfo.totalItemsCount }.first { it == visible.size + sections.size }
            if (list.layoutInfo.visibleItemsInfo.none { it.key == target.media.id }) {
                list.scrollToItem(row)
            }
            snapshotFlow { list.layoutInfo.visibleItemsInfo }.first { rows ->
                rows.any { it.key == target.media.id }
            }
            cardFocus.requestFocus()
        }
        restoring = false
        savedId = null
    }

    Row(Modifier.fillMaxSize().background(Color(0xFF090E11)).onPreviewKeyEvent {
        when {
            it.type != KeyEventType.KeyDown -> false
            !inFilters && (it.key == Key.Back || it.key == Key.DirectionLeft) -> {
                filters.requestFocus()
                true
            }
            inFilters && it.key == Key.Back && topBarFocusRequester != null -> {
                topBarFocusRequester.requestFocus()
                true
            }
            else -> false
        }
    }) {
        Column(
            Modifier.width(232.dp).fillMaxHeight().background(Color(0xFF10181D))
                .onFocusChanged { inFilters = it.hasFocus }.focusGroup()
                .verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text("DATUM", color = muted, fontSize = 12.sp)
            listOf("Alla datum", "Idag", "Imorgon").forEachIndexed { index, label ->
                Choice(label, day == index - 1, if (index == 0) Modifier.focusRequester(filters) else Modifier) {
                    day = index - 1
                }
            }
            Choice("Visa även reservkanaler", reserves) { reserves = !reserves }
            Text("LEVERANTÖR", Modifier.padding(top = 10.dp), color = muted, fontSize = 12.sp)
            Choice("Alla leverantörer", provider == null) { provider = null }
            groups.orEmpty().forEach { group ->
                Choice(group.title.orEmpty(), provider == group.categoryId) { provider = group.categoryId }
            }
        }
        Column(Modifier.weight(1f).padding(horizontal = 20.dp, vertical = 10.dp)) {
            Text("PPV  /  Evenemang", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 23.sp)
            Text("${visible.size} evenemang  ·  $hidden dolda reservkanaler", color = muted, fontSize = 13.sp)
            if (failed) Choice("Kunde inte läsa TV-katalogen. Försök igen", false) { retry++ }
            if (visible.isEmpty() && !failed) {
                Text(when {
                    loading || startup || updating -> "Läser in evenemang …"
                    groups.orEmpty().isEmpty() -> "Inga valda PPV-kategorier i TV-katalogen."
                    day >= 0 -> "Inga evenemang för dagen. Välj Alla datum för att se även odaterade sändningar."
                    else -> "Inga evenemang med de valda filtren."
                }, Modifier.padding(top = 28.dp), color = Color.White)
            }
            if (visible.isNotEmpty()) LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(7.dp)) {
                sections.forEach { (date, rows) ->
                    item {
                        Text(when (date) {
                            today -> "Idag"
                            today.plusDays(1) -> "Imorgon"
                            null -> "Okänt datum"
                            else -> date.label(today)
                        }, Modifier.padding(top = 10.dp), color = muted, fontWeight = FontWeight.Bold)
                    }
                    items(rows, key = { it.media.id }) { event ->
                        val modifier = if (event == target) Modifier.focusRequester(cardFocus) else Modifier
                        EventCard(event, today, modifier) {
                            if (viewModel.isTvMode) {
                                savedId = event.media.id
                                savedIndex = visible.indexOf(event)
                            }
                            onMediaSelected(event.media, playlist)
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
private fun EventCard(event: PpvEvent, today: LocalDate, modifier: Modifier, click: () -> Unit) {
    Panel(modifier, false, click) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(event.provider, Modifier.weight(1f), color = accent, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(event.date?.label(today) ?: "Okänt datum", color = muted, fontSize = 13.sp)
        }
        Row(Modifier.padding(top = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(event.time?.format(clockFormat) ?: "–:–", Modifier.width(86.dp), color = Color.White,
                style = TextStyle(fontFeatureSettings = "tnum", fontSize = 24.sp, fontWeight = FontWeight.Bold))
            Text(event.name, Modifier.weight(1f), color = Color.White, fontSize = 19.sp, lineHeight = 23.sp)
            Icon(Icons.Default.PlayArrow, "Spela", Modifier.size(22.dp), tint = accent)
        }
    }
}
