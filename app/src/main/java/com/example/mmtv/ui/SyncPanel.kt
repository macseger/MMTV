package com.example.mmtv.ui

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.mmtv.BuildConfig
import com.example.mmtv.api.NetworkDiagnostics.Phase
import com.example.mmtv.model.MediaType
import com.example.mmtv.repository.CatalogProgress.Section
import com.example.mmtv.repository.SyncActivity
import com.example.mmtv.repository.SyncActivity.Status
import kotlinx.coroutines.delay

private val green = Color(0xFF74D6A4)
private val muted = Color(0xFFBFCAD6)

@Composable
internal fun SyncActivity.recent(): Status? {
    val event by state.collectAsState()
    var expired by remember(this) { mutableStateOf<SyncActivity.Event?>(null) }
    LaunchedEffect(event) {
        val value = event ?: return@LaunchedEffect
        if (value.status != Status.ACTIVE) {
            delay(3000)
            expired = value
        }
    }
    return event?.takeUnless { it === expired }?.status
}

@Composable
internal fun SyncPanel(sections: Map<MediaType, Section>, wait: Long, guide: Status?, tmdb: Status?) {
    Surface(Modifier.width(324.dp), color = Color(0xD914181E), shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
            Text("Synkronisering", color = green, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            CatalogLine(Icons.Default.Tv, "Live-TV", sections[MediaType.LIVE], wait)
            CatalogLine(Icons.Default.Movie, "Filmer", sections[MediaType.MOVIE], wait)
            CatalogLine(Icons.Default.VideoLibrary, "Serier", sections[MediaType.SERIES], wait)
            ActivityLine(Icons.Default.Schedule, "TV-guide (EPG)", guide, "Vid behov", wait)
            if (!BuildConfig.IS_DEV) ActivityLine(Icons.Default.Image, "TMDB", tmdb, "Vilande", 0)
        }
    }
}

private const val NOTICE_MS = 5_000L

@Composable
internal fun TmdbNotice(activity: SyncActivity, hidden: Boolean, modifier: Modifier) {
    val event by activity.state.collectAsState()
    val status = event?.status
    var startedAt by remember(activity) { mutableStateOf<Long?>(null) }
    var previous by remember(activity) { mutableStateOf<Status?>(null) }
    var notice by remember(activity) { mutableStateOf<Status?>(null) }

    // One ACTIVE period covers both trend lists. Never replay a retained result
    // or resume an interrupted notice when leaving the player.
    LaunchedEffect(activity, status, hidden) {
        val changed = previous != status
        previous = status
        if (hidden || !changed) {
            startedAt = null
            notice = null
            return@LaunchedEffect
        }
        when (status) {
            Status.ACTIVE -> {
                startedAt = SystemClock.elapsedRealtime()
                notice = Status.ACTIVE
            }
            Status.COMPLETE -> {
                val start = startedAt ?: return@LaunchedEffect
                startedAt = null
                // Fast syncs still get two full, non-overlapping display periods.
                delay((NOTICE_MS - (SystemClock.elapsedRealtime() - start)).coerceAtLeast(0L))
                notice = Status.COMPLETE
            }
            else -> {
                startedAt = null
                notice = null
                return@LaunchedEffect
            }
        }
        delay(NOTICE_MS)
        notice = null
    }

    if (hidden || notice == null) return
    val complete = notice == Status.COMPLETE
    Surface(modifier, color = Color(0xD914181E), shape = RoundedCornerShape(12.dp)) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(if (complete) Icons.Default.CheckCircle else Icons.Default.Sync,
                null, Modifier.size(18.dp), tint = green)
            Text(
                if (complete) "TMDB-informationen är uppdaterad"
                else "TMDB-information uppdateras i bakgrunden",
                color = Color(0xFFE0E6ED), fontSize = 12.sp, lineHeight = 16.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun CatalogLine(icon: ImageVector, name: String, section: Section?, wait: Long) {
    val phase = section?.phase
    val progress = section?.takeIf { it.total > 0 && phase != Phase.QUEUED }?.let {
        (it.done.toFloat() / it.total).coerceIn(0f, 1f)
    }
    val message = when {
        section == null -> "Vilande"
        section.total == 0 -> "Inget valt"
        phase == Phase.COMPLETE -> "Klar"
        section.status in listOf(401, 403) -> "Åtkomst nekad"
        wait > 0 -> "Servergräns · $wait s"
        phase == Phase.PAUSED -> "Pausad"
        phase == Phase.QUEUED -> "Väntar"
        phase == Phase.PROGRESS -> "Synkar · ${section.done}/${section.total}"
        section.status == 429 -> "Serverbegränsning"
        phase == Phase.TRANSPORT -> "Nätverksfel"
        phase == Phase.STORAGE -> "Lagringsfel"
        phase == Phase.INVALID -> "Fel i uppgifterna"
        section.status > 0 -> "Serverfel ${section.status}"
        else -> "Fel · ofullständig"
    }
    SyncLine(icon, name, message, phase == Phase.COMPLETE && progress != null,
        phase == Phase.PROGRESS && wait == 0L, progress)
}

@Composable
private fun ActivityLine(icon: ImageVector, name: String, status: Status?, idle: String, wait: Long) {
    val message = when {
        status == null -> idle
        status == Status.COMPLETE -> "Klar"
        status == Status.EMPTY -> "Inga träffar"
        wait > 0 -> "Servergräns · $wait s"
        status == Status.LIMITED -> "Serverbegränsning"
        status == Status.ERROR -> "Fel vid hämtning"
        else -> "Hämtar"
    }
    SyncLine(icon, name, message, status == Status.COMPLETE, status == Status.ACTIVE && wait == 0L)
}

@Composable
private fun SyncLine(icon: ImageVector, name: String, message: String, complete: Boolean,
                     active: Boolean, fraction: Float? = null) {
    Column(Modifier.height(29.dp)) {
        Row(Modifier.height(24.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(16.dp), tint = if (active || complete) green else muted)
            Spacer(Modifier.width(7.dp))
            Text(name, Modifier.width(102.dp), color = Color.White, fontSize = 12.sp, maxLines = 1)
            Text(message, Modifier.weight(1f), color = muted, fontSize = 12.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (complete) Icon(Icons.Default.CheckCircle, "Klar", Modifier.size(16.dp), tint = green)
            else if (active && fraction != null) {
                Text("${(fraction * 100).toInt()} %", color = green, fontSize = 12.sp, maxLines = 1)
            }
        }
        val bar = Modifier.fillMaxWidth().height(2.dp)
        val track = Color(0xFF364149)
        if (fraction != null) LinearProgressIndicator({ fraction }, bar, green, track)
        else if (active) LinearProgressIndicator(bar, green, track)
    }
}
