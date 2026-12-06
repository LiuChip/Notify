package com.example.qqaihelper.tools

import android.content.ContentResolver
import android.net.Uri
import android.util.JsonReader
import android.util.JsonToken
import com.example.qqaihelper.agent.PythonResult
import com.example.qqaihelper.agent.PythonRunner
import com.example.qqaihelper.tools.DocxPreviewException.Reason
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class DocxPreviewException(val reason: Reason) : IOException(reason.name) {
    enum class Reason {
        INPUT_TOO_LARGE, IO_FAILURE, RUNTIME_UNAVAILABLE, TIMED_OUT, OUTPUT_TOO_LARGE,
        CONVERSION_FAILED, INVALID_OUTPUT
    }
}

class DocxPreview internal constructor(
    val markdown: String,
    val images: List<File>,
    private val workspace: File
) : Closeable {
    override fun close() = removePreviewWorkspace(workspace)
}

enum class DocumentFormat(internal val extension: String, internal val scriptName: String, private val mimeType: String) {
    DOCX("docx", "docx_to_markdown.py", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    PDF("pdf", "pdf_to_markdown.py", "application/pdf"),
    XLSX("xlsx", "excel_to_markdown.py", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    companion object {
        fun pickerMimeTypes(): Array<String> = entries.map { it.mimeType }.toTypedArray()

        fun forMimeType(mimeType: String?): DocumentFormat? =
            entries.firstOrNull { it.mimeType.equals(mimeType, ignoreCase = true) }
    }
}

/** Produces a local preview; the caller owns it and closes it after use. */
class DocxDocumentAdapter(
    private val previewRoot: File,
    private val script: File,
    private val runner: PythonRunner,
    private val format: DocumentFormat = DocumentFormat.DOCX
) {
    suspend fun parse(resolver: ContentResolver, uri: Uri): DocxPreview {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) fail(Reason.IO_FAILURE)
        return parse {
            try {
                resolver.openInputStream(uri) ?: fail(Reason.IO_FAILURE)
            } catch (_: SecurityException) {
                fail(Reason.IO_FAILURE)
            }
        }
    }

    suspend fun parse(openInput: () -> InputStream): DocxPreview {
        var workspace: File? = null
        try {
            return withContext(Dispatchers.IO) {
                Files.createDirectories(previewRoot.toPath())
                val job = Files.createTempDirectory(previewRoot.toPath(), "${format.extension}-").toFile()
                workspace = job
                val input = File(job, "input.${format.extension}")
                try {
                    copyInput(openInput, input)
                    val output = Files.createDirectory(File(job, "images").toPath()).toFile()
                    val stdout = when (val result = runner.run(
                        listOf("python3", script.absolutePath, input.absolutePath, output.absolutePath),
                        TIMEOUT_MS
                    )) {
                        is PythonResult.Completed -> {
                            if (result.exitCode != 0) fail(Reason.CONVERSION_FAILED)
                            result.stdout
                        }
                        PythonResult.Unavailable -> fail(Reason.RUNTIME_UNAVAILABLE)
                        PythonResult.TimedOut -> fail(Reason.TIMED_OUT)
                        PythonResult.OutputLimitExceeded -> fail(Reason.OUTPUT_TOO_LARGE)
                    }
                    decode(stdout, output, job)
                } finally {
                    Files.deleteIfExists(input.toPath())
                }
            }
        } catch (failure: Throwable) {
            workspace?.let { job ->
                withContext(NonCancellable + Dispatchers.IO) {
                    try {
                        removePreviewWorkspace(job)
                    } catch (cleanup: IOException) {
                        failure.addSuppressed(cleanup)
                    }
                }
            }
            if (failure is IOException && failure !is DocxPreviewException) {
                throw DocxPreviewException(Reason.IO_FAILURE).also { it.initCause(failure) }
            }
            throw failure
        }
    }

    private suspend fun copyInput(openInput: () -> InputStream, input: File) {
        openInput().use { source ->
            input.outputStream().use { destination ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var total = 0
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = source.read(buffer, 0, minOf(buffer.size, MAX_INPUT_BYTES + 1 - total))
                    if (count < 0) break
                    total += count
                    if (total > MAX_INPUT_BYTES) fail(Reason.INPUT_TOO_LARGE)
                    destination.write(buffer, 0, count)
                }
            }
        }
    }

    private fun decode(stdout: String, output: File, workspace: File): DocxPreview {
        if (stdout.toByteArray(Charsets.UTF_8).size > MAX_OUTPUT_BYTES) fail(Reason.OUTPUT_TOO_LARGE)
        try {
            JsonReader(StringReader(stdout)).use { reader ->
                val seen = mutableSetOf<String>()
                val names = linkedSetOf<String>()
                var markdown: String? = null
                var ok: Boolean? = null
                reader.beginObject()
                while (reader.hasNext()) {
                    val key = reader.nextName()
                    if (!seen.add(key)) fail(Reason.INVALID_OUTPUT)
                    when (key) {
                        "ok" -> ok = reader.nextBoolean()
                        "text" -> markdown = reader.readStringValue()
                        "error" -> reader.readStringValue()
                        "images" -> {
                            reader.beginArray()
                            while (reader.hasNext()) {
                                val name = reader.readStringValue()
                                if (!IMAGE_NAME.matches(name) || !names.add(name)) fail(Reason.INVALID_OUTPUT)
                            }
                            reader.endArray()
                        }
                        else -> fail(Reason.INVALID_OUTPUT)
                    }
                }
                reader.endObject()
                if (reader.peek() != JsonToken.END_DOCUMENT) fail(Reason.INVALID_OUTPUT)
                if (ok == false && seen == setOf("ok", "error")) fail(Reason.CONVERSION_FAILED)
                if (ok != true || seen != setOf("ok", "text", "images")) fail(Reason.INVALID_OUTPUT)
                if (!Files.isDirectory(output.toPath(), NOFOLLOW_LINKS)) fail(Reason.INVALID_OUTPUT)
                val images = names.map { name ->
                    File(output, name).also { image ->
                        if (!Files.isRegularFile(image.toPath(), NOFOLLOW_LINKS)) fail(Reason.INVALID_OUTPUT)
                    }
                }
                return DocxPreview(markdown ?: fail(Reason.INVALID_OUTPUT), images, workspace)
            }
        } catch (failure: DocxPreviewException) {
            throw failure
        } catch (_: IOException) {
            fail(Reason.INVALID_OUTPUT)
        } catch (_: IllegalStateException) {
            fail(Reason.INVALID_OUTPUT)
        }
    }

    private fun JsonReader.readStringValue(): String {
        if (peek() != JsonToken.STRING) fail(Reason.INVALID_OUTPUT)
        return nextString()
    }

    private fun fail(reason: Reason): Nothing = throw DocxPreviewException(reason)

    private companion object {
        const val MAX_INPUT_BYTES = 16 * 1024 * 1024
        const val MAX_OUTPUT_BYTES = 64 * 1024
        const val TIMEOUT_MS = 90_000L
        val IMAGE_NAME = Regex("image-[1-9][0-9]*\\.(png|jpg|jpeg|gif|bmp|webp|tif|tiff)")
    }
}

private fun removePreviewWorkspace(workspace: File) {
    val root = workspace.toPath()
    if (!Files.exists(root, NOFOLLOW_LINKS)) return
    Files.walk(root).use { paths ->
        paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
    }
}
