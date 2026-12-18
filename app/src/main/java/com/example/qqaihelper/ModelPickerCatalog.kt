package com.example.qqaihelper

import com.example.qqaihelper.ai.DiscoveredModel
import java.util.Locale

/** Filters the complete discovered catalog; the UI presents the result in one scrollable list. */
internal fun filterModelCatalog(
    models: List<DiscoveredModel>,
    query: String,
): List<DiscoveredModel> {
    val normalized = query.trim().lowercase(Locale.ROOT)
    if (normalized.isEmpty()) return models
    return models.filter {
        it.id.lowercase(Locale.ROOT).contains(normalized) ||
            it.provider.lowercase(Locale.ROOT).contains(normalized)
    }
}
