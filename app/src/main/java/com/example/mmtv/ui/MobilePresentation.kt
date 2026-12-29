package com.example.mmtv.ui

import com.example.mmtv.model.EpgListing
import kotlin.math.roundToLong

// The full guide has local row IDs, whereas the archive carries provider IDs.
internal fun broadcastKey(item: EpgListing): String =
    "${item.startTimestamp}_${item.stopTimestamp}_${item.title.orEmpty().trim().lowercase()}"

internal fun mobileListings(guide: List<EpgListing>, archive: List<EpgListing>) =
    (guide + archive).distinctBy(::broadcastKey)

internal fun timelinePosition(x: Float, width: Int, inset: Float, duration: Long): Long {
    val ratio = ((x - inset) / (width - 2 * inset).coerceAtLeast(1f)).coerceIn(0f, 1f)
    return (ratio.toDouble() * duration).roundToLong()
}
