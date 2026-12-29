// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.baba983.nativedo.topic;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Region;
import android.graphics.drawable.Drawable;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import androidx.core.graphics.ColorUtils;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.dynamicanimation.animation.FloatValueHolder;
import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ImageReceiver;
import org.telegram.messenger.MessageObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.ChatMessageCell;
import org.telegram.ui.Cells.TextSelectionHelper;
import org.telegram.ui.Components.AnimatedFloat;
import org.telegram.ui.Components.RecyclerAnimationScrollHelper;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.chat.ChatListViewPaddingsAnimator;
import org.telegram.ui.recyclerview.ChatListItemAnimator;

/**
 * The list a topic's posts are drawn in.
 *
 * <p>A {@link ChatMessageCell} builds the avatar's image but does not draw it: upstream's chat list
 * draws it after the row, so the avatar can sit at the bottom of a run of messages by one author and
 * overlap the next row. The position is therefore the row's business, and this list is where the row
 * finishes — the same place upstream does it, in `drawChild`.</p>
 *
 * <p>ChatActivity keeps swipe-to-reply private to its anonymous list. We use the same cell offset,
 * service background and arrow, with AnimatedFloat returning the post to rest on release.</p>
 */
public class PostListView extends RecyclerListView {

    /** Where a row's author comes from; the screen owns the participants. */
    public interface AvatarSource {
        TLRPC.User user(long senderId);
    }

    /** What a completed leftward drag asks for: the post that was let go of. */
    public interface SwipeReplyListener {
        void onSwipeReply(ChatMessageCell cell);
    }

    private AvatarSource avatarSource;
    private TextSelectionHelper.ChatListTextSelectionHelper textSelectionHelper;
    private SwipeReplyListener swipeReplyListener;
    private java.util.function.Consumer<ChatMessageCell> searchHighlighter;
    /** While set, a tap picks a message instead of reaching the cell (ChatActivity's action mode). */
    private java.util.function.Consumer<ChatMessageCell> pickListener;
    private boolean pickingGesture;
    private final android.view.GestureDetector gestures = new android.view.GestureDetector(getContext(),
            new android.view.GestureDetector.SimpleOnGestureListener() {
                @Override
                public void onLongPress(MotionEvent e) {
                    if (pickListener != null && findChildViewUnder(e.getX(), e.getY()) instanceof ChatMessageCell cell
                            && longClickItem(cell, getChildAdapterPosition(cell))) {
                        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    }
                }

                @Override
                public boolean onSingleTapUp(MotionEvent e) {
                    if (pickListener != null && findChildViewUnder(e.getX(), e.getY()) instanceof ChatMessageCell cell) {
                        pickListener.accept(cell);
                    }
                    return false;
                }
            });

    boolean selectingText() {
        return textSelectionHelper != null && (textSelectionHelper.isTryingSelect() || hasTextSelection());
    }

    // RecyclerListView otherwise offers DOWN to the bubble before its own long-press detector.
    // In action mode the list's tap and hold detector owns the entire row, including rich content.
    @Override
    protected boolean allowSelectChildAtPosition(float x, float y) {
        return pickListener == null && super.allowSelectChildAtPosition(x, y);
    }

    /** Null leaves message selection; otherwise taps toggle messages and never reach a cell. */
    public void setPickListener(java.util.function.Consumer<ChatMessageCell> listener) {
        if (listener != null) cancelSlidingView();
        pickListener = listener;
    }

    public void setSearchHighlighter(java.util.function.Consumer<ChatMessageCell> highlighter) {
        searchHighlighter = highlighter;
        invalidateViews();
    }

    /**
     * The initials a row shows while its author's picture is on its way. The cell builds one of its
     * own but does not hand it out, and the picture is given to the image loader without it: the
     * first ask would leave the bubble's avatar without anything to draw. The colour and the letters
     * come from the same {@link AvatarDrawable} the cell uses, so what is drawn before the picture
     * arrives is what would have been drawn anyway.
     */
    private final java.util.HashMap<Long, org.telegram.ui.Components.AvatarDrawable> placeholders =
            new java.util.HashMap<>();

    // Both forum adapters bind individual messages, never Telegram media groups. A cell can
    // change messages without detaching, so remember the binding that received ACTION_DOWN.
    private ChatMessageCell slidingView;
    private MessageObject slidingMessage;
    private boolean maybeStartTrackingSlidingView;
    private boolean startedTrackingSlidingView;
    private int startedTrackingPointerId;
    private int startedTrackingX;
    private int startedTrackingY;
    private boolean wasTrackingVibrate;
    private final AnimatedFloat returnOffset = new AnimatedFloat(this, 180, AndroidUtilities.decelerateInterpolator);

