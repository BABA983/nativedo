package io.github.baba983.nativedo.bookmarks;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.ImageLocation;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.DialogCell;
import org.telegram.ui.Cells.LoadingCell;
import org.telegram.ui.Cells.TextSettingsCell;
import org.telegram.ui.Components.EmptyTextProgressView;
import org.telegram.ui.Components.FeedRefreshLayout;
import org.telegram.ui.Components.FlickerLoadingView;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;

import java.util.ArrayList;
import java.util.List;

import io.github.baba983.nativedo.app.NativeDo;
import io.github.baba983.nativedo.auth.LoginWebViewFragment;
import io.github.baba983.nativedo.core.di.AppContainer;
import io.github.baba983.nativedo.core.model.Bookmark;
import io.github.baba983.nativedo.sessionui.SessionUi;
import io.github.baba983.nativedo.sessionui.SessionUiAction;
import io.github.baba983.nativedo.sessionui.SessionUiState;
import io.github.baba983.nativedo.topic.DiscourseAvatars;
import io.github.baba983.nativedo.topic.DiscourseRows;
import io.github.baba983.nativedo.topic.RowsAdapter;
import io.github.baba983.nativedo.topic.TopicFragment;

/**
 * The reader's own bookmarks, the way the site lists them.
 *
 * <p>A bookmark is a post, so its row is the row a topic list draws for a post's topic - the title,
 * the excerpt the site computed, when the reader bookmarked it - and a tap opens that topic at that
 * post's own floor. The site answers this list only for the reader themselves.</p>
 */
public class BookmarksFragment extends BaseFragment {

    /** How close to the end the list comes before the next page is asked for. */
    private static final int LOAD_MORE_THRESHOLD = 3;
    /** The site's own page size. */
    private static final int PAGE_SIZE = 20;

    private RecyclerListView listView;
    private BookmarkAdapter adapter;
    private FeedRefreshLayout refreshLayout;
    private int readEpoch;
    private boolean refreshing;
    private boolean failedRefresh;
    /** The chat list's shimmer, until the first page is answered. */
    private FlickerLoadingView progressView;
    /** What stands in for the rows: why there are none, and the tap that acts on it. */
    private EmptyTextProgressView emptyView;
    /** A failed read waits for an explicit tap, whether it was the first page or a later one. */
    private SessionUiState failure;
    private int failedPage;
    private int failedRemoved;
    private final List<Bookmark> bookmarks = new ArrayList<>();
    private final java.util.Set<Long> pendingRemoval = new java.util.HashSet<>();
    /** A stale page can still carry a deleted id. Bookmarking the same post again gets a new id. */
    private final java.util.Set<Long> deletedIds = new java.util.HashSet<>();
    /** One author per row, so the picture is fetched once and the row can be re-bound for it. */
    private final List<TLRPC.User> authors = new ArrayList<>();
    private AppContainer container;
    private boolean loading;
    private int page;
    /** Rows dropped since the last page, which moved every later one up by as many. */
    private int removed;
    /** Set when a page came back with nothing at all: that is the end of the list. */
    private boolean reachedTheEnd;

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

