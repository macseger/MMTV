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

// Strip only leading catalog labels that match information shown elsewhere.
internal fun mobileEpisodeTitle(
    title: String?, series: String?, releaseYear: String?, season: Int?, episode: Int
): String {
    val yearSuffix = Regex("""\s*[\[(]((?:19|20)\d{2})[\])]$""")
    val seriesName = series.orEmpty().trim()
    val year = yearSuffix.find(seriesName)?.groupValues?.get(1)
        ?: releaseYear?.takeIf { it.matches(Regex("""(?:19|20)\d{2}""")) }
    val name = seriesName.replace(yearSuffix, "").trim()
    val delimiter = Regex("""^[\s·|:–—-]+""")
    var text = title.orEmpty().trim()
    val prefix = if (name.isBlank()) null else
        Regex("""(?i)^${Regex.escape(name)}(?=$|[\s·|:–—(\[-])""")
    val number = Regex("""(?i)^(?:avsnitt\s*|episode\s*|ep\.?\s*|e\s*|#)0*$episode(?![\p{L}\d])""")
    val bare = Regex("""^0*$episode(?:[.)]|\s*[-:·|–—])(?=\s|$)""")
    val code = season?.let {
        Regex("""(?i)^(?:s(?:äsong|eason)?\s*0*$it[\s.-]*(?:e(?:pisode)?|avsnitt)\s*|0*${it}x)0*$episode(?![\p{L}\d])""")
    }
    val date = year?.let { Regex("""^[\[(]?$it[\])]?(?=$|[\s·|:–—-])""") }
    while (text.isNotEmpty()) {
        val seriesLabel = prefix?.find(text)?.takeIf {
            val suffix = text.drop(it.value.length).trimStart()
            suffix.isEmpty() || suffix.first() in "·|:–—-" || date?.containsMatchIn(suffix) == true ||
                code?.containsMatchIn(suffix) == true || number.containsMatchIn(suffix) || bare.containsMatchIn(suffix)
        }
        val token = seriesLabel ?: code?.find(text) ?: number.find(text)
            ?: bare.find(text) ?: date?.find(text) ?: break
        text = text.drop(token.value.length).replaceFirst(delimiter, "")
    }
    return text
}
