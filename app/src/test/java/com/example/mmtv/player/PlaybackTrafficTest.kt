package com.example.mmtv.player

import org.junit.Assert.*
import org.junit.Test

class PlaybackTrafficTest {
    private var now = 0L
    private val traffic = PlaybackTraffic { now }

    @Test fun rollingWindowTotalsAllTracksAndDropsOldSpike() {
        traffic.startedTransfer()
        now = 100
        traffic.transferred(2_000_000)
        traffic.transferred(1_000_000)
        now = 1_000
        assertEquals(24_000_000L, traffic.sample()?.bitsPerSecond)
        repeat(2) {
            now += 500
            traffic.transferred(750_000)
            now += 500
        }
        assertEquals(12_000_000L, traffic.sample()?.bitsPerSecond)
        now = 3_500
        traffic.transferred(750_000)
        now = 4_000
        assertEquals(6_000_000L, traffic.sample()?.bitsPerSecond)
    }

    @Test fun bufferingRetainsLastValueAndStopIgnoresLateCallbacks() {
        assertNull(traffic.sample())
        traffic.startedTransfer()
        now = 100
        traffic.transferred(500_000)
        assertNull(traffic.sample())
        now = 1_000
        assertEquals(PlaybackTraffic.Sample(4_000_000, false), traffic.sample())
        now = 6_000
        assertEquals(PlaybackTraffic.Sample(4_000_000, true), traffic.sample())
        traffic.stop()
        traffic.transferred(1_000_000)
        assertNull(traffic.sample())
        assertNull(PlaybackTraffic { now }.sample())
    }

    @Test fun introRunsEightSecondsFromPlayingAndPermanentModeContinues() {
        for (tick in 0L..7L) assertEquals(1_000L, PlaybackTraffic.nextUpdateMs(tick * 1_000, false))
        assertEquals(1L, PlaybackTraffic.nextUpdateMs(7_999, false))
        assertEquals(0L, PlaybackTraffic.nextUpdateMs(8_000, false))
        assertEquals(0L, PlaybackTraffic.nextUpdateMs(9_000, false))
        assertEquals(900L, PlaybackTraffic.nextUpdateMs(8_100, true))
    }
}
