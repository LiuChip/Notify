package com.example.qqaihelper.tools

import android.content.res.AssetManager
import com.example.qqaihelper.agent.PythonResult
import com.example.qqaihelper.agent.PythonRunner
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** Installs only APK-owned files into private tool storage. */
internal object BuiltInDocxHealthSample {
    fun install(assets: AssetManager, root: File, repository: ToolRepository): File {
        val directory = Files.createDirectories(root.canonicalFile.toPath())
        val script = BuiltInDocxScript(directory.toFile(), assets).install()
        val sample = directory.resolve("docx_health_sample.docx")
        val digest = assets.open("tools/docx_expected.sha256").bufferedReader().use { it.readText().trim() }
        val staging = Files.createTempFile(directory, "docx-health-", ".tmp")
        try {
            assets.open("tools/${sample.fileName}").use { Files.copy(it, staging, REPLACE_EXISTING) }
            Files.move(staging, sample, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(staging)
        }
        repository.registerDocxHealthSample(script, sample.toFile(), digest)
        return script
    }

    suspend fun run(cache: File, script: File, sample: File, runner: PythonRunner): PythonResult {
        val job = Files.createTempDirectory(cache.toPath(), "docx-health-")
        try {
            val input = job.resolve("sample.docx")
            Files.copy(sample.toPath(), input)
            val output = Files.createDirectory(job.resolve("images"))
            return runner.run(listOf("python3", script.absolutePath, input.toString(), output.toString()), 90_000L)
        } finally {
            Files.walk(job).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }
    }
}