    /**
     * What the screen tells the list about the next-topic pull: whether the reader may make it now,
     * and what to do when one is let go past the threshold.
     */
    public interface NextTopicPullHost {
        /** Whether the reader may pull from the end of this list to another topic right now. */
        boolean canPullNextTopic();

        /** The reader let go past the threshold at the end of the list. */
        void onPullNextTopic();
    }

    /**
     * The pull the reader makes once the list is at the end of the topic's real stream: how far it
     * has come, in pixels, from the end. The screen reads it to draw the card, and the manager below
     * is the only thing that moves it (as the reference's own ListManager moves its chat).
     */
    private float pullingDownOffset;
    private ValueAnimator pullingDownBackAnimator;
    private NextTopicPullHost nextTopicPullHost;
    /**
     * The card the pull reveals. Drawn by this list's own {@code dispatchDraw}, after its children
     * (a card drawn in {@code onDraw} would sit under the post bubbles), so it repaints as the pull
     * grows. It cannot be drawn by the screen's frame instead: a {@code ViewGroup}'s own
     * {@code dispatchDraw} output is recorded in that parent's display list, and invalidating a
     * child does not rebuild it.
     */
    private final NextTopicPullDrawable pullDrawable = new NextTopicPullDrawable(this);

    /** The card the pull reveals; the screen names the candidate and drives its finish animation. */
    NextTopicPullDrawable pullDrawable() {
        return pullDrawable;
    }

    /**
     * Sets what the screen says about the pull. The list never guesses a candidate itself; the
     * screen owns the site's suggestion and the states that forbid the pull.
     */
    public void setNextTopicPullHost(NextTopicPullHost host) {
        nextTopicPullHost = host;
    }

    /** How far the pull from the end has come, in pixels; 0 when there is none. */
    public float getPullingDownOffset() {
        return pullingDownOffset;
    }

    /**
     * Puts the pull back to rest; the screen calls this when a release asked for the next topic but
     * the screen could not take it, so the card does not stay up over the list.
     */
    public void cancelNextTopicPull() {
        if (pullingDownOffset == 0) {
            return;
        }
        animatePullingDownBack();
    }

    private final ChatListViewPaddingsAnimator paddings = new ChatListViewPaddingsAnimator(this);
    private final EndOfListPullLayoutManager manager;
    public final RecyclerAnimationScrollHelper scrollHelper;

    /** ChatActivity.saveScrollPosition, anchored from the bottom of our chronological list. */
    public void setChatPaddings(int top, int bottom, boolean followComposer) {
        if (top == getPaddingTop() && bottom == getPaddingBottom()) return;
        boolean keepPosition = !fastScrollAnimationRunning && !manager.hasPendingScrollPosition()
                && !hasPendingAdapterUpdates();
        if (keepPosition && followComposer && bottom != getPaddingBottom()) {
            int position = manager.findLastVisibleItemPosition();
            View row = manager.findViewByPosition(position);
            if (row != null) {
                // Preserve a partially visible row. A short list consumes its empty space first.
                int gap = getHeight() - getPaddingBottom() - manager.getDecoratedBottom(row);
                manager.scrollToPositionWithOffset(position, Math.min(0, gap), true);
            }
        }
        paddings.setPaddings(top, bottom, keepPosition && !manager.hasPendingScrollPosition()
                && canScrollVertically(-1));
    }

