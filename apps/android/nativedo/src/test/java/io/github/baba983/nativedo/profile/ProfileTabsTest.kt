package io.github.baba983.nativedo.profile

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.RectF
import android.net.Uri
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.decoder.Decoder
import com.google.zxing.qrcode.detector.Detector
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import io.github.baba983.nativedo.harness.UpstreamUiHarness
import io.github.baba983.nativedo.harness.awaitNote
import io.github.baba983.nativedo.harness.clickMenuItem
import io.github.baba983.nativedo.harness.contentListOf
import io.github.baba983.nativedo.harness.latestItemOptionsMenu
import io.github.baba983.nativedo.harness.menuItemLabels
import io.github.baba983.nativedo.harness.shadows.ShadowAnimatedFileNative
import io.github.baba983.nativedo.harness.shadows.ShadowConnectionsManager
import io.github.baba983.nativedo.harness.shadows.ShadowIntro
import io.github.baba983.nativedo.harness.shadows.ShadowMediaController
import io.github.baba983.nativedo.harness.shadows.ShadowMrzRecognizer
import io.github.baba983.nativedo.harness.shadows.ShadowNativeByteBuffer
import io.github.baba983.nativedo.harness.shadows.ShadowRLottieNative
import io.github.baba983.nativedo.harness.shadows.ShadowSQLiteCursor
import io.github.baba983.nativedo.harness.shadows.ShadowSQLiteDatabase
import io.github.baba983.nativedo.harness.shadows.ShadowSQLitePreparedStatement
import io.github.baba983.nativedo.harness.shadows.ShadowUtilities
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.LiteMode
import org.telegram.messenger.LocaleController
import org.telegram.messenger.R
import org.telegram.messenger.SharedConfig
import org.telegram.ui.ActionBar.BottomSheet
import org.telegram.ui.ActionBar.SimpleTextView
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.RecyclerListView
import org.telegram.ui.Components.ViewPagerFixed
import org.telegram.ui.QrShare.QrShareView
import java.io.ByteArrayOutputStream
import java.io.IOException
import javax.xml.parsers.SAXParserFactory

// Telegram's SvgHelper reads localName while parsing qr_logo. The JDK's default SAX
// reader leaves it empty, so the writer gets a null logo and QrCodeLayer discards the code.
internal class QrSvgParserFactory : SAXParserFactory() {
    private val factory = SAXParserFactory::class.java.getMethod("newDefaultNSInstance").invoke(null) as SAXParserFactory
    override fun newSAXParser() = factory.newSAXParser()
    override fun getFeature(name: String) = factory.getFeature(name)
    override fun setFeature(name: String, value: Boolean) = factory.setFeature(name, value)
}

