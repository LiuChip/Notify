package com.example.qqaihelper.ai

import com.example.qqaihelper.data.AnalysisRequest
import com.example.qqaihelper.data.Event
import com.example.qqaihelper.data.InputSource
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ProfileFact
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.data.isOverdueTask
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONObject.NULL

/**
 * 统一分析入口的提示词组装（任务 10；DESIGN.md:1789-1913、1936-1956）。
 *
 * 固定的「先读有效集、再读输入」顺序是三层保障中的第 3 层（提示词层）；
 * 第 1、2 层（入口代码内部查询 + 可核对日志）由 [AnalysisCoordinator] 承担。
 *
 * 用户提示词三段，每段 = 标记行 + 换行后的纯 JSON 数组行（空集显式 `[]`），
 * 便于测试与日志核对直接按行解析：
 * - 【当前有效日程】全量有效条目——无 top-N、无时间窗、无截断（铁律）；
 * - 【用户画像】有效 top-[PROFILE_LIMIT]，最近接触优先；
 * - 【本次输入】来源应用/发送者 + 原文。
 *
 * 系统提示词的输出契约 = [DecisionParser] 允许的 snake_case 键，动作只允许
 * create/update/ignore（DESIGN 早期的 link 决策已废弃，不出现在提示词中）。
 */
object AnalysisPrompt {

    /** 注入画像条数上限（DESIGN.md:1843 queryTopN(30)；仅画像允许 top-N）。 */
    const val PROFILE_LIMIT = 30

    const val EFFECTIVE_SECTION = "【当前有效日程】"
    const val CONTAINER_SECTION = "【关联事件容器】"
    const val PROFILE_SECTION = "【用户画像】"
    const val INPUT_SECTION = "【本次输入】"

    private const val INSTRUCTIONS = """你是日程整理助手。先通读【当前有效日程】，再分析【本次输入】的正文，不凭想象补全。
【用户画像】里的类别、键和值仅在与本次输入直接相关时使用；画像条目已由用户确认且未过期。适用对象无法确定时说明不确定并降低置信度，不自行假定。
按以下规则选择 action：
· create：新安排。会议、预约、上课等固定时段安排，type 为 schedule；简短的“时间词 + 动作 + 对象”且没有固定时段的事项，type 为 task。即使没有具体日期也要记录。
· update：已有安排的补充或更正，target_event_id 只表示事件容器 ID。
· ignore：仅限与日程无关的闲聊、广告等。
若时间与已有日程重叠，在 reason 中指出。
正文包含明确日期或时间时，结合【当前时间与时区】换算为 UTC ISO-8601（格式 yyyy-MM-dd'T'HH:mm:ss.SSS'Z'）写入 due_text；due_raw 保留用户原文中的时间词。无法可靠换算时 due_text 必须为 null，不要猜测。
"""

    private const val OUTPUT = """
只输出一个 JSON 对象，不要 Markdown 或额外文字。action、confidence、reason 必填。confidence 为 0 到 1 的数值，按实际把握判断，不确定时低于 0.7 留待人工确认。reason 简述依据。
type 取 schedule、task、memo 或 null。due_raw 摘录原文中的时间词，时间模糊时 due_text 为 null，不编造日期。target_item_id、target_event_id、change_kind 及其他载荷字段无值时填 null，不加白名单外的键。
示例输入：稍后整理书架
示例输出：
{"action":"create","confidence":0.9,"reason":"新待办","target_event_id":null,"target_item_id":null,"change_kind":"add","title":"整理书架","type":"task","content":null,"due_text":null,"due_raw":"稍后"}"""

    const val SYSTEM = INSTRUCTIONS +
        "若 update 但找不到对应的事件 ID，降级为 create，并在 reason 里说明。" + OUTPUT

    internal const val NOTIFICATION_SYSTEM = INSTRUCTIONS +
        "对照【当前有效日程】中的条目 id、标题、正文和所属事件容器。target_item_id 必须引用条目 id，target_event_id 仅是容器 id，二者不可互换。" +
        "新事项使用 action=create、change_kind=add 且 target_item_id=null。" +
        "已有事项变更使用 action=update，并明确设置 target_item_id 与 change_kind。" +
        "change_kind=supplement 表示向唯一目标补充新细节，保留原有标题、时间与内容并在 content 提供新增信息。" +
        "change_kind=replace 仅用于通知明确纠正原值，提供需要替换的字段。change_kind=reschedule 仅用于明确改期或延期，必须给出可准确换算的 due_text。" +
        "change_kind=cancel 仅用于明确取消目标事项，不能因提及取消、否定句或普通后续消息误判。普通提及不改变目标。" +
        "目标不唯一或无法可靠判断时仍输出 update 与对应 change_kind，但 target_item_id=null 且 confidence 低于 0.7，让用户确认。不得静默创建近似重复事项或覆盖目标。" +
        "含义相同且没有新增细节的重复通知用 ignore。结合【用户画像】判断通知是否适用于本人，只能把已确认且有效的画像作为依据。" +
        "无法确定适用对象时不得自行假定，在 reason 中说明不确定性并降低 confidence，使其进入待确认草稿。" +
        """
只输出包含 decisions 数组的一个 JSON 对象，无需处理的通知返回空数组。不要输出 Markdown 或其他正文。
把不同任务、会议、考试和不连续的多个时间段分别列为独立候选。每条通知最多 32 项，不重复列出相同安排。
每个候选的 action、confidence、reason 必填。confidence 为 0 到 1 的数值，reason 仅简述事实依据。
每项可选字段为 target_item_id、target_event_id、change_kind、title、type、content、due_text、due_raw、start_at。
type 只允许 schedule、task、memo。时间不清时只降低该项的置信度至低于 0.7，其他条目正常判断。
单一时刻写入 due_text。明确的全天、多日或起止时段用 start_at 和 due_text 分别写 UTC 开始和结束时间。
全天从当地 00:00 开始至最后一天当地 23:59:59.999 结束。地点写入 content。不编造时间或适用对象。
示例输出：
{"decisions":[{"action":"create","change_kind":"add","confidence":0.5,"reason":"日期未定","title":"整理书架","type":"task","due_text":null,"due_raw":"稍后"}]}"""

