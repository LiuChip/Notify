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
    @Test fun storedSamplesOutsidePrivateRootAreNotRun() {
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val root = Files.createTempDirectory(context.cacheDir.toPath(), "stored-health-").toFile()
            val name = "${root.name}.db"
            try {
                ScheduleDbHelper(context, name).use { helper ->
                    val scripts = root.resolve("tools")
                    val repository = ToolRepository(helper, scripts)
                    val valid = repository.create("valid", listOf("txt"), "Valid sample", "pass", true)
                    val invalid = repository.create("invalid", listOf("txt"), "Outside sample", "pass", true)
                    val sample = scripts.resolve("sample.txt").apply { writeText("sample") }
                    val outside = root.resolve("outside.txt").apply { writeText("private") }
                    val digest = "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824"
                    for ((id, file) in listOf(valid.id to sample, invalid.id to outside)) {
                        helper.writableDatabase.execSQL(
                            "UPDATE tool SET sample_path=?, expected_sha256=? WHERE id=?",
                            arrayOf(file.absolutePath, digest, id),
                        )
                    }
                    val invoked = mutableListOf<Long>()
                    val result = ToolHealthChecker(repository).checkStoredSamples { tool, file ->
                        invoked += tool.id
                        assertEquals("sample", file.readText())
                        PythonResult.Completed(0, "hello", "")
                    }
                    assertEquals(listOf(valid.id), invoked)
                    assertEquals(ToolHealthChecker.Status.HEALTHY, result[valid.id])
                    assertEquals(ToolHealthChecker.Status.UNKNOWN, result[invalid.id])

                    val repeated = ToolHealthChecker(repository).checkStoredSamples { tool, _ ->
                        helper.writableDatabase.execSQL(
                            "UPDATE tool SET expected_sha256=? WHERE id=?",
                            arrayOf("0".repeat(64), tool.id),
                        )
                        PythonResult.Completed(0, "different", "")
                    }
                    assertEquals(ToolHealthChecker.Status.UNKNOWN, repeated[valid.id])
                    assertEquals("normal", repository.get(valid.id)?.status)
                }
            } finally {
                context.deleteDatabase(name)
                root.deleteRecursively()
            }
        }
    }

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
                    assertEquals(1L, repository.get(matching.id)?.successCount?.toLong())
                    assertEquals(1L, repository.get(changed.id)?.failureCount?.toLong())
                    assertEquals(0L, repository.get(missing.id)?.useCount?.toLong())
                    assertEquals(0L, repository.get(offline.id)?.useCount?.toLong())
                    assertEquals(0L, repository.get(thirdParty.id)?.useCount?.toLong())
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
