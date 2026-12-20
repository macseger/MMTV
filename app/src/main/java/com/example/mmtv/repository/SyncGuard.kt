package com.example.mmtv.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// Cleanup covers cancellation before lock acquisition and before the first network call.
internal suspend fun guardedSync(
    lock: Mutex,
    current: () -> Boolean,
    finish: () -> Unit,
    work: suspend () -> Unit
) {
    try {
        lock.withLock {
            currentCoroutineContext().ensureActive()
            if (!current()) throw CancellationException("Inactive session")
            work()
        }
    } finally {
        finish()
    }
}

// Playback cancels only the registered child. Ordinary cancellation (including
// logout or clearing the ViewModel) must still terminate the whole operation.
internal suspend fun <T> resumableSync(
    current: () -> Boolean,
    playing: () -> Boolean,
    cooldown: () -> Long,
    register: suspend () -> Unit,
    work: suspend (resuming: Boolean) -> T
): T {
    var resuming = false
    while (true) {
        currentCoroutineContext().ensureActive()
        if (!current()) throw CancellationException("Inactive session")
        try {
            return kotlinx.coroutines.coroutineScope {
                // Remain cancellable by logout and server migration even during cooldown.
                register()
                while (playing() || (resuming && cooldown() > 0)) {
                    kotlinx.coroutines.delay(250)
                    if (!current()) throw CancellationException("Inactive session")
                }
                currentCoroutineContext().ensureActive()
                work(resuming)
            }
        } catch (_: com.example.mmtv.api.SessionManager.PlaybackPriority) {
            resuming = true
        }
    }
}
