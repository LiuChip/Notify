package com.example.qqaihelper.tools

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.qqaihelper.agent.PythonResult
import com.example.qqaihelper.data.ScheduleDbHelper
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ToolHealthCheckerTest {
    @Test fun checksOnlyEnabledBuiltInsAndDoesNotMarkUnavailableRuntimeStale() {
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val root = Files.createTempDirectory(context.cacheDir.toPath(), "tool-health-").toFile()
            val name = "${root.name}.db"
            try {
                ScheduleDbHelper(context, name).use { helper ->
                    val repository = ToolRepository(helper, root)
                    val matching = repository.create("matching", listOf("txt"), "Matches", "pass", true)
                    val changed = repository.create("changed", listOf("txt"), "Changes", "pass", true)
                    val missing = repository.create("missing", listOf("txt"), "Missing", "pass", true)
                    val offline = repository.create("offline", listOf("txt"), "Unavailable", "pass", true)
                    val thirdParty = repository.create("third party", listOf("txt"), "Imported", "pass", false)
                    repository.setStatus(thirdParty.id, "normal")
                    val fixture = root.resolve("sample.txt").apply { writeText("sample") }
                    val digest = "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824"
                    val invoked = mutableSetOf<Long>()
                    val result = ToolHealthChecker(repository).check { tool ->
                        if (tool.id == missing.id) return@check null
                        invoked.add(tool.id)
                        val output = when (tool.id) {
                            matching.id -> PythonResult.Completed(0, "hello", "")
                            changed.id -> PythonResult.Completed(0, "different", "")
                            else -> PythonResult.Unavailable
                        }
                        ToolHealthChecker.Observation(digest, output)
                    }
                    assertEquals(setOf(matching.id, changed.id, offline.id), invoked)
                    assertEquals(ToolHealthChecker.Status.HEALTHY, result[matching.id])
                    assertEquals(ToolHealthChecker.Status.STALE, result[changed.id])
                    assertEquals(ToolHealthChecker.Status.UNKNOWN, result[missing.id])
                    assertEquals(ToolHealthChecker.Status.UNKNOWN, result[offline.id])
                    assertEquals("normal", repository.get(offline.id)?.status)
                    assertEquals("stale", repository.get(changed.id)?.status)
                    assertTrue(File(changed.scriptPath).isFile)
                    assertTrue(fixture.isFile)
                }
            } finally {
                context.deleteDatabase(name)
                root.deleteRecursively()
            }
        }
    }
}