    private class EndOfListPullLayoutManager
            extends androidx.recyclerview.widget.GridLayoutManagerFixed {

        EndOfListPullLayoutManager(Context context) {
            super(context, 1000, androidx.recyclerview.widget.LinearLayoutManager.VERTICAL, false);
            setSpanSizeLookup(new SpanSizeLookup() {
                @Override public int getSpanSize(int position) { return getSpanCount(); }
            });
        }

        // RecyclerView's delegate populates the node *after* the view. Its 1000 internal spans
        // represent one column, not a table in which every message is a full-width heading.
        @Override
        public int getColumnCountForAccessibility(RecyclerView.Recycler recycler, RecyclerView.State state) {
            return 1;
        }

        @Override
        public void onInitializeAccessibilityNodeInfoForItem(RecyclerView.Recycler recycler,
                RecyclerView.State state, View host, AccessibilityNodeInfoCompat info) {
            int row = getPosition(host);
            if (row != RecyclerView.NO_POSITION) {
                info.setCollectionItemInfo(AccessibilityNodeInfoCompat.CollectionItemInfoCompat.obtain(
                        row, 1, 0, 1, false, host.isSelected()));
            }
        }

        @Override
        public int scrollVerticallyBy(int dy, RecyclerView.Recycler recycler, RecyclerView.State state) {
            // A reverse drag while the pull is up gives the pull back first, before the list moves
            // (the reference's own rule, same direction).
            if (dy < 0 && pullingDownOffset != 0) {
                pullingDownOffset += dy;
                if (pullingDownOffset < 0) {
                    dy = (int) pullingDownOffset;
                    pullingDownOffset = 0;
                } else {
                    dy = 0;
                }
                PostListView.this.invalidate();
            }

            int scrolled = super.scrollVerticallyBy(dy, recycler, state);

            // Only an upward drag the list could not take - the real end, with the whole stream
            // loaded and nothing else claiming the gesture - grows the pull. The damping and the
            // 110dp/160dp ramp are the reference's.
            boolean allow = nextTopicPullHost != null && nextTopicPullHost.canPullNextTopic()
                    && PostListView.this.getScrollState() == RecyclerView.SCROLL_STATE_DRAGGING
                    && !hasTextSelection()
                    && !PostListView.this.canScrollVertically(1);
            if (allow && dy > 0 && scrolled == 0) {
                if (pullingDownBackAnimator != null) {
                    pullingDownBackAnimator.removeAllListeners();
                    pullingDownBackAnimator.cancel();
                }
                float k;
                if (pullingDownOffset < AndroidUtilities.dp(NextTopicPullDrawable.PULL_THRESHOLD_DP)) {
                    float progress = pullingDownOffset / AndroidUtilities.dp(NextTopicPullDrawable.PULL_THRESHOLD_DP);
                    k = 0.65f * (1f - progress) + 0.45f * progress;
                } else if (pullingDownOffset < AndroidUtilities.dp(160)) {
                    float progress = (pullingDownOffset - AndroidUtilities.dp(NextTopicPullDrawable.PULL_THRESHOLD_DP)) / AndroidUtilities.dp(50);
                    k = 0.45f * (1f - progress) + 0.05f * progress;
                } else {
                    k = 0.05f;
                }
                pullingDownOffset += dy * k;
                PostListView.this.invalidate();
            }

            // The reference's own overscroll change: while the pull is up the list must not draw its
            // own glow over the card.
            int overScroll = pullingDownOffset == 0
                    ? View.OVER_SCROLL_ALWAYS : View.OVER_SCROLL_NEVER;
            if (PostListView.this.getOverScrollMode() != overScroll) {
                PostListView.this.setOverScrollMode(overScroll);
            }
            return scrolled;
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        // During rebound the offset belongs to the animation. A fresh pull cancels it above.
        if (e != null && pullingDownOffset != 0
                && (pullingDownBackAnimator == null || !pullingDownBackAnimator.isStarted())
                && (e.getActionMasked() == MotionEvent.ACTION_UP
                || e.getActionMasked() == MotionEvent.ACTION_CANCEL)) {
            onPullingDownGestureEnd(e.getActionMasked() == MotionEvent.ACTION_UP);
        }
        // Finish the detector's stream even if a hold starts a range or clears the last tick.
        // The initial long press belongs to RecyclerListView and must not become a tap on release.
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) pickingGesture = pickListener != null;
        boolean handled = super.dispatchTouchEvent(e);
        if (pickingGesture) gestures.onTouchEvent(e);
        return handled;
    }

    /**
     * The release, ported from the reference's chat list {@code onTouchEvent}: a let-go past the
     * threshold with a candidate to go to asks the screen for it; anything under the threshold, and
     * every {@code ACTION_CANCEL}, only puts the pull back.
     */
    private void onPullingDownGestureEnd(boolean actionUp) {
        float progress = Math.min(1f, pullingDownOffset / AndroidUtilities.dp(NextTopicPullDrawable.PULL_THRESHOLD_DP));
        if (actionUp && progress >= 1f && nextTopicPullHost != null
                && nextTopicPullHost.canPullNextTopic()) {
            nextTopicPullHost.onPullNextTopic();
            return;
        }
        animatePullingDownBack();
    }

    private void animatePullingDownBack() {
        if (pullingDownBackAnimator != null) {
            pullingDownBackAnimator.removeAllListeners();
            pullingDownBackAnimator.cancel();
        }
        pullingDownBackAnimator = ValueAnimator.ofFloat(pullingDownOffset, 0f);
        pullingDownBackAnimator.addUpdateListener(animation -> {
            pullingDownOffset = (float) animation.getAnimatedValue();
            invalidate();
        });
        pullingDownBackAnimator.setDuration(200);
        pullingDownBackAnimator.setInterpolator(AndroidUtilities.decelerateInterpolator);
        pullingDownBackAnimator.start();
    }