/**
 * The profile tab's three complaints, pinned by failure mode:
 *
 * <p>1. the reader's own tab must wear upstream's QR button top-left - and a pushed profile must
 * keep the back arrow - and the button must open a QR screen whose link is the profile's own site
 * URL;</p>
 * <p>2. the tab strip's indicator (position and text colours) must follow the pager through a
 * finger swipe, and the swipe must commit the tab the reader landed on - the page's stream is
 * asked for, the strip ends on the new tab;</p>
 * <p>3. the media header must turn on exactly when the tab area pins under the action bar (and
 * off when it scrolls back down), with the animation between the two states actually running;</p>
 * <p>4. the header overflow must open in the bar's own in-place overlay (upstream's sub-menu
 * route), not in a window dropping from the top, and its entries must copy/share the profile.</p>
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    application = ApplicationLoader::class,
    instrumentedPackages = ["org.telegram"],
    qualifiers = "w411dp-h914dp-xxhdpi",
    shadows = [
        ShadowConnectionsManager::class,
        ShadowNativeByteBuffer::class,
        ShadowUtilities::class,
        ShadowMediaController::class,
        ShadowIntro::class,
        ShadowMrzRecognizer::class,
        ShadowRLottieNative::class,
        ShadowAnimatedFileNative::class,
        ShadowSQLiteDatabase::class,
        ShadowSQLiteCursor::class,
        ShadowSQLitePreparedStatement::class,
    ],
)
internal class ProfileTabsTest {

    @get:org.junit.Rule val harness = UpstreamUiHarness()
    private val site = FakeDiscourseSite()

    @Before
    fun setUp() {
        site.start()
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
    }

    @After
    fun tearDown() {
        NativeDo.setContainerFactory { context -> site.authenticatedContainer(context) }
        site.stop()
    }

    @Test
    fun activityMenusCopyAndShareThePressedFloorAndATapStillOpensIt() {
        site.serveFixture("u/baba.json", "user-profile.json")
        site.serveJsonFor("user_actions.json") { path ->
            val filter = path.substringAfter("filter=").substringBefore('&')
            val rows = JSONObject(actionsPage(filter, 0)).getJSONArray("user_actions")
            // Two actions on the same topic. Neither the topic id nor post_id identifies the floor.
            val second = rows.getJSONObject(1).put("topic_id", 3000).put("title", "社区使用指南")
            if (filter == "4") second.remove("post_number") else second.put("post_number", if (filter == "5") 17 else 36)
            JSONObject().put("user_actions", org.json.JSONArray().put(rows.getJSONObject(0)).put(second)).toString()
        }
        harness.bootApp()
        harness.await("the home rows") { listRowCount() == 2 }
        val profile = ProfileFragment.forUser("baba", "Baba")
        harness.present(profile)
        val media = awaitMedia(profile)
        val outer = listView()!!
        (outer.layoutManager as androidx.recyclerview.widget.LinearLayoutManager)
            .scrollToPositionWithOffset(field<Int>(profile, "mediaRow"), -outer.paddingTop)
        harness.layoutApp()
        val clipboard = harness.activity.getSystemService(android.content.ClipboardManager::class.java)!!
        fun secondRow(): View? {
            val page = media.pager.viewPages[0] as? ViewGroup ?: return null
            val inner = page.getChildAt(0) as RecyclerListView
            return inner.findViewHolderForAdapterPosition(1)?.itemView
        }
        listOf("t/3000", "t/3000/17", "t/3000/36").forEachIndexed { tab, path ->
            if (tab > 0) media.tabStrip.tabsContainer.getChildAt(tab).performClick()
            harness.idleClock(500)
            harness.await("the selected activity page $tab") {
                val page = media.pager.viewPages[0] as? ViewGroup
                media.currentTab == tab && (page?.getChildAt(0) as? RecyclerListView)?.adapter?.itemCount == 2
            }
            outer.requestLayout()
            harness.layoutApp()
            harness.await("the activity rows for tab $tab") { secondRow() != null }
            for (label in listOf("复制链接", "分享")) {
                val row = secondRow()!!
                assertTrue(row.createAccessibilityNodeInfo().isLongClickable)
                assertTrue(row.performAccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, null))
                harness.idleClock(500)
                val menu = latestItemOptionsMenu(harness.activity)
                assertEquals(listOf("复制链接", "分享"), menuItemLabels(menu))
                if (tab == 1 && label == "复制链接") {
                    harness.renderComposite(".amp/in/artifacts/nativedo/profile-reply-menu.png")
                }
                clickMenuItem(menu, label)
                harness.idleClock(500)
                assertSame(profile, harness.visibleFragment())
                if (label == "复制链接") {
                    assertEquals(site.url(path), clipboard.primaryClip?.getItemAt(0)?.text?.toString())
                } else {
                    val chooser = org.robolectric.Shadows.shadowOf(harness.activity).nextStartedActivity
                    assertEquals(Intent.ACTION_CHOOSER, chooser.action)
                    val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
                    assertEquals(Intent.ACTION_SEND, send.action)
                    assertEquals(site.url(path), send.getStringExtra(Intent.EXTRA_TEXT))
                }
            }
        }
        assertTrue(secondRow()!!.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        harness.await("the liked post to open") { harness.visibleFragment() is io.github.baba983.nativedo.topic.TopicFragment }
        val args = harness.visibleFragment()!!.arguments!!
        assertEquals(3000L, args.getLong("topic_id"))
        assertEquals(36, args.getInt("floor"))
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun failedBookmarksAndBadgesRetryOnTheirOwnPageAndOnlySuccessCanSayEmpty() {
        site.serveFixture("u/baba.json", "user-profile.json")
        site.serveJson("user_actions.json", """{"user_actions":[]}""")
        val routes = listOf("u/baba/bookmarks.json", "user-badges/baba.json")
        routes.forEach { route ->
            site.serveResponse(route) { okhttp3.mockwebserver.MockResponse().setResponseCode(502) }
        }
        harness.bootApp()
        harness.await("feed") { listRowCount() == 2 }
        val profile = ProfileFragment.forUser("baba", "Baba")
        harness.present(profile)
        harness.await("loaded profile") { site.requestPaths.contains("u/baba.json") && site.requestPaths.contains("user_actions.json") }
        val media = awaitMedia(profile)
        val outer = listView()!!
        outer.scrollToPosition(field<Int>(profile, "mediaRow"))
        harness.layoutApp()
        harness.idleClock(300)
        routes.forEachIndexed { index, route ->
            media.tabStrip.tabsContainer.getChildAt(index + 3).performClick()
            harness.idleClock(500)
            harness.layoutApp()
            val page = media.pager.viewPages[0] as ViewGroup
            val empty = page.getChildAt(2) as org.telegram.ui.Components.EmptyTextProgressView
            fun text() = io.github.baba983.nativedo.harness.textsOf(empty).joinToString()
            harness.await("$route failed, not empty") { empty.isShown && empty.isClickable && "点一下重试" in text() }
            assertEquals(1, site.queriesFor(route).size)
            outer.requestLayout()
            harness.layoutApp()
            harness.idleClock(400)
            if (index == 0) harness.renderApp("profile-bookmarks-retry") else harness.renderApp("profile-badges-retry")
            assertTrue("$empty in $page, pager=${media.pager}, media=$media", empty.width > 0 && empty.height > 0)
            site.serveResponse(route) {
                okhttp3.mockwebserver.MockResponse().setHeader("Content-Type", "application/json")
                    .setBody(if (index == 0) """{"bookmarks":[]}""" else """{"user_badges":[],"badges":[]}""")
            }
            empty.performClick()
            val expected = if (index == 0) "还没有书签" else "还没有徽章"
            harness.await("$expected only after a successful read") { empty.isShown && !empty.isClickable && expected in text() }
            assertEquals(2, site.queriesFor(route).size)
        }
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun ownActionsKeepThreeTouchTargetsAcrossAccountChangesAndFreshViews() {
        site.serveFixture("u/baba.json", "user-profile.json")
        site.serveJson("u/carol.json", harness.fixture("user-profile.json").replace("baba", "carol"))
        harness.bootApp()
        harness.await("home") { listRowCount() == 2 }
        val own = ProfileFragment.forRoot("baba", "Baba")
        harness.present(own)
        fun checkRow(page: ProfileFragment, name: String): ProfileActionsView {
            harness.await(name) { harness.layoutApp(); detailValue("信任等级") == "3" && page.hasAction(ProfileActionsView.KEY_BOOKMARKS) }
            repeat(25) { harness.idleClock(20); harness.drawApp() }
            harness.renderApp(name)
            val row = field<ProfileActionsView>(page, "actionsView")
            val nodes = row.accessibilityNodeProvider
            assertEquals(3, nodes.createAccessibilityNodeInfo(View.NO_ID)!!.childCount)
            val hits = mutableListOf<Int>()
            row.setOnActionClickListener { key, _, _ -> hits.add(key) }
            val keys = listOf(ProfileActionsView.KEY_BOOKMARKS, ProfileActionsView.KEY_SETTINGS, ProfileActionsView.KEY_SHARE)
            for ((index, key) in keys.withIndex()) {
                val node = nodes.createAccessibilityNodeInfo(key)!!
                val bounds = android.graphics.Rect().also { node.getBoundsInParent(it) }
                val x = row.width * (index + .5f) / 3
                assertTrue("$key: $bounds", bounds.contains(x.toInt(), bounds.centerY()))
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    MotionEvent.obtain(0, 10, action, x, bounds.exactCenterY(), 0).also {
                        row.dispatchTouchEvent(it); it.recycle()
                    }
                }
            }
            harness.idleClock(500)
            assertEquals(keys, hits)
            return row
        }
        val original = checkRow(own, "profile-own-first")
        kotlinx.coroutines.runBlocking { NativeDo.container(harness.context).sessionCoordinator.completeLoginFromDeviceKey("carol") }
        harness.await("account change") { "u/carol.json" in site.requestPaths }
        assertSame(original, checkRow(own, "profile-own-rebound"))
        val fresh = ProfileFragment.forRoot("carol", "Carol")
        harness.present(fresh)
        checkRow(fresh, "profile-own-fresh")
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun slowReleasesSnapToTheWholeHeaderActionsAndRows() {
        site.serveFixture("u/baba.json", "user-profile.json")
        harness.bootApp()
        harness.await("home") { listRowCount() == 2 }
        harness.present(ProfileFragment.forUser("baba", "Baba"))
        harness.await("profile") { harness.layoutApp(); detailValue("信任等级") == "3" }
        val list = listView()!!
        val manager = list.layoutManager!!
        fun height() = manager.getDecoratedTop(manager.findViewByPosition(0)!!)
        repeat(20) { harness.idleClock(20); harness.drawApp() }
        fun releaseAt(dp: Int, target: Int, end: Int) {
            list.scrollBy(0, height() - AndroidUtilities.dp(dp.toFloat()))
            val now = android.os.SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, end)) {
                MotionEvent.obtain(now, now + action * 100L, action, list.width / 2f, list.height / 2f, 0).also {
                    list.onTouchEvent(it); it.recycle()
                }
            }
            harness.idleClock(750)
            harness.renderApp("profile-snap-$target")
            assertEquals("release at $dp", AndroidUtilities.dp(target.toFloat()), height())
        }
        releaseAt(150, 226, MotionEvent.ACTION_UP)
        releaseAt(120, 74, MotionEvent.ACTION_UP)
        releaseAt(36, 0, MotionEvent.ACTION_CANCEL)
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The reader's own tab: the top-left button is the QR glyph (upstream's
     * ProfileActivity:2480-2491 with hasMainTabs) and it opens the QR screen for
     * `https://<site>/u/<username>`; another reader's profile keeps the back arrow.
     */
    @Test
    fun theOwnTabWearsTheQrButtonAndItOpensTheProfilesLink() {
        val key = SAXParserFactory::class.java.name
        val previous = System.setProperty(key, QrSvgParserFactory::class.java.name)
        try {
            checkProfileQr()
        } finally {
            if (previous == null) System.clearProperty(key) else System.setProperty(key, previous)
        }
    }

    private fun checkProfileQr() {
        site.serveFixture("u/baba.json", "user-profile.json")

        harness.bootApp()
        harness.await("the topic list to load") { listRowCount() == 2 }

        val own = ProfileFragment.forRoot("baba", "Baba")
        harness.present(own)
        harness.await("the profile") { site.requestPaths.contains("u/baba.json") }
        harness.await("the profile's rows") { harness.layoutApp(); detailValue("信任等级") == "3" }

        val ownBar = field<org.telegram.ui.ActionBar.SimpleActionBar>(own, "simpleActionBar")
        val ownButton = ownBar.getBackButton()
        assertNotNull("the own tab has no top-left button", ownButton)
        assertEquals(
            "the own tab's top-left is the QR button",
            LocaleController.getString(R.string.QrCode),
            ownButton.contentDescription,
        )

        ownButton.performClick()
        harness.idle()
        harness.await("the QR screen") { harness.topFragment() is ProfileQrFragment }
        val qr = harness.topFragment() as ProfileQrFragment
        assertEquals(
            "the QR link is the profile's own site URL",
            site.baseUrl.trimEnd('/') + "/u/baba",
            qr.getLink(),
        )
        harness.layoutApp()
        harness.drawApp()
        harness.idleClock(1200)
        assertEquals(qr.getLink(), ((qr.fragmentView as ViewGroup).getChildAt(0) as QrShareView).currentLink)

        // Decode the screen, not just the card's input URL. A long name overflows version 3/M.
        fun checkQr(bitmap: Bitmap, url: String, version: Int) {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val source = RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
            bitmap.recycle()
            val bits = Detector(BinaryBitmap(HybridBinarizer(source)).blackMatrix).detect().bits
            assertEquals(17 + 4 * version, bits.width)
            val decoded = Decoder().decode(bits)
            assertEquals(url, decoded.text)
            assertEquals("M", decoded.ecLevel)
        }
        fun capture(name: String) = BitmapFactory.decodeFile(harness.renderApp(name).absolutePath)
        checkQr(capture("profile-qr"), qr.getLink(), 3)
        val username = "reader_with_a_long_username_123"
        val link = "https://linux.do/u/$username"
        val longCard = ProfileQrFragment.forProfile(username, username, null, link)
        harness.present(longCard)
        harness.await("the long profile QR") { harness.topFragment() === longCard }
        harness.drawApp()
        harness.idleClock(1200)
        checkQr(capture("profile-qr-long"), link, 4)
        val scene = (longCard.fragmentView as ViewGroup).getChildAt(0) as QrShareView
        val activity = shadowOf(harness.activity)
        fun tap(rect: String) {
            val bounds = field<RectF>(scene, rect)
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(0, 10, action, bounds.centerX(), bounds.centerY(), 0)
                scene.dispatchTouchEvent(event)
                event.recycle()
            }
            harness.idleClock(500)
        }
        fun share(index: Int): Intent {
            tap("shareRect")
            val sheet = longCard.visibleDialog as BottomSheet
            assertEquals(listOf("分享二维码图片", "分享个人主页链接"), sheet.itemViews.map { it.textView.text.toString() })
            if (index == 1) harness.renderComposite(".amp/in/artifacts/nativedo/profile-qr-share.png")
            sheet.dismissWithButtonClick(index)
            harness.idleClock(600)
            harness.await("share chooser") { activity.peekNextStartedActivity() != null }
            val chooser = activity.nextStartedActivity
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            return chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        }
        val text = share(1)
        assertEquals("text/plain", text.type)
        assertEquals(link, text.getStringExtra(Intent.EXTRA_TEXT))
        val image = share(0)
        assertEquals("image/png", image.type)
        assertTrue(image.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val uri = image.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
        assertEquals("content", uri.scheme)
        harness.context.contentResolver.openInputStream(uri).use { checkQr(BitmapFactory.decodeStream(it), link, 4) }
        val metrics = harness.context.resources.displayMetrics
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        try {
            metrics.widthPixels = AndroidUtilities.dp(640f)
            metrics.heightPixels = AndroidUtilities.dp(360f)
            harness.layoutApp()
            checkQr(capture("profile-qr-landscape"), link, 4)
            fun save(): Intent {
                tap("saveRect")
                val picker = activity.nextStartedActivityForResult.intent
                assertEquals(Intent.ACTION_CREATE_DOCUMENT, picker.action)
                assertEquals("image/png", picker.type)
                return picker
            }
            val cancelled = Uri.parse("content://documents/cancelled.png")
            val discarded = ByteArrayOutputStream()
            shadowOf(harness.context.contentResolver).registerOutputStream(cancelled, discarded)
            activity.receiveResult(save(), Activity.RESULT_CANCELED, Intent().setData(cancelled))
            for (reject in listOf(true, false)) {
                val picker = save()
                val destination = Uri.parse("content://documents/qr-$reject.png")
                val output = object : ByteArrayOutputStream() {
                    override fun close() {
                        if (reject) throw IOException()
                        super.close()
                    }
                }
                shadowOf(harness.context.contentResolver).registerOutputStream(destination, output)
                activity.receiveResult(picker, Activity.RESULT_OK, Intent().setData(destination))
                harness.awaitNote(if (reject) "保存失败" else "已保存二维码")
                checkQr(BitmapFactory.decodeStream(output.toByteArray().inputStream()), link, 4)
            }
            assertEquals(0, discarded.size())
            tap("closeRect")
            harness.await("close returns to the previous code") { harness.topFragment() === qr }
            assertFalse(scene.isAttachedToWindow)
        } finally {
            metrics.widthPixels = width
            metrics.heightPixels = height
        }

        // A pushed profile is a step, not the reader's tab: back arrow, no QR.
        harness.present(ProfileFragment.forUser("baba", "Baba"))
        harness.await("the pushed profile") { harness.topFragment() is ProfileFragment && harness.topFragment() !== qr }
        val pushed = harness.topFragment() as ProfileFragment
        val pushedBar = field<org.telegram.ui.ActionBar.SimpleActionBar>(pushed, "simpleActionBar")
        assertEquals(
            "a pushed profile keeps the back arrow",
            LocaleController.getString(R.string.AccDescrGoBack),
            pushedBar.getBackButton().contentDescription,
        )
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The overflow opens in place. With no overlay provider wired the sub-menu falls back to
     * {@code ActionBarPopupWindow} (a window dropping from the top); upstream's pill route is
     * {@code SimpleActionBarMenuOverlay}, attached to the fragment root and opened from the
     * button's own rect. The entries must still act: copy puts the profile link on the clipboard.
     */
    @Test
    fun theOverflowOpensInTheBarsOwnOverlayAndCopiesTheLink() {
        // The menu's frosted glass records a display list on a real frame; with blur off the
        // factory is the provider's flat colour instead, which still draws the panel's shape.
        SharedConfig.overrideDevicePerformanceClass(SharedConfig.PERFORMANCE_CLASS_HIGH)
        LiteMode.setAllFlags(LiteMode.PRESET_HIGH)
        try {
            assertOverflowOpensInOverlay()
        } finally {
            SharedConfig.overrideDevicePerformanceClass(-1)
            LiteMode.setAllFlags(LiteMode.PRESET_LOW)
        }
    }

    private fun assertOverflowOpensInOverlay() {
        site.serveFixture("u/baba.json", "user-profile.json")

        harness.bootApp()
        harness.await("the topic list to load") { listRowCount() == 2 }

        val own = ProfileFragment.forRoot("baba", "Baba")
        harness.present(own)
        harness.await("the profile's rows") { harness.layoutApp(); detailValue("信任等级") == "3" }

        val bar = field<org.telegram.ui.ActionBar.SimpleActionBar>(own, "simpleActionBar")
        val menu = bar.menu ?: throw AssertionError("the header has no menu")
        val overflow = menu.getItem(10)
            ?: throw AssertionError("the header has no overflow item")
        val entries = overflow.popupLayout
        assertNotNull("the share entry is there", entries.findViewWithTag(101))
        assertNotNull("the copy entry is there", entries.findViewWithTag(102))

        overflow.performClick()
        harness.idleClock(300)
        harness.layoutApp()
        harness.await("the menu overlay") {
            val overlay = own.getSimpleMenuOverlay()
            overlay != null && overlay.isOpened() && overlay.isShown(overflow)
        }
        val overlay = own.getSimpleMenuOverlay() ?: throw AssertionError("no menu overlay")
        assertSame("the overlay hangs in the fragment root", own.fragmentView, overlay.parent)
        assertEquals(
            "no window popup was used", null,
            field<Any?>(overflow, "popupWindow"),
        )
        // The overlay fades its glass in only once the growing shape has a recorded frame
        // (waitsForGlass); a few real draws give the engine those frames, as a device's do.
        repeat(4) {
            harness.layoutApp()
            harness.drawApp()
            harness.idleClock(120)
        }
        val menuOverlay = own.simpleMenuOverlay ?: throw AssertionError("no menu overlay")
        field<org.telegram.ui.Components.blur3.drawable.BlurredBackgroundDrawable>(
            menuOverlay, "glass",
        )?.buildDisplayList()
        harness.renderApp("profile-overflow-open")

        // Back closes the menu in place, before it can touch the tab host behind.
        assertTrue("the header has a back action while open", bar.hasBackAction())
        assertTrue("the back press is consumed by the header", bar.onBackPressed())
        harness.idleClock(300)
        assertFalse("the back press closed the menu", overlay.isOpened())

        overflow.performClick()
        harness.idleClock(300)
        assertTrue("the menu reopened", overlay.isOpened())

        val copyEntry = entries.findViewWithTag(102) as? View
            ?: throw AssertionError("no copy entry")
        copyEntry.performClick()
        harness.idleClock(300)
        val clipboard = harness.activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
            as android.content.ClipboardManager
        assertEquals(
            "the copy entry put the profile link on the clipboard",
            site.baseUrl.trimEnd('/') + "/u/baba",
            clipboard.primaryClip?.getItemAt(0)?.text?.toString(),
        )
        assertFalse("choosing an entry closed the menu", overlay.isOpened())
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The profile tab before the profile read answers. The glass capture must have a root by the
     * first post-draw; with blur off the profile's own capture still runs (its buttons ignore the
     * blur setting), so both paths are covered here. The delayed answer is what makes the real
     * site's timing reproducible under Robolectric.
     */
    @Test
    fun theProfileTabBindsItsGlassBeforeTheFirstDrawWithBlurOff() {
        assertProfileTabDrawsBeforeTheRead(blur = false)
    }

    @Test
    fun theProfileTabBindsItsGlassBeforeTheFirstDrawWithBlurOn() {
        assertProfileTabDrawsBeforeTheRead(blur = true)
    }

    private fun assertProfileTabDrawsBeforeTheRead(blur: Boolean) {
        SharedConfig.overrideDevicePerformanceClass(
            if (blur) SharedConfig.PERFORMANCE_CLASS_HIGH else SharedConfig.PERFORMANCE_CLASS_LOW,
        )
        LiteMode.setAllFlags(if (blur) LiteMode.PRESET_HIGH else LiteMode.PRESET_LOW)
        try {
            site.serveResponse("u/baba.json") {
                okhttp3.mockwebserver.MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody(harness.fixture("user-profile.json"))
                    .setBodyDelay(2, java.util.concurrent.TimeUnit.SECONDS)
            }

            harness.bootApp()
            harness.await("the topic list to load") { listRowCount() == 2 }
            // The failing path is the bottom "我的" tab, not a pushed profile: the tab host
            // creates and draws the page before the profile read has built its media row.
            harness.present(io.github.baba983.nativedo.app.NativeDoMainTabsActivity.forTab(3))
            // Robolectric's software draw does not dispatch the hidden post-draw view's
            // hardware callback; call the glass invalidation the emulator's post-draw reaches.
            forceGlassInvalidation(harness.visibleFragment() as ProfileFragment)
            repeat(5) {
                harness.drawApp()
                harness.idleClock(16)
            }
            assertTrue(
                "the profile tab stayed on screen",
                harness.visibleFragment() is ProfileFragment,
            )
            harness.assertNoTelegramSideEffects()
        } finally {
            SharedConfig.overrideDevicePerformanceClass(-1)
            LiteMode.setAllFlags(LiteMode.PRESET_LOW)
        }
    }

    /**
     * The strip's indicator follows the pager through a finger swipe: mid-drag it sits between the
     * two tabs (not parked on the first), and on release the strip and the screen agree on the tab
     * the reader landed on - the replies tab's own `filter=5` is asked for.
     */
    @Test
    fun theStripFollowsThePagerThroughASwipeAndCommitsOnRelease() {
        site.serveJsonFor("user_actions.json") { path ->
            val filter = path.substringAfter("filter=").substringBefore('&')
            val offset = path.substringAfter("offset=").substringBefore('&').toIntOrNull() ?: 0
            actionsPage(filter, offset)
        }
        site.serveFixture("u/baba.json", "user-profile.json")

        harness.bootApp()
        harness.await("the topic list to load") { listRowCount() == 2 }
        harness.present(ProfileFragment.forUser("baba", "Baba"))
        harness.await("the first tab's filter") {
            site.queriesFor("user_actions.json").any { it.contains("filter=4") }
        }

        val profile = harness.visibleFragment() as ProfileFragment
        val media = awaitMedia(profile)
        val strip = media.tabStrip
        val pager = media.pager
        val list = listView() ?: throw AssertionError("no profile list")
        // The tab area is the list's last row: it has to be on screen (bound and measured) before
        // a finger can touch its pager.
        list.scrollToPosition(field<Int>(profile, "mediaRow"))
        harness.layoutApp()
        harness.idleClock(100)
        assertTrue("the pager is laid out", pager.measuredWidth > 0 && pager.measuredHeight > 0)
        assertEquals("the strip starts on 话题", 0, strip.getCurrentTabId())

        swipe(pager, travelFraction = 0.8f, y = AndroidUtilities.dp(72f).toFloat())
        release(pager)
        harness.idleClock(500)
        assertEquals("a swipe just under the strip does not page", 0, strip.getCurrentTabId())

        val tabs = strip.getChildAt(0) as ViewGroup
        val firstTab = tabs.getChildAt(0)
        val secondTab = tabs.getChildAt(1)
        val indicatorAtRest = field<Int>(strip, "indicatorX")
        assertTrue(
            "the indicator starts inside the first tab",
            indicatorAtRest in firstTab.left..(firstTab.right + 1),
        )

        // A finger drag forward, held before release.
        swipe(pager, travelFraction = 0.8f)
        val indicatorMidDrag = field<Int>(strip, "indicatorX")
        val firstCenter = (firstTab.left + firstTab.right) / 2f
        val secondCenter = (secondTab.left + secondTab.right) / 2f
        println("profile strip: indicator at rest=$indicatorAtRest mid=$indicatorMidDrag centers=$firstCenter,$secondCenter")
        assertTrue(
            "mid-drag the indicator left the first tab",
            indicatorMidDrag > firstCenter + 1,
        )
        assertTrue(
            "mid-drag the indicator is still on its way to the second tab",
            indicatorMidDrag < secondCenter,
        )
        // The incoming tab's text has started interpolating away from the unselected colour.
        val unselected = Theme.getColor(Theme.key_profile_tabText)
        assertTrue(
            "the incoming tab's text is interpolating",
            (secondTab as android.widget.TextView).currentTextColor != unselected,
        )

        // Release: the pager settles on the second tab and the strip commits with it.
        release(pager)
        harness.idleClock(600)
        harness.await("the replies tab's own stream") {
            site.queriesFor("user_actions.json").any { it.contains("filter=5") && it.contains("offset=0") }
        }
        assertEquals("the pager landed on the second tab", 1, pager.getCurrentPosition())
        assertEquals("the strip followed the pager", 1, strip.getCurrentTabId())
        assertEquals("the screen's own tab", 1, media.getCurrentTab())
        val settled = field<Int>(strip, "indicatorX")
        assertTrue(
            "the indicator settled inside the second tab",
            settled in (secondTab.left - 1)..(secondTab.right + 1),
        )
        harness.assertNoTelegramSideEffects()
    }

    /**
     * The pin boundary: while the tab area's row is under the action bar the media header is on
     * (the counter line up, the strip open, the title in its player colour), and scrolling the
     * list back down takes it off again - through the animation, not by snapping.
     */
    @Test
    fun theMediaHeaderTogglesAtThePinBoundaryAndReverses() {
        site.serveFixture("u/baba.json", "user-profile.json")

        harness.bootApp()
        harness.await("the topic list to load") { listRowCount() == 2 }
        harness.present(ProfileFragment.forUser("baba", "Baba"))
        harness.await("the profile") { site.requestPaths.contains("u/baba.json") }
        val profile = harness.visibleFragment() as ProfileFragment
        val media = awaitMedia(profile)
        val list = listView() ?: throw AssertionError("no profile list")
        val strip = media.tabStrip
        assertFalse("the header starts off", field<Boolean>(profile, "mediaHeaderVisible"))
        val nameView = field<org.telegram.ui.ActionBar.SimpleTextView>(profile, "nameTextView")
        val restNameColor = nameView.getTextColor()
        val closedPadding = AndroidUtilities.dp(6f)
        assertEquals("the strip starts closed", closedPadding, strip.paddingLeft)

        // Scroll to the tab area: its row reaches the list's top and the header turns on.
        list.scrollToPosition(field<Int>(profile, "mediaRow"))
        layoutWithoutIdle()
        assertTrue("the tab area pinned to the top", media.top <= 0)
        assertTrue("pinned, so the media header is on", field<Boolean>(profile, "mediaHeaderVisible"))
        // The state does not snap: it is driven by an animator (ProfileActivity's 150 ms header set).
        val pinAnimator = field<android.animation.AnimatorSet?>(profile, "headerAnimatorSet")
        assertNotNull("the pin starts the media header animation", pinAnimator)
        assertTrue("the media header animation runs", pinAnimator!!.isRunning)
        harness.idleClock(300)
        // The counter's text arrives with the animator's first frame; this is the layout pass that
        // measures it (the harness draws only what was laid out since the last pass).
        harness.layoutApp()
        assertEquals(
            "the header animation reached its end",
            1.0f,
            field<Float>(profile, "mediaHeaderAnimationProgress"),
            0.001f,
        )
        val onlineLine = field<SimpleTextView>(profile, "onlineTextView")
        assertTrue("the strip opened", strip.paddingLeft < closedPadding)
        assertEquals("the subtitle names the selected tab", "话题", onlineLine.text.toString())
        assertEquals("the shorter subtitle is still centered", list.width / 2f,
            onlineLine.x + onlineLine.paddingLeft + onlineLine.exactWidth / 2f, 1f)
        val fade = field<View>(profile, "headerFadeView")
        assertSame("the fade belongs to the activity row", media, fade.parent)
        assertTrue("the fade is drawn behind the strip", media.indexOfChild(fade) < media.indexOfChild(strip))
        assertEquals("the fade is anchored to the screen top", 0f, list.y + media.y + fade.y, 1f)
        assertEquals(
            "the title took the media header's colour",
            Theme.getColor(Theme.key_player_actionBarTitle),
            nameView.getTextColor(),
        )
        harness.renderApp("profile-media-header-pinned")

        // Scrolling back down: the state reverses through the same animation. The scroll stops on a
        // row of the stats (above the tab area, inside the rows - not at the list's very top, which
        // overshoots into the header's pull-down stretch).
        list.scrollToPosition(field<Int>(profile, "mediaRow") - 4)
        layoutWithoutIdle()
        assertFalse("scrolled away, so the header is off again", field<Boolean>(profile, "mediaHeaderVisible"))
        val reverseAnimator = field<android.animation.AnimatorSet?>(profile, "headerAnimatorSet")
        assertNotNull("the reversal starts the media header animation", reverseAnimator)
        assertTrue("the reversal animation runs", reverseAnimator!!.isRunning)
        harness.idleClock(300)
        assertEquals(0.0f, field<Float>(profile, "mediaHeaderAnimationProgress"), 0.001f)
        assertEquals("the strip closed again", closedPadding, strip.paddingLeft)
        assertTrue("the subtitle returns to the reader's handle", onlineLine.text.toString().startsWith("@"))
        // Four rows above the tabs are still deep in the info block: the avatar has gone into the
        // cutout and the title is the glass header's dark title, not the profile's own colour.
        assertEquals(
            "the title takes the glass header's colour",
            Theme.getColor(Theme.key_windowBackgroundWhiteBlackText),
            nameView.getTextColor(),
        )
        harness.renderApp("profile-media-header-rest")

        // Back at the top the profile's own header is restored, with its own title colour.
        list.scrollToPosition(0)
        layoutWithoutIdle()
        harness.idleClock(300)
        assertEquals("the title's own colour is back at rest", restNameColor, nameView.getTextColor())
        harness.assertNoTelegramSideEffects()
    }

    // ------------------------------------------------------------------------------------------

    /** A first-tab header must follow measured bounds even when its scroll offset does not change. */
    @Test
    fun aProfileOpenedAsTheFirstTabPositionsItsHeaderWithoutAScroll() {
        site.serveFixture("u/baba.json", "user-profile.json")
        harness.bootApp()
        harness.await("the topic list") { listRowCount() == 2 }
        harness.present(io.github.baba983.nativedo.app.NativeDoMainTabsActivity.forTab(3))
        harness.await("the own profile") { harness.visibleFragment() is ProfileFragment }
        val profile = harness.visibleFragment() as ProfileFragment
        harness.await("the own profile's rows") { harness.layoutApp(); detailValue("信任等级") == "3" }
        repeat(25) { harness.idleClock(20); harness.drawApp() }

        val name = field<org.telegram.ui.ActionBar.SimpleTextView>(profile, "nameTextView")
        val avatar = field<View>(profile, "avatarContainer")
        val namePosition = IntArray(2)
        val avatarPosition = IntArray(2)
        name.getLocationOnScreen(namePosition)
        avatar.getLocationOnScreen(avatarPosition)
        assertEquals("the name is centered, not left at its construction margin",
            harness.width / 2f, namePosition[0] + name.getExactWidth() * name.scaleX / 2f, 4f)
        assertTrue("the name is below the avatar",
            namePosition[1] >= avatarPosition[1] + avatar.height * avatar.scaleY)
        assertTrue("the avatar clears the status bar", avatarPosition[1] >= AndroidUtilities.statusBarHeight)
        val root = profile.fragmentView
        val resizedWidth = harness.width - AndroidUtilities.dp(48f)
        root.measure(View.MeasureSpec.makeMeasureSpec(resizedWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(root.height, View.MeasureSpec.EXACTLY))
        root.layout(root.left, root.top, root.left + resizedWidth, root.bottom)
        name.getLocationOnScreen(namePosition)
        val rootPosition = IntArray(2)
        root.getLocationOnScreen(rootPosition)
        assertEquals("a later layout positions the header without waiting for a scroll",
            rootPosition[0] + resizedWidth / 2f,
            namePosition[0] + name.getExactWidth() * name.scaleX / 2f, 4f)
        harness.renderApp("profile-first-tab")
        harness.assertNoTelegramSideEffects()
    }

    @Test
    fun anotherUsersFourthTabScrollsTheirBadges() {
        site.serveJson("u/carol.json", harness.fixture("user-profile.json").replace("baba", "carol"))
        site.serveFixture("user-badges/carol.json", "user-badges.json")
        site.serveJson("user_actions.json", """{"user_actions":[]}""")
        harness.bootApp()
        harness.await("home") { listRowCount() == 2 }
        val profile = ProfileFragment.forUser("carol", "Carol")
        harness.present(profile)
        val media = awaitMedia(profile)
        val outer = listView()!!
        outer.scrollToPosition(field<Int>(profile, "mediaRow"))
        harness.layoutApp()
        assertEquals(4, media.tabStrip.tabsContainer.childCount)
        media.tabStrip.tabsContainer.getChildAt(3).performClick()
        harness.idleClock(500)
        outer.requestLayout()
        harness.await("visible badge rows") {
            harness.layoutApp()
            val page = media.pager.viewPages[0] as? ViewGroup
            val list = page?.getChildAt(0) as? RecyclerListView
            val row = list?.findViewHolderForAdapterPosition(0)?.itemView
            media.currentTab == 3 && row != null && row.isShown && row.width > 0 && row.height > 0
        }
        val badges = (media.pager.viewPages[0] as ViewGroup).getChildAt(0) as RecyclerListView
        harness.idleClock(600)
        harness.renderApp("profile-other-badges")
        assertTrue(badges.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null))
        harness.idleClock(1200)
        assertTrue("the fourth page can return to the profile", media.top > 0)
        assertFalse("u/carol/bookmarks.json" in site.requestPaths)
        harness.assertNoTelegramSideEffects()
    }

    /** Downward deltas unwind the page before the profile; inner deltas must not feed back to itself. */
    @Test
    fun pinnedActivityScrollingUnwindsTheInnerListBeforeTheProfile() {
        site.serveJsonFor("user_actions.json") { path ->
            actionsPage(path.substringAfter("filter=").substringBefore('&'), 0)
        }
        site.serveFixture("u/baba.json", "user-profile.json")
        harness.bootApp()
        harness.await("the topic list") { listRowCount() == 2 }
        harness.present(ProfileFragment.forRoot("baba", "Baba"))
        val profile = harness.visibleFragment() as ProfileFragment
        val media = awaitMedia(profile)
        val outer = listView()!!
        val manager = outer.layoutManager as androidx.recyclerview.widget.LinearLayoutManager
        manager.scrollToPositionWithOffset(field<Int>(profile, "mediaRow"), -outer.paddingTop)
        harness.layoutApp()
        harness.await("the activity rows") {
            harness.layoutApp()
            val page = media.pager.viewPages[0] as? ViewGroup
            (page?.getChildAt(0) as? RecyclerListView)?.adapter?.itemCount == 20
        }
        val inner = (media.pager.viewPages[0] as ViewGroup).getChildAt(0) as RecyclerListView
        val innerManager = inner.layoutManager as androidx.recyclerview.widget.LinearLayoutManager
        inner.scrollBy(0, AndroidUtilities.dp(240f))
        val before = innerManager.findFirstVisibleItemPosition()
        assertTrue("the page has scrolled beyond its first row", before > 0)
        val pinnedTop = media.top
        val consumed = IntArray(2)
        outer.startNestedScroll(androidx.core.view.ViewCompat.SCROLL_AXIS_VERTICAL)
        outer.dispatchNestedPreScroll(0, -AndroidUtilities.dp(120f), consumed, null)
        assertEquals("the downward scroll belongs to the activity page first",
            -AndroidUtilities.dp(120f), consumed[1])
        assertEquals("the profile stays pinned", pinnedTop, media.top)
        assertTrue("the activity page moved toward its beginning",
            innerManager.findFirstVisibleItemPosition() < before)
        outer.dispatchNestedPreScroll(0, -AndroidUtilities.dp(400f), consumed, null)
        assertEquals("only the remaining page offset belongs to the page",
            -AndroidUtilities.dp(120f), consumed[1])
        assertFalse(inner.canScrollVertically(-1))
        outer.scrollBy(0, -AndroidUtilities.dp(60f))
        assertTrue(media.top > pinnedTop)
        outer.stopNestedScroll()

        consumed.fill(0)
        inner.startNestedScroll(androidx.core.view.ViewCompat.SCROLL_AXIS_VERTICAL)
        inner.dispatchNestedPreScroll(0, AndroidUtilities.dp(80f), consumed, null)
        assertEquals("dragging the page pins the profile first", AndroidUtilities.dp(60f), consumed[1])
        assertEquals(pinnedTop, media.top)
        inner.scrollBy(0, AndroidUtilities.dp(120f))
        inner.dispatchNestedPreScroll(0, AndroidUtilities.dp(80f), consumed, null)
        assertEquals("an inner scroll is not re-consumed by that same list", 0, consumed[1])
        inner.stopNestedScroll()
        harness.idleClock(600)
        harness.renderApp("profile-activity-scroll")

        val backward = AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        val forward = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        assertTrue(outer.performAccessibilityAction(backward, null))
        harness.idleClock(1200)
        assertFalse("the page unwinds first", inner.canScrollVertically(-1))
        assertEquals(pinnedTop, media.top)
        assertTrue(inner.createAccessibilityNodeInfo().actionList.any { it.id == backward })
        assertTrue(inner.performAccessibilityAction(backward, null))
        harness.idleClock(1200)
        assertTrue("the profile moves once the page is at the top", media.top > pinnedTop)
        assertTrue(inner.performAccessibilityAction(forward, null))
        harness.idleClock(1200)
        assertEquals("the profile pins before the page moves", pinnedTop, media.top)
        assertFalse(inner.canScrollVertically(-1))
        assertTrue(outer.performAccessibilityAction(forward, null))
        harness.idleClock(1200)
        assertTrue("the page scrolls beyond the pinned header", inner.canScrollVertically(-1))
        harness.renderApp("profile-activity-accessibility-scroll")
        harness.assertNoTelegramSideEffects()
    }

    /** The emulator's post-draw invalidation, which Robolectric's software canvas skips. */
    private fun forceGlassInvalidation(profile: ProfileFragment) {
        var type: Class<*>? = profile.javaClass
        var glassField: java.lang.reflect.Field? = null
        while (type != null && glassField == null) {
            glassField = runCatching { type.getDeclaredField("simpleGlass") }.getOrNull()
            type = type.superclass
        }
        val glass = glassField!!.apply { isAccessible = true }.get(profile)
        val invalidate = glass.javaClass.getDeclaredMethod("invalidate", Int::class.javaPrimitiveType!!)
            .apply { isAccessible = true }
        invalidate.invoke(glass, 1)
    }

    private fun awaitMedia(profile: ProfileFragment): ProfileSharedMediaView {
        var media: ProfileSharedMediaView? = null
        harness.await("the tab area") {
            harness.layoutApp()
            media = field<ProfileSharedMediaView?>(profile, "mediaView")
            media != null
        }
        return media!!
    }

    private fun listRowCount(): Int = listView()?.adapter?.itemCount ?: 0

    /**
     * Lays the activity's content out without draining the looper, so a state change made by a
     * scroll listener (the media header's animator) can be observed *before* its animation runs -
     * the harness's own [UpstreamUiHarness.layoutApp] idles, which on this frame clock can finish
     * a 150 ms animator in the same call.
     */
    private fun layoutWithoutIdle() {
        val contentView = harness.activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val widthSpec = View.MeasureSpec.makeMeasureSpec(harness.width, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(harness.height, View.MeasureSpec.AT_MOST)
        contentView.measure(widthSpec, heightSpec)
        contentView.layout(0, 0, contentView.measuredWidth, contentView.measuredHeight)
    }

    private fun listView(): RecyclerListView? =
        io.github.baba983.nativedo.harness.contentListOf(harness.activity)

    private fun detailValue(label: String): String? {
        val list = listView() ?: return null
        for (index in 0 until list.childCount) {
            val cell = list.getChildAt(index)
            if (cell is org.telegram.ui.Cells.TextDetailCell && cell.valueTextView.text.toString() == label) {
                return cell.textView.text.toString()
            }
        }
        return null
    }

    /**
     * Drags the pager [travelFraction] of its width to the left without releasing. The events go
     * through the pager's own touch path, so the strip is driven by the same state a finger moves.
     */
    private fun swipe(pager: ViewPagerFixed, travelFraction: Float, y: Float = pager.measuredHeight * 0.5f) {
        val width = pager.measuredWidth
        val startX = width * 0.9f
        pager.onTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, startX, y, 0))
        var time = 0L
        val steps = 16
        for (step in 1..steps) {
            time += 16
            val x = startX - width * travelFraction * (step.toFloat() / steps)
            pager.onTouchEvent(MotionEvent.obtain(0, time, MotionEvent.ACTION_MOVE, x, y, 0))
            harness.idle()
        }
    }

    private fun release(pager: ViewPagerFixed) {
        val y = pager.measuredHeight * 0.5f
        val x = pager.measuredWidth * 0.2f
        pager.onTouchEvent(MotionEvent.obtain(0, 400, MotionEvent.ACTION_UP, x, y, 0))
        harness.idle()
    }

    /** One `user_actions.json` page: twenty rows on the first page, five on the second. */
    private fun actionsPage(filter: String, offset: Int): String {
        val size = if (offset == 0) 20 else 5
        val actions = org.json.JSONArray()
        for (i in 0 until size) {
            actions.put(
                JSONObject()
                    .put("id", offset + i + 100)
                    .put("post_id", offset + i + 1000)
                    .put("topic_id", 3000 + offset + i)
                    .put("title", "filter $filter row ${offset + i}")
                    .put("excerpt", "body")
                    .put("username", "baba")
                    .put("created_at", "2026-05-0${(offset + i) % 9 + 1}T00:00:00.000Z")
                    .put("post_number", i + 1),
            )
        }
        return JSONObject().put("user_actions", actions).toString()
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> field(target: Any, name: String): T {
        var type: Class<*>? = target.javaClass
        while (type != null) {
            try {
                val declared = type.getDeclaredField(name)
                declared.isAccessible = true
                return declared.get(target) as T
            } catch (ignored: NoSuchFieldException) {
                type = type.superclass
            }
        }
        throw NoSuchFieldException(name)
    }
}
