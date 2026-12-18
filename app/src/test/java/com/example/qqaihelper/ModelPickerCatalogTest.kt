package com.example.qqaihelper

import com.example.qqaihelper.ai.DiscoveredModel
import org.junit.Assert.assertEquals
import org.junit.Test

class ModelPickerCatalogTest {
    private val models = (1..11).map { index ->
        DiscoveredModel(id = "model-$index", provider = if (index <= 6) "provider-a" else "provider-b")
    }

    @Test fun unfilteredCatalogRetainsEveryDiscoveredModelInOrder() {
        assertEquals(models, filterModelCatalog(models, ""))
        assertEquals(models, filterModelCatalog(models, "   "))
    }

    @Test fun searchMatchesModelIdsAcrossTheWholeCatalog() {
        assertEquals(listOf(models.last()), filterModelCatalog(models, "MODEL-11"))
    }

    @Test fun searchMatchesProviderAcrossTheWholeCatalog() {
        assertEquals(models.drop(6), filterModelCatalog(models, "PROVIDER-B"))
    }

    @Test fun unmatchedSearchReturnsAnEmptyCatalog() {
        assertEquals(emptyList<DiscoveredModel>(), filterModelCatalog(models, "missing"))
    }
}
