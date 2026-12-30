package com.example.mmtv.repository

import com.example.mmtv.model.*
import java.time.*

internal fun EpgResponse.usableArchive() = listings.orEmpty().any {
    val start = it.startTimestamp ?: 0
    start > 0 && (it.stopTimestamp ?: 0) > start
}

internal data class ArchiveProgram(
    val channel: MediaSource,
    val listing: EpgListing,
    val start: ZonedDateTime,
    val stop: ZonedDateTime
) {
    val key = "${channel.id}:${listing.startTimestamp}"
}

internal fun availableInArchive(channel: MediaSource, row: EpgListing, now: Long): Boolean {
    if (channel.type != MediaType.LIVE || channel.tvArchive != true || row.hasArchive == false) return false
    val start = row.startTimestamp ?: return false
    val stop = row.stopTimestamp ?: return false
    if (start <= 0 || stop <= start || stop > now) return false
    val days = channel.tvArchiveDuration ?: return row.hasArchive == true
    return days > 0 && start >= now - days * 86_400L
}

internal fun archivePrograms(
    channels: List<MediaSource>, cache: Map<Int, List<EpgListing>>, now: ZonedDateTime
): List<ArchiveProgram> = channels.asSequence().flatMap { channel ->
    cache[channel.id].orEmpty().asSequence()
        .filter { availableInArchive(channel, it, now.toEpochSecond()) }
        .map { row ->
            ArchiveProgram(channel, row, Instant.ofEpochSecond(row.startTimestamp!!).atZone(now.zone),
                Instant.ofEpochSecond(row.stopTimestamp!!).atZone(now.zone))
        }
}.distinctBy { it.key }.sortedByDescending { it.listing.startTimestamp }.toList()

internal fun archiveTarget(rows: List<ArchiveProgram>, key: String, previousIndex: Int) =
    rows.firstOrNull { it.key == key } ?: rows.getOrNull(previousIndex.coerceAtMost(rows.lastIndex))
