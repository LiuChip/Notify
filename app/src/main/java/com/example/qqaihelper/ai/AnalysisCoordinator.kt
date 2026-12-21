package com.example.qqaihelper.ai

import com.example.qqaihelper.AppLogger
import com.example.qqaihelper.data.AnalysisRequest
import com.example.qqaihelper.data.AnalysisResult
import com.example.qqaihelper.data.Clock
import com.example.qqaihelper.data.Decision
import com.example.qqaihelper.data.EventRepository
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ItemRepository
import com.example.qqaihelper.data.ProfileRepository
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * 统一分析入口（任务 10；DESIGN.md:1789-1913 铁律：所有分析路径必须附上全量有效日程）。
 *
 * 三条输入路径（NOTIFICATION / TEXT / DOCUMENT）共用这一个协调器；有效集与画像在
 * 入口内部查询——构造函数不提供 events 默认参数，调用方连「忘记注入」的机会
 * 都没有（DESIGN.md:1836-1863：❌ analyze(rawContent, events = emptyList())）。
 * 批量大小的取舍：一次 analyze 恰好查一次 queryEffective + 一次画像 top30，
 * 约 1ms 的查询换「永远不漏」；120 条紧凑 JSON ≈ 14–15KB ≈ 4–5k token，安全区。
 *
 * 本任务边界：查询 → 组装提示词 → 单次 LLM 调用 → 记录画像使用 → [DecisionParser] 严格解析 →
 * 返回 AnalysisResult(decision, emptyList(), null)。代码侧判定（confidence<0.7
 * 进草稿、target 不存在降级、过去时间拒绝、重叠标冲突）是任务 11
 * DecisionApplier 的职责，协调器保持纯粹、不写草稿。
 *
 * 可观测性（第 2 层保障）：每次分析必打日志
 * `Analyze[$source] 注入日程 N 条 + 画像 M 条`，N/M 可人工核对。
 *
 * 失败契约：[LlmException]（传输/超时/非 2xx）与 [DecisionParseException]
 * （决策 JSON 非法）按原类型向上抛——调用方应捕获这两类并按保守路径处理
 * （DESIGN 1756-1766：任何失败都偏向保留，不偏向丢弃）。
 *
 * 线程契约：内部把 DB 查询与日志落盘切到 [Dispatchers.IO]，调用方即使在
 * Main 上调用也不会阻塞主线程（AppGraph 同一约定：绝不在主线程读 SQLite）。
 */
class AnalysisCoordinator(
    private val itemRepository: ItemRepository,
    private val profileRepository: ProfileRepository,
    private val llmClient: LlmClient,
    private val clock: Clock,
    private val notificationClient: LlmClient = llmClient,
    private val documentClient: LlmClient = llmClient,
) {

    suspend fun analyze(request: AnalysisRequest): AnalysisResult =
        withContext(Dispatchers.IO) {
            AnalysisResult(analyzeDecision(request, onModelReply = ::recordExposure), emptyList(), null)
        }

    internal data class DocumentAttempt(
        val decisions: List<Pair<AnalysisRequest, Decision>>,
        val profileExposures: List<List<Long>>
    )

    internal suspend fun analyzeDocumentChunks(requests: List<AnalysisRequest>): DocumentAttempt =
        withContext(Dispatchers.IO) {
            val exposures = mutableListOf<List<Long>>()
            val decisions = requests.map { request ->
                currentCoroutineContext().ensureActive()
                request to analyzeDecision(request) { exposures.add(it) }
            }
            DocumentAttempt(decisions, exposures)
        }


    private suspend fun analyzeDecision(
        request: AnalysisRequest,
        onModelReply: (List<Long>) -> Unit
    ): Decision {
        val now = clock.now()
        val effective = itemRepository.queryEffective(now)
        val profile = profileRepository.queryRelevant(AnalysisPrompt.PROFILE_LIMIT, now, request.source, request.rawContent)
        AppLogger.d("Analyze[${request.source}] 注入日程 ${effective.size} 条 + 画像 ${profile.size} 条")
        val user = AnalysisPrompt.user(request, effective, profile, null, now)
        val client = when (request.source) {
            com.example.qqaihelper.data.InputSource.NOTIFICATION -> notificationClient
            com.example.qqaihelper.data.InputSource.DOCUMENT -> documentClient
            else -> llmClient
        }
        val raw = client.complete(AnalysisPrompt.SYSTEM, user, FIRST_CONTENT_TIMEOUT_MS)
        onModelReply(profile.map { it.id })
        return DecisionParser.parse(raw)
    }

    internal data class NotificationAttempt(
        val decisions: List<Decision>,
        val context: NotificationContext
    )

    internal class NotificationContext(
        val request: AnalysisRequest,
        val modelData: String,
        val time: ZonedDateTime,
        val effective: List<Item>,
        val containerIds: Set<Long>,
        val exposedProfileIds: List<Long>
    ) {
        // The same queued input is used throughout. Relative times refer to the planning
        // instant, but a zone change can alter their interpretation.
        fun matches(other: NotificationContext): Boolean =
            time.zone == other.time.zone && modelData == other.modelData
    }

    internal fun notificationContext(
        request: AnalysisRequest,
        eventRepository: EventRepository,
        now: Long
    ): NotificationContext {
        val effective = itemRepository.queryEffective(now)
        val containers = effective.mapNotNull { it.eventId }.distinct().sorted().mapNotNull(eventRepository::get)
        val profile = profileRepository.queryRelevant(AnalysisPrompt.PROFILE_LIMIT, now, request.source, request.rawContent)
        return NotificationContext(
            request, AnalysisPrompt.modelData(effective, profile, containers, now),
            Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()), effective,
            containers.map { it.id }.toSet(), profile.map { it.id }
        )
    }

    internal suspend fun analyzeNotification(
        context: NotificationContext,
        onModelReply: (List<Long>) -> Unit
    ): NotificationAttempt {
        AppLogger.d("Analyze[NOTIFICATION] 注入日程 ${context.effective.size} 条 + 画像 ${context.exposedProfileIds.size} 条")
        val prompt = AnalysisPrompt.user(context.request, context.modelData, context.time)
        val raw = notificationClient.complete(AnalysisPrompt.NOTIFICATION_SYSTEM, prompt, FIRST_CONTENT_TIMEOUT_MS)
        onModelReply(context.exposedProfileIds)
        return NotificationAttempt(DecisionBatchParser.parse(raw, allowLegacySingle = true), context)
    }

    internal fun recordExposure(ids: List<Long>) {
        if (ids.isEmpty()) return
        try {
            profileRepository.recordExposure(ids, clock.now())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            AppLogger.e("画像使用统计写入失败")
        }
    }

    companion object {
        /** 单次补全超时（毫秒）。 */
        const val FIRST_CONTENT_TIMEOUT_MS = 120_000L
    }
}
