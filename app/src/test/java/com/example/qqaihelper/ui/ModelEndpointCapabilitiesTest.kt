package com.example.qqaihelper.ui

import androidx.test.core.app.ActivityScenario
import com.example.qqaihelper.AiOptionsActivity
import com.example.qqaihelper.ModelEndpointActivity
import com.example.qqaihelper.R
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ModelEndpointCapabilitiesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun mediaCapabilitiesRequireExplicitEndpointOptInAndPersistWhenSaved() {
        val prefs = context.getSharedPreferences(AiOptionsActivity.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        try {
            ActivityScenario.launch(ModelEndpointActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val images = activity.findViewById<com.google.android.material.checkbox.MaterialCheckBox>(R.id.modelEndpointImageInput)
                    val files = activity.findViewById<com.google.android.material.checkbox.MaterialCheckBox>(R.id.modelEndpointFileInput)
                    assertFalse(images.isChecked)
                    assertFalse(files.isChecked)
                    images.isChecked = true
                    files.isChecked = true
                    activity.findViewById<android.view.View>(R.id.modelEndpointSave).performClick()
                }
            }
            assertTrue(com.example.qqaihelper.ai.ModelCapabilitiesStore(prefs).resolve().imageInput)
            assertTrue(com.example.qqaihelper.ai.ModelCapabilitiesStore(prefs).resolve().fileInput)
        } finally {
            prefs.edit().clear().commit()
        }
    }
}
