package io.github.baba983.nativedo.chat;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.content.Context;
import android.content.Intent;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.ChatMessageSharedResources;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.RichMessageLayout;
import org.telegram.messenger.browser.Browser;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_iv;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.SimpleTextView;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.ChatActionCell;
import org.telegram.ui.Cells.ChatMessageCell;
import org.telegram.ui.Cells.TextInfoPrivacyCell;
import org.telegram.ui.Components.ChatActivityEnterView;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerAnimationScrollHelper;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.SizeNotifierFrameLayout;
import org.telegram.ui.Components.chat.ChatInputViewsContainer;
import org.telegram.ui.Components.inset.WindowInsetsStateHolder;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.github.baba983.nativedo.R;
import io.github.baba983.nativedo.app.GlassPanelHost;
import io.github.baba983.nativedo.app.NativeDo;
import io.github.baba983.nativedo.auth.LoginWebViewFragment;
import io.github.baba983.nativedo.core.di.AppContainer;
import io.github.baba983.nativedo.core.messagebus.ChatChannelStateHolder;
import io.github.baba983.nativedo.core.messagebus.ChatLiveEvent;
import io.github.baba983.nativedo.core.messagebus.MessageBusClient;
import io.github.baba983.nativedo.core.model.ChatChannel;
import io.github.baba983.nativedo.core.model.ChatUser;
import io.github.baba983.nativedo.core.model.ChatMessage;
import io.github.baba983.nativedo.feature.chat.data.ChatOutgoing;
import io.github.baba983.nativedo.core.model.ChatMessagePage;
import io.github.baba983.nativedo.core.presence.TypingPresenceController;
import io.github.baba983.nativedo.core.session.AppSessionState;
import io.github.baba983.nativedo.core.session.SessionSnapshot;
import io.github.baba983.nativedo.feature.chat.data.ChatAttachmentState;
import io.github.baba983.nativedo.feature.chat.data.ChatAttachmentStaging;
import io.github.baba983.nativedo.feature.chat.data.StagedChatAttachment;
import io.github.baba983.nativedo.hooks.NativeDoHooks;
import io.github.baba983.nativedo.profile.ProfileFragment;
import io.github.baba983.nativedo.sessionui.SessionUi;
import io.github.baba983.nativedo.sessionui.SessionUiAction;
import io.github.baba983.nativedo.sessionui.SessionUiState;
import io.github.baba983.nativedo.topic.DiscourseAttachSheet;
import io.github.baba983.nativedo.topic.ArticlePhotoViewer;
import io.github.baba983.nativedo.topic.RichCellDelegate;
import io.github.baba983.nativedo.topic.DiscourseReplyPanel;
import io.github.baba983.nativedo.topic.DiscoursePostBody;
import org.telegram.ui.Cells.TextSelectionHelper;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.ItemOptions;
import io.github.baba983.nativedo.topic.DiscourseAvatars;
import io.github.baba983.nativedo.topic.DiscourseComposerDelegate;
import io.github.baba983.nativedo.topic.DiscourseComposerMarkdown;
import io.github.baba983.nativedo.topic.DiscourseComposerTools;
import io.github.baba983.nativedo.topic.ComposerVoiceController;
import io.github.baba983.nativedo.topic.DiscourseImageBridge;
import io.github.baba983.nativedo.topic.DiscourseLoader;
import io.github.baba983.nativedo.topic.DiscourseRows;
import io.github.baba983.nativedo.topic.ForumGallery;
import io.github.baba983.nativedo.topic.LoadedDays;
import io.github.baba983.nativedo.topic.PostImage;
import io.github.baba983.nativedo.topic.PostListView;
import io.github.baba983.nativedo.topic.PostMediaCell;
import io.github.baba983.nativedo.topic.SiteTextSelection;
import io.github.baba983.nativedo.topic.PostVideo;
import io.github.baba983.nativedo.topic.PreparedPostBody;
import io.github.baba983.nativedo.topic.TopicFragment;
import io.github.baba983.nativedo.topic.TypingDotsSubtitle;

/**
 * One public linux.do chat channel: its conversation, drawn the way a chat draws one.
 *
 * <p>Every message is an upstream {@link ChatMessageCell} over the shared post->bubble bridge
 * ({@link DiscourseRows#postMessage}), and the composer is upstream's own
 * {@link ChatActivityEnterView} in its floating {@link ChatInputViewsContainer} island - the same
 * field a topic reply uses - so this client's conversation reads and writes like the rest of the
 * app instead of a homegrown bubble list. The list itself is the topic list's own
 * {@link PostListView}, which draws the author's avatar under a run of messages and answers a
 * leftward swipe with a reply target.</p>
 *
 * <p>States that are not a conversation are said out loud rather than hidden: a channel the reader
 * has not joined carries a join row (and no composer), a channel that is read-only or closed says
 * so and hides the composer, and a read that failed is its own state with a retry - a challenge or a
 * lost session opens the login WebView, an outage simply asks again.</p>
 */
public class ChatChannelFragment extends BaseFragment implements ForumGallery.Host {

    private static final String ARG_CHANNEL_ID = "chat_channel_id";
    private static final String ARG_CHANNEL_TITLE = "chat_channel_title";
    private static final String ARG_MESSAGE_ID = "chat_message_id";
    private static final String ARG_ANCHOR = "chat_anchor";
    private static final String ARG_TOP = "chat_anchor_top";

    private static final int TYPE_MESSAGE = 0;
    private static final int TYPE_NOTE = 1;
    /** A session state row: the state and the tap that acts on it. */
    private static final int TYPE_STATE = 2;
    private static final int TYPE_DATE = 3;
    private static final int TYPE_UNREAD = 4;
    private final ArrayList<Integer> messageRows = new ArrayList<>();

    private static final int LOAD_OLDER_THRESHOLD = 4;

    /** The system picker's own request code; the chat screen never shares it with a topic. */
    private static final int PICK_ATTACHMENT_REQUEST = 0x4e48;
    private final CellDelegate cellDelegate = new CellDelegate();

    /** A chat message carries a few files, not a gallery: the band stays readable and bounded. */
    private static final int MAX_STAGED_ATTACHMENTS = 4;

    /** The header's overflow capsule; its rows are the channel's actions. */
    private static final int MENU_ITEM_MORE = 1;
    /** The overflow's reload row: read the newest window again. */
    private static final int MENU_ITEM_REFRESH = 2;
    private final io.github.baba983.nativedo.topic.MessageSelection picks =
            new io.github.baba983.nativedo.topic.MessageSelection(this, this::pickableId, this::textOfPicked);
    /** The day a date-pill tap is still paging back to, or 0. */
    private int pendingJumpDay;

    private long channelId;
    private String channelTitle;
    private View previewMenu;
    private Runnable onPreviewExpanded;

    public void setPreviewMenu(View menu) {
        previewMenu = menu;
    }

    private AppContainer container;
    private ChatChannel channel;
    private SizeNotifierFrameLayout contentView;
    private PostListView listView;
    private RecyclerAnimationScrollHelper newestScroll;
    private ChatActivityEnterView composer;
    private ChatInputViewsContainer inputViews;
    private WindowInsetsStateHolder inputInsets;
    private GlassPanelHost glassHost;
    /** Upstream's top fade band, as TopicFragment draws it under the floating header. */
    private org.telegram.ui.Components.chat.layouts.ChatActivityFadeView fadeView;
    /** The floating header capsule: the channel's picture, name and status or typers. */
    private org.telegram.ui.Components.ChatAvatarContainer avatarContainer;
    private ChatMessageSharedResources sharedResources;

    private final List<ChatMessage> chatMessages = new ArrayList<>();
    private final List<MessageObject> bubbles = new ArrayList<>();
    private final List<PreparedPostBody> bodies = new ArrayList<>();
    private final HashMap<Long, TLRPC.User> users = new HashMap<>();
    private final java.util.HashSet<Long> seenIds = new java.util.HashSet<>();

    /** The message a swipe asked to answer, or null when the next message is a plain one. */
    private Long replyTargetId;
    /** The reader's own message the composer is revising (ChatActivity's edit mode), or null. */
    private ChatMessage editingMessage;
    private ChatActivityEnterView.SendButton editDone;
    /** Only for rebuilding the view. An edit never replaces the channel's saved reply draft. */
    private CharSequence detachedEdit;
    private int editStart, editEnd;
    /** The draft the composer held before an edit took the field; restored when the edit ends. */
    private CharSequence draftBeforeEdit;
    private DiscourseReplyPanel replyPanel;
    private SiteTextSelection selection;

    private boolean loading;
    private boolean loadingOlder;
    private boolean canLoadMorePast;
    /**
     * Newer messages exist past the window's end: a window read around an older message (a reply's
     * original) is not the live tail. Scrolling down pages forward, arrivals are counted rather than
     * appended after a gap, and nothing is credited as read until the tail is back.
     */
    private boolean canLoadMoreFuture;
    private boolean loadingNewer;
    /** The message a window being read around a target lands on, once it arrives. */
    private Long landOnMessageId;
    private io.github.baba983.nativedo.topic.AudioBar audioBar;
    /**
     * The message a reply jump came from (ChatActivity's {@code returnToMessageId}): the page-down
     * button returns there first, then goes to the newest.
     */
    private Long returnToMessageId;
    /** Arrivals counted below a window that is not the tail; a redelivery is not counted twice. */
    private final java.util.HashSet<Long> countedArrivals = new java.util.HashSet<>();
    private boolean sending;
    private boolean joining;
    private int loadEpoch;
    private int navigationBarHeight;

    /** The site's own emoji / @mention tools over the composer; null until the screen is built. */
    private DiscourseComposerTools composerTools;

    /**
     * The composer's own delegate, kept so the recording host can be bound to it (the delegate
     * carries upstream's microphone gesture in, see {@link DiscourseComposerDelegate}). Null until
     * the composer exists.
     */
    private DiscourseComposerDelegate composerDelegate;
    private TypingPresenceController typingController;
    private String typingSubtitle = "";
    /** Upstream's animated typing dots before the header's typing line, while it is shown. */
    private final TypingDotsSubtitle typingDots = new TypingDotsSubtitle(true);

    /**
     * The files the reader staged for the next message, in pick order, with the upload ids the site
     * accepted for them. A pick stages; only the composer's Send writes, and the accepted ids are
     * kept across a failed write so its retry never uploads the same file twice.
     */
    private final ChatAttachmentStaging stagedAttachments = new ChatAttachmentStaging();
    private DiscourseAttachSheet attachSheet;
    /** The staged-file band over the composer; null until the screen is built. */
    private ComposerAttachmentStrip attachmentStrip;
    /**
     * Upstream's column of floating round buttons over the composer; this chat uses its page-down
     * one. It is offered to a reader who is away from the newest message, carries the count of
     * messages that arrived meanwhile, and its tap goes to them.
     */
    private org.telegram.ui.Components.chat.layouts.ChatActivitySideControlsButtonsLayout pendingButtons;
    private org.telegram.ui.Components.chat.layouts.ChatActivityActionsButtonsLayout selectionActions;
    /** How many arrivals the reader has not seen yet. */
    private int pendingCount;
    private static final int PAGE_DOWN = org.telegram.ui.Components.chat.layouts.ChatActivitySideControlsButtonsLayout.BUTTON_PAGE_DOWN;

    /**
     * The chat's own floating date capsule: upstream's floating date view
     * (ChatActivity:7043-7100), a {@link ChatActionCell} whose text is the chat date the message at
     * the top of the viewport itself carries. It floats over the rows while the reader scrolls and
     * leaves once the scroll settles (ChatActivity:13604-13658). It is never a list row.
     */
    private ChatActionCell floatingDateView;
    private boolean dateAtEdge;
    /** ChatActivity's own floatingDateAnimation (13612-13624): one 150 ms alpha set, tag-guarded. */
    private AnimatorSet floatingDateAnimation;
    /**
     * Upstream hides the floating date from the list's own idle callback (6778-6782). That callback
     * is not guaranteed on every host, so the same fade is also armed by the scroll itself and goes
     * this many milliseconds after the last scroll event - the pause upstream puts in
     * {@code hideDateDelay} (13628/13656).
     */
    private static final int FLOATING_DATE_HIDE_DELAY_MS = 500;

    /** The deferred fade armed by a scroll; cancelled on idle and on destroy. */
    private final Runnable floatingDateHide = () -> {
        if (!isFinished) {
            hideFloatingDate();
        }
    };

    private SessionUiState stateUi;
    private AppSessionState lastSessionState;
    private kotlinx.coroutines.Job sessionObserver;
    private ChatChannelStateHolder liveHolder;
    /** The open message menu, so a departing screen can dismiss it. */
    private io.github.baba983.nativedo.topic.DiscourseReactionUi.Controller messageMenu;
    /**
     * The quick reactions a channel message's menu offers. A chat reaction is open to any emoji;
     * these are linux.do's own topic reactions that are standard emoji (its custom ones are
     * topic-only).
     */
    private static final java.util.List<String> CHANNEL_QUICK_REACTIONS = java.util.Arrays.asList(
            "heart", "+1", "laughing", "open_mouth", "clap", "confetti_ball", "hugs");

    private static io.github.baba983.nativedo.topic.DiscourseReactionUi.Action action(
            int icon, String label, Runnable run) {
        return new io.github.baba983.nativedo.topic.DiscourseReactionUi.Action(icon, label, run);
    }
    /** What a send holds while the composer is hidden for it; the field was emptied by the press. */
    private String sendingText;
    private final io.github.baba983.nativedo.feature.chat.data.ChatOutbox.Listener outgoingListener =
            this::onOutgoingSettled;
    /** Messages known to be a particular send of this reader's, so none stands for a second one. */
    private final java.util.HashSet<Long> confirmedIds = new java.util.HashSet<>();
    /**
     * The first message the reader had not read when the channel opened, which ChatActivity marks
     * with its "unread messages" bar. The opening cursor stays fixed even if this visit credits
     * the tail before a past page reveals the boundary.
     */
    private long firstUnreadId;
    private Long openingLastRead;
    /** Highest message already credited by this visit. */
    private long creditedId;
    private boolean creditAfterLayout;
    private io.github.baba983.nativedo.feature.chat.data.ChatDraftKey draftOwner;
    private final NotificationCenter.NotificationCenterDelegate themeObserver =
            (id, account, args) -> AndroidUtilities.runOnUIThread(this::updateColors);

    @Override
    public boolean onFragmentCreate() {
        NotificationCenter.getGlobalInstance().addObserver(themeObserver, NotificationCenter.didSetNewTheme);
        NotificationCenter.getGlobalInstance().addObserver(themeObserver, NotificationCenter.needSetDayNightTheme);
        return super.onFragmentCreate();
    }

    public ChatChannelFragment() {
        super();
    }

    public ChatChannelFragment(Bundle args) {
        super(args);
    }

    /** The conversation at one of its messages, or at its end for id 0. */
    public static ChatChannelFragment forMessage(long channelId, String title, long messageId) {
        ChatChannelFragment opened = forChannel(channelId, title);
        opened.arguments.putLong(ARG_MESSAGE_ID, messageId);
        return opened;
    }

    /** One public channel's conversation, opened from the channel list. */
    public static ChatChannelFragment forChannel(long channelId, String title) {
        Bundle args = new Bundle();
        args.putLong(ARG_CHANNEL_ID, channelId);
        args.putString(ARG_CHANNEL_TITLE, title);
        return new ChatChannelFragment(args);
    }

    public boolean isChannel(long id) {
        return id > 0 && channelId == id;
    }

