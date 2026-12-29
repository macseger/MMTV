package com.example.mmtv.ui

import com.example.mmtv.model.GroupedMedia
import com.example.mmtv.model.MediaSource
import com.example.mmtv.model.MediaType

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

// A provider and a clock must both be present. Never split on a team separator alone.
private val ppvHeading = Regex(
    """^((?:SE(?:TV)?[ |:·-]+)?(?:${ppvName.pattern})""" +
        """(?:\s*(?:HD|FHD|UHD|4K|#?\d{1,3}\b))?[\s|:·–—-]*""" +
        """(?:(?:\d{4}-\d{2}-\d{2}|\d{1,2}[./-]\d{1,2}(?:[./-]\d{2,4})?)[\s|·–—-]+)?""" +
        """(?:kl\.?\s*)?(?:[01]?\d|2[0-3]):[0-5]\d)""" +
        """(?:\s*[|·–—-]\s*|\s*:\s+|\s+)(\p{L}.*|\d.*)$""",
    RegexOption.IGNORE_CASE
)

internal fun ppvTitleParts(title: String): Pair<String?, String> {
    val match = ppvHeading.matchEntire(title.trim()) ?: return null to title
    return match.groupValues[1] to match.groupValues[2]
}
