package io.github.baba983.nativedo.bookmarks;

import android.content.Context;
import android.view.View;
import android.widget.FrameLayout;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.FeedRefreshLayout;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;

public class BookmarksFragment extends BaseFragment {
    private BookmarkList bookmarks;

    @Override
    protected View createView(Context context) {
        actionBar.setTitle("书签");
        actionBar.setBackButtonImage(org.telegram.messenger.R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(true);
        actionBar.setActionBarMenuOnItemClick(new org.telegram.ui.ActionBar.ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                }
            }
        });

        RecyclerListView listView = new RecyclerListView(context);
        listView.setPadding(0, AndroidUtilities.dp(4), 0, AndroidUtilities.dp(4));
        FrameLayout frame = new FrameLayout(context);
        frame.setBackgroundColor(getThemedColor(Theme.key_windowBackgroundWhite));
        FeedRefreshLayout refreshLayout = new FeedRefreshLayout(context, listView, resourceProvider, () -> bookmarks.refresh());
        frame.addView(refreshLayout, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        fragmentView = frame;
        bookmarks = new BookmarkList(this, frame, listView, refreshLayout, () -> !finishing);
        bookmarks.start();
        return fragmentView;
    }

    @Override
    public void onPause() {
        if (bookmarks != null) bookmarks.onPause();
        super.onPause();
    }

    @Override
    public void clearViews() {
        if (bookmarks != null) bookmarks.stop();
        super.clearViews();
    }

    @Override
    public void onFragmentDestroy() {
        if (bookmarks != null) bookmarks.stop();
        super.onFragmentDestroy();
    }
}
