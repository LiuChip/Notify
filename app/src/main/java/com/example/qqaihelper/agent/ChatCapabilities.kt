package com.example.qqaihelper.agent

import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.security.CapabilityPolicy
import java.time.DateTimeException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

/** A local approval is for one exact action only. There is deliberately no model-facing approval API. */
internal class ChatCapabilities(
    val graph: AppGraph,
    val space: ChatWorkspace,
    val policy: ChatToolPolicy,
    private val requestReview: (suspend (ScheduleReview) -> Boolean)?,
    private val requestApproval: suspend (String, String) -> Boolean,
) {
    constructor(
        graph: AppGraph, space: ChatWorkspace, policy: ChatToolPolicy,
        requestApproval: suspend (String, String) -> Boolean,
    ) : this(graph, space, policy, null, requestApproval)

    private val declined = mutableSetOf<String>()
    private val declinedFiles = mutableSetOf<String>()

    fun fileDeclined(name: String) = name in declinedFiles
    fun writeDeclined() = "write_file" in declined

    suspend fun approve(
        name: String, title: String, summary: String, inputFile: String? = null,
        related: Set<String> = emptySet(), review: ScheduleReview? = null,
    ): Boolean {
        policy.require(name, RunPhase.CHAT)
        if (name in declined || related.any { it in declined } || (inputFile != null && fileDeclined(inputFile))) return false
        val approved = if (review != null && requestReview != null) requestReview(review) else requestApproval(title, summary)
        if (!approved) {
            declined.addAll(related)
            if (name in CapabilityPolicy.PACKAGE_CHANGES) declined.addAll(CapabilityPolicy.PACKAGE_CHANGES)
            else declined.add(name)
            if (inputFile != null) declinedFiles.add(inputFile)
            return false
        }
        currentCoroutineContext().ensureActive()
        policy.require(name, RunPhase.CHAT)
        return true
    }

    fun tools(): List<AgentTool> = fileTools() + scheduleTools() + reminderTools() + availabilityTools() + packageTools() + runtimeTools()

    private fun fileTools() = listOf(
        function("list_files", "列出当前对话工作区的文件和字节数。只能操作用户选入或本对话创建的文件。") {
            val files = space.files()
            receipt("ok", "工作区有 ${files.size} 个文件。")
                .put("files", JSONArray(files.map { file -> JSONObject().put("name", file.name).put("bytes", file.length()) }))
        },
        function("read_file", "读取当前对话工作区的 UTF-8 文字文件（最多 8 KiB），文档请使用 run_tool。", field("name")) {
            val name = it.getString("name")
            if (fileDeclined(name)) return@function declined()
            receipt("ok", "已读取：$name。").put("text", space.text(name))
        },
        function("write_file", "经用户确认后在当前对话工作区创建或覆盖一个 UTF-8 文件。", field("name"), field("content")) {
            val name = it.getString("name")
            val text = it.getString("content")
            require(text.toByteArray().size <= 8192)
            val exists = space.file(name).exists()
            if (!approve("write_file", if (exists) "覆盖工作区文件？" else "新建工作区文件？", "$name\n\n$text")) {
                return@function declined()
            }
            space.save(name, text.byteInputStream(), replace = exists)
            receipt("written", "已写入工作区：$name。")
        },
    )
}

internal fun receipt(status: String, message: String): JSONObject = JSONObject().put("status", status).put("message", message)
internal fun declined() = receipt("declined", "用户未授权，未执行。请勿再次尝试。")
internal fun unavailable(message: String) = receipt("unavailable", message)
internal fun JSONObject.optional(key: String) = if (has(key)) getString(key) else null

internal data class Field(
    val key: String, val required: Boolean, val type: String, val hint: String,
    val items: JSONObject? = null,
)
internal fun field(key: String, hint: String = "", required: Boolean = true, type: String = "string") =
    Field(key, required, type, hint)
internal fun id(key: String) = field(key, type = "integer")

/** Generate and enforce the same schema. Android JSONObject getters alone coerce strings and booleans. */
internal fun function(
    name: String, description: String, vararg fields: Field, action: suspend (JSONObject) -> JSONObject,
): AgentTool = object : AgentTool {
    override val name = name
    override val description = description
    override val arguments = JSONObject().put("type", "object").put("additionalProperties", false)
        .put("required", JSONArray(fields.filter { it.required }.map { it.key }))
        .put("properties", JSONObject().apply {
            fields.forEach { f ->
                put(f.key, JSONObject().put("type", f.type).apply {
                    if (f.hint.isNotBlank()) put("description", f.hint)
                    if (f.type == "integer") put("minimum", 1)
                    f.items?.let { put("items", it).put("minItems", 1) }
                })
            }
        }).toString()

    override suspend fun execute(args: JSONObject): JSONObject = try {
        require(args.keys().asSequence().all { key -> fields.any { it.key == key } })
        for (f in fields) {
            if (!args.has(f.key) && !f.required) continue
            val value = args.opt(f.key)
            when (f.type) {
                "integer" -> require(value is Number && value.toDouble() in 1.0..9007199254740991.0 &&
                    value.toLong().toDouble() == value.toDouble())
                "boolean" -> require(value is Boolean)
                "array" -> require(value is JSONArray && f.items != null && ChatToolSchema.accepts(arguments, args))
                else -> require(value is String && value.length <= 8192 && '\u0000' !in value)
            }
        }
        action(args)
    } catch (_: IllegalArgumentException) {
        receipt("invalid_arguments", "参数、文件格式或大小不符合工具要求，未执行。")
    } catch (_: DateTimeException) {
        receipt("invalid_arguments", "请检查日期与时间，未执行。")
    }
}
