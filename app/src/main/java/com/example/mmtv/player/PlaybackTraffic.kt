package com.example.mmtv.player

/** One instance per media source, including its initial buffer and all parallel tracks. */
internal class PlaybackTraffic(private val clock: () -> Long = { System.nanoTime() / 1_000_000L }) {
    companion object {
        const val PICTURE_INTERVAL_MS = 2_000L
        private const val INTRO_MS = 8_000L

        // Align ticks with the first playing event even if a frame was delayed.
        fun nextUpdateMs(elapsed: Long, permanent: Boolean): Long =
            if (!permanent && elapsed >= INTRO_MS) 0L else 1_000L - elapsed % 1_000L

        private const val BUCKET_MS = 100L
        private const val WINDOW_MS = 3_000L
    }

    data class Sample(val bitsPerSecond: Long, val previous: Boolean)

    private val bytes = LongArray((WINDOW_MS / BUCKET_MS).toInt())
    private val stamps = LongArray(bytes.size) { Long.MIN_VALUE }
    private var first: Long? = null
    private var last: Long? = null
    private var changed = false
    @Volatile private var closed = false

    @Synchronized fun startedTransfer() {
        if (!closed && first == null) first = clock()
    }

    fun transferred(count: Int) {
        if (closed || count <= 0) return
        synchronized(this) {
            if (closed) return
            val now = clock()
            if (first == null) first = now
            val bucket = Math.floorDiv(now, BUCKET_MS)
            val index = Math.floorMod(bucket, bytes.size.toLong()).toInt()
            if (stamps[index] != bucket) {
                stamps[index] = bucket
                bytes[index] = 0
            }
            bytes[index] += count.toLong()
            changed = true
        }
    }

    @Synchronized fun sample(): Sample? {
        if (closed) return null
        if (!changed) return last?.let { Sample(it, true) }
        val now = clock()
        val elapsed = (now - (first ?: return null)).coerceAtMost(WINDOW_MS)
        if (elapsed < 250) return null
        val current = Math.floorDiv(now, BUCKET_MS)
        val total = bytes.indices.sumOf { if (stamps[it] > current - bytes.size) bytes[it] else 0L }
        changed = false
        if (total == 0L) return last?.let { Sample(it, true) }
        val rate = total * 8_000L / elapsed
        last = rate
        return Sample(rate, false)
    }

    private var pictureEnd: Long? = null
    private var pictureRate: Long? = null

    // Read completed buckets independently of sample(), which consumes the intro's
    // change flag. Start at the previous boundary to include delayed ticks exactly once.
    @Synchronized fun pictureBitsPerSecond(): Long? {
        if (closed) return null
        val start = first ?: return null
        val end = Math.floorDiv(clock(), BUCKET_MS)
        val from = maxOf(pictureEnd ?: (end - PICTURE_INTERVAL_MS / BUCKET_MS),
            end - bytes.size + 1)
        val elapsed = end * BUCKET_MS - maxOf(start, from * BUCKET_MS)
        if (elapsed < 250) return pictureRate ?: last
        val total = bytes.indices.sumOf { if (stamps[it] in from until end) bytes[it] else 0L }
        pictureEnd = end
        if (total > 0) pictureRate = total * 8_000L / elapsed
        return pictureRate ?: last
    }

    @Synchronized fun stop() {
        closed = true
        last = null
        bytes.fill(0)
    }
}
