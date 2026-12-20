package com.example.mmtv.ui

import com.example.mmtv.api.ProviderStop
import com.example.mmtv.model.GroupedMedia
import com.example.mmtv.model.MediaType
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

// Publish one complete snapshot. A failed section must never be treated as a deselection.
internal suspend fun loadCategoryCatalog(
    timeoutMillis: Long = 45_000,
    fetch: suspend (MediaType) -> List<GroupedMedia>
): Map<MediaType, List<GroupedMedia>> = withTimeout(timeoutMillis) {
    MediaType.entries.associateWith { type -> fetch(type) }
}

internal fun catalogError(error: Exception): String {
    val code = ProviderStop.from(error)?.status ?: (error as? retrofit2.HttpException)?.code()
    return when {
        code == 401 || code == 403 -> "Leverantören nekade åtkomst. Kontrollera kontot."
        code == 429 || code == 503 -> "Leverantören begränsar anropen. Försök igen senare."
        code != null && code >= 500 -> "Serverfel ($code). Försök igen senare."
        error is TimeoutCancellationException || error is java.io.InterruptedIOException ->
            "Servern svarade inte i tid. Försök igen senare."
        error is com.example.mmtv.repository.CatalogMetadataError -> "Vissa kataloguppgifter var ogiltiga. Sparat innehåll finns kvar."
        error is java.io.IOException -> "Nätverksfel. Kontrollera anslutningen och försök igen."
        else -> "Katalogen kunde inte uppdateras. Försök igen senare."
    }
}
