package com.example.qqaihelper.agent

import com.example.qqaihelper.ai.DecisionApplier
import com.example.qqaihelper.data.Action
import com.example.qqaihelper.data.AllDayWindow
import com.example.qqaihelper.data.AnalysisRequest
import com.example.qqaihelper.data.Clock
import com.example.qqaihelper.data.Decision
import com.example.qqaihelper.data.InputSource
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.ScheduleTime
import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

/** The model supplies intent and dates. The device supplies the zone, clock and write policy. */
class CreateScheduleTool(
    private val applier: DecisionApplier,
    private val clock: Clock,
    private val userText: String,
    private val zone: ZoneId = ZoneId.systemDefault(),
) : AgentTool {
    override val name = NAME
    override val description = "新增一条应用内日程或待办。带钟点的安排传 start_time；全天或持续多天的活动传包含最后一天的 end_date，不拆成两条。不能修改、删除或查询。"
    override val arguments = """
        {"type":"object","additionalProperties":false,"required":["title","start_date"],"properties":{
          "title":{"type":"string","minLength":1,"maxLength":50,"description":"事项标题"},
          "type":{"type":"string","enum":["schedule","task"]},
          "start_date":{"type":"string","description":"设备当地开始日期 YYYY-MM-DD"},
          "start_time":{"type":"string","description":"仅明确钟点时填写，当地 24 小时制 HH:mm，与 end_date 二选一"},
          "end_date":{"type":"string","description":"全天事件的结束日期 YYYY-MM-DD，含当天；单日全天与 start_date 相同"},
          "content":{"type":"string","maxLength":2000,"description":"原文给出的地点、备注等"},
          "confidence":{"type":"number","minimum":0,"maximum":1,"description":"对新增意图和日期的置信度"}
        }}
    """.trimIndent()

    override suspend fun execute(args: JSONObject): JSONObject {
        val plan = try {
            validate(args)
        } catch (_: DateTimeException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } ?: return ChatAgentLoop.errorResult("invalid_arguments", "日期、时间或参数无效，未添加。请核实后再调用。")
        if (plan.due < clock.now()) return past()
        val request = AnalysisRequest(InputSource.TEXT, userText, null, null, null)
        val context = currentCoroutineContext()
        val result = applier.applyChatCreate(request, plan.decision, plan.windowStart) { context.ensureActive() }
        val label = "${plan.decision.title}（${plan.decision.dueRaw}）"
        return when {
            result == null -> ChatAgentLoop.errorResult("already_exists", "日程已存在，未重复添加：$label。")
            result.itemIds.isNotEmpty() -> JSONObject().put("status", "created")
                .put("item_id", result.itemIds.single()).put("message", "已添加到日程：$label。")
            result.draftId != null -> JSONObject().put("status", "draft").put("draft_id", result.draftId)
                .put("message", "已生成待确认草稿：$label。请在草稿箱确认，尚未写入日程。")
            else -> past()
        }
    }

    private fun past() = ChatAgentLoop.errorResult("past", "时间已经过去，未添加。请询问用户，不要自动顺延。")

    private data class Plan(val decision: Decision, val due: Long, val windowStart: String?)

    private fun validate(args: JSONObject): Plan {
        require(args.keys().asSequence().all { it in FIELDS })
        fun string(key: String) = if (args.isNull(key)) null else requireNotNull(args.opt(key) as? String).trim()
        fun date(value: String): LocalDate = LocalDate.parse(value).also { require(it.year in 1..9998) }
        val title = requireNotNull(string("title"))
        require(title.length in 1..50 && title.none { it.isISOControl() })
        val type = when (string("type")) {
            null, "schedule" -> ItemType.SCHEDULE
            "task" -> ItemType.TASK
            else -> throw IllegalArgumentException()
        }
        val content = string("content")
        require(content.orEmpty().length <= 2000)
        val confidence = if (!args.has("confidence")) 1.0 else requireNotNull(args.opt("confidence") as? Number).toDouble()
        require(confidence in 0.0..1.0)
        val start = date(requireNotNull(string("start_date")))
        val time = string("start_time")
        val end = string("end_date")?.let(::date)
        val due: Long
        val label: String
        val windowStart: String?
        if (time != null) {
            require(end == null && time.length == 5)
            val local = start.atTime(LocalTime.parse(time))
            val offset = requireNotNull(zone.rules.getValidOffsets(local).singleOrNull())
            due = local.toInstant(offset).toEpochMilli()
            label = "$start $time"
            windowStart = null
        } else {
            val window = AllDayWindow(start, requireNotNull(end))
            require(start.atStartOfDay(zone).toLocalDate() == start && end.atStartOfDay(zone).toLocalDate() == end)
            windowStart = ScheduleTime.iso(window.startMillis(zone))
            due = window.endMillis(zone)
            label = window.label
        }
        return Plan(Decision(Action.CREATE, null, confidence, "AI 对话新增", title, ScheduleTime.iso(due),
            type, content, label), due, windowStart)
    }

    companion object {
        const val NAME = "create_schedule"
        private val FIELDS = setOf("title", "type", "start_date", "start_time", "end_date", "content", "confidence")
    }
}