    // ChatActivity's anonymous list owns these three springs. Keep its forces and pixel precision.
    private static final float SPRING_SCALE = 2000f;
    private final FloatValueHolder visibility = new FloatValueHolder(0);
    private final FloatValueHolder fill = new FloatValueHolder(0);
    private final FloatValueHolder ring = new FloatValueHolder(0);
    private final SpringAnimation visibilitySpring = spring(visibility, SpringForce.STIFFNESS_MEDIUM,
            SpringForce.DAMPING_RATIO_NO_BOUNCY).setMaxValue(SPRING_SCALE);
    private final SpringAnimation fillSpring = spring(fill, 400f, SpringForce.DAMPING_RATIO_MEDIUM_BOUNCY);
    private final SpringAnimation ringSpring = spring(ring, 200f, SpringForce.DAMPING_RATIO_NO_BOUNCY);
    private boolean slidingBeyondMax;
    private final Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path cutout = new Path();
    // The disc moves inside the list, so supply its shader position rather than the list's origin.
    private final Drawable disc = Theme.createServiceDrawable(AndroidUtilities.dp(20), this, null);

    private SpringAnimation spring(FloatValueHolder value, float stiffness, float damping) {
        return new SpringAnimation(value).setMinValue(0f)
                .setSpring(new SpringForce(0).setStiffness(stiffness).setDampingRatio(damping))
                .addUpdateListener((animation, v, velocity) -> invalidate());
    }

    private static void resetSpring(SpringAnimation spring, FloatValueHolder value) {
        spring.cancel();
        spring.setStartVelocity(0);
        spring.getSpring().setFinalPosition(0);
        value.setValue(0);
    }

    private void resetFill() {
        resetSpring(fillSpring, fill);
        resetSpring(ringSpring, ring);
        slidingBeyondMax = false;
    }

    public PostListView(Context context) {
        super(context);
        manager = new EndOfListPullLayoutManager(context);
        setLayoutManager(manager);
        scrollHelper = new RecyclerAnimationScrollHelper(this, manager);
        setVerticalScrollBarEnabled(false);
        setClipToPadding(false);
        setScrollBarStyle(SCROLLBARS_OUTSIDE_OVERLAY);
        // Like ChannelAdminLogActivity, the newest row is last. Paging is never a send.
        ChatListItemAnimator animator = new ChatListItemAnimator(null, this, null);
        animator.setReversePositions(true);
        animator.setShouldAnimateEnterFromBottom(false);
        setItemAnimator(animator);
        // ChatActivity's own chat-list flags: taps fire on touch-down and rows do not flash a
        // highlight state the chat suppresses; nested scrolling stays off (no nested parent here).
        setInstantClick(true);
        setDisableHighlightState(true);
        // Keep RecyclerView's item delegate instead of RecyclerListView's generic click delegate.
        setAccessibilityEnabled(false);
        setNestedScrollingEnabled(false);
        outline.setStyle(Paint.Style.STROKE);
        outline.setStrokeCap(Paint.Cap.ROUND);
    }

    public void setAvatarSource(AvatarSource source) {
        avatarSource = source;
    }

    /** The selection a touch may cancel; the screen owns it, the list forwards the touches. */
    public void setTextSelectionHelper(TextSelectionHelper.ChatListTextSelectionHelper helper) {
        textSelectionHelper = helper;
    }

    /** What a completed leftward drag on a post reports. */
    public void setSwipeReplyListener(SwipeReplyListener listener) {
        if (listener == null) cancelSlidingView();
        swipeReplyListener = listener;
    }

    public boolean hasTextSelection() {
        return textSelectionHelper != null && textSelectionHelper.isInSelectionMode();
    }

    /**
     * A selection that starts takes the gesture over; the screen calls this from its selection
     * callback, the way ChatActivity's callback ends a sliding view the same way.
     */
    public void cancelSlidingView() {
        if (slidingView == null) return;
        slidingView.setSlidingOffset(0);
        slidingView = null;
        slidingMessage = null;
        returnOffset.force(0);
        resetSpring(visibilitySpring, visibility);
        resetFill();
        if (startedTrackingSlidingView) setCanScrollVertically(true);
        wasTrackingVibrate = false;
        maybeStartTrackingSlidingView = startedTrackingSlidingView = false;
        invalidate();
    }

    @Override
    public void onChildDetachedFromWindow(View child) {
        if (child == slidingView) cancelSlidingView();
        super.onChildDetachedFromWindow(child);
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelSlidingView();
        super.onDetachedFromWindow();
    }

    private void checkReplyTarget() {
        if (slidingView != null && (slidingView.getMessageObject() != slidingMessage
                || getChildAdapterPosition(slidingView) == NO_POSITION || hasTextSelection())) {
            cancelSlidingView();
        }
    }

