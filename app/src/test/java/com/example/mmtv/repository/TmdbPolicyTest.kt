package com.example.mmtv.repository

import com.example.mmtv.api.TmdbNetwork
import okhttp3.Dns
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress

class TmdbPolicyTest {
    @Test fun onlyTmdbPrefersIpv4AndKeepsFallbackOrder() {
        val v6 = InetAddress.getByName("::1")
        val v4 = InetAddress.getByName("127.0.0.1")
        val other = InetAddress.getByName("127.0.0.2")
        val original = listOf(v6, v4, other)
        val dns = TmdbNetwork.dns(object : Dns {
            override fun lookup(hostname: String) = original
        })
        for (host in listOf("api.themoviedb.org", "image.tmdb.org")) {
            assertEquals(listOf(v4, other, v6), dns.lookup(host))
        }
        assertEquals(original, dns.lookup("example.org"))
    }

    @Test fun emptyOrDisconnectedCacheExpiresAfterFifteenMinutes() {
        val repo = TmdbMetadataRepository(null)
        for ((saved, valid) in listOf(0 to 0, 3 to 0, 3 to 2)) {
            assertTrue(repo.isDiscoveryFresh(0L, saved, valid, 899_999L))
            assertFalse(repo.isDiscoveryFresh(0L, saved, valid, 900_000L))
        }
        assertTrue(repo.isDiscoveryFresh(0L, 3, 3, 86_399_999L))
        assertFalse(repo.isDiscoveryFresh(0L, 3, 3, 86_400_000L))
        assertFalse(repo.isDiscoveryFresh(null, 0, 0, 0L))
        assertFalse(repo.isDiscoveryFresh(2L, 1, 1, 1L))
    }
}
