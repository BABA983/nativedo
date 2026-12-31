package io.github.baba983.nativedo.app

import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.core.graphics.Insets
import androidx.core.view.DisplayCutoutCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.filters.SdkSuppress
import io.github.baba983.nativedo.messagecenter.MessageCenterFragment
import io.github.baba983.nativedo.settings.AppearanceFragment
import io.github.baba983.nativedo.topic.TopicFragment
import io.github.baba983.nativedo.topic.TopicListFragment
import org.junit.Assert.*
import org.junit.Test
import org.telegram.messenger.LiteMode
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.SharedConfig
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Cells.ChatListCell
import org.telegram.ui.Cells.DialogCell
import org.telegram.ui.Components.ChatActivityEnterView
import org.telegram.ui.Components.ColorPicker
import org.telegram.ui.Components.FragmentSearchField
import org.telegram.ui.Components.ScrollSlidingTextTabStrip
import org.telegram.ui.Components.ViewPagerFixed
import org.telegram.ui.DialogsActivity
import org.telegram.ui.MainTabsLayout
import org.telegram.ui.ThemePreviewActivity
import org.telegram.utils.glass.source.GlassSourceColor
import org.telegram.utils.glass.source.GlassSourceRenderNode

internal class ShellWindowTest : ShellFixture() {
    private fun home() {
        launch()
        await("loaded home") { page is TopicListFragment && "latest.json" in site.requestPaths }
    }

    private fun openTopic() {
        scenario.onActivity { it.present(TopicFragment.forTopic(1L, "Topic")) }
        await("topic") { page is TopicFragment }
    }

    @Test
    fun appearanceResizesAlreadyLoadedTopics() {
        home()
        fun NativeDoActivity.rowHeight() = views(page.fragmentView).filterIsInstance<DialogCell>()
            .firstOrNull { it.isShown && it.height > 0 }?.height
        await("topic rows") { rowHeight() != null }
        val original = SharedConfig.useThreeLinesLayout
        val prefs = context.getSharedPreferences("mainconfig", 0)
        val saved = prefs.contains("useThreeLinesLayout")
        var before = 0
        try {
            scenario.onActivity {
                before = it.rowHeight()!!
                it.present(AppearanceFragment())
            }
            await("appearance") { page is AppearanceFragment }
            scenario.onActivity {
                val list = (it.page as AppearanceFragment).listView
                list.layoutManager.scrollToPositionWithOffset(list.findPositionByItemId(31), 0)
            }
            await("list layout choices") { views(page.fragmentView).any { it is ChatListCell && it.isShown } }
            scenario.onActivity {
                val choices = views(it.page.fragmentView).filterIsInstance<ChatListCell>().single()
                assertTrue(choices.getChildAt(if (original) 0 else 1).performClick())
                assertEquals(!original, prefs.getBoolean("useThreeLinesLayout", original))
                it.onBackPressed()
            }
            await("resized topic rows") {
                page is TopicListFragment && rowHeight()?.let { if (original) it < before else it > before } == true
            }
        } finally {
            scenario.onActivity {
                SharedConfig.setUseThreeLinesLayout(original)
                if (!saved) prefs.edit().remove("useThreeLinesLayout").apply()
            }
        }
    }

    @Test
    fun reopeningSearchDuringCloseKeepsItsHeader() {
        home()
        scenario.onActivity {
            val feed = it.page as TopicListFragment
            val field = views(feed.fragmentView).filterIsInstance<FragmentSearchField>().single().editText
            assertTrue(field.performClick())
            val background = feed.actionBar.backgroundColor
            assertNotEquals(0, background)
            assertFalse(feed.onBackPressed(true))
            assertTrue(field.performClick())
            assertEquals(background, feed.actionBar.backgroundColor)
            assertFalse(feed.onBackPressed(true))
        }
        await("feed header") { page.actionBar.backgroundColor == 0 }
    }

