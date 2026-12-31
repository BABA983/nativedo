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
import org.telegram.messenger.browser.Browser;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ActionBar.ThemeBind;
import org.telegram.ui.Cells.DialogCell;
import org.telegram.ui.Cells.LoadingCell;
import org.telegram.ui.Cells.TextSettingsCell;
import org.telegram.ui.Components.AlertsCreator;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.EmptyTextProgressView;
import org.telegram.ui.Components.FeedRefreshLayout;
import org.telegram.ui.Components.FlickerLoadingView;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import io.github.baba983.nativedo.app.NativeDo;
import io.github.baba983.nativedo.auth.LoginWebViewFragment;
import io.github.baba983.nativedo.core.di.AppContainer;
import io.github.baba983.nativedo.core.model.Bookmark;
import io.github.baba983.nativedo.core.session.AppSessionState;
import io.github.baba983.nativedo.feature.bookmarks.data.BookmarkChanges;
import io.github.baba983.nativedo.sessionui.SessionUi;
import io.github.baba983.nativedo.sessionui.SessionUiAction;
import io.github.baba983.nativedo.sessionui.SessionUiState;
import io.github.baba983.nativedo.topic.DiscourseAvatars;
import io.github.baba983.nativedo.topic.DiscourseRows;
import io.github.baba983.nativedo.topic.RowsAdapter;
import io.github.baba983.nativedo.topic.TopicFragment;
import io.github.baba983.nativedo.topic.TopicLoadFailure;

/**
 * The reader's own bookmarks, the way the site lists them.
 *
 * <p>A bookmark is a post, so its row is the row a topic list draws for a post's topic - the title,
 * the excerpt the site computed, when the reader bookmarked it - and a tap opens that topic at that
 * post's own floor. The site answers this list only for the reader themselves.</p>
 */
public final class BookmarkList implements BookmarkChanges.Listener {
    private final BaseFragment host;
    private final BooleanSupplier available;
    private final Theme.ResourcesProvider resourceProvider;
    private BookmarkChanges changes;
    private kotlinx.coroutines.Job observer;

    /** How close to the end the list comes before the next page is asked for. */
    private static final int LOAD_MORE_THRESHOLD = 3;
    /** The site's own page size. */
    private static final int PAGE_SIZE = 20;

    private final RecyclerListView listView;
    private final BookmarkAdapter adapter;
    private final FeedRefreshLayout refreshLayout;
    private int readEpoch;
    private boolean refreshing;
    private boolean failedRefresh;
    /** The chat list's shimmer, until the first page is answered. */
    private final FlickerLoadingView progressView;
    /** What stands in for the rows: why there are none, and the tap that acts on it. */
    private final EmptyTextProgressView emptyView;
    /** A failed read waits for an explicit tap, whether it was the first page or a later one. */
    private SessionUiState failure;
    private int failedPage;
    private int failedRemoved;
    private final List<Bookmark> bookmarks = new ArrayList<>();
    private int rowsGeneration;
    private final java.util.Map<Long, Bookmark> editedDuringRefresh = new java.util.HashMap<>();
    /** A stale page can still carry a deleted id. Bookmarking the same post again gets a new id. */
    private final java.util.Set<Long> deletedIds = new java.util.HashSet<>();
    /** One author per row, so the picture is fetched once and the row can be re-bound for it. */
    private final List<TLRPC.User> authors = new ArrayList<>();
    private final AppContainer container;
    private boolean loading;
    private int page;
    /** Rows dropped since the last page, which moved every later one up by as many. */
    private int removed;
    /** Set when a page came back with nothing at all: that is the end of the list. */
    private boolean reachedTheEnd;

