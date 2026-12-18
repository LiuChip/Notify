package com.example.qqaihelper.ai

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.AiOptionsActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ModelSettingsViewModelTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = context.getSharedPreferences(AiOptionsActivity.PREFS_NAME, Context.MODE_PRIVATE)
    private lateinit var viewModel: ModelSettingsViewModel

    @Before fun setUp() {
        prefs.edit().clear().commit()
        viewModel = ModelSettingsViewModel(ApplicationProvider.getApplicationContext<Application>())
    }

    @After fun tearDown() { prefs.edit().clear().commit() }

    @Test fun cloudSummaryRequiresAllFieldsAndNeverContainsTheCredential() {
        prefs.edit().putString(AiOptionsActivity.KEY_API_URL, "https://example.test/v1")
            .putString(AiOptionsActivity.KEY_API_KEY, "do-not-expose-this-secret")
            .putString(AiOptionsActivity.KEY_MODEL_NAME, "model-a").commit()
        val summary = viewModel.summary()
        assertEquals(ModelSettingsViewModel.Summary(local = false, configured = true), summary)
        assertFalse(summary.toString().contains("do-not-expose-this-secret"))

        prefs.edit().remove(AiOptionsActivity.KEY_MODEL_NAME).commit()
        assertEquals(ModelSettingsViewModel.Summary(local = false, configured = false), viewModel.summary())
    }

    @Test fun localSummaryDoesNotFallBackToCloudCredentials() {
        prefs.edit().putBoolean(AiOptionsActivity.KEY_LOCAL_MODEL_ENABLED, true)
            .putString(AiOptionsActivity.KEY_API_URL, "https://example.test/v1")
            .putString(AiOptionsActivity.KEY_API_KEY, "secret")
            .putString(AiOptionsActivity.KEY_MODEL_NAME, "cloud").commit()
        val summary = viewModel.summary()
        assertTrue(summary.local)
        assertFalse(summary.configured)
        assertFalse(summary.toString().contains("secret"))
    }
}
