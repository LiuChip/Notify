package com.example.qqaihelper.tools

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ToolHealthSchedulerTest {
    @Test
    fun workerRecordsVerifiedLocalHealthWithoutInventingResultsWhenPythonIsAbsent() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val worker = TestListenableWorkerBuilder<ToolHealthWorker>(context).build()
        kotlinx.coroutines.runBlocking {
            val graph = com.example.qqaihelper.HomeActivity.graphFor(context)
            graph.ensureColdStart()
            val repository = ToolRepository(graph.helper, java.io.File(context.noBackupFilesDir, "tools"))
            val before = repository.listByLru().singleOrNull { it.builtin && it.extensions == listOf("docx") }
            assertEquals(androidx.work.ListenableWorker.Result.success(), worker.doWork())
            val docx = repository.listByLru().single { it.builtin && it.extensions == listOf("docx") }
            val hasRuntime = java.io.File(context.applicationInfo.nativeLibraryDir, "libpython3.so").isFile
            assertEquals("normal", docx.status)
            assertEquals((before?.successCount ?: 0) + if (hasRuntime) 1 else 0, docx.successCount)
            assertEquals(before?.failureCount ?: 0, docx.failureCount)
        }
    }

    @Test
    fun schedulesExactlyOnePeriodicCheckOnlyWhileChargingAndIdle() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val graph = com.example.qqaihelper.data.AppGraph(context)
        try {
            kotlinx.coroutines.runBlocking { graph.ensureColdStart() }
            val work = WorkManager.getInstance(context)
            val name = "builtin_tool_health"
            val first = work.getWorkInfosForUniqueWork(name).get()
            assertEquals("cold start should register periodic health work", 1, first.size)
            kotlinx.coroutines.runBlocking {
                com.example.qqaihelper.data.AppGraph(context).also {
                    try { it.ensureColdStart() } finally { it.close() }
                }
            }
            val info = work.getWorkInfosForUniqueWork(name).get().single()
            assertEquals(first.single().id, info.id)
            assertEquals(WorkInfo.State.ENQUEUED, info.state)
            assertTrue(info.constraints.requiresCharging())
            assertTrue(info.constraints.requiresDeviceIdle())
            assertEquals(NetworkType.NOT_REQUIRED, info.constraints.requiredNetworkType)
        } finally {
            graph.close()
            WorkManager.getInstance(context).cancelAllWork().result.get()
        }
    }
}
