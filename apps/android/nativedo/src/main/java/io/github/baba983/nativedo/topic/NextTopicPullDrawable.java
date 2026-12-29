// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.baba983.nativedo.topic;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.ShapeDrawable;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.AnimatedTextView.AnimatedTextDrawable;
import org.telegram.ui.Components.CrossfadeDrawable;
import org.telegram.ui.Components.CubicBezierInterpolator;
import org.telegram.ui.Components.Text;

/** ChatPullingDownDrawable requires a Telegram dialog even at construction. Compose its service
 * background with Telegram's standalone text and icon transitions for the site's suggestion. */
final class NextTopicPullDrawable {
    static final int PULL_THRESHOLD_DP = 110;
    private static final String SWIPE = "继续上滑查看其他话题";
    private static final String RELEASE = "松开查看其他话题";

    private final View list;
    private final ShapeDrawable fill = Theme.createRoundRectDrawable(dp(20), 0);
    private final Drawable background;
    private final Text title = new Text("", 14, AndroidUtilities.bold());
    private final AnimatedTextDrawable hint = new AnimatedTextDrawable(true, true, true);
    private ValueAnimator transition;
    private float change;
    private CrossfadeDrawable icon;
    private int iconColor;
    private int width;
    private boolean armed;
    private long lastHaptic;
    private Runnable pending;

    NextTopicPullDrawable(View list) {
        this.list = list;
        // The list has no blur behind the service tint, so give small text a second layer of contrast.
        background = new LayerDrawable(new Drawable[]{fill, Theme.createServiceDrawable(dp(20), list, list)});
        hint.setTextSize(dp(13));
        hint.setGravity(Gravity.CENTER);
        hint.setAllowCancel(true);
        hint.setAnimationProperties(.5f, 0, 120, CubicBezierInterpolator.DEFAULT);
        hint.setOnWidthUpdatedListener(list::invalidate);
    }

    void setTarget(CharSequence value) {
        title.setText(value == null ? "" : value);
    }

    void setWidth(int width) {
        if (width == this.width) return;
        this.width = width;
        // Leave the floating 56dp page-up control clear, including on narrow screens.
        int half = Math.min(dp(170), Math.max(1, width / 2 - dp(56)));
        title.ellipsize(Math.max(1, 2 * half - dp(32)));
        hint.setBounds(width / 2 - half, -dp(34), width / 2 + half, -dp(10));
        if (hint.getText() == null) hint.setText(SWIPE, false);
    }

    void draw(Canvas canvas, View parent, float anchorY, float progress, float alpha) {
        if (armed != (progress >= 1f)) {
            moveTo(!armed, null);
            long now = SystemClock.uptimeMillis();
            if (now - lastHaptic > 100) {
                parent.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                lastHaptic = now;
            }
        }
        int offset = Math.round(dp(PULL_THRESHOLD_DP) * progress);
        if (offset < dp(8)) return;

        int color = Theme.getColor(Theme.key_chat_serviceText);
        if (icon == null || iconColor != color) {
            iconColor = color;
            icon = new CrossfadeDrawable(
                    Theme.getThemedDrawable(parent.getContext(), R.drawable.news_arrow_up, color),
                    Theme.getThemedDrawable(parent.getContext(), R.drawable.msg_text_check, color));
        }
        icon.setProgress(Math.max(0f, Math.min(1f, change)));
        int cx = width / 2;
        int top = -offset - Math.round(dp(40) * Math.max(0f, change - 1f));
        background.setBounds(hint.getBounds().left, top, hint.getBounds().right, -dp(4));
        canvas.save();
        canvas.translate(0, anchorY);
        canvas.clipRect(background.getBounds());
        float opacity = alpha * Math.min(1f, progress * 5f);
        if (opacity < 1f) canvas.saveLayerAlpha(null, Math.round(255 * opacity));
        fill.getPaint().setColor(Theme.getColor(Theme.key_chat_serviceBackground));
        background.draw(canvas);
        int cy = Math.min(top + Math.round(offset * .28f), -dp(72));
        int radius = Math.round(dp(14) * progress);
        icon.setBounds(cx - radius, cy - radius, cx + radius, cy + radius);
        icon.draw(canvas);
        title.draw(canvas, cx - title.getWidth() / 2, -dp(46), color, progress);
        hint.setTextColor(color);
        hint.draw(canvas);
        if (opacity < 1f) canvas.restore();
        canvas.restore();
    }

    void finishRelease(Runnable navigate) {
        if (pending != null) return;
        // UP can arrive before dispatchDraw has seen the last MOVE.
        setWidth(list.getWidth());
        moveTo(true, navigate);
    }

    // ChatPullingDownDrawable.runOnAnimationFinish settles the current bounce, not the hint.
    private void moveTo(boolean release, Runnable navigate) {
        cancelTransition();
        armed = release;
        boolean animate = RowsAdapter.animationsEnabled();
        hint.setText(armed ? RELEASE : SWIPE, animate, !armed);
        float target = armed ? 1f : 0f;
        if (!animate || change == target) {
            change = target;
            list.invalidate();
            if (navigate != null) navigate.run();
            return;
        }
        pending = navigate;
        transition = ValueAnimator.ofFloat(change, target);
        transition.setDuration(navigate == null ? 250 : 120);
        transition.setInterpolator(navigate == null ? CubicBezierInterpolator.EASE_OUT_BACK : CubicBezierInterpolator.DEFAULT);
        transition.addUpdateListener(animation -> {
            change = (float) animation.getAnimatedValue();
            list.invalidate();
        });
        transition.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                transition = null;
                Runnable finish = pending;
                pending = null;
                if (finish != null) finish.run();
            }
        });
        transition.start();
    }

    private void cancelTransition() {
        if (transition == null) return;
        pending = null;
        transition.removeAllListeners();
        transition.cancel();
        transition = null;
    }

    void reset() {
        cancelTransition();
        change = 0f;
        if (!armed && !hint.isAnimating()) return;
        armed = false;
        hint.setText(SWIPE, false);
    }
}
