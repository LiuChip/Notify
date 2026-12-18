package com.example.qqaihelper.tools

import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.net.URI
import java.net.URL
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.util.zip.ZipFile
import javax.net.ssl.HttpsURLConnection
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Imports user-supplied tool bundles as pending metadata; this class never executes source code. */
class ToolImporter(
    private val policy: ThirdPartyToolPolicy,
    private val repository: ToolRepository,
    private val stagingDirectory: File,
    private val openUri: (Uri) -> InputStream?,
    private val openHttps: (URL) -> HttpsURLConnection = { url ->
        url.openConnection() as? HttpsURLConnection
            ?: throw IllegalArgumentException("HTTPS connection unavailable")
    },
) {
    fun importFromUri(uri: Uri): ToolRepository.Tool {
        requireImportEnabled()
        return importArchive { openUri(uri) ?: throw IllegalArgumentException("Could not open tool package") }
    }

    fun importFromUrl(rawUrl: String): ToolRepository.Tool {
        requireImportEnabled()
        val url = parseHttpsUrl(rawUrl)
        val connection = openHttps(url)
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = CONNECT_TIMEOUT_MILLIS
            connection.readTimeout = READ_TIMEOUT_MILLIS
            connection.useCaches = false
            connection.requestMethod = "GET"
            connection.setRequestProperty("Accept", "application/zip, application/octet-stream")
            require(connection.responseCode == HTTP_OK) { "Tool URL must return HTTP 200 without redirects" }
            require(connection.url.protocol.equals("https", ignoreCase = true) &&
                connection.url.host.equals(url.host, ignoreCase = true)) {
                "Tool URL changed origin or protocol"
            }
            val contentLength = connection.contentLengthLong
            require(contentLength < 0L || contentLength <= MAX_PACKAGE_BYTES) {
                "Tool package exceeds 1 MiB limit"
            }
            return importArchive { connection.inputStream }
        } finally {
            connection.disconnect()
        }
    }

    /** Agent-mediated external packages use the same global opt-in and archive validator. */
    fun importFromAgent(openInput: () -> InputStream): ToolRepository.Tool = importArchive(openInput)

    private fun importArchive(openInput: () -> InputStream): ToolRepository.Tool {
        requireImportEnabled()
        val staged = createStagingFile()
        try {
            openInput().use { input -> copyPackageBounded(input, staged) }
            val manifest = parseArchive(staged)
            // Delete the network/SAF staging copy before committing metadata and source.
            Files.delete(staged.toPath())
            check(policy.isEnabled()) { "Third-party tool imports are disabled" }
            return repository.create(
                name = manifest.name,
                extensions = manifest.extensions,
                description = manifest.description,
                source = manifest.source,
                builtin = false,
            )
        } finally {
            if (Files.exists(staged.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                Files.delete(staged.toPath())
            }
        }
    }

    private fun requireImportEnabled() {
        check(policy.isEnabled()) { "Third-party tool imports are disabled" }
    }

    private fun createStagingFile(): File {
        val configuredPath = stagingDirectory.absoluteFile.toPath().normalize()
        require(!Files.isSymbolicLink(configuredPath)) { "Tool staging directory must not be a symbolic link" }
        val root = configuredPath.toFile().canonicalFile
        if (!root.exists()) require(root.mkdirs()) { "Could not create private tool staging directory" }
        require(Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            "Tool staging path is not a private directory"
        }
        return File.createTempFile("tool-import-", ".zip", root).apply {
            setExecutable(false, false)
            require(canonicalFile.parentFile == root && Files.isRegularFile(toPath(), LinkOption.NOFOLLOW_LINKS)) {
                "Could not create private tool staging file"
            }
        }
    }

    private fun copyPackageBounded(input: InputStream, destination: File) {
        Files.newOutputStream(
            destination.toPath(),
            StandardOpenOption.WRITE,
            StandardOpenOption.TRUNCATE_EXISTING,
            LinkOption.NOFOLLOW_LINKS,
        ).use { output ->
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            var total = 0L
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                require(total <= MAX_PACKAGE_BYTES) { "Tool package exceeds 1 MiB limit" }
                output.write(buffer, 0, count)
            }
            require(total > 0L) { "Tool package is empty" }
        }
    }

    private fun parseArchive(file: File): Manifest {
        val entries = LinkedHashMap<String, ByteArray>()
        var expandedBytes = 0L
        try {
            ZipFile(file).use { archive ->
                val enumeration = archive.entries()
                while (enumeration.hasMoreElements()) {
                    val entry = enumeration.nextElement()
                    require(!entry.isDirectory) { "Tool package must not contain directories" }
                    val entryName = entry.name
                    require(entryName == MANIFEST_ENTRY || isSafeScriptName(entryName)) {
                        "Tool package contains an unsafe path or unexpected entry"
                    }
                    require(entryName !in entries) { "Tool package contains duplicate entries" }
                    require(entries.size < REQUIRED_ENTRY_COUNT) { "Tool package contains unexpected entries" }
                    val perEntryLimit = if (entryName == MANIFEST_ENTRY) MAX_MANIFEST_BYTES else MAX_PACKAGE_BYTES.toInt()
                    val bytes = archive.getInputStream(entry).use { readEntryBounded(it, perEntryLimit) }
                    expandedBytes += bytes.size
                    require(expandedBytes <= MAX_PACKAGE_BYTES) { "Expanded tool package exceeds 1 MiB limit" }
                    entries[entryName] = bytes
                }
            }
        } catch (error: IllegalArgumentException) {
            throw error
        } catch (error: Exception) {
            throw IllegalArgumentException("Invalid tool package archive", error)
        }
        require(entries.size == REQUIRED_ENTRY_COUNT && MANIFEST_ENTRY in entries) {
            "Tool package must contain manifest.json and one script"
        }

        val jsonText = decodeUtf8(checkNotNull(entries[MANIFEST_ENTRY]), "Invalid tool manifest encoding")
        val json = try {
            JSONObject(jsonText)
        } catch (error: JSONException) {
            throw IllegalArgumentException("Invalid tool manifest JSON", error)
        }
        val name = requiredText(json, "name", MAX_NAME_LENGTH)
        val description = requiredText(json, "description", MAX_DESCRIPTION_LENGTH)
        val scriptName = requiredText(json, "script", MAX_SCRIPT_NAME_LENGTH)
        require(isSafeScriptName(scriptName)) { "Manifest script must be a root-level .py file" }

        val rawExtensions = json.optJSONArray("extensions")
            ?: throw IllegalArgumentException("Tool manifest requires extensions")
        require(rawExtensions.length() in 1..MAX_EXTENSIONS) { "Tool manifest has an invalid extensions list" }
        val extensions = (0 until rawExtensions.length()).map { index ->
            val raw = rawExtensions.opt(index) as? String
                ?: throw IllegalArgumentException("Tool extensions must be strings")
            val normalized = raw.trim().removePrefix(".").lowercase()
            require(normalized.matches(EXTENSION_PATTERN)) { "Invalid tool extension" }
            normalized
        }
        require(extensions.distinct().size == extensions.size) { "Tool extensions must be unique" }

        val sourceBytes = entries[scriptName]
            ?: throw IllegalArgumentException("Manifest script is missing from the package")
        val source = decodeUtf8(sourceBytes, "Tool source is not valid UTF-8")
        require(source.isNotBlank() && source.none { it.isISOControl() && it !in "\n\r\t" }) {
            "Tool source cannot be displayed safely"
        }
        require(name.none(Char::isISOControl) && description.none { it.isISOControl() && it !in "\n\r\t" }) {
            "Tool manifest text contains unsupported control characters"
        }
        return Manifest(name.trim(), extensions, description.trim(), source)
    }

    private fun readEntryBounded(input: InputStream, limit: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        var total = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= limit) { "Tool package entry exceeds its size limit" }
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private fun requiredText(json: JSONObject, field: String, maxLength: Int): String {
        val value = json.opt(field) as? String
            ?: throw IllegalArgumentException("Tool manifest requires $field")
        val trimmed = value.trim()
        require(trimmed.isNotEmpty() && trimmed.length <= maxLength) { "Invalid tool manifest field: $field" }
        return trimmed
    }

    private fun decodeUtf8(bytes: ByteArray, errorMessage: String): String = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (error: Exception) {
        throw IllegalArgumentException(errorMessage, error)
    }

    private fun parseHttpsUrl(rawUrl: String): URL {
        val parsed = try {
            URI(rawUrl.trim())
        } catch (error: Exception) {
            throw IllegalArgumentException("Invalid tool URL", error)
        }
        require(parsed.scheme.equals("https", ignoreCase = true) && !parsed.host.isNullOrBlank() &&
            parsed.rawUserInfo == null && parsed.rawFragment == null) {
            "Tool URL must use HTTPS and must not contain credentials or a fragment"
        }
        return try {
            parsed.toURL()
        } catch (error: Exception) {
            throw IllegalArgumentException("Invalid tool URL", error)
        }
    }

    private fun isSafeScriptName(value: String): Boolean =
        value.matches(SCRIPT_NAME_PATTERN) && !value.contains("..") &&
            !value.contains('/') && !value.contains('\\') && value.endsWith(".py")

    private data class Manifest(
        val name: String,
        val extensions: List<String>,
        val description: String,
        val source: String,
    )

    private companion object {
        const val MANIFEST_ENTRY = "manifest.json"
        const val REQUIRED_ENTRY_COUNT = 2
        const val MAX_PACKAGE_BYTES = 1024L * 1024L
        const val MAX_MANIFEST_BYTES = 16 * 1024
        const val MAX_NAME_LENGTH = 120
        const val MAX_DESCRIPTION_LENGTH = 500
        const val MAX_SCRIPT_NAME_LENGTH = 80
        const val MAX_EXTENSIONS = 16
        const val CONNECT_TIMEOUT_MILLIS = 10_000
        const val READ_TIMEOUT_MILLIS = 15_000
        const val HTTP_OK = 200
        const val COPY_BUFFER_BYTES = 8192
        val SCRIPT_NAME_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,74}\\.py")
        val EXTENSION_PATTERN = Regex("[a-z0-9][a-z0-9+_-]{0,31}")
    }
}
