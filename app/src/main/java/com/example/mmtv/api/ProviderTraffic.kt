package com.example.mmtv.api

import com.example.mmtv.api.NetworkDiagnostics.Kind
import com.example.mmtv.api.NetworkDiagnostics.Phase
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/** Terminal for this operation. Do not retry in Retrofit, WorkManager or the player. */
class ProviderStop(val status: Int) : IOException("Provider request stopped") {
    companion object {
        fun from(error: Throwable) = generateSequence(error) { it.cause }
            .filterIsInstance<ProviderStop>().firstOrNull()
    }
}

object ProviderTraffic {
    private val hosts = ConcurrentHashMap<String, Gate>()
    private val ordinaryImages by lazy { OkHttpClient() }
    private val tmdbImages by lazy { TmdbNetwork.clientBuilder("image").build() }
    private val providerImages = ConcurrentHashMap<String, OkHttpClient>()
    val images = Call.Factory { request ->
        val host = request.url.host
        val client = if (host == "image.tmdb.org") tmdbImages else providerImages[host] ?: ordinaryImages
        client.newCall(request)
    }

    // Only artwork hosted by a provider joins its queue. Never send account UA for images.
    fun registerImages(server: String) {
        val origin = server.toHttpUrl()
        providerImages.computeIfAbsent(origin.host) {
            configure(ordinaryImages.newBuilder(), origin, ProviderAgent.default, Kind.IMAGE).build()
        }
    }

    private val transfers = ConcurrentHashMap<Call, Transfer>()
    private val playbackLock = Any()
    private var current: Any? = null
    private val videoCalls = mutableMapOf<Call, Any>()
    @Volatile private var loadDeadline: (String) -> Long = { 0 }
    @Volatile private var saveDeadline: (String, Long) -> Unit = { _, _ -> }

    fun persistence(load: (String) -> Long, save: (String, Long) -> Unit) {
        loadDeadline = load
        saveDeadline = save
    }

    private fun gate(host: String) = hosts.computeIfAbsent(host) { Gate(it) }
    fun cooldown(server: String) = gate(server.toHttpUrl().host).remaining()
    fun limited(server: String) = cooldown(server) > 0
    fun playing() = synchronized(playbackLock) { current != null }

    // Retrofit cancellation only owns the call until @Streaming hands the body
    // to the repository. Cancel the underlying call to unblock a pending read.
    fun interruptGuide() {
        transfers.forEach { (call, transfer) ->
            if (transfer.kind == Kind.XMLTV) call.cancel()
        }
    }

    internal fun cancelServer(server: String) {
        val old = gate(server.toHttpUrl().host)
        transfers.forEach { (call, transfer) -> if (transfer.gate === old) call.cancel() }
    }

