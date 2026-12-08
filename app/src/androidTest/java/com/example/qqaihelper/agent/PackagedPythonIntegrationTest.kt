package com.example.qqaihelper.agent

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.tools.DocumentFormat
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PackagedPythonIntegrationTest {
    @Test fun appGraphBeginsAndRollsBackOrganizerTransactionsThroughPackagedPython() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val graph = AppGraph(context)
        try {
            graph.ensureColdStart()
            val tool = graph.loadOrganizerTransactions()
            assumeTrue("Packaged Termux runtime is not in this APK", tool != null)
            val transactions = requireNotNull(tool)
            val request = graph.changeTransactions.newBeginRequest(graph.isoNow())
            val result = transactions.begin(graph.databaseFile, request)
            assertEquals(request.transactionId, result)
            assertEquals(true, graph.changeTransactions.isCurrentPythonProposal(result))
            assertEquals(true, transactions.rollback(graph.databaseFile, result, request.lifecycleId, graph.isoNow()))
            assertEquals(false, graph.changeTransactions.isCurrentPythonProposal(result))
            val status = graph.helper.readableDatabase.rawQuery(
                "SELECT status FROM change_transaction WHERE id=?", arrayOf(request.transactionId)
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            assertEquals("rolled_back", status)
        } finally {
            graph.close()
        }
    }

    @Test fun apkRuntimeInstallsAndExecutesScript() = assertScript(
        "import json\nprint(json.dumps({'status': 'runtime started'}))\n",
        "{\"status\": \"runtime started\"}",
    )

    @Test fun apkRuntimeInitializesSsl() = assertScript(
        "import ssl\nssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)\nprint('ssl ready')\n",
        "ssl ready",
    )

    @Test fun apkRuntimeRoundTripsZlib() = assertScript(
        "import zlib\nvalue = b'bootstrap' * 100\nassert zlib.decompress(zlib.compress(value)) == value\nprint('zlib ready')\n",
        "zlib ready",
    )

    @Test fun apkRuntimeQueriesSqlite() = assertScript(
        "import sqlite3\nwith sqlite3.connect(':memory:') as db:\n    print(db.execute('select 42').fetchone()[0])\n",
        "42",
    )

    @Test fun apkRuntimePreviewsDeflatedDocx() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("packagedPython") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(context.noBackupFilesDir.toPath(), "packaged-docx-test-").toFile()
        try {
            val previews = File(root, "previews")
            val adapter = AppGraph(context).documentAdapter(DocumentFormat.DOCX, previews)
            adapter.parse {
                DeflatedDocxFixture.bytes().inputStream()
            }.use { preview ->
                assertEquals("日程\n\n![Fixture](image-1.png)", preview.markdown)
                assertTrue(DeflatedDocxFixture.png.contentEquals(preview.images.single().readBytes()))
            }
            assertTrue(checkNotNull(previews.list()).isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun apkRuntimePreviewsPdf() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("packagedPython") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val root = Files.createTempDirectory(context.noBackupFilesDir.toPath(), "packaged-pdf-test-").toFile()
        try {
            val previews = File(root, "previews")
            val adapter = AppGraph(context).documentAdapter(DocumentFormat.PDF, previews)
            adapter.parse {
                instrumentation.context.assets.open("packaged-two-pages.pdf")
            }.use { preview ->
                assertEquals("## Page 1–2\n\nFirst \\*meeting\\*\n\nSecond reminder", preview.markdown)
                val chunk = preview.chunks.single()
                assertEquals(1, chunk.startPage)
                assertEquals(2, chunk.endPage)
                assertEquals(listOf("First \\*meeting\\*", "Second reminder"), chunk.pageTexts)
                assertTrue(preview.images.isEmpty())
            }
            assertTrue(checkNotNull(previews.list()).isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun apkRuntimePreviewsXlsx() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("packagedPython") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val root = Files.createTempDirectory(context.noBackupFilesDir.toPath(), "packaged-xlsx-test-").toFile()
        try {
            val previews = File(root, "previews")
            val adapter = AppGraph(context).documentAdapter(DocumentFormat.XLSX, previews)
            adapter.parse {
                instrumentation.context.assets.open("packaged-schedule.xlsx")
            }.use { preview ->
                assertEquals(
                    "## Plan \\| Week\n\n| Due | Task | Owner |\n| --- | --- | --- |\n" +
                        "| 2027-01-08 | Review \\| notes |  |\n\n## Follow up\n\n| Send report |\n| --- |",
                    preview.markdown
                )
                assertTrue(preview.images.isEmpty())
            }
            assertTrue(checkNotNull(previews.list()).isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    private fun assertScript(source: String, expected: String) = runBlocking {
        val registry = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("packagedPython") == "true")
        val context = registry.targetContext
        val root = Files.createTempDirectory(context.noBackupFilesDir.toPath(), "packaged-python-test-").toFile()
        try {
            val script = File(root, "probe.py").apply {
                writeText(source)
            }
            val runtime = PackagedPythonRuntime(
                File(context.applicationInfo.nativeLibraryDir), File(root, "runtime"), context.assets::open
            ).open(listOf(script))
            assertNotNull("Expected Python runtime in the APK", runtime)
            val result = requireNotNull(runtime).run(listOf("python3", script.absolutePath), 15_000)
            check(result is PythonResult.Completed) { "Python process did not complete: $result" }
            assertEquals(result.stderr, 0, result.exitCode)
            assertEquals(expected, result.stdout.trim())
        } finally {
            root.deleteRecursively()
        }
    }
}
