package com.example.mmtv.api

import com.example.mmtv.model.MediaType
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit

/** Local, opt-in and memory only. No free-text fields, identifiers, headers or URLs. */
object NetworkDiagnostics {
    enum class Kind { LOGIN, CATALOG, EPG, XMLTV, DETAILS, VIDEO, IMAGE, SYNC }
    enum class Phase { QUEUED, START, HEADERS, END, CANCEL, TIMEOUT, RESET, FAILURE, BLOCKED,
        CACHE_HIT, CACHE_MISS, SWITCH, FIRST_FRAME, STOP, RETRY, STOP_REQUEST, DNS, TLS, CONNECT,
        PROGRESS, INVALID, TRANSPORT, STORAGE, PAUSED, COMPLETE, INCOMPLETE }

    data class Sample(
        val elapsedMs: Long, val call: Long, val kind: Kind, val phase: Phase,
        val status: Int, val activeMetadata: Int, val activeVideo: Int, val waitMs: Long,
        val responseMs: Long, val closeMs: Long, val cooldownMs: Long,
        val media: MediaType?, val done: Int, val total: Int, val rows: Int, val invalid: Int
    )

    private val samples = ArrayDeque<Sample>()
    private var epoch = 0L
    private var serial = 0L
    private var emitted = 0
    private var enabled = false
    private var localSink: ((Sample) -> Unit)? = null
    private var switch: (() -> Boolean)? = null
    private var output: ((Sample) -> Unit)? = null

    // Read the local tag at event time so ADB can opt in/out without restarting playback.
    @Synchronized internal fun configureLocalCapture(active: () -> Boolean, sink: (Sample) -> Unit) {
        switch = active
        output = sink
    }

    private var metadata = 0
    private var video = 0

    @Synchronized fun enable(value: Boolean, sink: ((Sample) -> Unit)? = null) {
        switch = null
        output = null
        reset(value, sink)
    }

    private fun reset(value: Boolean, sink: ((Sample) -> Unit)?) {
        localSink = if (value) sink else null
        enabled = value
        samples.clear()
        emitted = 0
        epoch = System.nanoTime()
    }

    @Synchronized fun snapshot(): List<Sample> {
        prune()
        return samples.toList()
    }

    private fun elapsed() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - epoch)
    private fun prune() {
        while (samples.isNotEmpty() && elapsed() - samples.first.elapsedMs > 900_000) samples.removeFirst()
    }

    @Synchronized internal fun nextCall() = ++serial

    @Synchronized internal fun record(
        kind: Kind, phase: Phase, call: Long = 0, status: Int = 0, waitMs: Long = 0, delta: Int = 0,
        responseMs: Long = -1, closeMs: Long = -1, cooldownMs: Long = 0,
        media: MediaType? = null, done: Int = 0, total: Int = 0, rows: Int = -1, invalid: Int = 0
    ) {
        if (kind == Kind.VIDEO) video += delta else metadata += delta
        switch?.invoke()?.let { active ->
            if (active != enabled) reset(active, output)
        }
        if (!enabled) return
        prune()
        if (samples.size == 2000) samples.removeFirst()
        val sample = Sample(elapsed(), call, kind, phase, status, metadata, video, waitMs,
            responseMs, closeMs, cooldownMs, media, done, total, rows, invalid)
        samples.addLast(sample)
        // Optional local capture is bounded even when a debugging flag is left on.
        if (sample.elapsedMs <= 900_000 && emitted < 2000) {
            localSink?.invoke(sample)
            emitted++
        }
    }
}
