package io.github.baba983.nativedo.topic

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.github.baba983.nativedo.core.di.AppContainer
import io.github.baba983.nativedo.core.model.Post
import io.github.baba983.nativedo.core.model.PostReaction
import io.github.baba983.nativedo.core.model.PostReactionRendering
import io.github.baba983.nativedo.core.model.PostReactionUser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.LocaleController
import org.telegram.messenger.MessageObject
import org.telegram.tgnet.TLRPC
import org.telegram.ui.ActionBar.ActionBarMenuSubItem
import org.telegram.ui.ActionBar.ActionBarPopupWindow
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.BottomSheet
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Cells.UserCell
import org.telegram.ui.Components.ChatScrimPopupContainerLayout
import org.telegram.ui.Components.CubicBezierInterpolator
import org.telegram.ui.Components.EmptyTextProgressView
import org.telegram.ui.Components.LayoutHelper
import org.telegram.ui.Components.ReactionsContainerLayout
import org.telegram.ui.Components.RecyclerListView
import org.telegram.ui.Components.TextSelectionHint

/**
 * The post menu and the reactions it hosts, in upstream's own composition.
 *
 * <p>Upstream does not draw a reaction rail inside the action list: a message's menu is a
 * [ChatScrimPopupContainerLayout] with the [ReactionsContainerLayout] a sibling above the
 * `ActionBarPopupWindowLayout` that holds the ordinary rows (ChatActivity.java:32111-32175,
 * 32313-32317). The rail is then a rounded bubble floating over the dim, not a rectangle clipped by
 * the list's own frame, and its enter animation is driven by the shared scrim layout
 * ([ChatScrimPopupContainerLayout.setReactionsTransitionProgress]). This object builds that same
 * composition from the site's finite reaction list.</p>
 *
 * <p>Two things upstream does that a naive port does not. The picker is built and fitted to the
 * chat's catalog <em>before</em> the popup is measured and shown (ChatActivity.java:32147-32161),
 * so its first frame already carries every reaction. And the dim is not the popup window's own dim
 * flag - which would darken the very message that was pressed - but a layer the screen draws over
 * the page with the pressed message drawn again above it (ChatActivity.java:10678-10840,
 * 17776-17970). Both are reproduced here.</p>
 */
object DiscourseReactionUi {

    @JvmStatic
    fun quickReaction(context: Context, container: AppContainer, allowed: List<String>?): String? =
        DiscourseReactionPicker.resolve(context, container, allowed)?.also(::prepareIcon)

    // The bubble looks up its icon synchronously even when the picker has never been opened.
    private fun prepareIcon(id: String) {
        DiscourseReactionEmoji.registerFallbackBlocking(
            DiscourseReactions.emoticonOf(id), PostReactionRendering.fallbackLabel(id), id,
        )
    }

