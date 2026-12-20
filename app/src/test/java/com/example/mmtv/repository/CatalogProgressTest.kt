package com.example.mmtv.repository

import com.example.mmtv.api.NetworkDiagnostics
import com.example.mmtv.api.NetworkDiagnostics.Phase
import com.example.mmtv.model.MediaType
import com.example.mmtv.repository.CatalogProgress.Section
import org.junit.Assert.*
import org.junit.Test

class CatalogProgressTest {
    @Test fun interruptionKeepsCompletedSectionsAndReportsRemainingWork() {
        val progress = CatalogProgress()
        val types = MediaType.entries.toList()
        progress.report(MediaType.LIVE, Section(Phase.COMPLETE, 3, 3))
        progress.report(MediaType.MOVIE, Section(Phase.PROGRESS, 1, 4))
        progress.report(MediaType.SERIES, Section(Phase.QUEUED, 0, 5))
        progress.interrupt(types, Phase.PAUSED)
        val state = progress.state.value
        assertEquals(listOf(MediaType.MOVIE, MediaType.SERIES), types.filter { state.getValue(it).unfinished })
        assertEquals(Phase.COMPLETE, state.getValue(MediaType.LIVE).phase)
        assertTrue(state.getValue(MediaType.MOVIE).label(0).contains("Pausad"))
        assertTrue(state.getValue(MediaType.MOVIE).label(0).contains("1/4"))
        assertTrue(state.getValue(MediaType.SERIES).label(23).contains("23 s"))
        assertTrue(Section(Phase.BLOCKED, 2, 4, 403).label(0).contains("nekad"))
    }

    @Test fun localCaptureIsOptInBoundedAndHasOnlyTypedFields() {
        var active = false
        val samples = mutableListOf<NetworkDiagnostics.Sample>()
        NetworkDiagnostics.configureLocalCapture({ active }) { samples.add(it) }
        val progress = CatalogProgress()
        try {
            progress.report(MediaType.LIVE, Section(Phase.QUEUED, 0, 1))
            assertTrue(samples.isEmpty())
            active = true
            repeat(2001) { progress.report(MediaType.SERIES, Section(Phase.PROGRESS, 3, 4), 15) }
            assertEquals(2000, samples.size)
            assertEquals(2000, NetworkDiagnostics.snapshot().size)
            assertEquals(15, samples.last().rows)
            assertEquals(MediaType.SERIES, samples.last().media)
            assertTrue(samples.last().javaClass.declaredFields.none { it.type == String::class.java })
            active = false
            progress.report(MediaType.SERIES, Section(Phase.COMPLETE, 4, 4))
            assertTrue(NetworkDiagnostics.snapshot().isEmpty())
        } finally { NetworkDiagnostics.enable(false) }
    }
}
