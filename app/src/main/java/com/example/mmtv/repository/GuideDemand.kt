package com.example.mmtv.repository

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class GuideDemand(private val clock: () -> Long = System::currentTimeMillis) {
    private val rows = Mutex()
    private val locks = Array(64) { Mutex() }
    private val retryAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    suspend fun request(key: String, current: Boolean, load: suspend () -> Boolean) {
        suspend fun once() = locks[key.hashCode() and locks.lastIndex].withLock {
            if ((retryAt[key] ?: 0L) > clock()) return@withLock
            val success = load()
            retryAt[key] = clock() + if (success) RefreshPolicy.GUIDE else 5 * 60_000L
        }
        if (current) once() else rows.withLock { once() }
    }
}