    /** Call only for an accepted add/change, not a removal, retry or server refresh. */
    @JvmStatic
    fun animateReaction(cell: org.telegram.ui.Cells.ChatMessageCell, container: AppContainer, id: String, catalog: Map<String, String>) {
        if (!RowsAdapter.animationsEnabled() || !org.telegram.messenger.LiteMode.isEnabled(
                org.telegram.messenger.LiteMode.FLAG_ANIMATED_EMOJI_REACTIONS)) return
        val root = cell.rootView as? ViewGroup ?: return
        val rect = android.graphics.Rect()
        if (!cell.isAttachedToWindow || !cell.getGlobalVisibleRect(rect)) return
        val reaction = org.telegram.ui.Components.Reactions.ReactionsLayoutInBubble.VisibleReaction
            .fromEmojicon(DiscourseReactions.emoticonOf(id))
        cell.getReactionButton(reaction)?.let {
            it.bounce.bounce()
            return
        }
        // Chat may still be waiting for its first chip. PNGs cannot complete Telegram's
        // Lottie overlay, so keep a short local preview anchored to this message only.
        val message = cell.messageObject
        val side = AndroidUtilities.dp(68f)
        val picture = ReactionPicture(cell.context, 56)
        picture.bind(container, id, catalog[id])
        picture.background = Theme.createRoundRectDrawable(side / 2, Theme.getColor(Theme.key_dialogBackground))
        picture.scaleX = .35f
        picture.scaleY = .35f
        val x = rect.centerX() - side / 2
        val y = rect.centerY() - side / 2
        val spec = View.MeasureSpec.makeMeasureSpec(side, View.MeasureSpec.EXACTLY)
        picture.measure(spec, spec)
        picture.layout(x, y, x + side, y + side)
        root.overlay.add(picture)
        val anchor = object : View.OnAttachStateChangeListener, android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) {
                cell.removeOnAttachStateChangeListener(this)
                if (root.viewTreeObserver.isAlive) root.viewTreeObserver.removeOnPreDrawListener(this)
                picture.animate().cancel()
                root.overlay.remove(picture)
            }
            override fun onPreDraw(): Boolean {
                if (cell.messageObject !== message || !cell.getGlobalVisibleRect(rect)) onViewDetachedFromWindow(cell)
                else picture.offsetTopAndBottom(rect.centerY() - side / 2 - picture.top)
                return true
            }
        }
        cell.addOnAttachStateChangeListener(anchor)
        root.viewTreeObserver.addOnPreDrawListener(anchor)
        picture.animate().scaleX(1f).scaleY(1f).translationY(-side * .35f)
            .setInterpolator(android.view.animation.OvershootInterpolator()).setDuration(220).withEndAction {
                picture.animate().alpha(0f).translationY(-side * 1.1f)
                    .setInterpolator(android.view.animation.AccelerateInterpolator()).setDuration(260)
                    .withEndAction { anchor.onViewDetachedFromWindow(cell) }.start()
            }.start()
    }

    /** One ordinary row of the post menu: its icon, its label and what a tap does. */
    class Action @JvmOverloads constructor(
        @JvmField val iconRes: Int,
        @JvmField val label: CharSequence,
        @JvmField val run: Runnable,
        /** A destructive row, drawn in red as upstream draws its own delete. */
        @JvmField val destructive: Boolean = false,
    )

    /** The open menu; the fragment keeps it only so a departing screen can dismiss it. */
    class Controller internal constructor() : View.OnAttachStateChangeListener {
        internal var popup: ActionBarPopupWindow? = null
        internal var dim: MenuDimLayer? = null

        @JvmField
        var dismissed = false

        // Fragment pause, destruction or replacement must also interrupt a normal animated exit.
        fun dismiss() {
            popup?.dismiss(false)
            dim?.detach()
        }

        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) = dismiss()
    }

    /**
     * Opens the post menu anchored on [scrim]: the site's reactions lead it as upstream's own rail,
     * directly swipeable, and [actions] follow as the ordinary rows.
     *
     * <p>The rail is populated and measured before the popup is shown, exactly the way upstream
     * builds its picker from the chat catalog and only then measures it, so the first frame the
     * reader sees already carries every permitted reaction. The pictures the site serves arrive
     * afterwards and only swap the chips' icons; the list is never built late.</p>
     *
     * @param reactions the reactions the rail offers, in order (a topic's `valid_reactions`).
     * @param emojiCatalog the site's emoji pictures by name, for the rail's icons.
     * @param bottomInsetPx the band the screen's composer occupies at the bottom of the window; the
     *     menu is constrained to the fragment's own bounds above it, not the whole display.
     */
    @JvmStatic
    @JvmOverloads
    fun showMenu(
        fragment: BaseFragment,
        container: AppContainer,
        scrim: View,
        message: MessageObject?,
        reactions: List<String>,
        emojiCatalog: Map<String, String>,
        post: Post?,
        actions: List<Action>,
        bottomInsetPx: Int = 0,
        pressX: Float = 0f,
        pressY: Float = 0f,
        onPick: (String) -> Unit,
    ): Controller {
        val controller = Controller()
        val activity = fragment.parentActivity ?: return controller
        if (!scrim.isAttachedToWindow || !AndroidUtilities.isActivityRunning(activity)) return controller
        val rp = fragment.resourceProvider

        // The ordinary rows, in upstream's own popup layout.
        val popupLayout = ActionBarPopupWindow.ActionBarPopupWindowLayout(
            activity, org.telegram.messenger.R.drawable.popup_fixed_alert4, rp, 0,
        )
        // Upstream gives the message menu a floor of its own, so that short labels do not shrink it
        // (ChatActivity.java:31058: `popupLayout.setMinimumWidth(dp(200))`). It is a floor, not a
        // target: this client's labels are two to four Chinese characters, far under it. The rail's
        // own width is derived from this menu's width - ChatScrimPopupContainerLayout.onMeasure reads
        // the width of the menu's first child, the scroll view that wraps the rows - so the same
        // floor is applied to the rows as well; without it the scroll view measures to the labels
        // alone, the menu the reader sees is under the 200dp the source asks for, and the rail
        // inherits that narrowness.
        val menuMinimumWidth = AndroidUtilities.dp(200f)
        popupLayout.setMinimumWidth(menuMinimumWidth)
        val allowed = reactions.filter(String::isNotBlank).distinct()
        val rows = if (message != null && post != null && allowed.isNotEmpty()) {
            listOf(Action(org.telegram.messenger.R.drawable.msg_reactions, "全部反应", Runnable {
                DiscourseReactionPicker.show(fragment, container, "全部反应", allowed, emojiCatalog,
                    post.currentUserReaction) { id -> if (id != null && id in allowed) onPick(id) }
            })) + actions
        } else actions
        for ((index, action) in rows.withIndex()) {
            val row = ActionBarMenuSubItem(activity, false, false, rp)
            row.setMinimumWidth(menuMinimumWidth)
            row.setPadding(AndroidUtilities.dp(18f), 0, AndroidUtilities.dp(18f), 0)
            if (action.iconRes != 0) {
                row.setTextAndIcon(action.label, action.iconRes)
            } else {
                row.setText(action.label)
            }
            val rowColor = if (action.destructive) Theme.key_text_RedBold else Theme.key_actionBarDefaultSubmenuItem
            row.setColors(
                Theme.getColor(rowColor, rp),
                Theme.getColor(if (action.destructive) Theme.key_text_RedBold else Theme.key_actionBarDefaultSubmenuItemIcon, rp),
            )
            row.setSelectorColor(
                Theme.multAlpha(Theme.getColor(Theme.key_actionBarDefaultSubmenuItem, rp), 0.12f),
            )
            row.updateSelectorBackground(index == 0, index == rows.size - 1, AndroidUtilities.dp(12f))
            row.setOnClickListener({
                if (controller.dismissed) return@setOnClickListener
                controller.popup?.dismiss()
                action.run.run()
            })
            popupLayout.addView(
                row,
                LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT),
            )
        }
        popupLayout.setFitItems(true)

        val scrimContainer = object : ChatScrimPopupContainerLayout(activity) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK && event.repeatCount == 0) {
                    controller.popup?.dismiss()
                }
                return super.dispatchKeyEvent(event)
            }

            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                val handled = super.dispatchTouchEvent(ev)
                if (ev.action == MotionEvent.ACTION_DOWN && !handled) {
                    controller.popup?.dismiss()
                }
                return handled
            }
        }

        var rail: ReactionsContainerLayout? = null
        var chat: TLRPC.TL_channelFull? = null
        if (message != null && post != null && allowed.isNotEmpty()) {
            // The catalogue the picker filters through must hold every permitted reaction before the
            // picker is built: upstream's setMessage keeps only the reactions present in it, so a
            // missing entry is a chip that never appears. The site's own icons are fetched later;
            // here each reaction gets a drawn fallback so the list is complete on the first frame.
            allowed.forEach(::prepareIcon)
            chat = TLRPC.TL_channelFull().apply {
                available_reactions = TLRPC.TL_chatReactionsSome().also { some ->
                    some.reactions = ArrayList(allowed.map { id ->
                        TLRPC.TL_reactionEmoji().apply { emoticon = DiscourseReactions.emoticonOf(id) }
                    })
                }
            }

            rail = object : ReactionsContainerLayout(
                ReactionsContainerLayout.TYPE_DEFAULT, fragment, activity, 0, RailColors(rp),
            ) {
                override fun showCustomEmojiReaction() = false
            }
            rail.forceAttachToParent = true
            // Upstream's own padding and row height (ChatActivity.java:32127, 32164): the rail is
            // one bubble's worth tall, with the extra room its shadow and hint need.
            val sPad = AndroidUtilities.dp(24f)
            rail.setPadding(
                AndroidUtilities.dp(4f) + if (LocaleController.isRTL) 0 else sPad,
                AndroidUtilities.dp(4f),
                AndroidUtilities.dp(4f) + if (LocaleController.isRTL) sPad else 0,
                AndroidUtilities.dp(22f),
            )
            scrimContainer.addView(
                rail,
                LayoutHelper.createLinear(
                    LayoutHelper.MATCH_PARENT,
                    (52 + rail.topOffset / AndroidUtilities.density + 22).toInt(),
                    Gravity.RIGHT, 0, 50, 0, -20,
                ),
            )
            scrimContainer.setReactionsLayout(rail)
            scrimContainer.setClipChildren(false)
        }

        scrimContainer.addView(
            popupLayout,
            LayoutHelper.createLinearRelatively(
                LayoutHelper.WRAP_CONTENT.toFloat(), LayoutHelper.WRAP_CONTENT.toFloat(), Gravity.LEFT,
                if (rail != null) 16f else 0f, 0f, if (rail != null) 36f else 0f, 0f,
            ),
        )
        scrimContainer.setPopupWindowLayout(popupLayout)

        val focusFirst = Runnable {
            val first = popupLayout.getItemAt(0) ?: return@Runnable
            if (controller.dismissed || !first.isAttachedToWindow) return@Runnable
            first.isFocusableInTouchMode = true
            first.requestFocus()
            first.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
            first.sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_FOCUSED)
        }
        val popup = object : ActionBarPopupWindow(
            scrimContainer, LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT,
        ) {
            override fun dismiss(animated: Boolean) {
                if (controller.dismissed) {
                    if (!animated) super.dismiss(false)
                    return
                }
                controller.dismissed = true
                AndroidUtilities.cancelRunOnUIThread(focusFirst)
                controller.dim?.close(animated)
                super.dismiss(animated)
                rail?.dismissParent(animated)
            }
        }
        controller.popup = popup
        popup.setPauseNotifications(true)
        popup.setDismissAnimationDuration(220)
        popup.setOutsideTouchable(true)
        popup.setClippingEnabled(true)
        // Upstream lets the rail's own transition be the enter animation when the device can carry
        // it, and falls back to the stock popup animation otherwise (ChatActivity.java:32348-32352).
        popup.setAnimationStyle(
            if (rail != null && ReactionsContainerLayout.allowSmoothEnterTransition()) {
                0
            } else {
                org.telegram.messenger.R.style.PopupContextAnimation
            },
        )
        popup.setFocusable(true)
        popup.setInputMethodMode(ActionBarPopupWindow.INPUT_METHOD_NOT_NEEDED)
        popup.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)

        // The rail is populated before the measure that gives it its width and height, the way
        // upstream fills its layout before the popup is measured.
        if (rail != null && message != null && chat != null && post != null) {
            rail.setMessage(message, chat, false)
            post.currentUserReaction?.let {
                rail.setSelectedEmojis(arrayListOf(DiscourseReactions.emoticonOf(it)))
            }
            rail.reset()
        }

        scrimContainer.measure(
            View.MeasureSpec.makeMeasureSpec(AndroidUtilities.dp(1000f), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(AndroidUtilities.dp(1000f), View.MeasureSpec.AT_MOST),
        )

        val loc = IntArray(2)
        scrim.getLocationInWindow(loc)
        // Upstream anchors the menu on the point inside the pressed bubble that was pressed, not on
        // the bubble's corner, and lets the finger drive both axes (ChatActivity.java:32365-32412).
        // The menu is bounded by the list the bubble belongs to and by the content view above the
        // composer: upstream reserves `measuredHeight + dp(48)` at the bottom - the composer's own
        // band - and clamps the top between `chatListView.getY() + dp(24)` and that reserve. This
        // host knows its real composer band, so it reserves the larger of the two.
        val fragmentView = fragment.fragmentView
        val contentLoc = IntArray(2)
        (fragmentView ?: scrim).getLocationInWindow(contentLoc)
        val contentTop = contentLoc[1]
        val contentHeight = (fragmentView?.height ?: 0).takeIf { it > 0 } ?: AndroidUtilities.displaySize.y
        val list = scrim.ancestorRecycler()
        val listWidth = list?.measuredWidth?.takeIf { it > 0 } ?: AndroidUtilities.displaySize.x

        // Upstream reads the menu drawable's own padding into the anchor (ChatActivity.java:32366).
        val backgroundPaddings = android.graphics.Rect()
        runCatching {
            activity.resources.getDrawable(org.telegram.messenger.R.drawable.popup_fixed_alert4)
                .mutate().getPadding(backgroundPaddings)
        }
        val width = scrimContainer.measuredWidth
        val measuredHeight = scrimContainer.measuredHeight

        // popupX = v.getLeft() + x - measuredWidth + backgroundPaddings.left - dp(28), clamped into
        // the list (ChatActivity.java:32365-32370).
        var x = loc[0] + pressX.toInt() - width + backgroundPaddings.left - AndroidUtilities.dp(28f)
        if (x < AndroidUtilities.dp(6f)) {
            x = AndroidUtilities.dp(6f)
        } else if (x > listWidth - AndroidUtilities.dp(6f) - width) {
            x = listWidth - AndroidUtilities.dp(6f) - width
        }

        // popupY = the press point, shifted up when the menu is taller than the reserve, then clamped
        // between the list's top and the reserve above the composer (ChatActivity.java:32386-32413).
        val minY = contentTop + (list?.top ?: 0) + AndroidUtilities.dp(24f)
        var y = 0
        var limit = Int.MIN_VALUE
        var popupIme = 0
        fun fit() {
            if (controller.dismissed) return
            val reserve = maxOf(AndroidUtilities.dp(48f), list?.paddingBottom ?: bottomInsetPx, popupIme)
            val bottom = contentTop + (fragmentView?.height?.takeIf { it > 0 } ?: contentHeight) - reserve - AndroidUtilities.dp(8f)
            if (limit == bottom) return
            limit = bottom
            val height = measuredHeight + reserve
            val shift = if (height - backgroundPaddings.top - backgroundPaddings.bottom > AndroidUtilities.dp(240f)) {
                AndroidUtilities.dp(240f) - height
            } else 0
            y = (loc[1] + pressY.toInt() + shift).coerceAtMost(bottom - measuredHeight).coerceAtLeast(minY)
            // Only the menu may scroll. The reserved band must not be added back into its cap.
            scrimContainer.setMaxHeight((bottom - y).coerceAtLeast(1))
            if (popup.isShowing) {
                controller.dim?.removeSelectionHint()
                scrimContainer.requestLayout()
                popup.update(x, y, -1, -1)
            }
        }
        fit()
        val refit = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fit() }

        // Don't change the page or install listeners until the window was accepted.
        popup.setOnDismissListener {
            fragmentView?.removeOnLayoutChangeListener(refit)
            fragmentView?.removeOnAttachStateChangeListener(controller)
            controller.popup = null
        }
        try {
            popup.showAtLocation(scrim, Gravity.LEFT or Gravity.TOP, x, y)
        } catch (_: WindowManager.BadTokenException) {
            controller.dismiss()
            return controller
        }
        fragmentView?.addOnAttachStateChangeListener(controller)
        fragmentView?.addOnLayoutChangeListener(refit)
        // ChatActivity.keepScrimPopupAboveKeyboard: another window can make the popup an IME target.
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            scrimContainer.rootView.setOnApplyWindowInsetsListener { view, insets ->
                popupIme = insets.getInsets(android.view.WindowInsets.Type.ime()).bottom
                view.post { fit() }
                view.onApplyWindowInsets(insets)
            }
            scrimContainer.rootView.requestApplyInsets()
        }
        AndroidUtilities.runOnUIThread(focusFirst, 420)
        // The dim, drawn by the screen with the pressed post redrawn above it, rather than the
        // popup window's own dim - which would darken the very message the reader pressed.
        if (fragmentView is ViewGroup) {
            list?.stopScroll()
            val layer = MenuDimLayer(activity, scrim, bottomInsetPx, controller)
            layer.hasHintSpace = limit - y - measuredHeight >= AndroidUtilities.dp(64f)
            controller.dim = layer
            fragmentView.addView(
                layer,
                LayoutHelper.createFrame(
                    LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT,
                    Gravity.TOP or Gravity.LEFT,
                ),
            )
            layer.open()
        }

        if (rail != null && message != null && chat != null && post != null) {
            val r = rail
            r.setParentLayout(scrimContainer)
            // Upstream seeds the transition at zero before the popup is on screen and then runs the
            // rail's own enter animation (ChatActivity.java:32161, 32316, 32366); the scrim layout is
            // driven from the same progress through setTransitionProgress.
            r.setTransitionProgress(0f)
            r.setDelegate { _, reaction, _, _ ->
                val id = DiscourseReactions.idOf(reaction.emojicon.orEmpty())
                if (!controller.dismissed && id in allowed) {
                    popup.dismiss()
                    onPick(id)
                }
            }
            r.startEnterAnimation(true)

            // The pictures the site serves arrive after the menu is up: they only replace the chips'
            // icons. A rail that has left its window is never touched.
            val icons = allowed.map { id -> PostReaction(id, 0, emojiCatalog[id]) }
            DiscourseLoader.cacheReactionEmoji(container, icons) {
                if (controller.dismissed || !r.isAttachedToWindow) {
                    return@cacheReactionEmoji Unit
                }
                r.setMessage(message, chat, false)
                post.currentUserReaction?.let {
                    r.setSelectedEmojis(arrayListOf(DiscourseReactions.emoticonOf(it)))
                }
                // The rebind above reset every chip's enter animation, and a chip already in the
                // rail's previous-frame visible set is skipped by the next draw's play pass: it
                // would stay at scale zero with its picture loaded behind it - a blank tile. The
                // same `reset()` the pre-measure pass makes clears that set so the rebound chips
                // play again on the next frame.
                r.reset()
            }
        }
        return controller
    }

    @JvmStatic
    fun users(fragment: BaseFragment, container: AppContainer, postId: Long, reactionId: String,
              onUser: (String, String) -> Unit): BottomSheet {
        val sheet = BottomSheet(fragment.parentActivity!!, false)
        sheet.setTitle("$reactionId · 回应者")
        val body = ReactionUsersView(fragment.parentActivity!!, container, postId, reactionId, sheet) { user ->
            sheet.dismiss()
            onUser(user.username, user.displayName)
        }
        sheet.setCustomView(body)
        sheet.setOnDismissListener(Runnable { body.destroy() })
        return sheet
    }
}

