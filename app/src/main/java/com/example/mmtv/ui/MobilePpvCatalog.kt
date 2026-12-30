package com.example.mmtv.ui

import com.example.mmtv.model.GroupedMedia
import com.example.mmtv.model.MediaSource
import com.example.mmtv.model.MediaType
import com.example.mmtv.model.EpgListing
import java.time.*

private val ppvName = Regex(
    """(?i)(?:\bppv\b|pay[\s-]*per[\s-]*view|telia\s*play|viaplay|tv4\s*play|prime\s*video|hbo\s*max\s*sport|disney\s*(?:\+|plus)|ettan\s*play|handbollsligan|sport\s*expressen|aftonbladet\s*play|hockeyettan|svensk\s*hockey[.\s]*tv|padel[\s-]*tv|innebandy)"""
)

// Names identify relevant categories only. Membership always follows the stored category ID.
internal fun mobilePpvGroups(
    categories: List<GroupedMedia>, channels: List<MediaSource>, selected: Set<String>
): List<GroupedMedia> {
    val byId = channels.asSequence()
        .filter { it.type == MediaType.LIVE && it.categoryId in selected }
        .groupBy { it.categoryId }
    return categories.distinctBy { it.categoryId }.mapNotNull { category ->
        val id = category.categoryId ?: return@mapNotNull null
        if (id !in selected) return@mapNotNull null
        val rows = byId[id].orEmpty()
        val title = category.title?.takeIf { it.isNotBlank() } ?: rows.firstOrNull()?.categoryName
        if (title == null || !ppvName.containsMatchIn(title)) return@mapNotNull null
        category.copy(title = title, items = rows)
    }
}


internal data class PpvEvent(
    val media: MediaSource, val provider: String, val name: String,
    val date: LocalDate? = null, val time: LocalTime? = null, val reserve: Boolean = false
)

private val prefix = """(?:SE(?:TV)?[ |:·-]+)?"""
private val reserveName = Regex(
    """$prefix(Telia|Viaplay|TV4 Play|Prime Amazon|MAX|D\+)\s+Event\s+\d+""" +
        """(?:\s+(?:FHD|HD|UHD|4K))?(?:\s*\[Live During Events Only])?(?:\s*\[Multi-Audio])?""",
    RegexOption.IGNORE_CASE
)
// TV-katalogen använder även kortnamn och stavningen "Viapaly SE".
private val bracketHeading = Regex(
    """^\[([^\[\]]+)]\s+\((\d{1,2}/\d{1,2})\)\s+([01]?\d|2[0-3]):([0-5]\d)\s+(.+)$"""
)
private val placeholder = Regex(
    """(?i)(?:no (?:event|program(?:me)?|information|epg|data)(?: available)?|ingen (?:information|tablå|sändning)|sändningsuppehåll|tba|offline|event\s*\d*|[-. ]+)"""
)
private val heading = Regex(
    """^$prefix(${ppvName.pattern}|Telia)(?:\s+Event)?""" +
        """(?:\s+(?:HD|FHD|UHD|4K|#?\d{1,3}))?[\s|:·–—-]+""" +
        """(?:(\d{4}-\d{2}-\d{2}|\d{1,2}[./-]\d{1,2}(?:[./-]\d{4})?)[\s|·–—-]+)?""" +
        """(?:kl\.?\s*)?([01]?\d|2[0-3]):([0-5]\d)""" +
        """(?:\s*[|·–—-]\s*|\s*:\s+|\s+)([\p{L}\d].*)$""",
    RegexOption.IGNORE_CASE
)

private fun eventDate(raw: String, today: LocalDate): LocalDate? {
    val parts = raw.split('/', '.', '-')
    return try {
        when {
            parts.first().length == 4 -> LocalDate.parse(raw)
            parts.size == 3 -> LocalDate.of(parts[2].toInt(), parts[1].toInt(), parts[0].toInt())
            // Only infer a year in a narrow window around today, including New Year.
            else -> (-1L..31L).asSequence().map { today.plusDays(it) }
                .firstOrNull { it.dayOfMonth == parts[0].toInt() && it.monthValue == parts[1].toInt() }
        }
    } catch (_: DateTimeException) {
        null
    }
}

internal fun ppvEvent(
    media: MediaSource, category: String, now: ZonedDateTime, guide: List<EpgListing>
): PpvEvent {
    val original = media.title.orEmpty()
    val fallback = PpvEvent(media, category, original)
    val reserve = reserveName.matchEntire(original.trim())
    if (reserve != null) {
        val program = guide.asSequence().filter {
            val title = it.title.orEmpty().trim()
            title.any(Char::isLetter) && !placeholder.matches(title) && !reserveName.matches(title) &&
                !title.equals(reserve.groupValues[1], true) &&
                (it.stopTimestamp ?: Long.MAX_VALUE) > now.toEpochSecond() &&
                (it.startTimestamp ?: 0L) in 0..253402300799L
        }.minByOrNull { it.startTimestamp ?: Long.MAX_VALUE }
            ?: return fallback.copy(reserve = true)
        val start = program.startTimestamp?.takeIf { it > 0 }?.let { Instant.ofEpochSecond(it).atZone(now.zone) }
        return PpvEvent(media, reserve.groupValues[1], program.title.orEmpty(), start?.toLocalDate(), start?.toLocalTime())
    }
    val bracket = bracketHeading.matchEntire(original.trim())
    val match = bracket ?: heading.matchEntire(original.trim()) ?: return fallback
    val (provider, raw, hour, minute, name) = match.destructured
    val date = if (raw.isEmpty()) null else eventDate(raw, now.toLocalDate()) ?: return fallback
    val displayProvider = if (bracket == null) provider else category.removePrefix("Sweden - ").ifBlank { provider }
    return PpvEvent(media, displayProvider, name, date, LocalTime.of(hour.toInt(), minute.toInt()))
}

internal val ppvOrder = compareBy<PpvEvent>({ it.date ?: LocalDate.MAX }, { it.time ?: LocalTime.MAX }, { it.name })

internal fun List<PpvEvent>.mobileEvents(provider: String?, date: LocalDate?, reserves: Boolean) =
    filter { (provider == null || it.media.categoryId == provider) &&
        (reserves || !it.reserve) && (date == null || it.date == date) }
        .distinctBy { it.media.id }
