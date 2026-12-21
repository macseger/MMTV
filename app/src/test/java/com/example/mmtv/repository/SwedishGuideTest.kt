package com.example.mmtv.repository

import com.example.mmtv.api.SwedishXmlTv
import com.example.mmtv.model.EpgListing
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.InetAddress

class SwedishGuideTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun onlySameHttpsOriginAtEveryHop() {
        val first = SwedishXmlTv.redirect(SwedishXmlTv.source, "/files/token/guide.xml", 0)
        val second = SwedishXmlTv.redirect(first, "../other.xml", 1)
        assertEquals("https://iptv-epg.org/files/other.xml", second.toString())
        for (target in listOf("http://iptv-epg.org/g", "//iptv-epg.org.example.net/g",
            "//other.iptv-epg.org/g", "https://u:p@iptv-epg.org/g", "//iptv-epg.org:444/g", null)) {
            assertThrows(IOException::class.java) { SwedishXmlTv.redirect(second, target, 2) }
        }
        assertThrows(IOException::class.java) { SwedishXmlTv.redirect(first, "/again", 3) }
    }

    @Test fun ipv4FirstButKeepIpv6() {
        val v6 = InetAddress.getByAddress(ByteArray(16))
        val v4 = InetAddress.getByAddress(ByteArray(4))
        assertEquals(listOf(v4, v6), SwedishXmlTv.ordered(listOf(v6, v4)))
        assertEquals(listOf(v6), SwedishXmlTv.ordered(listOf(v6)))
    }

    @Test fun reuseAcrossConcurrentRequestsAndRetainLastGoodOnFailure() = runBlocking {
        val file = File(folder.root, "account-a")
        val cache = SwedishArchive(file)
        var calls = 0
        val now = System.currentTimeMillis()
        List(12) {
            async { cache.refresh { calls++; delay(5); it.writeText("first") } }
        }.awaitAll()
        assertEquals(1, calls)
        val saved = file.lastModified()
        assertTrue(cache.fresh(saved + 86_399_999))
        assertFalse(cache.fresh(saved + 86_400_000))
        assertFalse(SwedishArchive(File(folder.root, "account-b")).fresh(saved))
        assertTrue(file.setLastModified(now - 86_400_001))
        try {
            cache.refresh { it.writeText("partial"); throw IOException() }
            fail("expected failure")
        } catch (_: IOException) {}
        assertEquals("first", file.readText())
        var clock = System.currentTimeMillis()
        val reopened = SwedishArchive(file) { clock }
        assertFalse(reopened.refresh { fail("unexpected retry") })
        clock += 901_000
        assertTrue(reopened.refresh { it.writeText("next") })
        assertEquals("next", file.readText())
    }

    @Test fun matchExactIdAndSwedishNamesButNotOtherCountries() {
        val index = SwedishChannels(listOf("SVT1.se" to "SE - SVT1", "TV4Fotboll.se" to "SE - TV4 Fotboll"))
        assertEquals(0, index.match("svt1.SE", "Unknown"))
        assertEquals(0, index.match("stream:42", "SWE | SVT 1 FHD"))
        assertEquals(1, index.match(null, "SE: TV4 Fotboll HD (T2)"))
        assertNull(index.match(null, "NO: TV4 Fotboll HD"))
        assertNull(index.match(null, "TV4"))
    }

    private fun row(start: Long, end: Long, name: String = "extern") =
        EpgListing(null, "source", name, null, null, null, start, end)

    @Test fun futureProviderRowDoesNotBlockCurrentGap() {
        val future = row(120, 200, "leverantör")
        val added = row(80, 110)
        val result = supplementGuide("stream:3", listOf(future),
            listOf(added, added, row(110, 150), row(120, 200), row(200, 220)), 100, 300)
        assertEquals(listOf(80L, 120L, 200L), result.map { it.startTimestamp })
        assertSame(future, result[1])
        assertEquals("stream:3", result.first().epgId)
    }

    @Test fun keepProviderAtOverlapAndNeverReplaceCurrentProvider() {
        val provider = listOf(row(120, 200, "leverantör"))
        val extra = listOf(row(80, 150))
        val merged = supplementGuide("key", provider, extra, 100, 300)
        assertEquals(120L, merged.first().stopTimestamp)
        assertSame(provider.first(), merged.last())
        assertSame(provider, supplementGuide("key", provider, extra, 120, 300))
        assertEquals(merged, supplementGuide("key", merged, extra, 100, 300))
    }
}
