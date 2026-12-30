package com.example.mmtv.ui

import com.example.mmtv.model.*
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class MobilePpvCatalogTest {
    private val now = ZonedDateTime.parse("2026-12-31T12:00+01:00")
    private val today = now.toLocalDate()
    private fun channel(id: Int, title: String, provider: String = "a") =
        MediaSource(id, title, null, type = MediaType.LIVE, categoryId = provider)

    @Test fun sortsAcrossNewYearAndPreservesUnknownTitles() {
        val events = listOf("[TV] (1/1) 09:00 Final", "Telia 31/12 19:30 Match",
            "Telia 31/02 10:00 Okänd", "Telia 31/12 14:00 Start").mapIndexed { i, title ->
            ppvEvent(channel(i, title), "Sweden - Sport", now, emptyList())
        }.sortedWith(ppvOrder)
        assertEquals(listOf("Start", "Match", "Final", "Telia 31/02 10:00 Okänd"), events.map { it.name })
        assertEquals(today.plusDays(1), events[2].date)
        assertEquals("Sport", events[2].provider)
        assertNull(events.last().date)
    }

    @Test fun reserveNeedsRealGuideEntry() {
        val media = channel(1, "SE | Viaplay Event 12 HD")
        val start = now.toEpochSecond()
        val entry = EpgListing(null, null, "TBA", null, null, null, start, start + 3600)
        assertTrue(ppvEvent(media, "Sport", now, listOf(entry)).reserve)
        val event = ppvEvent(media, "Sport", now, listOf(entry.copy(title = "Semifinal")))
        assertFalse(event.reserve)
        assertEquals(today, event.date)
        assertEquals("Semifinal", event.name)
    }

    @Test fun filtersByStoredIdAndDateAndDeduplicates() {
        val match = PpvEvent(channel(1, "Match"), "Sport", "Match", today)
        val reserve = PpvEvent(channel(2, "MAX Event 4"), "Sport", "MAX Event 4", reserve = true)
        val other = match.copy(media = channel(3, "Match", "b"))
        val events = listOf(match, match, reserve, other)
        assertEquals(listOf(match, other), events.mobileEvents(null, null, false))
        assertEquals(listOf(match, reserve), events.mobileEvents("a", null, true))
        assertEquals(listOf(match), events.mobileEvents("a", today, true))
        assertTrue(events.mobileEvents(null, today.plusDays(1), true).isEmpty())
    }
}
