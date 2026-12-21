package com.example.qqaihelper.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppGraphCapabilityGraphsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun `app accessors resolve through stable data agent tool and notification owners`() {
        val app = AppGraph(context)
        try {
            val data = app.dataGraph()
            val agent = app.agentGraph()
            val tools = app.toolGraph()

            assertSame(data, app.dataGraph())
            assertSame(data.helper, app.helper)
            assertSame(data.items, app.items)
            assertSame(data.events, app.events)
            assertSame(agent, app.agentGraph())
            assertSame(agent.runs, app.agentRuns)
            assertSame(agent.transcript, app.agentTranscripts)
            assertSame(tools, app.toolGraph())
            assertSame(tools.repository, app.toolRepository)
            assertSame(app.notificationGraph.processing, app.notificationProcessing)
        } finally {
            app.close()
        }
    }

    @Test fun `data graph accepts an isolated helper for focused tests`() {
        val helper = ScheduleDbHelper(context, "capability-graph-test.db")
        val data = DataGraph(context, helper)
        try {
            assertSame(helper, data.helper)
        } finally {
            data.helper.close()
            context.deleteDatabase("capability-graph-test.db")
        }
    }
}
