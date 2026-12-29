package io.github.baba983.nativedo.topic

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.harness.FakeDiscourseSite
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class ReactionEmojiTest {
    private val site = FakeDiscourseSite()

    @Before fun start() { site.start() }
    @After fun stop() = site.stop()

    @Test fun revokedOrDisabledQuickReactionsNeverFallBackToTheFirstAllowedId() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val container = AppContainer(context, site.baseUrl)
        val prefs = context.getSharedPreferences("nativedo_reactions", Context.MODE_PRIVATE)
        val key = "quick:${site.baseUrl}"
        val allowed = listOf("heart", "tieba_087")
        try {
            assertEquals("heart", DiscourseReactionPicker.resolve(context, container, allowed))
            prefs.edit().putString(key, "tieba_087").apply()
            assertEquals("tieba_087", DiscourseReactionPicker.resolve(context, container, allowed))
            assertNull(DiscourseReactionPicker.resolve(context, container, listOf("heart")))
            assertNull(DiscourseReactionPicker.resolve(context, container, null))
            prefs.edit().putString(key, "").apply()
            assertNull(DiscourseReactionPicker.resolve(context, container, allowed))
        } finally {
            prefs.edit().remove(key).apply()
        }
    }

    @Test fun aSuccessfulHtmlResponseAndCorruptDiskEntryCannotReplaceTheSiteIcon() = runBlocking {
        val path = "emoji/custom.png"
        val url = site.url(path)
        val file = DiscourseReactionEmoji.file(url)
        val client = OkHttpClient()
        try {
            site.serveImage(path, "<html>not an image</html>".toByteArray())
            assertNull(DiscourseReactionEmoji.cache(client, url))
            file.writeText("incomplete")
            val image = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            image.eraseColor(Color.MAGENTA)
            val png = ByteArrayOutputStream()
            image.compress(Bitmap.CompressFormat.PNG, 100, png)
            image.recycle()
            site.serveImage(path, png.toByteArray())
            assertEquals(file, DiscourseReactionEmoji.cache(client, url))
            val decoded = BitmapFactory.decodeFile(file.absolutePath)
            assertEquals(Color.MAGENTA, decoded.getPixel(8, 8))
            decoded.recycle()
            assertEquals(file, DiscourseReactionEmoji.cache(client, url))
            assertEquals(2, site.requestPaths.count { it == path })
        } finally {
            file.delete()
        }
    }
}