    private void setCanScrollVertically(boolean value) {
        if (getLayoutManager() instanceof androidx.recyclerview.widget.GridLayoutManagerFixed) {
            ((androidx.recyclerview.widget.GridLayoutManagerFixed) getLayoutManager()).setCanScrollVertically(value);
        }
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent e) {
        if (textSelectionHelper != null) {
            textSelectionHelper.checkSelectionCancel(e);
        }
        boolean result = super.onInterceptTouchEvent(e);
        if (pickListener != null) return true;
        processTouchEvent(e);
        return result;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (textSelectionHelper != null) {
            textSelectionHelper.checkSelectionCancel(e);
        }
        boolean result = super.onTouchEvent(e);
        if (pickListener != null) return true;
        processTouchEvent(e);
        return startedTrackingSlidingView || result;
    }

    @Override
    public void requestDisallowInterceptTouchEvent(boolean disallowIntercept) {
        super.requestDisallowInterceptTouchEvent(disallowIntercept);
        if (slidingView != null) {
            processTouchEvent(null);
        }
    }

    /** The touch half of upstream's swipe: ChatActivity's chat list `processTouchEvent`. */
    private void processTouchEvent(MotionEvent e) {
        checkReplyTarget();
        if (e != null && e.getAction() == MotionEvent.ACTION_DOWN && !startedTrackingSlidingView && !maybeStartTrackingSlidingView) {
            // A new touch can land while the previous swipe is still springing back.
            if (slidingView != null) cancelSlidingView();
            if (swipeReplyListener == null) return;
            if (getPressedChildView() instanceof ChatMessageCell cell) {
                MessageObject message = cell.getMessageObject();
                if (hasTextSelection() || message == null || message.getId() < 0
                        || message.isEphemeral() && message.isOut()) return;
                slidingView = cell;
                slidingMessage = message;
                startedTrackingPointerId = e.getPointerId(0);
                maybeStartTrackingSlidingView = true;
                startedTrackingX = (int) e.getX();
                startedTrackingY = (int) e.getY();
            }
        } else if (slidingView != null && e != null && e.getAction() == MotionEvent.ACTION_MOVE && e.getPointerId(0) == startedTrackingPointerId) {
            int dx = Math.max(AndroidUtilities.dp(-80), Math.min(0, (int) (e.getX() - startedTrackingX)));
            int dy = Math.abs((int) e.getY() - startedTrackingY);
            if (getScrollState() == SCROLL_STATE_IDLE && maybeStartTrackingSlidingView && !startedTrackingSlidingView && dx <= -AndroidUtilities.getPixelsInCM(0.4f, true) && Math.abs(dx) / 3 > dy) {
                MotionEvent event = MotionEvent.obtain(0, 0, MotionEvent.ACTION_CANCEL, 0, 0, 0);
                slidingView.onTouchEvent(event);
                super.onInterceptTouchEvent(event);
                event.recycle();
                setCanScrollVertically(false);
                maybeStartTrackingSlidingView = false;
                startedTrackingSlidingView = true;
                startedTrackingX = (int) e.getX();
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
            } else if (startedTrackingSlidingView) {
                if (Math.abs(dx) >= AndroidUtilities.dp(50)) {
                    if (!wasTrackingVibrate) {
                        try {
                            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
                        } catch (Exception ignore) {}
                        wasTrackingVibrate = true;
                    }
                } else {
                    wasTrackingVibrate = false;
                }
                slidingView.setSlidingOffset(dx);
                invalidate();
            }
        } else if (slidingView != null && (startedTrackingSlidingView || maybeStartTrackingSlidingView)
                && (e == null || e.getActionMasked() == MotionEvent.ACTION_CANCEL
                || e.getActionMasked() == MotionEvent.ACTION_UP || e.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN)) {
            boolean reply = startedTrackingSlidingView && e != null && e.getActionMasked() == MotionEvent.ACTION_UP
                    && e.getPointerId(0) == startedTrackingPointerId
                    && startedTrackingX - e.getX() >= AndroidUtilities.dp(50)
                    && slidingView.getNonAnimationTranslationX(false) <= -AndroidUtilities.dp(50);
            if (slidingView.getSlidingOffsetX() == 0) {
                cancelSlidingView();
                return;
            }
            wasTrackingVibrate = false;
            maybeStartTrackingSlidingView = startedTrackingSlidingView = false;
            setCanScrollVertically(true);
            returnOffset.force(slidingView.getSlidingOffsetX());
            returnOffset.set(0);
            if (reply && swipeReplyListener != null) swipeReplyListener.onSwipeReply(slidingView);
        }
    }