    @Override
    protected View createView(Context context) {
        channelId = arguments == null ? 0L : arguments.getLong(ARG_CHANNEL_ID);
        channelTitle = arguments == null ? null : arguments.getString(ARG_CHANNEL_TITLE);
        container = NativeDo.container(getParentActivity());
        sharedResources = new ChatMessageSharedResources(context);

        // The chat header floats over the conversation the way the topic's does: the bar is kept
        // out of the container (ChatActivity:3678) and given to this screen's own frame, with no
        // background and the chat's own back arrow (3680-3686). Its actions live in the overflow
        // capsule, not as icons beside the title.
        actionBar.setAddToContainer(false);
        actionBar.setCastShadows(false);
        actionBar.setBackground(null);
        if (!inPreviewMode) actionBar.setBackButtonDrawable(new org.telegram.ui.ActionBar.BackDrawable(false));
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    if (onBackPressed(true)) finishFragment();
                } else if (!picks.onItemClick(id) && id == MENU_ITEM_REFRESH) {
                    if (!sending && !joining) loadMessages(null, null, true);
                }
            }
        });
        org.telegram.ui.ActionBar.ActionBarMenu menu = actionBar.createMenu();
        if (inPreviewMode) menu.setVisibility(View.GONE);
        org.telegram.ui.ActionBar.ActionBarMenuItem overflow =
                menu.addItem(MENU_ITEM_MORE, org.telegram.messenger.R.drawable.ic_ab_other);
        overflow.setContentDescription("更多");
        overflow.addSubItem(MENU_ITEM_REFRESH, org.telegram.messenger.R.drawable.msg_retry, "刷新");

        contentView = new SizeNotifierFrameLayout(context) {
            @Override
            public int measureKeyboardHeight() {
                return keyboardHeight = inputInsets == null ? 0
                        : inputInsets.getInsets(WindowInsetsCompat.Type.ime()).bottom;
            }

            @Override
            protected void onLayout(boolean changed, int l, int t, int r, int b) {
                super.onLayout(changed, l, t, r, b);
                if (composerTools != null) composerTools.layoutRecordingControls(this);
            }

            private float previewX, previewY;
            private boolean previewTap;

            @Override
            public boolean dispatchTouchEvent(android.view.MotionEvent event) {
                if (inPreviewMode) {
                    // As in TopicFragment, scroll the list without dispatching to its cells.
                    listView.onTouchEvent(event);
                    if (event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                        previewX = event.getX();
                        previewY = event.getY();
                        previewTap = inMenuMode;
                    } else if (event.getPointerCount() > 1 || event.getActionMasked() == android.view.MotionEvent.ACTION_CANCEL
                            || Math.hypot(event.getX() - previewX, event.getY() - previewY) >= AndroidUtilities.dp(6)) {
                        previewTap = false;
                    } else if (previewTap && event.getActionMasked() == android.view.MotionEvent.ACTION_UP
                            && event.getEventTime() - event.getDownTime() <= android.view.ViewConfiguration.getTapTimeout()) {
                        performClick();
                    }
                    return true;
                }
                if (selection.isInSelectionMode() && selection.getOverlayView(getContext()).checkOnTap(event)) {
                    event.setAction(android.view.MotionEvent.ACTION_CANCEL);
                }
                return super.dispatchTouchEvent(event);
            }

            // ChatActivityFragmentView (17652-17660): the bar floats over the posts, so the
            // wallpaper starts at the top of the screen instead of below a bar and status bar.
            @Override
            protected boolean isActionBarVisible() {
                return false;
            }

            @Override
            protected boolean isStatusBarVisible() {
                return false;
            }

            @Override
            protected boolean drawChild(android.graphics.Canvas canvas, View child, long drawingTime) {
                return DiscourseReplyPanel.drawInBackground(this, child) && super.drawChild(canvas, child, drawingTime);
            }

            @Override
            protected void dispatchDraw(android.graphics.Canvas canvas) {
                // The capsules' blur source records the post list before the frame draws its
                // children (TopicFragment's own wiring): without it the header glass samples a
                // stale frame and reads as flat tint instead of blurred posts.
                if (glassHost != null) {
                    glassHost.record();
                }
                super.dispatchDraw(canvas);
            }
        };
        // The posts sit on the chat wallpaper, as ChatActivity draws them (updateBackground
        // 44180-44191): the frame is background-gray first, then the wallpaper drawable is
        // set below once the glass host exists, so the fade band and the capsules sample the
        // same backdrop the rows do instead of a flat gray plate.
        contentView.setBackgroundColor(getThemedColor(Theme.key_windowBackgroundGray));

        listView = new PostListView(context);
        selection = new SiteTextSelection(this, this::messageLink, null) {
            @Override protected boolean canShowQuote() {
                return getSelectedCell() != null && canQuoteMessage(getSelectedCell().getMessageObject());
            }

            @Override protected void onQuoteClick(MessageObject message, int start, int end, CharSequence text) {
                if (!canShowQuote() || android.text.TextUtils.isEmpty(text)) return;
                clear(true);
                picks.clear();
                replyPanel.insertQuote(message, start, end, formatQuote(message, text.toString()));
                replyTo(message);
            }
        };
        selection.setParentView(listView);
        listView.setTextSelectionHelper(selection);
        selection.setCallback(new TextSelectionHelper.Callback() {
            @Override public void onStateChanged(boolean selected) {
                if (selected) listView.cancelSlidingView();
                updatePendingVisibility();
            }

            @Override public void onTextCopied() {
                picks.clear();
            }
        });
        newestScroll = listView.scrollHelper;
        newestScroll.forceUseStableId = true;
        newestScroll.setAnimationCallback(new RecyclerAnimationScrollHelper.AnimationCallback() {
            @Override
            public void onEndAnimation() {
                if (listView != null) listView.setVerticalScrollBarEnabled(false);
            }
        });
        listView.setAdapter(new MessageAdapter());
        listView.setAvatarSource(senderId -> users.get(senderId));
        listView.addOnLayoutChangeListener((view, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            updateFloatingDate(false);
            if (creditAfterLayout && view == listView && b - t > view.getPaddingTop() + view.getPaddingBottom()) {
                creditAfterLayout = false;
                markNewestReadIfSeen();
            }
        });
        listView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                // ChatActivity:6778-6782: the scroll has settled, so the floating date goes (and any
                // settle-timer it armed is dropped).
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    selection.stopScrolling();
                    AndroidUtilities.cancelRunOnUIThread(floatingDateHide);
                    hideFloatingDate();
                }
            }

            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                selection.onParentScrolled();
                if (glassHost != null) {
                    glassHost.invalidateAttachedViews();
                }
                loadOlderIfNeeded();
                loadNewerIfNeeded();
                if (dy > 0 && returnToMessageId != null && recyclerView.getLayoutManager() instanceof LinearLayoutManager manager) {
                    int first = messageIndex(firstMessagePosition(manager));
                    if (first >= 0 && chatMessages.get(first).getId() > returnToMessageId) returnToMessageId = null;
                }
                // Reaching the newest is what makes the arrivals seen; the count and its button go.
                if (isAtBottom() && !canLoadMoreFuture
                        && (pendingCount > 0 || returnToMessageId != null || firstUnreadId != 0 && creditedId == 0)) {
                    returnToMessageId = null;
                    clearPending();
                    markNewestReadIfSeen();
                }
                updatePendingVisibility();
                updateFloatingDate(dy != 0);
            }
        });
        contentView.addView(listView, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.TOP));
        // The screen's one glass source: the header capsules and the composer island both sample
        // it, so it is built before either (ChatActivity builds it before its views, 2620-2661).
        glassHost = new GlassPanelHost(listView, contentView);
        updateBackground();
        // The chat's fade band under the floating header (TopicFragment:1141-1145): the posts
        // scroll behind it and fade into the wallpaper tone at the top edge, so the glass
        // capsules read as capsules instead of tinted plates over sharp rows.
        fadeView = new org.telegram.ui.Components.chat.layouts.ChatActivityFadeView(context);
        fadeView.setup(glassHost.getWallpaperFactory());
        fadeView.setFadeHeightTop(AndroidUtilities.dp(48));
        fadeView.setFadeHeightBottom(AndroidUtilities.dp(48));
        contentView.addView(fadeView, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        // The chat's own floating date capsule (ChatActivity:7043-7100): a ChatActionCell whose
        // text is the chat date of the message at the top of the viewport. It is a child of the
        // screen's frame, not a list row - it floats under the header at the top centre, so it
        // consumes no row and can never reach the composer. The theme delegate keeps the night
        // capsule opaque, the same fix the topic list's own pill uses (TopicListFragment:3498).
        floatingDateView = new ChatActionCell(context, false, new DatePillThemeProvider()) {
            @Override
            public boolean isFloating() {
                return true;
            }

            @Override
            protected void onDraw(android.graphics.Canvas canvas) {
                canvas.save();
                canvas.clipRect(0, listView.getPaddingTop() - getY(), getWidth(), getHeight());
                super.onDraw(canvas);
                canvas.restore();
            }

            // ChatActivity:7090-7094: an alpha of zero is what takes the view out; the fade is the
            // only visibility state there is.
            @Override
            public void setAlpha(float alpha) {
                super.setAlpha(alpha);
                setVisibility(alpha > 0 ? View.VISIBLE : View.INVISIBLE);
            }
        };
        // ChatActivity:7260-7273: the pill jumps to the first message of the day it names.
        floatingDateView.setOnActionClickListener(v -> {
            if (floatingDateView.getAlpha() == 0 || picks.isActive()) return;
            jumpToDay(LoadedDays.midnight(floatingDateView.getCustomDate()));
        });
        floatingDateView.setAlpha(0.0f);
        floatingDateView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        floatingDateView.setInvalidateColors(true);
        contentView.addView(floatingDateView, LayoutHelper.createFrame(
                LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, 4, 0, 0));

        // The composer rides in upstream's floating island the way the reply box does.
        inputViews = new ChatInputViewsContainer(context);
        inputInsets = DiscourseComposerDelegate.installPageInsets(
                this, contentView, inputViews, () -> attachSheet, this::applyListPadding);
        org.telegram.ui.Components.blur3.drawable.color.BlurredBackgroundProvider inputProvider =
                DiscourseComposerDelegate.prepareIsland(inputViews, glassHost, resourceProvider);
        pendingButtons = new org.telegram.ui.Components.chat.layouts.ChatActivitySideControlsButtonsLayout(
                context, resourceProvider, inputProvider, glassHost.getFactory());
        pendingButtons.setClipChildren(false);
        pendingButtons.setOnClickListener((id, view) -> onPendingTap());
        contentView.addView(pendingButtons, LayoutHelper.createFrame(
                57, 300, Gravity.RIGHT | Gravity.BOTTOM));

        // ChatActivity:2397,7940. Keep the guard below the editor, RecordCircle and pause controls.
        // Local pause/resume can bypass needStartRecordAudio, so query the live lock on each down.
        View recordGuard = new View(context);
        recordGuard.setVisibility(View.GONE);
        recordGuard.setOnTouchListener((view, event) -> {
            if (event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                if (composer == null || !composer.isRecordLocked() || composerTools == null) return false;
                composerTools.confirmVoiceDiscard(true);
            }
            view.getParent().requestDisallowInterceptTouchEvent(true);
            return true;
        });
        contentView.addView(recordGuard, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        contentView.addView(inputViews, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        createComposer(contentView, recordGuard);
        // The site's own input tools over the composer: the linux.do emoji catalog, the @mention
        // panel and their Back/lifecycle - the same tools a topic reply and a new topic install.
        // A channel has no topic, so the tools are given a null topic (an @mention carries no
        // invented topic context).
        composerTools = new DiscourseComposerTools(
                this, container, composer, inputViews, inputInsets, glassHost, null, composerDelegate);
        selectionActions = picks.installActions(contentView, inputProvider, glassHost, v -> {
            MessageObject target = selectedReplyTarget();
            if (target == null || listView.hasTextSelection()) return;
            picks.clear();
            replyTo(target);
        });

        attachmentStrip = new ComposerAttachmentStrip(context, resourceProvider);
        attachmentStrip.setVisibility(View.GONE);
        attachmentStrip.setOnRemove(id -> {
            removeStagedAttachment(id);
            return kotlin.Unit.INSTANCE;
        });
        contentView.addView(attachmentStrip, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT,
                Gravity.BOTTOM, 0, 0, 0, 0));
        refreshAttachments();
        composerTools.installPreview(attachmentStrip, () -> null, this::applyListPadding);

        // The composer is offered only once the channel says the reader may write; it is hidden
        // until then rather than showing a field whose send the site would refuse.
        inputViews.setVisibility(View.GONE);

        // The chat's own header capsule: the channel's name, its status or the readers typing,
        // and its picture. It is the same ChatAvatarContainer the topic header uses, with the same
        // glass capsules for the back button and the overflow, floating over the conversation.
        avatarContainer = new org.telegram.ui.Components.ChatAvatarContainer(
                context, this, false, resourceProvider);
        picks.attach(listView, avatarContainer, position -> {
            int index = messageIndex(position);
            return index < 0 || index >= bubbles.size() ? null : bubbles.get(index);
        }, cell -> {
            int index = bubbles.indexOf(cell.getMessageObject());
            if (index < 0 || isOwn(chatMessages.get(index))) return;
            String reaction = io.github.baba983.nativedo.topic.DiscourseReactionUi.quickReaction(
                    cell.getContext(), container, CHANNEL_QUICK_REACTIONS);
            if (reaction == null) return;
            cell.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
            toggleReaction(cell.getMessageObject(), reaction);
        }, () -> {
            composerTools.setSelecting(picks.isActive());
            if (!picks.isActive() && listView.hasTextSelection()) selection.clear();
            updateComposerVisibility();
            updatePendingVisibility();
        });
        avatarContainer.setGlassMode();
        avatarContainer.setClipChildren(false);
        avatarContainer.setActionBar(actionBar);
        if (inPreviewMode) avatarContainer.setOccupyStatusBar(false);
        avatarContainer.getTitleTextView().setScrollNonFitText(true);
        bindCapsule(channelTitle, null);
        actionBar.setChatAvatarContainer(avatarContainer);
        actionBar.addView(avatarContainer, 0, org.telegram.ui.Components.LayoutHelper.createFrame(
                org.telegram.ui.Components.LayoutHelper.WRAP_CONTENT,
                org.telegram.ui.Components.LayoutHelper.MATCH_PARENT,
                Gravity.TOP | Gravity.LEFT, inPreviewMode ? 0 : 52, 0, 52, 0));
        actionBar.createMenu().bringToFront();
        actionBar.setupGlass(
                glassHost.getFactory(),
                org.telegram.ui.Components.blur3.drawable.color.impl.BlurredBackgroundProviderImpl
                        .topPanelChatActivity(resourceProvider));
        audioBar = new io.github.baba983.nativedo.topic.AudioBar(context, this, contentView, glassHost,
                () -> io.github.baba983.nativedo.topic.AudioBar.keepTop(listView, this::applyListPadding));
        contentView.addView(audioBar, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP));
        contentView.addView(actionBar);
        applyListPadding();

        replyPanel = new DiscourseReplyPanel(this, composer, resourceProvider, glassHost.getFactory(), () -> {
            clearReplyTarget();
            saveDraft();
        });
        contentView.addView(selection.getOverlayView(context));
        fragmentView = contentView;
        if (inPreviewMode) {
            listView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            if (inMenuMode) {
                contentView.setContentDescription("打开频道：" + (channelTitle == null ? "" : channelTitle));
                contentView.setOnClickListener(v -> {
                    if (inPreviewMode && parentLayout != null && parentLayout.getLastFragment() == this
                            && !parentLayout.checkTransitionAnimation() && !isRemovingFromStack()) parentLayout.expandPreviewFragment();
                });
            }
        }
        // The retry pill anchors above the composer island, the way ChatActivity's delegate does
        // (animated inset + island height + the bubble's own margins), not at the nav-bar inset
        // underneath it.
        org.telegram.ui.Components.Bulletin.addDelegate(this, new org.telegram.ui.Components.Bulletin.Delegate() {
            @Override
            public int getBottomOffset(int tag) {
                return bottomInputHeight();
            }

            @Override
            public boolean allowLayoutChanges() {
                return false;
            }
        });

        stateUi = null;
        AppSessionState current = container.getSessionCoordinator().getSessionState().getValue();
        // No session observer runs between clearViews and createView.
        if (lastSessionState != null && !SessionUi.identity(lastSessionState).equals(SessionUi.identity(current))) {
            forgetEdit();
            discardStagedAttachments();
            resetForReload();
        }
        lastSessionState = current;
        setDraftOwner(lastSessionState instanceof AppSessionState.Authenticated ? draftKey() : null);
        observeSession();
        restoreDraft();
        updateColors();
        if (lastSessionState instanceof AppSessionState.Authenticated) {
            loadChannel();
        }
        return fragmentView;
    }

    private void createComposer(SizeNotifierFrameLayout parent, View recordGuard) {
        ChatActivityEnterView view = new ChatActivityEnterView(
                getParentActivity(), parent, null, true, resourceProvider) {
            @Override
            protected void isRecordingStateChanged() {
                recordGuard.setVisibility(isRecordingAudioVideo() ? View.VISIBLE : View.GONE);
            }

            @Override
            public boolean sendMessage() {
                if (composer != this || picks.isActive()) return false;
                if (hasVoiceTake()) return super.sendMessage();
                if (editingMessage == null) {
                    boolean shownDialog = super.sendMessage();
                    // Run Telegram's queued field clear and delegate now, before another reply or
                    // edit can take over the composer during its 200 ms transition.
                    startMessageTransition();
                    return shownDialog;
                }
                // As in a topic edit, keep the field until acceptance. The ordinary delayed send
                // clears it and would turn a cancelled edit into a new message if Back won the race.
                send(getFieldText());
                return false;
            }

            @Override
            public void openRichEditorWithHtml(CharSequence before, String html, CharSequence after) {
                io.github.baba983.nativedo.topic.DiscourseRichText.pasteHtml(getEditField(), html);
            }

            @Override
            protected void onChangedIslandTotalHeight(float height) {
                if (inputViews != null) {
                    inputViews.setInputBubbleHeight(Math.max(height, AndroidUtilities.dp(44)));
                    applyListPadding();
                }
            }
        };
        composerDelegate = new SendDelegate();
        editDone = DiscourseComposerDelegate.installEditDone(view, resourceProvider, () -> editingMessage != null);
        composer = view;
        composerDelegate.bindEditor(view, inputViews, inputInsets, this::updateComposerActions, this::applyListPadding);
    }

    // ---------------------------------------------------------------------------------------------
    // Session / loading
    // ---------------------------------------------------------------------------------------------

    @Override
    public void saveSelfArgs(Bundle state) {
        if (draftOwner == null || channel == null) return;
        state.putLong(ARG_CHANNEL_ID, channelId);
        state.putString("site", draftOwner.getBaseUrl());
        state.putString("reader", draftOwner.getUsername());
        saveAnchor(state);
    }

    private void saveAnchor(Bundle state) {
        if (listView == null || (!canLoadMoreFuture && isAtBottom())) return;
        LinearLayoutManager manager = (LinearLayoutManager) listView.getLayoutManager();
        if (manager == null) return;
        int position = firstMessagePosition(manager);
        View row = manager.findViewByPosition(position);
        if (!(row instanceof ChatMessageCell cell)) return;
        int index = bubbles.indexOf(cell.getMessageObject());
        if (index < 0 || chatMessages.get(index).getId() <= 0) return;
        state.putLong(ARG_ANCHOR, chatMessages.get(index).getId());
        state.putInt(ARG_TOP, row.getTop() - listView.getPaddingTop());
    }

    @Override
    public void clearViews() {
        saveAnchor(arguments);
        saveDraft();
        if (editingMessage != null && composer != null) {
            var field = composer.getEditField();
            detachedEdit = new android.text.SpannableStringBuilder(field.getText());
            editStart = field.getSelectionStart();
            editEnd = field.getSelectionEnd();
        }
        stopSessionObservation();
        closeLiveHolder();
        stopTyping();
        // The previous view's completions will be ignored. Re-read permissions and the window;
        // never kick off another write when the new field appears.
        loadEpoch++;
        loading = loadingOlder = loadingNewer = joining = sending = false;
        sendingText = null;
        clearWindow();
        if (attachSheet != null) {
            attachSheet.dismissForHostRecreation();
            attachSheet = null;
        }
        releaseChannelViews();
        super.clearViews();
    }

    public void setOnPreviewExpanded(Runnable action) {
        onPreviewExpanded = action;
    }

    @Override
    public void setInPreviewMode(boolean value) {
        boolean expanding = inPreviewMode && !value;
        super.setInPreviewMode(value);
        if (!expanding || fragmentView == null) return;
        Runnable action = onPreviewExpanded;
        onPreviewExpanded = null;
        if (action != null) action.run();
        fragmentView.setElevation(0);
        if (previewMenu != null) {
            clearPreviewDismissal();
            AndroidUtilities.removeFromParent(previewMenu);
            previewMenu = null;
            fragmentView.setOnClickListener(null);
            fragmentView.setClickable(false);
            fragmentView.setContentDescription(null);
        }
        listView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        actionBar.setBackButtonDrawable(new org.telegram.ui.ActionBar.BackDrawable(false));
        actionBar.createMenu().setVisibility(View.VISIBLE);
        avatarContainer.setOccupyStatusBar(true);
        avatarContainer.setLayoutParams(LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, LayoutHelper.MATCH_PARENT,
                Gravity.TOP | Gravity.LEFT, 52, 0, 52, 0));
        updatePendingVisibility();
        if (lastSessionState instanceof AppSessionState.Authenticated) {
            setDraftOwner(draftKey());
            restoreDraft();
            placeOutgoing();
            rebuildBubbles(java.util.Collections.emptyMap());
            notifyRowsChanged();
            startLiveUpdates();
            startTyping();
            listView.post(this::markNewestReadIfSeen);
        }
        updateComposerVisibility();
    }

    private void clearPreviewDismissal() {
        if (previewMenu != null && fragmentView != null && fragmentView.getParent() instanceof View host) {
            host.setOnTouchListener(null);
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (previewMenu != null && previewMenu.getParent() instanceof View host) {
            host.setOnTouchListener((v, event) -> {
                if (event.getActionMasked() == android.view.MotionEvent.ACTION_UP) finishPreviewFragment();
                return true;
            });
        }
        if (contentView != null) contentView.onResume();
        if (attachSheet != null) attachSheet.onResume();
        if (composer != null) composer.onResume();
        if (composerTools != null) composerTools.onResume();
        updateColors();
        startLiveUpdates();
        if (typingController != null) typingController.resume();
        else startTyping();
    }

    @Override
    public void onPause() {
        clearPreviewDismissal();
        if (messageMenu != null) messageMenu.dismiss();
        if (attachSheet != null) attachSheet.onPause();
        cellDelegate.cancelLoading();
        saveDraft();
        closeLiveHolder();
        if (typingController != null) typingController.pause();
        typingSubtitle = "";
        updateTypingSubtitle();
        if (composerTools != null) composerTools.onPause();
        // A live capture or a playing take does not survive the screen going to the background: the
        // recorder is released and the playback stops. A finished take that has not been sent is
        // kept, so a transient pause does not throw away a message the reader just recorded.
        if (composer != null) composer.onPause();
        if (contentView != null) contentView.onPause();
        super.onPause();
    }

    @Override
    public boolean canBeginSlide() {
        return super.canBeginSlide() && !hasShownSheet() && !closeOpenMenuOverlay(false)
                && (replyPanel == null || !replyPanel.dismissPreview(false))
                && (selection == null || !selection.isInSelectionMode())
                && editingMessage == null && stagedAttachments.isEmpty()
                && (composerTools == null || composerTools.canSlideFromChat());
    }

    @Override
    public boolean isSwipeBackEnabled(android.view.MotionEvent event) {
        return super.isSwipeBackEnabled(event) && canBeginSlide();
    }

    /** The reader can select text inside a picked message above an open emoji panel. */
    @Override
    public boolean onBackPressed(boolean invoked) {
        if (replyPanel != null && replyPanel.dismissPreview(invoked)) return false;
        if (selection != null && selection.isInSelectionMode()) {
            if (invoked) selection.clear();
            return false;
        }
        if (picks.isActive()) {
            if (invoked) picks.clear();
            return false;
        }
        if (composerTools != null && composerTools.onBackPressed(invoked)) {
            return false;
        }
        if (editingMessage != null) {
            if (invoked && !sending) endEdit();
            return false;
        }
        if (!super.onBackPressed(invoked)) return false;
        if (stagedAttachments.isEmpty()) return true;
        // Only an explicit Back can ask to discard the staged attachments.
        if (invoked && !sending && getParentActivity() != null) {
            AlertDialog dialog = new AlertDialog.Builder(getParentActivity(), resourceProvider)
                    .setTitle("放弃附件？")
                    .setMessage("离开频道后，文字草稿会保留，未发送的附件将被移除。")
                    .setPositiveButton("放弃附件", (d, w) -> finishFragment())
                    .setNegativeButton("取消", null)
                    .create();
            showDialog(dialog);
            dialog.redPositive();
        }
        return false;
    }

    /** As in a topic: the sheet waits behind a permission prompt or the editor's camera. */
    @Override
    public boolean dismissDialogOnPause(android.app.Dialog dialog) {
        return dialog != attachSheet && super.dismissDialogOnPause(dialog);
    }

    /** The microphone permission answer; the recording host waits for it before a second request. */
    @Override
    public void onRequestPermissionsResultFragment(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResultFragment(requestCode, permissions, grantResults);
        if (attachSheet != null) attachSheet.onRequestPermissionsResultFragment(requestCode, permissions, grantResults);
        if (composerTools != null) composerTools.onPermissionResult(requestCode);
    }

    @Override
    public void onFragmentDestroy() {
        stopTyping();
        NotificationCenter.getGlobalInstance().removeObserver(themeObserver, NotificationCenter.didSetNewTheme);
        NotificationCenter.getGlobalInstance().removeObserver(themeObserver, NotificationCenter.needSetDayNightTheme);
        stopSessionObservation();
        closeLiveHolder();
        loadEpoch++;
        saveDraft();
        forgetEdit();
        releaseChannelViews();
        discardStagedAttachments();
        super.onFragmentDestroy();
    }

    private void releaseChannelViews() {
        if (newestScroll != null) {
            newestScroll.cancel();
            newestScroll = null;
        }
        if (container != null) setDraftOwner(null);
        org.telegram.ui.Components.Bulletin.removeDelegate(this);
        closeAttachmentSheet();
        if (messageMenu != null) {
            messageMenu.dismiss();
            messageMenu = null;
        }
        picks.clear();
        if (selection != null) selection.clear();
        if (replyPanel != null) replyPanel.dismissPreview(true);
        cellDelegate.cancelLoading();
        if (inputInsets != null) {
            DiscourseComposerDelegate.releasePageInsets(this, contentView, inputInsets);
            inputInsets = null;
        }
        // The screen is gone: a block that outlives it must not call back to start a fetch for a row
        // nobody is looking at.
        for (Map.Entry<String, Runnable> entry : photoStarters.entrySet()) {
            DiscourseImageBridge.INSTANCE.clearPhotoStarter(entry.getKey(), entry.getValue());
        }
        photoStarters.clear();
        attachmentStrip = null;
        if (composerTools != null) {
            composerTools.onDestroy();
            composerTools = null;
        }
        if (composer != null) {
            composer.onDestroy();
            composer.setDelegate(null);
            composer = null;
        }
        composerDelegate = null;
        editDone = null;
        replyPanel = null;
        // A fade armed by a scroll must not outlive the screen and call back into a dead view.
        clearFloatingDate();
        floatingDateView = null;
        if (avatarContainer != null) {
            avatarContainer.onDestroy();
            avatarContainer = null;
        }
        inputViews = null;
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
        if (identityChanged) {
            stopTyping();
            saveDraft();
            // A capture, a pending take or a playback belongs to the account it started under: an
            // account switch cancels all of it rather than letting a stale take land in the new
            // reader's draft. A staged file and its upload ids are the same kind of private state.
            cellDelegate.cancelLoading();
            if (voice() != null) voice().cancel();
            closeAttachmentSheet();
            discardStagedAttachments();
            if (sending && editingMessage != null) setSendingEdit(false);
            sending = false;
            setDraftOwner(null);
            forgetEdit();
            if (composer != null) composer.setFieldText("");
            loadEpoch++;
            closeLiveHolder();
            resetForReload();
            stateUi = null;
            notifyRowsChanged();
        }
        lastSessionState = state;
        if (state instanceof AppSessionState.Authenticated) {
            if (identityChanged) {
                setDraftOwner(draftKey());
                restoreDraft();
                loadChannel();
            }
        } else {
            stopTyping();
            stateUi = SessionUi.stateFor(state);
            loading = false;
            clearFloatingDate();
            notifyRowsChanged();
        }
        updateComposerVisibility();
    }

    /** Never show the previous window while the channel permission check is in flight. */
    private void clearWindow() {
        channel = null;
        chatMessages.clear();
        bubbles.clear();
        messageRows.clear();
        pendingJumpDay = 0;
        bodies.clear();
        users.clear();
        seenIds.clear();
        creditAfterLayout = false;
        landOnMessageId = null;
        canLoadMorePast = false;
        canLoadMoreFuture = false;
    }

    private void resetForReload() {
        if (selection != null) selection.clear();
        arguments.remove(ARG_ANCHOR);
        arguments.remove(ARG_TOP);
        clearWindow();
        bindCapsule(null, null);
        if (sending && editingMessage != null) setSendingEdit(false);
        sendingText = null;
        firstUnreadId = 0;
        openingLastRead = null;
        creditedId = 0;
        loading = false;
        loadingOlder = false;
        loadingNewer = false;
        returnToMessageId = null;
        sending = false;
        joining = false;
        clearReplyTarget();
        clearPending();
        clearFloatingDate();
    }

    private void loadChannel() {
        if (container == null) {
            return;
        }
        final int epoch = loadEpoch;
        ChatLoader.INSTANCE.channel(container, channelId, loaded -> {
            if (epoch != loadEpoch) {
                return kotlin.Unit.INSTANCE;
            }
            channel = loaded;
            applyChannelHeader();
            long opened = arguments == null ? 0L : arguments.getLong(ARG_MESSAGE_ID);
            long anchor = arguments == null ? 0L : arguments.getLong(ARG_ANCHOR);
            if (anchor > 0) {
                landOnMessageId = anchor;
                loadMessages(anchor, null, true);
            } else if (opened > 0) {
                arguments.remove(ARG_MESSAGE_ID);
                jumpToMessage(opened);
            } else {
                loadMessages(null, null, true);
            }
            return kotlin.Unit.INSTANCE;
        }, error -> {
            if (epoch != loadEpoch) {
                return kotlin.Unit.INSTANCE;
            }
            FileLog.e("chat channel failed", error);
            stateUi = SessionUi.stateForLoadFailure(error);
            clearFloatingDate();
            notifyRowsChanged();
            return kotlin.Unit.INSTANCE;
        });
    }

    /** The channel's own state, once it is known: the header, the composer and the join affordance. */
    private void applyChannelHeader() {
        if (channel == null) {
            return;
        }
        bindCapsule(ChatRows.title(channel), ChatRows.avatarUser(channel));
        updateTypingSubtitle();
        startTyping();
        updateComposerVisibility();
        notifyRowsChanged();
    }

    private void bindCapsule(String title, ChatUser peer) {
        if (avatarContainer == null || container == null) return;
        String name = title == null || title.trim().isEmpty() ? "频道" : title.trim();
        avatarContainer.setTitle(name);
        if (peer == null) {
            avatarContainer.setOnClickListener(null);
            avatarContainer.setClickable(false);
            avatarContainer.setSubtitle("");
            avatarContainer.setUserAvatar(DiscourseAvatars.INSTANCE.user(
                    "channel-" + channelId, name, "", container.getBaseUrl(), ""));
            return;
        }
        ChatChannel bound = channel;
        avatarContainer.setOnClickListener(view -> {
            if (channel != bound || inPreviewMode || isFinished || isPaused() || picks.isActive() || selection.isInSelectionMode()) return;
            presentFragment(ProfileFragment.forUserFromAvatar(
                    peer.getUsername(), name, avatarContainer.getAvatarImageView(), contentView));
        });
        TLRPC.User user = DiscourseAvatars.INSTANCE.user(
                peer.getUsername(), name, peer.getAvatarTemplate(), container.getBaseUrl());
        getMessagesController().putUser(user, true);
        avatarContainer.setUserAvatar(user);
        String url = DiscourseAvatars.INSTANCE.url(
                peer.getAvatarTemplate(), container.getBaseUrl(), DiscourseAvatars.DEFAULT_SIZE);
        if (url == null) return;
        if (DiscourseAvatars.INSTANCE.isCached(user)) {
            showPeerAvatar(user);
        } else {
            DiscourseLoader.INSTANCE.cacheAvatar(container, url, user, () -> {
                if (channel == bound && avatarContainer != null && !isFinished) showPeerAvatar(user);
                return kotlin.Unit.INSTANCE;
            });
        }
    }

    /** The synthetic Telegram photo has no readable location until the site file is on disk. */
    private void showPeerAvatar(TLRPC.User user) {
        ImageLocation location = DiscourseAvatars.INSTANCE.imageLocation(user);
        if (location == null) return;
        var avatar = avatarContainer.getAvatarImageView();
        avatar.setImage(location, "50_50", avatar.getImageReceiver().getDrawable(), user);
    }

    private void startTyping() {
        if (inPreviewMode || typingController != null || container == null || channel == null || isFinished || isPaused()) return;
        SessionSnapshot owner = container.getSessionStore().snapshot();
        if (owner == null || owner.getUsername().isEmpty()) return;
        typingController = new TypingPresenceController(container.getDiscourseApiClient(),
                container.getMessageBusSession().getRunningClientFlow());
        typingController.setUsersListener(typers -> {
            if (isFinished || isPaused()) return;
            // The status verb comes first so a long name ellipsizes without taking the verb with
            // it; the capsule can only grow as far as the space between the bar's capsules.
            typingSubtitle = typers.isEmpty() ? ""
                    : typers.size() == 1 ? "正在输入：" + typers.get(0).getUsername()
                    : "正在输入：" + typers.get(0).getUsername() + " 等 " + typers.size() + " 人";
            updateTypingSubtitle();
        });
        typingController.start("/chat-reply/" + channelId, owner.getUsername());
    }

    private void stopTyping() {
        if (typingController != null) {
            typingController.setUsersListener(null);
            typingController.stop();
            typingController = null;
        }
        typingSubtitle = "";
        updateTypingSubtitle();
    }

    private void updateTypingSubtitle() {
        if (avatarContainer == null || channel == null) {
            return;
        }
        avatarContainer.setSubtitle(typingSubtitle.isEmpty() ? statusLabel(channel) : typingSubtitle);
        android.view.View subtitleView = avatarContainer.getSubtitleTextView();
        if (!(subtitleView instanceof SimpleTextView)) {
            return;
        }
        SimpleTextView subtitle = (SimpleTextView) subtitleView;
        if (typingSubtitle.isEmpty()) {
            typingDots.hide(subtitle);
        } else {
            typingDots.show(subtitle, avatarContainer.getSubtitlePaint().getColor());
        }
    }

    /** Only an explicit page-down animates, even when it has to fetch the latest window first. */
    private enum Landing { AUTO, NEWEST, PAGE_DOWN }

    private void loadMessages(Long targetMessageId, String direction, boolean replace) {
        loadMessages(targetMessageId, direction, replace, Landing.AUTO);
    }

    private void loadMessages(Long targetMessageId, String direction, boolean replace, Landing landing) {
        if (container == null || loading || sending) {
            return;
        }
        if (!(lastSessionState instanceof AppSessionState.Authenticated)) {
            return;
        }
        final int epoch = loadEpoch;
        final boolean newer = io.github.baba983.nativedo.core.network.DiscourseApiClientKt.CHAT_DIRECTION_FUTURE.equals(direction);
        if (replace) {
            loading = true;
        } else if (newer) {
            loadingNewer = true;
        } else {
            loadingOlder = true;
        }
        final boolean askedReplace = replace;
        // Start at the latest window; older history uses an exclusive past cursor.
        final Boolean fetchFromLastRead = null;
        ChatLoader.INSTANCE.messages(container, channelId, targetMessageId, direction,
                fetchFromLastRead,
                loaded -> {
                    if (epoch != loadEpoch) {
                        return kotlin.Unit.INSTANCE;
                    }
                    loading = false;
                    loadingOlder = false;
                    loadingNewer = false;
                    stateUi = null;
                    applyPage(loaded, askedReplace, newer, landing);
                    return kotlin.Unit.INSTANCE;
                }, error -> {
                    if (epoch != loadEpoch) {
                        return kotlin.Unit.INSTANCE;
                    }
                    loading = false;
                    loadingOlder = false;
                    loadingNewer = false;
                    pendingJumpDay = 0;
                    FileLog.e("chat messages failed", error);
                    // A read that did not arrive with nothing on screen is its own state; one that
                    // failed with messages already drawn leaves them standing and says in passing
                    // what the next step is.
                    if (chatMessages.isEmpty()) {
                        stateUi = SessionUi.stateForLoadFailure(error);
                        clearFloatingDate();
                    } else {
                        showPagingFailure(error, targetMessageId, direction, askedReplace, landing);
                    }
                    notifyRowsChanged();
                    return kotlin.Unit.INSTANCE;
                });
    }

    /**
     * A read that did not arrive while the conversation is on screen: an older page, a refresh, or
     * a send's own readback. The rows stay; the hint says whether the session is what the read
     * needs - its action opens the login WebView, whose completion reloads the channel - or whether
     * it is an outage, whose action repeats the read that failed with the parameters it was asked
     * with. Retrying the older cursor instead would answer a different question: a failed refresh
     * would load older history, and a failed readback would never show the message just sent.
     */
    private void showPagingFailure(Throwable error, Long targetMessageId, String direction,
            boolean replace, Landing landing) {
        final io.github.baba983.nativedo.topic.TopicLoadFailure reason =
                io.github.baba983.nativedo.topic.TopicLoadFailure.of(error);
        final boolean session = reason == io.github.baba983.nativedo.topic.TopicLoadFailure.Challenge
                || reason == io.github.baba983.nativedo.topic.TopicLoadFailure.LoginRequired;
        final int messageRes = reason == io.github.baba983.nativedo.topic.TopicLoadFailure.Challenge
                ? R.string.page_verify_required
                : reason == io.github.baba983.nativedo.topic.TopicLoadFailure.LoginRequired
                        ? R.string.page_login_required
                        : R.string.topic_page_retry_failed;
        final int actionRes = reason == io.github.baba983.nativedo.topic.TopicLoadFailure.Challenge
                ? R.string.page_verify
                : reason == io.github.baba983.nativedo.topic.TopicLoadFailure.LoginRequired
                        ? R.string.page_login
                        : R.string.topic_page_retry;
        try {
            org.telegram.ui.Components.BulletinFactory.of(this).createSimpleBulletin(
                    org.telegram.messenger.R.raw.chats_infotip,
                    ApplicationLoader.applicationContext.getString(messageRes),
                    ApplicationLoader.applicationContext.getString(actionRes),
                    org.telegram.ui.Components.Bulletin.DURATION_PROLONG,
                    () -> {
                        if (session) {
                            openRecovery(
                                    reason == io.github.baba983.nativedo.topic.TopicLoadFailure.Challenge);
                        } else {
                            retryFailedRead(targetMessageId, direction, replace, landing);
                        }
                    }).show();
        } catch (Exception bulletinError) {
            FileLog.e(bulletinError);
        }
    }

    /** Asks for the read that failed again, with the same target, direction and landing. */
    private void retryFailedRead(Long targetMessageId, String direction, boolean replace,
            Landing landing) {
        if (loading || loadingOlder || loadingNewer || sending) {
            return;
        }
        loadMessages(targetMessageId, direction, replace, landing);
    }

    private void applyPage(ChatMessagePage page, boolean replace, boolean newer, Landing landing) {
        boolean landOnTarget = landing != Landing.AUTO;
        LinearLayoutManager manager = (LinearLayoutManager) listView.getLayoutManager();
        int anchor = manager == null ? -1 : firstMessagePosition(manager);
        View anchorView = manager == null ? null : manager.findViewByPosition(anchor);
        int anchorTop = anchorView == null ? 0 : anchorView.getTop() - listView.getPaddingTop();
        Long anchorMessageId = null;
        if (anchor >= 0) {
            int index = messageIndex(anchor);
            if (index >= 0 && index < chatMessages.size()) {
                anchorMessageId = chatMessages.get(index).getId();
            }
        }
        boolean wasEmpty = chatMessages.isEmpty();
        boolean wasAtBottom = isAtBottom();
        // Outbox reconciliation can move or remove local rows. Reuse by the unchanged model,
        // never by position or by id alone (an overlapping page may contain an edit).
        Map<ChatMessage, Integer> retained = new java.util.IdentityHashMap<>();
        if (replace) {
            chatMessages.clear();
            users.clear();
            seenIds.clear();
        } else {
            for (int i = 0; i < chatMessages.size(); i++) {
                retained.put(chatMessages.get(i), i);
            }
        }
        List<ChatMessage> added = new ArrayList<>();
        for (ChatMessage message : page.getMessages()) {
            if (seenIds.add(message.getId())) {
                added.add(message);
            } else {
                int index = indexOfMessage(message.getId());
                if (index >= 0 && !message.equals(chatMessages.get(index))) {
                    chatMessages.set(index, message);
                }
            }
        }
        chatMessages.addAll(newer ? chatMessages.size() : 0, added);
        // A page only speaks for its own direction: the site leaves the other flag unset on a
        // paginated read, so a past page must not end a window's detachment from the live tail.
        if (replace || !newer) canLoadMorePast = page.getCanLoadMorePast();
        if (replace || newer) canLoadMoreFuture = page.getCanLoadMoreFuture();
        if (replace && wasEmpty && landOnMessageId == null && !landOnTarget && channel != null
                && channel.getCurrentUserMembership() != null) {
            openingLastRead = channel.getCurrentUserMembership().getLastReadMessageId();
        }
        if (openingLastRead != null) decideUnreadDivider();
        placeOutgoing();
        rebuildBubbles(retained);
        notifyRowsChanged();
        // Restore the message itself even when a page adds a divider before it.
        boolean restoreAnchor = true;
        if (replace) {
            startLiveUpdates();
            // A window that replaces the view keeps the reader's place unless they were already at
            // the newest (an entry, a send's readback, or an explicit jump go to the newest). This
            // is what stops a refresh from yanking a reader out of the history they are reading.
            boolean follow = landOnTarget || wasEmpty || wasAtBottom;
            Long land = landOnMessageId;
            landOnMessageId = null;
            creditAfterLayout = land == null && follow;
            restoreAnchor = !follow && land == null;
            int unreadRow = wasEmpty && !landOnTarget ? unreadRow() : -1;
            if (land != null && land == arguments.getLong(ARG_ANCHOR)) {
                anchorMessageId = nearestLoaded(land);
                anchorTop = arguments.getInt(ARG_TOP);
                restoreAnchor = true;
                arguments.remove(ARG_ANCHOR);
                arguments.remove(ARG_TOP);
            } else if (land != null) {
                // A window read around a reply's original lands on it, never on the tail: nothing
                // newer is credited as read by the jump.
                scrollToMessage(nearestLoaded(land));
            } else if (unreadRow >= 0 && manager != null) {
                // ChatActivity opens on its unread bar; a short unread run still ends at the newest.
                manager.scrollToPositionWithOffset(unreadRow, 0);
            } else if (follow) {
                scrollToNewest(landing == Landing.PAGE_DOWN);
            }
            // A fresh full window supersedes whatever arrivals the button was counting.
            clearPending();
        }
        if (restoreAnchor && anchorMessageId != null && manager != null) {
            int restored = indexOfMessage(anchorMessageId);
            if (restored >= 0) manager.scrollToPositionWithOffset(messagePosition(restored), anchorTop);
        }
        showPending();
        if (pendingJumpDay != 0) {
            int day = pendingJumpDay;
            pendingJumpDay = 0;
            if (!replace && !newer && (!canLoadMorePast || !added.isEmpty())) jumpToDay(day);
        }
        if (replace) picks.clear();
    }

    // ---------------------------------------------------------------------------------------------
    // Bubbles
    // ---------------------------------------------------------------------------------------------

    /** Keep body and bubble together, including any media already bound to the bubble. */
    private void rebuildBubbles(Map<ChatMessage, Integer> retained) {
        List<MessageObject> nextBubbles = new ArrayList<>(chatMessages.size());
        List<PreparedPostBody> nextBodies = new ArrayList<>(chatMessages.size());
        for (ChatMessage message : chatMessages) {
            Integer old = retained.get(message);
            PreparedPostBody body = old == null ? prepareBody(message) : bodies.get(old);
            nextBodies.add(body);
            nextBubbles.add(old == null ? buildBubble(message, body) : bubbles.get(old));
        }
        bubbles.clear();
        bubbles.addAll(nextBubbles);
        rebuildMessageRows();
        bodies.clear();
        bodies.addAll(nextBodies);
        bindReplyTarget();
        // The pictures a message names are fetched after the rows exist, each reported as it lands.
        for (int index = 0; index < bodies.size(); index++) {
            if (!retained.containsKey(chatMessages.get(index))) fetchMessageMedia(index);
        }
    }

    /**
     * Where a message's own pictures are started (and retried): the module fetches them itself, so
     * the row's download button has to reach this screen to begin a transfer, and its state has to
     * come back from the fetch rather than from a Telegram download that does not exist.
     */
    private final Map<String, Runnable> photoStarters = new HashMap<>();

    /**
     * Fetches the pictures one message draws, reporting each as its bytes land so a picture already
     * on disk is drawn without waiting behind a slow neighbour. A picture the site serves as a
     * preview then an original reports again when the original replaces it. One message's inline
     * emoji are fetched on the same pass, and each landing picture is handed to the drawable already
     * bound to its document, so the span the row first drew shows the artwork in place of the
     * placeholder without the message being rebuilt.
     */
    private void fetchMessageMedia(int index) {
        if (container == null || index < 0 || index >= bodies.size()) {
            return;
        }
        PreparedPostBody body = bodies.get(index);
        if (body == null) {
            return;
        }
        List<PostImage> images = body.getImages();
        if (images != null && !images.isEmpty()) {
            for (PostImage image : images) registerPhotoStarter(image);
            DiscourseLoader.INSTANCE.cachePostPhotos(container, images, chat -> {
                refreshMessageMedia(chat);
                return kotlin.Unit.INSTANCE;
            });
        }
        DiscourseLoader.INSTANCE.cacheEmojis(container, body.getEmojis());
        // A clip's cover travels with the message; the clip itself is fetched when it is played.
        List<PostVideo> videos = body.getVideos();
        if (videos != null && !videos.isEmpty()) {
            DiscourseLoader.INSTANCE.cacheVideoCovers(container, videos, () -> {
                refreshVideoCoverRows(videos);
                return kotlin.Unit.INSTANCE;
            });
        }
    }

    private void registerPhotoStarter(PostImage image) {
        String name = DiscourseImageBridge.INSTANCE.photoFileName(image);
        if (photoStarters.containsKey(name)) return;
        Runnable starter = () -> DiscourseLoader.INSTANCE.fetchPostPhoto(container, image, chat -> {
            refreshMessageMedia(chat);
            return kotlin.Unit.INSTANCE;
        });
        DiscourseImageBridge.INSTANCE.registerPhotoStarter(name, starter);
        photoStarters.put(name, starter);
    }

    @Override public List<MessageObject> galleryMessages() { return bubbles; }
    @Override public RichCellDelegate galleryDelegate() { return cellDelegate; }
    @Override public String galleryLink(MessageObject message) { return messageLink(message); }

    @Override
    public PreparedPostBody galleryBody(MessageObject message) {
        PreparedPostBody body = cellDelegate.bodyFor(message);
        if (body != null) {
            for (PostImage image : body.getImages()) if (!image.getConcealed()) registerPhotoStarter(image);
            for (PostImage image : body.getTablePhotos().values()) if (!image.getConcealed()) registerPhotoStarter(image);
        }
        return body;
    }

    @Override
    public io.github.baba983.nativedo.core.model.Post galleryPost(MessageObject message) {
        int index = bubbles.indexOf(message);
        return index < 0 ? null : ChatRows.post(chatMessages.get(index));
    }

    @Override
    public void galleryLocate(MessageObject message) {
        int index = bubbles.indexOf(message);
        if (index >= 0) jumpToMessage(chatMessages.get(index).getId());
    }

    @Override
    public boolean galleryCanReply(MessageObject message) {
        int index = bubbles.indexOf(message);
        return index >= 0 && !isPending(message) && isComposerShown() && !sending && !hasVoiceTake()
                && editingMessage == null && !selection.isInSelectionMode() && channel != null && channel.getCanPost()
                && stagedAttachments.occupied() < MAX_STAGED_ATTACHMENTS
                && (replyTargetId == null || replyTargetId == chatMessages.get(index).getId());
    }

    @Override
    public void galleryAttach(MessageObject message, Uri uri, String caption, Runnable release) {
        replyTo(message);
        if (!caption.isEmpty()) {
            android.widget.EditText field = composer.getEditField();
            if (field.length() > 0) field.append("\n");
            field.append(caption);
        }
        attachMediaUri(uri, release);
    }

    /** Draws the covers that have arrived in the rows whose clips they belong to. */
    private void refreshVideoCoverRows(List<PostVideo> videos) {
        if (isFinished || listView == null) {
            return;
        }
        for (int index = 0; index < bodies.size(); index++) {
            PreparedPostBody body = bodies.get(index);
            if (body == null || !containsAny(body.getVideos(), videos)) {
                continue;
            }
            DiscourseImageBridge.INSTANCE.refreshVideoCovers(bubbles.get(index));
            invalidateRow(messagePosition(index));
        }
    }

    /** Whether [values] names any of [of]; prepared bodies are plain data holders. */
    private static <T> boolean containsAny(List<T> values, List<T> of) {
        if (values == null || values.isEmpty() || of == null) {
            return false;
        }
        for (T value : values) {
            if (of.contains(value)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Draws whatever the fetch has put on disk for one picture, in every row that names it. A row
     * keeps its {@link MessageObject} and its place: the retained block re-reads its file and the
     * row is bound again where it sits.
     */
    private void refreshMessageMedia(PostImage image) {
        if (isFinished || listView == null || !(listView.getLayoutManager() instanceof LinearLayoutManager)) {
            return;
        }
        FileLoader loader = FileLoader.getInstance(0);
        for (int index = 0; index < bodies.size(); index++) {
            PreparedPostBody body = bodies.get(index);
            if (body == null || !body.getImages().contains(image)) {
                continue;
            }
            MessageObject message = bubbles.get(index);
            if (message.richLayout != null) {
                for (RichMessageLayout.RichBlock block : message.richLayout.blocks) {
                    if (!(block instanceof RichMessageLayout.RichPhotoBlock)) continue;
                    RichMessageLayout.RichPhotoBlock photo = (RichMessageLayout.RichPhotoBlock) block;
                    if (photo.sizeFull == null) continue;
                    boolean fullExists = loader.getPathToAttach(photo.sizeFull, true).exists()
                            || loader.getPathToAttach(photo.sizeFull, false).exists();
                    boolean previewExists = photo.strippedSize != null
                            && (loader.getPathToAttach(photo.strippedSize, true).exists()
                                || loader.getPathToAttach(photo.strippedSize, false).exists());
                    if (!fullExists && !previewExists) continue;
                    if (fullExists && photo.imageReceiver.getImageLocation() != null
                            || !fullExists && photo.imageReceiver.getThumbLocation() != null) {
                        photo.updateButtonState(true);
                        continue;
                    }
                    // Only what is on disk is handed over: a location with no file behind it would
                    // send upstream's loader after a datacenter this client does not have.
                    photo.imageReceiver.cancelLoadImage();
                    photo.imageReceiver.setImage(null, null,
                            fullExists ? io.github.baba983.nativedo.hooks.NativeDoHooks.photoImageLocation(photo.sizeFull, photo.photo) : null, null,
                            photo.strippedSize != null && previewExists
                                    ? io.github.baba983.nativedo.hooks.NativeDoHooks.photoImageLocation(photo.strippedSize, photo.photo) : null,
                            "b1", null, photo.sizeFull.size, null, message, 1);
                    photo.updateButtonState(true);
                }
            }
            invalidateRow(messagePosition(index));
        }
    }

    /** The prepared rich body of one message's cooked HTML; what the bubble draws. */
    private PreparedPostBody prepareBody(ChatMessage message) {
        io.github.baba983.nativedo.core.model.Post post = ChatRows.post(message);
        String cooked = ChatVoiceAudio.withUploads(
                post.getCookedHtml(), message, container.getBaseUrl());
        StringBuilder html = new StringBuilder();
        for (DiscoursePostBody.Segment segment : DiscoursePostBody.segments(cooked)) {
            html.append(segment.html);
        }
        return DiscourseImageBridge.INSTANCE.prepare(html.toString(), container.getBaseUrl());
    }

    private MessageObject buildBubble(ChatMessage message, PreparedPostBody body) {
        io.github.baba983.nativedo.core.model.Post post = ChatRows.post(message);
        TLRPC.Message replyTo = null;
        if (message.getInReplyTo() != null) {
            io.github.baba983.nativedo.core.model.Post target = ChatRows.replyTarget(message.getInReplyTo());
            replyTo = DiscourseRows.replySnapshot(
                    target, channelId, users, container.getBaseUrl(), message.getInReplyTo().getExcerpt());
        }
        MessageObject bubble = DiscourseRows.postMessage(
                post, channelId, users, body, container.getBaseUrl(), replyTo, isOwn(message));
        DiscourseRows.attachReactions(bubble, post);
        if (message.getEdited() && bubble.messageOwner != null) {
            // The cell draws Telegram's "edited" beside the time from these two fields.
            bubble.messageOwner.flags |= TLRPC.MESSAGE_FLAG_EDITED;
            bubble.messageOwner.edit_date = bubble.messageOwner.date;
        }
        if (message.getId() < 0 && bubble.messageOwner != null) {
            // Not accepted: upstream draws the clock, or its error mark, for a negative id.
            bubble.messageOwner.send_state = container.getChatOutbox().isSending(draftOwner, message.getId())
                    ? MessageObject.MESSAGE_SEND_STATE_SENDING : MessageObject.MESSAGE_SEND_STATE_SEND_ERROR;
        }
        return bubble;
    }

    private void notifyRowsChanged() {
        for (TLRPC.User user : users.values()) {
            getMessagesController().putUser(user, true);
        }
        if (listView != null && listView.getAdapter() != null) {
            listView.getAdapter().notifyDataSetChanged();
        }
        fetchAvatars();
        refreshLocalCandidates();
    }

    private void fetchAvatars() {
        if (container == null) {
            return;
        }
        for (ChatMessage message : chatMessages) {
            if (message.getUser() == null) {
                continue;
            }
            String template = message.getUser().getAvatarTemplate();
            if (template == null || template.isEmpty()) {
                continue;
            }
            TLRPC.User user = users.get(DiscourseRows.userId(message.getUser().getUsername()));
            if (user == null) {
                continue;
            }
            String url = DiscourseAvatars.INSTANCE.url(
                    template, container.getBaseUrl(), DiscourseAvatars.DEFAULT_SIZE);
            if (url == null || DiscourseAvatars.INSTANCE.isCached(user)) {
                continue;
            }
            // The row draws its author's picture from the downloaded file on its next draw, so a
            // picture arriving is a redraw of that author's rows - never a refresh of the adapter.
            DiscourseLoader.INSTANCE.cacheAvatar(container, url, user, () -> {
                invalidateAvatarRows(user.id);
                return kotlin.Unit.INSTANCE;
            });
        }
    }

    /** Redraws the rows whose author is [senderId]; a picture arriving is a draw, not a rebind. */
    private void invalidateAvatarRows(long senderId) {
        if (listView == null || !(listView.getLayoutManager() instanceof LinearLayoutManager)) {
            return;
        }
        LinearLayoutManager manager = (LinearLayoutManager) listView.getLayoutManager();
        for (int index = 0; index < chatMessages.size(); index++) {
            ChatMessage message = chatMessages.get(index);
            if (message.getUser() == null
                    || DiscourseRows.userId(message.getUser().getUsername()) != senderId) {
                continue;
            }
            View view = manager.findViewByPosition(messagePosition(index));
            if (view != null) {
                view.invalidate();
            }
        }
    }

    /** The authors the channel has shown, for the composer's own @mention candidates. */
    private void refreshLocalCandidates() {
        if (composerTools == null || container == null) {
            return;
        }
        java.util.List<io.github.baba983.nativedo.core.model.Post> posts = new ArrayList<>();
        for (ChatMessage message : chatMessages) {
            posts.add(ChatRows.post(message));
        }
        composerTools.setLocalCandidates(
                java.util.Collections.<io.github.baba983.nativedo.core.model.MentionCandidate>emptyList(),
                posts);
    }

    /** The older window a scroll to the top asks for. */
    private void loadOlderIfNeeded() {
        if (listView == null || listView.getAdapter() == null || chatMessages.isEmpty()
                || loadingOlder || !canLoadMorePast) {
            return;
        }
        LinearLayoutManager manager = (LinearLayoutManager) listView.getLayoutManager();
        // A list that is not laid out yet shows no row, which is not a reader at the top.
        int first = manager == null ? RecyclerView.NO_POSITION : manager.findFirstVisibleItemPosition();
        if (first == RecyclerView.NO_POSITION || first > LOAD_OLDER_THRESHOLD) {
            return;
        }
        loadMessages(chatMessages.get(0).getId(), "past", false);
    }

    /** The newer window a scroll to the bottom of a window read around an older message asks for. */
    private void loadNewerIfNeeded() {
        if (listView == null || listView.getAdapter() == null || chatMessages.isEmpty()
                || loadingNewer || loading || !canLoadMoreFuture) {
            return;
        }
        LinearLayoutManager manager = (LinearLayoutManager) listView.getLayoutManager();
        if (manager == null
                || manager.findLastVisibleItemPosition() < listView.getAdapter().getItemCount() - 1 - LOAD_OLDER_THRESHOLD) {
            return;
        }
        loadMessages(chatMessages.get(chatMessages.size() - 1).getId(),
                io.github.baba983.nativedo.core.network.DiscourseApiClientKt.CHAT_DIRECTION_FUTURE, false);
    }

    private void scrollToNewest(boolean animated) {
        if (listView != null && listView.getAdapter() != null && chatMessages.size() > 0) {
            final int target = messagePosition(chatMessages.size() - 1);
            if (animated && listView.getHeight() > 0) {
                listView.stopScroll();
                if (listView.getItemAnimator() != null) listView.getItemAnimator().endAnimations();
                newestScroll.setScrollDirection(RecyclerAnimationScrollHelper.SCROLL_DIRECTION_DOWN);
                newestScroll.scrollToPosition(target, 0, true, true);
                return;
            }
            listView.scrollToPosition(target);
            if (listView.getHeight() == 0) {
                // The window landed before the list had a size: RecyclerView consumes the pending
                // position in that zero-height layout and the rows stay at the first message.
                // Ask again once the list is measured, with the window it has by then.
                listView.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                    @Override
                    public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                               int oldLeft, int oldTop, int oldRight, int oldBottom) {
                        if (v != listView || v.getHeight() <= 0) {
                            return;
                        }
                        listView.removeOnLayoutChangeListener(this);
                        if (!chatMessages.isEmpty()) {
                            listView.scrollToPosition(messagePosition(chatMessages.size() - 1));
                            creditAfterLayout = true;
                        }
                    }
                });
            }
        }
    }

    /**
     * Whether the list is showing its very last row: upstream's own at-the-bottom test. A reader at
     * the bottom follows new messages; one anywhere else keeps their place and is told instead.
     */
    private boolean isAtBottom() {
        return listView == null || !listView.canScrollVertically(1);
    }

    private int indexOfMessage(long id) {
        for (int index = 0; index < chatMessages.size(); index++) {
            if (chatMessages.get(index).getId() == id) {
                return index;
            }
        }
        return -1;
    }

    private void markNewestReadIfSeen() {
        // An empty or not-yet-laid-out list cannot scroll either. Require the matching bubble.
        if (inPreviewMode || canLoadMoreFuture || isPaused() || isFinished || listView == null || !isAtBottom()) {
            return;
        }
        if (container == null || chatMessages.isEmpty() || channel == null || !channel.isJoined()
                || !(lastSessionState instanceof AppSessionState.Authenticated)) {
            return;
        }
        // A message still being sent has only a local id; the newest the site knows is credited.
        for (int index = chatMessages.size() - 1; index >= 0; index--) {
            long id = chatMessages.get(index).getId();
            if (id > 0) {
                if (id <= creditedId) return;
                View row = listView.getLayoutManager().findViewByPosition(messagePosition(index));
                if (!(row instanceof ChatMessageCell cell) || cell.getMessageObject() != bubbles.get(index)
                        || row.getTop() >= listView.getHeight() - listView.getPaddingBottom()
                        || row.getBottom() <= listView.getPaddingTop()) return;
                creditedId = id;
                ChatLoader.markRead(container, channelId, id);
                return;
            }
        }
    }

    /** Announces the arrivals a history reader has not seen yet. */
    private void showPending() {
        if (pendingButtons == null) {
            return;
        }
        pendingButtons.setButtonCount(PAGE_DOWN, pendingCount, true);
        updatePendingVisibility();
        if (pendingCount > 0 && pendingButtons.getChildCount() > 0) {
            pendingButtons.getChildAt(0).setContentDescription("下方还有 " + pendingCount + " 条新消息");
        }
    }

    /** The way down is offered wherever the newest message is not in front of the reader. */
    private void updatePendingVisibility() {
        if (pendingButtons != null) {
            pendingButtons.showButton(PAGE_DOWN, !inPreviewMode && !picks.isActive() && !selection.isInSelectionMode()
                    && stateUi == null && !chatMessages.isEmpty()
                    && (pendingCount > 0 || returnToMessageId != null || canLoadMoreFuture || !isAtBottom()), true);
        }
    }

    /** When the reader reaches the newest, the arrivals are no longer unseen. */
    private void clearPending() {
        pendingCount = 0;
        countedArrivals.clear();
        showPending();
    }

    /** The reader's tap on the arrivals: to the newest, which is then seen. */
    private void onPendingTap() {
        if (listView == null || listView.fastScrollAnimationRunning) {
            return;
        }
        Long back = returnToMessageId;
        returnToMessageId = null;
        if (back != null) {
            // ChatActivity's page-down: back to the message the reply jump came from, first.
            jumpToMessage(back, null);
            showPending();
            return;
        }
        if (canLoadMoreFuture) {
            loadMessages(null, null, true, Landing.PAGE_DOWN);
            return;
        }
        scrollToNewest(true);
        clearPending();
        creditAfterLayout = true;
    }

    // ---------------------------------------------------------------------------------------------
    // Floating date capsule
    // ---------------------------------------------------------------------------------------------

    /** ChatActivity:17212-17299. The incoming date pushes the old capsule above the clip edge,
     * then the capsule stands in for the clipped date row even if scrolling stops there. */
    private void updateFloatingDate(boolean scrolled) {
        if (floatingDateView == null || listView == null || stateUi != null || bubbles.isEmpty()) return;
        int edge = listView.getPaddingTop();
        boolean pinned = false;
        float offset = 0;
        int date = 0;
        int top = Integer.MAX_VALUE;
        for (int i = 0; i < listView.getChildCount(); i++) {
            View child = listView.getChildAt(i);
            if (listView.getChildAdapterPosition(child) < 0) continue;
            if (child instanceof ChatActionCell divider) {
                divider.setVisiblePart(child.getY(), listView.getHeight());
                divider.setAlpha(child.getY() <= edge ? 0f : 1f);
                if (child.getY() <= edge && child.getBottom() > edge) pinned = true;
                if (child.getY() > edge) {
                    offset = Math.min(offset, child.getY() - edge - floatingDateView.getMeasuredHeight());
                }
            }
            if (child.getBottom() <= edge || child.getTop() >= top) continue;
            top = child.getTop();
            if (child instanceof ChatActionCell divider) date = divider.getCustomDate();
            else if (child instanceof ChatMessageCell cell) date = cell.getMessageObject().messageOwner.date;
            else date = 0;
        }
        boolean wasPinned = dateAtEdge;
        dateAtEdge = pinned;
        floatingDateView.setTranslationY(edge - AndroidUtilities.dp(4) + offset);
        if (date == 0) {
            clearFloatingDate();
            return;
        }
        floatingDateView.setCustomDate(date, false, true);
        if (pinned) {
            if (floatingDateAnimation != null) floatingDateAnimation.cancel();
            floatingDateView.setTag(1);
            floatingDateView.setAlpha(1f);
        } else if (scrolled) {
            showFloatingDate();
        } else if (wasPinned) {
            hideFloatingDate();
        }
    }

    /**
     * ChatActivity:13604-13630: the floating date arrives by one 150 ms alpha set, guarded by the
     * tag so a second show while it is up does nothing. Upstream arms the fade from the list's idle
     * callback; the same fade is also armed here, from the scroll itself, so a host that reports a
     * scroll without a following idle still settles.
     */
    private void showFloatingDate() {
        if (floatingDateView == null || stateUi != null || chatMessages.isEmpty()) {
            return;
        }
        if (floatingDateView.getTag() == null) {
            if (floatingDateAnimation != null) {
                floatingDateAnimation.cancel();
            }
            floatingDateView.setTag(1);
            floatingDateAnimation = new AnimatorSet();
            floatingDateAnimation.setDuration(150);
            floatingDateAnimation.playTogether(ObjectAnimator.ofFloat(floatingDateView, View.ALPHA, 1.0f));
            floatingDateAnimation.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    if (animation.equals(floatingDateAnimation)) {
                        floatingDateAnimation = null;
                    }
                }
            });
            floatingDateAnimation.start();
        }
        AndroidUtilities.cancelRunOnUIThread(floatingDateHide);
        AndroidUtilities.runOnUIThread(floatingDateHide, FLOATING_DATE_HIDE_DELAY_MS);
    }

    /** ChatActivity:13632-13658: the floating date leaves by the same 150 ms alpha set. */
    private void hideFloatingDate() {
        if (dateAtEdge || floatingDateView == null || floatingDateView.getTag() == null) {
            return;
        }
        floatingDateView.setTag(null);
        if (floatingDateAnimation != null) {
            floatingDateAnimation.cancel();
        }
        floatingDateAnimation = new AnimatorSet();
        floatingDateAnimation.setDuration(150);
        floatingDateAnimation.playTogether(ObjectAnimator.ofFloat(floatingDateView, View.ALPHA, 0.0f));
        floatingDateAnimation.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (animation.equals(floatingDateAnimation)) {
                    floatingDateAnimation = null;
                }
            }
        });
        floatingDateAnimation.start();
    }

    /**
     * Takes the capsule out at once, for the states that are not a conversation: a load that failed,
     * an empty window or a lost session must never leave the last date standing.
     */
    private void clearFloatingDate() {
        dateAtEdge = false;
        if (floatingDateView == null) {
            return;
        }
        AndroidUtilities.cancelRunOnUIThread(floatingDateHide);
        if (floatingDateAnimation != null) {
            floatingDateAnimation.cancel();
            floatingDateAnimation = null;
        }
        floatingDateView.setTag(null);
        floatingDateView.setAlpha(0.0f);
    }

    // ---------------------------------------------------------------------------------------------
    // Joining
    // ---------------------------------------------------------------------------------------------

    private void join() {
        if (container == null || joining || channel == null || !channel.getCanJoin()) {
            return;
        }
        joining = true;
        final int epoch = loadEpoch;
        notifyRowsChanged();
        ChatLoader.INSTANCE.join(container, channelId, membership -> {
            if (epoch != loadEpoch) return kotlin.Unit.INSTANCE;
            joining = false;
            // Re-read the channel so the membership and the composer follow the site's answer.
            loadChannel();
            return kotlin.Unit.INSTANCE;
        }, error -> {
            if (epoch != loadEpoch) return kotlin.Unit.INSTANCE;
            joining = false;
            FileLog.e("chat join failed", error);
            stateUi = SessionUi.stateForLoadFailure(error);
            notifyRowsChanged();
            return kotlin.Unit.INSTANCE;
        });
    }

    // ---------------------------------------------------------------------------------------------
    // Attachments
    // ---------------------------------------------------------------------------------------------

    /**
     * The paperclip's entry: the forum's attachment sheet without its article and poll tabs, so a
     * picked photo can be cropped, painted and filtered in upstream's editor first. What it answers
     * is staged and uploaded by [attachMediaUri]; no message exists until the reader presses Send.
     */
    private void openAttachmentSheet() {
        if (!canPickAttachment()) {
            return;
        }
        int epoch = loadEpoch;
        int generation = container.getSessionCoordinator().currentRequestContext().getGeneration();
        ChatActivityEnterView owner = composer;
        attachSheet = new DiscourseAttachSheet(getParentActivity(), this, resourceProvider,
                new DiscourseAttachSheet.Listener() {
                    @Override
                    public void onAttachAction(DiscourseAttachSheet.Action action) {
                        openAttachmentPicker(action == DiscourseAttachSheet.Action.GALLERY ? "image/*" : "*/*");
                    }

                    @Override
                    public void onAttachUris(List<Uri> uris, Runnable cleanup) {
                        if (uris.size() > MAX_STAGED_ATTACHMENTS - stagedAttachments.occupied()) {
                            release(cleanup);
                            return;
                        }
                        var remaining = new java.util.concurrent.atomic.AtomicInteger(uris.size());
                        for (Uri uri : uris) {
                            attachMediaUri(uri, cleanup == null ? null : () -> {
                                if (remaining.decrementAndGet() == 0) cleanup.run();
                            });
                        }
                    }
                }, null, null);
        attachSheet.bindComposer(owner, () -> !isFinished && composer == owner && epoch == loadEpoch
                && container != null && generation == container.getSessionCoordinator().currentRequestContext().getGeneration()
                && editingMessage == null && !sending && !hasVoiceTake());
        attachSheet.setMaxSelectedPhotos(MAX_STAGED_ATTACHMENTS - stagedAttachments.occupied(), true);
        attachSheet.init();
        showDialog(attachSheet);
    }

    private void closeAttachmentSheet() {
        if (attachSheet != null) {
            attachSheet.dismissInternal();
            attachSheet = null;
        }
    }

    private boolean canPickAttachment() {
        if (getParentActivity() == null || container == null || editingMessage != null || sending || hasVoiceTake()) {
            return false;
        }
        if (stagedAttachments.occupied() >= MAX_STAGED_ATTACHMENTS) {
            showError("无法添加附件", new java.io.IOException(
                    "一条消息最多带 " + MAX_STAGED_ATTACHMENTS + " 个附件"));
            return false;
        }
        return true;
    }

    /**
     * The gallery and files tabs share Android's own content picker.
     *
     * <p>The picker's grant belongs to this Activity's lifetime, so nothing is kept beyond it:
     * [attachMediaUri] copies the bytes into the app's own cache once, and the copy - never a
     * provider stream that may go away - is what the upload reads.</p>
     */
    private void openAttachmentPicker(String mimeType) {
        if (!canPickAttachment()) {
            return;
        }
        attachSheet.openPicker(this, PICK_ATTACHMENT_REQUEST, mimeType);
    }

    /** The picker's answer. A cancelled pick stages nothing and leaves the draft as it was. */
    @Override
    public void onActivityResultFragment(int requestCode, int resultCode, Intent data) {
        if (cellDelegate.handleSaveResult(requestCode, resultCode, data)) return;
        if (requestCode != PICK_ATTACHMENT_REQUEST) {
            super.onActivityResultFragment(requestCode, resultCode, data);
            return;
        }
        if (attachSheet == null) return;
        attachSheet.takePickerResult(resultCode, data);
    }

    /**
     * Stages one readable URI for the next message - the seam a keyboard, a recorder or the system
     * picker drives without faking an Activity result.
     *
     * <p>[releasePermission] runs exactly once, after the copy it guards exists (or after the copy
     * failed), so a caller can hand back a temporary read grant without the upload losing its
     * source. It is never kept: no grant outlives this call's copy. The bytes go to the site as the
     * `chat-composer` kind; the message they belong to is written only by the composer's Send.</p>
     */
    public void attachMediaUri(Uri uri, Runnable releasePermission) {
        if (uri == null) {
            release(releasePermission);
            showError("无法添加附件", new java.io.IOException("无法读取所选文件"));
            return;
        }
        if (getParentActivity() == null || container == null || isFinished) {
            release(releasePermission);
            return;
        }
        if (channel == null || !channel.getCanPost()) {
            // The site's own answer decides whether this channel takes a message at all; a file
            // staged for one that does not would be an upload nobody can reference.
            release(releasePermission);
            if (channel != null) {
                showError("无法添加附件", new java.io.IOException("频道当前不可发言"));
            }
            return;
        }
        if (editingMessage != null) {
            release(releasePermission);
            showError("无法添加附件", new java.io.IOException("编辑消息时只能修改文字"));
            return;
        }
        if (sending || hasVoiceTake()) {
            release(releasePermission);
            showError("暂时无法添加附件", new java.io.IOException("请先发送或取消当前的语音消息"));
            return;
        }
        if (stagedAttachments.occupied() >= MAX_STAGED_ATTACHMENTS) {
            release(releasePermission);
            showError("无法添加附件", new java.io.IOException(
                    "一条消息最多带 " + MAX_STAGED_ATTACHMENTS + " 个附件"));
            return;
        }
        final int epoch = loadEpoch;
        final long slot = stagedAttachments.reserve();
        ChatLoader.INSTANCE.stageAttachment(
                container,
                getParentActivity(),
                uri,
                releasePermission,
                picked -> {
                    if (epoch != loadEpoch || isFinished) {
                        stagedAttachments.remove(slot);
                        picked.discard();
                        return kotlin.Unit.INSTANCE;
                    }
                    StagedChatAttachment staged = stagedAttachments.stage(slot, picked);
                    uploadStagedAttachment(staged, epoch);
                    return kotlin.Unit.INSTANCE;
                },
                error -> {
                    stagedAttachments.remove(slot);
                    if (epoch != loadEpoch) {
                        return kotlin.Unit.INSTANCE;
                    }
                    refreshAttachments();
                    showError("无法添加附件", error);
                    return kotlin.Unit.INSTANCE;
                });
    }

    private static void release(Runnable releasePermission) {
        if (releasePermission != null) {
            releasePermission.run();
        }
    }

    /** Uploads one staged copy the reader has not sent yet; a failure stays on its chip. */
    private void uploadStagedAttachment(final StagedChatAttachment item, final int epoch) {
        uploadStagedAttachment(item, epoch, new UploadDone() {
            @Override
            public void onAccepted() {
                // The chip's own state is the whole answer: the message still needs the reader.
            }

            @Override
            public void onRefused(Throwable error) {
                FileLog.e("chat attachment upload failed", error);
            }
        });
    }

    /** What a staged file's upload means to its caller: the pick only redraws, a send continues. */
    private interface UploadDone {
        void onAccepted();

        void onRefused(Throwable error);
    }

    /**
     * Uploads [item] and reports the site's answer. An upload the site already accepted is never
     * repeated: the id on the staging is what a send retry references.
     */
    private void uploadStagedAttachment(final StagedChatAttachment item, final int epoch,
            final UploadDone done) {
        if (stagedAttachments.find(item.getId()) == null) {
            return;
        }
        stagedAttachments.markUploading(item.getId());
        refreshAttachments();
        ChatLoader.INSTANCE.uploadAttachment(
                container,
                item.getFile(),
                item.getName(),
                item.getMimeType(),
                progress -> {
                    // The upload reports from its own thread; the band is touched on ours.
                    AndroidUtilities.runOnUIThread(() -> {
                        if (epoch != loadEpoch) {
                            return;
                        }
                        stagedAttachments.markProgress(item.getId(), progress);
                        if (attachmentStrip != null && !picks.isActive() && editingMessage == null) {
                            attachmentStrip.bind(stagedAttachments.items());
                        }
                    });
                    return kotlin.Unit.INSTANCE;
                },
                uploaded -> {
                    if (epoch != loadEpoch) {
                        stagedAttachments.markRefused(item.getId());
                        return kotlin.Unit.INSTANCE;
                    }
                    stagedAttachments.markAccepted(item.getId(), uploaded.getId());
                    refreshAttachments();
                    done.onAccepted();
                    return kotlin.Unit.INSTANCE;
                },
                error -> {
                    stagedAttachments.markRefused(item.getId());
                    if (epoch != loadEpoch) {
                        return kotlin.Unit.INSTANCE;
                    }
                    refreshAttachments();
                    done.onRefused(error);
                    return kotlin.Unit.INSTANCE;
                });
    }

    /** Redraws the band from the staging and lets the composer offer its own Send for a file. */
    private void refreshAttachments() {
        if (attachmentStrip != null && !picks.isActive() && editingMessage == null) {
            attachmentStrip.bind(stagedAttachments.items());
        }
        applyListPadding();
        updateComposerActions();
    }

    /** The band's remove: the copy goes with the chip, and no message references it. */
    private void removeStagedAttachment(long id) {
        if (sending) {
            return;
        }
        StagedChatAttachment item = stagedAttachments.remove(id);
        if (item != null) {
            item.getFile().delete();
        }
        refreshAttachments();
    }

    /**
     * Drops every staged file and its private copy. A session change, a screen destroy and every
     * accepted write call this: a file staged for one reader's draft is never carried into another's
     * or staged again behind a message the site already took.
     */
    private void discardStagedAttachments() {
        for (StagedChatAttachment item : stagedAttachments.clear()) {
            item.getFile().delete();
        }
        refreshAttachments();
    }

    // ---------------------------------------------------------------------------------------------
    // Sending
    // ---------------------------------------------------------------------------------------------

    /**
     * The composer's own Send: the one place a chat message is written. With staged files the write
     * happens only after the site has accepted every one of them (`upload_ids[]`); a message may be
     * blank when files are the content. A picked file is uploaded when it is staged, but never sent
     * by that alone.
     */
    private void send(CharSequence text) {
        if (container == null || sending || !canPostToChannel()) {
            return;
        }
        String message = DiscourseComposerMarkdown.raw(text).trim();
        if (editingMessage == null && stagedAttachments.isPreparing()) {
            if (composer != null && text != null) composer.setFieldText(text);
            showError("暂时无法发送", new java.io.IOException("请等待附件准备完成"));
            return;
        }
        boolean hasAttachments = !stagedAttachments.isEmpty();
        if (message.isEmpty() && !hasAttachments) {
            return;
        }
        if (hasVoiceTake()) {
            // A take and a file are two different writes; the reader finishes one first.
            showError("暂时无法发送", new java.io.IOException("请先发送或取消当前的语音消息"));
            return;
        }
        if (editingMessage != null) {
            if (message.isEmpty()) return;
            long id = editingMessage.getId();
            setSendingEdit(true);
            writeChange(id, "edit", message, false, () -> {
                endEdit();
                loadMessages(id, null, true, Landing.NEWEST);
            });
            return;
        }
        if (!hasAttachments && !canLoadMoreFuture && stateUi == null) {
            sendOptimistic(message, replyTargetId);
            return;
        }
        sending = true;
        sendingText = message;
        saveDraft();
        final int epoch = loadEpoch;
        final Long inReplyTo = replyTargetId;
        updateComposerVisibility();
        if (!hasAttachments) {
            writeMessage(message, epoch, inReplyTo);
            return;
        }
        uploadStagedForSend(stagedAttachments.awaitingUpload(), 0, message, epoch, inReplyTo);
    }

    /**
     * Uploads what a send still needs, one file at a time, then writes the message. An id already on
     * the staging is reused, so a refused write's retry uploads nothing a second time.
     */
    private void uploadStagedForSend(final List<Long> ids, final int index, final String message,
            final int epoch, final Long inReplyTo) {
        if (epoch != loadEpoch) {
            return;
        }
        if (index >= ids.size()) {
            writeMessage(message, epoch, inReplyTo);
            return;
        }
        StagedChatAttachment item = stagedAttachments.find(ids.get(index));
        if (item == null || item.getUploadId() != null) {
            uploadStagedForSend(ids, index + 1, message, epoch, inReplyTo);
            return;
        }
        uploadStagedAttachment(item, epoch, new UploadDone() {
            @Override
            public void onAccepted() {
                uploadStagedForSend(ids, index + 1, message, epoch, inReplyTo);
            }

            @Override
            public void onRefused(Throwable error) {
                sending = false;
                restoreSendingText();
                updateComposerVisibility();
                showError("附件上传失败", error);
            }
        });
    }

    /** Gives the field back the text a refused send had taken out of it. */
    private void restoreSendingText() {
        String text = sendingText;
        sendingText = null;
        if (composer != null && text != null) composer.setFieldText(text);
    }

    /** Writes one message: the text, the reply target, and whatever uploads the staging accepted. */
    private void writeMessage(final String message, final int epoch, final Long inReplyTo) {
        final List<Long> uploadIds = stagedAttachments.uploadIds();
        final io.github.baba983.nativedo.feature.chat.data.ChatDraftKey owner = draftOwner;
        ChatLoader.INSTANCE.send(container, channelId, message, inReplyTo, acceptedId -> {
            if (epoch != loadEpoch) {
                // The screen left with the text stored; the site has it now.
                if (container.getChatDraftStore().load(owner).getRaw().equals(message)) {
                    container.getChatDraftStore().save(owner, new io.github.baba983.nativedo.feature.chat.data.ChatDraft());
                }
                return kotlin.Unit.INSTANCE;
            }
            sending = false;
            sendingText = null;
            // The write is the site's now. The copies are spent before the readback, so a readback
            // that fails cannot leave them staged for a second write.
            discardStagedAttachments();
            if (composer != null) composer.setFieldText("");
            updateComposerVisibility();
            // Read the cooked result around the accepted id; a past cursor excludes its anchor.
            clearReplyTarget();
            saveDraft();
            loadMessages(acceptedId, null, true, Landing.NEWEST);
            return kotlin.Unit.INSTANCE;
        }, error -> {
            if (epoch != loadEpoch) return kotlin.Unit.INSTANCE;
            sending = false;
            FileLog.e("chat send failed", error);
            // A refused write keeps the text and the staged files so it can be fixed and sent again
            // - never replayed by the client itself, and the accepted uploads are not repeated.
            restoreSendingText();
            updateComposerVisibility();
            showError("发送失败", error);
            return kotlin.Unit.INSTANCE;
        }, uploadIds);
    }

    /**
     * A plain message on the live tail is drawn at once, as ChatActivity draws a message it is
     * still sending: an outgoing bubble with the clock, below everything else, while the composer
     * stays open for the next one. The bubble holds a local negative id until the site accepts the
     * write (upstream's own sending state needs exactly that); it then takes the accepted id and the
     * clock becomes the sent check. The live channel then swaps in the site's cooked body like any
     * edit - or, when the push got there first, the placeholder simply goes. Without a live channel
     * the accepted id is read back as before. A failed write leaves the bubble where it is with
     * upstream's error mark, and its menu sends it again; the client never does so by itself.
     */
    private void sendOptimistic(String text, Long inReplyTo) {
        ChatOutgoing item = keepOutgoing(text, inReplyTo);
        if (composer != null) composer.setFieldText("");
        clearReplyTarget();
        saveDraft();
        dispatchOutgoing(item);
    }

    private ChatOutgoing keepOutgoing(String text, Long inReplyTo) {
        // Below a window that is not the tail the newest message is not known; it goes last.
        long after = canLoadMoreFuture ? Long.MAX_VALUE : 0;
        for (ChatMessage message : chatMessages) after = Math.max(after, message.getId());
        return container.getChatOutbox().add(draftOwner, text, inReplyTo, after);
    }

    private void dispatchOutgoing(ChatOutgoing item) {
        final android.app.Activity host = getParentActivity();
        if (canLoadMoreFuture) {
            loadMessages(null, null, true, Landing.NEWEST);
        } else {
            appendLiveMessage(outgoingRow(item));
        }
        ChatLoader.INSTANCE.sendOutgoing(container, draftOwner, item, () -> {
            noteUnsent(host);
            return kotlin.Unit.INSTANCE;
        });
    }

    private static void noteUnsent(android.app.Activity host) {
        if (host instanceof io.github.baba983.nativedo.app.NativeDoActivity) {
            ((io.github.baba983.nativedo.app.NativeDoActivity) host).showNote(
                    org.telegram.messenger.R.raw.error, "消息没有发出，回到频道可以重发");
        }
    }

    private ChatMessage outgoingRow(ChatOutgoing item) {
        return new ChatMessage(item.getId(), item.getText(), localCooked(item.getText()), item.getSentAt(), channelId,
                new io.github.baba983.nativedo.core.model.ChatUser(0L, ownUsername(), "", ""),
                replyPreview(item.getInReplyToId()), java.util.Collections.emptyList(),
                java.util.Collections.emptyList(), false);
    }

    /**
     * Puts the messages the site has not confirmed back among the loaded ones, each after the
     * message it was written after. One whose place is outside this window waits for its page.
     */
    private void placeOutgoing() {
        chatMessages.removeIf(message -> message.getId() < 0);
        if (draftOwner == null) return;
        for (ChatOutgoing item : container.getChatOutbox().list(draftOwner)) {
            if (hasLanded(item)) {
                container.getChatOutbox().remove(draftOwner, item.getId());
                continue;
            }
            int index = 0;
            while (index < chatMessages.size() && chatMessages.get(index).getId() <= item.getAfterId()) index++;
            boolean outside = index == chatMessages.size() ? canLoadMoreFuture : index == 0 && canLoadMorePast;
            if (!outside) chatMessages.add(index, outgoingRow(item));
        }
    }

    /**
     * Whether a write whose answer was lost reached the site after all: the reader's own message
     * with that text is there, newer than anything they had when sending. One copy stands for one
     * write.
     */
    private boolean hasLanded(ChatOutgoing item) {
        if (container.getChatOutbox().isSending(draftOwner, item.getId())) return false;
        for (ChatMessage message : chatMessages) {
            if (message.getId() > 0 && message.getId() > item.getAfterId() && isOwn(message)
                    && message.getMessage() != null && message.getMessage().trim().equals(item.getText())
                    && confirmedIds.add(message.getId())) {
                return true;
            }
        }
        return false;
    }

    private void dropLanded() {
        if (draftOwner == null) return;
        for (ChatOutgoing item : container.getChatOutbox().list(draftOwner)) {
            if (hasLanded(item)) dropOutgoing(item);
        }
    }

    private void dropOutgoing(ChatOutgoing item) {
        container.getChatOutbox().remove(draftOwner, item.getId());
        removeLiveMessage(item.getId());
    }

    private void onOutgoingSettled(ChatOutgoing item, Long acceptedId, Throwable error) {
        if (acceptedId != null) {
            onOptimisticAccepted(item.getId(), acceptedId);
            return;
        }
        FileLog.e("chat send failed", error);
        int index = indexOfMessage(item.getId());
        if (index >= 0) {
            bubbles.get(index).messageOwner.send_state = MessageObject.MESSAGE_SEND_STATE_SEND_ERROR;
            invalidateRow(messagePosition(index));
        }
        dropLanded();
        if (!container.getChatOutbox().list(draftOwner).contains(item)) return;
        if (!isLastFragment()) {
            noteUnsent(getParentActivity());
        } else if (error.getCause() instanceof retrofit2.HttpException
                || io.github.baba983.nativedo.topic.TopicLoadFailure.of(error)
                        != io.github.baba983.nativedo.topic.TopicLoadFailure.Network) {
            // The site's own reason; without a connection the mark on the message says enough.
            showError("发送失败", error);
        }
    }

    private void showTextCopied() {
        // The factory supplies an EmptyBulletin on devices with system clipboard feedback.
        BulletinFactory.of(this).createCopyBulletin("已复制").show();
    }

    /** A failed message's own menu, as ChatActivity gives one: send again, copy, delete. */
    private boolean showFailedMenu(ChatMessageCell cell, float x, float y) {
        MessageObject object = cell.getMessageObject();
        int index = bubbles.indexOf(object);
        if (isFinished || index < 0 || !object.isSendError() || picks.isActive()) return false;
        ChatOutgoing item = null;
        for (ChatOutgoing kept : container.getChatOutbox().list(draftOwner)) {
            if (kept.getId() == chatMessages.get(index).getId()) item = kept;
        }
        if (item == null) return false;
        final ChatOutgoing failed = item;
        List<io.github.baba983.nativedo.topic.DiscourseReactionUi.Action> actions = new ArrayList<>();
        if (isComposerShown() && !sending) {
            actions.add(action(org.telegram.messenger.R.drawable.msg_retry, "重新发送", () -> {
                if (!container.getChatOutbox().list(draftOwner).contains(failed)) return;
                dropOutgoing(failed);
                dispatchOutgoing(keepOutgoing(failed.getText(), failed.getInReplyToId()));
            }));
        }
        actions.add(action(org.telegram.messenger.R.drawable.msg_copy, "复制", () -> {
            if (AndroidUtilities.addToClipboard(failed.getText())) showTextCopied();
        }));
        actions.add(new io.github.baba983.nativedo.topic.DiscourseReactionUi.Action(
                org.telegram.messenger.R.drawable.msg_delete, "删除", () -> dropOutgoing(failed), true));
        if (messageMenu != null) messageMenu.dismiss();
        messageMenu = io.github.baba983.nativedo.topic.DiscourseReactionUi.showMenu(
                this, container, cell, object, java.util.Collections.emptyList(),
                ChatRows.emojiCatalog(container), ChatRows.post(chatMessages.get(index)), actions,
                bottomInputHeight(), x, y, id -> kotlin.Unit.INSTANCE);
        return true;
    }

    private void onOptimisticAccepted(long pendingId, long acceptedId) {
        confirmedIds.add(acceptedId);
        int index = indexOfMessage(pendingId);
        if (index >= 0 && seenIds.contains(acceptedId)) {
            removeLiveMessage(pendingId);
        } else if (index >= 0) {
            ChatMessage local = chatMessages.get(index);
            chatMessages.set(index, new ChatMessage(acceptedId, local.getMessage(), local.getCooked(),
                    local.getCreatedAt(), local.getChannelId(), local.getUser(), local.getInReplyTo(),
                    local.getUploads(), local.getReactions(), local.getEdited()));
            seenIds.add(acceptedId);
            // The row keeps its object, as an edit does; only its id and send state change.
            MessageObject bubble = bubbles.get(index);
            bubble.messageOwner.id = (int) acceptedId;
            bubble.messageOwner.send_state = MessageObject.MESSAGE_SEND_STATE_SENT;
            invalidateRow(messagePosition(index));
            markNewestReadIfSeen();
        }
        if (index >= 0 && liveHolder == null) loadMessages(acceptedId, null, true, Landing.NEWEST);
    }

    /**
     * Where the unread bar goes: above the first message after the reader's last read one that is
     * not their own. Even a leading run of our own messages cannot establish that no earlier
     * unread message exists. Wait until history covers the opening cursor or runs out.
     */
    private void decideUnreadDivider() {
        boolean covered = !canLoadMorePast;
        for (ChatMessage message : chatMessages) {
            if (message.getId() <= 0) continue;
            if (message.getId() <= openingLastRead) {
                covered = true;
                continue;
            }
            if (!covered) return;
            if (!isOwn(message)) {
                firstUnreadId = message.getId();
                break;
            }
        }
        if (firstUnreadId != 0 || !canLoadMoreFuture) openingLastRead = null;
    }

    private boolean startsDay(int index) {
        return index > 0 && bubbles.get(index - 1).messageOwner.date > 0 && bubbles.get(index).messageOwner.date > 0
                && bubbles.get(index - 1).dateKeyInt != bubbles.get(index).dateKeyInt;
    }

    /** The unread bar itself, or -1 when there is none on the list. */
    private int unreadRow() {
        if (firstUnreadId == 0 || stateUi != null) return -1;
        int index = indexOfMessage(firstUnreadId);
        return index < 0 ? -1 : messagePosition(index) - 1;
    }

    /** What the bubble draws before the site has cooked the text: the text itself, as written. */
    private static String localCooked(String text) {
        return "<p>" + android.text.TextUtils.htmlEncode(text).replace("\n", "<br>") + "</p>";
    }

    /** The answered message as the reply header shows it, when it is still on screen. */
    private io.github.baba983.nativedo.core.model.ChatReplyTarget replyPreview(Long id) {
        int index = id == null ? -1 : indexOfMessage(id);
        if (index < 0) return null;
        ChatMessage target = chatMessages.get(index);
        return new io.github.baba983.nativedo.core.model.ChatReplyTarget(
                target.getId(), target.getCooked(), target.getMessage(), target.getUser());
    }

    /** Whether [object] has only a local id: still being sent, or failed. */
    private static boolean isPending(MessageObject object) {
        return object != null && object.messageOwner != null && object.messageOwner.id < 0;
    }

    private boolean canPostToChannel() {
        return !inPreviewMode && lastSessionState instanceof AppSessionState.Authenticated && channel != null && channel.getCanPost();
    }

    private MessageObject selectedReplyTarget() {
        long id = picks.singleId();
        if (id <= 0 || !canPostToChannel() || channel.getUserSilenced()
                || sending || editingMessage != null || hasVoiceTake()) return null;
        int index = indexOfMessage(id);
        return index >= 0 && pickableId(bubbles.get(index)) == id ? bubbles.get(index) : null;
    }

    private void updateComposerVisibility() {
        boolean canPost = canPostToChannel() && (!sending || editingMessage != null);
        if (inputViews != null) {
            inputViews.setVisibility(canPost ? View.VISIBLE : View.GONE);
        }
        if (selectionActions != null) {
            selectionActions.showReplyButton(selectedReplyTarget() != null, selectionActions.getVisibility() == View.VISIBLE);
            selectionActions.setVisibility(picks.isActive() ? View.VISIBLE : View.GONE);
        }
        if (attachmentStrip != null) {
            if (picks.isActive() || editingMessage != null) attachmentStrip.setVisibility(View.GONE);
            else attachmentStrip.bind(stagedAttachments.items());
        }
        if (listView != null) {
            listView.setSwipeReplyListener(canPost && !picks.isActive() && editingMessage == null ? this::onSwipeReply : null);
        }
        applyListPadding();
    }

    private void updateComposerActions() {
        if (composer == null) {
            return;
        }
        boolean editing = editingMessage != null;
        composer.sendButtonContainer.setVisibility(editing ? View.GONE : View.VISIBLE);
        editDone.setVisibility(editing ? View.VISIBLE : View.GONE);
        editDone.setEnabled(editing && !sending && composer.hasText()
                && !composer.getFieldText().toString().trim().isEmpty());
        // Permission hides the whole input host in updateComposerVisibility. Do not hide the
        // upstream mic/send child while the channel is loading: checkSendButton relies on its
        // previous visibility to transition between the two controls once the channel arrives.
        // A staged file is content on its own, so the field's own Send stands in for the mic even
        // when the text is empty; that press is the only write.
        composer.setForceShowSendButton(!stagedAttachments.isEmpty(), false);
        composer.checkSendButton(false);
    }

    private void onSwipeReply(ChatMessageCell cell) {
        replyTo(cell.getMessageObject());
    }

    void replyTo(MessageObject object) {
        int index = bubbles.indexOf(object);
        if (index < 0 || isPending(object) || !isComposerShown() || sending || editingMessage != null
                || selection.isInSelectionMode()) return;
        replyTargetId = chatMessages.get(index).getId();
        bindReplyTarget();
        saveDraft();
        composer.setFieldFocused();
        AndroidUtilities.showKeyboard(composer.getEditField());
    }

    // Multi-select hides the composer without revoking permission to reply.
    private boolean canQuoteMessage(MessageObject source) {
        return composer != null && canPostToChannel() && !sending && !hasVoiceTake()
                && editingMessage == null && pickableId(source) != 0;
    }

    private void bindReplyTarget() {
        if (replyTargetId == null || replyPanel == null) return;
        long id = replyTargetId;
        int index = indexOfMessage(id);
        ChatMessage target = index < 0 ? null : chatMessages.get(index);
        String who = target == null || target.getUser() == null ? "消息" : target.getUser().getUsername();
        replyPanel.show("回复 " + who, target == null ? "#" + id : excerptOf(target), () -> jumpToMessage(id), () -> {
            int at = indexOfMessage(id);
            if (replyTargetId == null || replyTargetId != id || at < 0 || selection.isInSelectionMode()) return null;
            MessageObject source = bubbles.get(at);
            if (!canQuoteMessage(source) || !SiteTextSelection.hasText(source)) return null;
            return source;
        }, this::formatQuote);
    }

    private String formatQuote(MessageObject message, String text) {
        return "> " + text.replace("\n", "\n> ");
    }

    private void startTextSelection(ChatMessageCell cell, MessageObject object) {
        if (cell.getMessageObject() != object || !bubbles.contains(object)) return;
        // A folded quote's hidden lines would be highlighted over the rows below it.
        if (DiscourseRows.unfoldQuotes(object, users)) {
            boolean pinnedBottom = cell.isPinnedBottom();
            boolean pinnedTop = cell.isPinnedTop();
            cell.forceResetMessageObject();
            cell.setMessageObject(object, null, pinnedBottom, pinnedTop, false);
            object.richLayout.attach(cell);
            cell.requestLayout();
        }
        cell.post(() -> {
            if (cell.getMessageObject() == object) selection.selectVisibleText(cell);
        });
    }

    private void jumpToMessage(long id) {
        jumpToMessage(id, null);
    }

    /**
     * Goes to a message, as ChatActivity's {@code scrollToMessageId}: a loaded one scrolls into view
     * and flashes; one outside the window is read around it, replacing the window, and landed on.
     * [fromId], the message whose reply was tapped, is where the page-down button returns.
     */
    private void jumpToMessage(long id, Long fromId) {
        if (fromId != null) {
            returnToMessageId = fromId;
            showPending();
        }
        if (indexOfMessage(id) >= 0) {
            scrollToMessage(id);
            return;
        }
        if (loading || sending) {
            return;
        }
        landOnMessageId = id;
        loadMessages(id, null, true);
    }

    /** Scrolls a loaded message into view below the top edge and flashes it. */
    private void scrollToMessage(long id) {
        int index = indexOfMessage(id);
        if (index < 0 || listView == null) return;
        LinearLayoutManager manager = (LinearLayoutManager) listView.getLayoutManager();
        manager.scrollToPositionWithOffset(messagePosition(index), AndroidUtilities.dp(24));
        listView.postOnAnimation(() -> {
            int current = indexOfMessage(id);
            if (current < 0 || isFinished) return;
            View row = manager.findViewByPosition(messagePosition(current));
            if (row instanceof ChatMessageCell) ((ChatMessageCell) row).setHighlightedAnimated();
        });
    }

    /** [id] when it is loaded, else the first loaded message after it (a deleted original's place). */
    private long nearestLoaded(long id) {
        for (ChatMessage message : chatMessages) {
            if (message.getId() >= id) return message.getId();
        }
        return chatMessages.isEmpty() ? id : chatMessages.get(chatMessages.size() - 1).getId();
    }

    private void clearReplyTarget() {
        replyTargetId = null;
        if (editingMessage != null) {
            endEdit();
            return;
        }
        if (replyPanel != null) replyPanel.hide();
    }

    private String ownUsername() {
        SessionSnapshot owner = container == null ? null : container.getSessionStore().snapshot();
        return owner == null || owner.getUsername() == null ? "" : owner.getUsername();
    }

    private boolean isOwn(ChatMessage message) {
        String own = ownUsername();
        return !own.isEmpty() && message.getUser() != null && own.equals(message.getUser().getUsername());
    }

    /** Puts the reader's own message into the composer, as ChatActivity's edit mode does. */
    private void startEdit(MessageObject object) {
        int index = bubbles.indexOf(object);
        if (index < 0 || composer == null || !isComposerShown() || sending) return;
        ChatMessage message = chatMessages.get(index);
        if (editingMessage == null) {
            draftBeforeEdit = new android.text.SpannableStringBuilder(composer.getEditField().getText());
        }
        replyTargetId = null;
        editingMessage = message;
        updateComposerVisibility();
        composer.setFieldText(message.getMessage());
        bindEditPanel();
        composer.setFieldFocused();
        AndroidUtilities.showKeyboard(composer.getEditField());
    }

    private void bindEditPanel() {
        long id = editingMessage.getId();
        replyPanel.showEdit("编辑消息", excerptOf(editingMessage), () -> jumpToMessage(id));
        updateComposerActions();
    }

    private void setSendingEdit(boolean pending) {
        sending = pending;
        // An already open picker can still insert into a disabled field.
        if (pending && composerTools != null) composerTools.onBackPressed(true);
        editDone.setContentDescription(pending ? "正在提交修改" : "提交修改");
        editDone.setLoading(pending, ChatActivityEnterView.SendButton.INFINITE_LOADING);
        composer.getEditField().setEnabled(!pending);
        composer.getEmojiButton().setEnabled(!pending);
        composer.getAttachButton().setEnabled(!pending);
        replyPanel.setCancelEnabled(!pending);
        updateComposerActions();
    }

    private void forgetEdit() {
        editingMessage = null;
        detachedEdit = null;
        draftBeforeEdit = null;
    }

    private void endEdit() {
        CharSequence draft = draftBeforeEdit;
        forgetEdit();
        updateComposerVisibility();
        // setFieldText synchronously saves the draft, including the current reply target.
        restoreDraftReplyTarget();
        if (replyTargetId == null && replyPanel != null) replyPanel.hide();
        if (composer != null) composer.setFieldText(draft == null ? "" : draft);
        updateComposerActions();
    }

    /** The reply target the saved draft carried, back on the panel after an edit. */
    private void restoreDraftReplyTarget() {
        if (container == null || draftOwner == null) return;
        io.github.baba983.nativedo.feature.chat.data.ChatDraft draft = container.getChatDraftStore().load(draftOwner);
        if (draft != null && draft.getInReplyToId() != null) {
            replyTargetId = draft.getInReplyToId();
            bindReplyTarget();
        }
    }

    /**
     * A reaction, edit or delete. The site re-checks every permission; on success the window is read
     * again around the message so the cooked result, chips and edit mark are the site's own.
     */
    private void writeChange(long id, String kind, String value, boolean add, Runnable done) {
        if (container == null) return;
        final int epoch = loadEpoch;
        final ChatMessage edit = kind.equals("edit") ? editingMessage : null;
        ChatLoader.write(container, channelId, id, kind, value, add, () -> {
            if (epoch != loadEpoch || isFinished || edit != null && edit != editingMessage) return kotlin.Unit.INSTANCE;
            if (kind.equals("delete")) removeLiveMessage(id);
            if (add && kind.equals("react") && listView != null) {
                for (int i = 0; i < listView.getChildCount(); i++) {
                    if (!(listView.getChildAt(i) instanceof ChatMessageCell cell)) continue;
                    int index = bubbles.indexOf(cell.getMessageObject());
                    if (index >= 0 && chatMessages.get(index).getId() == id) {
                        io.github.baba983.nativedo.topic.DiscourseReactionUi.animateReaction(
                                cell, container, value, ChatRows.emojiCatalog(container));
                        break;
                    }
                }
            }
            if (edit != null) setSendingEdit(false);
            if (done != null) done.run();
            else loadMessages(id, null, true);
            return kotlin.Unit.INSTANCE;
        }, error -> {
            if (epoch != loadEpoch || isFinished || edit != null && edit != editingMessage) return kotlin.Unit.INSTANCE;
            if (edit != null) setSendingEdit(false);
            showError(kind.equals("react") ? "回应失败" : kind.equals("edit") ? "编辑失败" : "删除失败", error);
            return kotlin.Unit.INSTANCE;
        });
    }

    /** Toggles [emoji] the way a reaction chip does: off when the reader is already among them. */
    private void toggleReaction(MessageObject object, String emoji) {
        int index = bubbles.indexOf(object);
        if (index < 0 || isPending(object) || channel == null || !channel.isJoined() || channel.getUserSilenced()) return;
        ChatMessage message = chatMessages.get(index);
        boolean reacted = false;
        for (io.github.baba983.nativedo.core.model.PostReaction r : message.getReactions()) {
            if (r.getId().equals(emoji)) reacted = r.getReacted();
        }
        writeChange(message.getId(), "react", emoji, !reacted, null);
    }

    /**
     * Reports a message. Its reasons are read again first: one that arrived live came without them,
     * and a report made meanwhile leaves none.
     */
    private void report(ChatMessage message) {
        final int epoch = loadEpoch;
        final int generation = container.getSessionCoordinator().currentRequestContext().getGeneration();
        java.util.function.BooleanSupplier current = () -> !isFinished && epoch == loadEpoch && container != null
                && generation == container.getSessionCoordinator().currentRequestContext().getGeneration();
        final long id = message.getId();
        final String author = message.getUser() == null ? "" : message.getUser().getUsername();
        ChatLoader.INSTANCE.messages(container, channelId, id, null, null, page -> {
            if (!current.getAsBoolean()) return kotlin.Unit.INSTANCE;
            List<String> keys = new ArrayList<>();
            for (ChatMessage read : page.getMessages()) {
                if (read.getId() == id) keys.addAll(read.getReportKeys());
            }
            io.github.baba983.nativedo.topic.DiscourseReportUi.show(this, container, author, current,
                    reason -> keys.contains(reason.getKey()),
                    (reason, words, done, failed) -> {
                        ChatLoader.INSTANCE.report(container, channelId, id, reason.getId(), words, () -> {
                            done.run();
                            return kotlin.Unit.INSTANCE;
                        }, error -> {
                            failed.accept(error);
                            return kotlin.Unit.INSTANCE;
                        });
                    });
            return kotlin.Unit.INSTANCE;
        }, error -> {
            if (current.getAsBoolean()) io.github.baba983.nativedo.topic.DiscourseReportUi.showFailure(this, error);
            return kotlin.Unit.INSTANCE;
        });
    }

    private void confirmDelete(MessageObject object) {
        int index = bubbles.indexOf(object);
        if (index < 0 || getParentActivity() == null) return;
        long id = chatMessages.get(index).getId();
        AlertDialog dialog = new AlertDialog.Builder(getParentActivity(), resourceProvider)
                .setTitle("删除消息")
                .setMessage("确定要删除这条消息吗？")
                .setPositiveButton("删除", (d, w) -> writeChange(id, "delete", null, false, null))
                .setNegativeButton("取消", null)
                .create();
        showDialog(dialog);
        dialog.redPositive();
    }

    /** The site's own permalink for a message: /chat/c/{slug}/{channel}/{message}. */
    private String messageLink(MessageObject object) {
        int index = bubbles.indexOf(object);
        if (index < 0 || container == null) return null;
        String slug = channel == null || channel.getSlug().isEmpty() ? "-" : channel.getSlug();
        return container.getBaseUrl().replaceAll("/+$", "") + "/chat/c/" + slug + "/" + channelId
                + "/" + chatMessages.get(index).getId();
    }

    private void shareText(String text) {
        if (getParentActivity() == null || text.isEmpty()) return;
        android.content.Intent send = new android.content.Intent(android.content.Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(android.content.Intent.EXTRA_TEXT, text);
        getParentActivity().startActivity(android.content.Intent.createChooser(send, "分享"));
    }

    /**
     * ChatActivity's multi-message copy: each picked message, in channel order, as its author and
     * its rendered text, separated by a blank line.
     */
    private CharSequence textOfPicked(java.util.Set<Long> selectedIds) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < chatMessages.size(); i++) {
            ChatMessage message = chatMessages.get(i);
            if (!selectedIds.contains(message.getId())) continue;
            MessageObject bubble = bubbles.get(i);
            CharSequence text = bubble.richLayout != null && bubble.richLayout.joinedText.length() > 0
                    ? bubble.richLayout.joinedText : excerptOf(message);
            if (out.length() > 0) out.append("\n\n");
            if (selectedIds.size() > 1 && message.getUser() != null) {
                out.append(message.getUser().getUsername()).append(":\n");
            }
            out.append(text);
        }
        return out;
    }

    /** What the action mode knows a bubble by; a message still on its way out cannot be picked. */
    private long pickableId(MessageObject object) {
        int index = bubbles.indexOf(object);
        return index < 0 || isPending(object) || isFinished ? 0 : chatMessages.get(index).getId();
    }

    /**
     * Scrolls to the first message of [dayStart]. When the loaded window starts inside
     * that day and older history exists, it pages back with the ordinary past cursor until the day
     * begins, so the live tail and read position stay as they were.
     */
    private void jumpToDay(int dayStart) {
        if (listView == null || bubbles.isEmpty() || picks.isActive()) return;
        pendingJumpDay = 0;
        int index = 0;
        while (index < bubbles.size() && bubbles.get(index).messageOwner.date < dayStart) index++;
        if (index == bubbles.size() || LoadedDays.midnight(bubbles.get(index).messageOwner.date) != dayStart) return;
        if (index == 0 && canLoadMorePast && !loading && !sending && !loadingNewer) {
            pendingJumpDay = dayStart;
            if (!loadingOlder) loadMessages(chatMessages.get(0).getId(), "past", false);
            return;
        }
        long id = chatMessages.get(index).getId();
        LinearLayoutManager manager = (LinearLayoutManager) listView.getLayoutManager();
        listView.stopScroll();
        clearFloatingDate();
        int start = index == 0 ? messageRowOffset() : messagePosition(index - 1) + 1;
        manager.scrollToPositionWithOffset(start, AndroidUtilities.dp(4));
        listView.postOnAnimation(() -> {
            int current = indexOfMessage(id);
            if (current < 0 || isFinished) return;
            View row = manager.findViewByPosition(messagePosition(current));
            if (row instanceof ChatMessageCell) ((ChatMessageCell) row).setHighlightedAnimated();
        });
    }

    private String excerptOf(ChatMessage message) {
        String text = message.getMessage();
        if (text == null || text.isEmpty()) {
            text = message.getCooked().replaceAll("<[^>]+>", "");
        }
        return text.length() > 40 ? text.substring(0, 40) : text;
    }

    private void showError(String title, Throwable error) {
        if (getParentActivity() == null) {
            return;
        }
        FileLog.e(title, error);
        AlertDialog.Builder builder = new AlertDialog.Builder(getParentActivity());
        builder.setTitle(title);
        builder.setMessage(io.github.baba983.nativedo.topic.TopicLoadFailure.textOf(error));
        builder.setPositiveButton("好", null);
        showDialog(builder.create());
    }

    // ---------------------------------------------------------------------------------------------
    // Draft
    // ---------------------------------------------------------------------------------------------

    /** Whose draft and unsent messages this screen shows, and hears the answers of. */
    private void setDraftOwner(io.github.baba983.nativedo.feature.chat.data.ChatDraftKey owner) {
        if (inPreviewMode && owner != null) return;
        draftOwner = owner;
        container.getChatOutbox().listen(outgoingListener, owner);
    }

    private void saveDraft() {
        if (editingMessage != null || composer == null) return;
        if (container == null || channelId <= 0L || draftOwner == null) {
            return;
        }
        String raw = sendingText != null ? sendingText : DiscourseComposerMarkdown.raw(composer.getFieldText());
        container.getChatDraftStore().save(draftOwner,
                new io.github.baba983.nativedo.feature.chat.data.ChatDraft(raw, replyTargetId));
    }

    private io.github.baba983.nativedo.feature.chat.data.ChatDraftKey draftKey() {
        String username = container.getSessionStore().snapshot() == null
                ? "" : container.getSessionStore().snapshot().getUsername();
        return new io.github.baba983.nativedo.feature.chat.data.ChatDraftKey(
                container.getBaseUrl(), username == null ? "" : username, channelId);
    }

    private void restoreDraft() {
        if (container == null || composer == null || channelId <= 0L || draftOwner == null) {
            return;
        }
        if (editingMessage != null && detachedEdit != null) {
            composer.setFieldText(detachedEdit, true, true);
            detachedEdit = null;
            var field = composer.getEditField();
            if (editStart >= 0 && editEnd >= 0) {
                field.setSelection(Math.min(editStart, field.length()), Math.min(editEnd, field.length()));
            }
            bindEditPanel();
            return;
        }
        io.github.baba983.nativedo.feature.chat.data.ChatDraft draft =
                container.getChatDraftStore().load(draftOwner);
        replyTargetId = draft.getInReplyToId();
        if (!draft.getRaw().isEmpty()) {
            composer.setFieldText(draft.getRaw(), true, true);
        }
        bindReplyTarget();
        updateComposerActions();
    }

    // ---------------------------------------------------------------------------------------------
    // Live updates
    // ---------------------------------------------------------------------------------------------

    private void startLiveUpdates() {
        closeLiveHolder();
        if (inPreviewMode) return;
        if (container == null || channel == null || !(lastSessionState instanceof AppSessionState.Authenticated)) {
            return;
        }
        MessageBusClient client = container.getMessageBusSession().getRunningClient();
        if (client == null) {
            // No foreground poller (signed out, backgrounded, or the bootstrap has not landed): the
            // screen falls back to explicit refresh and never claims a background push.
            return;
        }
        long seed = channel.getChannelMessageBusLastId() == null
                ? MessageBusClient.INITIAL_LAST_ID : channel.getChannelMessageBusLastId();
        long seedNew = channel.getNewMessagesBusLastId() == null
                ? MessageBusClient.INITIAL_LAST_ID : channel.getNewMessagesBusLastId();
        final int epoch = loadEpoch;
        liveHolder = new ChatChannelStateHolder(client, channelId, seed, seedNew,
                event -> onLiveEvent(event, epoch));
    }

    private kotlin.Unit onLiveEvent(ChatLiveEvent event, int epoch) {
        // The holder runs on the poller's dispatcher; the view tree is the main thread's.
        AndroidUtilities.runOnUIThread(() -> {
            if (epoch == loadEpoch) applyLiveEvent(event);
        });
        return kotlin.Unit.INSTANCE;
    }

    private void applyLiveEvent(ChatLiveEvent event) {
        if (event.getDeletedId() != null) {
            removeLiveMessage(event.getDeletedId());
            return;
        }
        ChatMessage message = event.getMessage();
        if (message == null) {
            return;
        }
        // Replace an edited message in place, or append a new one; never draw a message twice.
        int index = indexOfMessage(message.getId());
        if (index >= 0) {
            applyLiveEdit(index, message);
        } else if (canLoadMoreFuture) {
            // Below a window that is not the tail: appending would leave a gap. It is counted, and
            // paging forward (or the button) reads it in its place.
            if (!seenIds.contains(message.getId()) && countedArrivals.add(message.getId())) {
                pendingCount++;
                showPending();
            }
        } else if (seenIds.add(message.getId())) {
            appendLiveMessage(message);
            dropLanded();
        }
    }

    /**
     * An edit changes one row. The row keeps its {@link MessageObject}; only the rich body it draws
     * is swapped for the freshly prepared one and the row is laid out again where it sits. Every
     * other message keeps its own object, and nothing is notified to the adapter, so no row is
     * removed, inserted or recycled (which a plain {@code notifyItemChanged} would do through the
     * list's item animator).
     */
    private void applyLiveEdit(int index, ChatMessage message) {
        chatMessages.set(index, message);
        if (replyTargetId != null && replyTargetId == message.getId()) bindReplyTarget();
        PreparedPostBody body = prepareBody(message);
        MessageObject rebuilt = buildBubble(message, body);
        MessageObject target = bubbles.get(index);
        selection.checkDataChanged(target);
        bodies.set(index, body);
        target.messageOwner.rich_message = rebuilt.messageOwner.rich_message;
        target.generateLayout(null);
        fetchMessageMedia(index);
        for (TLRPC.User user : users.values()) {
            getMessagesController().putUser(user, true);
        }
        invalidateRow(messagePosition(index));
        fetchAvatars();
        refreshLocalCandidates();
    }

    /**
     * A message that arrived live: appended below what is already drawn. A reader at the bottom
     * follows it and it is seen; a reader anywhere else keeps their place and the button counts it.
     */
    private void appendLiveMessage(ChatMessage message) {
        boolean wasAtBottom = isAtBottom();
        chatMessages.add(message);
        PreparedPostBody body = prepareBody(message);
        bodies.add(body);
        bubbles.add(buildBubble(message, body));
        int position = messageRowOffset() + appendMessageRow();
        fetchMessageMedia(bodies.size() - 1);
        for (TLRPC.User user : users.values()) {
            getMessagesController().putUser(user, true);
        }
        MessageAdapter adapter = messageAdapter();
        if (adapter != null && stateUi == null) {
            adapter.notifyItemRangeInserted(position, adapter.getItemCount() - position);
            // The run boundary above the new message may have changed: its bottom pin is recomputed.
            if (chatMessages.size() >= 2 && joinsPrevious(chatMessages.size() - 1)) {
                invalidateRow(messagePosition(bubbles.size() - 2));
            }
        }
        fetchAvatars();
        refreshLocalCandidates();
        if (message.getId() < 0) {
            // The reader's own message being sent: they follow it wherever they were reading.
            scrollToNewest(false);
            clearPending();
        } else if (wasAtBottom) {
            scrollToNewest(false);
            creditAfterLayout = true;
            clearPending();
        } else {
            pendingCount++;
            showPending();
        }
    }

    /**
     * Removes the one message a deletion names, with a scoped removal notice: every other row keeps
     * its object and place, and the neighbour's run boundary is recomputed.
     */
    private void removeLiveMessage(long deletedId) {
        picks.remove(deletedId);
        if (returnToMessageId != null && returnToMessageId == deletedId) returnToMessageId = null;
        if (editingMessage != null) {
            // An edit temporarily hides the saved draft's reply, even if it names this same row.
            if (draftOwner != null) {
                var store = container.getChatDraftStore();
                var draft = store.load(draftOwner);
                if (draft.getInReplyToId() != null && draft.getInReplyToId() == deletedId) {
                    store.save(draftOwner, draft.copy(draft.getRaw(), null));
                }
            }
            if (editingMessage.getId() == deletedId) {
                if (sending) setSendingEdit(false);
                endEdit();
            }
        }
        if (replyTargetId != null && replyTargetId == deletedId) {
            clearReplyTarget();
            saveDraft();
        }
        int index = indexOfMessage(deletedId);
        if (index < 0) {
            return;
        }
        selection.checkDataChanged(bubbles.get(index));
        int removedPosition = messagePosition(index);
        boolean changesDivider = startsDay(index) || index + 1 < bubbles.size() && startsDay(index + 1)
                || deletedId == firstUnreadId;
        ChatMessage removed = chatMessages.remove(index);
        seenIds.remove(removed.getId());
        bubbles.remove(index);
        if (deletedId == firstUnreadId) {
            firstUnreadId = 0;
            for (int i = index; i < chatMessages.size(); i++) {
                ChatMessage candidate = chatMessages.get(i);
                if (candidate.getId() > 0 && !isOwn(candidate)) {
                    firstUnreadId = candidate.getId();
                    break;
                }
            }
        }
        if (index < bodies.size()) {
            bodies.remove(index);
        }
        rebuildMessageRows();
        refreshLocalCandidates();
        MessageAdapter adapter = messageAdapter();
        if (adapter != null && stateUi == null) {
            if (changesDivider) {
                adapter.notifyDataSetChanged();
                return;
            }
            adapter.notifyItemRemoved(removedPosition);
            if (index > 0) {
                invalidateRow(messagePosition(index - 1));
            }
            if (index < bubbles.size()) {
                invalidateRow(messagePosition(index));
            }
        }
    }

    /** The adapter, when the list has one; null before the screen is built. */
    private MessageAdapter messageAdapter() {
        if (listView == null || !(listView.getAdapter() instanceof MessageAdapter)) {
            return null;
        }
        return (MessageAdapter) listView.getAdapter();
    }

    /** Re-lays-out and redraws the row at [adapterPosition] without touching the adapter. */
    private void invalidateRow(int adapterPosition) {
        if (listView == null || listView.getLayoutManager() == null) {
            return;
        }
        RecyclerView.ViewHolder holder = listView.findViewHolderForAdapterPosition(adapterPosition);
        View view = holder == null ? null : holder.itemView;
        if (view instanceof ChatMessageCell) {
            ChatMessageCell cell = (ChatMessageCell) view;
            cell.forceResetMessageObject();
            int index = messageIndex(adapterPosition);
            cell.setMessageObject(bubbles.get(index), null,
                    joinsPrevious(index + 1), joinsPrevious(index), false);
            view.requestLayout();
            view.invalidate();
        }
    }

    private void closeLiveHolder() {
        if (liveHolder != null) {
            liveHolder.close();
            liveHolder = null;
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Insets / layout
    // ---------------------------------------------------------------------------------------------

    @Override
    public boolean isSupportEdgeToEdge() {
        return true;
    }

    @Override
    public org.telegram.ui.ActionBar.EdgeToEdgeSupportMode getEdgeToEdgeSupportMode() {
        return org.telegram.ui.ActionBar.EdgeToEdgeSupportMode.FULL;
    }

    @Override
    public boolean drawEdgeNavigationBar() {
        return false;
    }

    @Override
    public void onInsets(int left, int top, int right, int bottom) {
        super.onInsets(left, top, right, bottom);
        navigationBarHeight = bottom;
        applyListPadding();
    }

    private void applyListPadding() {
        if (listView == null) {
            return;
        }
        // The header floats over the list, so the first message starts below it: the bar's own
        // measured height (the status bar is already in it) plus the 4dp upstream's lists keep.
        // The player strip hangs under it while audio plays.
        int header = actionBarHeight();
        if (audioBar != null) {
            audioBar.placeUnder(header);
            header += audioBar.occupiedHeight();
        }
        int top = AndroidUtilities.dp(4) + header;
        if (picks.isActive()) {
            int bottom = bottomInset() + AndroidUtilities.dp(ChatInputViewsContainer.INPUT_BUBBLE_BOTTOM);
            selectionActions.setTranslationY(-bottom);
            listView.setChatPaddings(top, bottom + AndroidUtilities.dp(54), false);
        } else {
            listView.setChatPaddings(top, composerTools == null ? bottomInset() : composerTools.updatePosition(), true);
        }
        if (fadeView != null) {
            fadeView.setFadeZoneTop(header + AndroidUtilities.dp(7 - 6));
            fadeView.setFadeZoneBottom(listView.getPaddingBottom());
        }
        // The date pill and the reply strip are bands of the list's own top edge; they move down
        // with the floating bar instead of drawing under it.
        if (floatingDateView != null) {
            floatingDateView.setTranslationY(header);
        }
        // ChatActivity.updatePagedownButtonsPosition moves the stack without a layout pass per frame.
        if (pendingButtons != null) pendingButtons.setTranslationY(-listView.getPaddingBottom());
    }

    /** What takes the bottom of the screen under the composer: the keyboard, or the navigation bar. */
    private int bottomInset() {
        return inputInsets == null ? navigationBarHeight
                : Math.max(navigationBarHeight, Math.round(inputInsets.getAnimatedMaxBottomInset()));
    }

    /** The bar's measured height; before the first layout its resting one, as upstream reads it. */
    private int actionBarHeight() {
        return actionBar != null && actionBar.getMeasuredHeight() > 0
                ? actionBar.getMeasuredHeight()
                : org.telegram.ui.ActionBar.ActionBar.getCurrentActionBarHeight() + AndroidUtilities.statusBarHeight;
    }

    /**
     * ChatActivity.updateBackground (44180-44191): the frame paints the cached chat wallpaper
     * under the posts (gray underneath until the drawable lands), and the glass host samples
     * the same drawable, so header capsules, fade band and rows share one backdrop. Without
     * this the middle of the chat is a flat gray plate while the fade band floats its green
     * tone over the rows at the top edge.
     */
    private void updateBackground() {
        if (contentView == null) {
            return;
        }
        final android.graphics.drawable.Drawable wallpaper = Theme.getCachedWallpaper();
        contentView.setBackgroundColor(getThemedColor(Theme.key_windowBackgroundGray));
        contentView.setBackgroundImage(wallpaper, Theme.isWallpaperMotion());
        if (glassHost != null) {
            glassHost.setWallpaperDrawable(wallpaper);
        }
    }

    private void updateColors() {
        updateBackground();
        if (actionBar != null) {
            actionBar.setItemsColor(getThemedColor(Theme.key_actionBarDefaultIcon), false);
            actionBar.updateColors();
        }
        if (avatarContainer != null) {
            avatarContainer.updateColors();
            avatarContainer.setTitleColors(
                    getThemedColor(Theme.key_actionBarDefaultTitle),
                    getThemedColor(Theme.key_actionBarDefaultSubtitle));
            // The dots carry their own paint, so redrawing the header line recolours them too.
            updateTypingSubtitle();
        }
        if (glassHost != null) glassHost.updateColors();
        if (fadeView != null) fadeView.updateColors();
        if (inputViews != null) inputViews.updateColors();
        if (pendingButtons != null) pendingButtons.updateColors();
        if (selectionActions != null) selectionActions.updateColors();
        if (composer != null) {
            composer.updateColors();
            composer.getEditField().setTextColor(getThemedColor(Theme.key_chat_messagePanelText));
            composer.getEditField().setHintTextColor(getThemedColor(Theme.key_chat_messagePanelHint));
            composer.getEditField().setCursorColor(getThemedColor(Theme.key_chat_messagePanelCursor));
        }
        if (attachmentStrip != null) {
            attachmentStrip.updateColors();
        }
        if (floatingDateView != null) {
            // The capsule reads the shared service paints at draw time (ChatActionCell.drawBackground),
            // so a redraw is the whole recolor.
            floatingDateView.invalidate();
        }
        notifyRowsChanged();
    }

    // ---------------------------------------------------------------------------------------------
    // Test hooks
    // ---------------------------------------------------------------------------------------------

    ComposerVoiceController voiceControllerForTest() {
        return voice();
    }

    int messageCount() {
        return chatMessages.size();
    }

    boolean isComposerShown() {
        return !picks.isActive() && inputViews != null && inputViews.getVisibility() == View.VISIBLE;
    }

    /** What the message menu must stay above: the composer island and what it rides on. */
    private int bottomInputHeight() {
        return listView == null ? bottomInset() : listView.getPaddingBottom();
    }

    void sendForTest() {
        composer.sendMessage();
    }

    /** How many files are staged for the next message. */
    int stagedAttachmentCountForTest() {
        return stagedAttachments.count();
    }

    ChatAttachmentState stagedAttachmentStateForTest(int index) {
        return index >= 0 && index < stagedAttachments.count()
                ? stagedAttachments.items().get(index).getState() : null;
    }

    /** The private copy behind a staged chip, so a test can tell a kept file from a deleted one. */
    java.io.File stagedAttachmentFileForTest(int index) {
        return index >= 0 && index < stagedAttachments.count()
                ? stagedAttachments.items().get(index).getFile() : null;
    }

    boolean isAttachmentStripShownForTest() {
        return attachmentStrip != null && attachmentStrip.getVisibility() == View.VISIBLE;
    }

    void setComposerTextForTest(CharSequence text) {
        if (composer != null) {
            composer.setFieldText(text);
        }
    }

    /** The composer's current text, for a test that wants to know a refused write kept it. */
    String composerTextForTest() {
        if (composer == null || composer.getFieldText() == null) {
            return "";
        }
        return DiscourseComposerMarkdown.raw(composer.getFieldText());
    }

    private String statusLabel(ChatChannel channel) {
        if (!channel.isJoined()) {
            return channel.getCanJoin() ? "未加入" : "只读频道";
        }
        switch (channel.getStatus()) {
            case "read_only":
                return "只读";
            case "closed":
                return "已关闭";
            case "archived":
                return "已归档";
            case "open":
                ChatUser peer = ChatRows.avatarUser(channel);
                if (peer != null) return "@" + peer.getUsername();
            default:
                return channel.getMembershipsCount() + " 人";
        }
    }

    /** The note a non-message row shows, or null when there is nothing to say. */
    private String noteText() {
        if (channel == null) {
            return null;
        }
        if (!channel.isJoined()) {
            return channel.getCanJoin() ? "未加入，点一下加入" : "该频道不可加入";
        }
        if (!channel.isOpen()) {
            return "频道当前为" + statusLabel(channel) + "，无法发言";
        }
        return null;
    }

    private boolean isNoteTappable() {
        return channel != null && !channel.isJoined() && channel.getCanJoin();
    }

    private void onStateAction() {
        if (stateUi == null) {
            return;
        }
        SessionUiAction action = SessionUi.action(stateUi);
        if (action == SessionUiAction.Retry) {
            stateUi = null;
            notifyRowsChanged();
            if (channel == null) {
                loadChannel();
            } else {
                loadMessages(null, null, true);
            }
            return;
        }
        openRecovery(action == SessionUiAction.OpenVerification);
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
        loadChannel();
    }

    // ---------------------------------------------------------------------------------------------
    // Adapter
    // ---------------------------------------------------------------------------------------------

    private boolean hasNoteRow() {
        return stateUi == null && noteText() != null;
    }

    private int messageRowOffset() {
        return hasNoteRow() ? 1 : 0;
    }

    // Store message positions without the optional channel note. A binary search miss gives
    // the message immediately after a date or unread row, without treating either as a message.
    private void rebuildMessageRows() {
        messageRows.clear();
        while (messageRows.size() < bubbles.size()) appendMessageRow();
    }

    private int appendMessageRow() {
        int index = messageRows.size();
        int start = index == 0 ? 0 : messageRows.get(index - 1) + 1;
        messageRows.add(start + (startsDay(index) ? 1 : 0)
                + (chatMessages.get(index).getId() == firstUnreadId ? 1 : 0));
        return start;
    }

    private int messagePosition(int index) {
        return messageRowOffset() + messageRows.get(index);
    }

    private int messageIndex(int position) {
        return java.util.Collections.binarySearch(messageRows, position - messageRowOffset());
    }

    private int firstMessagePosition(LinearLayoutManager manager) {
        int first = manager.findFirstVisibleItemPosition();
        if (first < 0 || messageRows.isEmpty()) return RecyclerView.NO_POSITION;
        int index = messageIndex(first);
        return index >= 0 ? first : messagePosition(~index);
    }

    private class MessageAdapter extends RecyclerListView.SelectionAdapter {

        @Override
        public long getItemId(int position) {
            if (stateUi != null || position < messageRowOffset()) return RecyclerView.NO_ID;
            int index = messageIndex(position);
            if (index >= 0) return chatMessages.get(index).getId();
            return position == unreadRow() ? Long.MIN_VALUE : Long.MIN_VALUE + 1L + bubbles.get(~index).dateKeyInt;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Context context = parent.getContext();
            if (viewType == TYPE_DATE || viewType == TYPE_UNREAD) {
                View cell = viewType == TYPE_DATE ? new ChatActionCell(context, false, new DatePillThemeProvider())
                        : new org.telegram.ui.Cells.ChatUnreadCell(context, resourceProvider);
                cell.setLayoutParams(new RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                return new RecyclerListView.Holder(cell);
            }
            if (viewType == TYPE_NOTE || viewType == TYPE_STATE) {
                TextInfoPrivacyCell cell = new TextInfoPrivacyCell(context, resourceProvider);
                cell.setLayoutParams(new RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                return new RecyclerListView.Holder(cell);
            }
            ChatMessageCell cell = new PostMediaCell(
                    context, currentAccount, sharedResources, resourceProvider);
            cell.setDelegate(cellDelegate);
            cell.isChat = true;
            cell.hasDiscussion = false;
            cell.linkedChatId = 0;
            cell.setFullyDraw(false);
            cell.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return new RecyclerListView.Holder(cell);
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            if (holder.itemView instanceof TextInfoPrivacyCell) {
                String text = stateUi != null
                        ? SessionUi.text(holder.itemView.getContext(), stateUi).toString()
                        : noteText();
                TextInfoPrivacyCell privacy = (TextInfoPrivacyCell) holder.itemView;
                privacy.setText(text == null ? "" : text);
                if (stateUi != null) {
                    privacy.setOnClickListener(SessionUi.hasAction(stateUi) ? v -> onStateAction() : null);
                } else {
                    privacy.setOnClickListener(isNoteTappable() ? v -> join() : null);
                }
                return;
            }
            int index = messageIndex(position);
            if (holder.itemView instanceof ChatActionCell date) {
                date.setAlpha(1f);
                date.setInvalidateColors(true);
                date.setCustomDate(bubbles.get(~index).messageOwner.date, false, false);
                date.setOnClickListener(view -> {
                    if (view.getAlpha() != 0 && !picks.isActive()) {
                        LoadedDays.show(ChatChannelFragment.this, bubbles, ChatChannelFragment.this::jumpToDay);
                    }
                });
                return;
            }
            if (holder.itemView instanceof org.telegram.ui.Cells.ChatUnreadCell unread) {
                unread.setText("未读消息");
                return;
            }
            if (index < 0 || index >= bubbles.size()) {
                return;
            }
            ChatMessageCell cell = (ChatMessageCell) holder.itemView;
            MessageObject message = bubbles.get(index);
            boolean pinnedTop = joinsPrevious(index);
            boolean pinnedBottom = joinsPrevious(index + 1);
            cell.setMessageObject(message, null, pinnedBottom, pinnedTop, false);
            if (message.richLayout != null) {
                message.richLayout.attach(cell);
            }
            picks.bind(cell);
        }

        @Override
        public int getItemViewType(int position) {
            if (stateUi != null) {
                return TYPE_STATE;
            }
            if (hasNoteRow() && position == 0) {
                return TYPE_NOTE;
            }
            if (messageIndex(position) >= 0) return TYPE_MESSAGE;
            return position == unreadRow() ? TYPE_UNREAD : TYPE_DATE;
        }

        @Override
        public int getItemCount() {
            if (stateUi != null) {
                return 1;
            }
            return messageRows.isEmpty() ? messageRowOffset() : messagePosition(messageRows.size() - 1) + 1;
        }

        @Override
        public boolean isEnabled(RecyclerView.ViewHolder holder) {
            if (stateUi != null) {
                return SessionUi.hasAction(stateUi);
            }
            if (holder.itemView instanceof TextInfoPrivacyCell) {
                return isNoteTappable();
            }
            return holder.itemView instanceof ChatActionCell;
        }
    }

    private boolean joinsPrevious(int index) {
        if (index <= 0 || index >= bubbles.size() || chatMessages.get(index).getId() == firstUnreadId) return false;
        MessageObject before = bubbles.get(index - 1);
        MessageObject after = bubbles.get(index);
        // ChatActivity's five-minute runs stop at a date or unread separator.
        if (before.isOutOwner() != after.isOutOwner() || before.dateKeyInt != after.dateKeyInt
                || before.messageOwner.date <= 0 || after.messageOwner.date <= 0
                || Math.abs(before.messageOwner.date - after.messageOwner.date) > 5 * 60) return false;
        var a = chatMessages.get(index - 1).getUser();
        var b = chatMessages.get(index).getUser();
        if (a == null || b == null) return false;
        if (a.getId() > 0 && b.getId() > 0) return a.getId() == b.getId();
        return !a.getUsername().isEmpty() && a.getUsername().equals(b.getUsername());
    }

    /**
     * Upstream's own callbacks; nothing here invents a path Telegram's cells do not own.
     *
     * <p>Every action belongs to the screen: a tap on a picture opens this client's viewer, a link
     * the site owns leaves for the app's own screens and anything else for the host's browser, and a
     * received voice message's own audio link is played here. A clip this screen fetched may only
     * open something while this screen is still the one in front of the reader.</p>
     */
    /** Static, so audio playing on after the reader left does not keep this screen alive. */
    private static io.github.baba983.nativedo.topic.AudioSource audioSourceOf(
            long channelId, String title, String author, long messageId) {
        return new io.github.baba983.nativedo.topic.AudioSource(author, title, host -> {
            if (host instanceof ChatChannelFragment && ((ChatChannelFragment) host).channelId == channelId) {
                if (messageId > 0) ((ChatChannelFragment) host).jumpToMessage(messageId);
            } else {
                host.presentFragment(forMessage(channelId, title, messageId));
            }
            return kotlin.Unit.INSTANCE;
        });
    }

    private class CellDelegate extends RichCellDelegate {
        CellDelegate() { super(ChatChannelFragment.this); }

        @Override
        protected io.github.baba983.nativedo.topic.AudioSource audioSource(MessageObject message) {
            int index = bubbles.indexOf(message);
            ChatMessage sent = index < 0 ? null : chatMessages.get(index);
            String author = sent == null || sent.getUser() == null ? "" : sent.getUser().getUsername();
            String title = channel == null || channel.getTitle().isEmpty() ? channelTitle : channel.getTitle();
            return audioSourceOf(channelId, title == null ? "" : title, author, sent == null ? 0L : sent.getId());
        }

        @Override protected void beforePlayback() { if (voice() != null) voice().pausePlayback(); }

        @Override protected void resolveAudio(String url,
                kotlin.jvm.functions.Function1<? super CachedAudio, kotlin.Unit> ready,
                kotlin.jvm.functions.Function1<? super Throwable, kotlin.Unit> failed) {
            ChatLoader.INSTANCE.receivedAudio(container, url, ready, failed);
        }

        @Override protected String audioUploadName(MessageObject message, String url) {
            int index = bubbles.indexOf(message);
            if (index < 0 || isPending(message)) return null;
            return ChatVoiceAudio.uploadName(chatMessages.get(index), container.getBaseUrl(), url);
        }

        @Override
        protected PreparedPostBody bodyFor(MessageObject message) {
            int index = bubbles.indexOf(message);
            return index < 0 ? null : bodies.get(index);
        }

        @Override
        public TextSelectionHelper.ChatListTextSelectionHelper getTextSelectionHelper() {
            return selection;
        }

        @Override
        public void didLongPress(ChatMessageCell cell, float x, float y) {
            MessageObject object = cell.getMessageObject();
            if (showFailedMenu(cell, x, y)) return;
            if (isFinished || !bubbles.contains(object) || isPending(object) || selection.isInSelectionMode()) return;
            java.util.List<io.github.baba983.nativedo.topic.DiscourseReactionUi.Action> actions = new ArrayList<>();
            if (isComposerShown() && !sending && editingMessage == null) {
                actions.add(action(org.telegram.messenger.R.drawable.menu_reply, "回复", () -> replyTo(object)));
            }
            boolean selectable = SiteTextSelection.hasText(object);
            if (selectable) {
                CharSequence text = object.richLayout.joinedText;
                actions.add(action(org.telegram.messenger.R.drawable.msg_copy, "复制", () -> {
                    if (AndroidUtilities.addToClipboard(text, object.richLayout.getSelectionHtml(0, text.length()))) {
                        showTextCopied();
                    }
                }));
                actions.add(action(org.telegram.messenger.R.drawable.msg_select, "选择文本",
                        () -> startTextSelection(cell, object)));
            }
            String link = messageLink(object);
            if (link != null) {
                actions.add(action(org.telegram.messenger.R.drawable.msg_link, "复制链接", () -> {
                    if (AndroidUtilities.addToClipboard(link)) {
                        BulletinFactory.of(ChatChannelFragment.this).createCopyLinkBulletin().show();
                    }
                }));
                actions.add(action(org.telegram.messenger.R.drawable.msg_share, "分享", () -> shareText(link)));
            }
            int index = bubbles.indexOf(object);
            ChatMessage message = chatMessages.get(index);
            boolean own = isOwn(message);
            if (own && channel != null && !channel.getUserSilenced() && isComposerShown() && !sending) {
                actions.add(action(org.telegram.messenger.R.drawable.msg_edit, "编辑", () -> startEdit(object)));
            }
            actions.add(action(org.telegram.messenger.R.drawable.msg_select, "选择", () -> {
                if (selection.isInSelectionMode()) selection.clear();
                picks.toggle(object);
            }));
            if (channel != null && channel.getCanFlag() && !own) {
                actions.add(action(org.telegram.messenger.R.drawable.msg_report, "举报", () -> report(message)));
            }
            if (channel != null && (own ? channel.getCanDeleteSelf() : channel.getCanDeleteOthers())) {
                actions.add(new io.github.baba983.nativedo.topic.DiscourseReactionUi.Action(
                        org.telegram.messenger.R.drawable.msg_delete, "删除", () -> confirmDelete(object), true));
            }
            // ChatActivity's message menu: the quick reactions ride above the rows. A channel
            // reaction is open to any emoji, so the rail offers the site's common ones, led by
            // whatever this message already carries.
            boolean canReact = channel != null && channel.isJoined() && !channel.getUserSilenced();
            java.util.LinkedHashSet<String> rail = new java.util.LinkedHashSet<>();
            for (io.github.baba983.nativedo.core.model.PostReaction r : message.getReactions()) {
                rail.add(r.getId());
            }
            rail.addAll(CHANNEL_QUICK_REACTIONS);
            if (messageMenu != null) messageMenu.dismiss();
            messageMenu = io.github.baba983.nativedo.topic.DiscourseReactionUi.showMenu(
                    ChatChannelFragment.this, container, cell, object,
                    canReact ? new ArrayList<>(rail) : java.util.Collections.emptyList(),
                    ChatRows.emojiCatalog(container),
                    ChatRows.post(message), actions, bottomInputHeight(), x, y, id -> {
                        toggleReaction(object, id);
                        return kotlin.Unit.INSTANCE;
                    });
            if (selectable) SiteTextSelection.showMenuHint(ChatChannelFragment.this, bottomInputHeight());
        }

        @Override
        protected boolean canMention() {
            return isComposerShown() && !sending;
        }

        @Override
        protected void mention(String username) {
            io.github.baba983.nativedo.topic.TopicFragment.insertMention(composer, username);
        }

        @Override
        public void didPressReaction(ChatMessageCell cell, TLRPC.ReactionCount reaction, boolean longpress, float x, float y) {
            if (isFinished || longpress || reaction == null || !(reaction.reaction instanceof TLRPC.TL_reactionEmoji)) return;
            toggleReaction(cell.getMessageObject(), io.github.baba983.nativedo.topic.DiscourseReactions.INSTANCE.idOf(
                    ((TLRPC.TL_reactionEmoji) reaction.reaction).emoticon));
        }

        @Override
        public void didPressUserAvatar(ChatMessageCell cell, TLRPC.User user, float x, float y, boolean forwarded) {
            if (!isFinished && user != null && !android.text.TextUtils.isEmpty(user.username)) {
                presentFragment(ProfileFragment.forUser(user.username, user.first_name));
            }
        }

        @Override
        public void didPressReplyMessage(ChatMessageCell cell, int id, float x, float y, boolean longPress) {
            int index = bubbles.indexOf(cell.getMessageObject());
            if (index < 0 || isFinished) return;
            if (longPress) didLongPress(cell, x, y);
            else if (chatMessages.get(index).getInReplyTo() != null) {
                jumpToMessage(chatMessages.get(index).getInReplyTo().getId(), chatMessages.get(index).getId());
            }
        }

        @Override
        public void forceUpdate(ChatMessageCell cell, boolean anchorScroll) {
            cell.forceResetMessageObject();
            cell.requestLayout();
            cell.invalidate();
        }

        @Override
        public void forceUpdate(ChatMessageCell cell, boolean anchorScroll, boolean scrollByTop) {
            forceUpdate(cell, anchorScroll);
        }

        /** Selection owns the press, even over links and pictures. */
        @Override
        public boolean canPerformActions() {
            return !isFinished && !picks.isActive() && !selection.isInSelectionMode();
        }

        /** Photos and the reader's explicit download fallback after a stream fails. */
        @Override
        public boolean openFile(ChatMessageCell cell, TL_iv.PageBlock block) {
            if (isFinished || container == null || block == null) {
                return false;
            }
            MessageObject message = cell.getMessageObject();
            PostVideo video = ArticlePhotoViewer.videoOf(block);
            if (video == null) {
                return ArticlePhotoViewer.open(ChatChannelFragment.this, message, block, listView);
            }
            final int epoch = loadEpoch;
            DiscourseLoader.INSTANCE.fetchVideo(
                    container,
                    video,
                    () -> {
                        if (canOpenFetchedMedia(epoch)) {
                            ArticlePhotoViewer.open(ChatChannelFragment.this, message, block, listView);
                        }
                        return kotlin.Unit.INSTANCE;
                    },
                    () -> {
                        if (canOpenFetchedMedia(epoch)) {
                            ArticlePhotoViewer.stream(ChatChannelFragment.this, block);
                        }
                        return kotlin.Unit.INSTANCE;
                    });
            return true;
        }

        @Override
        protected void openLink(String target) {
            if (isFinished || container == null) return;
            BaseFragment screen = io.github.baba983.nativedo.app.SiteLinks.screenFor(target, container.getBaseUrl());
            if (screen != null) {
                presentFragment(screen);
                return;
            }
            Browser.openUrl(getParentActivity(), target);
        }

        /**
         * A tap on a link preview's card. The site's own oneboxes stay rich text in the bubble and
         * their links arrive as {@link #didPressUrl}; this is the counterpart for a message that
         * carries a web page of its own, and it must not fall through to Telegram's browser path.
         */
        @Override
        public void didPressWebPage(ChatMessageCell cell, TLRPC.WebPage webpage, String url, boolean safe) {
            if (isFinished || url == null || url.isEmpty()) {
                return;
            }
            openLink(url);
        }
    }

    /**
     * Whether a fetch this screen started may still put something on the reader's screen: the screen
     * exists, the session it started under is the same one, and it is still the screen in front. A
     * clip that lands after the reader opened another channel opens neither the viewer nor the
     * device's player.
     */
    private boolean canOpenFetchedMedia(int epoch) {
        return !isFinished && !isPaused() && container != null && epoch == loadEpoch && isLastFragment();
    }

    private ComposerVoiceController voice() {
        return composerTools == null ? null : composerTools.getVoice();
    }

    private boolean hasVoiceTake() {
        return voice() != null && voice().getHasTake();
    }

    private class SendDelegate extends DiscourseComposerDelegate implements ComposerVoiceController.Chat {
        @Override public long getChannelId() { return channelId; }
        @Override public Long getReplyTargetId() { return replyTargetId; }

        @Override
        public boolean canSendVoice() {
            return editingMessage == null && !sending && !joining && stagedAttachments.isEmpty() && canPostToChannel();
        }

        @Override
        public void onVoiceAccepted(long messageId) {
            composer.setFieldText("");
            clearReplyTarget();
            saveDraft();
            updateComposerVisibility();
            loadMessages(messageId, null, true, Landing.NEWEST);
        }

        @Override
        public void onMessageSend(CharSequence message, boolean notify, int scheduleDate,
                int scheduleRepeatPeriod, long payStars) {
            send(message);
        }

        @Override
        public void onTextChanged(CharSequence text, boolean bigChange, boolean fromDraft) {
            updateComposerActions();
            saveDraft();
            if (!fromDraft && typingController != null) {
                typingController.textChanged(channel != null && channel.getCanPost()
                        && text != null && text.toString().trim().length() > 0);
            }
        }

        @Override
        public void onWindowSizeChanged(int size) {
            updateComposerActions();
        }

        /**
         * The composer's paperclip: the attachment sheet with only the gallery and files tabs, because
         * a chat channel cannot take the forum's article or poll.
         */
        @Override
        public void didPressAttachButton() {
            openAttachmentSheet();
        }

        /**
         * Media the keyboard or clipboard commits (see
         * {@link NativeDoHooks.ComposerMediaInputHost}) is staged through the same path the picker
         * uses. The base delegate would just release the grant; this screen copies the bytes first
         * and hands the grant back, so a commit never falls into Telegram's send or photo path.
         */
        @Override
        public void onComposerMediaInput(Uri uri, Runnable releasePermission) {
            attachMediaUri(uri, releasePermission);
        }
    }

    /**
     * The service paint the floating date draws with, for a screen that has no chat wallpaper - the
     * same delegate the topic list's own pill uses (TopicListFragment:3498).
     *
     * <p>Upstream's floating date is readable because its capsule is a sample of the chat wallpaper:
     * {@link Theme#applyChatServiceMessageColor} puts the wallpaper bitmap in
     * {@code chat_actionBackgroundPaint} and forces its alpha to {@code 0xff}, so the date never
     * shows what passes under it. There is no wallpaper here: the branch that runs leaves the paint
     * the theme's own translucent {@code key_chat_serviceBackground} tint, which is picked to sit on
     * a wallpaper, and on the dark themes the first row's title shines through the capsule.</p>
     *
     * <p>This delegate gives the night capsule the same service colour at the full alpha the
     * wallpaper branch uses whenever there is no wallpaper to sample. The capsule does not report
     * {@code isFloating()} (ChatActionCell:3496-3505 quarters that alpha for a floating view), so
     * the night capsule covers the row behind it. A wallpaper gradient present keeps the shared
     * paint untouched, and the day theme keeps its own tint. The colour is re-read on every draw, so
     * the capsule follows the day/night switch in place.</p>
     */
    private static final class DatePillThemeProvider implements ChatActionCell.ThemeDelegate {

        private final Paint backgroundPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        @Override
        public int getColor(int key) {
            return Theme.getColor(key);
        }

        @Override
        public int getCurrentColor() {
            return Theme.currentColor;
        }

        @Override
        public Paint getPaint(String paintKey) {
            if (Theme.hasGradientService() || !Theme.isCurrentThemeDark()) {
                // A wallpaper sample, or the day theme's own tint: what a chat would draw with.
                return null;
            }
            if (!Theme.key_paint_chatActionBackground.equals(paintKey)) {
                return null;
            }
            // The colour the shared service paint would draw, at the alpha the wallpaper branch
            // forces, so the night capsule covers the row behind it instead of tinting it.
            backgroundPaint.setColor(Theme.chat_actionBackgroundPaint.getColor() | 0xFF000000);
            return backgroundPaint;
        }

        @Override
        public boolean hasGradientService() {
            return Theme.hasGradientService();
        }
    }
}