    private val closer by lazy {
        java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "MMTV-stream-close").apply { isDaemon = true }
        }
    }

    private fun cancelVideos(calls: List<Call>) {
        calls.forEach { call ->
            val transfer = transfers[call]
            transfer?.requestStop()
            call.cancel()
            // Cancellation interrupts the socket. An abandoned, buffered body can
            // otherwise keep callEnd pending until the next Media3 read.
            transfer?.response?.let { response ->
                closer.schedule({
                    // Give Media3's loader first opportunity to close its own response.
                    if (transfers[call] === transfer) runCatching { response.close() }
                }, 250, TimeUnit.MILLISECONDS)
            }
        }
    }

    fun begin(owner: Any) {
        val stale = synchronized(playbackLock) {
            current = owner
            transfers.filterValues { it.owner != null && it.owner !== owner }.keys.toList()
        }
        cancelVideos(stale)
        interruptGuide()
        NetworkDiagnostics.record(Kind.VIDEO, Phase.SWITCH)
    }

    fun end(owner: Any) {
        val stale = synchronized(playbackLock) {
            if (current === owner) current = null
            transfers.filterValues { it.owner === owner }.keys.toList()
        }
        cancelVideos(stale)
        NetworkDiagnostics.record(Kind.VIDEO, Phase.STOP)
    }

    // Only previous sessions must drain. Segments from the same session need no permit.
    private fun attach(call: Call, owner: Any) {
        val started = System.nanoTime()
        while (true) {
            synchronized(playbackLock) {
                if (owner !== current || call.isCanceled()) throw ProviderStop(0)
                if (videoCalls.values.none { it !== owner }) {
                    videoCalls[call] = owner
                    return
                }
            }
            if (System.nanoTime() - started > 5_000_000_000L) throw ProviderStop(0)
            waitFor(20)
        }
    }

    internal fun retryMillis(value: String?, now: Long): Long {
        val text = value?.trim().orEmpty()
        if (text.isNotEmpty() && text.all { it in '0'..'9' }) {
            return TimeUnit.SECONDS.toMillis(text.toLongOrNull() ?: Long.MAX_VALUE)
        }
        return runCatching {
            (ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME)
                .toInstant().toEpochMilli() - now).coerceAtLeast(0)
        }.getOrDefault(60_000L)
    }

    private fun waitFor(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw ProviderStop(0)
        }
    }

    private class Gate(val host: String) {
        val permit = Semaphore(1, true)
        @Volatile var image: Call? = null
        @Volatile private var previous: Long? = null

        // Images never reserve the next slot while the host is pacing metadata.
        fun acquireImage(call: Call) {
            while (true) {
                checkOpen()
                if (call.isCanceled()) throw ProviderStop(0)
                if (permit.tryAcquire(0, TimeUnit.MILLISECONDS)) {
                    val last = previous
                    if (last == null || System.nanoTime() - last >= 1_000_000_000L) return
                    permit.release()
                }
                waitFor(50)
            }
        }

        fun headersSent() { previous = System.nanoTime() }
        @Volatile private var until = loadDeadline(host)

        fun remaining() = (until - System.currentTimeMillis()).coerceAtLeast(0)
        fun checkOpen() {
            if (remaining() > 0) throw ProviderStop(429)
        }

        @Synchronized fun restrict(value: String?) {
            val now = System.currentTimeMillis()
            val duration = retryMillis(value, now).coerceAtMost(Long.MAX_VALUE - now)
            until = maxOf(until, now + duration)
            saveDeadline(host, until)
        }

        // Called with permit held, on an OkHttp thread, for every physical request,
        // including redirects. Cancellation during queueing must not send a request.
        fun pace(call: Call) {
            while (true) {
                checkOpen()
                if (call.isCanceled()) throw ProviderStop(0)
                val now = System.nanoTime()
                val left = previous?.let { 1_000_000_000L - (now - it) } ?: 0L
                if (left <= 0) {
                    previous = now
                    return
                }
                waitFor((left / 1_000_000 + 1).coerceAtMost(50))
            }
        }
    }

    private class Transfer(val gate: Gate, val kind: Kind, val owner: Any?) : EventListener() {
        val id = NetworkDiagnostics.nextCall()
        var permit = false
        var started = false
        private val queued = System.nanoTime()
        @Volatile var response: okhttp3.Response? = null
        @Volatile private var stopRequested: Long? = null
        private var sent: Long? = null
        private var queueNs = 0L

        fun acquired() {
            queueNs = System.nanoTime() - queued
        }
        private var status = 0

        @Synchronized fun requestStop() {
            if (stopRequested != null) return
            stopRequested = System.nanoTime()
            NetworkDiagnostics.record(kind, Phase.STOP_REQUEST, id)
        }

        private fun since(time: Long?) = time?.let { (System.nanoTime() - it) / 1_000_000 } ?: -1L

        fun headers(code: Int) {
            status = code
            val remaining = gate.remaining()
            NetworkDiagnostics.record(kind, Phase.HEADERS, id, code,
                responseMs = since(sent), cooldownMs = remaining)
        }

        override fun callStart(call: Call) {
            transfers[call] = this
            NetworkDiagnostics.record(kind, Phase.QUEUED, id)
        }

        fun start(pacingStarted: Long) {
            val now = System.nanoTime()
            sent = now
            // Exclude DNS/TCP/TLS between admission and the network interceptor.
            NetworkDiagnostics.record(kind, Phase.START, id,
                waitMs = (queueNs + now - pacingStarted) / 1_000_000, delta = if (started) 0 else 1)
            queueNs = 0
            started = true
        }

        override fun requestHeadersEnd(call: Call, request: okhttp3.Request) {
            if (permit) gate.headersSent()
        }

        override fun callEnd(call: Call) = finish(call, Phase.END)
        override fun callFailed(call: Call, ioe: IOException) = finish(call, when {
            call.isCanceled() && ioe is java.io.InterruptedIOException && stopRequested == null -> Phase.TIMEOUT
            call.isCanceled() -> Phase.CANCEL
            ioe is ProviderStop -> Phase.BLOCKED
            ioe is SocketTimeoutException -> Phase.TIMEOUT
            ioe is java.net.UnknownHostException -> Phase.DNS
            ioe is javax.net.ssl.SSLException -> Phase.TLS
            ioe is java.net.ConnectException -> Phase.CONNECT
            ioe is SocketException && ioe.message?.contains("reset", true) == true -> Phase.RESET
            else -> Phase.FAILURE
        })

        private fun finish(call: Call, phase: Phase) {
            if (!transfers.remove(call, this)) return
            response = null
            NetworkDiagnostics.record(kind, phase, id, status, delta = if (started) -1 else 0,
                responseMs = since(sent), closeMs = since(stopRequested), cooldownMs = gate.remaining())
            if (kind == Kind.VIDEO) synchronized(playbackLock) { videoCalls.remove(call) }
            // callEnd includes the last response byte / close, also for @Streaming XMLTV.
            if (permit) {
                if (kind == Kind.IMAGE) gate.image = null
                gate.permit.release()
            }
        }
    }

    private fun classify(url: HttpUrl) = when (url.queryParameter("action")) {
        "get_simple_data_table" -> Kind.EPG
        "get_series_info", "get_vod_info" -> Kind.DETAILS
        else -> if (url.pathSegments.last() == "xmltv.php") Kind.XMLTV else Kind.CATALOG
    }

    fun configure(
        builder: OkHttpClient.Builder, origin: HttpUrl, agent: String, kind: Kind,
        owner: Any? = null
    ): OkHttpClient.Builder {
        val provider = gate(origin.host)
        return builder.retryOnConnectionFailure(false)
            .eventListenerFactory { call ->
                val url = call.request().url
                if (owner == null && url.host != origin.host) EventListener.NONE
                else Transfer(provider, if (kind == Kind.CATALOG) classify(url) else kind, owner)
            }
            .addInterceptor { chain ->
                val call = chain.call()
                val transfer = transfers[call] ?: return@addInterceptor chain.proceed(chain.request())
                provider.checkOpen()
                if (owner != null) {
                    attach(call, owner)
                } else {
                    try {
                        if (kind == Kind.IMAGE) {
                            provider.acquireImage(call)
                            provider.image = call
                        } else {
                            while (!provider.permit.tryAcquire(100, TimeUnit.MILLISECONDS)) {
                                if (call.isCanceled()) throw ProviderStop(0)
                                provider.checkOpen()
                                // A slow image must not hold metadata behind its response body.
                                provider.image?.cancel()
                            }
                        }
                        transfer.permit = true
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw ProviderStop(0)
                    }
                }
                provider.checkOpen()
                transfer.acquired()
                val result = chain.proceed(chain.request())
                if (owner != null) {
                    transfer.response = result
                    if (call.isCanceled() || synchronized(playbackLock) { current !== owner }) {
                        result.close()
                        throw ProviderStop(0)
                    }
                }
                result
            }
            .addNetworkInterceptor { chain ->
                val url = chain.request().url
                val transfer = transfers[chain.call()]
                val sameOrigin = url.scheme == origin.scheme && url.host == origin.host && url.port == origin.port
                val request = chain.request().newBuilder()
                    .header("User-Agent", if (sameOrigin && transfer != null) agent else ProviderAgent.default)
                    .build()
                if (transfer == null) return@addNetworkInterceptor chain.proceed(request)
                val pacingStarted = System.nanoTime()
                if (owner == null) provider.pace(chain.call())
                else {
                    provider.checkOpen()
                    if (synchronized(playbackLock) { current !== owner }) throw ProviderStop(0)
                }
                transfer.start(pacingStarted)
                val response = chain.proceed(request)
                val code = response.code
                val retry = response.header("Retry-After")
                if (code == 429 || code == 503) provider.restrict(retry)
                transfer.headers(code)
                if (code == 401 || code == 403 || code == 429 || code in 500..599) {
                    response.close()
                    throw ProviderStop(code)
                }
                response
            }
    }
}
