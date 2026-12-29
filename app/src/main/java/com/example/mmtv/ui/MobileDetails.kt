package com.example.mmtv.ui

import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.mmtv.api.SessionManager
import com.example.mmtv.model.*
import kotlinx.coroutines.launch

@Composable
internal fun MobileDetails(
    media: MediaSource, metadata: DetailMetadata, backdrop: String?, loading: Boolean,
    seasons: Map<String, List<Episode>>, names: Map<String, String>,
    resume: Triple<Episode, String?, Int>?, watched: Boolean, session: SessionManager,
    favorite: () -> Unit, play: (Episode?) -> Unit
) {
    val series = media.type == MediaType.SERIES
    val keys = seasons.keys.sortedBy { it.toIntOrNull() ?: Int.MAX_VALUE }
    var selected by rememberSaveable(media.id) { mutableStateOf<String?>(null) }
    val firstPlayable = keys.firstOrNull { !seasons[it].isNullOrEmpty() }
    val season = selected?.takeIf { it in keys } ?: resume?.second ?: firstPlayable ?: keys.firstOrNull()
    val episodes = seasons[season].orEmpty()
    val scroll = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val back = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val accent = MaterialTheme.colorScheme.primary
    val facts = listOfNotNull(metadata.releaseDate, metadata.rating?.takeUnless { it.isBlank() || it == "0.0" }
        ?.let { "★ $it" }, metadata.genre).filter(String::isNotBlank).joinToString("  ·  ")
    fun label(key: String) = names[key]?.takeIf { it.isNotBlank() } ?: "Säsong $key"

    BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xFF080C11))) {
        val compact = maxWidth > maxHeight
        if (backdrop != null) AsyncImage(backdrop, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        val shade = Brush.verticalGradient(listOf(Color(0x80030910), Color(0xDC060A10), Color(0xFC060A10)))
        LazyColumn(Modifier.fillMaxSize().background(shade), state = scroll,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ back?.onBackPressed() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Tillbaka") }
                    Spacer(Modifier.weight(1f))
                    IconToggleButton(media.isFavorite, { favorite() }) {
                        Icon(if (media.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                            if (media.isFavorite) "Ta bort från favoriter" else "Lägg till i favoriter",
                            tint = if (media.isFavorite) accent else Color.White)
                    }
                }
                if (!compact && backdrop != null) Spacer(Modifier.height(64.dp))
                Text(media.title ?: "Okänd titel", fontWeight = FontWeight.Bold,
                    style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall)
                if (facts.isNotBlank()) Text(facts, Modifier.padding(top = 5.dp), color = Color.LightGray,
                    style = MaterialTheme.typography.bodyMedium)
                Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    val target = resume?.first ?: seasons[firstPlayable]?.firstOrNull()
                    val playWidth = if (compact) Modifier.widthIn(min = 136.dp, max = 240.dp) else Modifier.weight(1f)
                    Button({ play(target) }, playWidth.heightIn(min = 48.dp),
                        enabled = !series || (!loading && target != null), shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(contentColor = Color.Black)) {
                        Icon(Icons.Default.PlayArrow, null)
                        Text(if (series && watched && resume != null) "Fortsätt S${resume.second} A${resume.third}" else "Spela")
                    }
                    if (series && keys.isNotEmpty()) TextButton({ scope.launch { scroll.animateScrollToItem(1) } }) {
                        Text("Avsnitt")
                    }
                }
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(metadata.plot ?: if (loading) "Laddar information…" else "Ingen beskrivning tillgänglig.",
                    style = MaterialTheme.typography.bodyLarge)
                listOf("Regi" to metadata.director, "Medverkande" to metadata.cast).forEach { (role, people) ->
                    if (!people.isNullOrBlank()) {
                        Text(role, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.labelMedium, color = accent)
                        Text(people, style = MaterialTheme.typography.bodySmall, color = Color.LightGray)
                    }
                }
            }
            if (series && season != null) {
                item {
                    var open by remember { mutableStateOf(false) }
                    Box {
                        OutlinedButton({ open = true }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text(label(season) + " · ${episodes.size} avsnitt", Modifier.weight(1f))
                            Icon(Icons.Default.ArrowDropDown, "Välj säsong")
                        }
                        DropdownMenu(open, { open = false }) {
                            keys.forEach { key ->
                                DropdownMenuItem(text = { Text(label(key)) }, onClick = {
                                    selected = key
                                    open = false
                                    scope.launch { scroll.scrollToItem(1) }
                                })
                            }
                        }
                    }
                }
                itemsIndexed(episodes, key = { index, _ -> "$season-$index" }) { index, ep ->
                    val id = media.playbackKey(ep)
                    val progress = episodeWatchProgress(id?.let(session::getPlaybackPosition) ?: 0L,
                        id?.let(session::getPlaybackDuration) ?: 0L, ep.info?.duration)
                    Surface(onClick = { play(ep) }, color = Color(0xEB172029), shape = RoundedCornerShape(12.dp)) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (!ep.info?.icon.isNullOrBlank()) AsyncImage(ep.info?.icon, null,
                                Modifier.size(72.dp, 44.dp), contentScale = ContentScale.Crop)
                            Column(Modifier.weight(1f)) {
                                val number = ep.episodeNumber ?: index + 1
                                val title = remember(ep.title, media.title, metadata.releaseDate, season, number) {
                                    mobileEpisodeTitle(ep.title, media.title, metadata.releaseDate?.take(4),
                                        ep.seasonNumber ?: season.toIntOrNull(), number)
                                }
                                Text(if (title.isBlank()) "Avsnitt $number" else "$number · $title",
                                    style = MaterialTheme.typography.titleSmall)
                                ep.info?.duration?.let { Text(it, color = accent, style = MaterialTheme.typography.labelSmall) }
                                ep.info?.plot?.let { Text(it, style = MaterialTheme.typography.bodySmall,
                                    color = Color.LightGray, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                                if (progress != null) LinearProgressIndicator(progress = { progress },
                                    modifier = Modifier.fillMaxWidth().padding(top = 5.dp).height(3.dp))
                            }
                            Icon(Icons.Default.PlayArrow, "Spela avsnitt", tint = accent)
                        }
                    }
                }
            } else if (series && !loading) item { Text("Inga avsnitt tillgängliga") }
        }
    }
}