    @Test
    fun messageTabFollowsThePageThroughRapidTaps() {
        home()
        tapTab(1)
        await("messages") { page is MessageCenterFragment }
        scenario.onActivity {
            val tree = views(it.page.fragmentView)
            val strip = tree.filterIsInstance<ScrollSlidingTextTabStrip>().first()
            val pager = tree.filterIsInstance<ViewPagerFixed>().first()
            assertTrue(strip.tabsContainer.getChildAt(2).performClick())
            if (pager.isManualScrolling) {
                assertTrue(strip.tabsContainer.getChildAt(1).performClick())
                assertEquals(2, pager.nextPosition)
            }
            assertEquals(pager.currentPosition, strip.currentTabId)
        }
        await("chat page and highlight") {
            val tree = views(page.fragmentView)
            tree.filterIsInstance<ViewPagerFixed>().first().currentPosition == 2 &&
                tree.filterIsInstance<ScrollSlidingTextTabStrip>().first().currentTabId == 2
        }
    }

    @Test
    fun predictiveBackCancelsThenCommitsExactlyOnePop() {
        home()
        openTopic()
        for (cancel in listOf(true, false)) {
            scenario.onActivity {
                assertTrue(it.onBackPressed(false))
                assertTrue(it.layout.onBackStarted(0f, 600f))
                it.layout.onBackProgress(0.5f)
                assertEquals(2, it.layout.fragmentStack.size)
                assertTrue(it.layout.innerTranslationX > 0f)
                assertTrue(it.layout.containerView.translationX > 0f)
                if (cancel) it.layout.onBackCancelled() else {
                    assertTrue(it.onBackPressed(true))
                    it.layout.onBackInvoked()
                }
            }
            await("settled back gesture") {
                layout.innerTranslationX == 0f && layout.containerView.translationX == 0f && !layout.isSwipeInProgress
            }
            scenario.onActivity {
                assertEquals(if (cancel) 2 else 1, it.layout.fragmentStack.size)
                assertTrue(if (cancel) it.page is TopicFragment else it.page is TopicListFragment)
            }
        }
    }

