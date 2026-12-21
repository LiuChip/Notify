package com.example.qqaihelper.ui

import android.app.Activity
import android.app.AlertDialog
import android.os.Parcel
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.CheckBox
import com.example.qqaihelper.ai.ImageModelSettings
import com.example.qqaihelper.ai.testCredentials
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35])
class ImageModelSettingsDialogTest {
    private lateinit var activity: ActivityController<Activity>
    private lateinit var settings: ImageModelSettings
    private var dialog: AlertDialog? = null

    @Before fun init() {
        activity = Robolectric.buildActivity(Activity::class.java).setup()
        settings = ImageModelSettings(activity.get(), testCredentials())
        settings.saveInherit()
    }

    @After fun cleanup() {
        dialog?.dismiss()
        settings.saveInherit()
        activity.destroy()
    }

    @Test fun inheritIsDefaultAndInvalidExplicitEditsDoNotCloseOrSave() {
        val form = open()
        assertFalse(form.explicit.isChecked)
        assertEquals(View.GONE, form.explicitFields.visibility)
        form.explicit.isChecked = true
        assertEquals(View.VISIBLE, form.explicitFields.visibility)
        form.endpoint.setText("https://image.example/chat")
        form.model.setText("image-model")
        form.save()
        assertTrue(form.dialog.isShowing)
        assertFalse(settings.formState().explicit)
        assertNotNull(form.endpoint.error)
        form.key.setText("image-key")
        form.save()
        assertFalse(form.dialog.isShowing)
        assertTrue(settings.formState().hasKey)
    }

    @Test fun savedKeyIsNeverPrefilledAndChangedOriginRequiresReentry() {
        assertTrue(settings.saveExplicit("https://old.example/chat", "old-key", "image-model"))
        val form = open()
        assertEquals("", form.key.text.toString())
        assertNotNull(form.key.hint)
        form.endpoint.setText("https://new.example/chat")
        form.save()
        assertTrue(form.dialog.isShowing)
        assertEquals("https://old.example/chat", settings.formState().endpoint)
        form.key.setText("new-key")
        form.save()
        assertFalse(form.dialog.isShowing)
        assertEquals("https://new.example/chat", settings.formState().endpoint)
    }

    @Test fun sensitiveFieldsAreNotWrittenToDialogSavedState() {
        val form = open()
        form.explicit.isChecked = true
        val url = "https://unsaved-provider-sentinel.example/chat"
        val key = "unsaved-key-sentinel"
        form.endpoint.setText(url)
        form.key.setText(key)
        form.model.setText("unsaved-model")
        for (field in listOf(form.endpoint, form.key, form.model)) {
            assertFalse(field.isSaveEnabled)
            assertFalse(field.isSaveFromParentEnabled)
        }
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(form.dialog.onSaveInstanceState())
            val bytes = parcel.marshall()
            for (secret in listOf(url, key, "unsaved-model")) {
                assertFalse(bytes.toString(Charsets.UTF_8).contains(secret))
                assertFalse(bytes.toString(Charsets.UTF_16LE).contains(secret))
            }
        } finally {
            parcel.recycle()
        }
    }

    @Test fun cancelDoesNotWriteAndSavingInheritClearsDedicatedSettings() {
        assertTrue(settings.saveExplicit("https://old.example/chat", "old-key", "image-model"))
        val first = open()
        first.explicit.isChecked = false
        first.dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        assertTrue(settings.formState().hasKey)
        val second = open()
        second.explicit.isChecked = false
        second.save()
        assertFalse(settings.formState().explicit)
        assertFalse(settings.formState().hasKey)
    }

    private fun open(): Form {
        val shown = ImageModelSettingsDialog.show(activity.get(), settings, ImageModelSettingsDialog.Labels(
            title = "Image model", explicit = "Use separate model", inheritHint = "Use text settings",
            endpoint = "HTTPS endpoint", key = "API key", savedKey = "Keep key at same origin",
            model = "Model", invalid = "Invalid image model settings",
        ))
        dialog = shown
        return Form(shown)
    }

    private class Form(val dialog: AlertDialog) {
        private val root get() = dialog.window!!.decorView
        val explicit get() = root.findViewWithTag<CheckBox>("image-model-explicit")!!
        val explicitFields get() = root.findViewWithTag<LinearLayout>("image-model-fields")!!
        val endpoint get() = root.findViewWithTag<EditText>("image-model-endpoint")!!
        val key get() = root.findViewWithTag<EditText>("image-model-key")!!
        val model get() = root.findViewWithTag<EditText>("image-model-name")!!
        fun save() { dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick() }
    }
}
