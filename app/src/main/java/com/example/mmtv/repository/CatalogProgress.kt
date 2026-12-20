package com.example.mmtv.repository

import com.example.mmtv.api.NetworkDiagnostics
import com.example.mmtv.api.NetworkDiagnostics.Phase
import com.example.mmtv.model.MediaType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

// One instance per account database, shared by foreground and periodic imports.
class CatalogProgress {
    data class Section(val phase: Phase, val done: Int, val total: Int, val status: Int = 0) {
        val unfinished get() = phase != Phase.COMPLETE
        fun label(seconds: Long): String {
            val count = "$done/$total"
            return when {
                total == 0 -> "Inget valt"
                phase == Phase.COMPLETE -> "Klar · $count"
                status == 401 || status == 403 -> "Åtkomst nekad · $count"
                seconds > 0 -> "Serverbegränsning · vänta $seconds s · $count"
                phase == Phase.PAUSED -> "Pausad under uppspelning · $count"
                phase == Phase.QUEUED -> "Väntar · $count"
                phase == Phase.PROGRESS -> "Synkar · $count"
                phase == Phase.INVALID -> "Ofullständig · ogiltiga uppgifter · $count"
                phase == Phase.TRANSPORT -> "Ofullständig · nätverksfel · $count"
                phase == Phase.STORAGE -> "Ofullständig · lagringsfel · $count"
                status >= 500 -> "Ofullständig · serverfel $status · $count"
                else -> "Ofullständig · $count"
            }
        }
    }

    private val current = MutableStateFlow<Map<MediaType, Section>>(emptyMap())
    val state = current.asStateFlow()

    fun report(type: MediaType, section: Section, rows: Int = -1, cooldown: Long = 0) {
        current.update { it + (type to section) }
        NetworkDiagnostics.record(NetworkDiagnostics.Kind.SYNC, section.phase,
            status = section.status, media = type, done = section.done, total = section.total,
            rows = rows, cooldownMs = cooldown)
    }

    fun interrupt(types: List<MediaType>, phase: Phase, status: Int = 0, cooldown: Long = 0) {
        for (type in types) {
            val section = state.value[type] ?: continue
            if (section.phase == Phase.PROGRESS || section.phase == Phase.QUEUED) {
                report(type, section.copy(phase = phase, status = status), cooldown = cooldown)
            }
        }
    }
}
