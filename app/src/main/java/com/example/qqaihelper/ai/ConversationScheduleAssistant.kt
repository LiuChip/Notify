package com.example.qqaihelper.ai

import com.example.qqaihelper.data.Action
import com.example.qqaihelper.data.AnalysisRequest
import com.example.qqaihelper.data.Clock
import com.example.qqaihelper.data.InputSource
import com.example.qqaihelper.data.ItemRepository
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.ScheduleTime
import java.time.DateTimeException
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Only a new, single arrangement may be written directly from chat. Null means ordinary chat. */
class ConversationScheduleAssistant(
    private val coordinator: AnalysisCoordinator,
    private val applier: DecisionApplier,
    private val items: ItemRepository,
    private val clock: Clock,
) {
    suspend fun handle(
        text: String,
        client: () -> LlmClient,
    ): ConversationScheduleResult? {
        val clean = text.trim()
        if (clean.isEmpty() || NOT_CREATION.containsMatchIn(clean)) return null
        val hasDate = DATE.containsMatchIn(clean)
        val hasTime = TIME.containsMatchIn(clean)
        val hasSchedulingSignal = (hasDate && hasTime) ||
            ((hasDate || hasTime) && ACTIVITY.containsMatchIn(clean))
        if (!hasSchedulingSignal && !CREATE.containsMatchIn(clean)) return null
        if (hasTime && !hasDate) {
            return ConversationScheduleResult.NeedsClarification(
                "识别到了时间，但缺少具体日期，尚未添加。请补充日期，例如“明天 17:00 开会”。"
            )
        }
        if (hasDate && !hasTime && MEETING.containsMatchIn(clean)) {
            return ConversationScheduleResult.NeedsClarification(
                "识别到了会议日期，但缺少开始时间，尚未添加。请补充时间。"
            )
        }
        // Keep the interpretation in the structured analysis contract. The model receives the
        // device timezone and must return an ISO timestamp; local regexes are only used to decide
        // whether this message is a scheduling candidate, never to write a guessed timestamp.
        val request = AnalysisRequest(InputSource.TEXT, clean, null, null, null)
        val decision = coordinator.analyzeConversation(request, client())
        if (decision.action != Action.CREATE) {
            return ConversationScheduleResult.NeedsClarification(
                "模型没有确认这是一条可新增的安排，未写入日程。请确认后重新描述。"
            )
        }
        if (decision.title.isNullOrBlank()) {
            return ConversationScheduleResult.NeedsClarification("还没有添加日程。请补充要做的事。")
        }
        // Avoid the general intake path's 180-day inferred placeholder for chat schedules.
        val due = parseModelTime(decision.dueText) ?: return missingTime()
        if (due < clock.now()) return past(due)
        if (dateMayHaveBeenRolledToNextYear(clean, due)) {
            return ConversationScheduleResult.NeedsClarification(
                "这条日期可能已经过去；我不会擅自顺延到明年。请补充年份后再发送。"
            )
        }
        val create = decision.copy(
            targetEventId = null, dueText = ScheduleTime.iso(due), dueRaw = decision.dueRaw,
            type = decision.type ?: ItemType.SCHEDULE,
        )
        val effective = items.queryEffective(clock.now())
        currentCoroutineContext().ensureActive()
        val result = applier.apply(request, create, effective)
        return when {
            result.itemIds.isNotEmpty() -> ConversationScheduleResult.Added(
                result.itemIds, decision.title, display(due)
            )
            result.draftId != null -> ConversationScheduleResult.NeedsConfirmation(result.draftId)
            else -> past(due)
        }
    }

    private fun display(millis: Long) =
        Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault()).format(DISPLAY)

    private fun past(millis: Long) = ConversationScheduleResult.NeedsClarification(
        "${display(millis)} 已经过了，未添加到日程。请重新发送包含未来日期、时间和事项的安排。"
    )

    private fun missingTime() = ConversationScheduleResult.NeedsClarification(
        "未能确定日期和时间，尚未添加到日程。请补充完整安排，例如“明天 17:00 开会”。"
    )

    private fun dateMayHaveBeenRolledToNextYear(text: String, due: Long): Boolean {
        val date = EXPLICIT_MONTH_DAY.find(text) ?: return false
        if (date.groupValues[1].isNotBlank()) return false // The user supplied the year.
        val today = Instant.ofEpochMilli(clock.now()).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        val planned = Instant.ofEpochMilli(due).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        return planned.year > today.year && planned > today.plusDays(180)
    }

    private fun parseModelTime(value: String?): Long? = try {
        value?.let { OffsetDateTime.parse(it).toInstant().toEpochMilli() }
    } catch (_: DateTimeException) {
        null
    }

    companion object {
        private val DISPLAY = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        private val DATE = Regex(
            "今天|明天|后天|今晚|明晚|今早|明早|[本下这]?周[一二三四五六日天]|星期[一二三四五六日天]|\\d{1,2}\\s*[月/-]\\s*\\d{1,2}"
        )
        private val EXPLICIT_MONTH_DAY = Regex("(?:(\\d{4})\\s*年\\s*)?(\\d{1,2})\\s*月\\s*(\\d{1,2})\\s*[日号]")
        private val TIME = Regex(
            "(?:\\d{1,2}|[零一二两三四五六七八九十]{1,3})\\s*(?:点|时)(?!间|候)|\\d{1,2}[:：]\\d{2}"
        )
        private val MEETING = Regex("开会|会议|预约|上课|考试|面试|复诊|约会|见面|出发")
        private val ACTIVITY = Regex(
            "开会|上课|复诊|考试|面试|出发|见面|吃饭|跑步|健身|体检|聚餐|培训|看牙|开例会|会议|预约|约会|截止|提交|回访|缴费|还款|接机|看医生|讨论|开组会"
        )
        private val CREATE = Regex("提醒我|(?:添加|新建|新增|记录|安排|记下|记一下|加入|加到|加个|帮我记).{0,12}(?:日程|待办|提醒|会议|预约)|(?:帮我|请)(?:记下|安排|记录)")
        private val NOT_CREATION = Regex("[?？]|吗|什么|怎么|如何|为什么|是否|有没有|能不能|查询|查看|列出|总结|翻译|举例|例如|比如|如果|假如|取消|删除|改到|改成|改期|修改|不要|不用|别再|不想|不开会|不去|推迟|提前|已完成")
    }
}

sealed interface ConversationScheduleResult {
    data class Added(val itemIds: List<Long>, val title: String, val localTime: String) : ConversationScheduleResult
    data class NeedsConfirmation(val draftId: Long) : ConversationScheduleResult
    data class NeedsClarification(val message: String) : ConversationScheduleResult
    data class Failed(val message: String) : ConversationScheduleResult
}