        listView = new RecyclerListView(context);
        listView.setLayoutManager(new LinearLayoutManager(context));
        adapter = new BookmarkAdapter();
        listView.setAdapter(adapter);
        DiscourseRows.enableRowActions(listView, true);
        listView.setVerticalScrollBarEnabled(false);
        listView.setPadding(0, AndroidUtilities.dp(4), 0, AndroidUtilities.dp(4));
        listView.setOnItemClickListener((view, position) -> {
            if (view instanceof TextSettingsCell && position == bookmarks.size()) {
                onStateAction();
            } else if (view instanceof DialogCell && position >= 0 && position < bookmarks.size()) {
                open(bookmarks.get(position));
            }
        });
        listView.setOnItemLongClickListener((view, position) -> {
            if (!(view instanceof DialogCell) || position < 0 || position >= bookmarks.size()) {
                return false;
            }
            showBookmarkOptions(view, bookmarks.get(position));
            return true;
        });
        listView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                // Inserting the loading row from inside RecyclerView's layout is unsafe.
                if (!loading && failure == null && !reachedTheEnd && !bookmarks.isEmpty()) {
                    recyclerView.post(BookmarksFragment.this::loadNextPageIfNeeded);
                }
            }
        });

        progressView = new FlickerLoadingView(context);
        progressView.setViewType(FlickerLoadingView.DIALOG_CELL_TYPE);
        progressView.setVisibility(View.GONE);
        listView.setEmptyView(progressView);
        emptyView = new EmptyTextProgressView(context, null, resourceProvider);
        emptyView.setVisibility(View.GONE);
        // The view consumes touches in its own constructor; the tap that retries has to get through.
        emptyView.setOnTouchListener(null);
        emptyView.setOnClickListener(view -> onStateAction());

        FrameLayout frame = new FrameLayout(context);
        frame.setBackgroundColor(getThemedColor(Theme.key_windowBackgroundWhite));
        refreshLayout = new FeedRefreshLayout(context, listView, resourceProvider, () -> loadPage(true));
        frame.addView(refreshLayout, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        frame.addView(progressView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        frame.addView(emptyView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        fragmentView = frame;
        container = NativeDo.container(getParentActivity());
        adapter.notifyDataSetChanged();
        if (failure == null && bookmarks.isEmpty()) loadPage();
        updateStateView();
        return fragmentView;
    }

    @Override
    public void onPause() {
        if (adapter != null) adapter.stopAnimations();
        super.onPause();
    }

    @Override
    public void onFragmentDestroy() {
        readEpoch++;
        if (adapter != null) adapter.stopAnimations();
        if (refreshLayout != null) refreshLayout.setRefreshing(false);
        super.onFragmentDestroy();
    }

    /** Upstream's ItemOptions over the pressed row: copy the post's address or drop the bookmark. */
    private void showBookmarkOptions(View cell, Bookmark bookmark) {
        if (getParentActivity() == null || container == null) {
            return;
        }
        String url = container.getBaseUrl() + "t/" + bookmark.getTopicId()
                + (bookmark.getPostNumber() > 0 ? "/" + bookmark.getPostNumber() : "");
        boolean reminds = !bookmark.getReminderAt().isEmpty();
        java.util.function.Consumer<String> onReminder = at -> {
            int index = indexOf(bookmark.getId());
            if (index >= 0) {
                bookmarks.set(index, bookmarks.get(index).withReminder(at));
                adapter.rowsChanged(false);
            }
        };
        org.telegram.ui.Components.ItemOptions.makeOptions(this, cell)
                .setScrimViewBackground(listView.getClipBackground(cell))
                .add(org.telegram.messenger.R.drawable.msg_link, "复制链接", () -> {
                    if (AndroidUtilities.addToClipboard(url)) {
                        org.telegram.ui.Components.BulletinFactory.of(this).createCopyLinkBulletin().show();
                    }
                })
                .add(org.telegram.messenger.R.drawable.msg_calendar2, reminds ? "修改提醒" : "设置提醒", () ->
                        BookmarkReminders.ask(this, container, bookmark.getId(), bookmark.getName(), onReminder))
                .addIf(reminds, org.telegram.messenger.R.drawable.msg_mute, "取消提醒", () ->
                        BookmarkReminders.clear(this, container, bookmark.getId(), bookmark.getName(), onReminder))
                .add(org.telegram.messenger.R.drawable.msg_unfave, "取消书签", true, () -> {
                    if (!pendingRemoval.add(bookmark.getId())) return;
                    int generation = container.getSessionCoordinator().currentRequestContext().getGeneration();
                    org.telegram.ui.Components.BulletinFactory.of(this).createUndoBulletin("即将取消书签",
                            () -> pendingRemoval.remove(bookmark.getId()), () -> {
                                if (isFinished || indexOf(bookmark.getId()) < 0 || generation !=
                                        container.getSessionCoordinator().currentRequestContext().getGeneration()) {
                                    pendingRemoval.remove(bookmark.getId());
                                    return;
                                }
                                removeBookmark(bookmark);
                            }).show();
                })
                .setMinWidth(190)
                .show();
    }

    /** The row leaves only once the site has dropped the bookmark; a refusal keeps it and says so. */
    private void removeBookmark(Bookmark bookmark) {
        BookmarksLoader.INSTANCE.remove(container, bookmark.getId(), () -> {
            pendingRemoval.remove(bookmark.getId());
            if (isFinished) return kotlin.Unit.INSTANCE;
            deletedIds.add(bookmark.getId());
            int index = indexOf(bookmark.getId());
            if (index >= 0) {
                bookmarks.remove(index);
                authors.remove(index);
                removed++;
                adapter.rowsChanged(!isPaused());
                updateStateView();
                if (bookmarks.isEmpty() && failure == null) loadPage();
            }
            return kotlin.Unit.INSTANCE;
        }, error -> {
            pendingRemoval.remove(bookmark.getId());
            FileLog.e("remove bookmark failed", error);
            if (getParentActivity() != null) {
                org.telegram.ui.Components.BulletinFactory.of(this).createErrorBulletin("取消书签失败，请重试").show();
            }
            return kotlin.Unit.INSTANCE;
        });
    }

    /** A bookmark opens the topic it is in, at the floor the post is on. */
    private void open(Bookmark bookmark) {
        if (bookmark.getPostNumber() <= 0) {
            presentFragment(TopicFragment.forTopic(bookmark.getTopicId(), bookmark.getTitle()));
            return;
        }
        presentFragment(TopicFragment.forFloor(
                bookmark.getTopicId(), bookmark.getTitle(), bookmark.getPostNumber()));
    }

    private void loadPage() {
        loadPage(failure != null && failedRefresh);
    }

    private void loadPage(boolean replace) {
        if (container == null || isFinished || (!replace && (loading || reachedTheEnd))) {
            return;
        }
        final int epoch = ++readEpoch;
        // A removal while the retry row is visible belongs to the *following* read.
        final int counted = replace || failure == null ? removed : failedRemoved;
        final int asked = replace ? 0 : failure != null ? failedPage
                : Math.max(0, page - (counted + PAGE_SIZE - 1) / PAGE_SIZE);
        refreshing = replace;
        failedRefresh = replace;
        String username = sessionUsername();
        if (username == null) {
            finishRead();
            failedPage = asked;
            failedRemoved = counted;
            failure = SessionUiState.SignIn;
            notifyRowsChanged();
            return;
        }
        loading = true;
        if (replace && failure != null) refreshLayout.setRefreshing(true);
        failure = null;
        if (!bookmarks.isEmpty()) notifyRowsChanged();
        BookmarksLoader.INSTANCE.page(container, username, asked, loaded -> {
            if (isFinished || epoch != readEpoch) return kotlin.Unit.INSTANCE;
            finishRead();
            if (replace) {
                bookmarks.clear();
                authors.clear();
            }
            page = asked + 1;
            removed -= counted;
            reachedTheEnd = loaded.isEmpty();
            int before = bookmarks.size();
            for (Bookmark bookmark : loaded) {
                if (!deletedIds.contains(bookmark.getId()) && indexOf(bookmark.getId()) < 0) {
                    bookmarks.add(bookmark);
                    authors.add(author(bookmark));
                }
            }
            if (bookmarks.size() == before && !reachedTheEnd) {
                if (replace) notifyRowsChanged();
                loadPage();
                return kotlin.Unit.INSTANCE;
            }
            notifyRowsChanged();
            // After a removal, the replacement bookmark may occupy exactly the loading row.
            // RecyclerView then reports no change in visible positions and sends no scroll.
            if ((replace || before > 0) && !reachedTheEnd) listView.post(this::loadNextPageIfNeeded);
            fetchAvatars();
            return kotlin.Unit.INSTANCE;
        }, error -> {
            if (isFinished || epoch != readEpoch) return kotlin.Unit.INSTANCE;
            finishRead();
            FileLog.e("bookmarks failed", error);
            failedPage = asked;
            failedRemoved = counted;
            failure = SessionUi.stateForLoadFailure(error);
            notifyRowsChanged();
            return kotlin.Unit.INSTANCE;
        });
    }

    private void finishRead() {
        loading = false;
        if (refreshing) refreshLayout.setRefreshing(false);
        refreshing = false;
    }

    private int indexOf(long id) {
        for (int index = 0; index < bookmarks.size(); index++) {
            if (bookmarks.get(index).getId() == id) {
                return index;
            }
        }
        return -1;
    }

    /** The rows, their shimmer, or the words for why there are none. */
    private void updateStateView() {
        String text = null;
        if (bookmarks.isEmpty() && failure != null) {
            text = SessionUi.text(emptyView.getContext(), failure).toString();
        } else if (bookmarks.isEmpty() && reachedTheEnd) {
            text = "还没有书签\n在帖子菜单里点“添加书签”来收藏";
        }
        emptyView.setVisibility(text == null ? View.GONE : View.VISIBLE);
        if (text != null) {
            listView.setEmptyView(null);
            progressView.setVisibility(View.GONE);
            emptyView.setText(text);
            emptyView.showTextView();
        } else {
            listView.setEmptyView(progressView);
        }
    }

    private void onStateAction() {
        if (failure == null) {
            return;
        }
        SessionUiAction action = SessionUi.action(failure);
        if (action == SessionUiAction.Retry) {
            loadPage();
            updateStateView();
            return;
        }
        LoginWebViewFragment[] holder = new LoginWebViewFragment[1];
        holder[0] = new LoginWebViewFragment(() -> {
            holder[0].finishFragment();
            loadPage();
            updateStateView();
        }, action == SessionUiAction.OpenVerification);
        presentFragment(holder[0]);
    }

    private void loadNextPageIfNeeded() {
        if (listView == null || listView.getAdapter() == null
                || bookmarks.isEmpty() || reachedTheEnd || loading || failure != null) {
            return;
        }
        LinearLayoutManager manager = (LinearLayoutManager) listView.getLayoutManager();
        if (manager == null
                || manager.findLastVisibleItemPosition()
                < bookmarks.size() - 1 - LOAD_MORE_THRESHOLD) {
            return;
        }
        loadPage();
    }

    /** Whose bookmarks these are: the site answers the list only for the reader themselves. */
    private String sessionUsername() {
        if (container == null || container.getSessionStore().snapshot() == null) {
            return null;
        }
        String username = container.getSessionStore().snapshot().getUsername();
        return username == null || username.isEmpty() ? null : username;
    }

    private TLRPC.User author(Bookmark bookmark) {
        return DiscourseAvatars.INSTANCE.user(
                bookmark.getAuthorUsername(),
                bookmark.getAuthorDisplayName(),
                bookmark.getAuthorAvatarTemplate(),
                container.getBaseUrl());
    }

    private void fetchAvatars() {
        for (int index = 0; index < authors.size(); index++) {
            final TLRPC.User author = authors.get(index);
            String url = DiscourseAvatars.INSTANCE.url(
                    bookmarks.get(index).getAuthorAvatarTemplate(),
                    container.getBaseUrl(),
                    DiscourseAvatars.DEFAULT_SIZE);
            if (url == null || DiscourseAvatars.INSTANCE.isCached(author)) {
                continue;
            }
            io.github.baba983.nativedo.topic.DiscourseLoader.INSTANCE.cacheAvatar(
                    container, url, author, () -> {
                        // Rows above it may have gone while the picture was on its way.
                        int row = authors.indexOf(author);
                        if (row >= 0) {
                            adapter.redrawRow(bookmarks.get(row).getId());
                        }
                        return kotlin.Unit.INSTANCE;
                    });
        }
    }

    private void notifyRowsChanged() {
        if (listView != null && listView.getAdapter() != null) {
            listView.getAdapter().notifyDataSetChanged();
        }
        updateStateView();
    }

    private class BookmarkAdapter extends RowsAdapter {
        private static final int ROW = 0, LOADING = 1, RETRY = 2;

        @Override
        public long getItemId(int position) {
            return position < bookmarks.size() ? bookmarks.get(position).getId() : -getItemViewType(position);
        }

        @Override
        protected Object content(int position) {
            return position < bookmarks.size() ? bookmarks.get(position) : loading ? LOADING : failure;
        }

        @Override
        public int getItemViewType(int position) {
            return position < bookmarks.size() ? ROW : loading ? LOADING : RETRY;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            if (viewType == LOADING) {
                LoadingCell cell = new LoadingCell(parent.getContext());
                cell.setContentDescription("正在加载更多书签");
                return new RecyclerListView.Holder(cell);
            }
            if (viewType == RETRY) {
                return new RecyclerListView.Holder(new TextSettingsCell(parent.getContext(), resourceProvider));
            }
            DialogCell cell = new DialogCell(null, parent.getContext(), false, false, currentAccount, resourceProvider);
            cell.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, AndroidUtilities.dp(72)));
            return new RecyclerListView.Holder(cell);
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            if (holder.itemView instanceof LoadingCell) return;
            if (holder.itemView instanceof TextSettingsCell) {
                ((TextSettingsCell) holder.itemView).setText(
                        SessionUi.text(holder.itemView.getContext(), failure).toString().replace('\n', '，'), false);
                return;
            }
            DialogCell cell = (DialogCell) holder.itemView;
            Bookmark bookmark = bookmarks.get(position);
            DiscourseRows.bindDialog(cell, DiscourseRows.bookmarkRow(bookmark));
            // `setDialog` clears the row's avatar receiver, so the author's photo goes in after it.
            ImageLocation avatar = position < authors.size()
                    ? DiscourseAvatars.INSTANCE.imageLocation(authors.get(position))
                    : null;
            if (avatar != null) {
                cell.avatarImage.setImage(
                        avatar, "50_50", cell.avatarImage.getDrawable(), null,
                        authors.get(position), 0);
            }
        }

        @Override
        public int getItemCount() {
            return bookmarks.size() + (!bookmarks.isEmpty() && !refreshing && (loading || failure != null) ? 1 : 0);
        }

        @Override
        public boolean isEnabled(RecyclerView.ViewHolder holder) {
            return !(holder.itemView instanceof LoadingCell);
        }
    }
}
