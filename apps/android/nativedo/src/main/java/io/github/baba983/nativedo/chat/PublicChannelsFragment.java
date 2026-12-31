package io.github.baba983.nativedo.chat;

import android.content.Context;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.NotificationCenter;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.DialogCell;
import org.telegram.ui.Cells.TextInfoPrivacyCell;
import org.telegram.ui.Components.FlickerLoadingView;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.RecyclerAnimationScrollHelper;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.DialogsActivity;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.baba983.nativedo.R;
import io.github.baba983.nativedo.app.NativeDo;
import io.github.baba983.nativedo.auth.LoginWebViewFragment;
import io.github.baba983.nativedo.core.di.AppContainer;
import io.github.baba983.nativedo.core.messagebus.ChatListEvent;
import io.github.baba983.nativedo.core.messagebus.ChatListStateHolder;
import io.github.baba983.nativedo.core.model.ChatChannel;
import io.github.baba983.nativedo.core.model.ChatUser;
import io.github.baba983.nativedo.core.session.AppSessionState;
import io.github.baba983.nativedo.feature.chat.data.ChatChannelsMalformedException;
import io.github.baba983.nativedo.feature.chat.data.ChatChannelsUnavailableException;
import io.github.baba983.nativedo.messagecenter.MessageCenterChild;
import io.github.baba983.nativedo.topic.MessageRowGestures;
import io.github.baba983.nativedo.messagecenter.PageTail;
import io.github.baba983.nativedo.sessionui.SessionUi;
import io.github.baba983.nativedo.sessionui.SessionUiAction;
import io.github.baba983.nativedo.sessionui.SessionUiState;
import io.github.baba983.nativedo.topic.DiscourseAvatars;
import io.github.baba983.nativedo.topic.DiscourseRows;

/**
 * The reader's linux.do chat: their direct messages first, newest first, then the public channels
 * the way the site lists them - each a stock {@link DialogCell} row carrying the title, the last
 * message and the reader's unread count.
 *
 * <p>The direct messages and every unread count come from {@code me/channels}, read once before
 * the first page of public channels; a site that cannot answer it still lists its public channels.
 * The row is the same {@code DialogCell} a topic list draws, the shimmer is DialogsActivity's own,
 * and a channel that did not arrive is its own explicit state rather than a blank list. Tapping a
 * channel opens {@link ChatChannelFragment}, which is where joining, reading and writing happen.</p>
 *
 * <p>When the message center hosts this page it passes {@code messageCenter=true}: the center owns
 * the single title bar, so this page draws no bar of its own and keeps it out of the host - its
 * refresh action is reached through {@link #showMessageCenterOptions(View)} from the center's menu
 * instead. The center's capsule strip is drawn over the page, so the page also takes the strip's
 * height as its list's top padding ({@link #setMessageCenterTopInset(int)}): the first row starts
 * below the capsule and the rows after it scroll behind it. With {@code hasMainTabs=true} the list
 * reserves the main-tab strip's room under its last row, which keeps that row reachable while the
 * rows above it pass behind the tabs. The list, the reads and the session handling are the same
 * either way.</p>
 */
public class PublicChannelsFragment extends BaseFragment implements MessageCenterChild {

    private static final int TYPE_CHANNEL = 0;
    private static final int TYPE_NOTE = 1;
    /** A session state row: the state and the tap that acts on it. */
    private static final int TYPE_STATE = 2;

    private static final int REFRESH_ITEM = 1;
    private static final int LOAD_MORE_THRESHOLD = 3;
    /** One page of channels; the site's own default, and the step the next offset advances by. */
    private static final int CHANNELS_PAGE = 25;

    private RecyclerListView listView;
    private RecyclerAnimationScrollHelper topScroll;
    private FlickerLoadingView progressView;
    private ActionBarMenuItem optionsItem;

    private final List<ChatChannel> channels = new ArrayList<>();
    private final List<TLRPC.User> avatars = new ArrayList<>();
    private final Set<Long> seenIds = new HashSet<>();
    /** The reader's unread count per channel id, from {@code me/channels}' tracking. */
    private final Map<Long, Integer> unreadById = new HashMap<>();
    /**
     * The reader's public channels from {@code me/channels} whose row the public pages have not
     * brought yet. They are already followed live, so their messages gather here until it does.
     */
    private final Map<Long, ChatChannel> awaitingRow = new HashMap<>();
    /** Whether this load already read the reader's own channels ({@code me/channels}). */
    private boolean myChannelsRead;
    /** The list's live updates, started from this load's {@code me/channels} positions. */
    private ChatListStateHolder liveList;

