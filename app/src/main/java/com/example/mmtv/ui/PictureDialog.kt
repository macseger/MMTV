package com.example.mmtv.ui

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.example.mmtv.player.PlaybackTraffic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val Missing = "Ej tillgängligt"
private val Figures = TextStyle(fontFeatureSettings = "tnum", fontSize = 14.sp, lineHeight = 18.sp)

@Composable
internal fun PictureButton(focus: FocusRequester, up: FocusRequester, left: FocusRequester, open: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Surface(
        onClick = open,
        modifier = Modifier.size(124.dp, 58.dp).focusRequester(focus).onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent {
                val event = it.nativeKeyEvent
                val target = when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> left
                    KeyEvent.KEYCODE_DPAD_UP -> up
                    KeyEvent.KEYCODE_DPAD_RIGHT -> null
                    else -> return@onPreviewKeyEvent false
                }
                if (event.action == KeyEvent.ACTION_DOWN) target?.requestFocus()
                true
            },
        shape = RoundedCornerShape(8.dp), color = SettingsPanel,
        border = if (focused) BorderStroke(3.dp, SettingsFocus) else BorderStroke(1.dp, SettingsLine)
    ) {
        Row(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterVertically) {
            Icon(Icons.Default.Tv, null, Modifier.size(21.dp), tint = SettingsMint)
            Spacer(Modifier.width(6.dp))
            Text("Bildinfo", color = Color.White, fontSize = 14.sp)
        }
    }
}

private fun ConnectivityManager.connection(): String? = runCatching {
    val caps = getNetworkCapabilities(activeNetwork) ?: return null
    when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobilnät"
        else -> null
    }
}.getOrNull()

private data class Reading(
    val video: VideoSample?, val quality: String?, val display: ScreenMode?,
    val transfer: PlaybackTraffic.Sample?, val bitrate: String?, val connection: String?,
    val buffer: String?, val dropped: Int?
)

@kotlin.OptIn(ExperimentalLayoutApi::class)
@OptIn(UnstableApi::class)
@Composable
internal fun PictureDialog(
    player: ExoPlayer, observer: VideoDiagnostics.Observer,
    speed: () -> PlaybackTraffic.Sample?, close: () -> Unit
) {
    val view = LocalView.current
    val currentSpeed by rememberUpdatedState(speed)
    val reading by produceState<Reading?>(null, player, observer, view) {
        val network = view.context.getSystemService(ConnectivityManager::class.java)
        while (true) {
            val connection = withContext(Dispatchers.IO) { network?.connection() }
            val video = observer.current()
            val format = player.videoFormat
            val quality = format?.takeIf { it.width > 0 && it.height > 0 }?.let {
                videoQualityLabel(it.width, it.height)
            }
            val bitrate = format?.averageBitrate?.takeIf { it > 0 }?.let { (it / 1e6f).rate("Mbit/s") }
            val dropped = player.videoDecoderCounters?.let { it.ensureUpdated(); it.droppedBufferCount }
            value = Reading(video, quality, view.display?.readMode(), currentSpeed(), bitrate, connection,
                player.totalBufferedDuration.takeIf { it >= 0 }?.let { (it / 1000f).rate("s") }, dropped)
            delay(1000)
        }
    }
    val data = reading
    val video = data?.video
    val hardware = decoderHardware(video?.decoder)
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val scroll = rememberScrollState()
        val scope = rememberCoroutineScope()
        val focus = remember { FocusRequester() }
        var focused by remember { mutableStateOf(false) }
        Surface(
            modifier = Modifier.padding(12.dp).widthIn(max = 880.dp).fillMaxWidth()
                .onPreviewKeyEvent {
                    val event = it.nativeKeyEvent
                    val direction = when (event.keyCode) {
                        KeyEvent.KEYCODE_DPAD_UP -> -1
                        KeyEvent.KEYCODE_DPAD_DOWN -> 1
                        else -> return@onPreviewKeyEvent false
                    }
                    if (event.action == KeyEvent.ACTION_DOWN) scope.launch {
                        scroll.scrollTo(scroll.value + direction * scroll.viewportSize / 3)
                    }
                    true
                },
            color = SettingsBase.copy(alpha = .94f), shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, SettingsLine)
        ) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Metric("Bildinfo · Källa", data?.quality)
                    val rate = data?.transfer
                    Metric(if (rate?.previous == true) "Senaste överföring" else "Överföring",
                        rate?.let { (it.bitsPerSecond / 1e6f).rate("Mbit/s") })
                    IconButton(onClick = close, modifier = Modifier.focusRequester(focus)
                        .onFocusChanged { focused = it.isFocused }
                        .border(2.dp, if (focused) SettingsFocus else Color.Transparent, RoundedCornerShape(12.dp))) {
                        Icon(Icons.Default.Close, "Stäng Bildinfo", tint = Color.White)
                    }
                }
                Spacer(Modifier.height(12.dp))
                BoxWithConstraints(Modifier.fillMaxWidth().verticalScroll(scroll)) {
                    val columns = maxWidth >= 680.dp
                    val width = if (columns) (maxWidth - 12.dp) / 2 else maxWidth
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        InfoGroup(Modifier.width(width), "Bild",
                            "Videoupplösning" to video?.size, "Bildfrekvens" to video?.fps?.rate("FPS"),
                            "Källformat" to video?.dynamicRange, "Färgrymd" to video?.space,
                            "Videocodec" to video?.codec, "Avkodare" to video?.decoder,
                            "Hårdvaruavkodning" to hardware?.answer(), "Tunneling" to video?.tunneled?.answer(),
                            "Aktiv skärm" to data?.display?.size,
                            "Skärmfrekvens" to data?.display?.refresh?.rate("Hz"),
                            "Aktivt HDR-läge" to null)
                        InfoGroup(Modifier.width(width), "Nätverk och uppspelning",
                            "Anslutning" to data?.connection, "Videobithastighet" to data?.bitrate,
                            "Buffert" to data?.buffer, "Tappade bildrutor" to data?.dropped?.toString())
                    }
                }
            }
        }
        LaunchedEffect(focus) { focus.requestFocus() }
    }
}

@Composable
private fun RowScope.Metric(label: String, value: String?) {
    Column(Modifier.weight(1f)) {
        Text(label, color = SettingsMuted, fontSize = 13.sp)
        Text(value ?: Missing, style = Figures.copy(fontSize = 20.sp, lineHeight = 24.sp),
            fontWeight = FontWeight.Bold, color = SettingsMint)
    }
}

@Composable
private fun InfoGroup(modifier: Modifier, title: String, vararg rows: Pair<String, String?>) {
    Column(modifier.background(SettingsPanel.copy(alpha = .9f), RoundedCornerShape(12.dp)).padding(14.dp)) {
        Text(title, color = SettingsMint, fontWeight = FontWeight.Bold, fontSize = 17.sp)
        Spacer(Modifier.height(6.dp))
        for ((key, value) in rows) {
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                Text(key, Modifier.weight(.46f), color = SettingsMuted, style = Figures)
                Text(value ?: Missing, Modifier.weight(.54f), color = Color.White, style = Figures)
            }
        }
    }
}
