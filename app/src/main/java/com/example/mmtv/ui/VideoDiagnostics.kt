package com.example.mmtv.ui

import android.hardware.display.DisplayManager
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.view.Display
import androidx.annotation.OptIn
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

private val dolbyVisionPrefixes = setOf("dvhe", "dvh1", "dvav", "dva1", "dav1")
private const val Missing = "Ej tillgängligt"

internal data class VideoSample(
    val size: String?, val fps: Float?, val dynamicRange: String?, val space: String?,
    val codec: String?, val decoder: String?, val tunneled: Boolean,
    val bitrate: Int? = null
)

// The player is cleared before Settings opens. Retain only the last rendered video
// characteristics for this ViewModel, never a URL, media item or persistent file.
@OptIn(UnstableApi::class)
internal class VideoDiagnostics {
    var last by mutableStateOf<VideoSample?>(null)
        private set

    private data class DecoderInfo(
        val format: Format, val fps: Float?, val space: String?, val range: String?,
        val hdrPlus: Boolean, val bitrate: Int?
    )

    inner class Observer(private val player: ExoPlayer) : AnalyticsListener {
        @Volatile private var outputInfo: DecoderInfo? = null
        private var shown: Format? = null
        private var checkedOutput: MediaFormat? = null

        fun current(): VideoSample? {
            if (!rendered) return null
            val format = shown ?: return null
            val sample = last ?: return null
            val info = outputInfo?.takeIf { it.format === format } ?: return sample
            return sample.copy(
                fps = sample.fps ?: info.fps,
                space = sample.space ?: info.space,
                dynamicRange = when {
                    sample.dynamicRange == "Dolby Vision" -> sample.dynamicRange
                    info.hdrPlus -> "HDR10+"
                    else -> sample.dynamicRange ?: info.range
                },
                bitrate = info.bitrate
            )
        }

        // Copy metadata only when the codec changes its output format.
        fun metadata(format: Format, output: MediaFormat?) {
            if (output == null || (checkedOutput === output && outputInfo?.format === format)) return
            checkedOutput = output
            fun number(key: String): Number? {
                if (!output.containsKey(key)) return null
                return runCatching { output.getInteger(key) }.getOrNull()
                    ?: runCatching { output.getFloat(key) }.getOrNull()
            }
            outputInfo = DecoderInfo(
                format,
                number(MediaFormat.KEY_FRAME_RATE)?.toFloat()?.takeIf { it.isFinite() && it > 0 },
                when (number(MediaFormat.KEY_COLOR_STANDARD)?.toInt()) {
                    MediaFormat.COLOR_STANDARD_BT709 -> "BT.709"
                    MediaFormat.COLOR_STANDARD_BT601_NTSC, MediaFormat.COLOR_STANDARD_BT601_PAL -> "BT.601"
                    MediaFormat.COLOR_STANDARD_BT2020 -> "BT.2020"
                    else -> null
                },
                when (number(MediaFormat.KEY_COLOR_TRANSFER)?.toInt()) {
                    MediaFormat.COLOR_TRANSFER_SDR_VIDEO -> "SDR"
                    MediaFormat.COLOR_TRANSFER_ST2084 -> "HDR (PQ)"
                    MediaFormat.COLOR_TRANSFER_HLG -> "HLG"
                    else -> null
                },
                Build.VERSION.SDK_INT >= 29 && output.containsKey(MediaFormat.KEY_HDR10_PLUS_INFO),
                number(MediaFormat.KEY_BIT_RATE)?.toInt()?.takeIf { it > 0 }
            )
        }

        private var decoder: String? = null
        private var rendered = false

        override fun onMediaItemTransition(eventTime: AnalyticsListener.EventTime, mediaItem: MediaItem?, reason: Int) {
            rendered = false
        }

        override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String,
                                               initializedTimestampMs: Long, initializationDurationMs: Long) {
            decoder = decoderName
        }

        override fun onVideoDecoderReleased(eventTime: AnalyticsListener.EventTime, decoderName: String) {
            if (decoder == decoderName) decoder = null
            rendered = false
        }

        override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
            rendered = true
            player.videoFormat?.let { record(it) }
        }

        override fun onVideoInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format,
                                                decoderReuseEvaluation: DecoderReuseEvaluation?) {
            if (rendered && decoderReuseEvaluation?.result != DecoderReuseEvaluation.REUSE_RESULT_NO) record(format)
        }

        private fun record(format: Format) {
            shown = format
            val color = format.colorInfo
            val space = when (color?.colorSpace) {
                C.COLOR_SPACE_BT601 -> "BT.601"
                C.COLOR_SPACE_BT709 -> "BT.709"
                C.COLOR_SPACE_BT2020 -> "BT.2020"
                else -> null
            }
            val range = when {
                format.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION ||
                    format.codecs?.substringBefore('.')?.lowercase() in dolbyVisionPrefixes -> "Dolby Vision"
                outputInfo?.let { it.format === format && it.hdrPlus } == true -> "HDR10+"
                color == null -> null
                color.colorTransfer == C.COLOR_TRANSFER_HLG -> "HLG"
                color.colorTransfer == C.COLOR_TRANSFER_ST2084 -> when {
                    color.colorSpace == C.COLOR_SPACE_BT2020 && color.hdrStaticInfo != null ->
                        "HDR10 (PQ, statisk metadata)"
                    else -> "HDR (PQ)"
                }
                color.colorTransfer in listOf(C.COLOR_TRANSFER_SDR, C.COLOR_TRANSFER_SRGB,
                    C.COLOR_TRANSFER_GAMMA_2_2) -> "SDR"
                else -> null
            }
            val codec = when (format.sampleMimeType) {
                MimeTypes.VIDEO_H264 -> "H.264 / AVC"
                MimeTypes.VIDEO_H265 -> "H.265 / HEVC"
                MimeTypes.VIDEO_DOLBY_VISION -> "Dolby Vision"
                MimeTypes.VIDEO_AV1 -> "AV1"
                MimeTypes.VIDEO_VP9 -> "VP9"
                else -> format.sampleMimeType
            }
            last = VideoSample(
                size = if (format.width > 0 && format.height > 0) "${format.width} × ${format.height}" else null,
                fps = format.frameRate.takeIf { it.isFinite() && it > 0f },
                dynamicRange = range, space = space,
                codec = listOfNotNull(codec, format.codecs).joinToString(" · ").ifBlank { null },
                decoder = decoder, tunneled = player.isTunnelingEnabled
            )
        }

        // The player already collects this estimate while its information box is visible.
        fun supplement(format: Format?, fps: Float?) {
            if (!rendered || format == null || format !== shown) return
            val sample = last ?: return
            val range = if (outputInfo?.let { it.format === format && it.hdrPlus } == true && sample.dynamicRange != "Dolby Vision") "HDR10+" else sample.dynamicRange
            if (range != sample.dynamicRange || (sample.fps == null && fps != null)) {
                last = sample.copy(fps = sample.fps ?: fps, dynamicRange = range)
            }
        }
    }
}