    private AppContainer container;
    private boolean loading;
    private PageTail tail = PageTail.NONE;
    private boolean empty;
    private int offset;
    /** Set when a page came back with no new channel: that is the end of the list. */
    private boolean reachedTheEnd;

    private SessionUiState stateUi;
    /**
     * The channel list's own failure, when it is one the session layer has no meaning for: the site
     * has no chat API, or the answer was not channel data. Zero when the row belongs to the session
     * state instead.
     */
    private int failureMessageRes;
    private AppSessionState lastSessionState;
    private int loadEpoch;
    private kotlinx.coroutines.Job sessionObserver;

    private int navigationBarHeight;
    /**
     * The room the message center's own title bar and capsule strip take at the top of the window,
     * in pixels, as the center measures them. The page sits under that band, so the list keeps it
     * above its first row while rows scrolled past draw behind the capsule. Zero while nothing
     * hosts this page, which is why the standalone screen keeps its own geometry.
     */
    private int messageCenterTopInset;
    /** Whether the message center hosts this page: it owns the bar, this page draws none. */
    private boolean messageCenter;
    /** Whether a main-tab strip sits under this page, whose room the list must clear. */
    private boolean hasMainTabs;
    private int additionNavigationBarHeight;
    private final NotificationCenter.NotificationCenterDelegate themeObserver =
            (id, account, args) -> AndroidUtilities.runOnUIThread(this::updateColors);

    @Override
    public boolean onFragmentCreate() {
        NotificationCenter.getGlobalInstance().addObserver(themeObserver, NotificationCenter.didSetNewTheme);
        NotificationCenter.getGlobalInstance().addObserver(themeObserver, NotificationCenter.needSetDayNightTheme);
        return super.onFragmentCreate();
    }

    public PublicChannelsFragment() {
        super();
    }

    public PublicChannelsFragment(Bundle args) {
        super(args);
    }

    /** The 聊天 entry: the list of public channels. */
    public static PublicChannelsFragment create() {
        return new PublicChannelsFragment();
    }

    @Override
    public boolean isSupportEdgeToEdge() {
        return true;
    }

