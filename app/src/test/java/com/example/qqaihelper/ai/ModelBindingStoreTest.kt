package com.example.qqaihelper.ai

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.AiOptionsActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ModelBindingStoreTest {
    private val prefs = ApplicationProvider.getApplicationContext<Context>()
        .getSharedPreferences(AiOptionsActivity.PREFS_NAME, Context.MODE_PRIVATE)

    @Test fun taskFollowsPrimaryUntilExplicitSelectionThenBecomesStaleOnConfigurationChange() {
        prefs.edit().clear().putString(AiOptionsActivity.KEY_MODEL_NAME, "primary")
            .putString(AiOptionsActivity.KEY_API_URL, "https://one.example/v1")
            .putString(ModelCredentials.IDENTITY, "identity-one").commit()
        val store = ModelBindingStore(prefs)
        try {
            assertEquals(ModelBindingStore.Selection("primary", ModelBindingStore.Source.PRIMARY),
                store.selection("analysis"))
            assertTrue(store.bind("analysis", "task-model", store.fingerprint()))
            assertEquals(ModelBindingStore.Selection("task-model", ModelBindingStore.Source.EXPLICIT),
                store.selection("analysis"))
            val storedBindingFingerprint = prefs.getString("task_model.analysis.fingerprint", null)
            assertEquals(store.fingerprint(), storedBindingFingerprint)
            assertFalse(storedBindingFingerprint.orEmpty().contains("identity-one"))

            prefs.edit().putString(ModelCredentials.IDENTITY, "identity-two").commit()
            assertEquals(ModelBindingStore.Selection("primary", ModelBindingStore.Source.INVALID),
                store.selection("analysis"))
        } finally {
            prefs.edit().clear().commit()
        }
    }

    @Test fun catalogRefreshUpdatesTaskLimitsButDoesNotEnableMediaOrAcceptStaleAccounts() {
        prefs.edit().clear().putString(ModelCredentials.IDENTITY, "account").commit()
        val store = ModelBindingStore(prefs)
        try {
            val identity = store.fingerprint()
            assertTrue(store.bind("analysis", "bound", identity, ProviderCapabilities(contextTokens = 8192)))
            val updated = ProviderCapabilities(streaming = false, imageInput = true, contextTokens = 4096)
            store.refresh(identity, setOf("bound"), mapOf("bound" to updated))
            assertEquals(updated.copy(imageInput = false), store.capabilities("analysis", prefs.all))
            store.refresh("stale", setOf("bound"), mapOf("bound" to null))
            assertEquals(updated.copy(imageInput = false), store.capabilities("analysis", prefs.all))
            store.refresh(identity, emptySet())
            assertEquals(ProviderCapabilities.TEXT_ONLY, store.capabilities("analysis", prefs.all))
        } finally {
            prefs.edit().clear().commit()
        }
    }

    @Test fun staleCatalogResponseCannotInvalidateNewerConfiguration() {
        prefs.edit().clear().putString(AiOptionsActivity.KEY_MODEL_NAME, "primary")
            .putString(AiOptionsActivity.KEY_API_URL, "https://one.example/v1")
            .putString(ModelCredentials.IDENTITY, "identity-one").commit()
        val store = ModelBindingStore(prefs)
        try {
            assertTrue(store.bind("analysis", "task-model", store.fingerprint()))
            val oldIdentity = store.fingerprint()
            prefs.edit().putString(AiOptionsActivity.KEY_API_URL, "https://two.example/v1")
                .putString(ModelCredentials.IDENTITY, "identity-two").commit()
            store.refresh(oldIdentity, emptySet())
            assertEquals(ModelBindingStore.Source.INVALID, store.selection("analysis").source)
        } finally {
            prefs.edit().clear().commit()
        }
    }

    @Test fun removedOrRenamedCatalogModelsBecomeInvalidWithoutChangingOtherBindings() {
        prefs.edit().clear().putString(AiOptionsActivity.KEY_MODEL_NAME, "primary")
            .putString(AiOptionsActivity.KEY_API_URL, "https://one.example/v1")
            .putString(ModelCredentials.IDENTITY, "identity-one").commit()
        val store = ModelBindingStore(prefs)
        try {
            val identity = store.fingerprint()
            assertTrue(store.bind("analysis", "analysis-v1", identity))
            assertTrue(store.bind("document", "document-v1", identity))

            // A model rename appears as the old ID disappearing from the current catalog.
            store.refresh(identity, setOf("analysis-v2", "document-v1", "primary"))
            assertEquals(ModelBindingStore.Selection("primary", ModelBindingStore.Source.INVALID),
                store.selection("analysis"))
            assertEquals(ModelBindingStore.Selection("document-v1", ModelBindingStore.Source.EXPLICIT),
                store.selection("document"))

            // Re-selection binds only the replacement ID and leaves the main model untouched.
            assertTrue(store.bind("analysis", "analysis-v2", store.fingerprint()))
            assertEquals(ModelBindingStore.Selection("analysis-v2", ModelBindingStore.Source.EXPLICIT),
                store.selection("analysis"))
            assertEquals("primary", prefs.getString(AiOptionsActivity.KEY_MODEL_NAME, null))
        } finally {
            prefs.edit().clear().commit()
        }
    }

    @Test fun explicitBindingRemainsExplicitWhenPrimaryModelChangesButDefaultPurposesFollowNewPrimary() {
        prefs.edit().clear().putString(AiOptionsActivity.KEY_MODEL_NAME, "primary-v1")
            .putString(AiOptionsActivity.KEY_API_URL, "https://one.example/v1")
            .putString(ModelCredentials.IDENTITY, "identity-one").commit()
        val store = ModelBindingStore(prefs)
        try {
            assertTrue(store.bind("analysis", "analysis-model", store.fingerprint()))
            prefs.edit().putString(AiOptionsActivity.KEY_MODEL_NAME, "primary-v2").commit()

            assertEquals(ModelBindingStore.Selection("analysis-model", ModelBindingStore.Source.EXPLICIT),
                store.selection("analysis"))
            assertEquals(ModelBindingStore.Selection("primary-v2", ModelBindingStore.Source.PRIMARY),
                store.selection("document"))
        } finally {
            prefs.edit().clear().commit()
        }
    }
}
