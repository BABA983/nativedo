// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.baba983.nativedo.profile;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.Context;
import android.graphics.Canvas;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;

import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.ScrollSlidingTextTabStrip;
import org.telegram.ui.Components.ViewPagerFixed;
import org.telegram.ui.Components.blur3.BlurredBackgroundDrawableViewFactory;
import org.telegram.ui.Components.blur3.drawable.BlurredBackgroundDrawable;
import org.telegram.ui.Components.blur3.drawable.color.impl.BlurredBackgroundProviderImpl;

import io.github.baba983.nativedo.app.PagerTabs;

/**
 * The profile's tab area.
 *
 * <p>Ported from upstream's {@code SharedMediaLayout} - the tab strip, its colors and the paging
 * mechanism, not the Telegram-account-bound class itself (its pages load a user's photos, stories
 * and music through tgnet). The strip is upstream's own
 * (SharedMediaLayout.java:3740-3760 builds it with {@code dp(7)} padding, a 50dp frame and
 * {@code animationDuration = 320}; 4404-4405 set the profile tab colors and the minimal width),
 * and the pages are laid out the way SharedMediaLayout pads its own page lists
 * (SharedMediaLayout.java:3100: {@code setPadding(0, dp(48 + 6), 0, 0)}, which is what
 * {@link #PAGE_TOP_PADDING_DP} repeats). The pager is upstream's {@link ViewPagerFixed}, the
 * component DialogsActivity's search and other in-app pagers use.</p>
 *
 * <p>What is left out is everything account-bound: the media preloader, the fast-scroll tooltip,
 * the action mode, the search item and the story/gift pages.</p>
 */
public class ProfileSharedMediaView extends FrameLayout {

    /** The strip's own height (SharedMediaLayout.java:3751: a 50dp frame with 7dp padding). */
    public static final int STRIP_HEIGHT_DP = 50;

    /**
     * The room a page keeps above its first row for the strip, as SharedMediaLayout's pages do
     * ({@code dp(48 + 6)} at SharedMediaLayout.java:3100).
     */
    public static final int PAGE_TOP_PADDING_DP = 54;

    /** What the fragment supplies: the tabs' names and one view per tab. */
    public interface Delegate {

        int getTabCount();

        CharSequence getTabTitle(int index);

        /**
         * Builds the page's view, once. The fragment draws the page's list, its shimmer and its
         * empty state and keeps the reference for paging; the media view only holds the pager.
         */
        View onCreatePageView(int index);

        /** A tab became the visible page; the first call is also the page's first load. */
        void onPageSelected(int index);

        /** The reader tapped the tab already showing: the page scrolls back to its top. */
        void onPageReselected(int index);
    }

    private final Delegate delegate;
    private final Theme.ResourcesProvider resourcesProvider;
    private final ScrollSlidingTextTabStrip tabStrip;
    private final ViewPagerFixed pager;
    /** The strip's blur, drawn from the fragment's own simple-glass source. */
    private final BlurredBackgroundDrawableViewFactory glassFactory;
    /** Records the pages under the strip in the same pass that draws them. */
    private final Runnable recordGlass;
    private BlurredBackgroundDrawable stripBackground;
    private int currentTab = -1;
    private boolean tabsBuilt;
    /** Whether the strip is pinned under the action bar (the media header's own state). */
    private boolean pinnedToTop;

