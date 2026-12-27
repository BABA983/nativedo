package io.github.baba983.nativedo.harness

import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.MockResponse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.telegram.ui.Cells.DialogCell
import org.telegram.ui.Components.RecyclerListView

/** Both lists must keep a refused mute and apply a delayed one to the refreshed row, not its old slot. */
internal fun UpstreamUiHarness.checkTopicMute(
    site: FakeDiscourseSite,
    list: RecyclerListView,
    route: String,
    fixtureName: String,
    label: String,
    capture: String,
    refresh: () -> Unit,
) {
    val json = JSONObject(fixture(fixtureName))
    val feed = json.getJSONObject("topic_list")
    val rows = feed.getJSONArray("topics")
    val target = rows.getJSONObject(0)
    val path = "t/${target.getLong("id")}/notifications.json"
    val release = CountDownLatch(1)
    site.serveResponse(path) {
        if (site.requestBodiesFor(path).size == 1) {
            MockResponse().setResponseCode(422).setBody("""{"errors":["不能设置"]}""")
        } else {
            release.await(20, TimeUnit.SECONDS)
            MockResponse().setBody("""{"success":"OK"}""")
        }
    }
    val dialog = DialogCell::class.java.getDeclaredField("customDialog").apply { isAccessible = true }
    fun cell(index: Int) = list.findViewHolderForAdapterPosition(index)?.itemView as? DialogCell
    fun row(index: Int) = cell(index)?.let { dialog.get(it) as DialogCell.CustomDialog }
    fun menu(index: Int): List<String> {
        idleClock(500)
        layoutApp()
        assertTrue(cell(index)!!.performAccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, null))
        idleClock(500)
        return menuItemLabels(latestItemOptionsMenu(activity))
    }
    assertTrue(label in menu(0))
    clickMenuItem(latestItemOptionsMenu(activity), label)
    awaitNote("设置失败")
    assertEquals(false, row(0)?.muted)
    assertTrue(label in menu(0))
    clickMenuItem(latestItemOptionsMenu(activity), label)
    try {
        await("the second explicit mute") { site.requestBodiesFor(path).size == 2 }
        assertEquals(false, row(0)?.muted)
        target.put("title", "更新后的标题")
        feed.put("more_topics_url", JSONObject.NULL)
        feed.put("topics", JSONArray().put(rows.getJSONObject(1)).put(target))
        site.serveJson(route, json.toString())
        refresh()
        await("the row to move before the write completes") { row(1)?.name == "更新后的标题" }
        assertEquals(false, row(1)?.muted)
    } finally {
        release.countDown()
    }
    await("only the moved row to mute") { row(1)?.muted == true }
    assertEquals("更新后的标题", row(1)?.name)
    assertEquals(false, row(0)?.muted)
    assertTrue("取消静音" in menu(1))
    renderComposite(".amp/in/artifacts/nativedo/$capture.png")
    clickMenuItem(latestItemOptionsMenu(activity), "取消静音")
    await("the row to return to regular") { row(1)?.muted == false }
    assertEquals(listOf(0, 0, 1).map { "notification_level=$it" }, site.requestBodiesFor(path))
    assertTrue(label in menu(1))
    assertNoTelegramSideEffects()
}
