package com.example.qqaihelper.tools

import android.util.JsonReader
import android.util.JsonToken
import com.example.qqaihelper.ai.LlmClient
import java.io.File
import java.io.StringReader
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

/** Proposes a replacement document converter. This adapter cannot approve or run tools. */
class RelearnToolAgent(
    private val repository: ToolRepository,
    private val toolsDirectory: File,
    private val llm: LlmClient,
    private val isThirdPartyToolAllowed: () -> Boolean,
) {
    enum class FailureReason(internal val promptValue: String) {
        REPEATED_CONVERSION_FAILURE("repeated_conversion_failure"),
        SAMPLE_MISMATCH("sample_mismatch"),
    }

    /** IDs/metadata that let the caller display the original and pending source side by side. */
    data class Proposal(val previousToolId: Long, val pendingTool: ToolRepository.Tool)

    suspend fun relearn(staleToolId: Long, reason: FailureReason): Proposal = withContext(Dispatchers.IO) {
        check(isThirdPartyToolAllowed()) { "Generated tools are disabled" }
        val old = repository.get(staleToolId) ?: throw NoSuchElementException("Unknown tool: $staleToolId")
        require(old.status == ToolRepository.STATUS_STALE) { "Only stale tools can be relearned" }
        require(old.extensions.isNotEmpty() && old.extensions.all { it in DOCUMENT_EXTENSIONS }) {
            "Only supported document conversions can be relearned"
        }
        val root = toolsDirectory.canonicalFile
        val source = File(root, "${old.id}.py")
        require(source.path == old.scriptPath && source.canonicalFile == source && source.isFile) {
            "Original source is unavailable in private tool storage"
        }
        val digest = MessageDigest.getInstance("SHA-256")
        var bytes = 0
        source.inputStream().buffered().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                bytes += count
                require(bytes <= MAX_SOURCE_LENGTH) { "Original source exceeds the proposal size limit" }
                digest.update(buffer, 0, count)
            }
        }
        val summary = JSONObject()
            .put("bytes", bytes)
            .put("sha256", digest.digest().joinToString("") { "%02x".format(it) })
        val request = JSONObject()
            .put("extensions", JSONArray(old.extensions))
            .put("source_summary", summary)
            .put("failure_reason", reason.promptValue)
        val response = withTimeout(TIMEOUT_MS) { llm.complete(SYSTEM, request.toString(), TIMEOUT_MS) }
        val candidate = try {
            decode(response, old.extensions)
        } catch (_: java.io.IOException) {
            throw IllegalArgumentException("Invalid generated tool proposal")
        } catch (_: IllegalStateException) {
            throw IllegalArgumentException("Invalid generated tool proposal")
        }
        check(isThirdPartyToolAllowed()) { "Generated tools are disabled" }
        val latest = repository.get(staleToolId)
        check(latest?.status == ToolRepository.STATUS_STALE && latest.scriptPath == old.scriptPath &&
            latest.extensions == old.extensions) { "Original tool changed while relearning" }
        currentCoroutineContext().ensureActive()
        Proposal(old.id, repository.create(candidate.name, old.extensions, candidate.description, candidate.source, builtin = false))
    }

    private data class Candidate(val name: String, val description: String, val source: String)

    private fun decode(response: String, extensions: List<String>): Candidate {
        require(response.length <= MAX_SOURCE_LENGTH) { "Generated response exceeds the proposal size limit" }
        return JsonReader(StringReader(response)).use { reader ->
            val fields = mutableMapOf<String, String>()
            var actualExtensions: List<String>? = null
            reader.beginObject()
            while (reader.hasNext()) {
                when (val key = reader.nextName()) {
                    "name", "description", "source" -> {
                        require(key !in fields && reader.peek() == JsonToken.STRING) { "Invalid generated field" }
                        fields[key] = reader.nextString()
                    }
                    "extensions" -> {
                        require(actualExtensions == null) { "Duplicate extensions" }
                        actualExtensions = buildList {
                            reader.beginArray()
                            while (reader.hasNext()) {
                                require(reader.peek() == JsonToken.STRING) { "Invalid generated extension" }
                                add(reader.nextString())
                            }
                            reader.endArray()
                        }
                    }
                    else -> throw IllegalArgumentException("Unexpected generated field")
                }
            }
            reader.endObject()
            require(reader.peek() == JsonToken.END_DOCUMENT) { "Expected one generated JSON object" }
            require(actualExtensions?.size == extensions.size && actualExtensions.toSet() == extensions.toSet()) {
                "Replacement must preserve the original document extensions"
            }
            fun requiredField(key: String) = requireNotNull(fields[key]?.takeIf(String::isNotBlank)) {
                "Generated $key is required"
            }
            val name = requiredField("name").trim()
            val description = requiredField("description").trim()
            require(name.length <= 100 && name.none(Char::isISOControl)) { "Invalid generated name" }
            require(description.length <= 240 && description.none(Char::isISOControl)) { "Invalid generated description" }
            Candidate(name, description, requiredField("source"))
        }
    }

    private companion object {
        const val TIMEOUT_MS = 90_000L
        const val MAX_SOURCE_LENGTH = 64 * 1024
        val DOCUMENT_EXTENSIONS = setOf("txt", "md", "csv", "tsv", "rtf", "doc", "docx", "odt", "pdf", "xls", "xlsx", "ods", "ppt", "pptx", "odp", "epub")
        const val SYSTEM = "Propose Python source for benign local document-to-Markdown conversion only. " +
            "Read only the supplied document and return conversion output; no network, subprocesses, or unrelated file access. " +
            "Standard output must be JSON with ok, text and images on success, or ok and error on failure. " +
            "Return one JSON object with name, extensions, a one-line description and source. " +
            "Use exactly the requested extensions. Do not return paths, commands or tool calls. " +
            "The source summary is a fingerprint, not source code. The resulting proposal requires human review."
    }
}
