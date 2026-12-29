package com.example.mmtv.ui

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.mmtv.ui.components.CastButton
import com.google.android.gms.cast.*
import com.google.android.gms.cast.framework.*
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

internal class CastItem(
    val title: String, val episode: String?, val season: Int?, val number: Int?,
    val container: String?, val position: Long, val duration: Long, val playing: Boolean
)

internal fun castMime(path: String, container: String?, live: Boolean) =
    when (path.substringAfterLast('.', "").lowercase()) {
        "m3u8" -> "application/x-mpegURL"
        "mpd" -> "application/dash+xml"
        "ts", "m2ts" -> "video/mp2t"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "mp4", "m4v" -> "video/mp4"
        "mov" -> "video/quicktime"
        "avi" -> "video/x-msvideo"
        else -> container ?: if (live) "video/mp2t" else "video/mp4"
    }

// One controller per player route. Only the main thread touches Cast or the local player.
internal class MobileCast(private val context: Context, private val url: String, val live: Boolean) :
    SessionManagerListener<CastSession> {
    private val handler = Handler(Looper.getMainLooper())
    private var manager: SessionManager? = null
    private var session: CastSession? = null
    private var client: RemoteMediaClient? = null
    private var disposed = false
    private val initialSession = CompletableDeferred<Unit>()
    private var reportedPlaying = false
    private var confirmed = false
    private var ending = false
    private var suspended = false
    private var sent = false
    private var returning: CastItem? = null
    lateinit var takeLocal: () -> CastItem
    lateinit var saveProgress: (Long, Long) -> Unit
    lateinit var ready: () -> Unit
    var remote by mutableStateOf(false)
        private set
    var status by mutableStateOf("")
        private set
    var title by mutableStateOf("")
        private set
    var position by mutableLongStateOf(0L)
        private set
    var duration by mutableLongStateOf(0L)
        private set
    var playing by mutableStateOf(false)
        private set
    var controllable by mutableStateOf(false)
        private set
    var seekable by mutableStateOf(false)
        private set
    var uncertain by mutableStateOf(false)
        private set

    private fun log(event: String) { Log.i("MMTVCast", event) }
    private fun notice(message: String) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    fun consumeReturn() = returning.also { returning = null }

    suspend fun checkExistingSession() {
        // Never block ordinary playback indefinitely if Play services are absent.
        withTimeoutOrNull(1200) { initialSession.await() }
    }

    fun attach() {
        runCatching {
            CastContext.getSharedInstance(context, Dispatchers.IO.asExecutor())
                .addOnSuccessListener {
                    if (disposed) return@addOnSuccessListener
                    manager = it.sessionManager
                    manager?.addSessionManagerListener(this, CastSession::class.java)
                    manager?.currentCastSession?.takeIf { s -> s.isConnected }?.let { s -> connect(s, false) }
                }.addOnCompleteListener { initialSession.complete(Unit) }
                .addOnFailureListener { log("SDK unavailable") }
        }.onFailure { initialSession.complete(Unit); log("SDK initialization failed") }
    }

    private fun detach() {
        handler.removeCallbacksAndMessages(null)
        client?.unregisterCallback(callback)
        client = null
        session = null
        controllable = false
    }

    fun dispose() {
        disposed = true
        manager?.removeSessionManagerListener(this, CastSession::class.java)
        detach()
    }

    private val callback = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() = update()
        override fun onMediaError(error: MediaError) {
            val reason = when (error.reason) {
                MediaError.ERROR_REASON_CONCURRENT_STREAM_LIMIT -> "stream limit"
                MediaError.ERROR_REASON_AUTHENTICATION_EXPIRED -> "authentication"
                MediaError.ERROR_REASON_NOT_SUPPORTED -> "unsupported"
                else -> "receiver"
            }
            log("$reason error code=${error.detailedErrorCode}")
            if (sent && !ending && !confirmed) fail()
        }
    }

    private fun connect(s: CastSession, fresh: Boolean) {
        if (disposed || ending) return
        val c = s.remoteMediaClient ?: return notice("Cast saknar mediaspelare.")
        val matching = c.mediaInfo?.contentId == url && c.hasMediaSession()
        if (!fresh && !remote && !matching && c.hasMediaSession()) return
        if (!remote) {
            val item = takeLocal()
            remote = true
            reportedPlaying = false
            confirmed = false
            sent = false
            title = listOfNotNull(item.title, item.episode).joinToString(" · ")
            position = if (live) 0 else item.position
            duration = item.duration.coerceAtLeast(0)
            playing = item.playing
            pending = item
            seekable = false
        }
        detach()
        suspended = false
        uncertain = false
        session = s
        client = c
        status = "Ansluten · laddar video"
        log("connected")
        c.registerCallback(callback)
        if (matching || sent) {
            sent = true
            c.requestStatus()
            update()
        } else {
            // Local PlaybackTraffic has already been cancelled and ExoPlayer cleared.
            handler.postDelayed({
                if (client === c && !ending && !suspended) load(c, pending)
            }, 500)
        }
        if (!confirmed) handler.postDelayed({
            if (client === c && !confirmed && !ending && !suspended) {
                log("load timeout")
                fail()
            }
        }, 30000)
    }

    private lateinit var pending: CastItem
    private fun load(c: RemoteMediaClient, item: CastItem) {
        runCatching {
            val mime = castMime(Uri.parse(url).lastPathSegment.orEmpty(), item.container, live)
            val metadata = MediaMetadata(when {
                live -> MediaMetadata.MEDIA_TYPE_GENERIC
                item.episode != null -> MediaMetadata.MEDIA_TYPE_TV_SHOW
                else -> MediaMetadata.MEDIA_TYPE_MOVIE
            }).apply {
                putString(MediaMetadata.KEY_TITLE, item.episode ?: item.title)
                if (item.episode != null) {
                    putString(MediaMetadata.KEY_SERIES_TITLE, item.title)
                    item.season?.let { putInt(MediaMetadata.KEY_SEASON_NUMBER, it) }
                    item.number?.let { putInt(MediaMetadata.KEY_EPISODE_NUMBER, it) }
                }
            }
            val info = MediaInfo.Builder(url).setContentType(mime).setMetadata(metadata)
                .setStreamType(if (live) MediaInfo.STREAM_TYPE_LIVE else MediaInfo.STREAM_TYPE_BUFFERED)
                .apply { if (!live && duration > 0) setStreamDuration(duration) }.build()
            val request = MediaLoadRequestData.Builder().setMediaInfo(info).setAutoplay(playing)
                .apply { if (!live) setCurrentTime(position) }.build()
            sent = true
            c.load(request).setResultCallback {
                if (client !== c || ending || suspended) return@setResultCallback
                log("load status=${it.status.statusCode}")
                if (!it.status.isSuccess && !confirmed) fail() else update()
            }
        }.onFailure { log("load exception"); fail() }
    }

    private fun update() {
        val c = client ?: return
        if (ending || suspended || !sent) return
        if (c.mediaInfo?.contentId != url) {
            if (confirmed && c.hasMediaSession() && c.mediaInfo != null) lost()
            return
        }
        val state = c.mediaStatus ?: return
        when (state.playerState) {
            MediaStatus.PLAYER_STATE_PLAYING, MediaStatus.PLAYER_STATE_PAUSED -> {
                val running = state.playerState == MediaStatus.PLAYER_STATE_PLAYING
                if (!confirmed || playing != running) log(if (running) "playing" else "paused")
                if (running && !reportedPlaying) {
                    reportedPlaying = true
                    ready()
                }
                confirmed = true
                playing = running
                controllable = true
                seekable = !live && state.isMediaCommandSupported(MediaStatus.COMMAND_SEEK)
                status = if (running) "Spelar på TV" else "Pausad på TV"
                handler.removeCallbacks(tick)
                tick.run()
            }
            MediaStatus.PLAYER_STATE_BUFFERING -> status = "Buffrar på TV"
            MediaStatus.PLAYER_STATE_IDLE -> {
                log("idle reason=${state.idleReason}")
                when (state.idleReason) {
                    MediaStatus.IDLE_REASON_ERROR -> fail()
                    MediaStatus.IDLE_REASON_FINISHED -> { playing = false; position = 0; stop() }
                    MediaStatus.IDLE_REASON_CANCELED -> if (confirmed) stop()
                }
            }
        }
    }

    private var lastSaved = 0L
    private val tick = object : Runnable {
        override fun run() {
            val c = client ?: return
            if (ending || suspended || live || c.mediaInfo?.contentId != url) return
            if (c.streamDuration > 0) duration = c.streamDuration
            position = c.approximateStreamPosition.coerceAtLeast(0)
            if (kotlin.math.abs(position - lastSaved) >= 30000) {
                saveProgress(position, duration)
                lastSaved = position
            }
            handler.postDelayed(this, 1000)
        }
    }

    fun toggle() {
        val c = client ?: return
        if (controllable) { if (playing) c.pause() else c.play() }
    }

    fun seek(ms: Long) {
        if (controllable && seekable) client?.seek(MediaSeekOptions.Builder().setPosition(ms).build())
    }

    private fun fail() {
        notice("Cast kunde inte läsa videon. Kontrollera format och åtkomst.")
        stop()
    }

    fun stop() {
        if (ending || !remote) return
        ending = true
        controllable = false
        status = "Avslutar Cast"
        log("ending")
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ lost() }, 10000)
        manager?.endCurrentSession(true)
    }

    private fun lost() {
        detach()
        status = "Kontakten bröts. Kontrollera att TV:n har slutat spela."
        uncertain = true
        log("stop unconfirmed")
    }

    fun resumeLocal() {
        detach()
        if (!live) saveProgress(position, duration)
        returning = CastItem(title, null, null, null, null, position, duration, playing)
        ending = false
        uncertain = false
        remote = false
        log("local return")
    }

    override fun onSessionStarting(s: CastSession) = log("connecting")
    override fun onSessionStarted(s: CastSession, id: String) = connect(s, true)
    override fun onSessionStartFailed(s: CastSession, error: Int) {
        log("connection failed=$error")
        notice("Det gick inte att ansluta till Cast.")
    }
    override fun onSessionResuming(s: CastSession, id: String) = log("reconnecting")
    override fun onSessionResumed(s: CastSession, suspended: Boolean) = connect(s, false)
    override fun onSessionResumeFailed(s: CastSession, error: Int) {
        log("resume failed=$error")
        if (remote) lost()
    }
    override fun onSessionSuspended(s: CastSession, reason: Int) {
        if (session !== s) return
        log("suspended=$reason")
        suspended = true
        controllable = false
        status = "Återansluter till TV"
    }
    override fun onSessionEnding(s: CastSession) {
        if (session !== s || ending) return
        ending = true
        controllable = false
        status = "Avslutar Cast"
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ lost() }, 10000)
    }
    override fun onSessionEnded(s: CastSession, error: Int) {
        if (session !== s) return
        log("ended=$error")
        if (error == 0 && !suspended) resumeLocal() else lost()
    }
}

@Composable
internal fun CastControls(cast: MobileCast) {
    BackHandler { if (!cast.uncertain) cast.stop() }
    Column(
        Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()
            .verticalScroll(rememberScrollState()).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)
    ) {
        CastButton(Modifier.size(48.dp))
        Text(cast.title, color = Color.White, style = MaterialTheme.typography.titleLarge)
        Text(cast.status, color = MaterialTheme.colorScheme.primary)
        if (cast.seekable && cast.duration > 0) {
            CinemaTimeline(cast.position, cast.duration, "", remember { FocusRequester() }, cast::seek) {}
        }
        if (cast.uncertain) {
            Button(onClick = cast::resumeLocal) { Text("TV:n har stoppat · fortsätt här") }
        } else {
            Button(onClick = cast::toggle, enabled = cast.controllable) {
                Text(if (cast.playing) "Pausa" else "Spela")
            }
            OutlinedButton(onClick = cast::stop) { Text("Avsluta Cast och fortsätt här") }
        }
    }
}
