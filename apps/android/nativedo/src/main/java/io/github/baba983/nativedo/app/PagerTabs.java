// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.baba983.nativedo.app;

import android.view.View;

import org.telegram.ui.Components.ScrollSlidingTextTabStrip;
import org.telegram.ui.Components.ViewPagerFixed;

/** Bind a finished, position-indexed text strip to ViewPagerFixed's animation clock. */
public final class PagerTabs {
    private PagerTabs() {}

    public static void bind(ScrollSlidingTextTabStrip strip, ViewPagerFixed pager, Runnable reselect) {
        // The strip's default click starts its own timed runnable before notifying its delegate.
        // Route taps directly to the pager so disabling system animations settles both together.
        for (int i = 0; i < strip.getTabsCount(); i++) {
            int page = i;
            strip.getTabsContainer().getChildAt(i).setOnClickListener(v -> {
                if (pager.isManualScrolling() || pager.isTouch()
                        || pager.getViewPages()[1] != null && pager.checkTabsAnimationInProgress()) return;
                if (page == pager.getCurrentPosition()) reselect.run();
                else pager.scrollToPosition(page);
            });
        }
        pager.addOnTabAnimationUpdateListener(manual -> {
            View[] pages = pager.getViewPages();
            if (pages[1] == null) {
                // After swapViews, nextPosition names the page just left.
                strip.selectTabWithId(pager.getCurrentPosition(), 1f);
            } else if (pages[0].getMeasuredWidth() > 0) {
                float progress = Math.abs(pages[0].getTranslationX()) / pages[0].getMeasuredWidth();
                strip.selectTabWithId(pager.getNextPosition(), progress);
            }
        });
    }
}
