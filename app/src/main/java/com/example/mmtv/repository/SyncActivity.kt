package com.example.mmtv.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Observes existing jobs. A cancelled predecessor must never clear its replacement. */
class SyncActivity {
    enum class Status { ACTIVE, COMPLETE, EMPTY, ERROR, LIMITED }
    class Event(val status: Status)
    private val current = MutableStateFlow<Event?>(null)
    val state = current.asStateFlow()

    suspend fun <T> observe(block: suspend (finish: (Status) -> Unit) -> T): T {
        val active = Event(Status.ACTIVE)
        current.value = active
        var result: Event? = Event(Status.ERROR)
        try {
            return block { result = Event(it) }
        } catch (e: CancellationException) {
            result = null
            throw e
        } finally {
            current.compareAndSet(active, result)
        }
    }
}
