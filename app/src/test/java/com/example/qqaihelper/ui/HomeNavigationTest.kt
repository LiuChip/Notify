package com.example.qqaihelper.ui

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Parcelable
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ActivityScenario
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.parseSharedInput
import com.example.qqaihelper.R
import com.google.android.material.bottomnavigation.BottomNavigationView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 五栏 XML 导航壳与 DayNight（Robolectric）。
 *
 * 行为契约见 GitHub Issue #12 和应用的 Material 3 主题资源：
 * - HomeActivity 是纯导航壳：BottomNavigationView 恰好五项 today/schedule/chat/tools/settings；
 * - 点击切换 fragmentContainer 内的 Fragment（按 tag，不叠加重复）；
 * - 默认选中 today；重建（配置变更）后保留选中项；
 * - 主题 values 与 values-night 均以 Theme.Material3.DayNight.NoActionBar 为 parent：
 *   日间解析浅色 Material3 调色板、夜间解析深色调色板（colorPrimary 必须不同）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35])
class HomeNavigationTest {

    @Test fun sharesKeepTextAndOrderedDistinctAttachmentUrisTogether() {
        val first = Uri.parse("content://share/first")
        val second = Uri.parse("content://share/second")
        val third = Uri.parse("content://share/third")
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            putExtra(Intent.EXTRA_TEXT, "Please review these")
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf<Parcelable>(second, first))
            clipData = ClipData.newRawUri("shared", first).apply { addItem(ClipData.Item(third)) }
        }
        val parsed = requireNotNull(parseSharedInput(intent))
        assertEquals("Please review these", parsed.text)
        assertEquals(listOf(second, first, third), parsed.streams)
    }

    @Test fun systemShareOpensEditableDraftOnceAcrossRotation() {
        val app = RuntimeEnvironment.getApplication()
        val intent = Intent(app, HomeActivity::class.java).apply {
            action = Intent.ACTION_SEND
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "notes")
        }
        ActivityScenario.launch<HomeActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                assertEquals(R.id.chat, bottomNavOf(activity).selectedItemId)
                val composer = activity.findViewById<android.widget.EditText>(R.id.chatComposer)
                assertEquals("notes", composer.text.toString())
                composer.append(" before sending")
            }
            scenario.recreate()
            scenario.onActivity { activity ->
                val composer = activity.findViewById<android.widget.EditText>(R.id.chatComposer)
                assertEquals("notes before sending", composer.text.toString())
            }
        }
    }

    @Test fun emptyShareIntentIsIgnored() {
        assertEquals(null, parseSharedInput(Intent(Intent.ACTION_SEND)))
    }

    private fun launchHome(): ActivityScenario<HomeActivity> =
        ActivityScenario.launch(HomeActivity::class.java)

    private fun bottomNavOf(activity: Activity): BottomNavigationView =
        activity.findViewById(R.id.bottomNav)

    private fun fragmentActivityOf(activity: Activity): FragmentActivity =
        activity as FragmentActivity

    private fun currentFragment(activity: Activity): Fragment? =
        fragmentActivityOf(activity).supportFragmentManager.findFragmentById(R.id.fragmentContainer)

    private fun themePrimaryOf(activity: Activity): Int {
        val typedArray = activity.theme.obtainStyledAttributes(intArrayOf(com.google.android.material.R.attr.colorPrimary))
        try {
            return typedArray.getColor(0, 0)
        } finally {
            typedArray.recycle()
        }
    }

    @Test
    fun bottomNavHasExactlyFiveTabsInDeclaredOrder() {
        launchHome().use { scenario ->
            scenario.onActivity { activity ->
                val menu = bottomNavOf(activity).menu
                assertEquals(5, menu.size())
                assertEquals(R.id.today, menu.getItem(0).itemId)
                assertEquals(R.id.schedule, menu.getItem(1).itemId)
                assertEquals(R.id.chat, menu.getItem(2).itemId)
                assertEquals(R.id.tools, menu.getItem(3).itemId)
                assertEquals(R.id.settings, menu.getItem(4).itemId)
            }
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "zh")
    fun tabsUseChineseDefaultLabels() {
        launchHome().use { scenario ->
            scenario.onActivity { activity ->
                val menu = bottomNavOf(activity).menu
                assertEquals("今日", menu.getItem(0).title.toString())
                assertEquals("日程", menu.getItem(1).title.toString())
                assertEquals("AI 对话", menu.getItem(2).title.toString())
                assertEquals("工具", menu.getItem(3).title.toString())
                assertEquals("设置", menu.getItem(4).title.toString())
                assertEquals(menu.getItem(0).title, activity.findViewById<android.widget.TextView>(R.id.todayTitle).text)
                assertTrue(activity.findViewById<android.widget.TextView>(R.id.todaySummary).text.startsWith("今天"))
            }
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "en")
    fun tabsUseEnglishLabels() {
        launchHome().use { scenario ->
            scenario.onActivity { activity ->
                val menu = bottomNavOf(activity).menu
                assertEquals("Today", menu.getItem(0).title.toString())
                assertEquals("Schedule", menu.getItem(1).title.toString())
                assertEquals("AI Chat", menu.getItem(2).title.toString())
                assertEquals("Tools", menu.getItem(3).title.toString())
                assertEquals("Settings", menu.getItem(4).title.toString())
                assertEquals(menu.getItem(0).title, activity.findViewById<android.widget.TextView>(R.id.todayTitle).text)
                assertTrue(activity.findViewById<android.widget.TextView>(R.id.todaySummary).text.startsWith("Today"))
            }
        }
    }

    @Test
    fun launchSelectsTodayTabAndFragmentByDefault() {
        launchHome().use { scenario ->
            scenario.onActivity { activity ->
                assertEquals(R.id.today, bottomNavOf(activity).selectedItemId)
                fragmentActivityOf(activity).supportFragmentManager.executePendingTransactions()
                val fragment = currentFragment(activity)
                assertTrue(
                    "expected ScheduleFragment but was $fragment",
                    fragment is TodayFragment
                )
                assertEquals(1, fragmentActivityOf(activity).supportFragmentManager.fragments.size)
            }
        }
    }

    @Test
    fun tappingEachTabSwapsFragmentByTagWithoutStacking() {
        launchHome().use { scenario ->
            scenario.onActivity { activity ->
                val nav = bottomNavOf(activity)
                fragmentActivityOf(activity).supportFragmentManager.executePendingTransactions()
                assertTrue(currentFragment(activity) is TodayFragment)

                val expected: List<Pair<Int, Class<out Fragment>>> = listOf(
                    R.id.schedule to ScheduleFragment::class.java,
                    R.id.chat to ConversationFragment::class.java,
                    R.id.tools to ToolsFragment::class.java,
                    R.id.settings to SettingsFragment::class.java,
                    R.id.today to TodayFragment::class.java
                )
                for ((tabId, fragmentClass) in expected) {
                    nav.selectedItemId = tabId
                    fragmentActivityOf(activity).supportFragmentManager.executePendingTransactions()
                    val fragment = currentFragment(activity)
                    assertTrue(
                        "tab $tabId: expected ${fragmentClass.simpleName} but was $fragment",
                        fragmentClass.isInstance(fragment)
                    )
                    // 按 tag 挂载：当前 fragment 必须能通过其 tag 找回，且容器内只有一个。
                    assertEquals(
                        fragment,
                        fragmentActivityOf(activity).supportFragmentManager.findFragmentByTag(fragmentClass.name)
                    )
                    assertEquals(1, fragmentActivityOf(activity).supportFragmentManager.fragments.size)
                }
                assertEquals(0, fragmentActivityOf(activity).supportFragmentManager.backStackEntryCount)
            }
        }
    }

    @Test
    fun settingsExposePermissionManagementEntry() {
        launchHome().use { scenario ->
            scenario.onActivity { activity ->
                bottomNavOf(activity).selectedItemId = R.id.settings
                fragmentActivityOf(activity).supportFragmentManager.executePendingTransactions()
                activity.findViewById<android.view.View>(R.id.permissionCenterButton).performClick()
                val intent = org.robolectric.Shadows.shadowOf(activity).nextStartedActivity
                assertEquals(com.example.qqaihelper.ui.PermissionCenterActivity::class.java.name, intent.component?.className)
            }
        }
    }

    @Test
    fun settingsExposeNotificationProcessingHistory() {
        launchHome().use { scenario ->
            scenario.onActivity { activity ->
                bottomNavOf(activity).selectedItemId = R.id.settings
                fragmentActivityOf(activity).supportFragmentManager.executePendingTransactions()
                activity.findViewById<android.view.View>(R.id.notificationHistoryButton).performClick()
                val intent = org.robolectric.Shadows.shadowOf(activity).nextStartedActivity
                assertEquals(NotificationHistoryActivity::class.java.name, intent.component?.className)
            }
        }
    }

    @Test
    fun recreateRetainsSelectedTabAndFragment() {
        launchHome().use { scenario ->
            scenario.onActivity { activity ->
                bottomNavOf(activity).selectedItemId = R.id.tools
                fragmentActivityOf(activity).supportFragmentManager.executePendingTransactions()
                assertTrue(currentFragment(activity) is ToolsFragment)
            }

            scenario.recreate()

            scenario.onActivity { activity ->
                assertEquals(R.id.tools, bottomNavOf(activity).selectedItemId)
                fragmentActivityOf(activity).supportFragmentManager.executePendingTransactions()
                val fragment = currentFragment(activity)
                assertTrue(
                    "after recreate expected ToolsFragment but was $fragment",
                    fragment is ToolsFragment
                )
                assertEquals(1, fragmentActivityOf(activity).supportFragmentManager.fragments.size)
            }
        }
    }

    @Test
    fun dayNightThemeResolvesDistinctPalettes() {
        var dayPrimary = 0
        launchHome().use { scenario ->
            scenario.onActivity { activity ->
                dayPrimary = themePrimaryOf(activity)
            }
        }

        RuntimeEnvironment.setQualifiers("+night")
        launchHome().use { scenario ->
            scenario.onActivity { activity ->
                val nightPrimary = themePrimaryOf(activity)
                assertNotEquals(
                    "values 与 values-night 主题必须分别解析浅/深 Material3 调色板 " +
                        "(day=$dayPrimary, night=$nightPrimary)",
                    dayPrimary,
                    nightPrimary
                )
            }
        }
    }
}
