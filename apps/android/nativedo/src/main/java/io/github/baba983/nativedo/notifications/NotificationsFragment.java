package io.github.baba983.nativedo.notifications;

import android.content.Context;
import android.os.Bundle;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.core.view.ViewCompat;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.ImageLocation;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenu;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ActionBar.ActionBarMenuSubItem;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.DialogCell;
import org.telegram.ui.Cells.TextInfoPrivacyCell;
import org.telegram.ui.Components.CircularProgressDrawable;
import org.telegram.ui.Components.CrossfadeDrawable;
import org.telegram.ui.Components.FeedRefreshLayout;
import org.telegram.ui.Components.FlickerLoadingView;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.NumberTextView;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.DialogsActivity;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.baba983.nativedo.app.NativeDo;
import io.github.baba983.nativedo.app.NativeDoMainTabsActivity;
import io.github.baba983.nativedo.auth.LoginWebViewFragment;
import io.github.baba983.nativedo.core.di.AppContainer;
import io.github.baba983.nativedo.core.model.NotificationCursor;
import io.github.baba983.nativedo.core.model.NotificationItem;
import io.github.baba983.nativedo.core.model.NotificationPage;
import io.github.baba983.nativedo.core.session.AppSessionState;
import io.github.baba983.nativedo.topic.RowsAdapter;
import io.github.baba983.nativedo.feature.notifications.data.NotificationRepository;
import io.github.baba983.nativedo.messagecenter.MessageCenterChild;
import io.github.baba983.nativedo.messagecenter.PageTail;
import io.github.baba983.nativedo.sessionui.SessionUi;
import io.github.baba983.nativedo.sessionui.SessionUiAction;
import io.github.baba983.nativedo.sessionui.SessionUiState;
import io.github.baba983.nativedo.topic.DiscourseAvatars;
import io.github.baba983.nativedo.topic.DiscourseLoader;
import io.github.baba983.nativedo.topic.DiscourseRows;
import io.github.baba983.nativedo.topic.TopicFragment;

/**
 * The reader's own notifications, {@code /notifications.json}, drawn by upstream's list row.
 *
 * <p>Nothing upstream can be reused as a screen: Telegram's notification screens are an account's
 * own (its chats, its message deliveries, its muted dialogs), and this client has none of that
 * behind it. What <em>can</em> be reused is the row, and a notification is what a
 * {@link DialogCell} already draws - a title, a line under it and a date - so the site's fields go
 * in there and a tap opens the topic at the floor the notification is about.</p>
 *
 * <p>When the message center hosts this page it passes {@code messageCenter=true}: the center owns
 * the single title bar. This page shows its action mode at the bottom only during selection. Its
 * mark-all-read action is reached through {@link #showMessageCenterOptions(View)} from the center's
 * menu instead. The center's capsule strip is drawn over the page, so the page also takes the
 * strip's height as its list's top padding ({@link #setMessageCenterTopInset(int)}): the first row
 * starts below the capsule and the rows after it scroll behind it. The list, the reads and the
 * session handling are the same either way.</p>
 */
