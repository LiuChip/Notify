package com.example.qqaihelper.tools

import android.util.JsonReader
import android.util.JsonToken
import com.example.qqaihelper.ai.LlmClient
import java.io.IOException
import java.io.StringReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

/** Generates reviewable source data for an unknown extension; it has no runner or approval capability. */
class ToolLearningAgent(
    private val repository: ToolRepository,
    private val llm: LlmClient,
    private val isThirdPartyToolAllowed: () -> Boolean,
) {
    suspend fun propose(extension: String, briefDescription: String): GeneratedToolDraft = withContext(Dispatchers.IO) {
        val normalized = normalizeExtension(extension)
        val summary = briefDescription.trim()
        require(summary.isNotEmpty() && summary.length <= MAX_SUMMARY_LENGTH &&
            summary.none { it.isISOControl() && it !in "\n\r\t" }) {
            "A short, plain description of the file is required"
        }
        check(isThirdPartyToolAllowed()) { "Generated tools are disabled" }
        check(repository.listByLru().none {
            it.status == ToolRepository.STATUS_NORMAL && normalized in it.extensions
        }) { "A normal tool already handles .$normalized" }

        currentCoroutineContext().ensureActive()
        val request = JSONObject()
            .put("extension", normalized)
            .put("brief_description", summary)
            .toString()
        val response = withTimeout(TIMEOUT_MS) {
            llm.complete(SYSTEM_PROMPT + proposalFormat(listOf(normalized)), request, TIMEOUT_MS)
        }
        val candidate = decode(response, normalized)

        currentCoroutineContext().ensureActive()
        check(isThirdPartyToolAllowed()) { "Generated tools are disabled" }
        check(repository.listByLru().none {
            it.status == ToolRepository.STATUS_NORMAL && normalized in it.extensions
        }) { "A normal tool became available while learning" }
        val tool = repository.create(
            name = candidate.name,
            extensions = listOf(normalized),
            description = candidate.description,
            source = candidate.source,
            builtin = false,
        )
        check(tool.status == ToolRepository.STATUS_PENDING)
        GeneratedToolDraft(tool)
    }

    private fun normalizeExtension(extension: String): String {
        val normalized = extension.trim().removePrefix(".").lowercase()
        require(EXTENSION_PATTERN.matches(normalized)) { "Invalid file extension" }
        return normalized
    }

    private data class Candidate(val name: String, val description: String, val source: String)

    private fun decode(response: String, extension: String): Candidate {
        require(response.length <= MAX_RESPONSE_LENGTH) { "Generated proposal is too large" }
        return try {
            JsonReader(StringReader(response)).use { reader ->
                val fields = mutableSetOf<String>()
                var name: String? = null
                var description: String? = null
                var source: String? = null
                var extensions: List<String>? = null
                reader.isLenient = false
                reader.beginObject()
                while (reader.hasNext()) {
                    val key = reader.nextName()
                    require(fields.add(key)) { "Duplicate generated field" }
                    when (key) {
                        "name" -> name = readBoundedString(reader, MAX_NAME_LENGTH)
                        "description" -> description = readBoundedString(reader, MAX_DESCRIPTION_LENGTH)
                        "source" -> source = readBoundedString(reader, ToolRepository.MAX_REVIEW_SOURCE_BYTES)
                        "extensions" -> {
                            require(reader.peek() == JsonToken.BEGIN_ARRAY) { "Invalid extension list" }
                            reader.beginArray()
                            val values = mutableListOf<String>()
                            while (reader.hasNext()) {
                                require(values.size < 2 && reader.peek() == JsonToken.STRING) { "Invalid extension list" }
                                values += reader.nextString().trim().removePrefix(".").lowercase()
                            }
                            reader.endArray()
                            extensions = values
                        }
                        else -> throw IllegalArgumentException("Unexpected generated field")
                    }
                }
                reader.endObject()
                require(reader.peek() == JsonToken.END_DOCUMENT) { "Trailing generated content" }
                require(fields == REQUIRED_FIELDS) { "Missing generated fields" }
                require(extensions == listOf(extension)) { "Generated extension must match the requested format" }
                val safeName = requireNotNull(name).trim()
                val safeDescription = requireNotNull(description).trim()
                val safeSource = requireNotNull(source)
                require(safeName.length in 3..MAX_NAME_LENGTH && safeName.none(Char::isISOControl))
                require(safeDescription.isNotBlank() && safeDescription.none(Char::isISOControl))
                require(safeSource.isNotBlank() && safeSource.none { it.isISOControl() && it !in "\n\r\t" })
                Candidate(safeName, safeDescription, safeSource)
            }
        } catch (error: IOException) {
            throw IllegalArgumentException("Invalid generated tool proposal", error)
        } catch (error: IllegalStateException) {
            throw IllegalArgumentException("Invalid generated tool proposal", error)
        }
    }

    private fun readBoundedString(reader: JsonReader, maxLength: Int): String {
        require(reader.peek() == JsonToken.STRING) { "Expected generated string" }
        val value = reader.nextString()
        require(value.length <= maxLength && value.toByteArray(Charsets.UTF_8).size <= maxLength) {
            "Generated field exceeds size limit"
        }
        return value
    }

    private companion object {
        const val TIMEOUT_MS = 90_000L
        const val MAX_SUMMARY_LENGTH = 500
        const val MAX_NAME_LENGTH = 80
        const val MAX_DESCRIPTION_LENGTH = 160
        const val MAX_RESPONSE_LENGTH = 70 * 1024
        val EXTENSION_PATTERN = Regex("[a-z0-9][a-z0-9+_-]{0,31}")
        val REQUIRED_FIELDS = setOf("name", "extensions", "description", "source")
        const val SYSTEM_PROMPT = "Propose a local document-to-Markdown parser for the requested extension. " +
            "Do not claim it was tested. "
    }
}

internal fun proposalFormat(extensions: List<String>): String {
    val formats = JSONArray(extensions)
    val example = JSONObject()
        .put("name", "Parser name")
        .put("extensions", formats)
        .put("description", "One line about the parser")
        .put("source", "import json, sys\npath = sys.argv[1]\n# Implement the parser here")
    return "Use a short name (3 to 80 UTF-8 bytes) and one short description (up to 160 UTF-8 bytes). " +
        "Keep the implementation concise. Omit comments, examples and explanations. " +
        "The input file extensions are $formats. The source must be a complete Python script encoded as " +
        "one JSON string with escaped newlines and quotes. Read only sys.argv[1] as the input file. " +
        "No network, shell, subprocesses, or unrelated files. Print one JSON object to stdout with ok, text and " +
        "images on success, or ok and error on failure. This proposal requires human review before execution.\n" +
        "Return only a JSON object. Keep extensions exactly as shown. Replace name, description and source " +
        "with your proposal. No Markdown fences. Start with { and end with }.\n" +
        example.toString()
}
