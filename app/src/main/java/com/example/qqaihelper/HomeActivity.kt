package com.example.qqaihelper

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import android.content.Intent
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.app.ActivityCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.reminder.ReminderNotifier
import com.example.qqaihelper.ui.ChatGenerationService
import com.example.qqaihelper.ui.ConversationFragment
import com.example.qqaihelper.ui.ScheduleFragment
import com.example.qqaihelper.ui.SettingsFragment
import com.example.qqaihelper.ui.ToolsFragment
import com.google.android.material.bottomnavigation.BottomNavigationView
import kotlinx.coroutines.launch

/**
 * 应用主入口，四栏导航由独立页面承载。
 *
 * 职责边界：
 * - 只负责底栏导航（日程、对话、工具、设置）与 fragment 容器切换，
 *   不承载业务 UI；各栏内容由对应 Fragment 自行实现；
 * - 生命周期注意（继承自批 0 任务 7）：
 *   - AppLogger 在此初始化（用户打开 App 后最先到达的页面）；
 *   - 应用语言也在此恢复（AppCompatDelegate 中用户上次的选择）；
 *   - 冷启动数据初始化（旧备忘一次性迁移 + 每日维护调度）通过
 *     [AppGraph.ensureColdStart] 在 IO 线程幂等执行，绝不阻塞主线程。
 *
 * 导航行为：
 * - 日程默认筛选今日，收到分享或当前任务的通知时选中对话；
 * - 点击以 tag 替换容器 fragment，重复点击不叠加、不回栈；
 * - 重建（旋转等）后按 savedInstanceState 恢复选中栏。
 */
class HomeActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_home)
        val root = findViewById<View>(R.id.homeRoot)
        WindowInsetsControllerCompat(window, root).apply {
            val light = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK != Configuration.UI_MODE_NIGHT_YES
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            applySystemBarInsets(view, insets)
            insets
        }
        ViewCompat.requestApplyInsets(root)

        // 恢复用户上次选择的语言（如果有）
        LocaleHelper.applyLanguageOnStartup(this)

        // 初始化全局日志工具
        AppLogger.init(applicationContext)

        // 冷启动：旧 memo 一次性迁移 + 每日维护调度（幂等，IO 线程）。
        // 后续批次的 UI 将从 appGraph 读取日程数据。
        lifecycleScope.launch {
            try {
                appGraph.ensureColdStart()
            } catch (e: Exception) {
                // 迁移失败不崩溃：LegacyMemoMigrator 已清理半成品 DB，下次启动重试。
                AppLogger.e("冷启动初始化失败", e)
            }
        }

        // I2 修复：targetSdk 33+ 必须运行时请求通知权限，否则任务提醒通知
        // 在 Android 13+ 上静默丢弃。仅在尚未授权时交给系统权限流程处理。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ActivityCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_POST_NOTIFICATIONS
            )
        }

        // 提醒通知渠道随主入口创建（I2：渠道与权限是通知可见的两个前置）。
        ReminderNotifier.createChannel(this)

        val bottomNav = findViewById<BottomNavigationView>(R.id.bottomNav)
        val shared = savedInstanceState == null &&
            (ChatGenerationService.matches(intent) || handleShareIntent(intent))
        val previousTab = savedInstanceState?.getInt(KEY_SELECTED_TAB, R.id.schedule)
        val selectedTab = when {
            shared -> R.id.chat
            previousTab != null && bottomNav.menu.findItem(previousTab) != null -> previousTab
            else -> R.id.schedule
        }
        // The root already reserves the system navigation area.
        ViewCompat.setOnApplyWindowInsetsListener(bottomNav) { _, insets -> insets }
        bottomNav.isItemActiveIndicatorEnabled = false
        bottomNav.selectedItemId = selectedTab
        val initialFragment = fragmentFor(selectedTab)
        // Only install the initial fragment when there is no state to restore. Replacing a
        // restored fragment here would discard its child dialogs and in-flight view state.
        if (savedInstanceState == null) showFragment(initialFragment)
        bottomNav.setOnItemSelectedListener { item ->
            showFragment(fragmentFor(item.itemId))
            true
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(
            KEY_SELECTED_TAB,
            findViewById<BottomNavigationView>(R.id.bottomNav).selectedItemId
        )
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        intent ?: return
        // Notification actions are one-shot navigation commands. Keep the launch intent
        // stable across stop/resume and rotation, including the original sharing identity.
        if (ChatGenerationService.matches(intent)) {
            findViewById<BottomNavigationView>(R.id.bottomNav).selectedItemId = R.id.chat
            return
        }
        setIntent(intent)
        if (handleShareIntent(intent)) {
            findViewById<BottomNavigationView>(R.id.bottomNav).selectedItemId = R.id.chat
        }
    }

    private fun handleShareIntent(intent: Intent): Boolean {
        val shared = parseSharedInput(intent) ?: return false
        supportFragmentManager.setFragmentResult(
            SHARE_RESULT, Bundle().apply {
                putString("text", shared.text)
                putParcelableArrayList("streams", ArrayList(shared.streams))
            }
        )
        return true
    }

    /**
     * 以 tag 替换容器内 fragment：同一栏重复选择不叠加、不重建视图；
     * 不加入回栈——底部四栏是平级导航，返回键应直接退出应用。
     */
    private fun showFragment(fragment: Fragment) {
        if (supportFragmentManager.findFragmentById(R.id.fragmentContainer)?.javaClass == fragment.javaClass) return
        supportFragmentManager
            .beginTransaction()
            .replace(R.id.fragmentContainer, fragment, fragment::class.java.name)
            .commit()
    }

    private fun fragmentFor(itemId: Int): Fragment = when (itemId) {
        R.id.schedule -> ScheduleFragment()
        R.id.chat -> ConversationFragment()
        R.id.tools -> ToolsFragment()
        R.id.settings -> SettingsFragment()
        else -> ScheduleFragment()
    }

    companion object {
        internal fun applySystemBarInsets(view: View, insets: WindowInsetsCompat) {
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard))
            view.findViewById<View>(R.id.bottomNav)?.visibility =
                if (keyboard > bars.bottom) View.GONE else View.VISIBLE
        }

        private const val KEY_SELECTED_TAB = "home_selected_tab"
        private const val REQUEST_POST_NOTIFICATIONS = 1001
        internal const val SHARE_RESULT = "notify_share_result"

        /**
         * 进程级组合根。UI 各处共用同一 helper/仓库实例。
         * 首次访问时构造（不在类加载期触碰数据库）。
         */
        @Volatile
        private var graph: AppGraph? = null

        fun graphFor(context: android.content.Context): AppGraph {
            val existing = graph
            if (existing != null) return existing
            synchronized(this) {
                return graph ?: AppGraph(context.applicationContext).also { graph = it }
            }
        }
        /** 测试必须在删除数据库前释放进程级连接，避免后续 UI 读到旧 helper。 */
        @androidx.annotation.VisibleForTesting
        fun resetGraphForTests() {
            synchronized(this) {
                graph?.close()
                graph = null
            }
        }
    }

    private val appGraph: AppGraph get() = graphFor(this)
}

internal data class SharedInput(val text: String, val streams: List<android.net.Uri>)

internal fun parseSharedInput(intent: Intent): SharedInput? {
    if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE) return null
    val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        ?: intent.clipData?.let { clip ->
            (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).text?.toString() }.joinToString("\n")
        }.orEmpty()
    val streams = mutableListOf<android.net.Uri>()
    when (intent.action) {
        Intent.ACTION_SEND -> (intent.getParcelableExtra<Parcelable>(Intent.EXTRA_STREAM) as? android.net.Uri)?.let(streams::add)
        Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Parcelable>(Intent.EXTRA_STREAM)
            .orEmpty().mapNotNullTo(streams) { it as? android.net.Uri }
    }
    intent.clipData?.let { clip ->
        for (index in 0 until clip.itemCount) clip.getItemAt(index).uri?.let(streams::add)
    }
    val ordered = streams.distinct()
    return if (text.isBlank() && ordered.isEmpty()) null else SharedInput(text, ordered)
}
