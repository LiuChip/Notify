package com.example.qqaihelper.agent

import com.example.qqaihelper.tools.DocumentFormat
import com.example.qqaihelper.tools.DocxPreviewException
import com.example.qqaihelper.tools.ToolRepository
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

private const val CONTRACT = "Python 3 脚本：sys.argv[1] 是输入文件路径，[2] 是输出目录；stdout 只能打印 JSON {\"ok\":true,\"text\":\"解析内容\",\"images\":[]}。不得联网或访问其他路径。第三方库先用 install_dependency 安装，并在说明中注明依赖。"

internal fun ChatCapabilities.packageTools(): List<AgentTool> {
    val repository = graph.toolRepository
    return listOf(
        function("list_tools", "发现本机文档工具包、ID、扩展名和状态。仅 runnable=true 可运行。可按扩展名筛选。",
            field("extension", required = false)) { args ->
            graph.ensureDocumentCatalog()
            val extension = args.optional("extension")?.removePrefix(".")?.lowercase()
            val tools = repository.listByLru().filter {
                (it.builtin || graph.thirdPartyToolPolicy.isEnabled()) && (extension == null || extension in it.extensions)
            }
            receipt("ok", "找到 ${tools.size} 个工具包。")
                .put("tools", JSONArray(tools.take(24).map { info(it) })).put("total", tools.size)
        },
        function("get_tool_info", "查看工具包说明及调用参数。不会返回脚本、安装路径或凭据。", id("tool_id")) { args ->
            val tool = repository.get(args.getLong("tool_id"))?.takeIf { it.builtin || graph.thirdPartyToolPolicy.isEnabled() }
                ?: return@function unavailable("没有此工具包。")
            receipt("ok", "已读取工具说明：${tool.name}。").put("tool", info(tool))
                .put("description", tool.description.take(500)).put("parameters", "run_tool(tool_id, name=工作区文件名)")
        },
        function("create_tool", "创建文档处理工具 ZIP 并提交人工审核，不会自行启用。$CONTRACT",
            field("name"), field("extension", "单个文件扩展名，不含点"), field("description"), field("source", CONTRACT)) { args ->
            val name = args.getString("name").trim()
            val extension = args.getString("extension").removePrefix(".").lowercase()
            val description = args.getString("description").trim()
            val source = args.getString("source")
            require(name.length in 1..120 && description.length in 1..500 && extension.matches(Regex("[a-z0-9][a-z0-9+_-]{0,31}")))
            if (repository.listByName(name).isNotEmpty()) return@function unavailable("同名工具已存在，请检查现有版本。")
            if (!approve("create_tool", "提交新工具包审核？", "$name · .$extension\n$description\n\n$source")) return@function declined()
            val archive = bundle(name, extension, description, source)
            val tool = graph.toolImporter.importFromAgent { archive.inputStream() }
            val result = pending(tool)
            if (policy.enabled(ChatCapability.FILES) && !writeDeclined()) {
                val file = "tool-${tool.id}.zip"
                if (runCatching { space.save(file, archive.inputStream()) }.isSuccess) result.put("archive", file)
            }
            result
        },
        function("import_tool", "从当前对话工作区导入用户选择的 ZIP 工具包，提交人工审核。", field("name")) { args ->
            val name = args.getString("name")
            val input = space.file(name)
            require(input.isFile && input.extension.equals("zip", ignoreCase = true))
            if (!approve("import_tool", "导入待审核工具包？", name, name)) return@function declined()
            pending(graph.toolImporter.importFromAgent { space.open(name) })
        },
        function("update_tool", "为已停用的第三方工具提交新脚本，保留名称和扩展名，需重新人工审核。$CONTRACT",
            id("tool_id"), field("description"), field("source", CONTRACT)) { args ->
            val old = repository.get(args.getLong("tool_id"))?.takeIf { !it.builtin && it.status == ToolRepository.STATUS_STALE }
                ?: return@function unavailable("请先在工具页手动停用要更新的第三方工具。")
            val source = args.getString("source")
            val description = args.getString("description").trim()
            require(description.length in 1..500 && description.none { it.isISOControl() })
            require(source.isNotBlank() && source.none { it.isISOControl() && it !in "\r\n\t" })
            if (!approve("update_tool", "提交更新审核？", "#${old.id} ${old.name}\n$description\n\n$source")) return@function declined()
            pending(repository.createReplacement(old.id, old.extensions, description, source))
        },
        function("run_tool", "在当前对话文件上运行已审核启用的文档工具。先用 list_tools 选择匹配的 tool_id。",
            id("tool_id"), field("name", "工作区内文件名，不传路径")) { args ->
            val tool = repository.get(args.getLong("tool_id"))?.takeIf(::runnable)
                ?: return@function unavailable("工具未审核、未启用或不可用。")
            val name = args.getString("name")
            val input = space.file(name)
            val extension = input.extension.lowercase()
            require(input.isFile && extension in tool.extensions)
            if (!approve("run_tool", "运行文档工具？", "#${tool.id} ${tool.name}\n文件：$name\n提取的内容将发送给当前模型。" +
                    if (tool.builtin) "" else "\n第三方脚本具有本应用的权限，仅运行你信任的工具。", name)) return@function declined()
            if (!runnable(tool)) return@function unavailable("工具已停用或审核状态已改变。")
            val format = if (tool.builtin) DocumentFormat.forExtension(extension) ?: return@function unavailable("格式不支持。")
                else DocumentFormat.DOCX // third-party converters always use the text/images contract
            try {
                val adapter = graph.documentAdapter(extension, format, selectedToolId = tool.id, chatGuard = {
                    policy.require("run_tool", RunPhase.CHAT)
                    if (!runnable(tool)) throw AgentPermissionDenied("run_tool", RunPhase.CHAT)
                })
                adapter.parse { space.open(name) }.use { preview ->
                    receipt("ok", "已使用 ${tool.name} 读取 $name。")
                        .put("text", preview.markdown.take(8192)).put("truncated", preview.markdown.length > 8192)
                }
            } catch (failure: DocxPreviewException) {
                receipt("conversion_failed", "文档工具未完成：${failure.reason.name}。")
            }
        },
    )
}

private fun ChatCapabilities.runnable(tool: ToolRepository.Tool): Boolean =
    graph.toolRepository.get(tool.id)?.let { live ->
        live.scriptPath == tool.scriptPath && live.builtin == tool.builtin && live.extensions == tool.extensions &&
            graph.capabilities.documentAllowed(live) { graph.toolRepository.approvalFor(it) != null }
    } == true

private fun ChatCapabilities.info(tool: ToolRepository.Tool) = JSONObject().put("tool_id", tool.id).put("name", tool.name)
    .put("extensions", JSONArray(tool.extensions)).put("status", tool.status).put("builtin", tool.builtin)
    .put("runnable", runnable(tool) && policy.permits("run_tool"))

private fun pending(tool: ToolRepository.Tool) = receipt("pending", "已提交 ${tool.name}，请在工具页审核，尚未启用。")
    .put("tool_id", tool.id)

private fun bundle(name: String, extension: String, description: String, source: String): ByteArray {
    val manifest = JSONObject().put("name", name).put("extensions", JSONArray(listOf(extension)))
        .put("description", description).put("script", "main.py")
    val bytes = ByteArrayOutputStream()
    ZipOutputStream(bytes).use { zip ->
        for ((file, text) in listOf("manifest.json" to manifest.toString(), "main.py" to source)) {
            zip.putNextEntry(ZipEntry(file))
            zip.write(text.toByteArray())
            zip.closeEntry()
        }
    }
    return bytes.toByteArray()
}