    @Override
    public void onDraw(Canvas c) {
        super.onDraw(c);
        checkReplyTarget();
        if (slidingView == null || maybeStartTrackingSlidingView) return;
        if (!startedTrackingSlidingView) {
            slidingView.setSlidingOffset(returnOffset.getValue());
            if (!returnOffset.isInProgress()) {
                cancelSlidingView();
                return;
            }
        }
        drawReplyButton(c);
    }

    /**
     * The card the pull reveals, over the children: a card drawn in {@code onDraw} would sit under
     * the post bubbles it is meant to cover, so it is drawn after they are (this list is the view
     * that repaints as the pull grows, which is also why the card is drawn here and not in the
     * screen's frame - a {@code ViewGroup}'s recorded display list is not rebuilt when a child is
     * invalidated).
     */
    @Override
    protected void dispatchDraw(Canvas canvas) {
        // ChatActivity lifts the messages with the pull, exposing the next-topic card below them.
        canvas.save();
        canvas.translate(0, -pullingDownOffset);
        super.dispatchDraw(canvas);
        canvas.restore();
        drawNextTopicPull(canvas);
    }

    /**
     * The reference's own placement above the composer: the list's own height less the band it
     * keeps for the composer.
     */
    private void drawNextTopicPull(Canvas canvas) {
        if (pullingDownOffset <= 0f) {
            pullDrawable.reset();
            return;
        }
        pullDrawable.setWidth(getWidth());
        float anchor = getHeight() - getPaddingBottom();
        float progress = Math.min(1f, pullingDownOffset / AndroidUtilities.dp(NextTopicPullDrawable.PULL_THRESHOLD_DP));
        pullDrawable.draw(canvas, this, anchor, progress, 1f);
    }

    /** The disc the drag paints: ChatActivity's chat list `drawReplyButton`. */
    private void drawReplyButton(Canvas canvas) {
        if (Looper.myLooper() != Looper.getMainLooper()) return;
        float translation = slidingView.getNonAnimationTranslationX(false);
        float target = translation <= -AndroidUtilities.dp(20) ? SPRING_SCALE : 0;
        if (visibilitySpring.getSpring().getFinalPosition() != target) {
            visibilitySpring.getSpring().setFinalPosition(target);
            if (!visibilitySpring.isRunning()) visibilitySpring.start();
        }
        float icon = visibility.getValue() / SPRING_SCALE;
        if (icon == 0 && target == 0) {
            resetFill();
            return;
        }
        float progress = androidx.core.math.MathUtils.clamp(
                (-translation - AndroidUtilities.dp(20)) / AndroidUtilities.dp(30), 0, 1);
        if (fillSpring.getSpring().getFinalPosition() == SPRING_SCALE) {
            progress = 1f;
        } else if (progress == 1f) {
            fillSpring.animateToFinalPosition(SPRING_SCALE);
            ringSpring.animateToFinalPosition(SPRING_SCALE);
        }
        if (icon == 0) return;

        float x = getMeasuredWidth() + translation * (slidingMessage.isOut() ? 0.5f : 1f);
        float y = slidingView.getTop() + slidingView.getMeasuredHeight() / 2f;
        float filled = fill.getValue() / SPRING_SCALE;
        if (filled > 1) slidingBeyondMax = true;
        float scale = slidingBeyondMax ? filled : icon;
        float radius = AndroidUtilities.dp(16) * scale;
        float stroke = AndroidUtilities.dp(2);
        Paint background = Theme.getThemePaint(Theme.key_paint_chatActionBackground);
        Paint darken = Theme.getThemePaint(Theme.key_paint_chatActionBackgroundDarken);
        int originalColor = darken.getColor();
        try {
            if (Theme.hasGradientService() && ColorUtils.calculateLuminance(Theme.getColor(Theme.key_windowBackgroundWhite)) <= 0.5f) {
                darken.setColor(ColorUtils.setAlphaComponent(Color.WHITE, darken.getAlpha()));
            }
            if (filled == 0) drawRing(canvas, x, y, radius - stroke / 2, stroke, progress, icon);
            disc.setBounds((int) (x - radius), (int) (y - radius), (int) (x + radius), (int) (y + radius));
            Theme.applyServiceShaderMatrix(getMeasuredWidth(), AndroidUtilities.displaySize.y, 0, getY() + disc.getBounds().top);
            drawDisc(canvas, background, darken, icon * 0.6f * progress);
            int save = canvas.save();
            if (!slidingBeyondMax && filled < 1) {
                cutout.rewind();
                cutout.addCircle(x, y, AndroidUtilities.dp(16) * (1 - filled), Path.Direction.CW);
                canvas.clipPath(cutout, Region.Op.DIFFERENCE);
            }
            drawDisc(canvas, background, darken, icon * 0.4f);
            canvas.restoreToCount(save);
            float pulse = ring.getValue() / SPRING_SCALE;
            if (pulse > 0 && pulse < 1) {
                float width = (1 - pulse) * stroke;
                drawRing(canvas, x, y, AndroidUtilities.dp(16) * (1 + pulse) - width, width, 1, icon);
            }
        } finally {
            darken.setColor(originalColor);
        }

        Drawable arrow = Theme.getThemeDrawable(Theme.key_drawable_replyIcon);
        int alpha = arrow.getAlpha();
        arrow.setAlpha((int) (icon * 255));
        float halfWidth = arrow.getIntrinsicWidth() / 2f * scale;
        float halfHeight = arrow.getIntrinsicHeight() / 2f * scale;
        arrow.setBounds((int) (x - halfWidth), (int) (y - halfHeight), (int) (x + halfWidth), (int) (y + halfHeight));
        arrow.draw(canvas);
        arrow.setAlpha(alpha);
    }

