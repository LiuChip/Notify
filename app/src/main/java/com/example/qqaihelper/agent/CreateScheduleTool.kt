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
import com.example.qqaihelper.reminder.ReminderRecurrence
import com.example.qqaihelper.reminder.ReminderStore
import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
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
    private val requestReminderApproval: suspend (String) -> Boolean = { false },
) : AgentTool {
    override val name = NAME
    override val description = "新增一条应用内日程或待办。日程传 start_date 与 start_time，或传 start_date 和包含最后一天的 end_date。待办可传截止日期；无截止日期的待办必须传用户明确指定的 reminder_at。循环提醒可传 reminder_frequency。不能修改、删除或查询。"
    override val arguments = """
        {"type":"object","additionalProperties":false,"required":["title"],"properties":{
          "title":{"type":"string","minLength":1,"maxLength":50,"description":"事项标题"},
          "type":{"type":"string","enum":["schedule","task"],"description":"事项类型，默认 schedule"},
          "start_date":{"type":"string","description":"设备当地日期 YYYY-MM-DD；待办中表示截止日期"},
          "start_time":{"type":"string","description":"明确钟点时填写，当地 24 小时制 HH:mm"},
          "end_date":{"type":"string","description":"仅日程使用，全天事件结束日期 YYYY-MM-DD，含当天"},
          "reminder_at":{"type":"string","description":"用户明确指定且包含时区偏移的 ISO-8601 提醒时间"},
          "reminder_frequency":{"type":"string","enum":["ONCE","DAILY","WEEKLY","MONTHLY"],"description":"有 reminder_at 时可选的频率，默认 ONCE"},
          "content":{"type":"string","maxLength":2000,"description":"原文给出的地点或备注"},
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
        if (plan.due != null && plan.due < clock.now()) return past()
        val reminder = plan.reminder
        if (reminder != null && !requestReminderApproval(
                "${plan.decision.title}\n提醒：${reminder.triggerAt}" +
                    (reminder.recurrenceRule?.let { "\n循环：$it" } ?: "")
            )) {
            return ChatAgentLoop.errorResult("declined", "用户未授权提醒，事项未创建。请不要重试。")
        }
        val request = AnalysisRequest(InputSource.TEXT, userText, null, null, null)
        val context = currentCoroutineContext()
        val result = applier.applyChatCreate(
            request, plan.decision, plan.windowStart, { context.ensureActive() }, reminder
        )
        val timeLabel = plan.decision.dueRaw?.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
        return when {
            result == null -> ChatAgentLoop.errorResult("already_exists", "相同事项已存在，未重复添加。")
            result.itemIds.isNotEmpty() -> JSONObject().put("status", "created")
                .put("item_id", result.itemIds.single())
                .put("message", "已添加到日程：${plan.decision.title}$timeLabel。" +
                    (reminder?.let { "本地提醒已记录：${it.triggerAt}。" } ?: ""))
            result.draftId != null -> JSONObject().put("status", "draft").put("draft_id", result.draftId)
                .put("message", "已生成待确认草稿：${plan.decision.title}。草稿尚未写入；确认无截止日期待办时仍需设置提醒。")
            else -> past()
        }
    }

    private fun past() = ChatAgentLoop.errorResult("past", "时间已经过去，未添加。请询问用户，不要自动顺延。")

    private data class Plan(
        val decision: Decision,
        val due: Long?,
        val windowStart: String?,
        val reminder: ReminderStore.Spec?,
    )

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
        val start = string("start_date")?.let(::date)
        val time = string("start_time")
        val end = string("end_date")?.let(::date)
        var due: Long? = null
        var label: String? = null
        var windowStart: String? = null
        if (type == ItemType.SCHEDULE) {
            val date = requireNotNull(start)
            if (time != null) {
                require(end == null && time.length == 5)
                val local = date.atTime(LocalTime.parse(time))
                val offset = requireNotNull(zone.rules.getValidOffsets(local).singleOrNull())
                due = local.toInstant(offset).toEpochMilli()
                label = "$date $time"
            } else {
                val window = AllDayWindow(date, requireNotNull(end))
                require(date.atStartOfDay(zone).toLocalDate() == date && end.atStartOfDay(zone).toLocalDate() == end)
                windowStart = ScheduleTime.iso(window.startMillis(zone))
                due = window.endMillis(zone)
                label = window.label
            }
        } else {
            require(end == null)
            if (start != null) {
                if (time != null) {
                    require(time.length == 5)
                    val local = start.atTime(LocalTime.parse(time))
                    val offset = requireNotNull(zone.rules.getValidOffsets(local).singleOrNull())
                    due = local.toInstant(offset).toEpochMilli()
                    label = "$start $time"
                } else {
                    due = start.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1
                    label = start.toString()
                }
            } else {
                require(time == null)
            }
        }

        val reminderAtText = string("reminder_at")
        val frequency = string("reminder_frequency") ?: "ONCE"
        require(frequency in FREQUENCIES)
        require(reminderAtText != null || !args.has("reminder_frequency"))
        val reminder = reminderAtText?.let { raw ->
            val instant = OffsetDateTime.parse(raw).toInstant()
            require(instant.toEpochMilli() > clock.now())
            val rule = when (frequency) {
                "ONCE" -> null
                "DAILY" -> "FREQ=DAILY"
                "WEEKLY" -> ReminderRecurrence.weeklyRule(instant.atZone(zone).toLocalDate())
                "MONTHLY" -> ReminderRecurrence.monthlyRule(instant.atZone(zone).toLocalDate())
                else -> throw IllegalArgumentException()
            }
            ReminderStore.Spec(
                ScheduleTime.iso(instant.toEpochMilli()), recurrenceRule = rule,
                localTime = rule?.let { instant.atZone(zone).toLocalTime().toString() },
            )
        }
        if (type == ItemType.TASK && due == null) require(reminder != null)
        return Plan(
            Decision(Action.CREATE, null, confidence, "AI 对话新增", title, due?.let(ScheduleTime::iso),
                type, content, label),
            due, windowStart, reminder,
        )
    }

    companion object {
        const val NAME = "create_schedule"
        private val FREQUENCIES = setOf("ONCE", "DAILY", "WEEKLY", "MONTHLY")
        private val FIELDS = setOf(
            "title", "type", "start_date", "start_time", "end_date", "reminder_at",
            "reminder_frequency", "content", "confidence",
        )
    }
}