/**
 * The dim the menu lays over the page, with the pressed post still lit on top of it.
 *
 * <p>Upstream does not dim with the popup window's own dim flag: the window would paint its scrim
 * over everything, pressed message included, and the bubble the reader pressed would go dark.
 * Instead the screen draws the scrim itself and then draws the pressed message again above it
 * (ChatActivity.java:10678-10840 dims the fragment, 17776-17970 redraws the scrim view lit). This is
 * that layer, hosted by this screen rather than upstream's chat: it covers the page, redraws the
 * pressed post at its live window position so it keeps its brightness, and is removed - restoring
 * the page - when the menu closes or the screen goes away.</p>
 */
internal class MenuDimLayer(
    context: Context,
    private val pressed: View,
    private val bottomInsetPx: Int,
    private val controller: DiscourseReactionUi.Controller,
) : View(context) {

    private val paint = Paint()
    private val pressedLoc = IntArray(2)
    private val selfLoc = IntArray(2)
    private val listLoc = IntArray(2)
    private val list = pressed.ancestorRecycler()
    private val previousImportance = list?.importantForAccessibility ?: IMPORTANT_FOR_ACCESSIBILITY_AUTO
    private var fade: ObjectAnimator? = null
    var hasHintSpace = false
    var selectionHint: TextSelectionHint? = null
    private val scrollDismiss = object : RecyclerView.OnScrollListener() {
        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            if (dx != 0 || dy != 0) controller.popup?.dismiss()
        }
    }

    fun open() {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        paint.color = Color.BLACK
        setOnClickListener { controller.popup?.dismiss() }
        list?.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        list?.addOnScrollListener(scrollDismiss)
        alpha = 0f
        fadeTo(1f)
    }

    fun removeSelectionHint() {
        selectionHint?.let {
            it.hide()
            (it.parent as? ViewGroup)?.removeView(it)
            selectionHint = null
        }
    }

    fun close(animated: Boolean) {
        removeSelectionHint()
        list?.removeOnScrollListener(scrollDismiss)
        list?.importantForAccessibility = previousImportance
        isClickable = false
        if (animated && alpha > 0f) fadeTo(0f) else detach()
    }

    // ChatActivity.dimBehindView: only the scrim fades here. The popup and rail animate themselves.
    private fun fadeTo(target: Float) {
        fade?.cancel()
        if (!RowsAdapter.animationsEnabled()) {
            alpha = target
            if (target == 0f) detach()
            return
        }
        fade = ObjectAnimator.ofFloat(this, ALPHA, alpha, target).apply {
            duration = 320
            interpolator = CubicBezierInterpolator.EASE_OUT_QUINT
            if (target == 0f) addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = detach()
            })
        }
        fade?.start()
    }

    fun detach() {
        fade?.removeAllListeners()
        fade?.cancel()
        fade = null
        controller.dim = null
        (parent as? ViewGroup)?.removeView(this)
    }

    override fun onDraw(canvas: Canvas) {
        paint.alpha = (255 * 0.2f).toInt()
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        if (pressed.isAttachedToWindow && pressed.width > 0 && pressed.height > 0) {
            pressed.getLocationInWindow(pressedLoc)
            getLocationInWindow(selfLoc)
            canvas.save()
            // Upstream lights the pressed message only inside the list's own area - under the bar,
            // above the composer (ChatActivity.java:19019-19120) - so a post taller than the screen
            // never covers the header capsules or runs under the status bar.
            var clipTop = 0f
            if (list != null) {
                list.getLocationInWindow(listLoc)
                clipTop = (listLoc[1] - selfLoc[1] + list.paddingTop - AndroidUtilities.dp(4f)).toFloat()
            }
            canvas.clipRect(0f, clipTop.coerceAtLeast(0f), width.toFloat(), (height - (list?.paddingBottom ?: bottomInsetPx)).toFloat())
            canvas.translate(
                (pressedLoc[0] - selfLoc[0]).toFloat(),
                (pressedLoc[1] - selfLoc[1]).toFloat(),
            )
            pressed.draw(canvas)
            canvas.restore()
        }
    }
}

