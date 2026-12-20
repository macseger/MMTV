package com.example.mmtv.repository

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class SyncGuardTest {
    @Test fun incompleteCategoriesCannotReplaceTheSnapshot() {
        val row = com.example.mmtv.model.Category("7", "News")
        assertFalse(completeCategories(listOf(row), setOf("7", "8")))
        assertFalse(completeCategories(listOf(row, row.copy(categoryName = "Other")), setOf("7")))
        assertTrue(completeCategories(listOf(row), setOf("7")))
    }

    @Test fun cancelOwnerAndWaiterThenRejectStaleSession() = runBlocking {
        val lock = Mutex()
        var pending = 0
        fun start(current: Boolean) = launch(start = CoroutineStart.UNDISPATCHED) {
            pending++
            guardedSync(lock, { current }, { pending-- }) {
                if (!current) fail("Stale session entered sync")
                awaitCancellation()
            }
        }
        val owner = start(true)
        val waiter = start(true)
        waiter.cancelAndJoin()
        assertTrue(lock.isLocked)
        assertEquals(1, pending)
        owner.cancelAndJoin()
        assertFalse(lock.isLocked)
        start(false).join()
        assertEquals(0, pending)
        assertFalse(lock.isLocked)
    }

    @Test fun failureReleasesLockAndClearsStatus() = runBlocking {
        val lock = Mutex()
        var busy = true
        try {
            guardedSync(lock, { true }, { busy = false }) { throw IOException() }
            fail("Expected network error")
        } catch (_: IOException) { }
        assertFalse(busy)
        assertFalse(lock.isLocked)
    }
}
