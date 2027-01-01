package com.example.qqaihelper.ui

import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.RadioButton
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.children
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.AiOptionsActivity
import com.example.qqaihelper.ModelEndpointActivity
import com.example.qqaihelper.ModelServicesActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.ai.ModelBindingStore
import com.example.qqaihelper.ai.ModelServices
import com.example.qqaihelper.ai.ProviderCapabilities
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ModelServicesActivityTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val services = ModelServices(context)
    private val secondary = services.newId()

    @After fun cleanup() {
        services.preferences(secondary).edit().clear().commit()
        context.getSharedPreferences(AiOptionsActivity.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun firstServiceOpensTheOriginalSlotWithoutCreatingAnEmptyConfiguration() {
        ActivityScenario.launch(ModelServicesActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.modelServicesHint).visibility)
                assertEquals(View.GONE, activity.findViewById<View>(R.id.modelServicesTasks).visibility)
                activity.findViewById<View>(R.id.modelServicesAdd).performClick()
                val intent = requireNotNull(shadowOf(activity).nextStartedActivity)
                assertEquals(ModelEndpointActivity::class.java.name, intent.component?.className)
                assertEquals(services.defaultId, intent.getStringExtra(ModelServices.EXTRA_ID))
                assertTrue(services.list().isEmpty())
            }
        }
    }

    @Test fun sameModelFromTwoServicesHasDistinctEditTargetsAndDefaultSwitchRequiresConfirmation() {
        configureBoth()
        val original = services.defaultId
        ActivityScenario.launch(ModelServicesActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertEquals(2, activity.rows.childCount)
                assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.modelServicesTasks).visibility)
                val row = activity.service("Lab")
                row.findViewById<View>(R.id.modelServiceBody).performClick()
                val edit = requireNotNull(shadowOf(activity).nextStartedActivity)
                assertEquals(secondary, edit.getStringExtra(ModelServices.EXTRA_ID))
                activity.findViewById<View>(R.id.modelServicesAdd).performClick()
                val add = requireNotNull(shadowOf(activity).nextStartedActivity)
                val fresh = requireNotNull(add.getStringExtra(ModelServices.EXTRA_ID))
                assertNotEquals(original, fresh)
                assertNotEquals(secondary, fresh)
                row.chooseAction(R.string.model_services_choose)
                assertEquals(original, services.defaultId)
                confirm(AlertDialog.BUTTON_POSITIVE)
                assertEquals(secondary, services.defaultId)
                assertEquals(activity.service("Lab"), activity.rows.getChildAt(0))
                assertEquals(View.GONE, activity.service("Lab").findViewById<View>(R.id.modelServiceMore).visibility)
                activity.service("Home").chooseAction(R.string.model_services_remove)
                confirm(AlertDialog.BUTTON_NEGATIVE)
                assertEquals(2, services.list().size)
                activity.service("Home").chooseAction(R.string.model_services_remove)
                confirm(AlertDialog.BUTTON_POSITIVE)
                assertEquals(listOf(secondary), services.list().map { it.id })
            }
        }
    }

    @Test fun taskPageSurvivesRecreationAndCanPinThenFollowWithoutChangingOtherTasks() {
        configureBoth()
        val intent = Intent(context, ModelServicesActivity::class.java).putExtra("show_tasks", true)
        ActivityScenario.launch<ModelServicesActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                assertEquals(ModelBindingStore.purposes.size, activity.rows.childCount)
                assertEquals(View.GONE, activity.findViewById<View>(R.id.modelServicesAdd).visibility)
                val list = activity.taskSheet().findViewById<RecyclerView>(R.id.serviceModelList)
                val width = View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY)
                list.measure(width, width)
                list.layout(0, 0, 800, 800)
                val model = list.children.filterIsInstance<RadioButton>().single { it.text.contains("Lab") }
                model.performClick()
                activity.supportFragmentManager.executePendingTransactions()
                assertEquals(secondary, services.taskModel("analysis")?.serviceId)
                assertNull(services.taskModel("organizer"))
                assertNotEquals(secondary, services.defaultId)
            }
            scenario.recreate()
            scenario.onActivity { activity ->
                assertEquals(ModelBindingStore.purposes.size, activity.rows.childCount)
                val follow = activity.taskSheet().findViewById<RadioButton>(R.id.serviceModelFollow)
                assertFalse(follow.isChecked)
                follow.performClick()
                activity.supportFragmentManager.executePendingTransactions()
                assertNull(services.taskLabel("analysis"))
                activity.findViewById<View>(R.id.modelServicesBack).performClick()
                assertEquals(2, activity.rows.childCount)
            }
            scenario.recreate()
            scenario.onActivity { activity -> assertEquals(2, activity.rows.childCount) }
        }
    }

    private fun configureBoth() {
        assertTrue(services.save(services.defaultId, "Home", "http://localhost:8100/v1", "", "same",
            false, true, ProviderCapabilities.TEXT_ONLY, null, null, null))
        assertTrue(services.save(secondary, "Lab", "http://localhost:8101/v1", "", "same",
            false, true, ProviderCapabilities.TEXT_ONLY, null, null, null))
    }

    private val ModelServicesActivity.rows: ViewGroup get() = findViewById(R.id.modelServicesRows)

    private fun ModelServicesActivity.service(name: String) =
        rows.children.single { it.findViewById<TextView>(R.id.modelServiceName).text.toString() == name }

    private fun ModelServicesActivity.taskSheet(): View {
        val row = rows.getChildAt(ModelBindingStore.purposes.indexOf("analysis"))
        row.findViewById<View>(R.id.modelServiceBody).performClick()
        supportFragmentManager.executePendingTransactions()
        return supportFragmentManager.fragments.filterIsInstance<ServiceModelSheet>().single().requireView()
    }

    private fun View.chooseAction(label: Int) {
        findViewById<View>(R.id.modelServiceMore).performClick()
        val list = (ShadowDialog.getLatestDialog() as AlertDialog).listView
        val index = (0 until list.count).single { list.adapter.getItem(it).toString() == context.getString(label) }
        list.performItemClick(null, index, list.adapter.getItemId(index))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun confirm(which: Int) {
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(which).performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }
}