/**
 * The rail's colours. Upstream marks the reader's own reaction with a disc in the list selector's
 * grey, a few percent of black that a still picture does not stand out on; here it is the colour the
 * same reaction's chosen chip has under the post.
 */
private class RailColors(private val base: Theme.ResourcesProvider?) : Theme.ResourcesProvider {
    override fun getColor(key: Int): Int = if (key == Theme.key_listSelector) {
        Theme.multAlpha(Theme.getColor(Theme.key_chat_inReactionButtonBackground, base), 0.4f)
    } else {
        Theme.getColor(key, base)
    }

    override fun getDrawable(drawableKey: String) = base?.getDrawable(drawableKey)
    override fun getPaint(paintKey: String): Paint? = base?.getPaint(paintKey) ?: Theme.getThemePaint(paintKey)
    override fun isDark() = base?.isDark ?: Theme.isCurrentThemeDark()
}

private fun View.ancestorRecycler(): RecyclerView? {
    var parent = parent
    while (parent is View) {
        if (parent is RecyclerView) {
            return parent
        }
        parent = parent.parent
    }
    return null
}

private class ReactionUsersView(context: Context, private val container: AppContainer,
    private val postId: Long, private val reactionId: String, private val sheet: BottomSheet,
    onUser: (PostReactionUser) -> Unit) : FrameLayout(context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val list = RecyclerListView(context)
    private val state = EmptyTextProgressView(context)
    private val note = org.telegram.ui.Cells.TextInfoPrivacyCell(context)
    private var users = emptyList<PostReactionUser>()
    private var destroyed = false
    private val adapter = object : RecyclerListView.SelectionAdapter() {
        override fun isEnabled(holder: RecyclerView.ViewHolder) = true
        override fun getItemCount() = users.size
        override fun onCreateViewHolder(parent: ViewGroup, type: Int) = RecyclerListView.Holder(
            UserCell(parent.context, 0, 0, false).apply {
                layoutParams = RecyclerView.LayoutParams(LayoutHelper.MATCH_PARENT, AndroidUtilities.dp(64f))
            })
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val user = users[position]
            val peer = DiscourseAvatars.user(user.username, user.displayName, user.avatarTemplate,
                container.baseUrl, user.animatedAvatarUrl)
            (holder.itemView as UserCell).apply {
                setData(peer, user.displayName.ifBlank { user.username }, "@${user.username}", 0)
                DiscourseAvatars.imageLocation(peer)?.let { location ->
                    avatarImageView.setImage(location, "50_50", avatarImageView.imageReceiver.getDrawable(), peer)
                }
            }
        }
    }
    init {
        minimumHeight = AndroidUtilities.dp(180f)
        list.layoutManager = LinearLayoutManager(context)
        list.adapter = adapter
        list.setOnItemClickListener { _, position -> users.getOrNull(position)?.let(onUser) }
        addView(list, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 180f))
        addView(state, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 180f))
        note.visibility = View.GONE
        addView(note, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT.toFloat()))
        state.setOnTouchListener(null)
        state.setOnClickListener { if (it.isClickable) load() }
        load()
    }
    fun destroy() {
        destroyed = true
        state.isClickable = false
        scope.cancel()
    }
    private fun load() {
        if (destroyed) return
        state.isClickable = false
        state.contentDescription = null
        state.visibility = View.VISIBLE
        state.showProgress()
        scope.launch {
            runCatching { container.discourseApiClient.fetchReactionUsers(postId) }
                .onSuccess { groups ->
                    if (destroyed) return@onSuccess
                    val group = groups.firstOrNull { it.id == reactionId }
                    users = group?.users.orEmpty()
                    val title = "$reactionId · ${group?.count ?: 0} 人回应"
                    sheet.setTitle(title)
                    sheet.titleView?.text = title
                    adapter.notifyDataSetChanged()
                    val height = AndroidUtilities.dp(if (users.isEmpty()) 180f else (users.size.coerceAtMost(6) * 64).toFloat())
                    list.layoutParams.height = height
                    state.layoutParams.height = height
                    note.visibility = if ((group?.count ?: 0) > users.size && users.isNotEmpty()) View.VISIBLE else View.GONE
                    note.setText("仅显示服务器返回的最近 ${users.size} 位回应者")
                    (note.layoutParams as LayoutParams).topMargin = height
                    minimumHeight = height
                    requestLayout()
                    if (users.isEmpty()) {
                        state.setText("暂无回应者")
                        state.showTextView()
                    } else {
                        state.visibility = View.GONE
                        for (user in users) scope.launch {
                            val url = DiscourseAvatars.url(user.avatarTemplate, container.baseUrl) ?: return@launch
                            val peer = DiscourseAvatars.user(user.username, user.displayName, user.avatarTemplate,
                                container.baseUrl, user.animatedAvatarUrl)
                            val file = DiscourseAvatars.cache(container.imageOkHttpClient, url, peer)
                            if (!destroyed && file != null) {
                                adapter.notifyDataSetChanged()
                            }
                        }
                    }
                }.onFailure {
                    if (!destroyed && it !is kotlinx.coroutines.CancellationException) {
                        val message = "加载失败，点击重试"
                        state.setText(message)
                        state.contentDescription = message
                        state.isClickable = true
                        state.showTextView()
                    }
                }
        }
    }
}
