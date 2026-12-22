package com.example.qqaihelper

import com.example.qqaihelper.security.CapabilityPolicy

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.example.qqaihelper.data.AnalysisRequest
import com.example.qqaihelper.filter.CapturedNotification
import com.example.qqaihelper.filter.NotificationBatchProcessor
import com.example.qqaihelper.filter.NotificationContent
import com.example.qqaihelper.data.InputSource
import com.example.qqaihelper.data.RuleStats
import android.database.sqlite.SQLiteException
import java.time.LocalDate
import com.example.qqaihelper.filter.BurstBatcher
import com.example.qqaihelper.filter.FilterDecision
import com.example.qqaihelper.filter.GenericFilter
import com.example.qqaihelper.filter.NotificationDeduplicator
import com.example.qqaihelper.filter.NotificationPipeline
import com.example.qqaihelper.localllm.LocalLlmManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 核心服务：监听系统通知 → 关键词过滤 → AnalysisCoordinator 统一分析完整有效日程与画像 → 写入日历或备忘录。
 */
class QQNotificationListener : NotificationListenerService() {

    companion object {
        private const val PREFS_NAME = "app_settings"
        private const val AI_MAX_RETRIES = 3
        private const val AI_RETRY_DELAY_MS = 5_000L
    }

    private val prefs: SharedPreferences by lazy {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val deduplicator = NotificationDeduplicator()
    private val capabilities by lazy { CapabilityPolicy.android(this) }
    // I3 修复：SupervisorJob 防单子异常毒化整个 scope；onDestroy 显式 cancel。
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun recordRuleStats(packageName: String, day: LocalDate, delta: RuleStats) {
        try {
            HomeActivity.graphFor(this).ruleStats.record(packageName, day, delta)
        } catch (_: SQLiteException) {
            AppLogger.d("Notification statistics could not be recorded")
        }
    }

    private val batchProcessor by lazy {
        NotificationBatchProcessor(GenericFilter(HomeActivity.graphFor(this).trackedModelClient("notification_filter")))
    }
    private val genericBatcher by lazy {
        BurstBatcher<String, CapturedNotification>(serviceScope) { packageName, entries ->
            if (!capabilities.captureAllowed() || !isWithinSchedule()) return@BurstBatcher
            val current = HomeActivity.graphFor(this).captureRules.get(packageName)
            batchProcessor.process(
                current, entries,
                record = { day, delta -> recordRuleStats(packageName, day, delta) },
                deliver = { deliverMessage(packageName, it) },
                ignored = { entry, reason ->
                    HomeActivity.graphFor(this).notificationProcessing.recordIgnored(
                        entry.app, entry.sender, reason, HomeActivity.graphFor(this).clock.now()
                    )
                }
            )
        }
    }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == AiOptionsActivity.KEY_LOCAL_MODEL_ENABLED || key == AiOptionsActivity.KEY_LOCAL_MODEL_PORT) {
            AppLogger.d("检测到本地模型配置变更，正在同步本地服务...")
            applyLocalModelServer()
        }
    }

    // ==================== 生命周期 ====================

    override fun onCreate() {
        super.onCreate()
        AppLogger.init(applicationContext)
        prefs.registerOnSharedPreferenceChangeListener(prefsListener)
        applyLocalModelServer()
    }

    override fun onDestroy() {
        super.onDestroy()
        prefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
        // 本地模型服务由进程内的所有分析入口共享，不随通知监听停止。
        // I3 修复：服务销毁取消在飞分析协程，杜绝孤儿协程迟到写库。
        serviceScope.cancel()
    }

    // ==================== 本地模型服务管理 ====================

    /** 本地模型服务端口（用户在「AI 与日程设置」里配置，默认 8090） */
    private fun localModelPort(): Int =
        prefs.getString(AiOptionsActivity.KEY_LOCAL_MODEL_PORT, null)?.toIntOrNull()
            ?: LocalLlmManager.DEFAULT_PORT

    /** 根据设置开/关本地模型插件服务（切换为云端时关掉，节省内存） */
    private fun applyLocalModelServer() {
        val enabled = prefs.getBoolean(AiOptionsActivity.KEY_LOCAL_MODEL_ENABLED, false)
        if (enabled) {
            val port = localModelPort()
            val ok = LocalLlmManager.startServer(applicationContext, port)
            AppLogger.d(
                if (ok) "✅ 本地模型服务已启动"
                else "❌ 本地模型服务启动失败（端口 $port 可能被占用）"
            )
        } else {
            LocalLlmManager.stopServer()
        }
    }

    // ==================== 通知监听入口 ====================

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        val packageName = sbn?.packageName ?: return

        if (!capabilities.captureAllowed()) return
        if (!isWithinSchedule()) return

        val day = LocalDate.now()
        serviceScope.launch {
            val graph = HomeActivity.graphFor(this@QQNotificationListener)
            val rule = graph.captureRules.get(packageName)?.takeIf { it.enabled } ?: return@launch
            val entry = NotificationContent.extract(sbn.notification, packageName, day) ?: return@launch
            val message = entry.message
            if (!deduplicator.accept(packageName, entry.sender.orEmpty(), message, SystemClock.elapsedRealtime())) return@launch
            val route = NotificationPipeline.route(rule, message)
            val keywordHit = route == FilterDecision.ANALYZE && NotificationPipeline.matchesKeywords(rule, message)
            recordRuleStats(packageName, day, RuleStats(captured = 1, keywordHit = if (keywordHit) 1 else 0))
            when (route) {
                FilterDecision.DROP -> graph.notificationProcessing.recordFiltered(packageName, entry.sender, graph.clock.now())
                FilterDecision.ANALYZE -> deliverMessage(packageName, entry)
                FilterDecision.GENERIC -> genericBatcher.enqueue(packageName, entry)
            }
        }
    }

    // ==================== 消息处理主流程 ====================

    private suspend fun deliverMessage(sourcePackage: String, entry: CapturedNotification) {
        val graph = HomeActivity.graphFor(this)
        graph.enqueueNotification(
            AnalysisRequest(InputSource.NOTIFICATION, entry.message, entry.app, entry.sender, documentUri = null),
            owner = serviceScope.coroutineContext[Job]!!,
            maxAttempts = AI_MAX_RETRIES,
            beforeAttempt = { attempt -> beforeAttempt(attempt, sourcePackage) }
        )
        incrementProcessedCount()
    }

    private suspend fun beforeAttempt(attempt: Int, source: String): Boolean {
        if (attempt > 1) delay(AI_RETRY_DELAY_MS)
        if (!capabilities.captureAllowed() || !isWithinSchedule() ||
            HomeActivity.graphFor(this).captureRules.get(source)?.enabled != true) return false
        val useLocal = prefs.getBoolean(AiOptionsActivity.KEY_LOCAL_MODEL_ENABLED, false)
        return (useLocal || isNetworkAvailable()).also { available ->
            if (!available) AppLogger.e("当前没有网络，跳过本次请求")
        }
    }


    @Synchronized
    private fun incrementProcessedCount() {
        val count = prefs.getInt("processed_message_count", 0) + 1
        prefs.edit().putInt("processed_message_count", count).apply()
    }

    // ==================== 辅助函数 ====================

    private fun isNetworkAvailable(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun isWithinSchedule(): Boolean {
        if (!prefs.getBoolean("schedule_enabled", false)) return true

        val startTimeStr = prefs.getString("schedule_start", ScheduleWindow.DEFAULT_START) ?: ScheduleWindow.DEFAULT_START
        val endTimeStr = prefs.getString("schedule_end", ScheduleWindow.DEFAULT_END) ?: ScheduleWindow.DEFAULT_END

        return ScheduleWindow.isWithin(formatNow("HH:mm"), startTimeStr, endTimeStr)
    }

    private fun formatNow(pattern: String): String =
        SimpleDateFormat(pattern, Locale.getDefault()).format(Date())
}
