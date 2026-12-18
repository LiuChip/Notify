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
import java.security.MessageDigest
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

data class PdfChunk internal constructor(
    val index: Int,
    val startPage: Int,
    val endPage: Int,
    val file: File,
    val text: String,
    val pageTexts: List<String> = text.split("\n\n")
)

class DocxPreview internal constructor(
    val markdown: String,
    val images: List<File>,
    private val workspace: File,
    val chunks: List<PdfChunk> = emptyList()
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

        fun forExtension(extension: String?): DocumentFormat? =
            entries.firstOrNull { it.extension.equals(extension?.removePrefix(".").orEmpty(), ignoreCase = true) }

        fun extensionFromDisplayName(displayName: String?): String? {
            val basename = displayName?.substringAfterLast('/')?.substringAfterLast('\\') ?: return null
            val extension = basename.substringAfterLast('.', "").trim().lowercase()
            return extension.takeIf { it.matches(Regex("[a-z0-9][a-z0-9+_-]{0,31}")) }
        }
    }
}

/** Produces a local preview; the caller owns it and closes it after use. */
class DocxDocumentAdapter(
    private val previewRoot: File,
    private val script: File,
    private val runner: PythonRunner,
    private val format: DocumentFormat = DocumentFormat.DOCX,
    private val inputExtension: String = format.extension,
    private val toolId: Long? = null,
    private val recovery: ToolRecovery? = null,
    private val ensureExecutionAllowed: () -> Unit = {},
) {
    init {
        require((toolId == null) == (recovery == null)) { "toolId and recovery must be provided together" }
        require(inputExtension.matches(Regex("[a-z0-9][a-z0-9+_-]{0,31}"))) { "Invalid input extension" }
    }

    suspend fun parse(resolver: ContentResolver, uri: Uri): DocxPreview {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) fail(Reason.IO_FAILURE)
        return parse {
            try { resolver.openInputStream(uri) ?: fail(Reason.IO_FAILURE) }
            catch (_: SecurityException) { fail(Reason.IO_FAILURE) }
        }
    }

    suspend fun parse(openInput: () -> InputStream): DocxPreview {
        var workspace: File? = null
        try {
            return withContext(Dispatchers.IO) {
                Files.createDirectories(previewRoot.toPath())
                val job = Files.createTempDirectory(previewRoot.toPath(), "${inputExtension}-").toFile()
                workspace = job
                val input = File(job, "input.${inputExtension}")
                try {
                    ensureExecutionAllowed()
                    copyInput(openInput, input)
                    val output = Files.createDirectory(File(job, "images").toPath()).toFile()
                    ensureExecutionAllowed()
                    val stdout = try {
                        when (val result = runner.run(listOf("python3", script.absolutePath, input.absolutePath, output.absolutePath), TIMEOUT_MS)) {
                            is PythonResult.Completed -> { if (result.exitCode != 0) fail(Reason.CONVERSION_FAILED); result.stdout }
                            PythonResult.Unavailable -> fail(Reason.RUNTIME_UNAVAILABLE)
                            PythonResult.TimedOut -> fail(Reason.TIMED_OUT)
                            PythonResult.OutputLimitExceeded -> fail(Reason.OUTPUT_TOO_LARGE)
                        }
                    } catch (failure: DocxPreviewException) {
                        recordFailure()
                        throw failure
                    }
                    try {
                        currentCoroutineContext().ensureActive()
                        decode(stdout, output, job).also {
                            currentCoroutineContext().ensureActive()
                            recovery?.recordSuccess(requireNotNull(toolId))
                        }
                    } catch (failure: DocxPreviewException) {
                        recordFailure()
                        throw failure
                    }
                } finally { Files.deleteIfExists(input.toPath()) }
            }
        } catch (failure: Throwable) {
            workspace?.let { job ->
                withContext(NonCancellable + Dispatchers.IO) {
                    try { removePreviewWorkspace(job) } catch (cleanup: IOException) { failure.addSuppressed(cleanup) }
                }
            }
            if (failure is IOException && failure !is DocxPreviewException && failure !is DocumentToolUnavailableException) {
                throw DocxPreviewException(Reason.IO_FAILURE).also { it.initCause(failure) }
            }
            throw failure
        }
    }

    private fun recordFailure() {
        recovery?.recordFailure(requireNotNull(toolId), ToolRecovery.FailureReason.EXECUTION_FAILED)
    }

    private suspend fun copyInput(openInput: () -> InputStream, input: File) {
        openInput().use { source -> input.outputStream().use { destination ->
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
        } }
    }

    private fun decode(stdout: String, output: File, workspace: File): DocxPreview {
        if (stdout.toByteArray(Charsets.UTF_8).size > MAX_OUTPUT_BYTES) fail(Reason.OUTPUT_TOO_LARGE)
        try {
            JsonReader(StringReader(stdout)).use { reader ->
                val seen = mutableSetOf<String>()
                var ok: Boolean? = null
                var text: String? = null
                var manifest: String? = null
                val images = linkedSetOf<String>()
                reader.beginObject()
                while (reader.hasNext()) {
                    val key = reader.nextName()
                    if (!seen.add(key)) fail(Reason.INVALID_OUTPUT)
                    when (key) {
                        "ok" -> ok = reader.nextBoolean()
                        "text" -> text = reader.readStringValue()
                        "manifest" -> manifest = reader.readStringValue()
                        "error" -> reader.readStringValue()
                        "images" -> { reader.beginArray(); while (reader.hasNext()) {
                            val name = reader.readStringValue()
                            if (!IMAGE_NAME.matches(name) || !images.add(name)) fail(Reason.INVALID_OUTPUT)
                        }; reader.endArray() }
                        else -> fail(Reason.INVALID_OUTPUT)
                    }
                }
                reader.endObject()
                if (reader.peek() != JsonToken.END_DOCUMENT) fail(Reason.INVALID_OUTPUT)
                if (ok == false && seen == setOf("ok", "error")) fail(Reason.CONVERSION_FAILED)
                if (format == DocumentFormat.PDF) {
                    if (ok != true || seen != setOf("ok", "manifest") || manifest != "manifest.json") fail(Reason.INVALID_OUTPUT)
                    if (images.isNotEmpty()) fail(Reason.INVALID_OUTPUT)
                    val chunks = readManifest(output)
                    val markdown = chunks.joinToString("\n\n") { "## Page ${it.startPage}${if (it.endPage == it.startPage) "" else "–${it.endPage}"}\n\n${it.text}" }
                    return DocxPreview(markdown, emptyList(), workspace, chunks)
                }
                if (ok != true || seen != setOf("ok", "text", "images")) fail(Reason.INVALID_OUTPUT)
                if (!Files.isDirectory(output.toPath(), NOFOLLOW_LINKS)) fail(Reason.INVALID_OUTPUT)
                val validatedImages = images.map { name -> File(output, name).also { if (!Files.isRegularFile(it.toPath(), NOFOLLOW_LINKS)) fail(Reason.INVALID_OUTPUT) } }
                return DocxPreview(text ?: fail(Reason.INVALID_OUTPUT), validatedImages, workspace)
            }
        } catch (failure: DocxPreviewException) { throw failure }
        catch (_: IOException) { fail(Reason.INVALID_OUTPUT) }
        catch (_: IllegalStateException) { fail(Reason.INVALID_OUTPUT) }
    }

    private fun readManifest(output: File): List<PdfChunk> {
        if (!Files.isDirectory(output.toPath(), NOFOLLOW_LINKS)) fail(Reason.INVALID_OUTPUT)
        val manifest = File(output, "manifest.json")
        if (!Files.isRegularFile(manifest.toPath(), NOFOLLOW_LINKS) || manifest.length() > MAX_MANIFEST_BYTES) fail(Reason.INVALID_OUTPUT)
        var version: Int? = null
        var totalPages: Int? = null
        val metadata = mutableListOf<ChunkMetadata>()
        JsonReader(manifest.reader(Charsets.UTF_8)).use { reader ->
            reader.beginObject()
            val keys = mutableSetOf<String>()
            while (reader.hasNext()) {
                val key = reader.nextName()
                if (!keys.add(key)) fail(Reason.INVALID_OUTPUT)
                when (key) {
                    "version" -> version = reader.nextInt()
                    "pages" -> totalPages = reader.nextInt()
                    "chunks" -> { reader.beginArray(); while (reader.hasNext()) {
                        if (metadata.size >= MAX_CHUNKS) fail(Reason.INVALID_OUTPUT)
                        var index: Int? = null; var start: Int? = null; var end: Int? = null
                        var file: String? = null; var bytes: Int? = null; var hash: String? = null
                        reader.beginObject(); val fields = mutableSetOf<String>()
                        while (reader.hasNext()) {
                            val field = reader.nextName(); if (!fields.add(field)) fail(Reason.INVALID_OUTPUT)
                            when (field) {
                                "index" -> index = reader.nextInt()
                                "startPage" -> start = reader.nextInt()
                                "endPage" -> end = reader.nextInt()
                                "file" -> file = reader.readStringValue()
                                "bytes" -> bytes = reader.nextInt()
                                "sha256" -> hash = reader.readStringValue()
                                else -> fail(Reason.INVALID_OUTPUT)
                            }
                        }
                        reader.endObject()
                        if (fields != setOf("index", "startPage", "endPage", "file", "bytes", "sha256")) fail(Reason.INVALID_OUTPUT)
                        metadata.add(ChunkMetadata(index!!, start!!, end!!, file!!, bytes!!, hash!!))
                    }; reader.endArray() }
                    else -> fail(Reason.INVALID_OUTPUT)
                }
            }
            reader.endObject()
            if (reader.peek() != JsonToken.END_DOCUMENT || keys != setOf("version", "pages", "chunks")) fail(Reason.INVALID_OUTPUT)
        }
        if (version != 1 || totalPages == null || totalPages !in 1..MAX_PAGES || metadata.isEmpty()) fail(Reason.INVALID_OUTPUT)
        var expectedPage = 1
        var aggregateBytes = 0L
        val seenNames = metadata.map { it.file }.toSet()
        if (seenNames.size != metadata.size || Files.list(output.toPath()).use { paths ->
                paths.anyMatch { path -> path.fileName.toString() != "manifest.json" && path.fileName.toString() !in seenNames }
            }) fail(Reason.INVALID_OUTPUT)
        val chunks = metadata.mapIndexed { offset, item ->
            val expectedName = "chunk-${(offset + 1).toString().padStart(4, '0')}.json"
            if (item.index != offset + 1 || item.startPage != expectedPage || item.endPage < item.startPage ||
                item.endPage > totalPages!! || item.file != expectedName || item.bytes !in 1..MAX_CHUNK_BYTES ||
                !HASH.matches(item.sha256)) fail(Reason.INVALID_OUTPUT)
            expectedPage = item.endPage + 1
            aggregateBytes += item.bytes
            if (aggregateBytes > MAX_TOTAL_CHUNK_BYTES) fail(Reason.OUTPUT_TOO_LARGE)
            val chunkFile = File(output, item.file)
            if (!Files.isRegularFile(chunkFile.toPath(), NOFOLLOW_LINKS) || chunkFile.length() != item.bytes.toLong()) fail(Reason.INVALID_OUTPUT)
            val bytes = Files.readAllBytes(chunkFile.toPath())
            val actualHash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            if (actualHash != item.sha256) fail(Reason.INVALID_OUTPUT)
            var pageNumber = item.startPage
            val pageTexts = mutableListOf<String>()
            JsonReader(StringReader(String(bytes, Charsets.UTF_8))).use { reader ->
                reader.beginObject(); if (reader.nextName() != "pages") fail(Reason.INVALID_OUTPUT)
                reader.beginArray()
                while (reader.hasNext()) {
                    reader.beginObject()
                    if (reader.nextName() != "number") fail(Reason.INVALID_OUTPUT)
                    val number = reader.nextInt()
                    if (number != pageNumber) fail(Reason.INVALID_OUTPUT)
                    if (reader.nextName() != "text") fail(Reason.INVALID_OUTPUT)
                    pageTexts.add(reader.readStringValue())
                    if (reader.hasNext()) fail(Reason.INVALID_OUTPUT)
                    reader.endObject(); pageNumber++
                }
                reader.endArray(); reader.endObject()
                if (reader.peek() != JsonToken.END_DOCUMENT) fail(Reason.INVALID_OUTPUT)
            }
            if (pageTexts.size != item.endPage - item.startPage + 1) fail(Reason.INVALID_OUTPUT)
            PdfChunk(item.index, item.startPage, item.endPage, chunkFile, pageTexts.joinToString("\n\n"), pageTexts.toList())
        }
        if (expectedPage - 1 != totalPages) fail(Reason.INVALID_OUTPUT)
        return chunks
    }

    private data class ChunkMetadata(val index: Int, val startPage: Int, val endPage: Int, val file: String, val bytes: Int, val sha256: String)
    private fun JsonReader.readStringValue(): String { if (peek() != JsonToken.STRING) fail(Reason.INVALID_OUTPUT); return nextString() }
    private fun fail(reason: Reason): Nothing = throw DocxPreviewException(reason)

    private companion object {
        const val MAX_INPUT_BYTES = 16 * 1024 * 1024
        const val MAX_OUTPUT_BYTES = 64 * 1024
        const val MAX_MANIFEST_BYTES = 16 * 1024
        const val MAX_CHUNK_BYTES = 48 * 1024
        const val MAX_CHUNKS = 100
        const val MAX_TOTAL_CHUNK_BYTES = 4 * 1024 * 1024L
        const val MAX_PAGES = 100
        const val TIMEOUT_MS = 90_000L
        val HASH = Regex("[0-9a-f]{64}")
        val IMAGE_NAME = Regex("image-[1-9][0-9]*\\.(png|jpg|jpeg|gif|bmp|webp|tif|tiff)")
    }
}

private fun removePreviewWorkspace(workspace: File) {
    val root = workspace.toPath()
    if (!Files.exists(root, NOFOLLOW_LINKS)) return
    Files.walk(root).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } }
}