public class NotificationsFragment extends BaseFragment
        implements NativeDoMainTabsActivity.TabPage, MessageCenterChild {

    private static final int TYPE_NOTIFICATION = 0;
    private static final int TYPE_NOTE = 1;
    /** The row a session state draws in place of the list: the state and the tap that acts on it. */
    private static final int TYPE_STATE = 2;
    /** Names the kind the list is narrowed to, over its rows, with the way back to all of them. */
    private static final int TYPE_KIND = 3;

    /** The kinds the web's own menu narrows to, and the site's type names behind each. */
    private static final String[] KIND_LABELS = {"全部", "回复和提及", "赞", "私信", "关注的话题"};
    private static final String[] KIND_TYPES = {
            null,
            "replied,posted,quoted,mentioned,group_mentioned",
            "liked,liked_consolidated,reaction",
            "private_message,invited_to_private_message,group_message_summary",
            "watching_first_post,watching_category_or_tag",
    };
    private static final int[] KIND_ICONS = {
            org.telegram.messenger.R.drawable.msg_notifications,
            org.telegram.messenger.R.drawable.menu_reply,
            org.telegram.messenger.R.drawable.msg_reactions,
            org.telegram.messenger.R.drawable.msg_message,
            org.telegram.messenger.R.drawable.msg_discussion,
    };

    /** The action bar's own "mark everything read" item. */
    private static final int MENU_ITEM_MARK_ALL_READ = 1;
    private static final int MENU_ITEM_KIND = 2;

    /** How close to the end the list comes before the next page is asked for. */
    private static final int LOAD_MORE_THRESHOLD = 3;

    private RecyclerListView listView;
    private NotificationAdapter adapter;
    /** Upstream's own pull-to-refresh around the list, as the topic list has it. */
    private FeedRefreshLayout refreshLayout;
    private boolean entered;
    /** Whether the reader pulled for the read in hand, so its drop has to be put away. */
    private boolean pulling;
    /** A refresh was asked while a read was out, which may have been answered before what it is for. */
    private boolean refreshAgain;
    /**
     * DialogsActivity's own shimmer (4059-4064): the row the chat list draws, while it has no
     * row. A notification is a {@link DialogCell}, so that is the matching skeleton; it stands
     * until the first page of notifications has been answered, and a failed answer ends it too.
     */
    private FlickerLoadingView progressView;
    /**
     * The whole-page state (session state or a failed first read), upstream's own
     * EmptyTextProgressView as the topic list draws its failures in. It stands in for the list
     * while a state is showing; the list's own rows state is only the empty inbox.
     */
    private org.telegram.ui.Components.EmptyTextProgressView emptyView;
    private final List<NotificationItem> items = new ArrayList<>();
    /**
     * One actor per row, so the avatar a row draws is fetched once and the row it belongs to can be
     * re-bound when the picture lands.
     */
    private final List<TLRPC.User> actors = new ArrayList<>();
    private AppContainer container;
    private boolean loading;
    private PageTail tail = PageTail.NONE;
    /** Which of the kinds the list is narrowed to; 0 is all of them. */
    private int kind;
    /** Whether the reader has no notifications at all, which is its own row. */
    private boolean empty;
    /**
     * The boundary the next page is asked strictly after, as the site issued it in the previous
     * page's `load_more_notifications`; both null until a page has been read. The site rejects
     * offset pagination, so this cursor is the only paging state there is.
     */
    private String nextBeforeCreatedAt;
    private long nextBeforeId;
    /** Whether a page with a cursor came back non-empty; a missing cursor or an empty page ends it. */
    private boolean hasMore = true;

    /**
     * The explicit session state the list shows in place of rows, or {@code null} while it shows
     * content. Its value survives neither an identity change nor a view recreation: both drop it and
     * read again.
     */
    private SessionUiState stateUi;
    /** The session value the screen last acted on, so a change can be told from a repeat. */
    private AppSessionState lastSessionState;
    /**
     * Bumped whenever the account changes or the views go away. A read captures it before it
     * starts and drops its own answer if it no longer matches, so a late page from the previous
     * account cannot repopulate the list.
     */
    private int loadEpoch;
    /**
     * The rows whose mark-read write is out, so opening one twice tells the site once while another
     * row's write still goes.
     */
    private final Set<Long> readsInFlight = new HashSet<>();
    private final Set<Long> selected = new LinkedHashSet<>();
    private WriteGuard selectionGuard;
    private WriteGuard batch;
    private NumberTextView selectedCount;
    private ActionBarMenuItem readSelected;
    /** The inbox write outlives a change of filter, but never belongs to a different account. */
    private WriteGuard allReadInFlight;
    private ActionBarMenuItem markAllReadItem;
    private CrossfadeDrawable allReadIcon;
    private CircularProgressDrawable allReadProgress;
    private ActionBarMenuSubItem allReadOption;
    /** The session-state observer; cancelled with the views and started again with the next ones. */
    private kotlinx.coroutines.Job sessionObserver;

    /** Whether the screen is a page of the tab host, which adds the strip's height to the insets. */
    private boolean hasMainTabs;
    /** Whether the message center hosts this page and owns the title bar. */
    private boolean messageCenter;
    /**
     * The center's strip height in pixels: the room this page keeps above its first row, so the
     * list begins below the capsule and its later rows scroll under it. Zero when the page is not
     * a center page, which is the same padding as before.
     */
    private int messageCenterTopInset;
    private int additionNavigationBarHeight;
    private int navigationBarHeight;

    /**
     * The day/night switch recolours the rows and the bar in place: this page is a page of the
     * tab host, whose views are not rebuilt by the switch (the home's strip and this list keep
     * their views; see NativeDoActivity's theme handler).
     */
    private final org.telegram.messenger.NotificationCenter.NotificationCenterDelegate themeObserver =
            (id, account, args) -> AndroidUtilities.runOnUIThread(() -> {
                adapter.notifyDataSetChanged();
                if (progressView != null) {
                    // The shimmer reads the theme colours at draw time; a redraw is its recolour.
                    progressView.invalidate();
                }
                if (actionBar != null) {
                    actionBar.updateColors();
                    if (allReadProgress != null) allReadProgress.setColor(getThemedColor(Theme.key_actionBarDefaultIcon));
                    if (selectedCount != null) selectedCount.setTextColor(getThemedColor(Theme.key_actionBarActionModeDefaultIcon));
                    actionBar.invalidate();
                }
                if (fragmentView != null) {
                    fragmentView.setBackgroundColor(getThemedColor(Theme.key_windowBackgroundWhite));
                    fragmentView.invalidate();
                }
            });

    /** The tab host builds its pages with the bundle that says a strip is under them. */
    public NotificationsFragment(Bundle args) {
        super(args);
    }

    public NotificationsFragment() {
        super();
    }

    @Override
    protected View createView(Context context) {
        hasMainTabs = arguments != null && arguments.getBoolean("hasMainTabs", false);
        messageCenter = arguments != null && arguments.getBoolean("messageCenter", false);
        additionNavigationBarHeight = hasMainTabs ? AndroidUtilities.dp(DialogsActivity.MAIN_TABS_HEIGHT_WITH_MARGINS) : 0;

        if (!messageCenter) {
            actionBar.setTitle("通知");
            // The page carries its own bar: inside the tab host the bar belongs to the page's screen,
            // and the strip (a sibling of the pager) draws over the pages, never under them.
            actionBar.setAddToContainer(false);
            // Mark the whole inbox read: the site's own mark-read route with no id, and the only
            // place the reader clears everything at once.
            allReadProgress = new CircularProgressDrawable(getThemedColor(Theme.key_actionBarDefaultIcon));
            allReadIcon = new CrossfadeDrawable(
                    context.getDrawable(org.telegram.messenger.R.drawable.msg_markread).mutate(), allReadProgress);
            markAllReadItem = actionBar.createMenu().addItemWithWidth(
                    MENU_ITEM_MARK_ALL_READ, allReadIcon, AndroidUtilities.dp(48), "全部已读");
            markAllReadItem.setOnClickListener(v -> markAllRead());
            org.telegram.ui.ActionBar.ActionBarMenuItem kindItem = actionBar.createMenu().addItem(
                    MENU_ITEM_KIND, org.telegram.messenger.R.drawable.ic_ab_other);
            kindItem.setContentDescription("更多");
            kindItem.setOnClickListener(v -> showMessageCenterOptions(kindItem));
        } else {
            // The center owns the header. The page's bar only appears for selection, above the tabs.
            actionBar.setAddToContainer(false);
            actionBar.setOccupyStatusBar(false);
            actionBar.setVisibility(View.GONE);
        }

        listView = new RecyclerListView(context) {
            final ReadSwipe swipe = new ReadSwipe(this);

            @Override public boolean dispatchTouchEvent(MotionEvent event) {
                swipe.beforeDispatch(event);
                boolean handled = super.dispatchTouchEvent(event);
                // Reserve the edge for a row, but let FeedRefreshLayout take vertical pulls.
                if (swipe.row != null && refreshLayout.getParent() != null) {
                    refreshLayout.getParent().requestDisallowInterceptTouchEvent(true);
                }
                return handled;
            }
        };
        listView.setLayoutManager(new LinearLayoutManager(context));
        adapter = new NotificationAdapter();
        listView.setAdapter(adapter);
        DiscourseRows.enableRowActions(listView, true);
        refreshLayout = new FeedRefreshLayout(context, listView, resourceProvider, () -> {
            pulling = true;
            refresh();
        });
        // The rows are DialogCells, so the chat list's own shimmer is the matching one
        // (DialogsActivity:4059-4064, 4695): it is the list's empty view, and only until the
        // first answer lands.
        progressView = new FlickerLoadingView(context);
        progressView.setViewType(FlickerLoadingView.DIALOG_CELL_TYPE);
        progressView.setVisibility(View.GONE);
        listView.setEmptyView(progressView);
        listView.setAnimateEmptyView(true, RecyclerListView.EMPTY_VIEW_ANIMATION_TYPE_ALPHA);
        emptyView = new org.telegram.ui.Components.EmptyTextProgressView(context, null, resourceProvider);
        emptyView.setVisibility(View.GONE);
        // The view consumes touches in its own constructor; the tap that retries has to get through.
        emptyView.setOnTouchListener(null);
        emptyView.setOnClickListener(view -> onStateAction());
        listView.setVerticalScrollBarEnabled(false);
        // The list reaches the bottom of the window and its rows scroll behind the glass strip;
        // the last row stays reachable above it through the padding below.
        listView.setClipToPadding(false);
        checkUi_listPadding();
        listView.setOnItemClickListener((view, position) -> {
            if (view instanceof org.telegram.ui.Cells.TextSettingsCell) {
                if (tail == PageTail.RETRY && position == rowsAbove() + items.size()) loadPage();
            } else if (stateUi != null) {
                onStateAction();
            } else if (view instanceof DialogCell && position >= rowsAbove() && position - rowsAbove() < items.size()) {
                NotificationItem item = items.get(position - rowsAbove());
                if (!Long.valueOf(item.getId()).equals(view.getTag()) || batch != null) return;
                if (selectionGuard != null) toggleSelection(item, selectionGuard);
                else open(item);
            }
        });
        listView.setOnItemLongClickListener((view, position) -> {
            if (!(view instanceof DialogCell) || stateUi != null || position < rowsAbove()
                    || position - rowsAbove() >= items.size()) {
                return false;
            }
            NotificationItem item = items.get(position - rowsAbove());
            if (!Long.valueOf(item.getId()).equals(view.getTag()) || batch != null) return false;
            if (selectionGuard != null) {
                toggleSelection(item, selectionGuard);
                return true;
            }
            WriteGuard guard = writeGuard();
            boolean opens = DiscourseNotifications.INSTANCE.hasDestination(item);
            boolean canRead = selectable(item);
            if (!canRead && !opens) {
                return false;
            }
            org.telegram.ui.Components.ItemOptions.makeOptions(this, view)
                    .setScrimViewBackground(listView.getClipBackground(view))
                    .addIf(canRead, org.telegram.messenger.R.drawable.msg_markread, "标为已读",
                            () -> markRead(item, () -> showMarkReadFailure(item.getId())))
                    .addIf(canRead, org.telegram.messenger.R.drawable.msg_select, "多选",
                            () -> toggleSelection(item, guard))
                    .addIf(opens, org.telegram.messenger.R.drawable.msg_openin, "打开", () -> open(item))
                    .setMinWidth(190)
                    .show();
            return true;
        });
        listView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                recyclerView.post(() -> {
                    if (recyclerView == listView && fragmentView != null) loadNextPageIfNeeded();
                });
            }
        });

        FrameLayout frame = new FrameLayout(context);
        frame.addView(refreshLayout, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.TOP));
        // DialogsActivity's own layout (4062): the shimmer is centred over the list, its rows
        // pushed below the bar by checkUi_contentTop.
        frame.addView(progressView, LayoutHelper.createFrame(
                LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER));
        frame.addView(emptyView, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.TOP));
        frame.addView(actionBar, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, messageCenter ? Gravity.BOTTOM : Gravity.TOP));
        fragmentView = frame;
        org.telegram.ui.Components.Bulletin.addDelegate(this, new org.telegram.ui.Components.Bulletin.Delegate() {
            @Override
            public int getBottomOffset(int tag) {
                return navigationBarHeight + additionNavigationBarHeight
                        + (messageCenter && selectionGuard != null ? ActionBar.getCurrentActionBarHeight() : 0);
            }
        });
        ViewCompat.setOnApplyWindowInsetsListener(fragmentView, this::onInsetsInternal);
        if (!messageCenter) {
            actionBar.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> checkUi_contentTop());
            checkUi_contentTop();
        }
        container = NativeDo.container(getParentActivity());
        org.telegram.messenger.NotificationCenter.getGlobalInstance().addObserver(
                themeObserver, org.telegram.messenger.NotificationCenter.needSetDayNightTheme);
        org.telegram.messenger.NotificationCenter.getGlobalInstance().addObserver(
                themeObserver, org.telegram.messenger.NotificationCenter.didSetNewTheme);
        // The session is read before the list: an account with no usable session gets the explicit
        // state (and the read is not even sent), and a tab opened before a login catches up the
        // moment the session lands.
        stateUi = null;
        lastSessionState = container.getSessionCoordinator().getSessionState().getValue();
        updateAllReadAction();
        observeSession();
        if (lastSessionState instanceof AppSessionState.Authenticated) {
            loadPage();
        }
        return fragmentView;
    }

    /**
     * The tab host rebuilds a page's views (a theme switch) without destroying the fragment: the
     * observer belongs to the views, so it is dropped here and started again from
     * {@link #createView}. Bumping the epoch drops any read still in flight for the old views.
     */
    @Override
    public void clearViews() {
        stopSessionObservation();
        loadEpoch++;
        // An account change while the observer is detached must not leave selectable old rows.
        resetForReload();
        releaseAllReadViews();
        super.clearViews();
    }

    @Override
    public void onPause() {
        if (adapter != null) adapter.stopAnimations();
        super.onPause();
    }

    @Override
    public void onFragmentDestroy() {
        if (adapter != null) adapter.stopAnimations();
        resetSelection();
        org.telegram.messenger.NotificationCenter.getGlobalInstance().removeObserver(
                themeObserver, org.telegram.messenger.NotificationCenter.needSetDayNightTheme);
        org.telegram.messenger.NotificationCenter.getGlobalInstance().removeObserver(
                themeObserver, org.telegram.messenger.NotificationCenter.didSetNewTheme);
        stopSessionObservation();
        loadEpoch++;
        releaseAllReadViews();
        super.onFragmentDestroy();
    }

    private void observeSession() {
        stopSessionObservation();
        sessionObserver = SessionUi.observe(container, state -> {
            onSessionState(state);
            return kotlin.Unit.INSTANCE;
        });
    }

    private void stopSessionObservation() {
        if (sessionObserver != null) {
            SessionUi.cancel(sessionObserver);
            sessionObserver = null;
        }
    }

    /**
     * A new session value. The first one for this view was already acted on in {@link #createView},
     * so a value equal to it changes nothing; anything else drops the old account's rows and, when
     * the session is usable again, reads them again - immediately, so an open tab never keeps
     * showing the previous account.
     */
    private void onSessionState(AppSessionState state) {
        boolean identityChanged = !SessionUi.identity(lastSessionState).equals(SessionUi.identity(state));
        lastSessionState = state;
        if (identityChanged) {
            loadEpoch++;
            resetForReload();
        }
        updateAllReadAction();
        if (state instanceof AppSessionState.Authenticated) {
            if (identityChanged) {
                stateUi = null;
                notifyRowsChanged();
                loadPage();
            }
        } else {
            stateUi = SessionUi.stateFor(state);
            loading = false;
            notifyRowsChanged();
        }
    }

    /** Drops every row and restarts the paging bookkeeping, so nothing of the old account stays. */
    private void resetForReload() {
        if (adapter != null) adapter.stopAnimations();
        resetSelection();
        entered = false;
        items.clear();
        actors.clear();
        empty = false;
        loading = false;
        tail = PageTail.NONE;
        nextBeforeCreatedAt = null;
        nextBeforeId = 0;
        hasMore = true;
        readsInFlight.clear();
        refreshAgain = false;
        stopRefreshing();
    }

    /** The tap on a state row: recover the session, or read again. */
    private void onStateAction() {
        if (stateUi == null) {
            return;
        }
        SessionUiAction action = SessionUi.action(stateUi);
        if (action == SessionUiAction.Retry) {
            stateUi = null;
            resetForReload();
            notifyRowsChanged();
            loadPage();
            return;
        }
        openRecovery(action == SessionUiAction.OpenVerification);
    }

    /**
     * The session is dealt with where the site can be: the recovery flow in the login WebView. The
     * WebView's own completion publishes the usable session; this screen's observer re-reads the
     * list when that changes the account, and the explicit completion re-reads it when it does not,
     * so a cancelled verification neither recovers nor refreshes.
     */
    private void openRecovery(boolean verification) {
        if (getParentActivity() == null) {
            return;
        }
        final String identityAtStart = SessionUi.identity(lastSessionState);
        LoginWebViewFragment[] holder = new LoginWebViewFragment[1];
        holder[0] = new LoginWebViewFragment(() -> {
            holder[0].finishFragment();
            onRecoveryCompleted(identityAtStart);
        }, verification);
        presentFragment(holder[0]);
    }

    /**
     * The recovery WebView's explicit completion ran: the reader confirmed it, so the session the
     * site is holding is the one to read with. A completion that changed the account is already
     * re-read by {@link #onSessionState} (its identity differs), so this reads only the
     * same-account case - a challenge solved by the account already signed in, which publishes the
     * same identity and would otherwise leave the failed page showing its challenge - exactly once.
     * It only reads: it never cancels the observation and never writes the session.
     */
    private void onRecoveryCompleted(String identityAtStart) {
        if (container == null) {
            return;
        }
        AppSessionState now = container.getSessionCoordinator().getSessionState().getValue();
        if (!SessionUi.identity(now).equals(identityAtStart)) {
            // A different account (or a lost session): the observer's own identity change is the
            // refresh, and reading again here would only duplicate it.
            return;
        }
        lastSessionState = now;
        loadEpoch++;
        stateUi = null;
        resetForReload();
        notifyRowsChanged();
        loadPage();
    }

    @Override
    public void onInsets(int left, int top, int right, int bottom) {
        navigationBarHeight = bottom;
        checkUi_listPadding();
    }

    private void checkUi_listPadding() {
        if (listView != null) {
            // The center's strip is drawn over the page, so the list keeps its height above the
            // first row: the rows begin below the capsule and the rest scroll behind it.
            int bottom = navigationBarHeight + additionNavigationBarHeight;
            if (messageCenter && selectionGuard != null) {
                FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) actionBar.getLayoutParams();
                params.bottomMargin = bottom;
                actionBar.setLayoutParams(params);
                bottom += ActionBar.getCurrentActionBarHeight();
            }
            listView.setPadding(0, AndroidUtilities.dp(4) + messageCenterTopInset, 0, AndroidUtilities.dp(4) + bottom);
            refreshLayout.setIndicatorTop(listView.getPaddingTop());
        }
        updateProgressTop();
    }

    /**
     * The shimmer is the list's empty view, not a list row: it does not inherit the list's top
     * padding. Give it the same content start the first row gets, so a loading notification page
     * begins below the message center's capsule strip (and below the page's own bar when it has
     * one) instead of drawing underneath it.
     */
    private void updateProgressTop() {
        if (progressView == null) {
            return;
        }
        int barTop = messageCenter || actionBar == null ? 0 : actionBar.getMeasuredHeight();
        progressView.setPaddingTop(barTop + AndroidUtilities.dp(4) + messageCenterTopInset);
    }

    /**
     * The center hands its strip's height over: the page begins under the strip, so its first row
     * keeps that room while later rows scroll behind the capsule (the list already clips off its
     * padding). The center may call this before the views exist; the next view takes the field.
     */
    @Override
    public void setMessageCenterTopInset(int inset) {
        int next = Math.max(0, inset);
        if (next == messageCenterTopInset) {
            return;
        }
        messageCenterTopInset = next;
        io.github.baba983.nativedo.topic.AudioBar.keepTop(listView, this::checkUi_listPadding);
    }

    /** Keeps the page's content below its own action bar, including after a status bar change. */
    private void checkUi_contentTop() {
        final int top = actionBar != null ? actionBar.getMeasuredHeight() : 0;
        if (top <= 0 || listView == null) {
            updateProgressTop();
            return;
        }
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) refreshLayout.getLayoutParams();
        if (params != null && params.topMargin != top) {
            params.topMargin = top;
            refreshLayout.setLayoutParams(params);
        }
        // The shimmer's own rows start below the bar too, the way DialogsActivity keeps its
        // progress view under its top panel (2093-2095).
        updateProgressTop();
    }

    /** A second tap on the reader's tab: the list goes back to its top. */
    @Override
    public void onParentScrollToTop() {
        if (listView != null) {
            adapter.scrollToTop();
        }
    }

    /** The page reaches the bottom of the window itself; the shell must not reserve the bar. */
    @Override
    public boolean isSupportEdgeToEdge() {
        return true;
    }

    @Override
    public boolean drawEdgeNavigationBar() {
        return false;
    }

    /**
     * A tap opens the post at once and marks the notification read behind it: the reader does not
     * wait on a write. One the site links nowhere is only marked read. A row the site has already
     * read is not written again.
     */
    private void open(NotificationItem item) {
        boolean opens = DiscourseNotifications.INSTANCE.hasDestination(item);
        if (opens) {
            openDestination(item);
        }
        if (!item.isRead()) {
            markRead(item, opens ? null : () -> showMarkReadFailure(item.getId()));
        }
    }

    /** Opens the post, the chat message, the person or the site's page a notification is about. */
    private void openDestination(NotificationItem item) {
        if (getParentActivity() == null) {
            return;
        }
        if (item.getTopicId() > 0) {
            presentFragment(TopicFragment.forFloor(item.getTopicId(), item.getTitle(), item.getPostNumber()));
            return;
        }
        if (DiscourseNotifications.INSTANCE.opensChannel(item)) {
            presentFragment(io.github.baba983.nativedo.chat.ChatChannelFragment.forMessage(item.getChatChannelId(),
                    item.getChatTitle().isEmpty() ? item.getActorUsername() : item.getChatTitle(),
                    item.getChatMessageId()));
            return;
        }
        String reader = lastSessionState instanceof AppSessionState.Authenticated
                ? ((AppSessionState.Authenticated) lastSessionState).getUsername() : "";
        String path = DiscourseNotifications.INSTANCE.sitePath(item, reader);
        String url = path.startsWith("http") ? path : container.getBaseUrl() + path;
        BaseFragment screen = io.github.baba983.nativedo.app.SiteLinks.screenFor(url, container.getBaseUrl());
        if (screen != null) {
            presentFragment(screen);
        } else {
            org.telegram.messenger.browser.Browser.openUrl(getParentActivity(), url);
        }
    }

    /** Narrows the list to one kind, or back to all: another list, read from its start. */
    private void showKind(int next) {
        if (kind == next || batch != null) {
            return;
        }
        kind = next;
        loadEpoch++;
        resetForReload();
        if (lastSessionState instanceof AppSessionState.Authenticated) {
            stateUi = null;
        }
        notifyRowsChanged();
        loadPage();
    }

    /** The kind's own row; while the first page is out the list is empty, so its shimmer shows. */
    private int rowsAbove() {
        return kind != 0 && stateUi == null && (empty || !items.isEmpty()) ? 1 : 0;
    }

    /** Like PrivateMessagesFragment's ArchiveSwipe, recover the cell even on a completed swipe. */
    private final class ReadSwipe extends ItemTouchHelper.SimpleCallback {
        final RecyclerListView list;
        final ItemTouchHelper helper = new ItemTouchHelper(this);
        View row;
        RecyclerView.ViewHolder sliding;
        NotificationItem item;
        WriteGuard guard;
        float startX;

        ReadSwipe(RecyclerListView list) {
            super(0, 0);
            this.list = list;
            helper.attachToRecyclerView(list);
        }

        void beforeDispatch(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                row = null;
                startX = event.getX();
                if (startX < list.getWidth() - AndroidUtilities.dp(72) || stateUi != null
                        || selectionGuard != null || batch != null
                        || allReadInFlight != null || !(lastSessionState instanceof AppSessionState.Authenticated)) return;
                View child = list.findChildViewUnder(startX, event.getY());
                if (!(child instanceof DialogCell) || child.getTranslationX() != 0) return;
                int index = list.getChildAdapterPosition(child) - rowsAbove();
                if (index < 0 || index >= items.size()) return;
                item = items.get(index);
                if (item.isRead() || item.getId() <= 0 || readsInFlight.contains(item.getId())) return;
                row = child;
                guard = writeGuard();
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                    || action == MotionEvent.ACTION_POINTER_DOWN) {
                View released = row;
                row = null;
                if (action != MotionEvent.ACTION_UP || sliding == null || sliding.itemView != released
                        || released.getParent() != list || startX - event.getX() < list.getWidth() * .45f
                        || helper.checkHorizontalSwipe(sliding, ItemTouchHelper.LEFT) == 0
                        || guard.isStale() || list != listView || getParentActivity() == null) return;
                int index = list.getChildAdapterPosition(released) - rowsAbove();
                if (index < 0 || index >= items.size() || items.get(index) != item) return;
                markRead(item, () -> org.telegram.ui.Components.BulletinFactory.of(NotificationsFragment.this)
                        .createErrorBulletin("标记已读失败").show());
            }
        }

        @Override public int getSwipeDirs(RecyclerView recycler, RecyclerView.ViewHolder holder) {
            // The helper checks again on release, including CANCEL. Never let it remove the row.
            return sliding == null && holder.itemView == row ? ItemTouchHelper.LEFT : 0;
        }

        @Override public void onSelectedChanged(RecyclerView.ViewHolder holder, int state) {
            super.onSelectedChanged(holder, state);
            sliding = holder;
            if (holder != null) list.cancelClickRunnables(true);
        }

        @Override public boolean isLongPressDragEnabled() { return false; }
        @Override public float getSwipeThreshold(RecyclerView.ViewHolder holder) { return .45f; }
        @Override public float getSwipeEscapeVelocity(float velocity) { return Float.MAX_VALUE; }
        @Override public boolean onMove(RecyclerView list, RecyclerView.ViewHolder from, RecyclerView.ViewHolder to) { return false; }
        @Override public void onSwiped(RecyclerView.ViewHolder holder, int direction) { }
    }

    private boolean selectable(NotificationItem item) {
        return item != null && item.getId() > 0 && !item.isRead() && !readsInFlight.contains(item.getId())
                && allReadInFlight == null && lastSessionState instanceof AppSessionState.Authenticated;
    }

    private void toggleSelection(NotificationItem item, WriteGuard guard) {
        if (guard.isStale() || batch != null || !selectable(item) || itemById(item.getId()) != item) return;
        if (selectionGuard == null) {
            selectionGuard = guard;
            if (selectedCount == null) {
                // DialogsActivity.createActionMode: close, the animated count and the selected action.
                ActionBarMenu mode = actionBar.createActionMode(false, null);
                mode.addItemWithWidth(3, org.telegram.messenger.R.drawable.ic_ab_close, AndroidUtilities.dp(54), "取消多选")
                        .setOnClickListener(v -> clearSelection());
                selectedCount = new NumberTextView(mode.getContext());
                selectedCount.setTextSize(18);
                selectedCount.setTypeface(AndroidUtilities.bold());
                selectedCount.setTextColor(getThemedColor(Theme.key_actionBarActionModeDefaultIcon));
                mode.addView(selectedCount, LayoutHelper.createLinear(0, LayoutHelper.MATCH_PARENT, 1f, 18, 0, 0, 0));
                readSelected = mode.addItemWithWidth(4, org.telegram.messenger.R.drawable.msg_markread,
                        AndroidUtilities.dp(54), "选中项标为已读");
                readSelected.setOnClickListener(v -> {
                    if (v != readSelected || batch != null || selectionGuard == null || selected.isEmpty()) return;
                    batch = selectionGuard;
                    updateSelection();
                    writeNextSelected(batch, false);
                });
            }
            if (messageCenter) actionBar.setVisibility(View.VISIBLE);
            actionBar.showActionMode();
            checkUi_listPadding();
        }
        if (!selected.remove(item.getId())) selected.add(item.getId());
        updateSelection();
    }

    private void updateSelection() {
        if (selected.isEmpty()) {
            selectionGuard = null;
            actionBar.hideActionMode();
            if (messageCenter) actionBar.setVisibility(View.GONE);
            checkUi_listPadding();
        } else {
            selectedCount.setNumber(selected.size(), true);
            readSelected.setEnabled(batch == null);
            readSelected.setAlpha(batch == null ? 1f : .5f);
        }
        updateAllReadAction();
        for (int i = 0; i < listView.getChildCount(); i++) {
            View row = listView.getChildAt(i);
            if (row instanceof DialogCell) ((DialogCell) row).setChecked(selected.contains(row.getTag()), true);
        }
    }

    private void clearSelection() {
        if (selectionGuard == null) return;
        selected.clear();
        updateSelection();
    }

    private void resetSelection() {
        batch = null;
        clearSelection();
    }

    @Override
    public boolean onBackPressed(boolean invoked) {
        if (selectionGuard == null) return super.onBackPressed(invoked);
        if (invoked) clearSelection();
        return false;
    }

    private boolean currentBatch(WriteGuard guard) {
        if (batch != guard) return false;
        if (!guard.isStale()) return true;
        resetSelection();
        return false;
    }

    // The selection is frozen while writing, except for cancellation or rows a refresh retired.
    // Never use a nullable id here: omitting it clears even notifications outside the current list.
    private void writeNextSelected(WriteGuard guard, boolean changed) {
        if (!currentBatch(guard)) return;
        if (selected.isEmpty()) {
            batch = null;
            updateSelection();
            if (changed) refreshBadge();
            return;
        }
        final long id = selected.iterator().next();
        if (id <= 0 || !selectable(itemById(id))) {
            resetSelection();
            if (changed) refreshBadge();
            return;
        }
        NotificationsLoader.INSTANCE.markRead(container, id, () -> {
            if (!currentBatch(guard)) return kotlin.Unit.INSTANCE;
            selected.remove(id);
            markItemRead(id);
            if (!selected.isEmpty()) updateSelection();
            writeNextSelected(guard, true);
            return kotlin.Unit.INSTANCE;
        }, error -> {
            if (!currentBatch(guard)) return kotlin.Unit.INSTANCE;
            // Stop at the first refusal. Only another explicit tap may submit the remaining ids.
            batch = null;
            updateSelection();
            if (changed) refreshBadge();
            if (getParentActivity() != null) org.telegram.ui.Components.BulletinFactory.of(this)
                    .createErrorBulletin("标记已读失败，已停止").show();
            return kotlin.Unit.INSTANCE;
        });
    }

    /**
     * Marks one notification read on the site, and moves the row only when the site took the write.
     * The callbacks carry the account and view generation the write started under; a late answer for
     * a session that has since changed drops instead of marking the next account's rows or
     * re-reading its badge. A refusal leaves the row unread; a swipe offers no retry.
     */
    private void markRead(NotificationItem item, Runnable onFailure) {
        final long id = item.getId();
        if (id <= 0 || item.isRead() || itemById(id) != item || container == null
                || !(lastSessionState instanceof AppSessionState.Authenticated)
                || selectionGuard != null || batch != null || allReadInFlight != null || !readsInFlight.add(id)) {
            return;
        }
        final WriteGuard guard = writeGuard();
        NotificationsLoader.INSTANCE.markRead(container, id, () -> {
            if (guard.isStale()) {
                return kotlin.Unit.INSTANCE;
            }
            readsInFlight.remove(id);
            markItemRead(id);
            refreshBadge();
            return kotlin.Unit.INSTANCE;
        }, error -> {
            if (guard.isStale()) {
                return kotlin.Unit.INSTANCE;
            }
            readsInFlight.remove(id);
            FileLog.e("mark notification read failed", error);
            if (onFailure != null) {
                onFailure.run();
            }
            return kotlin.Unit.INSTANCE;
        });
    }

    private void releaseAllReadViews() {
        selectedCount = null;
        readSelected = null;
        markAllReadItem = null;
        allReadIcon = null;
        allReadProgress = null;
        allReadOption = null;
    }

    private void updateAllReadAction() {
        if (allReadInFlight != null && allReadInFlight.sessionChanged()) allReadInFlight = null;
        boolean busy = allReadInFlight != null;
        boolean enabled = !busy && selectionGuard == null && batch == null
                && lastSessionState instanceof AppSessionState.Authenticated;
        String label = busy ? "正在标为全部已读" : "全部已读";
        if (markAllReadItem != null) {
            markAllReadItem.setEnabled(enabled);
            markAllReadItem.setContentDescription(label);
            allReadIcon.animateToProgress(busy ? 1f : 0f);
        }
        if (allReadOption != null) {
            allReadOption.setEnabled(enabled);
            allReadOption.setTextAndIcon(label, busy ? 0 : org.telegram.messenger.R.drawable.msg_markread,
                    busy ? new CircularProgressDrawable(getThemedColor(Theme.key_actionBarDefaultTitle)) : null);
        }
    }

    private boolean finishAllRead(WriteGuard guard) {
        if (allReadInFlight != guard) return false;
        allReadInFlight = null;
        updateAllReadAction();
        return !guard.isStale();
    }

    /** The action bar's all-read item: the same write with no id, so the whole inbox goes read. */
    private void markAllRead() {
        if (container == null || allReadInFlight != null || selectionGuard != null || batch != null
                || !(lastSessionState instanceof AppSessionState.Authenticated)) {
            return;
        }
        final WriteGuard guard = writeGuard();
        allReadInFlight = guard;
        updateAllReadAction();
        // Only the rows on screen when the write started may be called read by its answer: a
        // notification that arrives while the write is out was not part of it.
        final Set<Long> idsAtStart = new HashSet<>();
        for (NotificationItem item : items) {
            idsAtStart.add(item.getId());
        }
        NotificationsLoader.INSTANCE.markRead(container, null, () -> {
            if (!finishAllRead(guard)) {
                return kotlin.Unit.INSTANCE;
            }
            for (int index = 0; index < items.size(); index++) {
                if (idsAtStart.contains(items.get(index).getId())) {
                    items.set(index, DiscourseNotifications.INSTANCE.markedRead(items.get(index)));
                }
            }
            notifyRowsChanged();
            refreshBadge();
            return kotlin.Unit.INSTANCE;
        }, error -> {
            if (!finishAllRead(guard)) {
                return kotlin.Unit.INSTANCE;
            }
            FileLog.e("mark all notifications read failed", error);
            showMarkReadFailure(null);
            return kotlin.Unit.INSTANCE;
        });
    }

    /**
     * The message center's own bar menu, hung from the view its title bar hands over: mark the whole
     * inbox read, and the kind the list shows.
     */
    @Override
    public void showMessageCenterOptions(View anchor) {
        if (anchor == null || getParentActivity() == null) {
            return;
        }
        ItemOptions io = ItemOptions.makeOptions(this, anchor);
        io.setColors(getThemedColor(Theme.key_actionBarDefaultTitle), getThemedColor(Theme.key_actionBarDefaultTitle));
        io.setDimAlpha(0x08);
        for (int index = 0; index < KIND_LABELS.length; index++) {
            final int choice = index;
            io.addChecked(kind == index, KIND_ICONS[index], KIND_LABELS[index], () -> showKind(choice));
        }
        if (messageCenter) {
            io.addGap();
            ActionBarMenuSubItem option = io.add();
            allReadOption = option;
            updateAllReadAction();
            option.setOnClickListener(v -> {
                if (option != allReadOption || !option.isEnabled()) return;
                io.dismiss();
                markAllRead();
            });
            io.setOnDismiss(() -> {
                if (option == allReadOption) allReadOption = null;
            });
        }
        io.show();
    }

    /**
     * The account and view generation a write started under: the view epoch, the session identity,
     * and the coordinator's request generation. A callback whose guard no longer matches is for a
     * screen or a reader that has moved on and must change nothing.
     */
    private WriteGuard writeGuard() {
        return new WriteGuard(
                loadEpoch,
                SessionUi.identity(lastSessionState),
                container == null ? 0 : container.getSessionCoordinator().currentRequestContext().getGeneration());
    }

    private final class WriteGuard {
        private final int epoch;
        private final String identity;
        private final int sessionGeneration;

        WriteGuard(int epoch, String identity, int sessionGeneration) {
            this.epoch = epoch;
            this.identity = identity;
            this.sessionGeneration = sessionGeneration;
        }

        boolean isStale() {
            return epoch != loadEpoch || sessionChanged();
        }

        boolean sessionChanged() {
            if (!SessionUi.identity(lastSessionState).equals(identity)) {
                return true;
            }
            return container == null
                    || !SessionUi.identity(container.getSessionCoordinator().getSessionState().getValue()).equals(identity)
                    || container.getSessionCoordinator().currentRequestContext().getGeneration() != sessionGeneration;
        }
    }

    /** Flips the row for [id] to read, once the site has taken the write. */
    private void markItemRead(long id) {
        for (int index = 0; index < items.size(); index++) {
            if (items.get(index).getId() == id) {
                items.set(index, DiscourseNotifications.INSTANCE.markedRead(items.get(index)));
                notifyRowsChanged();
                return;
            }
        }
    }

    private NotificationItem itemById(long id) {
        for (NotificationItem item : items) {
            if (item.getId() == id) {
                return item;
            }
        }
        return null;
    }

    /**
     * The badge is the site's own count, so a write that changes it re-reads the page it is seeded
     * from rather than moving the number here. The session guards that readback against a live
     * channel message and an account change; this only asks for it.
     */
    private void refreshBadge() {
        if (container != null) {
            container.getMessageBusSession().refreshNotificationCounts();
        }
    }

    /**
     * A read the site refused. The row is left as it was and the failure is said in passing with
     * the tap that tries again, so nothing the reader sees claims a change that did not happen.
     */
    private void showMarkReadFailure(Long id) {
        if (getParentActivity() == null) {
            return;
        }
        try {
            org.telegram.ui.Components.BulletinFactory.of(this).createSimpleBulletin(
                    org.telegram.messenger.R.raw.chats_infotip,
                    "标记已读失败",
                    "重试",
                    org.telegram.ui.Components.Bulletin.DURATION_PROLONG,
                    () -> {
                        if (id == null) {
                            markAllRead();
                        } else {
                            NotificationItem item = itemById(id);
                            if (item != null) {
                                markRead(item, () -> showMarkReadFailure(id));
                            }
                        }
                    }).show();
        } catch (Exception bulletinError) {
            FileLog.e(bulletinError);
        }
    }

    /** The reader came back, or something arrived: the newest page is read under the rows there are. */
    @Override
    public void refreshMessageCenterPage() {
        refresh();
    }

    /** Only a reader who pulled for it is told that a refresh failed; the rows stand either way. */
    private void refresh() {
        if (container == null || !(lastSessionState instanceof AppSessionState.Authenticated)) {
            stopRefreshing();
            return;
        }
        if (loading) {
            refreshAgain = true;
            return;
        }
        if (items.isEmpty()) {
            // An empty inbox, or a first read that failed: the first page is the whole list.
            hasMore = true;
            nextBeforeCreatedAt = null;
            nextBeforeId = 0;
            loadPage();
            return;
        }
        loading = true;
        final int epoch = loadEpoch;
        NotificationsLoader.INSTANCE.page(container,
                ((AppSessionState.Authenticated) lastSessionState).getUsername(), KIND_TYPES[kind], null, null, page -> {
            if (epoch != loadEpoch) {
                return kotlin.Unit.INSTANCE;
            }
            showNewest(page);
            readEnded();
            return kotlin.Unit.INSTANCE;
        }, error -> {
            if (epoch != loadEpoch) {
                return kotlin.Unit.INSTANCE;
            }
            FileLog.e("notifications refresh failed", error);
            if (pulling && !refreshAgain && getParentActivity() != null) {
                org.telegram.ui.Components.BulletinFactory.of(this)
                        .createErrorBulletin("刷新失败，请稍后再试").show();
            }
            readEnded();
            return kotlin.Unit.INSTANCE;
        });
    }

    /**
     * Puts the newest page over the rows it overlaps and keeps the older ones, which the reader may
     * have scrolled to. With no overlap there is a gap between the two, so the page starts the list
     * again and older ones are read from it.
     */
    private void showNewest(NotificationPage page) {
        Map<Long, Boolean> known = new HashMap<>();
        for (NotificationItem item : items) {
            known.put(item.getId(), item.isRead());
        }
        List<NotificationItem> next = new ArrayList<>();
        Set<Long> newest = new HashSet<>();
        for (NotificationItem item : page.getItems()) {
            newest.add(item.getId());
            // Nothing turns unread again: this read may have been answered before a mark-read was.
            next.add(Boolean.TRUE.equals(known.get(item.getId()))
                    ? DiscourseNotifications.INSTANCE.markedRead(item) : item);
        }
        int older = items.size();
        while (older > 0 && !newest.contains(items.get(older - 1).getId())) {
            older--;
        }
        if (older == 0 || older == items.size()) {
            NotificationCursor cursor = page.getNextCursor();
            hasMore = cursor != null && !page.getItems().isEmpty();
            if (!hasMore || cursor.getBeforeId() != nextBeforeId
                    || !cursor.getBeforeCreatedAt().equals(nextBeforeCreatedAt)) tail = PageTail.NONE;
            nextBeforeCreatedAt = hasMore ? cursor.getBeforeCreatedAt() : null;
            nextBeforeId = hasMore ? cursor.getBeforeId() : 0;
        } else {
            next.addAll(items.subList(older, items.size()));
        }
        MessageCenterChild.replaceRows(listView, rowsAbove(), items, next, NotificationItem::getId, () -> {
            actors.clear();
            for (NotificationItem item : items) {
                actors.add(actor(item));
            }
            empty = items.isEmpty();
            if (selectionGuard != null) {
                selected.removeIf(id -> !selectable(itemById(id)));
                updateSelection();
            }
            adapter.rowsChanged(true);
            updateStateView();
        });
        fetchAvatars();
    }

    /** The read in hand is over; one that was asked for meanwhile goes now. */
    private void readEnded() {
        loading = false;
        if (refreshAgain) {
            refreshAgain = false;
            refresh();
        } else {
            stopRefreshing();
        }
    }

    private void stopRefreshing() {
        if (pulling) {
            pulling = false;
            refreshLayout.setRefreshing(false);
        }
    }

    private void loadPage() {
        if (container == null || loading || !hasMore) {
            return;
        }
        // Without a usable session there is nothing private to read: the state row is the screen.
        if (!(lastSessionState instanceof AppSessionState.Authenticated)) {
            return;
        }
        String username = ((AppSessionState.Authenticated) lastSessionState).getUsername();
        loading = true;
        if (!items.isEmpty()) {
            tail = PageTail.LOADING;
            notifyRowsChanged();
        }
        final String askedBeforeCreatedAt = nextBeforeCreatedAt;
        final long askedBeforeId = nextBeforeId;
        // The account this read is for; if it changes before the page lands, the page is dropped.
        final int epoch = loadEpoch;
        NotificationsLoader.INSTANCE.page(container, username, KIND_TYPES[kind], askedBeforeCreatedAt,
                askedBeforeId == 0 ? null : askedBeforeId, page -> {
            if (epoch != loadEpoch) {
                return kotlin.Unit.INSTANCE;
            }
            stateUi = null;
            tail = PageTail.NONE;
            int added = 0;
            for (NotificationItem item : page.getItems()) {
                if (itemById(item.getId()) != null) continue;
                items.add(item);
                actors.add(actor(item));
                added++;
            }
            // The end of the list is a page that brought nothing new or carried no cursor; a
            // cursor equal to the one just asked cannot loop the reader through the same page.
            NotificationCursor cursor = page.getNextCursor();
            if (cursor != null && added > 0
                    && !(cursor.getBeforeId() == askedBeforeId
                        && cursor.getBeforeCreatedAt().equals(askedBeforeCreatedAt))) {
                nextBeforeCreatedAt = cursor.getBeforeCreatedAt();
                nextBeforeId = cursor.getBeforeId();
                hasMore = true;
            } else {
                hasMore = false;
            }
            empty = items.isEmpty();
            notifyRowsChanged();
            if (!entered && !empty && askedBeforeCreatedAt == null) {
                entered = true;
                adapter.enterRows(rowsAbove());
            }
            fetchAvatars();
            readEnded();
            // A page too short to fill the screen cannot be scrolled, so no scroll asks for more.
            if (listView != null) {
                listView.post(this::loadNextPageIfNeeded);
            }
            return kotlin.Unit.INSTANCE;
        }, error -> {
            if (epoch != loadEpoch) {
                return kotlin.Unit.INSTANCE;
            }
            FileLog.e("notifications failed", error);
            if (items.isEmpty()) {
                stateUi = SessionUi.stateForLoadFailure(error);
            } else {
                tail = PageTail.RETRY;
            }
            notifyRowsChanged();
            readEnded();
            return kotlin.Unit.INSTANCE;
        });
    }

    /** Asks for the next page once the reader is within a few rows of the end of this one. */
    private void loadNextPageIfNeeded() {
        if (tail != PageTail.NONE || listView == null || listView.getAdapter() == null || items.isEmpty() || !hasMore) {
            return;
        }
        LinearLayoutManager manager = (LinearLayoutManager) listView.getLayoutManager();
        if (manager == null
                || manager.findLastVisibleItemPosition()
                < listView.getAdapter().getItemCount() - 1 - LOAD_MORE_THRESHOLD) {
            return;
        }
        loadPage();
    }

    /** The reader who caused a notification, as a peer upstream can draw a picture for. */
    private TLRPC.User actor(NotificationItem item) {
        return DiscourseAvatars.INSTANCE.user(
                item.getActorUsername(),
                item.getActorName().isEmpty() ? item.getActorUsername() : item.getActorName(),
                item.getActorAvatarTemplate(),
                container.getBaseUrl());
    }

    /**
     * The rows draw their actor's initials until the picture is on disk, so each actor's avatar is
     * fetched once, then the list is bound again.
     */
    private void fetchAvatars() {
        for (int index = 0; index < actors.size(); index++) {
            TLRPC.User actor = actors.get(index);
            String template = index < items.size() ? items.get(index).getActorAvatarTemplate() : "";
            String url = DiscourseAvatars.INSTANCE.url(
                    template, container.getBaseUrl(), DiscourseAvatars.DEFAULT_SIZE);
            if (url == null || DiscourseAvatars.INSTANCE.isCached(actor)) {
                continue;
            }
            final long id = items.get(index).getId();
            DiscourseLoader.INSTANCE.cacheAvatar(container, url, actor, () -> {
                adapter.redrawRow(id);
                return kotlin.Unit.INSTANCE;
            });
        }
    }

    /**
     * The whole-page state view follows {@link #stateUi}: while a session state or a failed
     * first read is showing, the list stands aside (its shimmer ends, the way the topic list's
     * page state ends its own) and the centered text takes the screen. With no state, the
     * list and its shimmer are back in charge.
     */
    private void updateStateView() {
        if (emptyView == null || listView == null) {
            return;
        }
        if (stateUi != null) {
            listView.setEmptyView(null);
            progressView.setVisibility(View.GONE);
            emptyView.setVisibility(View.VISIBLE);
            emptyView.setText(SessionUi.text(emptyView.getContext(), stateUi).toString());
            emptyView.showTextView();
        } else {
            emptyView.setVisibility(View.GONE);
            listView.setEmptyView(progressView);
        }
    }

    private void notifyRowsChanged() {
        if (adapter != null) {
            adapter.rowsChanged(false);
        }
        updateStateView();
    }

    private class NotificationAdapter extends RowsAdapter {

        @Override
        public long getItemId(int position) {
            int type = getItemViewType(position);
            return type == TYPE_NOTIFICATION ? items.get(position - rowsAbove()).getId() : -1 - type;
        }

        @Override
        protected Object content(int position) {
            return getItemViewType(position) == TYPE_NOTIFICATION ? items.get(position - rowsAbove()) : kind;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Context context = parent.getContext();
            if (PageTail.isTail(viewType)) return PageTail.create(context, viewType, resourceProvider);
            if (viewType == TYPE_KIND) {
                org.telegram.ui.Cells.GraySectionCell cell =
                        new org.telegram.ui.Cells.GraySectionCell(context, resourceProvider);
                cell.setLayoutParams(new RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, AndroidUtilities.dp(32)));
                return new RecyclerListView.Holder(cell);
            }
            if (viewType == TYPE_NOTE || viewType == TYPE_STATE) {
                TextInfoPrivacyCell cell = new TextInfoPrivacyCell(context, resourceProvider);
                cell.setLayoutParams(new RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                return new RecyclerListView.Holder(cell);
            }
            DialogCell cell = new DialogCell(null, context, false, false, currentAccount, resourceProvider) {
                {
                    overrideSwipeAction = true;
                    overrideSwipeActionBackgroundColorKey = Theme.key_chats_archiveBackground;
                    overrideSwipeActionRevealBackgroundColorKey = Theme.key_chats_archivePinBackground;
                    overrideSwipeActionStringKey = "SwipeMarkAsRead";
                    overrideSwipeActionStringId = org.telegram.messenger.R.string.SwipeMarkAsRead;
                    overrideSwipeActionDrawable = Theme.dialogs_swipeReadDrawable;
                }
            };
            cell.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, AndroidUtilities.dp(72)));
            return new RecyclerListView.Holder(cell);
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            if (PageTail.isTail(holder.getItemViewType())) return;
            if (holder.getItemViewType() == TYPE_KIND) {
                ((org.telegram.ui.Cells.GraySectionCell) holder.itemView).setText(
                        KIND_LABELS[kind], "显示全部", view -> showKind(0));
                return;
            }
            if (holder.itemView instanceof TextInfoPrivacyCell) {
                String text;
                if (stateUi != null) {
                    text = SessionUi.text(holder.itemView.getContext(), stateUi).toString();
                } else {
                    text = kind == 0 ? "还没有通知" : "还没有这类通知";
                }
                ((TextInfoPrivacyCell) holder.itemView).setText(text);
                return;
            }
            position -= rowsAbove();
            NotificationItem item = items.get(position);
            DialogCell cell = (DialogCell) holder.itemView;
            DiscourseRows.bindDialog(cell, DiscourseNotifications.INSTANCE.row(item));
            cell.setTag(item.getId());
            cell.setChecked(selected.contains(item.getId()), false);
            cell.setEnabled(!item.isRead() || DiscourseNotifications.INSTANCE.hasDestination(item));
            // `setDialog` clears the row's avatar receiver, so the actor's picture goes in after it.
            TLRPC.User actor = actors.get(position);
            ImageLocation avatar = DiscourseAvatars.INSTANCE.imageLocation(actor);
            if (avatar != null) {
                cell.avatarImage.setImage(
                        avatar, "50_50", cell.avatarImage.getDrawable(), null, actor, 0);
            }
        }

        @Override
        public int getItemViewType(int position) {
            if (stateUi != null) {
                return TYPE_STATE;
            }
            if (position < rowsAbove()) {
                return TYPE_KIND;
            }
            if (empty) return TYPE_NOTE;
            return position == rowsAbove() + items.size() ? tail.type : TYPE_NOTIFICATION;
        }

        @Override
        public int getItemCount() {
            if (stateUi != null) {
                // The whole-page state view stands in for the list; no list row is drawn for it.
                return 0;
            }
            return rowsAbove() + (empty ? 1 : items.size() + tail.count());
        }

        @Override
        public boolean isEnabled(RecyclerView.ViewHolder holder) {
            if (PageTail.isTail(holder.getItemViewType())) return holder.getItemViewType() == PageTail.RETRY.type;
            if (stateUi != null) {
                return SessionUi.hasAction(stateUi);
            }
            return !empty && holder.itemView instanceof DialogCell && holder.itemView.isEnabled();
        }
    }
}
