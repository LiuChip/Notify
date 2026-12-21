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
                    val linked = repository.create("linked", listOf("txt"), "Symlinked sample", "pass", true)
                    val sample = scripts.resolve("sample.txt").apply { writeText("sample") }
                    val outside = root.resolve("outside.txt").apply { writeText("private") }
                    val link = scripts.resolve("linked.txt")
                    Files.createSymbolicLink(link.toPath(), sample.toPath())
                    val digest = "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824"
                    for ((id, file) in listOf(valid.id to sample, invalid.id to outside, linked.id to File(link.toString()))) {
                        helper.writableDatabase.execSQL(
                            "UPDATE tool SET sample_path=?, expected_sha256=? WHERE id=?",
                            arrayOf(file.absolutePath, digest, id),
                        )
                    }
                    val invoked = mutableListOf<Long>()
                    val before = repository.get(valid.id)
                    repeat(3) {
                        val skipped = ToolHealthChecker(repository).checkStoredSamples { _, _ -> null }
                        assertEquals(ToolHealthChecker.Status.UNKNOWN, skipped[valid.id])
                    }
                    assertEquals(before, repository.get(valid.id))
                    val result = ToolHealthChecker(repository).checkStoredSamples { tool, file ->
                        invoked += tool.id
                        assertEquals("sample", file.readText())
                        PythonResult.Completed(0, "hello", "")
                    }
                    assertEquals(listOf(valid.id), invoked)
                    assertEquals(ToolHealthChecker.Status.HEALTHY, result[valid.id])
                    assertEquals(ToolHealthChecker.Status.UNKNOWN, result[invalid.id])
                    assertEquals(ToolHealthChecker.Status.UNKNOWN, result[linked.id])
                    assertTrue(!invoked.contains(linked.id))
                    val linkedScript = scripts.resolve("linked.py")
                    Files.createSymbolicLink(linkedScript.toPath(), scripts.resolve("script.py").also { File(it.toString()).writeText("pass") }.toPath())
                    val linkedSample = scripts.resolve("sample-link.txt")
                    Files.createSymbolicLink(linkedSample.toPath(), sample.toPath())
                    org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                        repository.registerDocxHealthSample(File(linkedScript.toString()), sample, digest)
                    }
                    org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                        repository.registerDocxHealthSample(File(scripts.resolve("script.py").toString()), File(linkedSample.toString()), digest)
                    }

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

    @Test fun concurrentStaleTransitionDoesNotClaimThisObservationWasRecorded() {
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val root = Files.createTempDirectory(context.cacheDir.toPath(), "health-race-").toFile()
            val name = "${root.name}.db"
            try {
                ScheduleDbHelper(context, name).use { helper ->
                    val repository = ToolRepository(helper, root)
                    val tool = repository.create("race", listOf("txt"), "Race", "pass", true)
                    repository.setStatus(tool.id, "normal")
                    val result = ToolHealthChecker(repository).check {
                        repository.setStatus(tool.id, "stale")
                        ToolHealthChecker.Observation(
                            "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
                            PythonResult.Completed(0, "hello", ""),
                        )
                    }
                    assertEquals(ToolHealthChecker.Status.UNKNOWN, result[tool.id])
                    assertEquals(0L, repository.get(tool.id)?.successCount?.toLong())
                    assertEquals(0L, repository.get(tool.id)?.failureCount?.toLong())
                }
            } finally {
                context.deleteDatabase(name)
                root.deleteRecursively()
            }
        }
    }

    @Test fun packagedDocxHealthSampleIsRegisteredPrivatelyOnColdStart() {
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val graph = com.example.qqaihelper.HomeActivity.graphFor(context)
            val root = File(context.noBackupFilesDir, "tools")
            val repository = ToolRepository(graph.helper, root)
            graph.ensureColdStart()
            val docx = repository.listByLru().singleOrNull { it.builtin && it.extensions == listOf("docx") }
                ?: error("Cold start did not register the built-in DOCX tool")
            val sample = repository.builtInHealthSample(docx.id)
                ?: error("Built-in DOCX has no valid private sample/digest")
            assertTrue(sample.file.canonicalPath.startsWith(root.canonicalPath + File.separator))
            assertTrue(File(docx.scriptPath).isFile)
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
                    val failing = repository.create("failing", listOf("txt"), "Repeated failure", "pass", true)
                    val thirdParty = repository.create("third party", listOf("course"), "Imported", "pass", false)
                    ToolApprovalRepository(repository).run { approve(review(thirdParty.id), "fixture") }
                    val fixture = root.resolve("sample.txt").apply { writeText("sample") }
                    val digest = "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824"
                    val invoked = mutableSetOf<Long>()
                    val result = ToolHealthChecker(repository).check { tool ->
                        if (tool.id == missing.id) return@check null
                        invoked.add(tool.id)
                        val output = when (tool.id) {
                            matching.id -> PythonResult.Completed(0, "hello", "")
                            changed.id -> PythonResult.Completed(0, "different", "")
                            failing.id -> PythonResult.Completed(2, "", "conversion failed")
                            else -> PythonResult.Unavailable
                        }
                        ToolHealthChecker.Observation(digest, output)
                    }
                    assertEquals(setOf(matching.id, changed.id, offline.id, failing.id), invoked)
                    assertEquals(ToolHealthChecker.Status.HEALTHY, result[matching.id])
                    assertEquals(ToolHealthChecker.Status.STALE, result[changed.id])
                    assertEquals(1L, repository.get(changed.id)?.failureCount?.toLong())
                    assertEquals(ToolHealthChecker.Status.UNKNOWN, result[missing.id])
                    assertEquals(ToolHealthChecker.Status.UNKNOWN, result[offline.id])
                    assertEquals("normal", repository.get(offline.id)?.status)
                    assertEquals(1L, repository.get(offline.id)?.failureCount?.toLong())
                    assertEquals("stale", repository.get(changed.id)?.status)
                    assertEquals("normal", repository.get(failing.id)?.status)
                    assertEquals(1L, repository.get(failing.id)?.failureCount?.toLong())
                    assertEquals(1L, repository.get(matching.id)?.successCount?.toLong())
                    assertEquals(0L, repository.get(matching.id)?.failureCount?.toLong())

                    val secondFailure = ToolHealthChecker(repository).check { tool ->
                        if (tool.id != failing.id) return@check null
                        ToolHealthChecker.Observation(digest, PythonResult.Completed(2, "", "conversion failed"))
                    }
                    assertEquals(ToolHealthChecker.Status.UNKNOWN, secondFailure[failing.id])
                    assertEquals("normal", repository.get(failing.id)?.status)
                    assertEquals(2L, repository.get(failing.id)?.failureCount?.toLong())

                    val thirdFailure = ToolHealthChecker(repository).check { tool ->
                        if (tool.id != failing.id) return@check null
                        ToolHealthChecker.Observation(digest, PythonResult.Completed(2, "", "conversion failed"))
                    }
                    assertEquals(ToolHealthChecker.Status.STALE, thirdFailure[failing.id])
                    assertEquals("stale", repository.get(failing.id)?.status)
                    assertEquals(3L, repository.get(failing.id)?.failureCount?.toLong())
                    assertTrue(File(failing.scriptPath).isFile)
                    assertEquals(1L, repository.get(changed.id)?.failureCount?.toLong())
                    assertEquals(0L, repository.get(missing.id)?.useCount?.toLong())
                    assertEquals(1L, repository.get(offline.id)?.useCount?.toLong())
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