    // ServiceDrawable ignores setAlpha. Fade its two shared paints independently, as ChatActivity does.
    private void drawDisc(Canvas canvas, Paint background, Paint darken, float opacity) {
        int alpha = background.getAlpha();
        int darkAlpha = darken.getAlpha();
        try {
            background.setAlpha((int) (alpha * opacity));
            darken.setAlpha((int) (darkAlpha * opacity));
            disc.draw(canvas);
        } finally {
            background.setAlpha(alpha);
            darken.setAlpha(darkAlpha);
        }
    }

    private void drawRing(Canvas canvas, float x, float y, float radius, float width, float progress, float opacity) {
        if (radius <= 0 || progress <= 0) return;
        AndroidUtilities.rectTmp.set(x - radius, y - radius, x + radius, y + radius);
        Theme.applyServiceShaderMatrix(getMeasuredWidth(), AndroidUtilities.displaySize.y, 0, getY() + AndroidUtilities.rectTmp.top);
        outline.setStrokeWidth(width);
        int layers = Theme.hasGradientService() ? 2 : 1;
        for (int i = 0; i < layers; i++) {
            Paint paint = Theme.getThemePaint(i == 0 ? Theme.key_paint_chatActionBackground : Theme.key_paint_chatActionBackgroundDarken);
            outline.setShader(paint.getShader());
            outline.setColor(paint.getColor());
            outline.setAlpha((int) (paint.getAlpha() * opacity));
            canvas.drawArc(AndroidUtilities.rectTmp, -90, 360 * progress, false, outline);
        }
    }

    @Override
    public boolean drawChild(Canvas canvas, View child, long drawingTime) {
        if (searchHighlighter != null && child instanceof ChatMessageCell) {
            searchHighlighter.accept((ChatMessageCell) child);
        }
        if (child instanceof ChatMessageCell cell) {
            var background = cell.getBackgroundDrawable();
            if (background.isAnimationInProgress() || cell.isDrawingSelectionBackground()) {
                int top = (int) cell.getY();
                background.setColor(getThemedColor(Theme.key_chat_selectedBackground));
                background.setBounds(0, top, getMeasuredWidth(), top + cell.getMeasuredHeight());
                canvas.save();
                canvas.clipRect(background.getBounds());
                background.draw(canvas);
                canvas.restore();
            }
        }
        boolean result = super.drawChild(canvas, child, drawingTime);
        if (child instanceof ChatMessageCell cell && cell.getAvatarImage() != null) {
            drawAvatar(canvas, cell);
        }
        // ChatActivity.drawChild: the selection checkbox sits in the list's gutter, not the cell.
        if (child instanceof ChatMessageCell cell && cell.isCheckBoxVisible()) {
            cell.drawCheckBox(canvas);
        }
        return result;
    }

    /**
     * Points the row at the avatar that was downloaded for its author. The cell asks upstream for
     * the author's photo whenever it is bound or attached again, and that photo is a file location
     * nothing fetches from (there is no Telegram account behind it). What the image loader can read
     * is the file our client downloaded, named by its path — the same way a post's own images are
     * drawn — and it is handed over here, after the cell's own decisions, so nothing takes it back.
     * When the site says the author's avatar animates, the location handed over is an animation one,
     * so the loader plays it instead of drawing a single frame.
     */
    private void ensureAvatar(ChatMessageCell cell) {
        ImageReceiver avatar = cell.getAvatarImage();
        if (avatar == null || avatarSource == null || cell.getMessageObject() == null
                || cell.getMessageObject().messageOwner == null) {
            return;
        }
        TLRPC.User author = avatarSource.user(
                org.telegram.messenger.MessageObject.getFromChatId(cell.getMessageObject().messageOwner));
        if (author == null) {
            return;
        }
        org.telegram.messenger.ImageLocation current = avatar.getImageLocation();
        boolean needsAnimation = DiscourseAvatars.INSTANCE.isAnimated(author)
                && (current == null || current.imageType != org.telegram.messenger.FileLoader.IMAGE_TYPE_ANIMATION);
        // A cached GIF can arrive through the cell's ordinary photo ask first; replace that still
        // once with its animation path. Otherwise keep a picture already present or being read.
        if (!needsAnimation && (avatar.getBitmap() != null || avatar.getImageDrawable() != null
                || (current != null && current.path != null))) {
            return;
        }
        // The module's own location: a plain path location for a still avatar, and an animation
        // location for a peer the site says animates, so upstream's loader plays the GIF the site
        // advertised rather than decoding one frame of it.
        org.telegram.messenger.ImageLocation location = DiscourseAvatars.INSTANCE.imageLocation(author);
        if (location == null) {
            return;
        }
        avatar.setImage(location, "50_50", placeholder(avatar, author), null, null, 0);
    }

