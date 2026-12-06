package com.example.qqaihelper.tools

/** Prompt-facing projection of the usable tool catalog. */
class ToolCatalogProvider(private val repository: ToolRepository) {
    fun catalogDescriptions(): List<String> = repository.catalogDescriptions()
}