    public BookmarkList(BaseFragment host, FrameLayout frame, RecyclerListView listView,
                        FeedRefreshLayout refreshLayout, BooleanSupplier available) {
        this.host = host;
        this.available = available;
        this.listView = listView;
        this.refreshLayout = refreshLayout;
        resourceProvider = host.getResourceProvider();
        container = NativeDo.container(host.getParentActivity());
        Context context = frame.getContext();
        listView.setLayoutManager(new LinearLayoutManager(context));
        adapter = new BookmarkAdapter();
        listView.setAdapter(adapter);
        DiscourseRows.enableRowActions(listView, true);
        listView.setVerticalScrollBarEnabled(false);
        listView.setOnItemClickListener((view, position) -> {
            if (view instanceof TextSettingsCell && position == bookmarks.size()) {
                onStateAction();
            } else if (view instanceof DialogCell && position >= 0 && position < bookmarks.size()
                    && current(rowsGeneration) && listView.getChildAdapterPosition(view) == position) {
                open(bookmarks.get(position));
            }
        });
        listView.setOnItemLongClickListener((view, position) -> {
            if (!(view instanceof DialogCell) || position < 0 || position >= bookmarks.size()) {
                return false;
            }
            Bookmark bookmark = bookmarks.get(position);
            if (!canEdit(bookmark, rowsGeneration) || listView.getChildAdapterPosition(view) != position) return true;
            listView.stopScroll();
            showBookmarkOptions(view, bookmark);
            return true;
        });
        listView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                // Inserting the loading row from inside RecyclerView's layout is unsafe.
                if (!loading && failure == null && !reachedTheEnd && !bookmarks.isEmpty()) {
                    recyclerView.post(BookmarkList.this::loadNextPageIfNeeded);
                }
            }
        });

        progressView = new FlickerLoadingView(context);
        progressView.setPaddingTop(listView.getPaddingTop());
        progressView.setViewType(FlickerLoadingView.DIALOG_CELL_TYPE);
        progressView.setVisibility(View.GONE);
        listView.setEmptyView(progressView);
        emptyView = new EmptyTextProgressView(context, null, resourceProvider);
        emptyView.setVisibility(View.GONE);
        // The view consumes touches in its own constructor; the tap that retries has to get through.
        emptyView.setOnTouchListener(null);
        emptyView.setOnClickListener(view -> onStateAction());

        frame.addView(progressView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        frame.addView(emptyView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        updateStateView();
    }

    public void start() {
        if (observer != null) return;
        observer = SessionUi.observe(container, state -> {
            String reader = sessionUsername();
            if (changes == null || rowsGeneration != sessionGeneration() || !changes.getReader().equals(reader)) {
                reset();
                rowsGeneration = sessionGeneration();
                if (reader != null && available.getAsBoolean()) {
                    changes = container.getBookmarkRepository().changesFor(reader, rowsGeneration);
                    changes.getListeners().add(this);
                    loadPage();
                } else {
                    failure = SessionUi.stateFor(state);
                }
                notifyRowsChanged();
            }
            return kotlin.Unit.INSTANCE;
        });
    }

    void refresh() {
        loadPage(true);
    }

    public void onPause() {
        adapter.stopAnimations();
    }

    public void stop() {
        SessionUi.cancel(observer);
        observer = null;
        reset();
        notifyRowsChanged();
    }

    private void reset() {
        readEpoch++;
        if (changes != null) changes.getListeners().remove(this);
        changes = null;
        adapter.stopAnimations();
        finishRead();
        bookmarks.clear();
        authors.clear();
        deletedIds.clear();
        editedDuringRefresh.clear();
        page = removed = 0;
        reachedTheEnd = false;
        failure = null;
    }

    private int sessionGeneration() {
        return container.getSessionCoordinator().currentRequestContext().getGeneration();
    }

    private boolean current(int generation) {
        return changes != null && !host.isFinished && available.getAsBoolean() && host.getParentActivity() != null
                && generation == sessionGeneration() && generation == rowsGeneration
                && changes.getReader().equals(sessionUsername());
    }

    private boolean canEdit(Bookmark bookmark, int generation) {
        int index = indexOf(bookmark.getId());
        return current(generation) && !host.isPaused() && index >= 0 && !changes.busy(bookmark.getId())
                && bookmark.getName().equals(bookmarks.get(index).getName())
                && bookmark.getReminderAt().equals(bookmarks.get(index).getReminderAt());
    }

    private void showBookmarkOptions(View cell, Bookmark bookmark) {
        int generation = rowsGeneration;
        String url = container.getBaseUrl() + "t/" + bookmark.getTopicId()
                + (bookmark.getPostNumber() > 0 ? "/" + bookmark.getPostNumber() : "");
        boolean reminds = !bookmark.getReminderAt().isEmpty();
        org.telegram.ui.Components.ItemOptions.makeOptions(host, cell)
                .setScrimViewBackground(listView.getClipBackground(cell))
                .add(org.telegram.messenger.R.drawable.msg_link, "复制链接", () -> {
                    if (AndroidUtilities.addToClipboard(url)) {
                        org.telegram.ui.Components.BulletinFactory.of(host).createCopyLinkBulletin().show();
                    }
                })
                .add(org.telegram.messenger.R.drawable.msg_edit, "编辑备注", () -> editNote(bookmark, generation))
                .add(org.telegram.messenger.R.drawable.msg_calendar2, reminds ? "修改提醒" : "设置提醒", () -> {
                    if (canEdit(bookmark, generation)) BookmarkReminders.choose(host,
                            seconds -> setReminder(bookmark, generation, seconds));
                })
                .addIf(reminds, org.telegram.messenger.R.drawable.msg_mute, "取消提醒", () ->
                        setReminder(bookmark, generation, 0))
                .add(org.telegram.messenger.R.drawable.msg_unfave, "取消书签", true, () -> {
                    if (!canEdit(bookmark, generation)) return;
                    BookmarkChanges writes = changes;
                    if (!writes.reserve(bookmark.getId())) return;
                    BulletinFactory.of(host).createUndoBulletin("即将取消书签",
                            () -> writes.release(bookmark.getId()), () -> {
                                if (!current(generation) || indexOf(bookmark.getId()) < 0) {
                                    writes.release(bookmark.getId());
                                    return;
                                }
                                removeBookmark(bookmark, generation);
                            }).show();
                })
                .setMinWidth(190)
                .show();
    }

    private void editNote(Bookmark bookmark, int generation) {
        if (!canEdit(bookmark, generation)) return;
        AlertsCreator.ThemedCursorEditText input = new AlertsCreator.ThemedCursorEditText(host.getParentActivity());
        input.setSingleLine(true);
        input.setTextSize(16);
        ThemeBind.textColor(input, Theme.key_dialogTextBlack, resourceProvider);
        ThemeBind.hintTextColor(input, Theme.key_groupcreate_hintText, resourceProvider);
        input.setCursorColorKey(Theme.key_windowBackgroundWhiteBlueText4, resourceProvider);
        input.setPadding(AndroidUtilities.dp(24), AndroidUtilities.dp(12), AndroidUtilities.dp(24), AndroidUtilities.dp(12));
        input.setHint("留空即可清除备注");
        input.setText(bookmark.getName());
        input.setSelection(input.length());
        AlertDialog dialog = new AlertDialog.Builder(host.getParentActivity(), resourceProvider)
                .setTitle("编辑书签备注")
                .setMessage(bookmark.getTitle())
                .setView(input)
                .setNegativeButton("取消", (d, which) -> d.dismiss())
                .setPositiveButton("保存", (editor, which) -> {
                    if (!editor.isShowing() || !input.isEnabled()) return;
                    if (!canEdit(bookmark, generation)) {
                        input.setError("书签状态已变化，请重新打开");
                        return;
                    }
                    String name = input.getText().toString().trim();
                    if (name.equals(bookmark.getName())) {
                        editor.dismiss();
                        return;
                    }
                    String at = bookmark.getReminderAt();
                    if (!at.isEmpty() && !futureReminder(at)) {
                        input.setError("提醒已过期或无效，请先修改或取消提醒");
                        return;
                    }
                    Browser.Progress progress = editor.makeButtonLoading(which, false, false);
                    progress.init();
                    input.setEnabled(false);
                    update(bookmark.withDetails(name, at), generation, error -> {
                        if (!editor.isShowing()) return;
                        progress.end();
                        if (error == null) editor.dismiss();
                        else {
                            input.setEnabled(true);
                            input.setError(TopicLoadFailure.textOf(error));
                        }
                    });
                }).create();
        dialog.setDismissDialogByButtons(false);
        dialog.setOnShowListener(d -> {
            input.requestFocus();
            AndroidUtilities.showKeyboard(input);
        });
        host.showDialog(dialog);
    }

    private static boolean futureReminder(String at) {
        try {
            return Instant.parse(at).isAfter(Instant.now());
        } catch (DateTimeParseException invalid) {
            return false;
        }
    }

    private void setReminder(Bookmark bookmark, int generation, long seconds) {
        if (!canEdit(bookmark, generation)) return;
        String at = seconds == 0 ? "" : Instant.ofEpochSecond(seconds).toString();
        update(bookmark.withDetails(bookmark.getName(), at), generation, error -> {
            if (host.isPaused()) return;
            if (error == null) BookmarkReminders.confirmed(host, seconds);
            else BulletinFactory.of(host).createErrorBulletin(TopicLoadFailure.textOf(error)).show();
        });
    }

    private void update(Bookmark edited, int generation, Consumer<Throwable> done) {
        long id = edited.getId();
        BookmarkChanges writes = changes;
        if (!writes.reserve(id)) return;
        String at = edited.getReminderAt();
        BookmarksLoader.INSTANCE.setReminder(container, id, edited.getName(), at.isEmpty() ? null : at, () -> {
            writes.committed(id, edited);
            if (current(generation)) done.accept(null);
            return kotlin.Unit.INSTANCE;
        }, error -> {
            writes.release(id);
            if (current(generation)) done.accept(error);
            return kotlin.Unit.INSTANCE;
        });
    }

    @Override
    public void changed(long id, Bookmark edited) {
        if (changes == null || rowsGeneration != sessionGeneration() || !changes.getReader().equals(sessionUsername())) return;
        int index = indexOf(id);
        if (edited != null) {
            if (loading) editedDuringRefresh.put(id, edited);
            if (index >= 0) {
                bookmarks.set(index, bookmarks.get(index).withDetails(edited.getName(), edited.getReminderAt()));
                adapter.rowsChanged(false);
            }
        } else {
            deletedIds.add(id);
            // A sibling can delete a row in this list's in-flight page, before it has an index.
            if (index >= 0 || loading) removed++;
            if (index >= 0) {
                bookmarks.remove(index);
                authors.remove(index);
                adapter.rowsChanged(!host.isPaused());
                updateStateView();
                if (bookmarks.isEmpty() && failure == null) loadPage();
            }
        }
    }

    private void removeBookmark(Bookmark bookmark, int generation) {
        BookmarkChanges writes = changes;
        BookmarksLoader.INSTANCE.remove(container, bookmark.getId(), () -> {
            writes.committed(bookmark.getId(), null);
            return kotlin.Unit.INSTANCE;
        }, error -> {
            writes.release(bookmark.getId());
            FileLog.e("remove bookmark failed", error);
            if (current(generation) && !host.isPaused()) {
                org.telegram.ui.Components.BulletinFactory.of(host).createErrorBulletin("取消书签失败，请重试").show();
            }
            return kotlin.Unit.INSTANCE;
        });
    }

    /** A bookmark opens the topic it is in, at the floor the post is on. */
    private void open(Bookmark bookmark) {
        if (bookmark.getPostNumber() <= 0) {
            host.presentFragment(TopicFragment.forTopic(bookmark.getTopicId(), bookmark.getTitle()));
            return;
        }
        host.presentFragment(TopicFragment.forFloor(
                bookmark.getTopicId(), bookmark.getTitle(), bookmark.getPostNumber()));
    }

    private void loadPage() {
        loadPage(failure != null && failedRefresh);
    }

    private void loadPage(boolean replace) {
        if (changes == null || host.isFinished || !available.getAsBoolean() || (!replace && (loading || reachedTheEnd))) {
            return;
        }
        final int generation = sessionGeneration();
        if (rowsGeneration != generation || !changes.getReader().equals(sessionUsername())) {
            stop();
            start();
            return;
        }
        final int epoch = ++readEpoch;
        editedDuringRefresh.clear();
        // A removal while the retry row is visible belongs to the *following* read.
        final int counted = replace || failure == null ? removed : failedRemoved;
        final int asked = replace ? 0 : failure != null ? failedPage
                : Math.max(0, page - (counted + PAGE_SIZE - 1) / PAGE_SIZE);
        refreshing = replace;
        failedRefresh = replace;
        String username = changes.getReader();
        loading = true;
        if (replace && failure != null && refreshLayout != null) refreshLayout.setRefreshing(true);
        failure = null;
        if (!bookmarks.isEmpty()) notifyRowsChanged();
        BookmarksLoader.INSTANCE.page(container, username, asked, loaded -> {
            if (host.isFinished || epoch != readEpoch) return kotlin.Unit.INSTANCE;
            finishRead();
            if (generation != sessionGeneration() || !username.equals(sessionUsername())) {
                loadPage(true);
                return kotlin.Unit.INSTANCE;
            }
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
                    Bookmark edited = editedDuringRefresh.get(bookmark.getId());
                    if (edited != null) bookmark = bookmark.withDetails(edited.getName(), edited.getReminderAt());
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
            if (host.isFinished || epoch != readEpoch) return kotlin.Unit.INSTANCE;
            finishRead();
            if (generation != sessionGeneration() || !username.equals(sessionUsername())) {
                loadPage(true);
                return kotlin.Unit.INSTANCE;
            }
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
        if (refreshing && refreshLayout != null) refreshLayout.setRefreshing(false);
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
        emptyView.setClickable(failure != null && SessionUi.hasAction(failure));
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
        if (failure == null || !SessionUi.hasAction(failure)) {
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
        host.presentFragment(holder[0]);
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
        AppSessionState state = container.getSessionCoordinator().getSessionState().getValue();
        if (!(state instanceof AppSessionState.Authenticated authenticated)) return null;
        String username = authenticated.getSnapshot().getUsername();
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
            DialogCell cell = new DialogCell(null, parent.getContext(), false, false, host.getCurrentAccount(), resourceProvider);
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