    @Test
    fun selectedAccentPreviewsChangesAndDiscardRestoresTheOriginal() {
        home()
        val theme = Theme.getCurrentTheme()
        val original = theme.getAccent(false)
        val color = original.accentColor
        val count = theme.themeAccents.size
        scenario.onActivity { it.present(AppearanceFragment()) }
        await("appearance") { page is AppearanceFragment }
        scenario.onActivity {
            val list = (it.page as AppearanceFragment).listView
            val header = (0 until list.adapter.itemCount).first { index -> list.adapter.getItem(index).text == "主题" }
            list.layoutManager.scrollToPositionWithOffset(header, 0)
        }
        await("selected accent") {
            page is AppearanceFragment && views(page.fragmentView).any { it.isSelected && it.tag === original }
        }
        scenario.onActivity { activity ->
            assertTrue(views(activity.page.fragmentView).first { it.isSelected && it.tag === original }.performClick())
        }
        await("accent editor") { page is ThemePreviewActivity }
        scenario.onActivity { activity ->
            val editor = activity.page
            assertFalse(editor.onBackPressed(false))
            assertSame(theme, Theme.getPreviousTheme())
            val picker = views(editor.fragmentView).filterIsInstance<ColorPicker>().single()
            views(picker).filterIsInstance<EditText>().single { it.isEnabled }.setText("3275AC")
        }
        await("changed preview color") { theme.getAccent(false).accentColor != color }
        scenario.onActivity { activity ->
            val editor = activity.page
            assertFalse(editor.onBackPressed(true))
            val dialog = editor.visibleDialog as AlertDialog
            assertTrue(dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).performClick())
        }
        await("restored appearance") { page is AppearanceFragment && Theme.getPreviousTheme() == null }
        assertSame(original, theme.getAccent(false))
        assertEquals(color, original.accentColor)
        assertEquals(count, theme.themeAccents.size)
    }

    @Test
    fun switchingThemesKeepsThePageTabsAndMessageBus() {
        home()
        await("live feed") { container.messageBusSession.clientId != null }
        val client = container.messageBusSession.clientId
        val original = Theme.getCurrentTheme()
        val dark = Theme.isCurrentThemeDark()
        lateinit var pageView: View
        lateinit var tabs: MainTabsLayout
        scenario.onActivity {
            pageView = it.page.fragmentView
            tabs = views(it.window.decorView).filterIsInstance<MainTabsLayout>().single()
            assertEquals(4, tabs.childCount)
            assertEquals("我的", tabs.getChildAt(3).contentDescription)
        }
        try {
            for (toDark in listOf(!dark, dark)) {
                scenario.onActivity {
                    NotificationCenter.getGlobalInstance().postNotificationName(
                        NotificationCenter.needSetDayNightTheme, Theme.getTheme(if (toDark) "Dark Blue" else "Blue"),
                        false, null, -1, toDark, null, null, null, true,
                    )
                }
                await("theme switch") { Theme.isCurrentThemeDark() == toDark && !DialogsActivity.switchingTheme }
                scenario.onActivity {
                    assertSame(pageView, it.page.fragmentView)
                    assertSame(tabs, views(it.window.decorView).filterIsInstance<MainTabsLayout>().single())
                    assertEquals(client, container.messageBusSession.clientId)
                    assertEquals(it.page.isLightStatusBar(), it.window.decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR != 0)
                }
            }
        } finally {
            scenario.onActivity { Theme.applyTheme(original, false, false) }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 30)
    fun asymmetricCutoutsAndKeyboardLeaveTabsAndReplyReachable() {
        home()
        val system = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 31, 0, 0))
            .setInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 31, 0, 0))
            .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 37))
            .setInsetsIgnoringVisibility(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 37))
            .setDisplayCutout(DisplayCutoutCompat(android.graphics.Rect(17, 0, 29, 0), emptyList()))
            .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(17, 0, 29, 0))
            .setInsetsIgnoringVisibility(WindowInsetsCompat.Type.displayCutout(), Insets.of(17, 0, 29, 0))
            .build()
        lateinit var root: View
        fun bottom(view: View) = IntArray(2).also { view.getLocationInWindow(it) }[1] + view.height
        // Lay out before the window can replace these synthetic insets with the device's own.
        fun apply(insets: WindowInsetsCompat) {
            ViewCompat.dispatchApplyWindowInsets(root, insets)
            root.measure(View.MeasureSpec.makeMeasureSpec(root.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(root.height, View.MeasureSpec.EXACTLY))
            root.layout(root.left, root.top, root.right, root.bottom)
        }
        await("root layout") { window.decorView.isLaidOut }
        scenario.onActivity {
            root = it.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
            apply(system)
            val tabs = views(root).filterIsInstance<MainTabsLayout>().single()
            val wrapper = tabs.parent as View
            assertEquals(17, wrapper.paddingLeft)
            assertEquals(29, wrapper.paddingRight)
            // The glass shadow can extend past the safe area; no tap target can.
            for (i in 0 until tabs.childCount) {
                val tab = tabs.getChildAt(i)
                val left = IntArray(2).also { tab.getLocationInWindow(it) }[0]
                assertTrue(tab.width > 0 && left >= 17 && left + tab.width <= root.width - 29)
            }
            assertEquals(37, bottom(root) - bottom(tabs))
        }
        openTopic()
        val keyboard = WindowInsetsCompat.Builder(system)
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, 260))
            .setVisible(WindowInsetsCompat.Type.ime(), true).build()
        await("composer above keyboard") {
            apply(keyboard)
            val composer = views(root).filterIsInstance<ChatActivityEnterView>().single()
            composer.isShown && composer.height > 0 && bottom(composer) <= bottom(root) - 260
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 31)
    fun topicMenuGlassUsesTheDevicePerformancePreset() {
        home()
        val power = LiteMode.getPowerSaverLevel()
        val flags = LiteMode.getValue(true)
        val previous = org.telegram.messenger.MessagesController.getGlobalMainSettings().getInt("overrideDevicePerformanceClass", -1)
        try {
            for (high in listOf(false, true)) {
                scenario.onActivity {
                    LiteMode.setPowerSaverLevel(0)
                    SharedConfig.overrideDevicePerformanceClass(if (high) SharedConfig.PERFORMANCE_CLASS_HIGH else SharedConfig.PERFORMANCE_CLASS_LOW)
                    LiteMode.setAllFlags(if (high) LiteMode.PRESET_HIGH else LiteMode.PRESET_LOW)
                }
                openTopic()
                scenario.onActivity {
                    val bar = it.page.actionBar
                    val drawable = checkNotNull(bar.createMenuGlass(bar))
                    assertTrue(if (high) drawable.source is GlassSourceRenderNode else drawable.source is GlassSourceColor)
                    it.onBackPressed()
                }
                await("feed") { page is TopicListFragment }
            }
        } finally {
            scenario.onActivity {
                SharedConfig.overrideDevicePerformanceClass(previous)
                LiteMode.setAllFlags(flags)
                LiteMode.setPowerSaverLevel(power)
            }
        }
    }
}