    @Override
    protected View createView(Context context) {
        messageCenter = arguments != null && arguments.getBoolean("messageCenter", false);
        hasMainTabs = arguments != null && arguments.getBoolean("hasMainTabs", false);
        additionNavigationBarHeight = hasMainTabs
                ? AndroidUtilities.dp(DialogsActivity.MAIN_TABS_HEIGHT_WITH_MARGINS) : 0;

        if (!messageCenter) {
            actionBar.setTitle("聊天");
            actionBar.setSubtitle("私聊与频道");
            actionBar.setBackButtonImage(org.telegram.messenger.R.drawable.ic_ab_back);
            actionBar.setAllowOverlayTitle(true);
            actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
                @Override
                public void onItemClick(int id) {
                    if (id == -1) {
                        finishFragment();
                    }
                }
            });
            optionsItem = actionBar.createMenu().addItem(
                    REFRESH_ITEM, org.telegram.messenger.R.drawable.msg_retry);
            optionsItem.setContentDescription("刷新");
            optionsItem.setOnClickListener(v -> refresh());
        } else {
            // The message center's bar is the page's bar: keeping this one out of the host stops it
            // sitting as an empty band above the list. Refresh moves to the center's menu.
            actionBar.setAddToContainer(false);
        }

        listView = MessageRowGestures.create(context, this, false, (view, position) -> {
            if (showsFailureRow() || position < 0 || position >= channels.size()) return null;
            ChatChannel channel = channels.get(position);
            if (!canMarkRead(channel) || !Long.valueOf(channel.getId()).equals(view.getTag(R.id.message_row_id))) return null;
            int epoch = loadEpoch;
            return () -> {
                if (listView != null && listView.getChildAdapterPosition(view) == position) markRead(channel, epoch);
            };
        }, (view, position, avatar, gestures) -> {
            if (showsFailureRow() || position < 0 || position >= channels.size()) return false;
            ChatChannel channel = channels.get(position);
            if (!Long.valueOf(channel.getId()).equals(view.getTag(R.id.message_row_id)) || !currentChannel(channel, loadEpoch)) return false;
            return gestures.show(view, avatar ? ChatChannelFragment.forChannel(channel.getId(), ChatRows.title(channel)) : null,
                    menu -> fillChannelMenu(menu, channel));
        });
        LinearLayoutManager manager = new LinearLayoutManager(context);
        listView.setLayoutManager(manager);
        topScroll = new RecyclerAnimationScrollHelper(listView, manager);
        topScroll.isDialogs = true;
        topScroll.forceUseStableId = true;
        topScroll.setAnimationCallback(new RecyclerAnimationScrollHelper.AnimationCallback() {
            @Override
            public void onEndAnimation() {
                if (listView != null) listView.setVerticalScrollBarEnabled(false);
            }
        });
        listView.setAdapter(new ChannelAdapter());
        DiscourseRows.enableRowActions(listView, true);
        progressView = new FlickerLoadingView(context);
        progressView.setViewType(FlickerLoadingView.DIALOG_CELL_TYPE);
        progressView.setVisibility(View.GONE);
        listView.setEmptyView(progressView);
        listView.setAnimateEmptyView(true, RecyclerListView.EMPTY_VIEW_ANIMATION_TYPE_ALPHA);
        listView.setVerticalScrollBarEnabled(false);
        // The list reaches the bottom of the window and its rows scroll behind the main-tab strip
        // and the message center's capsule; the last row stays reachable above the strip, and the
        // first below the capsule, through the padding. A list that clipped at its padding would
        // cut every row at the band's edge instead.
        listView.setClipToPadding(false);
        checkUi_listPadding();
        listView.setOnItemClickListener((view, position) -> {
            if (view instanceof org.telegram.ui.Cells.TextSettingsCell) {
                if (tail == PageTail.RETRY && position == channels.size()) loadPage();
            } else if (showsFailureRow()) {
                onStateAction();
            } else if (view instanceof DialogCell && position >= 0 && position < channels.size()) {
                open(channels.get(position));
            }
        });
        listView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                recyclerView.post(() -> {
                    if (recyclerView == listView && fragmentView != null) loadNextPageIfNeeded();
                });
            }
        });

        FrameLayout page = new FrameLayout(context);
        page.addView(progressView);
        page.addView(listView);
        fragmentView = page;
        // The page takes its own window insets: presented on its own the shell wires this for the
        // fragment, but hosted as a page of the message center it is this listener that hands it its
        // insets (NotificationsFragment wires the very same one for the same reason).
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(fragmentView, this::onInsetsInternal);
        updateColors();
        container = NativeDo.container(getParentActivity());
        stateUi = null;
        lastSessionState = container.getSessionCoordinator().getSessionState().getValue();
        observeSession();
        if (lastSessionState instanceof AppSessionState.Authenticated) {
            loadPage();
        }
        return fragmentView;
    }

    @Override
    public void clearViews() {
        releaseList();
        stopSessionObservation();
        loadEpoch++;
        loading = false;
        tail = PageTail.NONE;
        super.clearViews();
    }

    @Override
    public void onFragmentDestroy() {
        NotificationCenter.getGlobalInstance().removeObserver(themeObserver, NotificationCenter.didSetNewTheme);
        NotificationCenter.getGlobalInstance().removeObserver(themeObserver, NotificationCenter.needSetDayNightTheme);
        stopSessionObservation();
        closeLiveList();
        loadEpoch++;
        releaseList();
        super.onFragmentDestroy();
    }

    private void releaseList() {
        if (topScroll != null) topScroll.cancel();
        if (listView != null) listView.setEmptyView(null);
        topScroll = null;
        listView = null;
        progressView = null;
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

    private void onSessionState(AppSessionState state) {
        boolean identityChanged = !SessionUi.identity(lastSessionState).equals(SessionUi.identity(state));
        lastSessionState = state;
        if (identityChanged) {
            loadEpoch++;
            resetForReload();
        }
        if (state instanceof AppSessionState.Authenticated) {
            if (identityChanged) {
                stateUi = null;
                notifyRowsChanged();
                loadPage();
            }
        } else {
            stateUi = SessionUi.stateFor(state);
            failureMessageRes = 0;
            loading = false;
            notifyRowsChanged();
        }
    }

    private void resetForReload() {
        closeLiveList();
        channels.clear();
        avatars.clear();
        seenIds.clear();
        unreadById.clear();
        awaitingRow.clear();
        myChannelsRead = false;
        empty = false;
        loading = false;
        tail = PageTail.NONE;
        offset = 0;
        reachedTheEnd = false;
        failureMessageRes = 0;
    }

    /** Whether the list is showing a state row instead of channels: a session state or a load failure. */
    private boolean showsFailureRow() {
        return stateUi != null || failureMessageRes != 0;
    }

    private void onStateAction() {
        if (stateUi != null) {
            SessionUiAction action = SessionUi.action(stateUi);
            if (action == SessionUiAction.Retry) {
                retryAfterFailure();
                return;
            }
            openRecovery(action == SessionUiAction.OpenVerification);
            return;
        }
        if (failureMessageRes != 0) {
            retryAfterFailure();
        }
    }

    /**
     * Reads the list again from the first page after a failure. The failed page left nothing behind,
     * so the next read starts from the start rather than merging into a half-read list.
     */
    private void retryAfterFailure() {
        stateUi = null;
        resetForReload();
        notifyRowsChanged();
        loadPage();
    }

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

    private void onRecoveryCompleted(String identityAtStart) {
        if (container == null) {
            return;
        }
        AppSessionState now = container.getSessionCoordinator().getSessionState().getValue();
        if (!SessionUi.identity(now).equals(identityAtStart)) {
            return;
        }
        lastSessionState = now;
        loadEpoch++;
        stateUi = null;
        resetForReload();
        notifyRowsChanged();
        loadPage();
    }

    /** Re-reads the list from the first page; a refresh never merges into a stale page. */
    private void refresh() {
        loadEpoch++;
        stateUi = null;
        resetForReload();
        notifyRowsChanged();
        loadPage();
    }

    /** A row's actions, as Telegram's chat list offers them: only what this row's own data supports. */
    private boolean currentChannel(ChatChannel channel, int epoch) {
        int index = indexOfChannel(channel.getId());
        return epoch == loadEpoch && index >= 0 && channels.get(index) == channel
                && lastSessionState instanceof AppSessionState.Authenticated
                && SessionUi.identity(lastSessionState).equals(SessionUi.identity(container.getSessionCoordinator().getSessionState().getValue()));
    }

    private boolean canMarkRead(ChatChannel channel) {
        Integer unread = unreadById.get(channel.getId());
        return unread != null && unread > 0 && channel.getLastMessage() != null && channel.isJoined();
    }

    private void fillChannelMenu(ItemOptions menu, ChatChannel channel) {
        int epoch = loadEpoch;
        if (canMarkRead(channel)) {
            menu.add(org.telegram.messenger.R.drawable.msg_markread, "标为已读", () -> markRead(channel, epoch));
        }
        if (channel.isJoined()) {
            boolean mute = !channel.getCurrentUserMembership().getMuted();
            menu.add(mute ? org.telegram.messenger.R.drawable.msg_mute : org.telegram.messenger.R.drawable.msg_unmute,
                    mute ? "静音" : "取消静音", () -> {
                        if (currentChannel(channel, epoch)) setMuted(channel, mute);
                    });
        }
        menu.add(org.telegram.messenger.R.drawable.msg_link, "复制链接", () -> {
            if (AndroidUtilities.addToClipboard(container.getBaseUrl() + "chat/c/-/" + channel.getId())) {
                org.telegram.ui.Components.BulletinFactory.of(this).createCopyLinkBulletin().show();
            }
        });
    }

    private void markRead(ChatChannel channel, int epoch) {
        if (!currentChannel(channel, epoch) || !canMarkRead(channel)) return;
        ChatLoader.markRead(container, channel.getId(), channel.getLastMessage().getId(), () -> {
            if (epoch == loadEpoch) {
                // A message that arrived meanwhile is still unread; the site's tracking push has its count.
                int index = indexOfChannel(channel.getId());
                if (index >= 0 && channels.get(index).getLastMessage() != null
                        && channels.get(index).getLastMessage().getId() == channel.getLastMessage().getId()) {
                    unreadById.put(channel.getId(), 0);
                    notifyRowChanged(index);
                }
            }
            return kotlin.Unit.INSTANCE;
        }, error -> onMenuWriteFailed(epoch));
    }

    private void setMuted(ChatChannel channel, boolean mute) {
        final int epoch = loadEpoch;
        ChatLoader.INSTANCE.mute(container, channel.getId(), mute, membership -> {
            int index = epoch == loadEpoch ? indexOfChannel(channel.getId()) : -1;
            if (index >= 0) {
                channels.set(index, ChatRows.withMembership(channels.get(index), membership));
                notifyRowChanged(index);
                if (getParentActivity() != null) {
                    org.telegram.ui.Components.BulletinFactory.of(this).createSimpleBulletin(
                            mute ? org.telegram.messenger.R.raw.ic_mute : org.telegram.messenger.R.raw.ic_unmute,
                            mute ? "已静音" : "已取消静音").show();
                }
            }
            return kotlin.Unit.INSTANCE;
        }, error -> onMenuWriteFailed(epoch));
    }

    private kotlin.Unit onMenuWriteFailed(int epoch) {
        if (epoch == loadEpoch && getParentActivity() != null) {
            org.telegram.ui.Components.BulletinFactory.of(this).createErrorBulletin("设置失败，请重试").show();
        }
        return kotlin.Unit.INSTANCE;
    }

    private void open(ChatChannel channel) {
        if (getParentActivity() == null) {
            return;
        }
        presentFragment(ChatChannelFragment.forChannel(channel.getId(), ChatRows.title(channel)));
    }

    private void loadPage() {
        if (container == null || loading || reachedTheEnd) {
            return;
        }
        if (!(lastSessionState instanceof AppSessionState.Authenticated)) {
            return;
        }
        loading = true;
        final int epoch = loadEpoch;
        if (myChannelsRead) {
            loadPublicPage(epoch);
            return;
        }
        ChatLoader.INSTANCE.myChannels(container, mine -> {
            if (epoch != loadEpoch) {
                return kotlin.Unit.INSTANCE;
            }
            myChannelsRead = true;
            startLiveList(mine.getNewChannelBusLastId(), mine.getUserTrackingBusLastId());
            for (ChatChannel channel : mine.getPublicChannels()) {
                awaitingRow.put(channel.getId(), channel);
                unreadById.put(channel.getId(), channel.getUnreadCount());
                liveList.watchChannel(channel.getId(), channel.getNewMessagesBusLastId());
            }
            for (ChatChannel channel : mine.getDirectMessages()) {
                unreadById.put(channel.getId(), channel.getUnreadCount());
                liveList.watchChannel(channel.getId(), channel.getNewMessagesBusLastId());
                if (seenIds.add(channel.getId())) {
                    channels.add(channel);
                    avatars.add(avatar(channel));
                }
            }
            loadPublicPage(epoch);
            return kotlin.Unit.INSTANCE;
        }, error -> {
            if (epoch != loadEpoch) {
                return kotlin.Unit.INSTANCE;
            }
            // The public channels do not depend on it: the list goes on without direct messages.
            FileLog.e("my chat channels failed: " + error.getClass().getSimpleName());
            myChannelsRead = true;
            loadPublicPage(epoch);
            return kotlin.Unit.INSTANCE;
        });
    }

    private void loadPublicPage(int epoch) {
        final int asked = offset;
        if (!channels.isEmpty()) {
            tail = PageTail.LOADING;
            notifyRowsChanged();
        }
        ChatLoader.INSTANCE.channels(container, asked, loaded -> {
            if (epoch != loadEpoch) {
                return kotlin.Unit.INSTANCE;
            }
            loading = false;
            tail = PageTail.NONE;
            stateUi = null;
            failureMessageRes = 0;
            offset = asked + CHANNELS_PAGE;
            int added = 0;
            for (ChatChannel channel : loaded.getChannels()) {
                if (seenIds.add(channel.getId())) {
                    ChatChannel followed = awaitingRow.remove(channel.getId());
                    channels.add(followed == null ? channel : ChatRows.withNewerMessageOf(channel, followed));
                    avatars.add(avatar(channel));
                    added++;
                }
            }
            // The site sends its own `load_more_url` cursor on every page, so the end of the list is
            // a page that brought nothing new; a site that omits the cursor ends it just the same,
            // and one that repeats a page cannot loop.
            reachedTheEnd = added == 0 || loaded.getLoadMoreUrl() == null;
            empty = channels.isEmpty();
            notifyRowsChanged();
            fetchAvatars();
            return kotlin.Unit.INSTANCE;
        }, error -> {
            if (epoch != loadEpoch) {
                return kotlin.Unit.INSTANCE;
            }
            loading = false;
            tail = channels.isEmpty() ? PageTail.NONE : PageTail.RETRY;
            // Decoder exceptions can include response excerpts; log only the failure category.
            FileLog.e("chat channels failed: " + error.getClass().getSimpleName());
            if (channels.isEmpty()) {
                // A site without the chat API, or an answer that is not channel data, is not a
                // session state: naming it keeps the reader - and a later report - from reading a
                // generic outage into what the site actually answered.
                if (error instanceof ChatChannelsUnavailableException) {
                    failureMessageRes = R.string.chat_channels_unavailable;
                } else if (error instanceof ChatChannelsMalformedException) {
                    failureMessageRes = R.string.chat_channels_malformed;
                } else {
                    stateUi = SessionUi.stateForLoadFailure(error);
                }
            }
            notifyRowsChanged();
            return kotlin.Unit.INSTANCE;
        });
    }

    private void loadNextPageIfNeeded() {
        if (tail != PageTail.NONE || listView == null || listView.getAdapter() == null
                || channels.isEmpty() || reachedTheEnd) {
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

    private TLRPC.User avatar(ChatChannel channel) {
        ChatUser person = channel.isDirectMessage() ? ChatRows.avatarUser(channel) : null;
        String username = person != null ? person.getUsername() : channel.getSlug();
        if (username == null || username.isEmpty()) {
            username = channel.getTitle();
        }
        return DiscourseAvatars.INSTANCE.user(
                username,
                ChatRows.title(channel),
                avatarTemplate(channel),
                container.getBaseUrl());
    }

    private static String avatarTemplate(ChatChannel channel) {
        ChatUser user = ChatRows.avatarUser(channel);
        String template = user == null ? null : user.getAvatarTemplate();
        return template == null ? "" : template;
    }

    private void fetchAvatars() {
        for (int index = 0; index < avatars.size(); index++) {
            final TLRPC.User user = avatars.get(index);
            String template = index < channels.size() ? avatarTemplate(channels.get(index)) : "";
            String url = DiscourseAvatars.INSTANCE.url(
                    template, container.getBaseUrl(), DiscourseAvatars.DEFAULT_SIZE);
            if (url == null || DiscourseAvatars.INSTANCE.isCached(avatars.get(index))) {
                continue;
            }
            final String avatarUrl = url;
            io.github.baba983.nativedo.topic.DiscourseLoader.INSTANCE.cacheAvatar(
                    container, avatarUrl, avatars.get(index), () -> {
                        // A live arrival may have moved the row since the fetch began.
                        int at = avatars.indexOf(user);
                        if (at >= 0 && listView != null && listView.getAdapter() != null) {
                            listView.getAdapter().notifyItemChanged(at);
                        }
                        return kotlin.Unit.INSTANCE;
                    });
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Live updates
    // ---------------------------------------------------------------------------------------------

    private void startLiveList(Long newChannelLastId, Long trackingLastId) {
        closeLiveList();
        final int epoch = loadEpoch;
        liveList = new ChatListStateHolder(container.getMessageBusSession(), event -> {
            if (epoch == loadEpoch) {
                applyLiveEvent(event);
            }
        });
        liveList.watchList(newChannelLastId, trackingLastId);
    }

    private void closeLiveList() {
        if (liveList != null) {
            liveList.close();
            liveList = null;
        }
    }

    /**
     * One change the site published: a message moves its row's preview and, from someone else,
     * adds to its unread count, and a direct message with news rises to the top as Telegram's
     * list does; a read anywhere sets the counts the site now has; a new conversation opens at the
     * top. Public channels keep the site's own order.
     */
    private void applyLiveEvent(ChatListEvent event) {
        if (event instanceof ChatListEvent.Tracking) {
            ChatListEvent.Tracking tracking = (ChatListEvent.Tracking) event;
            long id = tracking.getUpdate().getChannelId();
            unreadById.put(id, tracking.getUpdate().getUnreadCount());
            notifyRowChanged(indexOfChannel(id));
        } else if (event instanceof ChatListEvent.NewMessage) {
            applyNewMessage((ChatListEvent.NewMessage) event);
        } else if (event instanceof ChatListEvent.NewChannel) {
            ChatChannel channel = ((ChatListEvent.NewChannel) event).getChannel();
            if (!channel.isDirectMessage() || !seenIds.add(channel.getId())) {
                return;
            }
            liveList.watchChannel(channel.getId(), channel.getNewMessagesBusLastId());
            // The site's own sidebar counts a conversation the reader has not opened yet as unread.
            boolean following = channel.getCurrentUserMembership() != null
                    && channel.getCurrentUserMembership().getFollowing();
            unreadById.put(channel.getId(), following ? 0 : 1);
            insertAtTop(channel, avatar(channel));
            fetchAvatars();
        }
    }

    private void applyNewMessage(ChatListEvent.NewMessage event) {
        int index = indexOfChannel(event.getChannelId());
        ChatChannel before = index >= 0 ? channels.get(index) : awaitingRow.get(event.getChannelId());
        if (before == null) {
            return;
        }
        ChatChannel after = ChatRows.withLastMessage(before, event.getMessage());
        if (after == before) {
            return;
        }
        if (!event.getFromReader()) {
            Integer unread = unreadById.get(before.getId());
            unreadById.put(before.getId(), (unread == null ? 0 : unread) + 1);
        }
        if (index < 0) {
            awaitingRow.put(before.getId(), after);
            return;
        }
        if (before.isDirectMessage() && index > 0) {
            channels.remove(index);
            channels.add(0, after);
            avatars.add(0, avatars.remove(index));
            if (listView != null && listView.getAdapter() != null && !showsFailureRow()) {
                listView.getAdapter().notifyItemMoved(index, 0);
            }
            notifyRowChanged(0);
            return;
        }
        channels.set(index, after);
        notifyRowChanged(index);
    }

    private void insertAtTop(ChatChannel channel, TLRPC.User avatar) {
        channels.add(0, channel);
        avatars.add(0, avatar);
        if (empty) {
            empty = false;
            notifyRowsChanged();
            return;
        }
        if (listView != null && listView.getAdapter() != null && !showsFailureRow()) {
            listView.getAdapter().notifyItemInserted(0);
        }
    }

    private int indexOfChannel(long id) {
        for (int index = 0; index < channels.size(); index++) {
            if (channels.get(index).getId() == id) {
                return index;
            }
        }
        return -1;
    }

    private void notifyRowChanged(int index) {
        if (index >= 0 && listView != null && listView.getAdapter() != null && !showsFailureRow()) {
            listView.getAdapter().notifyItemChanged(index);
        }
    }

    private void notifyRowsChanged() {
        if (listView != null && listView.getAdapter() != null) {
            listView.getAdapter().notifyDataSetChanged();
        }
    }

    private void updateColors() {
        if (fragmentView != null) fragmentView.setBackgroundColor(getThemedColor(Theme.key_windowBackgroundWhite));
        if (actionBar != null) {
            actionBar.setBackgroundColor(getThemedColor(Theme.key_actionBarDefault));
            actionBar.setTitleColor(getThemedColor(Theme.key_actionBarDefaultTitle));
            actionBar.setSubtitleColor(getThemedColor(Theme.key_actionBarDefaultSubtitle));
            actionBar.setItemsColor(getThemedColor(Theme.key_actionBarDefaultIcon), false);
            actionBar.updateColors();
        }
        notifyRowsChanged();
    }

    @Override
    public void onInsets(int left, int top, int right, int bottom) {
        navigationBarHeight = bottom;
        checkUi_listPadding();
    }

    /**
     * The message center's title bar and capsule, in pixels: the band its pages sit under.
     *
     * <p>The value can arrive before this page has views - the host measures its bar and strip once
     * and hands the number over, which may happen before the page is built - so it is stored and
     * applied whenever the list is padded, rather than only to the list that exists at the call. It
     * replaces the previous measurement instead of adding to it, so a bar that changes height moves
     * the band rather than stacking a second one.</p>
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

    private void checkUi_listPadding() {
        if (listView != null) {
            listView.setPadding(0, AndroidUtilities.dp(4) + messageCenterTopInset, 0,
                    AndroidUtilities.dp(4) + navigationBarHeight + additionNavigationBarHeight);
            progressView.setPaddingTop(listView.getPaddingTop());
        }
    }

    @Override
    public void onParentScrollToTop() {
        if (listView != null && !listView.fastScrollAnimationRunning && listView.canScrollVertically(-1)) {
            listView.stopScroll();
            if (listView.getItemAnimator() != null) listView.getItemAnimator().endAnimations();
            topScroll.setScrollDirection(RecyclerAnimationScrollHelper.SCROLL_DIRECTION_UP);
            topScroll.scrollToPosition(0, 0, false, true);
        }
    }

    /**
     * The message center's own bar menu, hung from the view its title bar hands over: the one action
     * this page keeps - read the channels again - reached from the center since the page draws no
     * bar of its own.
     */
    @Override
    public void showMessageCenterOptions(View anchor) {
        if (anchor == null || getParentActivity() == null) {
            return;
        }
        ItemOptions io = ItemOptions.makeOptions(this, anchor);
        io.setColors(getThemedColor(Theme.key_actionBarDefaultTitle), getThemedColor(Theme.key_actionBarDefaultTitle));
        io.setDimAlpha(0x08);
        io.add(org.telegram.messenger.R.drawable.msg_retry, "刷新", () -> refresh());
        io.show();
    }

    private class ChannelAdapter extends RecyclerListView.SelectionAdapter {

        @Override
        public long getItemId(int position) {
            return getItemViewType(position) == TYPE_CHANNEL ? channels.get(position).getId() : RecyclerView.NO_ID;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Context context = parent.getContext();
            if (PageTail.isTail(viewType)) return PageTail.create(context, viewType, resourceProvider);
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
            if (holder.itemView instanceof TextInfoPrivacyCell) {
                String text = failureMessageRes != 0
                        ? holder.itemView.getContext().getString(failureMessageRes)
                        : stateUi != null
                                ? SessionUi.text(holder.itemView.getContext(), stateUi).toString()
                                : "还没有私聊或频道";
                ((TextInfoPrivacyCell) holder.itemView).setText(text);
                return;
            }
            ChatChannel channel = channels.get(position);
            DialogCell cell = (DialogCell) holder.itemView;
            DialogCell.CustomDialog row = ChatRows.channelRow(channel);
            Integer unread = unreadById.get(channel.getId());
            if (unread != null) {
                row.unread_count = unread;
            }
            DiscourseRows.bindDialog(cell, row);
            cell.setTag(R.id.message_row_id, channel.getId());
            TLRPC.User user = avatars.get(position);
            ImageLocation av = DiscourseAvatars.INSTANCE.imageLocation(user);
            if (av != null) {
                cell.avatarImage.setImage(av, "50_50", cell.avatarImage.getDrawable(), null, user, 0);
            }
        }

        @Override
        public int getItemViewType(int position) {
            if (showsFailureRow()) {
                return TYPE_STATE;
            }
            if (empty) return TYPE_NOTE;
            return position == channels.size() ? tail.type : TYPE_CHANNEL;
        }

        @Override
        public int getItemCount() {
            if (showsFailureRow()) {
                return 1;
            }
            return empty ? 1 : channels.size() + tail.count();
        }

        @Override
        public boolean isEnabled(RecyclerView.ViewHolder holder) {
            if (PageTail.isTail(holder.getItemViewType())) return holder.getItemViewType() == PageTail.RETRY.type;
            if (failureMessageRes != 0) {
                // Both channel-list failures are read again by tapping; neither opens a WebView.
                return true;
            }
            if (stateUi != null) {
                return SessionUi.hasAction(stateUi);
            }
            return !empty && !(holder.itemView instanceof TextInfoPrivacyCell);
        }
    }
}