internal data class ScreenMode(val size: String, val refresh: Float, val hdr: String)

@Suppress("DEPRECATION")
internal fun Display.readMode(): ScreenMode? {
    if (!isValid) return null
    val current = mode
    val types = if (Build.VERSION.SDK_INT >= 34) current.supportedHdrTypes
        else hdrCapabilities?.supportedHdrTypes
    val hdr = types?.map { type ->
        when (type) {
            Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> "Dolby Vision"
            Display.HdrCapabilities.HDR_TYPE_HDR10 -> "HDR10"
            Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS -> "HDR10+"
            Display.HdrCapabilities.HDR_TYPE_HLG -> "HLG"
            else -> "HDR (typ $type)"
        }
    }?.joinToString(" · ")?.ifEmpty { "Inget rapporterat" } ?: Missing
    return ScreenMode("${current.physicalWidth} × ${current.physicalHeight}", current.refreshRate, hdr)
}

@Composable
private fun screenMode(): ScreenMode? {
    val view = LocalView.current
    var screen by remember(view) { mutableStateOf<ScreenMode?>(null) }
    DisposableEffect(view) {
        val manager = view.context.getSystemService(DisplayManager::class.java)
        val listener = object : DisplayManager.DisplayListener {
            fun update() { screen = view.display?.readMode() }
            override fun onDisplayChanged(displayId: Int) = update()
            override fun onDisplayAdded(displayId: Int) = update()
            override fun onDisplayRemoved(displayId: Int) = update()
        }
        manager.registerDisplayListener(listener, null)
        listener.update()
        onDispose { manager.unregisterDisplayListener(listener) }
    }
    return screen
}

internal fun Float.rate(unit: String) = String.format(Locale.forLanguageTag("sv-SE"), "%.2f %s", this, unit)
internal fun Boolean.answer() = if (this) "Ja" else "Nej"

@Composable
internal fun decoderHardware(decoder: String?): Boolean? {
    val hardware by produceState<Boolean?>(null, decoder) {
        value = null
        val name = decoder ?: return@produceState
        if (Build.VERSION.SDK_INT >= 29) value = withContext(Dispatchers.IO) {
            runCatching {
                MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
                    .firstOrNull { !it.isEncoder && (it.name == name || it.canonicalName == name) }
                    ?.isHardwareAccelerated
            }.getOrNull()
        }
    }
    return hardware
}

@Composable
internal fun VideoDiagnosticsPanel(diagnostics: VideoDiagnostics) {
    val video = diagnostics.last
    val screen = screenMode()
    val hardware = decoderHardware(video?.decoder)
    Text("Videodata gäller senaste uppspelningen i denna session. Skärmläget avläses nu.",
        color = SettingsMuted, style = MaterialTheme.typography.bodySmall)
    VideoCard("Videokälla",
        "Upplösning" to video?.size, "Bildfrekvens" to video?.fps?.rate("fps"),
        "Dynamiskt omfång" to video?.dynamicRange, "Färgrymd" to video?.space,
        "Videocodec" to video?.codec)
    VideoCard("Avkodning",
        "Avkodare" to video?.decoder, "Hårdvaruavkodning" to hardware?.answer(),
        "Tunneling under uppspelning" to video?.tunneled?.answer())
    VideoCard("Aktiv skärm",
        "Fysiskt bildläge" to screen?.size, "Uppdateringsfrekvens" to screen?.refresh?.rate("Hz"),
        "HDR-stöd" to screen?.hdr, "Aktivt HDR-format på utgången" to null)
    Text("HDR-stöd visar vilka format skärmen kan visa. Android rapporterar inte här vilket format som faktiskt visas.",
        color = SettingsMuted, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun VideoCard(title: String, vararg rows: Pair<String, String?>) {
    Surface(Modifier.fillMaxWidth().settingsFocusRing().focusable(), shape = RoundedCornerShape(12.dp),
        border = settingsBorder(false), color = SettingsPanel) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text(title, color = SettingsMint, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            rows.forEach { (label, value) ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(label, Modifier.weight(.43f), color = SettingsMuted, fontSize = 13.sp, lineHeight = 17.sp)
                    Text(value ?: Missing, Modifier.weight(.57f), color = Color.White,
                        fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}