    /** 组装用户提示词；[effective] 允许为空集（显式 `[]`）。 */
    fun user(
        request: AnalysisRequest,
        effective: List<Item>,
        profile: List<ProfileFact>
    ): String = user(request, effective, profile, null)

    internal fun user(
        request: AnalysisRequest,
        effective: List<Item>,
        profile: List<ProfileFact>,
        containers: List<Event>?,
        currentMillis: Long? = null,
    ): String = user(
        request, modelData(effective, profile, containers, currentMillis),
        currentMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()) }
    )

    /** Only the ordered fields sent to the model participate in notification revalidation. */
    internal fun modelData(
        effective: List<Item>,
        profile: List<ProfileFact>,
        containers: List<Event>?,
        currentMillis: Long?
    ): String = buildString {
        append(EFFECTIVE_SECTION)
        append("共 ${effective.size} 条（全量，无筛选）\n")
        append(itemJsonArray(effective, containers != null, currentMillis?.let(ScheduleTime::iso)))
        append('\n')
        if (containers != null) {
            append(CONTAINER_SECTION).append('\n')
            append(JSONArray().apply {
                containers.forEach { event ->
                    put(JSONObject().apply {
                        put("id", event.id)
                        put("title", event.title)
                        put("category", event.category ?: NULL)
                        put("start_at", event.startAt ?: NULL)
                        put("end_at", event.endAt ?: NULL)
                    })
                }
            }).append('\n')
        }
        append(PROFILE_SECTION)
        append("共 ${profile.size} 条（最多 $PROFILE_LIMIT 条，最近接触优先）\n")
        append(profileJsonArray(profile))
        append('\n')
    }

    internal fun user(request: AnalysisRequest, data: String, time: ZonedDateTime?): String = buildString {
        append(data)
        time?.let {
            append("【当前时间与时区】\n")
            append("当前时间：").append(it).append('\n')
            append("时区：").append(it.zone.id).append('\n')
        }
        append(INPUT_SECTION)
        append('\n')
        if (request.sourceApp != null) append("来源应用：").append(request.sourceApp).append('\n')
        if (request.sourceSender != null) append("来源发送者：").append(request.sourceSender).append('\n')
        if (request.source == InputSource.TEXT) {
            append("这是用户主动录入的日程或待办。请提取要做的事作为标题，保留时间原词。若为新待办，使用 create 和 task。")
            append("考试等固定时段用 schedule，due_text 对应开始时间，content 保留结束时间和地点。仅输出决策 JSON。\n")
        }
        append("正文：\n")
        append(request.rawContent)
    }

    /** 有效日程 JSON 数组：id/type/title/due/next_occurrence/rrule/event_id。 */
    private fun itemJsonArray(items: List<Item>, notification: Boolean, nowIso: String?): String = JSONArray().apply {
        items.forEach { item ->
            put(
                JSONObject().apply {
                    put("id", item.id)
                    put("type", item.type.name.lowercase())
                    put("title", item.title)
                    put("due", item.dueAt ?: NULL)
                    put("next_occurrence", item.nextOccurrence ?: NULL)
                    put("rrule", item.rrule ?: NULL)
                    put("event_id", item.eventId ?: NULL)
                    // Crossing a task deadline changes the decision context even though the row stays visible.
                    if (nowIso != null && item.isOverdueTask(nowIso)) put("overdue", true)
                    if (notification) {
                        put("content", item.content ?: NULL)
                        put("due_inferred", item.dueInferred)
                        put("source_app", item.sourceApp ?: NULL)
                        put("source_sender", item.sourceSender ?: NULL)
                    }
                }
            )
        }
    }.toString()

    /** 画像 JSON 数组：分类、键值、描述、事实及置信度。 */
    private fun profileJsonArray(profile: List<ProfileFact>): String = JSONArray().apply {
        profile.forEach { fact ->
            put(
                JSONObject().apply {
                    put("category", fact.category)
                    put("key", fact.profileKey ?: NULL)
                    put("fact", fact.fact)
                    put("description", fact.description ?: NULL)
                    put("confidence", fact.confidence)
                }
            )
        }
    }.toString()
}
