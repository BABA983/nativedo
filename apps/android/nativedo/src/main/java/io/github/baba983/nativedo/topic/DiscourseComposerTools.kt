// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.baba983.nativedo.topic

import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import io.github.baba983.nativedo.app.GlassPanelHost
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.core.model.MentionCandidate
import io.github.baba983.nativedo.core.model.Post
import io.github.baba983.nativedo.core.model.TopicDetail
import io.github.baba983.nativedo.feature.topic.data.TopicMentionRepository
import java.util.function.Supplier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.telegram.messenger.AndroidUtilities
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.Components.ChatActivityEnterView
import org.telegram.ui.Components.ChatActivityEnterViewAnimatedIconView
import org.telegram.ui.Components.LayoutHelper
import org.telegram.ui.Components.blur3.drawable.color.impl.BlurredBackgroundProviderImpl
import org.telegram.ui.Components.chat.ChatInputViewsContainer
import org.telegram.ui.Components.inset.WindowInsetsStateHolder

/**
 * Site input tools and Telegram voice editor shared by replies, new topics and chat.
 * Their owner forwards lifecycle and insets.
 */
class DiscourseComposerTools(
    private val fragment: BaseFragment,
    container: AppContainer,
    private val composer: ChatActivityEnterView,
    private val inputViews: ChatInputViewsContainer,
    private val inputInsets: WindowInsetsStateHolder,
    glassHost: GlassPanelHost,
    topicId: Long?,
    recordDelegate: DiscourseComposerDelegate,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val voice: ComposerVoiceController? = fragment.parentActivity?.let { activity ->
        ComposerVoiceController(activity, container, composer, recordDelegate, inputViews, fragment.resourceProvider)
    }
    private val keyboardHeights = mutableMapOf<Int, Int>()
    private val picker = DiscourseEmojiPicker(composer.context, container, fragment.resourceProvider, ::panelHeightPx)
    private val gifPicker = DiscourseGifPicker(composer.context, container, fragment.resourceProvider, ::panelHeightPx)

    // Raw IME insets already include navigation. Never learn the expanded search panel's height.
    private fun panelHeightPx(): Int {
        val resources = inputViews.resources
        val height = inputViews.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val fallback = AndroidUtilities.dp(300f) + inputInsets.currentNavigationBarInset
        return minOf(keyboardHeights[resources.configuration.orientation] ?: fallback, height / 2)
    }
    internal val mentions = DiscourseMentions.install(
        composer, inputViews, fragment, fragment.resourceProvider, container.baseUrl, topicId,
        TopicMentionRepository(container.discourseApiClient), scope, container.imageOkHttpClient,
    )!!

    init {
        mentions.enableShortcodes(container)
        mentions.panel().setBackgroundDrawable(glassHost.createPanel(
            mentions.panel(), BlurredBackgroundProviderImpl.bottomPanelChatActivity(fragment.resourceProvider),
        ))
        picker.setInsertionTarget(composer.editField)
        picker.setInsetsController(inputInsets)
        picker.setOnDismissListener { updateEmojiIcon() }
        picker.setOnGifRequested {
            picker.dismiss()
            mentions.dismiss()
            composer.hidePopup(false)
            gifPicker.show()
            updateEmojiIcon()
        }
        gifPicker.setInsertionTarget(composer.editField)
        gifPicker.setInsetsController(inputInsets)
        gifPicker.setOnDismissListener { updateEmojiIcon() }
        gifPicker.setOnBackToEmoji {
            gifPicker.dismiss()
            picker.show()
            updateEmojiIcon()
        }
        gifPicker.setOnGifSelected { _ ->
            composer.setFieldFocused()
            AndroidUtilities.showKeyboard(composer.editField)
        }
        inputViews.inAppKeyboardBubbleContainer.addView(picker, LayoutHelper.createFrameMatchParent())
        inputViews.inAppKeyboardBubbleContainer.addView(gifPicker, LayoutHelper.createFrameMatchParent())
        composer.emojiButton.contentDescription = "站点表情"
        composer.emojiButton.setOnClickListener {
            if (picker.isOpen() || gifPicker.isOpen()) {
                if (picker.isOpen()) picker.dismiss(waitForKeyboard = true)
                if (gifPicker.isOpen()) gifPicker.dismiss(waitForKeyboard = true)
                composer.setFieldFocused()
                AndroidUtilities.showKeyboard(composer.editField)
            } else {
                mentions.dismiss()
                composer.hidePopup(false)
                picker.show()
                // A same-height swap need not trigger an animated inset change.
                inputViews.checkInsets()
                updateEmojiIcon()
            }
        }
        // The field has no upstream OnTouchListener. Preserve its own touch handling and IME open.
        composer.editField!!.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                if (picker.isOpen()) picker.dismiss(waitForKeyboard = true)
                if (gifPicker.isOpen()) gifPicker.dismiss(waitForKeyboard = true)
            }
            false
        }
    }

    fun setLocalCandidates(participants: List<MentionCandidate>, posts: List<Post>) {
        mentions.setLocalCandidates(participants, posts)
    }

    private var strip: View? = null
    private var preview: View? = null

    fun installPreview(attachment: View?, topic: Supplier<TopicDetail?>, relayout: Runnable) {
        strip = attachment
        attachment?.addOnLayoutChangeListener { _, _, t, _, b, _, oldT, _, oldB ->
            if (b - t != oldB - oldT) relayout.run()
        }
        preview = ComposerPreview.install(fragment, composer, inputViews, topic, relayout)
        relayout.run()
    }

    /**
     * The panel follows the actual island geometry, including animated height and bottom inset.
     *
     * <p>A long candidate list must not fill the screen: upstream hosts this panel at the whole
     * content height, and its own band math then paints the glass over that whole host whenever the
     * list's padding row leaves the window (the reader scrolling the candidates), which covers the
     * posts. So the host is capped to a compact band - tall enough for the first candidate to sit
     * at the band's top (the padding row's own height), never tall enough to cover the screen.</p>
     */
    fun updatePosition(): Int {
        if (!picker.isOpen() && !gifPicker.isOpen()) {
            val ime = inputInsets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom
            if (ime > AndroidUtilities.dp(50f)) keyboardHeights[inputViews.resources.configuration.orientation] = ime
        }
        // The field's touch bounds can extend above the glass. Both share the animated bottom.
        val gap = AndroidUtilities.dp(4f)
        val visible = inputViews.visibility == View.VISIBLE
        var bottom = gap + Math.round(if (visible) {
            // A restored history anchor can land before the field's first measure. Reserve its
            // touch target now so the first layout doesn't look like the composer grew.
            val height = maxOf(inputViews.inputBubbleHeight, maxOf(composer.minimumHeight, composer.measuredHeight).toFloat())
            inputViews.measuredHeight - inputViews.inputBubbleBottom + height
        } else inputInsets.animatedMaxBottomInset)
        strip?.takeIf { it.visibility == View.VISIBLE }?.let {
            it.translationY = -bottom.toFloat()
            bottom += it.measuredHeight + gap
        }
        preview?.takeIf { visible && it.visibility == View.VISIBLE }?.let {
            it.translationY = -bottom.toFloat()
            bottom += it.layoutParams.height + gap
        }
        val panel = mentions.panel()
        val params = panel.layoutParams as FrameLayout.LayoutParams
        // Upstream lets the panel reach the container's top and trusts the list's padding row to
        // place the round-rect band at the first candidate (ChatActivity.onMeasure forces the host
        // to heightSize). Measured against this screen's much shorter composer, the candidate band
        // is a few rows; capping the host keeps the reader the posts above it while still being tall
        // enough that the padding row's own height lands on the first candidate's top.
        val full = Math.max(inputViews.height - bottom, 0)
        val height = Math.min(full, AndroidUtilities.dp(DiscourseMentions.MENTION_BAND_HEIGHT_DP.toFloat()))
        if (params.bottomMargin != bottom || params.height != height) {
            params.bottomMargin = bottom
            params.height = height
            panel.layoutParams = params
        }
        updateEmojiIcon()
        return bottom
    }

    /** Whether this screen's composer offers its own microphone (a recording host is bound). */
    fun isVoiceReady(): Boolean = voice != null

    // ChatActivityFragmentView lays these direct children out above the keyboard, outside the island.
    fun layoutRecordingControls(root: FrameLayout) {
        val inset = inputInsets.currentMaxBottomInset
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i)
            if (child.visibility == View.GONE) continue
            if (composer.isRecordCircleOrControlsView(child)) {
                child.offsetTopAndBottom(-inset - AndroidUtilities.dp(7f))
                child.offsetLeftAndRight(-AndroidUtilities.dp(3f))
            } else if (child === composer.recordedAudioPanel) {
                child.offsetTopAndBottom(-inset - AndroidUtilities.dp(9f))
            }
        }
    }

    /** The microphone permission answer; forwarded to this screen's recording host. */
    fun onPermissionResult(requestCode: Int) = voice?.onPermissionResult(requestCode)

    // Telegram owns the live gesture. A finished local take also needs its host until sent or deleted.
    fun canBeginSlide(): Boolean = composer.swipeToBackEnabled() && voice?.hasTake != true

    /** Returns true when this input owns Back; predictive probes never mutate UI. */
    fun onBackPressed(invoked: Boolean): Boolean {
        if (composer.closeCreationLinkDialog(invoked)) return true
        if (mentions.panel().isShowing) {
            if (invoked) mentions.dismiss()
            return true
        }
        if (gifPicker.isOpen()) {
            if (invoked) gifPicker.dismiss()
            return true
        }
        if (picker.isOpen()) {
            if (invoked) picker.dismiss()
            return true
        }
        return confirmVoiceDiscard(invoked)
    }

    fun confirmVoiceDiscard(invoked: Boolean): Boolean {
        if (voice?.canDiscard == true) {
            if (invoked) {
                val confirmation = AlertDialog.Builder(composer.context, fragment.resourceProvider)
                    .setTitle("放弃录音？")
                    .setMessage("放弃后将删除这段未发送的录音。")
                    .setPositiveButton("放弃") { _, _ -> if (voice.canDiscard) voice.cancel() }
                    .setNegativeButton("继续", null)
                    .create()
                fragment.showDialog(confirmation)
                confirmation.makeRed(AlertDialog.BUTTON_POSITIVE)
            }
            return true
        }
        return false
    }

    fun onResume() {
        voice?.onResume()
        mentions.onResume()
    }

    fun onPause() {
        voice?.onPause()
        mentions.onPause()
        if (picker.isOpen()) picker.dismiss()
        if (gifPicker.isOpen()) gifPicker.dismiss()
    }

    fun onDestroy() {
        voice?.onDestroy()
        mentions.onDestroy()
        picker.destroy()
        gifPicker.destroy()
        scope.cancel()
    }

    private fun updateEmojiIcon() {
        (composer.emojiButton as ChatActivityEnterViewAnimatedIconView).setState(
            if (picker.isOpen() || gifPicker.isOpen()) ChatActivityEnterViewAnimatedIconView.State.KEYBOARD
            else ChatActivityEnterViewAnimatedIconView.State.SMILE, true,
        )
    }
}
