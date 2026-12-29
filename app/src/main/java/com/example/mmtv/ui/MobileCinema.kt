package com.example.mmtv.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import java.util.Locale
import kotlin.math.roundToLong

private fun cinemaTime(ms: Long): String {
    val seconds = ms.coerceAtLeast(0L) / 1000
    return String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
}

@Composable
internal fun MobileCinema(
    title: String?, poster: String?, episode: String?, rating: String?, metadata: String?, plot: String?,
    position: Long, duration: Long, feedback: String?, resizeLabel: String,
    focus: FocusRequester, seekTo: (Long) -> Unit, scrubbing: (Boolean) -> Unit,
    dismiss: () -> Unit, actions: @Composable RowScope.() -> Unit
) {
    val panel = Color(0xE610171F)
    val shape = RoundedCornerShape(14.dp)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val short = maxHeight < 450.dp
        Box(Modifier.matchParentSize().clickable(onClick = dismiss))
        Column(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().background(panel, shape)
                    .verticalScroll(rememberScrollState()).padding(9.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        if (!poster.isNullOrBlank()) AsyncImage(poster, null,
                            Modifier.width(if (short) 32.dp else 44.dp).aspectRatio(2f / 3f),
                            contentScale = ContentScale.Crop)
                        Column(Modifier.weight(1f)) {
                            Text(title.orEmpty(), fontWeight = FontWeight.Bold, fontSize = 16.sp, lineHeight = 19.sp)
                            if (!episode.isNullOrBlank()) Text(episode, style = MaterialTheme.typography.bodySmall)
                            val facts = listOfNotNull(rating?.takeIf { it.isNotBlank() && it != "0.0" }?.let { "★ $it" },
                                metadata).joinToString(" · ")
                            if (facts.isNotBlank()) Text(facts, color = Color.LightGray, style = MaterialTheme.typography.labelSmall)
                        }
                        com.example.mmtv.ui.components.CastButton(Modifier.size(38.dp))
                    }
                    if (!plot.isNullOrBlank()) {
                        var expanded by remember(title, episode) { mutableStateOf(false) }
                        Text(plot, Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(top = 4.dp),
                            color = Color.LightGray, style = MaterialTheme.typography.bodySmall,
                            maxLines = if (expanded) Int.MAX_VALUE else if (short) 1 else 3,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                }
            }
            Column(Modifier.fillMaxWidth().background(panel, shape).padding(horizontal = 10.dp, vertical = 5.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                CinemaTimeline(position, duration, feedback ?: resizeLabel, focus, seekTo, scrubbing)
                Row(Modifier.widthIn(max = 316.dp).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp), content = actions)
            }
        }
    }
}

@Composable
internal fun CinemaTimeline(
    position: Long, duration: Long, hint: String, focus: FocusRequester,
    seekTo: (Long) -> Unit, scrubbing: (Boolean) -> Unit
) {
    var preview by remember(duration) { mutableStateOf<Long?>(null) }
    val shown = preview ?: position
    val fraction = if (duration > 0) (shown.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val accent = MaterialTheme.colorScheme.primary
    val commit by rememberUpdatedState(seekTo)
    val changed by rememberUpdatedState(scrubbing)
    Column(Modifier.fillMaxWidth().focusRequester(focus).focusable(duration > 0)
        .semantics {
            contentDescription = "Spola"
            stateDescription = cinemaTime(shown)
            progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
            if (duration > 0) setProgress { value ->
                commit((value.coerceIn(0f, 1f) * duration).roundToLong())
                true
            }
        }
        .pointerInput(duration) {
            if (duration <= 0) return@pointerInput
            val inset = 8.dp.toPx()
            fun target(x: Float) = timelinePosition(x, size.width, inset, duration)
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                changed(true)
                try {
                    preview = target(down.position.x)
                    while (true) {
                        val event = awaitPointerEvent()
                        val finger = event.changes.singleOrNull() ?: break
                        if (finger.id != down.id || finger.isConsumed) break
                        val time = target(finger.position.x)
                        finger.consume()
                        if (!finger.pressed) {
                            commit(time)
                            break
                        }
                        preview = time
                    }
                } finally {
                    preview = null
                    changed(false)
                }
            }
        }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(cinemaTime(shown) + " / " + if (duration > 0) cinemaTime(duration) else "–",
                style = MaterialTheme.typography.labelMedium, color = if (preview != null) accent else Color.White)
            Spacer(Modifier.weight(1f))
            Text(hint, color = Color.LightGray, style = MaterialTheme.typography.labelSmall)
        }
        Canvas(Modifier.fillMaxWidth().height(32.dp).padding(horizontal = 8.dp)) {
            val thumb = Offset(size.width * fraction, center.y)
            val start = Offset(0f, center.y)
            drawLine(Color.Gray, start, Offset(size.width, center.y), 4.dp.toPx(), StrokeCap.Round)
            drawLine(accent, start, thumb, 4.dp.toPx(), StrokeCap.Round)
            drawCircle(accent, if (preview != null) 8.dp.toPx() else 6.dp.toPx(), thumb)
        }
    }
}
