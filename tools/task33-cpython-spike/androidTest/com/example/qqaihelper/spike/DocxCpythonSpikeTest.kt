package com.example.qqaihelper.spike

import android.util.Base64
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.qqaihelper.agent.PythonResult
import com.example.qqaihelper.agent.PythonRunner
import com.example.qqaihelper.agent.TermuxPythonRunner
import com.example.qqaihelper.tools.BuiltInDocxScript
import com.example.qqaihelper.tools.DocxDocumentAdapter
import com.example.qqaihelper.tools.DocumentFormat
import java.util.zip.ZipInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DocxCpythonSpikeTest {
    @Test fun previewsDeflatedDocxUsingInstalledInterpreter() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val workspace = Files.createTempDirectory(context.filesDir.toPath(), "docx-spike-").toFile()
        try {
            val home = workspace.resolve("home")
            val stdlib = home.resolve("lib/python314.zip")
            check(stdlib.parentFile!!.mkdirs())
            context.assets.open("task33-python314.zip").use { input ->
                stdlib.outputStream().use { input.copyTo(it) }
            }
            // Give CPython its normal module names without copying ELF files into writable storage.
            val modules = home.resolve("lib/python3.14/lib-dynload")
            check(modules.mkdirs())
            for (name in listOf("zlib", "binascii", "_struct", "pyexpat", "math")) {
                val installed = nativeDir.resolve("libtask33_${name}_spike.so")
                assertTrue("Missing APK extension: $name", installed.isFile)
                Files.createSymbolicLink(modules.resolve("$name.so").toPath(), installed.toPath())
            }
            val script = BuiltInDocxScript(workspace.resolve("tools"), context.assets).install()
            val previews = workspace.resolve("previews")
            val runtime = TermuxPythonRunner(nativeDir.resolve("libtask33_python_spike.so"), home, stdlib, script)
            val runner = object : PythonRunner {
                override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult =
                    runtime.run(argv, timeoutMs).also { result ->
                        // This assertion prints only the output of the synthetic fixture's converter.
                        if (result is PythonResult.Completed) assertEquals(result.stderr, 0, result.exitCode)
                    }
            }
            val source = workspace.resolve("selected document.docx").apply { writeBytes(deflatedDocx()) }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", source)
            DocxDocumentAdapter(previews, script, runner).parse(context.contentResolver, uri).use { preview ->
                assertEquals("\u65e5\u7a0b\n\n![Fixture](image-1.png)", preview.markdown)
                val image = preview.images.single()
                assertEquals("image-1.png", image.name)
                assertTrue(png.contentEquals(image.readBytes()))
            }
            assertTrue(checkNotNull(previews.list()).isEmpty())
        } finally {
            workspace.deleteRecursively()
        }
        Unit
    }

    @Test fun previewsPdfWithPackagedDependency() = runBlocking {
        assertDocumentPreview(DocumentFormat.PDF, "task33-two-pages.pdf", "task33-pypdf.zip", setOf("pypdf"),
            "## Page 1\n\nFirst \\*meeting\\*\n\n## Page 2\n\nSecond reminder")
    }

    @Test fun previewsXlsxWithPackagedDependencies() = runBlocking {
        assertDocumentPreview(DocumentFormat.XLSX, "task33-schedule.xlsx", "task33-xlsx-packages.zip",
            setOf("openpyxl", "et_xmlfile", "defusedxml"),
            "## Plan \\| Week\n\n| Due | Task | Owner |\n| --- | --- | --- |\n" +
                "| 2027-01-08 | Review \\| notes |  |\n\n## Follow up\n\n| Send report |\n| --- |",
            listOf("_csv", "_decimal", "array"))
    }

    private suspend fun assertDocumentPreview(
        format: DocumentFormat,
        fixture: String,
        packageArchive: String,
        allowedPackages: Set<String>,
        expectedMarkdown: String,
        extraExtensions: List<String> = emptyList()
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val workspace = Files.createTempDirectory(context.filesDir.toPath(), "document-spike-").toFile()
        try {
            val home = workspace.resolve("home")
            val stdlib = home.resolve("lib/python314.zip")
            val dependencies = stdlib.parentFile!!.resolve("site-packages").toPath()
            Files.createDirectories(dependencies)
            context.assets.open("task33-python314.zip").use { input ->
                stdlib.outputStream().use { input.copyTo(it) }
            }
            ZipInputStream(context.assets.open(packageArchive)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val target = dependencies.resolve(entry.name).normalize()
                    check(!entry.isDirectory && allowedPackages.any { target.startsWith(dependencies.resolve(it)) })
                    Files.createDirectories(target.parent)
                    Files.copy(zip, target)
                }
            }
            val modules = home.resolve("lib/python3.14/lib-dynload")
            check(modules.mkdirs())
            val extensions = listOf("zlib", "binascii", "_struct", "math", "_bisect", "_random",
                "unicodedata", "_md5", "_sha1", "_sha2", "_sha3", "_blake2", "_posixsubprocess", "select", "pyexpat")
            for (name in extensions + extraExtensions) {
                val installed = nativeDir.resolve("libtask33_${name}_spike.so")
                assertTrue("Missing APK extension: $name", installed.isFile)
                Files.createSymbolicLink(modules.resolve("$name.so").toPath(), installed.toPath())
            }
            val script = BuiltInDocxScript(workspace.resolve("tools"), context.assets).install(format)
            val runtime = TermuxPythonRunner(nativeDir.resolve("libtask33_python_spike.so"), home, stdlib, script)
            val runner = object : PythonRunner {
                override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult =
                    runtime.run(argv, timeoutMs).also { result ->
                        if (result is PythonResult.Completed) {
                            assertEquals(result.stderr, 0, result.exitCode)
                            assertTrue(result.stdout, org.json.JSONObject(result.stdout).getBoolean("ok"))
                        }
                    }
            }
            val previews = workspace.resolve("previews")
            DocxDocumentAdapter(previews, script, runner, format).parse {
                context.assets.open(fixture)
            }.use { preview ->
                assertEquals(expectedMarkdown, preview.markdown)
                assertTrue(preview.images.isEmpty())
            }
            assertTrue(checkNotNull(previews.list()).isEmpty())
        } finally {
            workspace.deleteRecursively()
        }
    }

    private val png = Base64.decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a3XcAAAAASUVORK5CYII=",
        Base64.DEFAULT
    )

    private fun deflatedDocx(): ByteArray {
        val relationships = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            val parts = mapOf(
                "[Content_Types].xml" to """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                    <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                    <Default Extension="png" ContentType="image/png"/>
                    <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
                    </Types>""",
                "_rels/.rels" to """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    <Relationship Id="main" Type="$relationships/officeDocument" Target="word/document.xml"/>
                    </Relationships>""",
                "word/document.xml" to """<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                    <w:body><w:p><w:r><w:t>${"\u65e5\u7a0b"}</w:t></w:r></w:p>
                    <w:p><w:r><w:drawing><wp:inline xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing">
                    <wp:docPr id="1" name="Fixture" descr="Fixture"/>
                    <a:blip xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                        xmlns:r="$relationships" r:embed="image"/>
                    </wp:inline></w:drawing></w:r></w:p></w:body></w:document>""",
                "word/_rels/document.xml.rels" to """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    <Relationship Id="image" Type="$relationships/image" Target="media/fixture.png"/>
                    </Relationships>"""
            )
            for ((name, xml) in parts) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(xml.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("word/media/fixture.png"))
            zip.write(png)
            zip.closeEntry()
        }
        return bytes.toByteArray()
    }
}
