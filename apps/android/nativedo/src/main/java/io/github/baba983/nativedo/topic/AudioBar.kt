package io.github.baba983.nativedo.topic

import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.LinearLayoutManager
import io.github.baba983.nativedo.app.GlassPanelHost
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.Components.ChatActivityTopPanelLayout
import org.telegram.ui.Components.FragmentContextView
import org.telegram.ui.Components.RecyclerListView
import org.telegram.ui.Components.blur3.drawable.color.impl.BlurredBackgroundProviderImpl

/**
 * Telegram's player strip for what [SiteAudio] plays, in the glass panel ChatActivity hosts it in
 * (7685-7702, 9132). The screen adds it under its header, places it with a translation and keeps
 * [occupiedHeight] free above its first row; [onHeight] runs on every frame that height changes.
 */
class AudioBar(context: Context, fragment: BaseFragment, content: ViewGroup, glass: GlassPanelHost, onHeight: Runnable) :
    ChatActivityTopPanelLayout(context) {

    init {
        val wrapper = FrameLayout(context)
        addView(wrapper)
        setViewVisible(wrapper, SiteAudio.get().playingMessageObject != null, false)
        val strip = object : FragmentContextView(context, fragment, content, false, null) {
            override fun setVisibility(visibility: Int) = setViewVisible(wrapper, visibility == View.VISIBLE)

            /** Upstream would open the message in ChatActivity. */
            override fun performClick(): Boolean {
                SiteAudio.get().openSource(fragment)
                return true
            }
        }
        strip.setSupportsCalls(false)
        strip.setSpeedHintViewParent(content)
        wrapper.addView(strip)
        setPadding(dp(7f), dp(7f), dp(7f), dp(7f))
        setBlurredBackground(glass.createPanel(this, BlurredBackgroundProviderImpl.topPanelChatActivity(null))
            .setRadius(dp(18f).toFloat()).setPadding(dp(7f)))
        setOnAnimatedHeightChangedListener(onHeight)
    }

    /** What the strip takes under the header now, with the gap below it. */
    fun occupiedHeight(): Int = getAnimatedHeightWithPadding(dp(7f).toFloat()).toInt()

    /** Upstream's panel swallows touches on its padding even with nothing in it. */
    override fun dispatchTouchEvent(event: MotionEvent) = occupiedHeight() > 0 && super.dispatchTouchEvent(event)

    /** Hangs the strip under a header ending at [bottom], as ChatActivity places it (12770). */
    fun placeUnder(bottom: Int) {
        translationY = (bottom - dp(5f)).toFloat()
    }

    companion object {
        /** Changes [list]'s top padding with [pad]; a list resting at its top stays there. */
        @JvmStatic
        fun keepTop(list: RecyclerListView?, pad: Runnable) {
            val atTop = list != null && list.childCount > 0 && !list.canScrollVertically(-1)
            val before = list?.paddingTop
            pad.run()
            if (atTop && list!!.paddingTop != before) {
                (list.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(0, 0)
            }
        }
    }
}