    public ProfileSharedMediaView(@NonNull Context context, Theme.ResourcesProvider resourcesProvider, @NonNull Delegate delegate,
                                  @NonNull BlurredBackgroundDrawableViewFactory glassFactory, @NonNull Runnable recordGlass) {
        super(context);
        this.delegate = delegate;
        this.resourcesProvider = resourcesProvider;
        this.glassFactory = glassFactory;
        this.recordGlass = recordGlass;

        tabStrip = new ScrollSlidingTextTabStrip(context, resourcesProvider);
        tabStrip.setColors(
                Theme.key_profile_tabSelectedLine,
                Theme.key_profile_tabSelectedText,
                Theme.key_profile_tabText,
                Theme.key_profile_tabSelector);
        tabStrip.setUseMinimalWidth(true);
        tabStrip.setPadding(0, dp(7), 0, dp(7));
        tabStrip.setClipToPadding(false);
        pager = new ViewPagerFixed(context, resourcesProvider) {
            private boolean swipeFromRows;

            @Override
            public boolean onTouchEvent(MotionEvent event) {
                if (event != null && event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    // SharedMediaLayout reserves the strip and the first 42dp under it.
                    swipeFromRows = event.getY() >= tabStrip.getY() + dp(48 + 42);
                }
                return super.onTouchEvent(event);
            }

            @Override
            protected boolean canScroll(MotionEvent event) {
                return swipeFromRows;
            }

            @Override
            protected long getManualScrollDuration() {
                // A tap switches pages the way SharedMediaLayout's does: its strip's own 320 ms
                // (animationDuration = 320, SharedMediaLayout.java:4403), with the pages sliding
                // under the same clock.
                return 320;
            }

            @Override
            protected void onTabPageSelected(int position, boolean forward) {
                selectPagerTab(position);
            }

            @Override
            protected void onItemSelected(View currentPage, View oldPage, int position, int oldPosition) {
                // A swipe loads on commit; a tap already started loading in onTabPageSelected.
                selectPagerTab(position);
            }
        };
        // The strip's own surface is upstream's blur3 glass (SharedMediaLayout.java:3740-3750):
        // a rounded capsule over the pages, not a flat band. Upstream's factory is this client's
        // GlassPanelHost, the same one the home strip and the topic capsules use; on a device whose
        // blur is off it falls back to the provider's flat colour, exactly as upstream's own
        // provider does.
        stripBackground = glassFactory.create(
                tabStrip, BlurredBackgroundProviderImpl.topPanel(resourcesProvider));
        stripBackground.setRadius(dp(18));
        stripBackground.setPadding(dp(6.666f));
        // Upstream draws no flat background under the strip; the glass is the surface
        // (SharedMediaLayout.java:3748-3750: setBackground(null) + setBlurredBackground).
        tabStrip.setBackground(null);
        tabStrip.setBlurredBackground(stripBackground);
        tabStrip.setOpen(false);
        pager.setAdapter(new ViewPagerFixed.Adapter() {
            @Override
            public int getItemCount() {
                return delegate.getTabCount();
            }

            @Override
            public View createView(int viewType) {
                return delegate.onCreatePageView(viewType);
            }

            @Override
            public void bindView(View view, int position, int viewType) {
                // A page's rows are bound by the fragment when they arrive.
            }

            @Override
            public int getItemViewType(int position) {
                return position;
            }

            @Override
            public CharSequence getItemTitle(int position) {
                return delegate.getTabTitle(position);
            }
        });

        // The pager goes in first and the strip over it: the strip is the pinned surface the
        // pages scroll under (upstream adds it after the pages, SharedMediaLayout.java:3751).
        addView(pager, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.TOP | Gravity.LEFT));
        addView(tabStrip, LayoutHelper.createFrame(
                LayoutHelper.WRAP_CONTENT,
                STRIP_HEIGHT_DP,
                Gravity.CENTER_HORIZONTAL | Gravity.TOP, -2, 0, -2, 0));
        selectTab(0, false);
    }

    /**
     * Fills the strip's tab list. Called once from the fragment after its child view is attached:
     * upstream also adds its tabs after construction (SharedMediaLayout.updateTabs).
     */
    public void buildTabs() {
        if (tabsBuilt) {
            return;
        }
        tabsBuilt = true;
        int count = delegate.getTabCount();
        for (int i = 0; i < count; i++) {
            tabStrip.addTextTab(i, delegate.getTabTitle(i));
        }
        tabStrip.setInitialTabId(0);
        tabStrip.finishAddingTabs();
        PagerTabs.bind(tabStrip, pager, () -> delegate.onPageReselected(currentTab));
    }

    private void selectTab(int index, boolean notify) {
        currentTab = index;
        pager.setPosition(index);
        if (notify) {
            delegate.onPageSelected(index);
        }
    }

    private void selectPagerTab(int position) {
        if (position < 0 || position >= delegate.getTabCount() || position == currentTab) {
            return;
        }
        currentTab = position;
        delegate.onPageSelected(position);
    }

    /** The media header's pinned state, upstream's {@code sharedMediaLayout.setPinnedToTop}. */
    public void setPinnedToTop(boolean pinnedToTop) {
        this.pinnedToTop = pinnedToTop;
    }

    public boolean isPinnedToTop() {
        return pinnedToTop;
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        // The strip's glass samples the pages under it, so its source has to be recorded in the
        // same pass that draws them (upstream's {@code SharedMediaLayout.drawListForBlur} does the
        // same for its strip's background).
        recordGlass.run();
        super.dispatchDraw(canvas);
    }

    public int getCurrentTab() {
        return currentTab;
    }

    /** The strip, for tests and for the fragment's own insets handling. */
    public ScrollSlidingTextTabStrip getTabStrip() {
        return tabStrip;
    }

    public ViewPagerFixed getPager() {
        return pager;
    }

    /** The day/night switch: the strip's glass and its tabs re-read the theme's colours. */
    public void updateColors() {
        if (tabStrip == null) {
            return;
        }
        if (stripBackground != null) {
            stripBackground.updateColors();
        }
        tabStrip.updateColors();
    }
}