    /**
     * What the spot shows until the picture is read: the initials the cell itself put there, or one
     * of our own when it has none — the hand-over would otherwise leave the spot empty.
     */
    private org.telegram.ui.Components.AvatarDrawable placeholder(ImageReceiver avatar, TLRPC.User author) {
        if (avatar.getDrawable() instanceof org.telegram.ui.Components.AvatarDrawable) {
            return (org.telegram.ui.Components.AvatarDrawable) avatar.getDrawable();
        }
        org.telegram.ui.Components.AvatarDrawable drawable = placeholders.get(author.id);
        if (drawable == null) {
            drawable = new org.telegram.ui.Components.AvatarDrawable();
            drawable.setInfo(0, author);
            placeholders.put(author.id, drawable);
        }
        return drawable;
    }

    /** ChatActivity.drawChild, with adapter positions increasing downwards in both our lists. */
    private void drawAvatar(Canvas canvas, ChatMessageCell cell) {
        ImageReceiver avatar = cell.getAvatarImage();
        int position = getChildAdapterPosition(cell);
        // The last attached bubble takes over when the real tail scrolls off screen. Use the
        // adapter's pins, not author identity: neighbouring floors can have the same author.
        if (position == RecyclerView.NO_POSITION || cell.drawPinnedBottom()
                && findViewHolderForAdapterPosition(position + 1) != null) {
            avatar.setVisible(false, false);
            return;
        }
        ensureAvatar(cell);
        float tx = cell.getSlidingOffsetX() + cell.getCheckBoxTranslation();
        int top = childTop(cell);
        ChatMessageCell first = cell;
        for (int i = 0; i < 20 && position > 0 && first.drawPinnedTop(); i++) {
            ViewHolder previous = findViewHolderForAdapterPosition(--position);
            if (previous == null || !(previous.itemView instanceof ChatMessageCell above)
                    || !above.drawPinnedBottom()) break;
            first = above;
            top = childTop(first);
            if (cell.isCheckBoxVisible() && tx == 0 && first.getCheckBoxTranslation() > 0) {
                tx = first.getCheckBoxTranslation();
            }
        }
        int y = (int) cell.getY() + (int) cell.getPaddingTopAnimated() + cell.getLayoutHeight();
        y += (int) cell.getTransitionParams().deltaBottom;
        int maxY = getMeasuredHeight() - getPaddingBottom();
        if (y > maxY) {
            y = maxY;
        }
        if (y - AndroidUtilities.dp(48) < top) {
            y = top + AndroidUtilities.dp(48);
        }
        if (!cell.drawPinnedBottom()) {
            y = Math.min(y, (int) (cell.getY() + cell.getMeasuredHeight() + cell.getDeltaBottom()));
        }
        avatar.setImageY(y - AndroidUtilities.dp(44));
        avatar.setVisible(true, false);
        // Upstream's chat list fades a new avatar in, and the fade is the only thing that ever
        // raises the image's own alpha: without it the cell draws the author's initials forever,
        // because this list draws a settled avatar rather than running that animation.
        avatar.setCurrentAlpha(1f);
        // ChatActivity.drawChild: the avatar follows the swipe and the selection checkbox slide.
        canvas.save();
        canvas.translate(tx, 0);
        if (cell.shouldDrawAlphaLayer()) {
            avatar.setAlpha(cell.getAlpha());
            canvas.scale(cell.getScaleX(), cell.getScaleY(), cell.getX() + cell.getPivotX(),
                    cell.getY() + (cell.getHeight() >> 1));
        } else {
            avatar.setAlpha(1f);
        }
        avatar.draw(canvas);
        canvas.restore();
    }

    private int childTop(View child) {
        return (int) child.getY() + child.getPaddingTop();
    }
}
