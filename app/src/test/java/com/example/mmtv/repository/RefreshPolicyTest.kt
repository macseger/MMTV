package com.example.mmtv.repository

import com.example.mmtv.model.MediaType
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class RefreshPolicyTest {
    @Test fun onlyExpiredSelectedSectionsAreDue() {
        val time = 20 * RefreshPolicy.HOUR
        val last = time - RefreshPolicy.HOUR
        val ids = setOf("42")
        fun due(type: MediaType) = RefreshPolicy.needsImport(ids, ids, true,
            RefreshPolicy.fresh(last, RefreshPolicy.lifetime(type), time))
        assertTrue(due(MediaType.LIVE))
        assertFalse(due(MediaType.MOVIE))
        assertFalse(due(MediaType.SERIES))
        assertFalse(RefreshPolicy.fresh(time + 1, RefreshPolicy.HOUR, time))
        assertFalse(RefreshPolicy.needsImport(emptySet(), emptySet(), false, false))
        assertTrue(RefreshPolicy.needsImport(ids, ids, false, true))
        assertTrue(RefreshPolicy.needsImport(ids, setOf("43"), true, true))
    }

    @Test fun duplicateRowsAndPlayerShareOneFetchPerAccount() = runBlocking {
        var time = 1L
        val account = GuideDemand { time }
        var calls = 0
        suspend fun load(): Boolean { calls++; yield(); return true }
        coroutineScope {
            repeat(8) { launch { account.request("same", it % 2 == 0, ::load) } }
        }
        assertEquals(1, calls)
        GuideDemand { time }.request("same", false, ::load)
        assertEquals(2, calls)
        time += RefreshPolicy.GUIDE
        account.request("same", true, ::load)
        assertEquals(3, calls)
    }

    @Test fun currentBypassesWaitingRowsAndDisappearingRowIsCancelled() = runBlocking {
        val guide = GuideDemand()
        val release = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            guide.request("a", false) { release.await(); order.add("a") }
        }
        val gone = launch(start = CoroutineStart.UNDISPATCHED) {
            guide.request("b", false) { order.add("b") }
        }
        gone.cancelAndJoin()
        withTimeout(1000) { guide.request("c", true) { order.add("c") } }
        release.complete(Unit)
        first.join()
        assertEquals(listOf("c", "a"), order)
    }

    @Test fun emptyResponseHasShortBackoff() = runBlocking {
        var time = 1L
        val guide = GuideDemand { time }
        var attempts = 0
        repeat(2) { guide.request("x", false) { attempts++; false } }
        assertEquals(1, attempts)
        time += 300_000
        guide.request("x", true) { attempts++; true }
        assertEquals(2, attempts)
    }
}
