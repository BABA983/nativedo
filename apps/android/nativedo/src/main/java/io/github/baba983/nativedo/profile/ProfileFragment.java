package io.github.baba983.nativedo.profile;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PointF;
import android.graphics.RectF;
import android.media.MediaMetadataRetriever;
import android.os.Bundle;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.URLSpan;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.Interpolator;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.core.graphics.ColorUtils;
import androidx.core.math.MathUtils;
import androidx.core.text.HtmlCompat;
import androidx.core.view.NestedScrollingParent3;
import androidx.core.view.NestedScrollingParentHelper;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.MediaController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.SimpleActionBar;
import org.telegram.ui.ActionBar.SimpleTextView;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.DialogCell;
import org.telegram.ui.Cells.HeaderCell;
import org.telegram.ui.Cells.ShadowSectionCell;
import org.telegram.ui.Cells.TextDetailCell;
import org.telegram.ui.Cells.TextSettingsCell;
import org.telegram.ui.Cells.TextInfoPrivacyCell;
import org.telegram.ui.Components.AnimatedClickableSmallTextView;
import org.telegram.ui.Components.CubicBezierInterpolator;
import org.telegram.ui.Components.AvatarDrawable;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.EmptyTextProgressView;
import org.telegram.ui.Components.FlickerLoadingView;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.ProfileButtonsGlass;
import org.telegram.ui.Components.ProfileGooeyView;
import org.telegram.ui.Components.RecyclerItemsEnterAnimator;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.blur3.ViewGroupPartRenderer;
import org.telegram.ui.Components.blur3.utils.Blur3Utils;
import org.telegram.ui.Components.chat.ViewPositionWatcher;
import org.telegram.ui.DialogsActivity;
import org.telegram.ui.PhotoViewer;
import org.telegram.ui.ProfileActivity;
import org.telegram.utils.glass.BaseFragmentSimpleGlass;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.AndroidUtilities.dpf2;
import static org.telegram.messenger.AndroidUtilities.lerp;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import io.github.baba983.nativedo.app.NativeDo;
import io.github.baba983.nativedo.app.NativeDoMainTabsActivity;
import io.github.baba983.nativedo.app.SiteLinks;
import io.github.baba983.nativedo.auth.LoginWebViewFragment;
import io.github.baba983.nativedo.core.di.AppContainer;
import io.github.baba983.nativedo.core.model.TopicSummary;
import io.github.baba983.nativedo.feature.topic.data.TopicReadMarks;
import io.github.baba983.nativedo.core.model.UserProfile;
import io.github.baba983.nativedo.core.session.AppSessionState;
import io.github.baba983.nativedo.feature.profile.data.ProfileExtrasRepository;
import io.github.baba983.nativedo.feature.profile.data.ProfileFeedRepository;
import io.github.baba983.nativedo.hooks.NativeDoHooks;
import io.github.baba983.nativedo.sessionui.SessionUi;
import io.github.baba983.nativedo.sessionui.SessionUiAction;
import io.github.baba983.nativedo.sessionui.SessionUiState;
import io.github.baba983.nativedo.settings.PreferencesFragment;
import io.github.baba983.nativedo.settings.PreferencesLoader;
import io.github.baba983.nativedo.topic.DiscourseAvatars;
import io.github.baba983.nativedo.topic.DiscourseLoader;
import io.github.baba983.nativedo.topic.DiscourseRows;
import io.github.baba983.nativedo.topic.NewTopicFragment;
import io.github.baba983.nativedo.topic.RowsAdapter;
import io.github.baba983.nativedo.topic.TopicFragment;
import me.vkryl.android.animator.FactorAnimator;

/**
 * A linux.do reader's profile: {@code /u/{username}.json} drawn with upstream's own list cells and
 * upstream's own collapsing profile header.
 *
 * <p>Upstream's {@code ProfileActivity} cannot be this screen. It is a Telegram account's profile:
 * {@code onFragmentCreate} loads the full user through tgnet ({@code loadFullUser} sends
 * {@code TL_users_getFullUser} and the answer is written into Telegram's database), and what it
 * shows beyond the user is the account's own photos, stories, gifts and contacts. A linux.do reader
 * has none of those, so this screen keeps its own {@link BaseFragment} and builds the head out of
 * upstream's own pieces: a {@link ProfileGooeyView} holding the avatar, and the two text views
 * upstream moves into the action bar as the header collapses - the same header behavior the owner
 * sees in Telegram's own profile. The screen's own action bar hosts that header the way upstream's
 * profile does (transparent, inside the fragment's view), and the sections below it are
 * {@link HeaderCell}, {@link TextDetailCell} and {@link TextInfoPrivacyCell}, every one of them
 * upstream's, drawn the way upstream draws a list row.</p>
 */
public class ProfileFragment extends BaseFragment implements NativeDoMainTabsActivity.TabPage {

    private static final String ARG_USERNAME = "username";
    private static final String ARG_DISPLAY_NAME = "displayName";
    /** Whether the screen is a shell tab root, which has nothing behind it to go back to. */
    private static final String ARG_ROOT = "root";

    /** The header overflow's own ids: the button, and the two entries under it. */
    private static final int MENU_ITEM_OVERFLOW = 10;
    private static final int MENU_ITEM_SHARE_PROFILE = 101;
    private static final int MENU_ITEM_COPY_PROFILE_LINK = 102;

    /**
     * The screen the avatar flies in from: the X of the chat header's avatar in the profile's own
     * coordinate space. Upstream captures the same X for a profile opened from the chat header
     * ({@code prevAvatarTranslation}, through {@code ViewPositionWatcher.computeXCoordinateInParent},
     * ProfileActivity.java:10080), and ProfileActivity:8623-8690 lays the avatar out along the path
     * this argument starts. Its presence is also what selects the flight; the transition around it
     * is the ordinary header one (see {@link #createView}).
     */
    private static final String ARG_AVATAR_X = "avatarX";
    private static final String ARG_AVATAR_Y = "avatarY";
    private static final String ARG_AVATAR_SIZE = "avatarSize";

    private static final int TYPE_SECTION = 1;
    private static final int TYPE_DETAIL = 2;
    private static final int TYPE_BIO = 3;
    private static final int TYPE_ACTION = 4;
    /** The tab area - the strip and its pages - the last row of the info list. */
    private static final int TYPE_MEDIA = 6;
    /** The row a session state draws in place of the info rows: the state and the tap that acts on it. */
    private static final int TYPE_STATE = 7;
    private static final int TYPE_SHADOW = 8;

    /** 话题: the topics the reader started (`/user_actions.json?filter=4`). */
    private static final int TAB_TOPICS = 0;
    /** 回复: the posts they wrote (`filter=5`). */
    private static final int TAB_REPLIES = 1;
    /** 点赞: the posts they liked (`filter=1`). */
    private static final int TAB_LIKES = 2;
    /** 书签: the reader's own bookmarks - the site answers this list for nobody else. */
    private static final int TAB_BOOKMARKS = 3;
    /** 徽章: the badges the site granted them (`/user-badges/{u}.json`). */
    private static final int TAB_BADGES = 4;
    private static final int TAB_COUNT = 5;

    /** How close a page's list comes to its end before the next page is asked for. */
    private static final int LOAD_MORE_THRESHOLD = 3;

    private FrameLayout frameLayout;
    private RecyclerListView listView;
    /**
     * DialogsActivity's own shimmer (4059-4064): the row this list draws - the reader's activity
     * rows are {@link DialogCell}s, the same as the topic list's - while the profile has drawn
     * none yet. It is the list's empty view, so it stands only until the first answer.
     */
    private FlickerLoadingView progressView;
    private final List<Row> rows = new ArrayList<>();
    /** The row of the reader's own bookmarks, or -1 when this is not their own profile. */
    private int bookmarksRow = -1;
    /** The row of the tab area, or -1 while the profile has not answered. */
    private int mediaRow = -1;
    /** The four actions under the header, upstream's own row (ProfileActivity.java:3880-3973). */
    private ProfileActionsView actionsView;
    /** Set while a 聊天 tap waits for the site, so a second tap opens no second screen. */
    private boolean openingChat;
    /** The action row's glass, from the fragment's own simple-glass source. */
    private ProfileButtonsGlass buttonsGlass;
    /** The glass capture's root/list are bound once the view tree exists, before its first draw. */
    private boolean glassViewsBound;
    private ProfileSharedMediaView mediaView;
    /** The info list's children for the glass capture; its tab row is captured separately. */
    private ViewGroupPartRenderer listViewCapture;
    /** One page per tab; the first {@link #pageCount()} entries are in use. */
    private final TabPageState[] tabPages = new TabPageState[TAB_COUNT];
    /** The activity streams by filter, one pager each, in the order the tabs ask for them. */
    private ProfileTabFeed topicsFeed;
    private ProfileTabFeed repliesFeed;
    private ProfileTabFeed likesFeed;
    private UserProfile profile;
    /** The site's own action state, which the buttons flip after a successful write. */
    private boolean isFollowed;
    private int pendingFollowKey;
    private boolean isMuted;
    private boolean isIgnored;
    private boolean savingLevel;
    private ItemOptions profileMenu;
    private boolean ownProfile;
    /** The gesture bar the list has to clear; the shell forwards it, this screen pads its end. */
    private int bottomInset;
    private TLRPC.User avatarUser;
    /** The initials the header draws until the site's picture is on disk. */
    private AvatarDrawable avatarPlaceholder;
    private AppContainer container;
    /** Summary stats from `/u/{u}/summary.json`; null until (and if) they arrive. */
    private io.github.baba983.nativedo.core.model.UserSummary summary;

    /**
     * The explicit session state the list shows in place of the info rows, or {@code null} while it
     * shows a loaded profile. It is dropped on an identity change and on a view recreation.
     */
    private SessionUiState stateUi;
    /** The session value the screen last acted on, so a change can be told from a repeat. */
    private AppSessionState lastSessionState;
    /**
     * Bumped whenever the account changes or the views go away. A read captures it before it starts
     * and drops its own answer if it no longer matches, so a late profile from the previous account
     * cannot repopulate the screen.
     */
    private int loadEpoch;
    /** The session-state observer; cancelled with the views and started again with the next ones. */
    private kotlinx.coroutines.Job sessionObserver;

    // The opening animation, ported from ProfileActivity's `playProfileAnimation`: 1 is the
    // ordinary header transition (`ChatAvatarContainer.openProfile` picks it for a header tap, and
    // 2 for the tap on the avatar itself), 0 is no transition at all. This screen has one header
    // tap target - the topic's capsule - so it is the ordinary transition; `avatarFlight` is the
    // host extra that keeps the capsule's flight (ProfileActivity.java:9895-10265 lays type 2 out,
    // and the geometry here is that path, landing in the collapsed header instead of the expanded
    // photo).
    private int playProfileAnimation;
    /** Whether the avatar flies from the capsule ({@link #forUserFromAvatar}); the ordinary palette
     *  and the 180 ms/DecelerateInterpolator clock stay those of upstream's type 1. */
    private boolean avatarFlight;
    private boolean openAnimationInProgress;
    /**
     * Whether this fragment's own enter or exit transition is running, animated or not: upstream
     * holds the profile's own view updates for its whole length (`setAnimationInProgress`,
     * released by `onAnimationFinish`, ProfileActivity.java:9727-9778).
     */
    private boolean transitionAnimationInProgress;
    private float avatarAnimationProgress;
    private float prevAvatarTranslation;
    private float prevAvatarY;
    private float prevAvatarSize;
    private org.telegram.messenger.ImageReceiver transitionAvatar;
    /**
     * captureBackwardInitialValues (ProfileActivity.java:8155-8191): what the close animation
     * travels back to. Upstream keeps sixteen slots; this screen keeps the ones its own views
     * have - the avatar (scale, X, Y), the action row's alpha, the title's scale/Y/X and the
     * online line's Y/X (upstream's [7]-[13]). [14]/[15] are the avatar frame's captured width
     * and height and [16] the avatar's own captured round radius, so an ordinary close keeps the
     * header's round corners while a deliberate expanded-photo close starts from the square the
     * pull left it.
     */
    private final float[] backwardInitialValues = new float[17];
    /** The list offset the close started from; backwardAnimationLayout's diff is read against it. */
    private float backwardTransitionFromExtraHeight;
    private boolean allowProfileAnimation = true;
    /** Whether the fragment is being opened (upstream's {@code isFragmentOpened = isOpen}). */
    private boolean isFragmentOpened;
    /**
     * The screen below, when it is a topic: during the profile's flight its action bar's children
     * - the capsule avatar and the title - are not drawn, the way upstream hides the chat header's
     * ({@code previousActionBar.setSkipDrawChild(true)}, ProfileActivity.java:10239).
     */
    private org.telegram.ui.ActionBar.ActionBar previousTransitionActionBar;


    // The collapsing header, ported from ProfileActivity: the gooey avatar and the two text views
    // its needLayout() translates and scales as the list scrolls.
    private TopView topView;
    private ProfileActivity.AvatarImageView avatarImage;
    /** The expanded photo across the screen; the avatar's larger copy, drawn over the small one. */
    private BackupImageView expandedPhotoView;
    private FrameLayout avatarContainer;
    private FrameLayout avatarContainer2;
    private ProfileGooeyView avatarGooey;
    private SimpleTextView nameTextView;
    private AnimatedClickableSmallTextView onlineTextView;
    // The media header, ported from ProfileActivity.setMediaHeaderVisible (8194-8323) and its
    // ACTIONBAR_HEADER_PROGRESS property (7873-7958): when the tab area pins under the action bar
    // the bar takes the shared-media state - the title and item colours interpolate to the
    // player/action-mode pair, the status line hands over to the tab counter, the strip opens and
    // the shadow recedes - with upstream's 150 ms and CubicBezierInterpolator.DEFAULT.
    private AnimatorSet headerAnimatorSet;
    private AnimatorSet headerShadowAnimatorSet;
    private float mediaHeaderAnimationProgress;
    private boolean mediaHeaderVisible;
    /**
     * The alpha of the profile's titles - the name and the subtitle (ProfileActivity.headerTitlesAlpha,
     * ProfileActivity.java:519). The action row's buttons stay: a media selection hides the titles only where they are
     * under it, in the collapsed header; the expanded header keeps them.
     */
    private float headerTitlesAlpha = 1f;
    /** 0 over the profile's own header, 1 once the avatar has gone into the cutout and the rows run under it. */
    private float headerBlurFactor;
    /** 0 while the first row is still below the header's blur, 1 as it reaches it. */
    private float headerRowsProgress = 1f;
    /** The progressive blur of the simple screens over the rows, under the name and the buttons. */
    private View headerBlurView;
    private View headerFadeView;
    private float headerShadowAlpha = 1.0f;
    private final org.telegram.ui.Components.AnimationProperties.FloatProperty<ProfileFragment> ACTIONBAR_HEADER_PROGRESS =
            new org.telegram.ui.Components.AnimationProperties.FloatProperty<ProfileFragment>("mediaHeaderAnimationProgress") {
                @Override
                public void setValue(ProfileFragment object, float value) {
                    mediaHeaderAnimationProgress = value;
                    applyMediaHeaderColors();
                    updateHeaderBlurViews();
                }

                @Override
                public Float get(ProfileFragment object) {
                    return mediaHeaderAnimationProgress;
                }
            };
    /** HEADER_SHADOW (ProfileActivity.java:779-796): the shadow under the media header. */
    private final org.telegram.ui.Components.AnimationProperties.FloatProperty<ProfileFragment> HEADER_SHADOW =
            new org.telegram.ui.Components.AnimationProperties.FloatProperty<ProfileFragment>("headerShadow") {
                @Override
                public void setValue(ProfileFragment object, float value) {
                    headerShadowAlpha = value;
                    if (topView != null) {
                        topView.invalidate();
                    }
                }

                @Override
                public Float get(ProfileFragment object) {
                    return headerShadowAlpha;
                }
            };
    /** The list's offset from the header's rest position; 0 when the header is fully collapsed. */
    private float extraHeight;
    private float pullUpProgress;
    private float avatarX;
    private float avatarY;
    private float avatarScale;
    private float nameX;
    private float nameY;
    private float onlineX;
    private float onlineY;

    // The pull-down expansion, ported from ProfileActivity's expandAnimator branch: the list keeps
    // the header's full width as its own top padding, so the strip above the first row is the
    // stretch room; the finger past a third of it commits to the full-width square, and the
    // release either finishes the expansion or snaps the header back to its rest position.
    private LinearLayoutManager layoutManager;
    private boolean isPulledDown;
    private boolean allowPullingDown;
    private boolean justFullyExpanded;
    private float expandProgress;
    private float listViewVelocityY;
    private VelocityTracker velocityTracker;
    private ValueAnimator expandAnimator;
    private final float[] expandAnimatorValues = new float[]{0f, 1f};
    private float currentExpanAnimatorFracture;

    /**
     * The day/night switch recolours the profile in place (its views are not rebuilt when the tab
     * host is the only fragment on the stack; see NativeDoActivity's theme handler): the rows are
     * bound again, and the header's own colours are re-applied at the expansion the reader had.
     */
    private final org.telegram.messenger.NotificationCenter.NotificationCenterDelegate themeObserver =
            (id, account, args) -> {
                if (id != org.telegram.messenger.NotificationCenter.needSetDayNightTheme) {
                    return;
                }
                if (actionBar == null) {
                    // The shell dropped this covered page's views for the same switch; createView
                    // builds them again in the new colours.
                    return;
                }
                actionBar.setItemsBackgroundColor(getThemedColor(Theme.key_avatar_actionBarSelectorBlue), false);
                actionBar.updateColors();
                actionBar.invalidate();
                if (avatarContainer != null && listView != null) {
                    setAvatarExpandProgress(currentExpanAnimatorFracture);
                }
                applyThemeColors();
                runAfterFlight(this::notifyRowsChanged);
                if (progressView != null) {
                    // The shimmer reads the theme colours at draw time; a redraw is its recolour.
                    progressView.invalidate();
                }
                if (topView != null) {
                    topView.invalidate();
                }
                if (frameLayout != null) {
                    frameLayout.invalidate();
                }
            };
    private float currentExpandAnimatorValue;
    private float expandNameYStartedFrom;
    private float expandOnlineYStartedFrom;
    /** The list's head room has been seeded once its width and its first rows are known. */
    private boolean headerSeeded;
    private int seededWidth;
    /** View updates wait for the profile transition, like upstream's deferred notifications. */
    private final java.util.ArrayDeque<Runnable> deferredUntilFlightEnd = new java.util.ArrayDeque<>();
    /** The site's larger avatar, drawn over the small one while the header is expanded. */
    private TLRPC.User expandedAvatarUser;
    private boolean expandedAvatarBound;

    /** The tab host's strip height, added to the gesture bar's own so the last row clears both. */
    private int additionNavigationBarHeight;

    public static ProfileFragment forUser(String username, String displayName) {
        Bundle args = new Bundle();
        args.putString(ARG_USERNAME, username == null ? "" : username);
        args.putString(ARG_DISPLAY_NAME, displayName == null ? "" : displayName);
        return new ProfileFragment(args);
    }

    /**
     * The reader's own profile as a shell tab root: the same screen, but there is nothing behind it
     * to go back to. Upstream's own profile tab is the same state ({@code hasMainTabs}): its back
     * button becomes the QR button for the account's own link (ProfileActivity.java:2480-2491),
     * which is what this screen shows there.
     */
    public static ProfileFragment forRoot(String username, String displayName) {
        ProfileFragment fragment = forUser(username, displayName);
        fragment.getArguments().putBoolean(ARG_ROOT, true);
        fragment.getArguments().putBoolean("hasMainTabs", true);
        return fragment;
    }

    /**
     * ChatAvatarContainer.openProfile's avatar flight, with the host's actual capsule geometry.
     */
    public static ProfileFragment forUserFromAvatar(String username, String displayName,
            org.telegram.ui.Components.BackupImageView avatar, ViewGroup parent) {
        ProfileFragment fragment = forUser(username, displayName);
        int[] source = new int[2];
        int[] origin = new int[2];
        avatar.getLocationOnScreen(source);
        parent.getLocationOnScreen(origin);
        float scale = avatar.getScaleX();
        for (android.view.ViewParent p = avatar.getParent(); p instanceof View && p != parent;
                p = p.getParent()) {
            scale *= ((View) p).getScaleX();
        }
        fragment.getArguments().putFloat(ARG_AVATAR_X, source[0] - origin[0]);
        fragment.getArguments().putFloat(ARG_AVATAR_Y, source[1] - origin[1]);
        fragment.getArguments().putFloat(ARG_AVATAR_SIZE, avatar.getWidth() * scale);
        fragment.transitionAvatar = avatar.getImageReceiver();
        return fragment;
    }

    public ProfileFragment(Bundle args) {
        super(args);
    }

    @Override
    protected View createView(Context context) {
        final boolean hasMainTabs = getArguments() != null && getArguments().getBoolean("hasMainTabs", false);
        // ChatAvatarContainer.openProfile sets `setPlayProfileAnimation(byAvatar ? 2 : 1)`: the tap
        // on the topic header's capsule is a header tap, so upstream gives it the ordinary header
        // transition - 180 ms, DecelerateInterpolator, the profile's own palette, no expansion of
        // the action row. The port keeps the capsule's flight as a host extra (`avatarFlight`): the
        // avatar still travels from the drawn capsule to the collapsed header's round 96 dp rest,
        // but nothing else passes through the expanded photo's state. That photo is opened only by
        // an explicit pull or tap (startAvatarExpand).
        final boolean fromAvatar = getArguments() != null && getArguments().containsKey(ARG_AVATAR_X);
        playProfileAnimation = fromAvatar ? 1 : 0;
        avatarFlight = fromAvatar;
        prevAvatarTranslation = getArguments() == null ? 0f : getArguments().getFloat(ARG_AVATAR_X, 0f);
        prevAvatarY = getArguments() == null ? 0f : getArguments().getFloat(ARG_AVATAR_Y, 0f);
        prevAvatarSize = getArguments() == null ? dp(42) : getArguments().getFloat(ARG_AVATAR_SIZE, dp(42));
        allowProfileAnimation = playProfileAnimation != 0 && !hasMainTabs;
        additionNavigationBarHeight = hasMainTabs ? AndroidUtilities.dp(DialogsActivity.MAIN_TABS_HEIGHT_WITH_MARGINS) : 0;
        container = NativeDo.container(getParentActivity());
        // The profile draws behind its own transparent action bar, the way upstream's profile does
        // (ProfileActivity.java:2470-2478), so it keeps its view the whole screen.
        actionBar.setAddToContainer(false);
        actionBar.setBackgroundColor(Color.TRANSPARENT);
        actionBar.setForceSkipTouches(true);
        actionBar.setItemsBackgroundColor(getThemedColor(Theme.key_avatar_actionBarSelectorBlue), false);
        actionBar.setItemsColor(getThemedColor(Theme.key_actionBarDefaultIcon), false);
        actionBar.setAllowOverlayTitle(true);

        actionsView = new ProfileActionsView(context, AndroidUtilities.dp(74));
        actionsView.setOnActionClickListener(this::onActionClicked);
        actionsView.setVisibility(View.GONE);

        // Upstream's profile buttons on glass (ProfileActivity.setupHeaderGlass): the fragment's
        // simple-glass source supplies the fill, the action row draws through its factory.
        buttonsGlass = new ProfileButtonsGlass(glassEngine, getBaseSimpleGlass());
        buttonsGlass.setButtonColor(getThemedColor(Theme.key_windowBackgroundWhite), false);
        actionsView.setGlassFactory(buttonsGlass.actionsFactory);

        extraHeight = getHeaderExtraHeight();

        // The root of the screen is upstream's NestedFrameLayout (ProfileActivity.java:1710-1810):
        // the outer list is its child, and while the media row is pinned to the list's top an
        // upward drag the list cannot take continues into the page's own list.
        frameLayout = new NestedFrameLayout(context);
        // ProfileActivity's content view lets the rows continue under the collapsed header; the
        // list itself is clipped at its top margin, so both levels must allow children outside.
        frameLayout.setClipChildren(false);
        createHeaderBar(context, hasMainTabs);

        // The list's own touch handling is upstream's ClippedListView (ProfileActivity.java:4129-4235):
        // the release either finishes the expansion or snaps the header back to rest, and the
        // velocity it measured is what the animators' duration is derived from.
        listView = new RecyclerListView(context) {
            @Override
            public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(info);
                if (mediaView != null && mediaView.getTop() <= 0) addScrollActions(info, currentPageList());
            }

            @Override
            public boolean performAccessibilityAction(int action, Bundle args) {
                RecyclerListView page = currentPageList();
                if (page != null && mediaView.getTop() <= 0 && page.isShown()) {
                    boolean forward = action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD;
                    boolean backward = action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
                    if (forward && page.canScrollVertically(1) || backward && page.canScrollVertically(-1)) {
                        return page.performAccessibilityAction(action, args);
                    }
                }
                return super.performAccessibilityAction(action, args);
            }

            private boolean expandedAtDown;

            @Override
            public boolean onTouchEvent(MotionEvent e) {
                final int action = e.getAction();
                if (action == MotionEvent.ACTION_DOWN) {
                    expandedAtDown = isPulledDown;
                    listViewVelocityY = 0;
                    if (velocityTracker == null) {
                        velocityTracker = VelocityTracker.obtain();
                    } else {
                        velocityTracker.clear();
                    }
                    velocityTracker.addMovement(e);
                } else if (action == MotionEvent.ACTION_MOVE) {
                    if (velocityTracker != null) {
                        velocityTracker.addMovement(e);
                        velocityTracker.computeCurrentVelocity(1000);
                        listViewVelocityY = velocityTracker.getYVelocity(e.getPointerId(e.getActionIndex()));
                    }
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    if (velocityTracker != null) {
                        if (action == MotionEvent.ACTION_UP) {
                            velocityTracker.addMovement(e);
                            velocityTracker.computeCurrentVelocity(1000);
                            listViewVelocityY = velocityTracker.getYVelocity(e.getPointerId(e.getActionIndex()));
                        }
                        velocityTracker.recycle();
                        velocityTracker = null;
                    }
                }
                boolean result = super.onTouchEvent(e);
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    if (action == MotionEvent.ACTION_CANCEL && !expandedAtDown && isPulledDown) {
                        startAvatarCollapse(1f);
                    }
                    settleHeader(action == MotionEvent.ACTION_UP ? listViewVelocityY : 0);
                }
                return result;
            }
        };
        headerSeeded = false;
        listView.setSections();
        listView.applyPaddingToSections = false;
        // ProfileActivity's list: the section cards overscan into the status/action-bar height,
        // and the list itself lets its children draw above its top edge.
        listView.setClipChildren(false);
        listView.setSectionsOverscanTop((actionBar.getOccupyStatusBar() ? AndroidUtilities.statusBarHeight : 0)
                + ActionBar.getCurrentActionBarHeight());
        // The scroll clamp is upstream's (ProfileActivity.java:4283-4312): the stretch is damped
        // while the finger drags it, and a scroll toward the rows gives the pull-down its rest.
        layoutManager = new LinearLayoutManager(context) {
            @Override
            protected void calculateExtraLayoutSpace(@NonNull RecyclerView.State state, @NonNull int[] extraLayoutSpace) {
                super.calculateExtraLayoutSpace(state, extraLayoutSpace);
                // Rows above the list's top remain under the collapsed header and its blur.
                extraLayoutSpace[0] = Math.max(extraLayoutSpace[0],
                        (actionBar.getOccupyStatusBar() ? AndroidUtilities.statusBarHeight : 0)
                                + ActionBar.getCurrentActionBarHeight());
            }

            @Override
            public int scrollVerticallyBy(int dy, RecyclerView.Recycler recycler, RecyclerView.State state) {
                final View view = findViewByPosition(0);
                if (view != null) {
                    final int canScroll = getDecoratedTop(view) - getHeaderExtraHeight();
                    if (!allowPullingDown && canScroll > dy) {
                        dy = canScroll;
                        allowPullingDown = canPullDown();
                    } else if (allowPullingDown) {
                        if (dy >= canScroll) {
                            dy = canScroll;
                            allowPullingDown = false;
                        } else if (listView.getScrollState() == RecyclerListView.SCROLL_STATE_DRAGGING
                                && !isPulledDown) {
                            dy /= 2;
                        }
                    }
                }
                if (justFullyExpanded && !listView.isFlingerWorking()) {
                    return 0;
                }
                return super.scrollVerticallyBy(dy, recycler, state);
            }
        };
        listView.setLayoutManager(layoutManager);
        listView.setAdapter(new ProfileAdapter());
        // The info rows are text to read; the one tappable thing they can carry is the session
        // state's own row, whose tap recovers the session or reads again.
        listView.setOnItemClickListener((view, position) -> {
            if (stateUi != null) {
                onStateAction();
            }
        });
        listView.setVerticalScrollBarEnabled(false);
        listView.setClipToPadding(false);
        // ProfileActivity.java:4223 sets the same surface on its own list; the screen keeps one
        // because the open animation makes the fragment view itself transparent
        // (`fragmentView.setBackgroundColor(0)`, ProfileActivity.java:9986) and only restores the
        // cover through what the list and the header paint themselves. Without it a later
        // swipe-back drag shows the topic through the profile's rows.
        listView.setBackgroundColor(getThemedColor(Theme.key_windowBackgroundGray));
        listView.setPadding(0, getHeaderExtraHeight(), 0, listBottomPadding());
        // The rows of the info list are text to read; the tappable things are the action row's
        // buttons and the pages' own rows, each with their own click handling.
        listView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int state) {
                if (state == RecyclerView.SCROLL_STATE_IDLE) settleHeader(0);
            }

            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                checkListViewScroll();
                // ProfileActivity.java:5783: the tab area's own pinned state, which upstream hands
                // to its SharedMediaLayout (it drives the fast-scroll halo there; here it is the
                // state the harness pins and the strip's own bookkeeping).
                if (mediaView != null) {
                    mediaView.setPinnedToTop(mediaView.getTop() <= 0);
                }
            }
        });
        frameLayout.addView(listView, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.TOP | Gravity.LEFT));
        // DialogsActivity's own first-load view (4059-4062): the row this list is about to draw,
        // standing in for it while the profile has not answered. It rides behind the header, so
        // the screen still shows what it already knows; settleHeaderInList anchors it at the
        // header's rest height, where the first real row lands.
        progressView = new FlickerLoadingView(context);
        progressView.setViewType(FlickerLoadingView.DIALOG_CELL_TYPE);
        progressView.setVisibility(View.GONE);
        listView.setEmptyView(progressView);
        listView.setAnimateEmptyView(true, RecyclerListView.EMPTY_VIEW_ANIMATION_TYPE_ALPHA);
        frameLayout.addView(progressView, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP));

        // The header's backdrop: the rows that scroll under the avatar and the name stay behind it.
        topView = new TopView(context);
        frameLayout.addView(topView);

        // ProfileActivity.java:8118-8120: the progressive blur of the simple screens over the rows,
        // under the name and the buttons. It is above the backdrop and below the titles.
        headerBlurView = new View(context);
        headerBlurView.setBackground(getBaseSimpleGlass().createActionBarFadeDrawable(headerBlurView));
        headerBlurView.setVisibility(View.GONE);
        frameLayout.addView(headerBlurView, new FrameLayout.LayoutParams(
                LayoutHelper.MATCH_PARENT, getHeaderBlurHeight(), Gravity.TOP));
        frameLayout.getViewTreeObserver().addOnPreDrawListener(() -> {
            updateHeaderBlurViews();
            return true;
        });

        avatarContainer2 = new FrameLayout(context) {
            /**
             * ProfileActivity.java:5272-5287: the selection of the media hides the profile's titles
             * (the name, the status and the counter), the buttons under them stay.
             */
            @Override
            protected boolean drawChild(Canvas canvas, View child, long drawingTime) {
                if (headerTitlesAlpha < 1f && child != actionsView) {
                    if (headerTitlesAlpha <= 0f) {
                        return false;
                    }
                    canvas.saveLayerAlpha(0, 0, getWidth(), getHeight(), (int) (0xFF * headerTitlesAlpha), Canvas.ALL_SAVE_FLAG);
                    final boolean result = super.drawChild(canvas, child, drawingTime);
                    canvas.restore();
                    return result;
                }
                return super.drawChild(canvas, child, drawingTime);
            }
        };
        avatarContainer2.addView(avatarGooey = new ProfileGooeyView(context),
                LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        // Upstream's avatar container and picture: the container's scale is what the gooey view
        // follows, and its measure and scale updates are where the gooey view is driven from
        // (ProfileActivity.java:5220-5232 and 5326-5357).
        avatarContainer = new FrameLayout(context) {
            @Override
            public void setScaleX(float scaleX) {
                super.setScaleX(scaleX);
                updateGooey();
            }

            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec);
                updateGooey();
            }
        };
        avatarContainer.setPivotX(0);
        avatarContainer.setPivotY(0);
        avatarGooey.addView(avatarContainer, LayoutHelper.createFrame(100, 100, Gravity.TOP | Gravity.LEFT));
        avatarImage = new ProfileActivity.AvatarImageView(context);
        avatarImage.createBlurEffect(getActionsExtraHeight());
        avatarImage.getImageReceiver().setAllowDecodeSingleFrame(true);
        avatarImage.setRoundRadiusForExpand(getSmallAvatarRoundRadius());
        avatarImage.setPivotX(0);
        avatarImage.setPivotY(0);
        avatarImage.setOnClickListener(v -> {
            if (!isPulledDown && canPullDown() && layoutManager.findViewByPosition(0) != null) {
                allowPullingDown = true;
                startAvatarExpand(1f);
            } else {
                openExpandedPhoto();
            }
        });
        avatarImage.setOnLongClickListener(v -> {
            if (isPulledDown) return false;
            openExpandedPhoto();
            return true;
        });
        avatarContainer.addView(avatarImage, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        if (transitionAvatar != null) {
            // The capsule's picture whole, or the initials if it has not drawn yet.
            avatarImage.setImageDrawable(transitionAvatar.getDrawable() != null
                    ? transitionAvatar.getDrawable() : headerAvatarDrawable());
            avatarImage.setAnimateFromImageReceiver(transitionAvatar);
            allowPullingDown = canPullDown();
        } else {
            // A pushed profile has no source to fly: the initials stand in until the bytes land.
            avatarImage.setImageDrawable(headerAvatarDrawable());
        }

        // The expanded photo: upstream's gallery pager draws the picture across the screen. This
        // screen has one picture, the site's avatar, so a full-width image view carries it. It is
        // at least square, then grows by the header's own top edge as the pull opens; measuring
        // from the width it was given keeps it full-width even when the expansion starts before the
        // list has its final width.
        expandedPhotoView = new BackupImageView(context) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                final int width = MeasureSpec.getSize(widthMeasureSpec);
                super.onMeasure(
                        MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(getExpandedPhotoHeight(width), MeasureSpec.EXACTLY));
            }
        };
        expandedPhotoView.setVisibility(View.INVISIBLE);
        expandedPhotoView.setOnClickListener(v -> openExpandedPhoto());
        avatarContainer2.addView(expandedPhotoView, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP));

        // The two text views upstream's needLayout() moves into the action bar as the header
        // collapses (ProfileActivity.java:5548-5637); the name is the header's readable copy.
        nameTextView = new SimpleTextView(context);
        nameTextView.setTextColor(getThemedColor(Theme.key_profile_title));
        nameTextView.setPadding(0, AndroidUtilities.dp(6), 0, AndroidUtilities.dp(4));
        nameTextView.setTextSizePx(AndroidUtilities.dp(17.5f));
        nameTextView.setGravity(Gravity.LEFT);
        nameTextView.setTypeface(AndroidUtilities.bold());
        nameTextView.setLeftDrawableTopPadding(-AndroidUtilities.dp(1.3f));
        nameTextView.setPivotX(0);
        nameTextView.setPivotY(0);
        nameTextView.setText(displayName());
        nameTextView.setScrollNonFitText(true);
        nameTextView.setEllipsizeByGradient(true);
        avatarContainer2.addView(nameTextView, LayoutHelper.createFrame(
                LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.LEFT | Gravity.TOP, 109, -6, 0, 0));

        onlineTextView = new AnimatedClickableSmallTextView(context);
        onlineTextView.setEllipsizeByGradient(true);
        onlineTextView.setTextColor(getThemedColor(Theme.key_actionBarDefaultSubtitle));
        onlineTextView.setTextSizePx(AndroidUtilities.dp(13.5f));
        onlineTextView.setGravity(Gravity.LEFT);
        onlineTextView.setAlpha(1.0f);
        onlineTextView.setPivotX(AndroidUtilities.dp(8));
        onlineTextView.setPivotY(AndroidUtilities.dp(8));
        onlineTextView.setPadding(AndroidUtilities.dp(4), AndroidUtilities.dp(2), AndroidUtilities.dp(4), AndroidUtilities.dp(2));
        onlineTextView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        onlineTextView.setText("@" + username());
        avatarContainer2.addView(onlineTextView, LayoutHelper.createFrame(
                LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.LEFT | Gravity.TOP, 105, -2, 4, 0));

        // Upstream's release animator (ProfileActivity.java:5791-5815): the fraction it reports is
        // what carries the avatar, the round radius and the two titles between the two layouts.
        expandAnimator = ValueAnimator.ofFloat(0f, 1f);
        expandAnimator.addUpdateListener(anim -> setAvatarExpandProgress(anim.getAnimatedFraction()));
        expandAnimator.setInterpolator(CubicBezierInterpolator.EASE_OUT_QUINT);

        frameLayout.addView(avatarContainer2, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.START));
        // The action row rides inside the header container the way ProfileActivity places it
        // (avatarContainer2.addView(actionsView, createFrame(-1, -1)), ProfileActivity.java:5491);
        // its Y is what needLayout() moves as the header collapses.
        avatarContainer2.addView(actionsView, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        frameLayout.addView(actionBar);

        // The shell's insets land on the fragment view the way NativeDoActivity's land on its
        // content view; this screen keeps the last list row clear of the gesture bar. The bottom
        // is read from the same helper the shell uses, so the list pads by exactly the bar.
        ViewCompat.setOnApplyWindowInsetsListener(frameLayout, (view, insets) -> {
            bottomInset = AndroidUtilities.getDefaultWindowInsets(insets, false).bottom;
            listView.setPadding(0, listView.getPaddingTop(), 0, listBottomPadding());
            // The pages clear the same gesture bar the info list does.
            for (TabPageState page : tabPages) {
                if (page != null) {
                    page.listView.setPadding(0, page.listView.getPaddingTop(), 0, listBottomPadding());
                }
            }
            return WindowInsetsCompat.CONSUMED;
        });

        fragmentView = frameLayout;
        // The first draw can precede the profile read (the real site is not the fake one). Bind
        // the simple-glass capture now, as ProfileActivity.setupHeaderGlass does at the end of
        // createView, so GlassEngine's first post-draw has a root for the capture.
        bindGlassViews();
        // The session is read before the profile: an account with no usable session gets the
        // explicit state (and the read is not even sent), and a tab opened before a login catches
        // up the moment the session lands.
        stateUi = null;
        lastSessionState = container.getSessionCoordinator().getSessionState().getValue();
        observeSession();
        if (lastSessionState instanceof AppSessionState.Authenticated) {
            // Another user's cached level may predate a privacy edit or an expired ignore.
            loadProfile(!hasMainTabs);
        }
        ViewCompat.requestApplyInsets(frameLayout);
        org.telegram.messenger.NotificationCenter.getGlobalInstance().addObserver(
                themeObserver, org.telegram.messenger.NotificationCenter.needSetDayNightTheme);
        return fragmentView;
    }

    /**
     * Upstream's profile header (ProfileActivity.createHeaderBar): the glass bar carries the QR /
     * back button and the menu, while the old action bar keeps only the header's geometry.
     */
    private void createHeaderBar(Context context, boolean hasMainTabs) {
        // ProfileActivity.java:7960-7971: the selection's own factor animation updates the
        // header titles' alpha, not only the next layout or scroll.
        simpleActionBar = new SimpleActionBar(context, resourceProvider) {
            @Override
            public void onFactorChanged(int id, float factor, float fraction, FactorAnimator callee) {
                super.onFactorChanged(id, factor, fraction, callee);
                updateHeaderBar();
            }
        };
        simpleActionBar.setTitlesAlpha(0f);
        simpleActionBar.setOccupyStatusBar(actionBar.getOccupyStatusBar());
        if (hasMainTabs) {
            simpleActionBar.setBackButtonImage(R.drawable.outline_header_qr_24);
            simpleActionBar.setBackButtonContentDescription(
                    org.telegram.messenger.LocaleController.getString(R.string.QrCode));
        } else {
            simpleActionBar.setBackButtonImage(R.drawable.ic_ab_back);
        }
        // Upstream's ProfileActivity:7978 wires the bar's sub-menus to its fragment overlay, so a
        // sub-item opens out of the button itself instead of dropping from the top of the window.
        // This bar is built by hand here, so it needs the same provider BaseFragment gives the
        // bar it creates (BaseFragment.java:485); without it the sub-menu falls back to a window.
        simpleActionBar.setMenuOverlayProvider(this::getSimpleMenuOverlay);
        final org.telegram.ui.ActionBar.SimpleActionBarMenuItem overflowItem =
                simpleActionBar.createMenu().addItem(MENU_ITEM_OVERFLOW,
                        org.telegram.messenger.R.drawable.ic_ab_other, resourceProvider);
        overflowItem.setContentDescription(
                org.telegram.messenger.LocaleController.getString(org.telegram.messenger.R.string.AccDescrMoreOptions));
        if (hasMainTabs) {
            overflowItem.addSubItem(MENU_ITEM_SHARE_PROFILE, R.drawable.msg_share, "分享个人主页");
            overflowItem.addSubItem(MENU_ITEM_COPY_PROFILE_LINK, R.drawable.msg_link2, "复制链接");
        }
        simpleActionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == MENU_ITEM_OVERFLOW) {
                    showProfileMenu(overflowItem);
                    return;
                }
                if (id == MENU_ITEM_SHARE_PROFILE) {
                    shareProfile();
                    return;
                }
                if (id == MENU_ITEM_COPY_PROFILE_LINK) {
                    copyProfileLink();
                    return;
                }
                if (id != -1) {
                    ActionBar.ActionBarMenuOnItemClick profileClick =
                            actionBar.getActionBarMenuOnItemClick();
                    if (profileClick != null) {
                        profileClick.onItemClick(id);
                    }
                    return;
                }
                if (hasMainTabs) {
                    presentFragment(ProfileQrFragment.forProfile(
                            username(), displayName(),
                            profile == null ? null : profile.getAvatarTemplate(), profileUrl()));
                } else {
                    finishFragment();
                }
            }
        });
        simpleActionBar.setBackground(null);
        actionBar.setVisibility(View.INVISIBLE);
    }

    private void copyProfileLink() {
        copyLink(profileUrl());
    }

    private void copyLink(String url) {
        if (AndroidUtilities.addToClipboard(url)) {
            org.telegram.ui.Components.BulletinFactory.of(this).createCopyLinkBulletin().show();
        }
    }

    private void showProfileMenu(View anchor) {
        if (profileMenu != null && profileMenu.isShown()) {
            return;
        }
        profileMenu = ItemOptions.makeOptions(this, anchor)
                .add(R.drawable.msg_share, "分享个人主页", this::shareProfile)
                .add(R.drawable.msg_link2, "复制链接", this::copyProfileLink);
        if (canChangeLevel() && profile.getCanIgnoreUser()) {
            final int epoch = loadEpoch;
            final boolean lift = isIgnored;
            profileMenu.add(R.drawable.msg_block, lift ? "取消忽略" : "忽略用户", !lift, () -> {
                if (epoch != loadEpoch || !canChangeLevel() || lift != isIgnored) {
                    return;
                }
                if (lift) {
                    PreferencesFragment.confirmLift(this, username(), "取消忽略",
                            () -> changeIgnore(epoch, null));
                } else {
                    PreferencesFragment.chooseIgnoreDuration(this, username(),
                            until -> changeIgnore(epoch, until));
                }
            });
        }
        profileMenu.show();
    }

    private void invalidateProfileActions() {
        loadEpoch++;
        resetAvatarExpansion();
        stopFollowProgress();
        savingLevel = false;
        dismissCurrentDialog();
        if (profileMenu != null) {
            profileMenu.dismiss();
            profileMenu = null;
        }
    }

    /**
     * The tab host rebuilds a page's views (a theme switch) without destroying the fragment: the
     * observer belongs to the views, so it is dropped here and started again from
     * {@link #createView}. Bumping the epoch drops any read still in flight for the old views.
     */
    @Override
    public void clearViews() {
        stopPageEntrances();
        stopSessionObservation();
        invalidateProfileActions();
        profile = null;
        deferredUntilFlightEnd.clear();
        super.clearViews();
    }

    private void stopPageEntrances() {
        for (TabPageState page : tabPages) {
            if (page != null) page.stopEntrance();
        }
    }

    @Override
    public void onPause() {
        stopPageEntrances();
        super.onPause();
    }

    @Override
    public void onFragmentDestroy() {
        stopPageEntrances();
        org.telegram.messenger.NotificationCenter.getGlobalInstance().removeObserver(
                themeObserver, org.telegram.messenger.NotificationCenter.needSetDayNightTheme);
        stopSessionObservation();
        invalidateProfileActions();
        deferredUntilFlightEnd.clear();
        transitionAnimationInProgress = false;
        // A flight torn down mid-way (the host destroyed) must not leave the topic's header
        // hidden: the animator's own end listener restores it otherwise.
        if (previousTransitionActionBar != null) {
            previousTransitionActionBar.setSkipDrawChild(false);
            previousTransitionActionBar = null;
        }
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
     * so a value equal to it changes nothing; anything else drops the old account's profile and,
     * when the session is usable again, reads it again - immediately, so an open tab never keeps
     * showing the previous account.
     */
    private void onSessionState(AppSessionState state) {
        boolean identityChanged = !SessionUi.identity(lastSessionState).equals(SessionUi.identity(state));
        lastSessionState = state;
        if (identityChanged) {
            for (TabPageState page : tabPages) {
                if (page == null) continue;
                page.stopEntrance();
                page.entered = false;
            }
            invalidateProfileActions();
            resetForReload();
        }
        if (state instanceof AppSessionState.Authenticated) {
            if (identityChanged) {
                stateUi = null;
                if (isRootProfile()) {
                    // The own tab root is whatever account is signed in: a new one is that
                    // account's own profile, so the header, the tabs and their streams follow it.
                    refreshHeaderIdentity();
                    resetMediaForReload();
                }
                notifyRowsChanged();
                // The cache may hold the previous read of this account; a recovery re-reads it.
                loadProfile(true);
            }
        } else {
            stateUi = SessionUi.stateFor(state);
            buildStateRow();
            notifyRowsChanged();
        }
    }

    /** Drops everything the tab area read for the previous account, so a new identity's tabs are its own. */
    private void resetMediaForReload() {
        topicsFeed = null;
        repliesFeed = null;
        likesFeed = null;
        for (TabPageState page : tabPages) {
            if (page != null) {
                page.resetForNewIdentity();
            }
        }
        for (TabPageState page : tabPages) {
            if (page != null) {
                page.loadFirstIfNeeded();
            }
        }
    }

    /** Drops everything read for the previous identity, including the header's picture. */
    private void resetForReload() {
        profile = null;
        summary = null;
        avatarUser = null;
        expandedAvatarUser = null;
        expandedAvatarBound = false;
        actionsView.setVisibility(View.GONE);
        avatarImage.setImageDrawable(headerAvatarDrawable());
        expandedPhotoView.setImageDrawable(null);
        isFollowed = false;
        isMuted = false;
        rows.clear();
        mediaRow = -1;
        bookmarksRow = -1;
    }

    /** The single row a session state draws in place of the profile's own info block. */
    private void buildStateRow() {
        rows.clear();
        mediaRow = -1;
        bookmarksRow = -1;
        // The follow / message / share buttons act on a session that is not usable; they go with
        // the profile they belong to and come back when a read does.
        if (actionsView != null) {
            actionsView.setVisibility(View.GONE);
        }
        rows.add(Row.state(SessionUi.text(getContext(), stateUi)));
    }

    /** The tap on the state row: recover the session, or read again. */
    private void onStateAction() {
        if (stateUi == null) {
            return;
        }
        SessionUiAction action = SessionUi.action(stateUi);
        if (action == SessionUiAction.Retry) {
            stateUi = null;
            resetForReload();
            rows.clear();
            notifyRowsChanged();
            loadProfile(true);
            return;
        }
        openRecovery(action == SessionUiAction.OpenVerification);
    }

    /**
     * The session is dealt with where the site can be: the recovery flow in the login WebView. Its
     * own completion publishes the usable session; this screen's observer re-reads the profile when
     * that changes the account, and the explicit completion re-reads it when it does not, so a
     * cancelled verification neither recovers nor refreshes.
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
        invalidateProfileActions();
        stateUi = null;
        resetForReload();
        if (isRootProfile()) {
            resetMediaForReload();
        }
        notifyRowsChanged();
        loadProfile(true);
    }

    /** The room the list keeps under its last row: the usual list end plus the gesture bar and
     * the tab host's strip. */
    private int listBottomPadding() {
        return AndroidUtilities.dp(4) + bottomInset + additionNavigationBarHeight;
    }

    /** A second tap on the reader's tab: the list goes back to its top. */
    @Override
    public void onParentScrollToTop() {
        if (listView != null) {
            listView.smoothScrollToPosition(0);
        }
    }

    /**
     * The page reaches the bottom of the window itself, pushed or not: the shell reserves no band
     * for the gesture bar, and this screen pads its own last row clear of it.
     */
    @Override
    public boolean isSupportEdgeToEdge() {
        return true;
    }

    @Override
    public boolean drawEdgeNavigationBar() {
        return false;
    }

    /**
     * An action opens the topic it happened in, at the floor it happened on: the site answers a
     * request for a floor with the window of posts around it, so the reader lands on the post the
     * row is about rather than at the top of a topic that may be hundreds of floors long.
     */
    private void presentAction(TopicSummary action) {
        presentFragment(TopicFragment.forFloor(
                action.getId(), action.getTitle(), action.getTargetPostNumber()));
    }

    /**
     * Whether this screen is the shell's own {@code 我的} tab root. It is the reader's own profile,
     * so the account it shows is whatever the session currently is; a pushed profile is about one
     * viewed reader and keeps that target even when the account behind the app changes.
     */
    private boolean isRootProfile() {
        return getArguments() != null && getArguments().getBoolean(ARG_ROOT, false);
    }

    private AppSessionState sessionState() {
        if (container == null && getParentActivity() != null) {
            container = NativeDo.container(getParentActivity());
        }
        return container == null ? null : container.getSessionCoordinator().getSessionState().getValue();
    }

    /** The signed-in account's username, which only the own tab root follows; empty when there is none. */
    private String sessionUsername() {
        AppSessionState state = sessionState();
        if (state instanceof AppSessionState.Authenticated) {
            String name = ((AppSessionState.Authenticated) state).getSnapshot().getUsername();
            return name == null ? "" : name;
        }
        return "";
    }

    private String sessionDisplayName() {
        AppSessionState state = sessionState();
        if (state instanceof AppSessionState.Authenticated) {
            String name = ((AppSessionState.Authenticated) state).getSnapshot().getDisplayName();
            return name == null ? "" : name;
        }
        return "";
    }

    private String username() {
        if (isRootProfile()) {
            String session = sessionUsername();
            if (!session.isEmpty()) {
                return session;
            }
        }
        return getArguments() == null ? "" : getArguments().getString(ARG_USERNAME, "");
    }

    private String displayName() {
        if (isRootProfile()) {
            String session = sessionDisplayName();
            if (!session.isEmpty()) {
                return session;
            }
        }
        String name = getArguments() == null ? "" : getArguments().getString(ARG_DISPLAY_NAME, "");
        if (name != null && !name.isEmpty()) {
            return name;
        }
        return username();
    }

    /**
     * The own tab root's header follows the account: a different reader's login is a different
     * profile, so the name and @username lines are re-derived from the new session. A pushed
     * profile is never touched by this - it keeps the reader it was opened for.
     */
    private void refreshHeaderIdentity() {
        if (nameTextView != null) {
            nameTextView.setText(displayName());
        }
        updateHeaderSubtitle(false);
        // A changed reading is a changed stand-in: re-seed the initials if no picture is drawn.
        if (avatarImage != null && avatarImage.getImageReceiver().getBitmap() == null) {
            avatarImage.setImageDrawable(headerAvatarDrawable());
        }
    }

    private void loadProfile(boolean forceRefresh) {
        container = NativeDo.container(getParentActivity());
        // Without a usable session there is nothing private to read: the state row is the screen.
        if (!(lastSessionState instanceof AppSessionState.Authenticated)) {
            return;
        }
        final int epoch = loadEpoch;
        kotlin.jvm.functions.Function1<UserProfile, kotlin.Unit> onLoaded = loaded -> {
            if (epoch != loadEpoch) {
                return kotlin.Unit.INSTANCE;
            }
            // Accept the model now; rebuilding views mid-flight would move the landing target.
            profile = loaded;
            isFollowed = loaded.isFollowed();
            isMuted = loaded.getMuted();
            isIgnored = loaded.getIgnored();
            ownProfile = isOwnProfile();
            avatarUser = DiscourseAvatars.INSTANCE.user(
                    loaded.getUsername(),
                    loaded.getDisplayName(),
                    loaded.getAvatarTemplate(),
                    container.getBaseUrl(),
                    loaded.getAnimatedAvatarUrl());
            // The pull-down draws the same picture across the whole screen width; the site's own
            // template takes a size, so the expanded state reads a larger copy of it.
            expandedAvatarUser = DiscourseAvatars.INSTANCE.user(
                    loaded.getUsername(),
                    loaded.getDisplayName(),
                    loaded.getAvatarTemplate(),
                    container.getBaseUrl(),
                    loaded.getAnimatedAvatarUrl(),
                    DiscourseAvatars.EXPANDED_SIZE);
            runAfterFlight(() -> {
                // The views or session may have changed while this answer waited.
                if (epoch != loadEpoch) {
                    return;
                }
                stateUi = null;
                buildRows(loaded);
                buildActions(loaded);
                buildMedia();
                notifyRowsChanged();
                bindAvatar();
                fetchAvatar();
                loadSummary();
            });
            return kotlin.Unit.INSTANCE;
        };
        kotlin.jvm.functions.Function1<Throwable, kotlin.Unit> onFailed = error -> {
            if (epoch != loadEpoch) {
                return kotlin.Unit.INSTANCE;
            }
            FileLog.e("profile failed", error);
            // A profile that did not arrive is its own explicit state, not a blank screen: the
            // failure's kind decides whether the tap recovers the session or just reads again.
            stateUi = SessionUi.stateForLoadFailure(error);
            runAfterFlight(() -> {
                if (epoch != loadEpoch) {
                    return;
                }
                buildStateRow();
                notifyRowsChanged();
            });
            return kotlin.Unit.INSTANCE;
        };
        if (forceRefresh) {
            ProfileLoader.INSTANCE.refresh(container, username(), onLoaded, onFailed);
        } else {
            ProfileLoader.INSTANCE.load(container, username(), onLoaded, onFailed);
        }
    }

    /**
     * The stats the profile endpoint does not carry. The summary is drawn as soon as it arrives
     * (the list re-binds); a site that hides it, or an outage, leaves the fields the profile did
     * send standing.
     */
    private void loadSummary() {
        if (!(lastSessionState instanceof AppSessionState.Authenticated)) {
            return;
        }
        final int epoch = loadEpoch;
        ProfileLoader.INSTANCE.loadSummary(container, username(), loaded -> {
            if (epoch != loadEpoch) {
                return kotlin.Unit.INSTANCE;
            }
            summary = loaded;
            runAfterFlight(() -> {
                if (epoch == loadEpoch && profile != null) {
                    buildRows(profile);
                    notifyRowsChanged();
                }
            });
            return kotlin.Unit.INSTANCE;
        }, error -> {
            FileLog.e("profile summary failed", error);
            return kotlin.Unit.INSTANCE;
        });
    }

    /** The header's picture, once the site's bytes are on disk, the way the head cell used to read it. */
    private void bindAvatar() {
        if (avatarImage == null || avatarUser == null) {
            return;
        }
        ImageLocation avatar = DiscourseAvatars.INSTANCE.imageLocation(avatarUser);
        if (avatar != null) {
            avatarImage.setImage(avatar, "50_50", headerAvatarDrawable(), avatarUser);
            // The pull-down is only offered once the head has a real picture to grow.
            allowPullingDown = canPullDown();
        } else if (avatarImage.getImageReceiver().getBitmap() == null) {
            // The bytes are not on disk yet: the initials stand in, not an empty spot.
            avatarImage.setImageDrawable(headerAvatarDrawable());
        }
    }

    /** The header's stand-in initials, from the answered profile or the identity it opened for. */
    private AvatarDrawable headerAvatarDrawable() {
        if (avatarPlaceholder == null) {
            avatarPlaceholder = new AvatarDrawable();
        }
        TLRPC.User user = avatarUser;
        if (user == null) {
            user = DiscourseAvatars.INSTANCE.user(username(), displayName(), "",
                    container == null ? "" : container.getBaseUrl());
        }
        avatarPlaceholder.setInfo(0, user);
        return avatarPlaceholder;
    }

    /**
     * The avatar travels from the site's own template the way the topic list's rows fetch theirs,
     * and the expanded header's larger copy travels with it - the site's template takes a size, so
     * the square the pull-down opens draws the same picture at full resolution.
     */
    private void fetchAvatar() {
        final int epoch = loadEpoch;
        String url = DiscourseAvatars.INSTANCE.url(
                profile == null ? null : profile.getAvatarTemplate(),
                container.getBaseUrl(),
                DiscourseAvatars.DEFAULT_SIZE);
        if (url != null && avatarUser != null && !DiscourseAvatars.INSTANCE.isCached(avatarUser)) {
            DiscourseLoader.INSTANCE.cacheAvatar(container, url, avatarUser, () -> {
                // A picture that lands after the account changed belongs to the previous profile.
                if (epoch != loadEpoch) {
                    return kotlin.Unit.INSTANCE;
                }
                // The header and action rows share the avatar; rebind them after the flight.
                runAfterFlight(() -> {
                    if (epoch != loadEpoch) {
                        return;
                    }
                    bindAvatar();
                    notifyRowsChanged();
                });
                return kotlin.Unit.INSTANCE;
            });
        }
        String expandedUrl = DiscourseAvatars.INSTANCE.url(
                profile == null ? null : profile.getAvatarTemplate(),
                container.getBaseUrl(),
                DiscourseAvatars.EXPANDED_SIZE);
        if (expandedUrl != null && expandedAvatarUser != null
                && !DiscourseAvatars.INSTANCE.isCached(expandedAvatarUser)) {
            DiscourseLoader.INSTANCE.cacheAvatar(container, expandedUrl, expandedAvatarUser, () -> {
                if (epoch != loadEpoch) {
                    return kotlin.Unit.INSTANCE;
                }
                bindExpandedAvatar();
                return kotlin.Unit.INSTANCE;
            });
        } else {
            bindExpandedAvatar();
        }
    }

    /**
     * The large copy, drawn as the avatar's own foreground layer while the header is expanded (the
     * way upstream's AvatarImageView foreground carries the gallery's picture across the animation);
     * its alpha is the expansion's fraction, so the small picture hands over as the square opens.
     */
    private void bindExpandedAvatar() {
        if (avatarImage == null || expandedAvatarUser == null) {
            return;
        }
        ImageLocation big = DiscourseAvatars.INSTANCE.imageLocation(expandedAvatarUser);
        if (big != null) {
            avatarImage.setForegroundImage(big, null, avatarImage.getImageReceiver().getDrawable());
            if (expandedPhotoView != null) {
                expandedPhotoView.setImage(big, "1080_1080", (android.graphics.drawable.Drawable) null, null);
            }
            expandedAvatarBound = true;
        } else if (expandedPhotoView != null && avatarImage.getImageReceiver().getDrawable() != null) {
            // Until the site's larger copy lands, the expanded square carries the small avatar's
            // own picture rather than a blank header (upstream's gallery has the same thumbnail).
            expandedPhotoView.setImageDrawable(avatarImage.getImageReceiver().getDrawable());
        }
    }

    /**
     * A tap on the expanded photo opens upstream's {@link PhotoViewer} with the avatar's own
     * Discourse bytes. It is the site's local file, not a Telegram photo: no account, no datacenter
     * lookup. The title is the reader's name and the subtitle their username; Discourse's user
     * payload carries no photo date, so no date is invented.
     */
    private void openExpandedPhoto() {
        if (getParentActivity() == null || profile == null || stateUi != null) {
            return;
        }
        // The avatar is a file this client already downloaded, not a Telegram photo. Upstream's
        // PhotoViewer takes a local file through a PhotoEntry; its location branch has no title
        // for a caller without a dialog, while the local-photo branch asks the provider for the
        // title and subtitle. An animated avatar is shown as its still first frame here, rather
        // than entering the location branch's animation without an autoplay filter (which left
        // the viewer black).
        File file = expandedAvatarUser != null
                ? DiscourseAvatars.INSTANCE.localFile(expandedAvatarUser)
                : null;
        if (file == null && avatarImage != null) {
            ImageLocation location = avatarImage.getImageReceiver().getImageLocation();
            if (location != null && !TextUtils.isEmpty(location.path)) {
                file = new File(location.path);
            }
        }
        if (file == null || !file.exists() || file.length() == 0) {
            return;
        }
        // ImageLoader recognizes an animation by the file's extension, and a PhotoEntry has no
        // autoplay filter in the viewer: a GIF avatar would become a stopped AnimatedFileDrawable
        // with no frame. Save its first frame as a still the local-photo path can draw.
        final File source = file;
        final File stillFile = firstFrameStill(source);
        final MediaController.PhotoEntry entry = new MediaController.PhotoEntry(
                // A non-zero bucket and date keep PhotoViewer from treating this as a fresh camera
                // capture, so the provider's own title and subtitle are what the bar shows.
                1, 0, 1L, stillFile.getAbsolutePath(), 0, false, 0, 0, stillFile.length());
        final PhotoViewer viewer = PhotoViewer.getInstance();
        viewer.setParentActivity(getParentActivity(), resourceProvider);
        final int epoch = loadEpoch;
        final String title = displayName();
        final String handle = username();
        final boolean opened = viewer.openPhotoForSelect(Collections.singletonList(entry), 0,
                PhotoViewer.SELECT_TYPE_NO_SELECT, false, new NativeDoHooks.GalleryProvider() {
                    @Override
                    public PhotoViewer.PlaceProviderObject getPlaceForPhoto(org.telegram.messenger.MessageObject message,
                            TLRPC.FileLocation location, int index, boolean needPreview, boolean closing) {
                        BackupImageView anchor = isPulledDown ? expandedPhotoView : avatarImage;
                        if (epoch != loadEpoch || index != 0 || !anchor.isShown() || !anchor.isAttachedToWindow()
                                || anchor.getImageReceiver().getBitmap() == null) return null;
                        int[] coords = new int[2];
                        anchor.getLocationInWindow(coords);
                        PhotoViewer.PlaceProviderObject place = new PhotoViewer.PlaceProviderObject();
                        place.viewX = coords[0];
                        place.viewY = coords[1];
                        place.parentView = anchor;
                        place.imageReceiver = anchor.getImageReceiver();
                        place.thumb = place.imageReceiver.getBitmapSafe();
                        place.radius = place.imageReceiver.getRoundRadius(true);
                        place.scale = anchor == avatarImage ? avatarContainer.getScaleX() : 1f;
                        place.size = -1;
                        if (!closing) currentSource = place.imageReceiver;
                        return place;
                    }

                    @Override
                    public CharSequence getTitleFor(int index) {
                        return title;
                    }

                    @Override
                    public CharSequence getSubtitleFor(int index) {
                        return handle.isEmpty() ? null : "@" + handle;
                    }

                    @Override
                    public void onClose() {
                        if (stillFile != source) {
                            stillFile.delete();
                        }
                    }
                }, null);
        if (!opened && stillFile != source) {
            stillFile.delete();
        }
    }

    /** The first frame of an animated avatar as a JPEG beside it; other files are already stills. */
    private File firstFrameStill(File source) {
        final String name = source.getName().toLowerCase(Locale.US);
        if (!name.endsWith(".gif") && !name.endsWith(".webm") && !name.endsWith(".mp4")) {
            return source;
        }
        Bitmap bitmap = BitmapFactory.decodeFile(source.getAbsolutePath());
        if (bitmap == null) {
            final MediaMetadataRetriever retriever = new MediaMetadataRetriever();
            try {
                retriever.setDataSource(source.getAbsolutePath());
                bitmap = retriever.getFrameAtTime(0);
            } catch (RuntimeException e) {
                FileLog.e(e);
            } finally {
                try {
                    retriever.release();
                } catch (IOException | RuntimeException ignore) {
                }
            }
        }
        if (bitmap == null) {
            return source;
        }
        final File still = new File(source.getParentFile(), source.getName() + ".viewer.jpg");
        try (FileOutputStream out = new FileOutputStream(still)) {
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)) {
                still.delete();
                return source;
            }
        } catch (IOException e) {
            FileLog.e(e);
            still.delete();
            return source;
        } finally {
            bitmap.recycle();
        }
        return still;
    }

    /** Upstream's own gate on the pull-down (ProfileActivity.java:12869): a real photo, portrait, no reader. */
    private boolean canPullDown() {
        return !AndroidUtilities.isTablet()
                && listView.getMeasuredWidth() <= listView.getMeasuredHeight()
                && avatarImage != null
                && (avatarImage.getImageReceiver().hasNotThumb()
                    || transitionAvatar != null && transitionAvatar.hasNotThumb())
                && !AndroidUtilities.isAccessibilityScreenReaderEnabled();
    }

    // Keep each cooked anchor's own range, including repeated labels. Never leave Android's
    // unrestricted URLSpan on the view, even when the address is malformed or not a web link.
    private CharSequence profileBio(String cooked) {
        if (TextUtils.isEmpty(cooked)) return "";
        org.jsoup.nodes.Document document = org.jsoup.Jsoup.parseBodyFragment(cooked);
        document.select("script, style, img, [hidden], spoiler, [data-spoiler], .spoiler, .spoiled").remove();
        document.outputSettings().prettyPrint(false);
        SpannableStringBuilder text = new SpannableStringBuilder(HtmlCompat.fromHtml(
                document.body().html(), HtmlCompat.FROM_HTML_MODE_COMPACT));
        for (URLSpan span : text.getSpans(0, text.length(), URLSpan.class)) {
            int start = text.getSpanStart(span);
            int end = text.getSpanEnd(span);
            text.removeSpan(span);
            addProfileLink(text, start, end, span.getURL());
        }
        int first = 0, last = text.length();
        while (first < last && Character.isWhitespace(text.charAt(first))) first++;
        while (last > first && Character.isWhitespace(text.charAt(last - 1))) last--;
        return text.subSequence(first, last);
    }

    private void addProfileLink(SpannableStringBuilder text, int start, int end, String href) {
        if (start >= end || href == null || href.trim().isEmpty()) return;
        String address = href.trim();
        okhttp3.HttpUrl target = address.startsWith("/")
                ? okhttp3.HttpUrl.get(container.getBaseUrl()).resolve(address)
                : okhttp3.HttpUrl.parse(address);
        if (target == null) return;
        text.setSpan(new URLSpan(target.toString()) {
            @Override public void onClick(View widget) {
                if (getParentActivity() == null) return;
                BaseFragment screen = SiteLinks.screenFor(getURL(), container.getBaseUrl());
                if (screen != null) presentFragment(screen);
                else org.telegram.messenger.browser.Browser.openUrl(getParentActivity(), getURL());
            }
        }, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    /**
     * The screen's rows, in the order it shows them: the bio upstream's info block leads with
     * (ProfileActivity's AboutLinkCell slot), then the reader's fields, then their stats. Every
     * field the site sent and left non-empty becomes one row; a field it did not send is not a row
     * of dashes.
     */
    private void buildRows(UserProfile loaded) {
        Row anchor = null;
        int anchorOffset = 0;
        if (listView != null) {
            for (int i = 0; i < listView.getChildCount(); i++) {
                View child = listView.getChildAt(i);
                int position = listView.getChildAdapterPosition(child);
                if (child.getBottom() > 0 && position >= 0 && position < rows.size()) {
                    anchor = rows.get(position);
                    anchorOffset = layoutManager.getDecoratedTop(child) - listView.getPaddingTop();
                    break;
                }
            }
        }
        rows.clear();
        CharSequence bioText = profileBio(loaded.getBio());
        if (!TextUtils.isEmpty(bioText)) {
            rows.add(Row.bio(bioText));
            rows.add(Row.shadow("资料"));
        }
        rows.add(Row.section("资料"));
        addIfPresent("用户名", loaded.getUsername());
        rows.add(Row.detail("信任等级", String.valueOf(loaded.getTrustLevel())));
        addIfPresent("头衔", loaded.getTitle());
        addIfPresent("用户组", loaded.getPrimaryGroupName());
        addIfPresent("所在地", loaded.getLocation());
        String website = loaded.getWebsite().trim();
        String name = loaded.getWebsiteName().trim();
        if (!website.isEmpty() || !name.isEmpty()) {
            SpannableStringBuilder label = new SpannableStringBuilder(name.isEmpty() ? website : name);
            addProfileLink(label, 0, label.length(), website);
            rows.add(Row.detail("个人网站", label));
        }
        addIfPresent("加入时间", date(loaded.getCreatedAt()));
        addIfPresent("最近活跃", date(loaded.getLastSeenAt()));
        addIfPresent("最后发帖", date(loaded.getLastPostedAt()));
        rows.add(Row.shadow("统计"));
        rows.add(Row.section("统计"));
        // The summary's own numbers first: they are the ones the site's profile page shows, and a
        // summary the reader may not see leaves them out rather than printing zeroes.
        if (summary != null) {
            rows.add(Row.detail("话题", String.valueOf(summary.getTopicCount())));
            rows.add(Row.detail("帖子", String.valueOf(summary.getPostCount())));
            rows.add(Row.detail("获赞", String.valueOf(summary.getLikesReceived())));
            rows.add(Row.detail("送出赞", String.valueOf(summary.getLikesGiven())));
            rows.add(Row.detail("访问天数", String.valueOf(summary.getDaysVisited())));
            rows.add(Row.detail("阅读帖子", String.valueOf(summary.getPostsReadCount())));
        }
        addIfPresent("阅读时长", readTime(loaded.getTimeRead()));
        rows.add(Row.detail("浏览", String.valueOf(loaded.getProfileViewCount())));
        rows.add(Row.detail("徽章", String.valueOf(loaded.getBadgeCount())));
        rows.add(Row.detail("得分", String.valueOf(loaded.getGamificationScore())));
        rows.add(Row.detail("关注者", String.valueOf(loaded.getTotalFollowers())));
        rows.add(Row.detail("关注中", String.valueOf(loaded.getTotalFollowing())));
        rows.add(Row.detail("被采纳回复", String.valueOf(loaded.getAcceptedAnswers())));
        // The tab area is the list's last row, and it is re-appended here whenever the rows are
        // rebuilt (a late summary read rebuilds them): a rows list without it would leave the
        // already-built tab area unreachable below the last stat row.
        if (mediaView != null) {
            rows.add(Row.shadow("动态"));
            mediaRow = rows.size();
            rows.add(Row.media());
        }
        // Statistics insert above the reader. Preserve the same row, not its old adapter position.
        if (anchor != null) {
            for (int i = 0; i < rows.size(); i++) {
                Row row = rows.get(i);
                if (row.type == anchor.type && TextUtils.equals(row.label, anchor.label)) {
                    layoutManager.scrollToPositionWithOffset(i, anchorOffset);
                    break;
                }
            }
        }
    }

    private boolean isOwnProfile() {
        if (container == null || container.getSessionStore().snapshot() == null || profile == null) {
            return false;
        }
        String reader = container.getSessionStore().snapshot().getUsername();
        String shown = profile.getUsername();
        return reader != null && shown != null && reader.equalsIgnoreCase(shown);
    }

    private void addIfPresent(String label, String value) {
        if (value != null && !value.isEmpty()) {
            rows.add(Row.detail(label, value));
        }
    }

    /**
     * The row under the header, from the site's own answer: an action the site did not offer - a
     * private message it will not deliver, a follow it will not take - is not a button, and the
     * share action is always there because the profile link always is.
     */
    private void buildActions(UserProfile loaded) {
        if (actionsView == null) {
            return;
        }
        actionsView.beginApplyingActions(ownProfile ? ProfileActionsView.MODE_MY_PROFILE : ProfileActionsView.MODE_USER);
        if (ownProfile) {
            if (!actionsView.hasAction(ProfileActionsView.KEY_BOOKMARKS)) {
                actionsView.addBookmarks();
                actionsView.addSettings();
                actionsView.addShare();
            }
        } else {
            actionsView.set(ProfileActionsView.KEY_CHAT, loaded.getCanChatUser());
            actionsView.set(ProfileActionsView.KEY_MESSAGE, loaded.getCanSendPrivateMessage());
            actionsView.set(ProfileActionsView.KEY_FOLLOW, loaded.getCanFollow() && !isFollowed);
            actionsView.set(ProfileActionsView.KEY_UNFOLLOW, loaded.getCanFollow() && isFollowed);
            // The mute action is only offered when the site says the reader may mute this user;
            // setNotifications also gives it its Mute/Unmute label from the current state.
            actionsView.set(ProfileActionsView.KEY_NOTIFICATION, loaded.getCanMuteUser() && !isIgnored);
            if (loaded.getCanMuteUser() && !isIgnored) {
                actionsView.setNotifications(!isMuted);
            }
            actionsView.set(ProfileActionsView.KEY_SHARE, true);
        }
        actionsView.commitActions();
        actionsView.setVisibility(View.VISIBLE);
    }

    /**
     * What a button does. The writes come back through [ProfileLoader], and a successful one flips
     * the site's own state before the row is rebuilt - upstream re-applies its actions after a
     * write the same way (ProfileActivity.java:6911-6916). Public so a screen test can press the
     * button the view draws.
     */
    public void onActionClicked(int key, float x, float y) {
        switch (key) {
            case ProfileActionsView.KEY_CHAT:
                openChat();
                break;
            case ProfileActionsView.KEY_MESSAGE:
                openNewMessage();
                break;
            case ProfileActionsView.KEY_FOLLOW:
                setFollow(true);
                break;
            case ProfileActionsView.KEY_UNFOLLOW:
                setFollow(false);
                break;
            case ProfileActionsView.KEY_NOTIFICATION:
                // Both mute and normal erase an ignore, even from a queued tap on the old row.
                if (canChangeLevel() && profile.getCanMuteUser() && !isIgnored) {
                    setLevel(isMuted ? "normal" : "mute", null, isMuted ? "已取消静音" : "已静音");
                }
                break;
            case ProfileActionsView.KEY_SHARE:
                shareProfile();
                break;
            case ProfileActionsView.KEY_BOOKMARKS:
                presentFragment(new io.github.baba983.nativedo.bookmarks.BookmarksFragment());
                break;
            case ProfileActionsView.KEY_SETTINGS:
                presentFragment(new io.github.baba983.nativedo.settings.SettingsFragment());
                break;
            default:
                break;
        }
    }

    private void stopFollowProgress() {
        if (pendingFollowKey != 0 && actionsView != null) {
            actionsView.stopLoading(pendingFollowKey);
        }
        pendingFollowKey = 0;
    }

    private void setFollow(boolean follow) {
        if (pendingFollowKey != 0 || profile == null || ownProfile || !profile.getCanFollow()
                || follow == isFollowed || stateUi != null || !(lastSessionState instanceof AppSessionState.Authenticated)
                || getParentActivity() == null || actionsView == null || isFinished) {
            return;
        }
        final int epoch = loadEpoch;
        pendingFollowKey = follow ? ProfileActionsView.KEY_FOLLOW : ProfileActionsView.KEY_UNFOLLOW;
        actionsView.startLoading(pendingFollowKey);
        ProfileLoader.INSTANCE.setFollow(container, username(), follow, () -> {
            if (epoch != loadEpoch) return kotlin.Unit.INSTANCE;
            stopFollowProgress();
            isFollowed = follow;
            buildActions(profile);
            if (!isPaused()) showBulletin(follow ? "已关注" : "已取消关注", true);
            return kotlin.Unit.INSTANCE;
        }, error -> {
            if (epoch != loadEpoch) return kotlin.Unit.INSTANCE;
            stopFollowProgress();
            if (!isPaused()) showBulletin("操作失败，请重试", false);
            return kotlin.Unit.INSTANCE;
        });
    }

    private boolean canChangeLevel() {
        return profile != null && !ownProfile && !savingLevel && stateUi == null
                && lastSessionState instanceof AppSessionState.Authenticated && getParentActivity() != null;
    }

    private void changeIgnore(int epoch, String until) {
        boolean lift = until == null;
        if (epoch != loadEpoch || !canChangeLevel() || !profile.getCanIgnoreUser() || lift != isIgnored) {
            return;
        }
        setLevel(lift ? "normal" : "ignore", until, lift ? "已取消忽略" : "已忽略");
    }

    private void setLevel(String level, String until, String success) {
        final int epoch = loadEpoch;
        savingLevel = true;
        PreferencesLoader.INSTANCE.setUserLevel(container, username(), level, until, () -> {
            if (epoch == loadEpoch) {
                savingLevel = false;
                isIgnored = level.equals("ignore");
                isMuted = level.equals("mute");
                buildActions(profile);
                if (!isPaused()) {
                    showBulletin(success, true);
                }
            }
            return kotlin.Unit.INSTANCE;
        }, error -> {
            if (epoch == loadEpoch) {
                savingLevel = false;
                if (!isPaused()) {
                    PreferencesFragment.showSaveFailure(this, error);
                }
            }
            return kotlin.Unit.INSTANCE;
        });
    }

    /**
     * 私信 opens this client's own private-message composer, with the profile's own user filled in as
     * its recipient. The action is only offered while the profile says the reader may send one
     * ({@code can_send_private_message_to_user}), and the site still owns the final permission
     * check: a write it refuses comes back as its own message. The composer writes a private message
     * on the same {@code POST /posts.json} route a new topic takes, so nothing of the site's
     * rendered {@code /new-message} page is needed.
     */
    private void openNewMessage() {
        if (getParentActivity() == null || container == null) {
            return;
        }
        presentFragment(NewTopicFragment.privateMessage(username()));
    }

    /**
     * 聊天 opens the chat direct message with this user: the existing conversation when there is
     * one, otherwise a new one the site creates. It is offered only while the profile says the
     * user can be chatted with ({@code can_chat_user}); a refusal the site still makes is shown in
     * its own words.
     */
    private void openChat() {
        if (getParentActivity() == null || container == null || openingChat) {
            return;
        }
        openingChat = true;
        io.github.baba983.nativedo.chat.ChatLoader.INSTANCE.directMessage(container, username(), channel -> {
            openingChat = false;
            if (getParentActivity() != null) {
                presentFragment(io.github.baba983.nativedo.chat.ChatChannelFragment.forChannel(
                        channel.getId(), io.github.baba983.nativedo.chat.ChatRows.title(channel)));
            }
            return kotlin.Unit.INSTANCE;
        }, error -> {
            openingChat = false;
            FileLog.e("direct message failed: " + error.getClass().getSimpleName());
            String reason = error instanceof io.github.baba983.nativedo.core.network.DiscourseRefusalException
                    ? error.getMessage() : null;
            showBulletin(reason != null && !reason.isEmpty() ? reason : "无法发起聊天，请重试", false);
            return kotlin.Unit.INSTANCE;
        });
    }

    /** 分享 hands the profile's site URL to the system share sheet, the clipboard as fallback. */
    private void shareProfile() {
        shareLink(profileUrl());
    }

    private void shareLink(String url) {
        if (getParentActivity() == null) {
            return;
        }
        android.content.Intent intent = new android.content.Intent(android.content.Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(android.content.Intent.EXTRA_TEXT, url);
        try {
            getParentActivity().startActivity(
                    android.content.Intent.createChooser(intent, null));
        } catch (Exception e) {
            FileLog.e(e);
            copyLink(url);
        }
    }

    private String profileUrl() {
        String base = container == null ? "" : container.getBaseUrl().replaceAll("/+$", "");
        return base + "/u/" + username();
    }

    private void showBulletin(String text, boolean success) {
        try {
            org.telegram.ui.Components.BulletinFactory factory =
                    org.telegram.ui.Components.BulletinFactory.of(this);
            if (success) {
                factory.createSuccessBulletin(text).show();
            } else {
                factory.createErrorBulletin(text).show();
            }
        } catch (Exception e) {
            FileLog.e(e);
        }
    }


    // ---------------------------------------------------------------------------------------------
    // The tab area, ported from SharedMediaLayout's mechanism: a strip, a pager, and one
    // Discourse page per site list. The pages are RecyclerListViews of our own; nothing here
    // touches Telegram's own media loading.
    // ---------------------------------------------------------------------------------------------

    /** The tabs in the order the strip shows them; 书签 is the reader's own list only. */
    private static final int[] OWN_TABS = {TAB_TOPICS, TAB_REPLIES, TAB_LIKES, TAB_BOOKMARKS, TAB_BADGES};
    private static final int[] OTHER_TABS = {TAB_TOPICS, TAB_REPLIES, TAB_LIKES, TAB_BADGES};

    /** The site pages `/u/{u}/bookmarks.json` twenty at a time. */
    private static final int BOOKMARK_PAGE_SIZE = 20;

    private int pageCount() {
        return (ownProfile ? OWN_TABS : OTHER_TABS).length;
    }

    private int tabAt(int index) {
        int[] tabs = ownProfile ? OWN_TABS : OTHER_TABS;
        return index >= 0 && index < tabs.length ? tabs[index] : TAB_TOPICS;
    }

    private CharSequence tabTitle(int tab) {
        switch (tab) {
            case TAB_REPLIES:
                return "回复";
            case TAB_LIKES:
                return "点赞";
            case TAB_BOOKMARKS:
                return "书签";
            case TAB_BADGES:
                return "徽章";
            default:
                return "话题";
        }
    }

    private String emptyText(int tab) {
        switch (tab) {
            case TAB_REPLIES:
                return "还没有回复";
            case TAB_LIKES:
                return "还没有点赞";
            case TAB_BOOKMARKS:
                return "还没有书签";
            case TAB_BADGES:
                return "还没有徽章";
            default:
                return "还没有话题";
        }
    }

    /**
     * ProfileActivity.setupHeaderGlass: bind the simple-glass capture to the fragment's root and
     * info list as soon as createView has built them. Waiting for the profile read (and its media
     * row) leaves the engine's first post-draw with a null contentView on Android 12+.
     */
    private void bindGlassViews() {
        if (glassViewsBound || frameLayout == null || listView == null || simpleActionBar == null) {
            return;
        }
        final BaseFragmentSimpleGlass glass = getBaseSimpleGlass();
        glass.setViews(frameLayout, listView, simpleActionBar, resourceProvider);
        if (buttonsGlass != null) {
            simpleActionBar.setButtonsGlass(buttonsGlass.headerFactory);
            simpleActionBar.setMenuGlassStroke(false);
            simpleActionBar.setMenuGlass(buttonsGlass.menuFactory, buttonsGlass.menuSource);
        }
        simpleActionBar.setBackground(null);
        glassViewsBound = true;
    }

    /**
     * Builds the tab area and appends it to the info list. Called once the profile - and with it
     * whether this is the reader's own screen - is known.
     */
    private void buildMedia() {
        if (mediaView != null || frameLayout == null || listView == null) {
            return;
        }
        headerFadeView = new View(frameLayout.getContext());
        headerFadeView.setAlpha(0f);
        headerFadeView.setBackground(getBaseSimpleGlass().createActionBarFadeDrawable(headerFadeView));
        mediaView = new ProfileSharedMediaView(frameLayout.getContext(), resourceProvider,
                new ProfileSharedMediaView.Delegate() {
                    @Override
                    public int getTabCount() {
                        return pageCount();
                    }

                    @Override
                    public CharSequence getTabTitle(int index) {
                        return tabTitle(tabAt(index));
                    }

                    @Override
                    public View onCreatePageView(int index) {
                        return pageState(tabAt(index)).root;
                    }

                    @Override
                    public void onPageSelected(int index) {
                        stopPageEntrances();
                        pageState(tabAt(index)).loadFirstIfNeeded();
                        updateHeaderSubtitle(true);
                        // The pager added the incoming page inside its own touch of the tree; the
                        // row above it (the list) swallows layout requests while it is mid-layout,
                        // so the screen's own root asks for the pass that measures the new page.
                        if (frameLayout != null) {
                            frameLayout.requestLayout();
                        }
                    }

                    @Override
                    public void onPageReselected(int index) {
                        TabPageState state = tabPages[tabAt(index)];
                        if (state != null) {
                            state.listView.smoothScrollToPosition(0);
                        }
                    }
                }, getBaseSimpleGlass().factory, glassEngine::invalidate);
        mediaView.addView(headerFadeView, mediaView.indexOfChild(mediaView.getTabStrip()),
                new FrameLayout.LayoutParams(LayoutHelper.MATCH_PARENT, getHeaderBlurHeight(), Gravity.TOP));
        // The strip's glass samples the pages under it, so the fragment's own simple-glass source
        // records the pager in the media view's coordinate space (SharedMediaLayout's drawListForBlur).
        final BaseFragmentSimpleGlass glass = getBaseSimpleGlass();
        bindGlassViews();
        // ProfileActivity's listViewCapture: the rows are recorded as their parent draws them,
        // while the tab row, whose pager is recorded below, stays out of the list's source.
        listViewCapture = new ViewGroupPartRenderer(listView, frameLayout,
                (canvas, child, drawingTime) -> child != mediaView && listView.drawChild(canvas, child, drawingTime));
        listViewCapture.ignoreBlurCap = true;
        // The profile read may land after the first draw; by now the root/list are already bound
        // in createView. Keep the capture unclipped: the header's blur lives above the tab pager,
        // and clipping positions to the pager would discard it.
        glass.setClipView(null);
        glass.setCapture(this::captureMedia);
        mediaView.buildTabs();
        // The row the info list holds; settleHeaderInList gives it the list's visible height. The
        // rows are rebuilt here so the row is appended by the one place that knows the order.
        mediaView.setLayoutParams(new RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (profile != null) {
            buildRows(profile);
        }
        pageState(TAB_TOPICS).loadFirstIfNeeded();
    }

    /** The media pages under the strip, in the fragment's own glass coordinate space. */
    private final PointF mediaCapturePoint = new PointF();

    private void captureMedia(Canvas canvas, RectF position) {
        if (mediaView == null) {
            return;
        }
        // ProfileActivity's iBlur3Capture keeps the info rows in the source as well as the media
        // pages. The previous pager-only capture erased the rows from the glass as soon as the
        // profile read built its tab area, leaving the collapsed header over an empty capture.
        Blur3Utils.captureRelativeParent(listView::captureSectionsBackgrounds, canvas, position, listView, frameLayout);
        if (listViewCapture != null) {
            listViewCapture.capture(canvas, position);
        }
        final View pager = mediaView.getPager();
        if (!ViewPositionWatcher.computeCoordinatesInParent(pager, frameLayout, mediaCapturePoint)) {
            return;
        }
        canvas.save();
        canvas.clipRect(position);
        canvas.translate(mediaCapturePoint.x, mediaCapturePoint.y);
        pager.draw(canvas);
        canvas.restore();
    }

    private TabPageState pageState(int tab) {
        if (tabPages[tab] == null) {
            tabPages[tab] = new TabPageState(tab);
        }
        return tabPages[tab];
    }

    /**
     * The day/night switch: the surfaces that had their colour baked in when they were built read
     * the theme again (the two lists' page surfaces and the tab strip's band).
     */
    private void applyThemeColors() {
        if (listView != null) {
            listView.setBackgroundColor(getThemedColor(Theme.key_windowBackgroundGray));
        }
        for (TabPageState page : tabPages) {
            if (page != null) {
                page.listView.setBackgroundColor(getThemedColor(Theme.key_windowBackgroundGray));
            }
        }
        if (mediaView != null) {
            mediaView.updateColors();
        }
        // ProfileActivity.updateColors (11964-11978) re-applies the media header's own pair after
        // the theme's colors changed: the header keeps the state it is in.
        applyMediaHeaderColors();
    }

    /** RecyclerView advertises only its own range, even when the adjacent list can continue. */
    private static void addScrollActions(AccessibilityNodeInfo info, RecyclerListView other) {
        if (other == null || !other.isShown()) return;
        if (other.canScrollVertically(1)) {
            info.setScrollable(true);
            info.addAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
        }
        if (other.canScrollVertically(-1)) {
            info.setScrollable(true);
            info.addAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
        }
    }

    /** The strip's current page list, which is where a pinned scroll goes (see NestedFrameLayout). */
    private RecyclerListView currentPageList() {
        if (mediaView == null) {
            return null;
        }
        int tab = mediaView.getCurrentTab();
        return tab >= 0 && tab < tabPages.length && tabPages[tab] != null
                ? tabPages[tab].listView
                : null;
    }

    private ProfileTabFeed feedFor(int tab) {
        switch (tab) {
            case TAB_REPLIES:
                if (repliesFeed == null) {
                    repliesFeed = new ProfileTabFeed(
                            container.getProfileFeedRepository(), username(), ProfileFeedRepository.FILTER_REPLIES);
                }
                return repliesFeed;
            case TAB_LIKES:
                if (likesFeed == null) {
                    likesFeed = new ProfileTabFeed(
                            container.getProfileFeedRepository(), username(), ProfileExtrasRepository.FILTER_LIKES);
                }
                return likesFeed;
            default:
                if (topicsFeed == null) {
                    topicsFeed = new ProfileTabFeed(
                            container.getProfileFeedRepository(), username(), ProfileFeedRepository.FILTER_TOPICS);
                }
                return topicsFeed;
        }
    }

    /**
     * One page: its own list, its own shimmer while the first page is in flight, and the site's
     * empty answer when there is nothing. The list keeps the strip's height as its top padding,
     * the way SharedMediaLayout pads its page lists (SharedMediaLayout.java:3100).
     */
    private class TabPageState {

        final int tab;
        final FrameLayout root;
        final RecyclerListView listView;
        final FlickerLoadingView flicker;
        final EmptyTextProgressView empty;
        final MediaRowsAdapter adapter;
        final List<Object> items = new ArrayList<>();

        int offset;
        boolean loading;
        boolean finished;
        boolean firstLoaded;
        boolean entered;
        RecyclerItemsEnterAnimator entrance;
        SessionUiState failure;
        /**
         * Bumped when the account the root follows changes. A page captures it before a read and
         * drops its own answer if it no longer matches, so a late page of the previous account's
         * stream cannot repopulate the new account's tab.
         */
        int generation;
        final java.util.Set<String> avatarRequests = new java.util.HashSet<>();

        TabPageState(int tab) {
            this.tab = tab;
            Context context = frameLayout.getContext();
            // The pager adds a page with whatever LayoutParams it finds on it (ViewPagerFixed's
            // updateViewForIndex calls a bare addView), and a page without any would measure to
            // zero - the page fills the pager, the way the pages are laid out in the pager's own
            // screens.
            root = new FrameLayout(context);
            root.setLayoutParams(LayoutHelper.createFrame(
                    LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

            listView = new RecyclerListView(context) {
                @Override
                protected void onLayout(boolean changed, int l, int t, int r, int b) {
                    super.onLayout(changed, l, t, r, b);
                    // A fast read can beat the pager attaching this page to the profile.
                    if (!entered && !items.isEmpty() && getChildCount() > 0 && isShown() && mediaView != null
                            && tabAt(mediaView.getCurrentTab()) == tab && !isPaused() && !isFinished) {
                        entered = true;
                        if (RowsAdapter.animationsEnabled()) {
                            entrance = new RecyclerItemsEnterAnimator(this, false);
                            entrance.showItemsAnimated(1);
                        }
                    }
                }

                @Override
                protected void onDetachedFromWindow() {
                    stopEntrance();
                    super.onDetachedFromWindow();
                }

                @Override
                public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(info);
                    if (this == currentPageList()) addScrollActions(info, ProfileFragment.this.listView);
                }

                // SharedMediaLayout: pin the profile first; unwind the page before the header.
                @Override
                public boolean performAccessibilityAction(int action, Bundle args) {
                    RecyclerListView outer = ProfileFragment.this.listView;
                    if (outer != null && this == currentPageList()) {
                        boolean forward = action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD && mediaView.getTop() > 0;
                        boolean backward = action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD && !canScrollVertically(-1);
                        if ((forward && outer.canScrollVertically(1) || backward && outer.canScrollVertically(-1))
                                && outer.performAccessibilityAction(action, args)) return true;
                    }
                    return super.performAccessibilityAction(action, args);
                }
            };
            listView.setLayoutManager(new LinearLayoutManager(context));
            listView.setScrollingTouchSlop(RecyclerView.TOUCH_SLOP_PAGING);
            adapter = new MediaRowsAdapter(this);
            listView.setAdapter(adapter);
            boolean activityTab = tab == TAB_TOPICS || tab == TAB_REPLIES || tab == TAB_LIKES;
            DiscourseRows.enableRowActions(listView, activityTab);
            listView.setVerticalScrollBarEnabled(false);
            listView.setClipToPadding(false);
            // The same page surface the info list carries: the pager area's own rows scroll over
            // it, and the fragment view behind has no background of its own after the flight.
            listView.setBackgroundColor(getThemedColor(Theme.key_windowBackgroundGray));
            listView.setPadding(0, AndroidUtilities.dp(ProfileSharedMediaView.PAGE_TOP_PADDING_DP), 0, listBottomPadding());
            listView.setOnItemClickListener((view, position) -> {
                if (view instanceof TextSettingsCell) {
                    retryPage();
                    return;
                }
                Object item = position >= 0 && position < items.size() ? items.get(position) : null;
                if (item instanceof TopicSummary) {
                    presentAction((TopicSummary) item);
                } else if (item instanceof io.github.baba983.nativedo.core.model.Bookmark) {
                    openBookmark((io.github.baba983.nativedo.core.model.Bookmark) item);
                }
            });
            if (activityTab) {
                // SharedMediaLayout stops the page and anchors ItemOptions to the pressed cell.
                listView.setOnItemLongClickListener((view, position) -> {
                    if (!(view instanceof DialogCell) || position < 0 || position >= items.size()
                            || listView.getChildAdapterPosition(view) != position || container == null
                            || getParentActivity() == null || !(items.get(position) instanceof TopicSummary action)) {
                        return false;
                    }
                    listView.stopScroll();
                    Integer number = action.getTargetPostNumber();
                    String url = container.getBaseUrl() + "t/" + action.getId()
                            + (number != null && number > 0 ? "/" + number : "");
                    ItemOptions.makeOptions(ProfileFragment.this, view)
                            .setScrimViewBackground(listView.getClipBackground(view))
                            .add(R.drawable.msg_link, "复制链接", () -> copyLink(url))
                            .add(R.drawable.msg_share, "分享", () -> shareLink(url))
                            .setMinWidth(190)
                            .show();
                    return true;
                });
            }
            listView.addOnScrollListener(new RecyclerView.OnScrollListener() {
                @Override
                public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                    loadMoreIfNeeded();
                }
            });

            flicker = new FlickerLoadingView(context);
            flicker.setViewType(FlickerLoadingView.DIALOG_CELL_TYPE);
            flicker.setPaddingTop(AndroidUtilities.dp(ProfileSharedMediaView.PAGE_TOP_PADDING_DP));
            flicker.setVisibility(View.GONE);

            empty = new EmptyTextProgressView(context);
            empty.setText(emptyText(tab));
            empty.showTextView();
            empty.setVisibility(View.GONE);
            // The view consumes touches in its own constructor; a page with nothing to show has
            // nothing to tap, but the swipe between pages must stay possible.
            empty.setOnTouchListener(null);
            empty.setOnClickListener(view -> retryPage());
            empty.setClickable(false);

            root.addView(listView, LayoutHelper.createFrame(
                    LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
            root.addView(flicker, LayoutHelper.createFrame(
                    LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
            root.addView(empty, LayoutHelper.createFrame(
                    LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        }

        void stopEntrance() {
            if (entrance == null) return;
            entrance.cancel();
            entrance.dispatchDraw();
            listView.setItemsEnterAnimator(null);
            entrance = null;
        }

        void loadFirstIfNeeded() {
            if (firstLoaded) {
                return;
            }
            firstLoaded = true;
            loadPage();
        }

        /**
         * The account the root follows changed: the page forgets the previous account's rows and
         * stream, and any read still in flight is discarded by its bumped [generation].
         */
        void resetForNewIdentity() {
            stopEntrance();
            generation++;
            items.clear();
            offset = 0;
            loading = false;
            finished = false;
            firstLoaded = false;
            failure = null;
            avatarRequests.clear();
            adapter.notifyDataSetChanged();
            updateLoadingState();
        }

        void loadMoreIfNeeded() {
            if (loading || finished || failure != null || items.isEmpty()) {
                return;
            }
            LinearLayoutManager manager = (LinearLayoutManager) listView.getLayoutManager();
            if (manager == null
                    || manager.findLastVisibleItemPosition()
                    < adapter.getItemCount() - 1 - LOAD_MORE_THRESHOLD) {
                return;
            }
            loadPage();
        }

        void retryPage() {
            if (failure == null || loading || isFinished) return;
            SessionUiAction action = SessionUi.action(failure);
            if (action == SessionUiAction.Retry) {
                loadPage();
            } else {
                openRecovery(action == SessionUiAction.OpenVerification);
            }
        }

        void pageFailed(Throwable error) {
            loading = false;
            failure = SessionUi.stateForLoadFailure(error);
            if (!items.isEmpty()) adapter.notifyItemInserted(items.size());
            updateLoadingState();
        }

        void loadPage() {
            if (loading || finished || container == null) {
                return;
            }
            loading = true;
            if (failure != null) {
                failure = null;
                if (!items.isEmpty()) adapter.notifyItemRemoved(items.size());
            }
            updateLoadingState();
            // The account this read is for; if it changes before the page lands, the page is dropped.
            final int epoch = generation;
            switch (tab) {
                case TAB_BOOKMARKS: {
                    final int page = offset;
                    ProfileLoader.INSTANCE.loadBookmarks(container, username(), page, loaded -> {
                        if (epoch != generation) {
                            return kotlin.Unit.INSTANCE;
                        }
                        loading = false;
                        offset = page + 1;
                        finished = loaded.size() < BOOKMARK_PAGE_SIZE;
                        items.addAll(loaded);
                        adapter.notifyDataSetChanged();
                        updateLoadingState();
                        return kotlin.Unit.INSTANCE;
                    }, error -> {
                        if (epoch != generation) {
                            return kotlin.Unit.INSTANCE;
                        }
                        pageFailed(error);
                        return kotlin.Unit.INSTANCE;
                    });
                    break;
                }
                case TAB_BADGES: {
                    ProfileLoader.INSTANCE.loadBadges(container, username(), loaded -> {
                        if (epoch != generation) {
                            return kotlin.Unit.INSTANCE;
                        }
                        loading = false;
                        finished = true;
                        items.addAll(loaded);
                        adapter.notifyDataSetChanged();
                        updateLoadingState();
                        return kotlin.Unit.INSTANCE;
                    }, error -> {
                        if (epoch != generation) {
                            return kotlin.Unit.INSTANCE;
                        }
                        pageFailed(error);
                        return kotlin.Unit.INSTANCE;
                    });
                    break;
                }
                default: {
                    final ProfileTabFeed feed = feedFor(tab);
                    feed.load(() -> {
                        if (epoch != generation) {
                            return kotlin.Unit.INSTANCE;
                        }
                        loading = false;
                        finished = !feed.hasMore();
                        items.clear();
                        items.addAll(feed.rows());
                        adapter.notifyDataSetChanged();
                        updateLoadingState();
                        return kotlin.Unit.INSTANCE;
                    });
                    break;
                }
            }
        }

        void updateLoadingState() {
            boolean hasRows = !items.isEmpty();
            empty.setClickable(failure != null && !hasRows);
            empty.setText(failure == null ? emptyText(tab) : SessionUi.text(empty.getContext(), failure).toString());
            flicker.setVisibility(loading && !hasRows ? View.VISIBLE : View.GONE);
            empty.setVisibility(!loading && !hasRows && firstLoaded ? View.VISIBLE : View.GONE);
        }
    }

    /** A page's rows: the site's topics, the reader's bookmarks and their badges. */
    private class MediaRowsAdapter extends RecyclerListView.SelectionAdapter {

        private final TabPageState state;

        MediaRowsAdapter(TabPageState state) {
            this.state = state;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Context context = parent.getContext();
            if (viewType == TYPE_STATE) {
                return new RecyclerListView.Holder(new TextSettingsCell(context, resourceProvider));
            }
            if (viewType == TYPE_DETAIL) {
                TextDetailCell cell = new TextDetailCell(context, resourceProvider, true, true);
                cell.setLayoutParams(new RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                return new RecyclerListView.Holder(cell);
            }
            // A row of the activity pages is a topic, so it is the row the topic list draws.
            DialogCell cell = new DialogCell(null, context, false, false, currentAccount, resourceProvider);
            cell.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, AndroidUtilities.dp(72)));
            return new RecyclerListView.Holder(cell);
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            Object item = position < state.items.size() ? state.items.get(position) : null;
            if (holder.itemView instanceof TextSettingsCell) {
                ((TextSettingsCell) holder.itemView).setText(
                        SessionUi.text(holder.itemView.getContext(), state.failure).toString().replace('\n', '，'), false);
                return;
            }
            if (holder.itemView instanceof TextDetailCell) {
                if (item instanceof io.github.baba983.nativedo.core.model.UserBadge) {
                    io.github.baba983.nativedo.core.model.UserBadge badge =
                            (io.github.baba983.nativedo.core.model.UserBadge) item;
                    boolean divider = position + 1 < state.items.size()
                            && state.items.get(position + 1) instanceof io.github.baba983.nativedo.core.model.UserBadge;
                    ((TextDetailCell) holder.itemView).setTextAndValue(
                            badge.getName(), date(badge.getGrantedAt()), divider);
                }
                return;
            }
            DialogCell cell = (DialogCell) holder.itemView;
            if (item instanceof io.github.baba983.nativedo.core.model.Bookmark) {
                bindBookmark(cell, (io.github.baba983.nativedo.core.model.Bookmark) item);
            } else if (item instanceof TopicSummary) {
                TopicSummary action = (TopicSummary) item;
                DiscourseRows.bindDialog(cell, DiscourseRows.topicRow(
                        action, TopicReadMarks.INSTANCE.isReadInFull(action.getId())));
                ImageLocation avatar = avatarUser == null
                        ? null
                        : DiscourseAvatars.INSTANCE.imageLocation(avatarUser);
                if (avatar != null) {
                    cell.avatarImage.setImage(
                            avatar, "50_50", cell.avatarImage.getDrawable(), null, avatarUser, 0);
                }
            }
        }

        /** A bookmark draws the post's author, fetched the way BookmarksFragment fetches it. */
        private void bindBookmark(DialogCell cell, io.github.baba983.nativedo.core.model.Bookmark bookmark) {
            DiscourseRows.bindDialog(cell, DiscourseRows.bookmarkRow(bookmark));
            if (bookmark.getAuthorUsername().isEmpty() || container == null) {
                return;
            }
            TLRPC.User author = DiscourseAvatars.INSTANCE.user(
                    bookmark.getAuthorUsername(),
                    bookmark.getAuthorDisplayName(),
                    bookmark.getAuthorAvatarTemplate(),
                    container.getBaseUrl());
            ImageLocation avatar = DiscourseAvatars.INSTANCE.imageLocation(author);
            if (avatar != null) {
                cell.avatarImage.setImage(avatar, "50_50", cell.avatarImage.getDrawable(), null, author, 0);
            }
            String url = DiscourseAvatars.INSTANCE.url(
                    bookmark.getAuthorAvatarTemplate(), container.getBaseUrl(), DiscourseAvatars.DEFAULT_SIZE);
            if (url != null && !DiscourseAvatars.INSTANCE.isCached(author)
                    && state.avatarRequests.add(bookmark.getAuthorUsername())) {
                final int epoch = state.generation;
                DiscourseLoader.INSTANCE.cacheAvatar(container, url, author, () -> {
                    // A picture that lands after the account changed belongs to the old tab.
                    if (epoch == state.generation && state.listView.getAdapter() != null) {
                        state.adapter.notifyDataSetChanged();
                    }
                    return kotlin.Unit.INSTANCE;
                });
            }
        }

        @Override
        public int getItemViewType(int position) {
            if (position == state.items.size()) return TYPE_STATE;
            return state.items.get(position) instanceof io.github.baba983.nativedo.core.model.UserBadge
                    ? TYPE_DETAIL
                    : TYPE_ACTION;
        }

        @Override
        public int getItemCount() {
            return state.items.size() + (!state.items.isEmpty() && state.failure != null ? 1 : 0);
        }

        @Override
        public boolean isEnabled(RecyclerView.ViewHolder holder) {
            return !(holder.itemView instanceof TextDetailCell);
        }
    }

    /** A bookmark opens the topic it is in, at the floor the post is on. */
    private void openBookmark(io.github.baba983.nativedo.core.model.Bookmark bookmark) {
        if (bookmark.getPostNumber() <= 0) {
            presentFragment(TopicFragment.forTopic(bookmark.getTopicId(), bookmark.getTitle()));
            return;
        }
        presentFragment(TopicFragment.forFloor(
                bookmark.getTopicId(), bookmark.getTitle(), bookmark.getPostNumber()));
    }

    /** Upstream also holds profile updates between setAnimationInProgress/onAnimationFinish. */
    private void runAfterFlight(Runnable action) {
        if (openAnimationInProgress || transitionAnimationInProgress) {
            deferredUntilFlightEnd.add(action);
        } else {
            action.run();
        }
    }

    /** The flight landed: hand every deferred answer to the views, in the order it arrived. */
    private void drainDeferredUntilFlightEnd() {
        while (!deferredUntilFlightEnd.isEmpty()) {
            deferredUntilFlightEnd.poll().run();
        }
    }

    /** RecyclerView forbids adapter notifications during its layout pass. */
    private void notifyRowsChanged() {
        if (listView != null && listView.isInLayout()) {
            listView.post(this::flushRowsChanged);
            return;
        }
        flushRowsChanged();
    }

    /** Rebind after a layout pass; row rebuilds preserve their semantic anchor in buildRows. */
    private void flushRowsChanged() {
        // A flush posted before clearViews lands on a page without its views.
        if (actionBar == null || listView == null || listView.getAdapter() == null) {
            return;
        }
        settleHeaderInList();
        listView.getAdapter().notifyDataSetChanged();
    }

    /**
     * The list carries the header's height as its own top padding, and the first row is seeded
     * under the header the way upstream seeds it (ProfileActivity.java:3230-3245): the padding is
     * the pull-down's room, so what puts the rows at the header's rest position is the scroll
     * offset, not the padding. Seeded once the list has a width and rows to place.
     */
    private void settleHeaderInList() {
        if (listView == null || listView.getMeasuredWidth() <= 0) {
            return;
        }
        if (isPulledDown && (seededWidth != listView.getMeasuredWidth()
                || listView.getMeasuredWidth() > listView.getMeasuredHeight())) {
            resetAvatarExpansion();
        }
        if (isPulledDown) return;
        final int paddingTop = listView.getMeasuredWidth() + getActionsExtraHeight();
        if (listView.getPaddingTop() != paddingTop) {
            listView.setPadding(0, paddingTop, 0, listBottomPadding());
        }
        // The tab area is one row as tall as the list's own viewport: that is what lets it pin
        // itself to the list's top and scroll its pages inside. Upstream keeps the same relation
        // (ProfileActivity.java:8006-8008 hands sharedMediaLayout the list's visible height).
        if (mediaView != null) {
            int mediaHeight = Math.max(0, listView.getMeasuredHeight() - listBottomPadding());
            ViewGroup.LayoutParams params = mediaView.getLayoutParams();
            if (params != null && params.height != mediaHeight) {
                params.height = mediaHeight;
                mediaView.setLayoutParams(params);
            }
        }
        // The shimmer starts at the header's rest height, where the first real row lands, the way
        // DialogsActivity keeps its progress view under its own top panel (2093-2095).
        if (progressView != null) {
            ViewGroup.LayoutParams params = progressView.getLayoutParams();
            if (params instanceof FrameLayout.LayoutParams) {
                int top = (actionBar.getOccupyStatusBar() ? AndroidUtilities.statusBarHeight : 0)
                        + ActionBar.getCurrentActionBarHeight() + getHeaderExtraHeight();
                if (((FrameLayout.LayoutParams) params).topMargin != top) {
                    ((FrameLayout.LayoutParams) params).topMargin = top;
                    progressView.setLayoutParams(params);
                }
            }
        }
        if ((!headerSeeded || seededWidth != listView.getMeasuredWidth())
                && listView.getAdapter() != null && listView.getAdapter().getItemCount() > 0) {
            headerSeeded = true;
            seededWidth = listView.getMeasuredWidth();
            layoutManager.scrollToPositionWithOffset(0, getHeaderExtraHeight() - paddingTop);
        }
    }

    /** The site writes ISO timestamps; a reader reads them as a date. */
    private static String date(String timestamp) {
        if (timestamp == null || timestamp.isEmpty()) {
            return "";
        }
        try {
            return DateTimeFormatter.ofPattern("yyyy-MM-dd")
                    .withZone(ZoneId.systemDefault())
                    .format(Instant.parse(timestamp));
        } catch (Exception e) {
            return timestamp;
        }
    }

    /** The site counts seconds read; a reader reads them as hours once there are any. */
    private static String readTime(int seconds) {
        if (seconds < 60) {
            return seconds + " 秒";
        }
        if (seconds < 3600) {
            return (seconds / 60) + " 分钟";
        }
        return (seconds / 3600) + " 小时";
    }

    private class ProfileAdapter extends RecyclerListView.SelectionAdapter {

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Context context = parent.getContext();
            switch (viewType) {
                case TYPE_SECTION: {
                    HeaderCell cell = new HeaderCell(context, 18, resourceProvider);
                    cell.setLayoutParams(new RecyclerView.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                    return new RecyclerListView.Holder(cell);
                }
                case TYPE_STATE: {
                    TextInfoPrivacyCell cell = new TextInfoPrivacyCell(context, resourceProvider);
                    cell.setLayoutParams(new RecyclerView.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                    return new RecyclerListView.Holder(cell);
                }
                case TYPE_SHADOW:
                    return new RecyclerListView.Holder(new ShadowSectionCell(context, resourceProvider));
                case TYPE_MEDIA: {
                    // The tab area is a row of the info list the way SharedMediaLayout is a row of
                    // ProfileActivity's own list (ProfileActivity.java:10824, 14360): its height is
                    // set to the list's visible height in settleHeaderInList, so it can pin itself
                    // to the list's top and its pages then scroll inside it.
                    if (mediaView.getLayoutParams() == null) {
                        mediaView.setLayoutParams(new RecyclerView.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                    }
                    mediaView.setTag(RecyclerListView.TAG_NOT_SECTION);
                    return new RecyclerListView.Holder(mediaView);
                }
                default: {
                    TextDetailCell cell = new TextDetailCell(context, 18, resourceProvider, true, true);
                    // SpoilersTextView handles span hits before delegating ordinary presses to View.
                    if (viewType == TYPE_BIO) {
                        cell.textView.setOnLongClickListener(view -> {
                            String text = cell.textView.getText().toString();
                            if (!cell.isShown() || text.isEmpty() || getParentActivity() == null) return false;
                            ItemOptions.makeOptions(ProfileFragment.this, cell)
                                    .setScrimViewBackground(listView.getClipBackground(cell))
                                    .setLongPressSelectionEnabled(false)
                                    .add(org.telegram.messenger.R.drawable.msg_copy, "复制", () -> {
                                        if (AndroidUtilities.addToClipboard(text)) {
                                            org.telegram.ui.Components.BulletinFactory.of(ProfileFragment.this)
                                                    .createCopyBulletin("已复制").show();
                                        }
                                    }).show();
                            return true;
                        });
                    }
                    // Its SpoilersTextView handles span hit testing. Upstream's default long press
                    // opens the link; copy instead, ignoring a delayed press after a rebind.
                    cell.textView.setOnLinkLongPressListener(span -> {
                        CharSequence current = cell.textView.getText();
                        if (cell.isAttachedToWindow() && span instanceof URLSpan && current instanceof Spanned
                                && ((Spanned) current).getSpanStart(span) >= 0) {
                            copyLink(((URLSpan) span).getURL());
                        }
                    });
                    // The same one line `ProfileActivity` sets on every cell of its info block: a
                    // reader who hears the row hears the answer first.
                    cell.setContentDescriptionValueFirst(true);
                    cell.setLayoutParams(new RecyclerView.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                    return new RecyclerListView.Holder(cell);
                }
            }
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            Row row = rowAt(position);
            if (holder.itemView instanceof HeaderCell) {
                ((HeaderCell) holder.itemView).setText(row.label);
            } else if (holder.itemView instanceof TextInfoPrivacyCell) {
                ((TextInfoPrivacyCell) holder.itemView).setText(row.value);
            } else if (holder.itemView instanceof TextDetailCell) {
                // Upstream's own convention, as `ProfileActivity`'s info block uses it: the cell's
                // first argument is the answer and lands in its 16 dp line, the second is the field's
                // name and lands in its 13 dp line (the phone number above the word "Mobile").
                TextDetailCell cell = (TextDetailCell) holder.itemView;
                cell.setTextAndValue(row.value, row.label, false);
            }
        }

        private Row rowAt(int position) {
            return rows.get(position);
        }

        @Override
        public int getItemViewType(int position) {
            return rowAt(position).type;
        }

        @Override
        public int getItemCount() {
            return rows.size();
        }

        @Override
        public boolean isEnabled(RecyclerView.ViewHolder holder) {
            // The info rows are text to read; the tappable things are the action row's buttons and
            // the pages' own rows, each with their own click handling. The session state's own row
            // is the exception: its tap is the whole action.
            return stateUi != null && SessionUi.hasAction(stateUi);
        }
    }

    /**
     * The action row's own height, upstream's `dp(74)` (ProfileActivity.java:6033-6039): it is the
     * room the list leaves between the header and the first info row, and what the pull-down
     * expansion's thresholds are measured against.
     */
    private int getActionsExtraHeight() {
        return AndroidUtilities.dp(74);
    }

    private int getHeaderOnlyExtraHeight() {
        if (getActionsExtraHeight() == 0) {
            return dp(168f);
        }
        return dp(152f);
    }

    private int getHeaderExtraHeight() {
        return getHeaderOnlyExtraHeight() + getActionsExtraHeight();
    }

    /** The header's row plus the 44dp the blur reaches below it (ProfileActivity.java:8147). */
    private int getHeaderBlurHeight() {
        final int statusBar = actionBar != null && actionBar.getOccupyStatusBar() ? AndroidUtilities.statusBarHeight : 0;
        return statusBar + ActionBar.getCurrentActionBarHeight() + dp(44);
    }

    /**
     * The expanded picture's height: the list's first row sits at its bottom. Upstream uses
     * {@code h + newTop}; this list's section decoration adds a few pixels to the row's own top,
     * so anchor to the laid-out row instead of leaving that decoration as a grey band under the
     * picture. Before the list has a row, use the same header-relative formula.
     */
    private int getExpandedPhotoHeight(int width) {
        int height = Math.max(width, (int) extraHeight
                + (actionBar.getOccupyStatusBar() ? AndroidUtilities.statusBarHeight : 0)
                + ActionBar.getCurrentActionBarHeight());
        if (listView != null) {
            for (int i = 0; i < listView.getChildCount(); i++) {
                final View child = listView.getChildAt(i);
                if (listView.getChildAdapterPosition(child) == 0) {
                    return Math.max(width, listView.getTop() + child.getTop());
                }
            }
        }
        return height;
    }

    /** The avatar's own round radius: a linux.do reader is not a topic, so it is the round one. */
    private int getSmallAvatarRoundRadius() {
        return dp(50);
    }

    /** calculateHeaderExtraDiff (ProfileActivity.java:6571) */
    private float calculateHeaderExtraDiff() {
        return Utilities.clamp01((extraHeight - getActionsExtraHeight()) / (getHeaderOnlyExtraHeight()));
    }

    /**
     * updateHeaderBar (ProfileActivity.java:8030): the old action bar only keeps the geometry of the
     * header; a media selection hides the profile's titles where they are under it, in the collapsed
     * header, while the expanded header keeps them and the action row's buttons stay throughout.
     */
    private void updateHeaderBar() {
        if (simpleActionBar == null) {
            return;
        }
        if (actionBar != null && actionBar.getVisibility() != View.INVISIBLE) {
            actionBar.setVisibility(View.INVISIBLE);
        }
        final float alpha = 1f - simpleActionBar.getActionModeFactor() * (1f - calculateHeaderExtraDiff());
        if (avatarContainer2 != null && headerTitlesAlpha != alpha) {
            headerTitlesAlpha = alpha;
            avatarContainer2.invalidate();
        }
    }

    /** The header keeps its colour while the action buttons are on it; it fades out as they go under the header row. */
    private float getHeaderFadeProgress() {
        final int actions = getActionsExtraHeight();
        if (actions > 0) {
            return MathUtils.clamp(1f - extraHeight / actions, 0f, 1f);
        }
        return MathUtils.clamp((pullUpProgress - 0.6f) / 0.4f, 0f, 1f);
    }

    /**
     * updateHeaderBlur (ProfileActivity.java:6093): once the avatar has hidden into the cutout the
     * header is the glass of the simple screens. The name and status take its colours, and the
     * progressive blur over the rows follows them.
     */
    private void updateHeaderBlur() {
        final float factor = openAnimationInProgress ? 0 : getHeaderFadeProgress();
        if (headerBlurFactor != factor) {
            final boolean lightChanged = (headerBlurFactor > 0.5f) != (factor > 0.5f);
            headerBlurFactor = factor;
            applyMediaHeaderColors();
            if (lightChanged) {
                NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.needCheckSystemBarColors, true);
            }
            if (topView != null) {
                topView.invalidate();
            }
            if (fragmentView != null) {
                fragmentView.invalidate();
            }
        }
        updateHeaderBlurViews();
    }

    /**
     * updateHeaderBlurViews (ProfileActivity.java:8127-8135): the blur is there once the header
     * has begun to turn into glass and the first row reaches its bottom; both progress independently.
     */
    private void updateHeaderBlurViews() {
        if (headerBlurView == null) {
            return;
        }
        final boolean media = mediaView != null && mediaView.getParent() == listView && mediaView.isAttachedToWindow();
        final float alpha = Math.max(Math.min(headerBlurFactor, headerRowsProgress), mediaHeaderAnimationProgress);
        final int height = getHeaderBlurHeight();
        if (headerBlurView.getLayoutParams().height != height) {
            headerBlurView.getLayoutParams().height = height;
            headerBlurView.requestLayout();
        }
        headerBlurView.setAlpha(media ? 0f : alpha);
        headerBlurView.setVisibility(!media && alpha > 0 ? View.VISIBLE : View.GONE);
        if (headerFadeView != null) {
            if (headerFadeView.getLayoutParams().height != height) {
                headerFadeView.getLayoutParams().height = height;
                headerFadeView.requestLayout();
            }
            headerFadeView.setAlpha(media ? alpha : 0f);
            if (media) {
                headerFadeView.setTranslationY(-(listView.getY() + mediaView.getY()));
            }
        }
    }

    /** ProfileActivity.settleHeader, measured from the section's decorated edge. */
    private void settleHeader(float velocityY) {
        if (openAnimationInProgress || justFullyExpanded || !headerSeeded) return;
        View first = layoutManager.findViewByPosition(0);
        if (first == null) return;
        int top = layoutManager.getDecoratedTop(first);
        if (top <= 0) return;
        int target = getHeaderExtraHeight();
        if (isPulledDown) {
            target = listView.getMeasuredWidth() + getActionsExtraHeight() - ActionBar.getCurrentActionBarHeight()
                    - (actionBar.getOccupyStatusBar() ? AndroidUtilities.statusBarHeight : 0);
        } else if (top < getActionsExtraHeight() * .6f) {
            target = 0;
        } else if (top < target * .6f || velocityY < -1000f) {
            target = getActionsExtraHeight();
        }
        if (top != target) listView.smoothScrollBy(0, top - target, CubicBezierInterpolator.EASE_OUT_QUINT);
    }

    private void resetAvatarExpansion() {
        allowPullingDown = false;
        if (expandAnimator == null || !isPulledDown && !expandAnimator.isRunning()) return;
        headerSeeded = false;
        listView.stopScroll();
        expandAnimator.cancel();
        isPulledDown = false;
        expandAnimatorValues[0] = 0f;
        expandAnimatorValues[1] = 1f;
        setAvatarExpandProgress(0f);
        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.needCheckSystemBarColors, true);
    }

    /** checkListViewScroll (ProfileActivity.java:8326) */
    private void checkListViewScroll() {
        if (openAnimationInProgress) {
            return;
        }
        if (listView.getVisibility() != View.VISIBLE) {
            return;
        }
        if (listView.getChildCount() <= 0) {
            return;
        }

        int newOffset = 0;
        View child = null;
        for (int i = 0; i < listView.getChildCount(); i++) {
            if (listView.getChildAdapterPosition(listView.getChildAt(i)) == 0) {
                child = listView.getChildAt(i);
                break;
            }
        }
        RecyclerListView.Holder holder = child == null ? null : (RecyclerListView.Holder) listView.findContainingViewHolder(child);
        // Section decoration is spacing, not a pull on the avatar header.
        int top = child == null ? 0 : layoutManager.getDecoratedTop(child);
        int adapterPosition = holder != null ? holder.getAdapterPosition() : RecyclerView.NO_POSITION;
        if (top >= 0 && adapterPosition == 0) {
            newOffset = top;
        }
        final float rowsProgress = child == null ? 1f : MathUtils.clamp(-top / (float) dp(12), 0f, 1f);
        if (headerRowsProgress != rowsProgress) {
            headerRowsProgress = rowsProgress;
            updateHeaderBlurViews();
        }

        // ProfileActivity.java:8356-8368: the tab area is pinned once its row reaches the list's
        // top; that is where the action bar turns into the shared-media header, and where it turns
        // back when the reader scrolls down again.
        boolean mediaHeaderVisible;
        boolean searchVisible = actionBar.isSearchFieldVisible();
        if (mediaRow != -1 && !searchVisible) {
            RecyclerView.ViewHolder mediaHolder = listView.findViewHolderForAdapterPosition(mediaRow);
            mediaHeaderVisible = mediaHolder != null && mediaHolder.itemView.getTop() <= 0;
        } else {
            mediaHeaderVisible = searchVisible;
        }
        setMediaHeaderVisible(mediaHeaderVisible);

        if (extraHeight != newOffset) {
            extraHeight = newOffset;
            topView.invalidate();
            // checkListViewScroll (ProfileActivity.java:8369-8373): a profile the reader has
            // scrolled past its header no longer plays the avatar flight on the way out - the
            // avatar's rest is no longer where the flight began.
            if (playProfileAnimation != 0) {
                allowProfileAnimation = extraHeight > getActionsExtraHeight();
            }
            needLayout(true);
        }
    }

    /**
     * setMediaHeaderVisible (ProfileActivity.java:8194-8323): the action bar's shared-media state,
     * entered when the tab area pins under it and left when the reader scrolls back down. Upstream
     * swaps its call/video/edit/other items for the media search and options items; this screen has
     * no such items, so what is ported is the rest of the state: the title and item colours
     * interpolate (the ACTIONBAR_HEADER_PROGRESS property above), the subtitle switches to the
     * tab name, the strip opens (its padding and shadow), and the header's shadow recedes and
     * returns. Upstream's clocks: 150 ms with CubicBezierInterpolator.DEFAULT for the state, 100 ms
     * for the shadow's return.
     */
    private void setMediaHeaderVisible(boolean visible) {
        if (mediaHeaderVisible == visible || mediaView == null || onlineTextView == null) {
            return;
        }
        mediaHeaderVisible = visible;
        if (headerAnimatorSet != null) {
            headerAnimatorSet.cancel();
        }
        if (headerShadowAnimatorSet != null) {
            headerShadowAnimatorSet.cancel();
        }
        updateHeaderSubtitle(true);

        ArrayList<Animator> animators = new ArrayList<>();
        animators.add(ObjectAnimator.ofFloat(this, ACTIONBAR_HEADER_PROGRESS, visible ? 1.0f : 0.0f));
        mediaView.getTabStrip().setOpen(visible);
        if (visible) {
            animators.add(ObjectAnimator.ofFloat(this, HEADER_SHADOW, 0.0f));
        }

        headerAnimatorSet = new AnimatorSet();
        headerAnimatorSet.playTogether(animators);
        headerAnimatorSet.setInterpolator(CubicBezierInterpolator.DEFAULT);
        headerAnimatorSet.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (headerAnimatorSet != null && !mediaHeaderVisible) {
                    // ProfileActivity.java:8227-8242: the shadow comes back on its own, over 100 ms.
                    headerShadowAnimatorSet = new AnimatorSet();
                    headerShadowAnimatorSet.playTogether(
                            ObjectAnimator.ofFloat(ProfileFragment.this, HEADER_SHADOW, 1.0f));
                    headerShadowAnimatorSet.setDuration(100);
                    headerShadowAnimatorSet.addListener(new AnimatorListenerAdapter() {
                        @Override
                        public void onAnimationEnd(Animator animation) {
                            headerShadowAnimatorSet = null;
                        }
                    });
                    headerShadowAnimatorSet.start();
                }
                headerAnimatorSet = null;
            }

            @Override
            public void onAnimationCancel(Animator animation) {
                headerAnimatorSet = null;
            }
        });
        headerAnimatorSet.setDuration(150);
        headerAnimatorSet.start();
        // ProfileActivity.java:8257: entering or leaving the media header changes what is behind the
        // status line, so the shell recomputes the icon contrast.
        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.needCheckSystemBarColors, true);
    }

    /**
     * The ACTIONBAR_HEADER_PROGRESS body (ProfileActivity.java:7873-7958) and what upstream's
     * updateColors re-applies after a theme switch (11964-11978): the title and the bar's items
     * blend from the profile's own pair to the player/action-mode pair. The verified/premium
     * pieces of upstream's body have no linux.do counterpart.
     */
    private void applyMediaHeaderColors() {
        if (nameTextView == null || actionBar == null) {
            return;
        }
        // ProfileActivity.java:7882-7900: while the media header owns the bar it sets the title
        // from its own pair after updateHeaderBlur has run, so the simple-glass colour does not
        // tint it; the blur belongs to the profile's own collapsed header.
        final float titleBlur = mediaHeaderAnimationProgress > 0 ? 0f : headerBlurFactor;
        int c = AndroidUtilities.getOffsetColor(
                getThemedColor(Theme.key_profile_title),
                getThemedColor(Theme.key_player_actionBarTitle),
                mediaHeaderAnimationProgress, 1.0f);
        // ProfileActivity.java:5503: over the glass of the hidden avatar the name takes the simple
        // screens' title colour, and the status their grey, as the header becomes one.
        c = ColorUtils.blendARGB(c, getThemedColor(Theme.key_windowBackgroundWhiteBlackText), titleBlur);
        nameTextView.setTextColor(ColorUtils.blendARGB(c, Color.WHITE, currentExpandAnimatorValue));

        int subtitle = AndroidUtilities.getOffsetColor(
                getThemedColor(Theme.key_actionBarDefaultSubtitle),
                getThemedColor(Theme.key_player_actionBarSubtitle),
                mediaHeaderAnimationProgress, 1.0f);
        subtitle = ColorUtils.blendARGB(subtitle, getThemedColor(Theme.key_windowBackgroundWhiteGrayText), titleBlur);
        if (onlineTextView != null) {
            onlineTextView.setTextColor(ColorUtils.blendARGB(subtitle, 0xB3FFFFFF, currentExpandAnimatorValue));
        }

        int icons = AndroidUtilities.getOffsetColor(
                getThemedColor(Theme.key_actionBarDefaultIcon),
                getThemedColor(Theme.key_actionBarActionModeDefaultIcon),
                mediaHeaderAnimationProgress, 1.0f);
        actionBar.setItemsColor(icons, false);
        actionBar.setItemsBackgroundColor(AndroidUtilities.getOffsetColor(
                getThemedColor(Theme.key_avatar_actionBarSelectorBlue),
                getThemedColor(Theme.key_actionBarActionModeDefaultSelector),
                mediaHeaderAnimationProgress, 1.0f), false);
        if (simpleActionBar != null) {
            simpleActionBar.setItemsColor(ColorUtils.blendARGB(
                    ColorUtils.blendARGB(icons, getThemedColor(Theme.key_windowBackgroundWhiteBlackText), titleBlur),
                    Color.WHITE, currentExpandAnimatorValue), false);
        }
        if (buttonsGlass != null) {
            buttonsGlass.setSimpleProgress(Math.max(headerBlurFactor, mediaHeaderAnimationProgress));
        }
        if (topView != null) {
            topView.invalidate();
        }
        // ProfileActivity.java:7882: the media header's progress updates the titles' alpha too.
        updateHeaderBar();
    }

    /**
     * ProfileActivity.isLightStatusBar (15779-15793), for the two states this screen has. The
     * expanded photo draws under the status line, so its icons go light there; while the tab area is
     * pinned the bar behind them is the window background (the media header), not the profile's own
     * action-bar colour; otherwise the profile's own colour decides, with the action-mode colour
     * while a selection is up. The peer-colour branch upstream has between those two has no
     * counterpart here. The shell recomputes from this answer when the state changes (see
     * {@code startAvatarExpand}, {@code startAvatarCollapse}, {@code setMediaHeaderVisible}).
     */
    @Override
    public boolean isLightStatusBar() {
        if (isPulledDown) {
            return false;
        }
        int color;
        if (actionBar != null && actionBar.isActionModeShowed()) {
            color = getThemedColor(Theme.key_actionBarActionModeDefault);
        } else if (mediaHeaderVisible || headerBlurFactor > 0.5f) {
            color = getThemedColor(Theme.key_windowBackgroundWhite);
        } else {
            color = getThemedColor(Theme.key_actionBarDefault);
        }
        return ColorUtils.calculateLuminance(color) > 0.7f;
    }

    /**
     * Like ProfileActivity.updateOnlineText, animate both texts in the same centered subtitle.
     * Forum activity tabs show their names in place of Telegram's media counts.
     */
    private void updateHeaderSubtitle(boolean animated) {
        if (onlineTextView == null) {
            return;
        }
        final int tab = mediaHeaderVisible && mediaView != null ? mediaView.getCurrentTab() : -1;
        if (onlineTextView.setTextAnimated(tab >= 0 ? tabTitle(tabAt(tab)) : "@" + username(),
                animated && !openAnimationInProgress) && fragmentView != null) {
            needLayout(false);
        }
    }

    /** needLayout (ProfileActivity.java:8693); the open-animation branch and the write button are left out. */
    private void needLayout(boolean animated) {
        final int newTop = (actionBar.getOccupyStatusBar() ? AndroidUtilities.statusBarHeight : 0) + ActionBar.getCurrentActionBarHeight();
        final float diff = calculateHeaderExtraDiff();
        boolean textMeasured = false;
        // needLayout (ProfileActivity.java:8699): the header titles' alpha follows the scroll as
        // well as the media selection, not only the selection's own animation.
        updateHeaderBar();

        FrameLayout.LayoutParams layoutParams;
        if (listView != null && !openAnimationInProgress) {
            layoutParams = (FrameLayout.LayoutParams) listView.getLayoutParams();
            if (layoutParams.topMargin != newTop) {
                layoutParams.topMargin = newTop;
                listView.setLayoutParams(layoutParams);
            }
        }

        if (avatarContainer != null) {
            listView.setTopGlowOffset((int) extraHeight);
            listView.setOverScrollMode(extraHeight > getHeaderExtraHeight() && extraHeight < listView.getMeasuredWidth() + getActionsExtraHeight() - newTop ? View.OVER_SCROLL_NEVER : View.OVER_SCROLL_ALWAYS);
        }

        // needLayout (ProfileActivity.java:8717-8720): while the profile is on its way out, the
        // header follows the recorded backward path instead of the scroll-driven one.
        if (avatarContainer != null && !isFragmentOpened && openAnimationInProgress) {
            backwardAnimationLayout();
            return;
        }
        final int headerExtraHeight = getHeaderExtraHeight();

        if (avatarContainer != null) {
            float endNameY =
                (actionBar.getOccupyStatusBar() ? AndroidUtilities.statusBarHeight : 0)
                + ActionBar.getCurrentActionBarHeight() / 2f * (1f + diff)
                - dp(21)
                + actionBar.getTranslationY();

            float endY = avatarGooey != null ? avatarGooey.getHiddenAvatarCenterY(-dp(29)) : -dp(29);
            float startY =
                (actionBar.getOccupyStatusBar() ? AndroidUtilities.statusBarHeight : 0)
                    + ActionBar.getCurrentActionBarHeight()
                    - dp(21)
                    + actionBar.getTranslationY();
            avatarY = lerp(endY, startY, diff);

            float h = extraHeight;
            if (h > headerExtraHeight || isPulledDown) {
                // Upstream's pull-down expansion (ProfileActivity.java:8427-8537): the fraction of
                // the stretch that is open is the expansion's progress, and the avatar's own scale
                // grows to 138% of its 100 dp frame as the finger carries it the first third.
                expandProgress = Math.max(0f, Math.min(1f, (h - headerExtraHeight) / (listView.getMeasuredWidth() - newTop - getHeaderOnlyExtraHeight())));
                avatarScale = lerp(96 / 42f, 138 / 42f, Math.min(1f, expandProgress * 3f)) / 100f * 42f;
                pullUpProgress = 0.0f;

                final float durationFactor = Math.min(dpf2(2000f), Math.max(dpf2(1100f), Math.abs(listViewVelocityY))) / dpf2(1100f);

                // Only a finger's own drag commits the pull-down. A scroll that lands the first
                // row far below the header (a jump to a detail row, a restored scroll position)
                // can make the same fraction without being a pull; upstream reaches this branch
                // from its touch-driven overscroll, and this port keeps that deliberate gesture.
                final boolean pullingByTouch = listView.getScrollState() == RecyclerView.SCROLL_STATE_DRAGGING;
                if (allowPullingDown && (isPulledDown || pullingByTouch) && expandProgress >= 0.33f) {
                    if (!isPulledDown) {
                        startAvatarExpand(durationFactor);
                    }
                    if (!expandAnimator.isRunning()) {
                        nameTextView.setTranslationX(dpf2(18f) - nameTextView.getLeft());
                        nameTextView.setTranslationY(newTop + h - getActionsExtraHeight() - dpf2(30f) - nameTextView.getBottom());
                        onlineTextView.setTranslationX(dpf2(16f) - onlineTextView.getLeft());
                        onlineTextView.setTranslationY(newTop + h - getActionsExtraHeight() - dpf2(10f) - onlineTextView.getBottom());
                    }
                } else {
                    // The expand's own smooth scroll has not reached the square yet on the frame
                    // that follows startAvatarExpand; let it run instead of closing the header
                    // before it can move.
                    if (isPulledDown && !justFullyExpanded
                            && (expandAnimator == null || !expandAnimator.isRunning())) {
                        startAvatarCollapse(durationFactor);
                    }
                    avatarContainer.setScaleX(avatarScale);
                    avatarContainer.setScaleY(avatarScale);
                    fixAvatarImageInCenter();
                    if (expandAnimator == null || !expandAnimator.isRunning()) {
                        refreshNameAndOnlineY();
                        nameTextView.setTranslationY(nameY);
                        onlineTextView.setTranslationX(onlineX);
                        onlineTextView.setTranslationY(onlineY);
                    }
                }
            } else {
                float intoSize = avatarGooey != null ? avatarGooey.getHiddenAvatarSizeDp() : 24f;
                avatarScale = lerp(intoSize, 96, diff) / 100f;
                pullUpProgress = 1.0f - diff;

                final float nameScale = 1.0f + 0.12f * diff;
                if (!(openAnimationInProgress && avatarFlight)) {
                    avatarContainer.setScaleX(avatarScale);
                    avatarContainer.setScaleY(avatarScale);
                    fixAvatarImageInCenter();
                    avatarContainer.setTranslationY((float) Math.ceil(avatarY));
                }
                // needLayout (ProfileActivity.java:8752-8755): the title's ride down from the
                // action bar follows the avatar's own growth while the flight is running.
                final float avatarBottom = (float) Math.floor(endNameY) + (avatarContainer.getHeight() * avatarContainer.getScaleY() + dpf2(8)) * (openAnimationInProgress ? avatarAnimationProgress : diff);
                nameY = avatarBottom + dp(1.3f) + dp(7) * diff;
                onlineY = avatarBottom + dp(24) + (float) Math.floor(11 * AndroidUtilities.density) * diff;
                // needLayout (ProfileActivity.java:8756): while the flight is running the title
                // starts where the capsule's own title was (its left edge is the avatar's + 48dp).
                final float minimizedX = openAnimationInProgress && avatarFlight
                        ? prevAvatarTranslation - dp(109) + dp(48)
                        : -dpf2(42 + 4);

                int viewportWidth = listView.getMeasuredWidth();
                // Upstream runs this over two copies of the text; the one that collapses with the
                // header is the second one, which is the only one this screen builds.
                nameTextView.setScaleX(nameScale);
                nameTextView.setScaleY(nameScale);
                textMeasured = true;
                needLayoutText(diff, 0, false);

                FrameLayout.LayoutParams params1 = (FrameLayout.LayoutParams) nameTextView.getLayoutParams();
                float nameX = viewportWidth / 2f - (params1.leftMargin + Math.min(nameTextView.getExactWidth(), params1.width) * nameScale * 0.5f);
                FrameLayout.LayoutParams params2 = (FrameLayout.LayoutParams) onlineTextView.getLayoutParams();
                final float onlineMaxWidth = params2.width;
                final float onlinePadding = onlineTextView.getExactWidth() <= onlineMaxWidth - onlineTextView.getPaddingLeft() - onlineTextView.getPaddingRight()
                        ? onlineTextView.getPaddingLeft() : 0;
                float onlineX = viewportWidth / 2f - (params2.leftMargin + onlinePadding + Math.min(onlineTextView.getExactWidth(), onlineMaxWidth) * 0.5f);

                this.nameX = nameX;
                this.onlineX = onlineX;
                // ProfileActivity.java:9072-9079: the titles stay horizontally centred at every
                // collapse; only the opening flight starts from the previous header's own place.
                if (openAnimationInProgress) {
                    nameX = AndroidUtilities.lerp(minimizedX, nameX, diff);
                    onlineX = AndroidUtilities.lerp(minimizedX, onlineX, diff);
                }

                if (expandAnimator == null || !expandAnimator.isRunning()) {
                    nameTextView.setTranslationX(nameX);
                    nameTextView.setTranslationY(nameY);
                    onlineTextView.setTranslationX(onlineX);
                    onlineTextView.setTranslationY(onlineY);
                }
                updateTextLayoutBasedOnTranslation();
            }
            if (openAnimationInProgress && avatarFlight) {
                openAnimationAvatarLayout(newTop);
            }
            if (!textMeasured) {
                needLayoutText(diff);
            }
        }

        updateGooey();
        updateHeaderBlur();
        updateExtraViews(newTop);
        // The expanded photo's height is the list's first-row offset plus the header top, as
        // upstream's avatarsViewPager params are re-set from `h + newTop` on every needLayout.
        // The scroll can land the final extraHeight after the animator's last frame, so measure
        // the picture again here instead of leaving it at the previous, shorter height.
        if (expandedPhotoView != null && expandedPhotoView.getVisibility() == View.VISIBLE) {
            expandedPhotoView.requestLayout();
        }
        if (diff >= 1f) {
            avatarImage.setAlpha(1f);
        }
    }

    /** needLayoutText (ProfileActivity.java:9232); the media-counter and its copies are left out. */
    private void needLayoutText(float diff, int startWidth, boolean invalidate) {
        FrameLayout.LayoutParams layoutParams;
        float minScale, maxScale;
        if (extraHeight > getHeaderExtraHeight()) {
            minScale = maxScale = nameTextView.getScaleX();
        } else if (diff >= 1f) {
            minScale = maxScale = Math.max(nameTextView.getScaleX(), 1.12f);
        } else {
            minScale = 1f;
            maxScale = 1.12f;
        }

        int viewWidth = AndroidUtilities.isTablet() ? AndroidUtilities.dp(490) : AndroidUtilities.displaySize.x;
        // needLayoutText (ProfileActivity.java:9245-9248): during the flight the title is laid
        // out as wide as the action-bar copy upstream keeps behind it (109dp of chrome), not as
        // the narrow collapsed bar.
        int buttonsWidth = AndroidUtilities.dp((openAnimationInProgress ? 109 : 47) + 8 + 40);
        int minOnlineWidth = viewWidth - buttonsWidth;
        int minWidth = (int) (minOnlineWidth / (startWidth != 0 ? 1f : minScale));
        int maxOnlineWidth = startWidth != 0 ? startWidth : viewWidth - AndroidUtilities.dp(18) * 2;
        int maxWidth = startWidth != 0 ? startWidth : (int) (maxOnlineWidth / maxScale);

        int width = AndroidUtilities.lerp(minWidth, maxWidth, CubicBezierInterpolator.EASE_IN.getInterpolation(diff));
        layoutParams = (FrameLayout.LayoutParams) nameTextView.getLayoutParams();
        int prevWidth = layoutParams.width;
        layoutParams.width = (int) Math.ceil(width);

        if (invalidate) {
            float x = layoutParams.leftMargin + nameTextView.getTranslationX();
            layoutParams.width = Math.min(layoutParams.width, (int) ((viewWidth - AndroidUtilities.dp(18f)) / nameTextView.getScaleX() - x));
        }
        if (invalidate && layoutParams.width != prevWidth) {
            nameTextView.requestLayout();
        }

        width = AndroidUtilities.lerp(minOnlineWidth, maxOnlineWidth, CubicBezierInterpolator.EASE_IN.getInterpolation(diff));
        layoutParams = (FrameLayout.LayoutParams) onlineTextView.getLayoutParams();
        prevWidth = layoutParams.width;
        layoutParams.width = (int) Math.ceil(width);
        if (prevWidth != layoutParams.width) {
            onlineTextView.requestLayout();
        }
    }

    private void needLayoutText(float diff) {
        needLayoutText(diff, 0, true);
    }

    /** updateTextLayoutBasedOnTranslation (ProfileActivity.java:8925) */
    private void updateTextLayoutBasedOnTranslation() {
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) nameTextView.getLayoutParams();
        int old = params.width;
        int viewWidth = AndroidUtilities.isTablet() ? AndroidUtilities.dp(490) : AndroidUtilities.displaySize.x;
        float x = params.leftMargin + nameTextView.getTranslationX();
        params.width = Math.min(params.width, (int) ((viewWidth - AndroidUtilities.dp(18f)) / nameTextView.getScaleX() - x));
        if (params.width != old) {
            nameTextView.requestLayout();
        }
    }

    /** fixAvatarImageInCenter (ProfileActivity.java:6420) */
    private void fixAvatarImageInCenter() {
        if (listView == null) return;
        final FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) avatarContainer.getLayoutParams();
        avatarX = listView.getMeasuredWidth() / 2f - (params.width * avatarScale * 0.5f);
        avatarContainer.setTranslationX(avatarX);
    }

    /**
     * The expand half of upstream's threshold release (ProfileActivity.java:8443-8537): the header
     * commits, the list scrolls itself the rest of the way to the square, and the animator carries
     * the avatar and the titles from wherever the finger left them. The gallery, its menu and its
     * haptics are Telegram's; the haptic on commit is kept.
     */
    private void startAvatarExpand(float durationFactor) {
        isPulledDown = true;
        // ProfileActivity.java:8462-8463: the expanded photo changes the status-bar contrast, so the
        // shell is asked to recompute the icons over the now-full-screen picture.
        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.needCheckSystemBarColors, true);
        expandAnimator.cancel();
        float value = AndroidUtilities.lerp(expandAnimatorValues, currentExpanAnimatorFracture);
        expandAnimatorValues[0] = value;
        expandAnimatorValues[1] = 1f;
        expandAnimator.setInterpolator(CubicBezierInterpolator.EASE_BOTH);
        expandAnimator.setDuration((long) ((1f - value) * 250f / durationFactor));
        expandAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                justFullyExpanded = false;
                listView.canStopFlinger = true;
                expandAnimator.removeListener(this);
            }

            @Override
            public void onAnimationCancel(Animator animation) {
                justFullyExpanded = false;
                listView.canStopFlinger = true;
            }
        });
        final View view = layoutManager.findViewByPosition(0);
        if (view != null) {
            justFullyExpanded = true;
            final int actionBarHeight = ActionBar.getCurrentActionBarHeight()
                    + (actionBar.getOccupyStatusBar() ? AndroidUtilities.statusBarHeight : 0);
            listView.smoothScrollBy(0, layoutManager.getDecoratedTop(view) - listView.getMeasuredWidth() - getActionsExtraHeight() + actionBarHeight,
                    (int) expandAnimator.getDuration(), (Interpolator) expandAnimator.getInterpolator());
            listView.canStopFlinger = false;
        }
        expandNameYStartedFrom = nameTextView.getTranslationY();
        expandOnlineYStartedFrom = onlineTextView.getTranslationY();
        expandAnimator.start();
        try {
            avatarContainer.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS, HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING);
        } catch (Exception ignore) {
        }
    }

    /**
     * The collapse half (ProfileActivity.java:8543-8602): a scroll toward the rows under the square
     * hands the header back to its small avatar, and the animator runs it from the fraction the
     * scroll left. The gallery hand-back and the media counter are left out.
     */
    private void startAvatarCollapse(float durationFactor) {
        isPulledDown = false;
        // ProfileActivity.java:8543-8545: handing the header back to its small avatar hands the
        // status-bar contrast back with it.
        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.needCheckSystemBarColors, true);
        expandAnimator.cancel();
        avatarImage.getImageReceiver().setAllowStartAnimation(true);
        avatarImage.getImageReceiver().startAnimation();
        float value = AndroidUtilities.lerp(expandAnimatorValues, currentExpanAnimatorFracture);
        expandAnimatorValues[0] = value;
        expandAnimatorValues[1] = 0f;
        expandAnimator.setInterpolator(CubicBezierInterpolator.EASE_BOTH);
        expandAnimator.setDuration((long) (value * 250f / durationFactor));
        expandAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                expandAnimator.removeListener(this);
            }
        });
        expandAnimator.start();
        try {
            avatarContainer.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP, HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING);
        } catch (Exception ignore) {
        }
    }

    /**
     * setAvatarExpandProgress (ProfileActivity.java:6254): the fraction the release animator
     * reports. The avatar grows out of its 100 dp frame and its round corners open, the two titles
     * travel upstream's own quadratic path to the square's bottom edge and fade to white, and the
     * photo's larger copy takes over as the alpha of the avatar's foreground layer. The gallery,
     * stories, gifts and action placements are Telegram-only.
     */
    private void setAvatarExpandProgress(float animatedFraction) {
        if (actionBar == null) {
            return;
        }
        final int newTop = (actionBar.getOccupyStatusBar() ? AndroidUtilities.statusBarHeight : 0) + ActionBar.getCurrentActionBarHeight();
        final float value = currentExpandAnimatorValue = AndroidUtilities.lerp(expandAnimatorValues, currentExpanAnimatorFracture = animatedFraction);

        // ProfileActivity.java:6446-6453: over the expanded photo the buttons are dark glass, and
        // the action row follows the same fraction as the photo.
        if (actionsView != null) {
            actionsView.setParentExpanded(value);
        }
        if (buttonsGlass != null) {
            buttonsGlass.setPhotoProgress(value);
        }
        if (expandedPhotoView != null) {
            if (value > 0) {
                expandedPhotoView.setVisibility(View.VISIBLE);
                expandedPhotoView.setAlpha(Math.min(1f, value * 1.25f));
                // The picture grows by the header's own top edge as the pull opens; measure again
                // whenever the expansion fraction changes.
                expandedPhotoView.requestLayout();
                // ProfileActivity.java:6459-6464: at the end of the expand the small avatar is
                // gone and the picture alone is the header.
                avatarContainer.setVisibility(value >= 1f ? View.GONE : View.VISIBLE);
            } else {
                expandedPhotoView.setVisibility(View.INVISIBLE);
                avatarContainer.setVisibility(View.VISIBLE);
            }
        }

        avatarContainer.setScaleX(avatarScale);
        avatarContainer.setScaleY(avatarScale);
        avatarContainer.setTranslationY(lerp((float) Math.ceil(avatarY), 0f, value));
        avatarImage.setRoundRadiusForExpand((int) AndroidUtilities.lerp(getSmallAvatarRoundRadius(), 0f, value));
        avatarImage.setBlurRadiusProgressForExpand(value, avatarScale, isPulledDown);
        if (expandedAvatarBound) {
            avatarImage.setForegroundAlpha(value);
        }

        final float diff = calculateHeaderExtraDiff();

        if (diff >= 1f) {
            avatarImage.setAlpha(1f);
        }

        if (!isPulledDown) {
            refreshNameAndOnlineYBasedOnExpand(diff, newTop);
        } else if (extraHeight >= getHeaderOnlyExtraHeight() && expandProgress < 0.33f) {
            refreshNameAndOnlineY();
        }

        float nameX = this.nameX;
        float onlineX = this.onlineX;

        if (diff < 1f) {
            nameX = AndroidUtilities.lerp(-dpf2(42 + 21), nameX, diff);
            onlineX = AndroidUtilities.lerp(-dpf2(42 + 21), onlineX, diff);
        }
        final float kx = dpf2(8);
        final float ky = isPulledDown ? dpf2(8) : dpf2(-24);

        final float nameTextViewXEnd = AndroidUtilities.dpf2(18f) - ((FrameLayout.LayoutParams) nameTextView.getLayoutParams()).leftMargin;
        final float nameTextViewYEnd = newTop + extraHeight - getActionsExtraHeight() - AndroidUtilities.dpf2(30f) - nameTextView.getBottom();
        final float nameTextViewCx = kx + nameX + (nameTextViewXEnd - nameX) / 2f;
        final float nameTextViewCy = ky + nameY + (nameTextViewYEnd - nameY) / 2f;
        final float nameTextViewX = (1 - value) * (1 - value) * nameX + 2 * (1 - value) * value * nameTextViewCx + value * value * nameTextViewXEnd;
        final float nameTextViewY = (1 - value) * (1 - value) * nameY + 2 * (1 - value) * value * nameTextViewCy + value * value * nameTextViewYEnd;

        final float onlineTextViewXEnd = AndroidUtilities.dpf2(16f) - ((FrameLayout.LayoutParams) onlineTextView.getLayoutParams()).leftMargin;
        final float onlineTextViewYEnd = newTop + extraHeight - getActionsExtraHeight() - AndroidUtilities.dpf2(10f) - onlineTextView.getBottom();
        final float onlineTextViewCx = kx + onlineX + (onlineTextViewXEnd - onlineX) / 2f;
        final float onlineTextViewCy = ky + onlineY + (onlineTextViewYEnd - onlineY) / 2f;
        final float onlineTextViewX = (1 - value) * (1 - value) * onlineX + 2 * (1 - value) * value * onlineTextViewCx + value * value * onlineTextViewXEnd;
        final float onlineTextViewY = (1 - value) * (1 - value) * onlineY + 2 * (1 - value) * value * onlineTextViewCy + value * value * onlineTextViewYEnd;

        final float minEndNameY = (actionBar.getOccupyStatusBar() ? AndroidUtilities.statusBarHeight : 0)
                + ActionBar.getCurrentActionBarHeight() / 2f
                - 21 * AndroidUtilities.density
                + actionBar.getTranslationY();
        final float minNameY = (float) Math.floor(minEndNameY) + AndroidUtilities.dp(1.3f);
        final float minOnlineY = minNameY + AndroidUtilities.dpf2(22.7f);

        nameTextView.setTranslationX(nameTextViewX);
        nameTextView.setTranslationY(Math.max(minNameY, nameTextViewY));
        onlineTextView.setTranslationX(onlineTextViewX);
        onlineTextView.setTranslationY(Math.max(minOnlineY, onlineTextViewY));

        // Over the picture the two lines go white, and the back arrow with them, the way upstream
        // fades them on the big picture (ProfileActivity.java:6379-6391); with the media header up
        // the title's base comes from its own blend (upstream 11978), and over the hidden avatar's
        // glass from the simple screens' colours.
        int nameColor = AndroidUtilities.getOffsetColor(
                getThemedColor(Theme.key_profile_title),
                getThemedColor(Theme.key_player_actionBarTitle),
                mediaHeaderAnimationProgress, 1.0f);
        nameColor = ColorUtils.blendARGB(nameColor, getThemedColor(Theme.key_windowBackgroundWhiteBlackText), headerBlurFactor);
        nameTextView.setTextColor(ColorUtils.blendARGB(nameColor, Color.WHITE, value));
        int onlineColor = AndroidUtilities.getOffsetColor(
                getThemedColor(Theme.key_actionBarDefaultSubtitle),
                getThemedColor(Theme.key_player_actionBarSubtitle),
                mediaHeaderAnimationProgress, 1.0f);
        onlineColor = ColorUtils.blendARGB(onlineColor, getThemedColor(Theme.key_windowBackgroundWhiteGrayText), headerBlurFactor);
        onlineTextView.setTextColor(ColorUtils.blendARGB(onlineColor, 0xB3FFFFFF, value));
        int iconColor = AndroidUtilities.getOffsetColor(
                getThemedColor(Theme.key_actionBarDefaultIcon),
                getThemedColor(Theme.key_actionBarActionModeDefaultIcon),
                mediaHeaderAnimationProgress, 1.0f);
        actionBar.setItemsColor(ColorUtils.blendARGB(iconColor, Color.WHITE, value), false);
        if (simpleActionBar != null) {
            simpleActionBar.setItemsColor(ColorUtils.blendARGB(
                    ColorUtils.blendARGB(iconColor, getThemedColor(Theme.key_windowBackgroundWhiteBlackText), headerBlurFactor),
                    Color.WHITE, value), false);
        }

        if (extraHeight > getHeaderOnlyExtraHeight()) {
            nameTextView.setPivotY(AndroidUtilities.lerp(0, nameTextView.getMeasuredHeight(), value));
            nameTextView.setScaleX(AndroidUtilities.lerp(1f + 0.12f * diff, 1.38f, value));
            nameTextView.setScaleY(AndroidUtilities.lerp(1f + 0.12f * diff, 1.38f, value));
        }
        needLayoutText(Math.min(1f, diff));

        final FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) avatarContainer.getLayoutParams();
        params.width = (int) lerp(dpf2(100), listView.getMeasuredWidth() / avatarScale, value);
        params.height = (int) lerp(dpf2(100), (extraHeight + newTop) / avatarScale, value);
        fixAvatarImageInCenter();
        avatarContainer.requestLayout();
        topView.invalidate();
    }

    /** refreshNameAndOnlineY (ProfileActivity). */
    private void refreshNameAndOnlineY() {
        if (isPulledDown && expandAnimator != null && expandAnimator.isRunning()) {
            nameY = expandNameYStartedFrom;
            onlineY = expandOnlineYStartedFrom;
            return;
        }
        final int newTop = ActionBar.getCurrentActionBarHeight() + (actionBar.getOccupyStatusBar() ? AndroidUtilities.statusBarHeight : 0);
        refreshNameAndOnlineYBasedOnExpand(calculateHeaderExtraDiff(), newTop);
    }

    /** refreshNameAndOnlineYBasedOnExpand (ProfileActivity.java:8897); the rating offset is left out. */
    private void refreshNameAndOnlineYBasedOnExpand(float diff, float newTop) {
        float scale;
        float expand = Math.max(0f, Math.min(1f, (extraHeight - getHeaderExtraHeight()) / (listView.getMeasuredWidth() - newTop - getHeaderOnlyExtraHeight())));
        if (extraHeight < getHeaderExtraHeight() && expand < 0.33f) {
            scale = (24 + (54f + (42 - 24)) * diff) / 42.0f;
        } else {
            scale = AndroidUtilities.lerp((42f + 54f) / 42f, (42f + 42f + 54f) / 42f, Math.min(1f, expand * 3f));
        }

        float endNameY = (actionBar.getOccupyStatusBar() ? AndroidUtilities.statusBarHeight : 0)
                + ActionBar.getCurrentActionBarHeight() / 2f * (1f + diff)
                - 21 * AndroidUtilities.density
                + actionBar.getTranslationY();

        float avatarBottom = (float) Math.floor(endNameY) + (AndroidUtilities.dp(42) * scale + dpf2(8)) * diff;
        nameY = avatarBottom + AndroidUtilities.dp(1.3f) + AndroidUtilities.dp(7) * diff;
        onlineY = avatarBottom + AndroidUtilities.dp(24) + (float) Math.floor(11 * AndroidUtilities.density) * diff;
    }

    // ---------------------------------------------------------------------------------------------
    // The opening animation. The topic header's tap is upstream's ordinary header transition:
    // ProfileActivity.java:9895-10265 sets the clock by type (`playProfileAnimation == 2 ? 250 : 180`
    // and `CubicBezierInterpolator.DEFAULT` only for 2), so this runs at the ordinary 180 ms with a
    // DecelerateInterpolator, keeps the profile's own palette (never the expanded photo's white
    // labels or its avatar-average backdrop) and never expands the action row - all of that is the
    // explicit pull's setAvatarExpandProgress. The host extra is the flight itself: the avatar still
    // travels from the drawn capsule (ProfileActivity.java:8623-8690's layout) to the collapsed
    // header's round 96 dp rest, and upstream's 50 ms start delay is kept
    // (`AndroidUtilities.runOnUIThread(animatorSet::start, 50)`, ProfileActivity.java:10264).
    // ---------------------------------------------------------------------------------------------

    @Override
    public AnimatorSet onCustomTransitionAnimation(final boolean isOpen, final Runnable callback) {
        if (getArguments() != null && getArguments().getBoolean("hasMainTabs", false)) {
            return null;
        }
        if (!(playProfileAnimation != 0 && allowProfileAnimation && (!isPulledDown || avatarFlight))) {
            return null;
        }

        // ProfileActivity.java:9931-9942: the screen below keeps its action bar, but the bar's
        // children - the chat header's avatar and title, here the topic's capsule - are not drawn
        // while the profile's avatar is on its way: the one flying copy is the only one seen.
        previousTransitionActionBar = null;
        if (getParentLayout() != null && getParentLayout().getFragmentStack() != null
                && getParentLayout().getFragmentStack().size() >= 2) {
            BaseFragment previous = getParentLayout().getFragmentStack()
                    .get(getParentLayout().getFragmentStack().size() - 2);
            if (previous instanceof TopicFragment) {
                previousTransitionActionBar = previous.getActionBar();
            }
        }
        if (previousTransitionActionBar != null) {
            previousTransitionActionBar.setSkipDrawChild(true);
        }

        final AnimatorSet animatorSet = new AnimatorSet();
        // ProfileActivity.java:9952: `playProfileAnimation == 2 ? 250 : 180`; the header tap is the
        // ordinary transition.
        animatorSet.setDuration(180);
        if (listView != null) {
            listView.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        }

        if (isOpen) {
            setAvatarAnimationProgress(0);
            if (frameLayout != null) {
                frameLayout.setBackgroundColor(0);
            }
            // Upstream's type-1 isOpen leaves the bar's colours alone (only its type-2 branch sets
            // the white labels, the avatar's average colour and the white item selector); this
            // screen's palette is already the profile's, so nothing here has to be undone at the end.
            nameTextView.setAlpha(0.0f);
            onlineTextView.setAlpha(0.0f);

            ArrayList<Animator> animators = new ArrayList<>();
            animators.add(ObjectAnimator.ofFloat(this, "avatarAnimationProgress", 0.0f, 1.0f));
            avatarImage.setCrossfadeProgress(1f);
            animators.add(ObjectAnimator.ofFloat(avatarImage, ProfileActivity.AvatarImageView.CROSSFADE_PROGRESS, 0f));
            animators.add(ObjectAnimator.ofFloat(nameTextView, View.ALPHA, 1.0f));
            animators.add(ObjectAnimator.ofFloat(onlineTextView, View.ALPHA, 1.0f));
            if (actionsView != null) {
                actionsView.setAlpha(0.0f);
                animators.add(ObjectAnimator.ofFloat(actionsView, View.ALPHA, 1.0f));
            }
            animatorSet.playTogether(animators);
        } else {
            captureBackwardInitialValues();
            ArrayList<Animator> animators = new ArrayList<>();
            animators.add(ObjectAnimator.ofFloat(this, "avatarAnimationProgress", 1.0f, 0.0f));
            animators.add(ObjectAnimator.ofFloat(avatarImage, ProfileActivity.AvatarImageView.CROSSFADE_PROGRESS, 1f));
            // ProfileActivity.java:10163-10166: the copy that travels is the one the reader sees;
            // upstream fades its header copy ([1]) out while its bar copy ([0]) fades in. This
            // screen keeps one copy, and it is the header's: it leaves with the flight (the topic's
            // own title comes back when the capsule's bar is drawn again).
            animators.add(ObjectAnimator.ofFloat(nameTextView, View.ALPHA, 0.0f));
            animators.add(ObjectAnimator.ofFloat(onlineTextView, View.ALPHA, 0.0f));
            if (actionsView != null) {
                animators.add(ObjectAnimator.ofFloat(actionsView, View.ALPHA, 0.0f));
            }
            animatorSet.playTogether(animators);
        }

        // ProfileActivity.java:10262: `playProfileAnimation == 2 ? CubicBezierInterpolator.DEFAULT :
        // new DecelerateInterpolator()`.
        animatorSet.setInterpolator(new android.view.animation.DecelerateInterpolator());
        animatorSet.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                // ProfileActivity.java:10227-10236: the hardware layer and the hidden header go
                // back as the flight lands, in both directions.
                if (listView != null) {
                    listView.setLayerType(View.LAYER_TYPE_NONE, null);
                }
                if (previousTransitionActionBar != null) {
                    previousTransitionActionBar.setSkipDrawChild(false);
                    previousTransitionActionBar = null;
                }
                callback.run();
            }
        });

        AndroidUtilities.runOnUIThread(animatorSet::start, 50);
        return animatorSet;
    }

    @Override
    public void onTransitionAnimationStart(boolean isOpen, boolean backward) {
        super.onTransitionAnimationStart(isOpen, backward);
        isFragmentOpened = isOpen;
        if (isOpen && actionsView != null) {
            actionsView.startAnimatedActions();
        }
        if (isOpen || backward) {
            // This fragment's own enter/exit transition: upstream holds the profile's own view
            // updates for its whole length, animated or not (ProfileActivity.java:9727-9778).
            transitionAnimationInProgress = true;
        }
        if ((!isOpen && backward || isOpen && !backward)
                && playProfileAnimation != 0 && allowProfileAnimation && (!isPulledDown || avatarFlight)) {
            openAnimationInProgress = true;
            if (!isOpen) {
                captureBackwardInitialValues();
            }
        }
    }

    @Override
    public void onTransitionAnimationEnd(boolean isOpen, boolean backward) {
        super.onTransitionAnimationEnd(isOpen, backward);
        // The animator's own end listener restores these; a cancelled flight ends here instead
        // (the layout calls the callback after a cancel too), so the previous screen is whole.
        if (listView != null) {
            listView.setLayerType(View.LAYER_TYPE_NONE, null);
        }
        if (previousTransitionActionBar != null) {
            previousTransitionActionBar.setSkipDrawChild(false);
            previousTransitionActionBar = null;
        }
        openAnimationInProgress = false;
        transitionAnimationInProgress = false;
        drainDeferredUntilFlightEnd();
        if (isOpen && !backward && playProfileAnimation != 0) {
            // The flight lands in the collapsed header's own layout - the round 96 dp avatar under
            // the action bar - so an ordinary tap opens a normal profile and the photo only opens
            // further on a deliberate pull. The pull-down's fraction is handed back to 0 so a later
            // expand starts from rest.
            isPulledDown = false;
            if (actionsView != null) {
                actionsView.setParentExpanded(0f);
            }
            currentExpanAnimatorFracture = 0f;
            currentExpandAnimatorValue = 0f;
            expandAnimatorValues[0] = 0f;
            expandAnimatorValues[1] = 1f;
            if (avatarImage != null) {
                avatarImage.setRoundRadiusForExpand(getSmallAvatarRoundRadius());
            }
            restoreTransitionColors();
            checkListViewScroll();
            needLayout(true);
            NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.needCheckSystemBarColors, true);
        } else if (!isOpen && listView != null) {
            listView.setAlpha(1f);
            if (progressView != null) {
                progressView.setAlpha(1f);
                progressView.setTranslationX(0f);
            }
        }
    }

    /**
     * ProfileActivity.java:15680-15690: a main tab that appears without a transition (animations
     * off, or a tab switch done in one frame) never gets {@link #onTransitionAnimationEnd}, so the
     * header is left without its pull-down layout; the first full visibility settles it.
     */
    @Override
    public void onBecomeFullyVisible() {
        super.onBecomeFullyVisible();
        if (getArguments() != null && getArguments().getBoolean("hasMainTabs", false)
                && !isFragmentOpened && fragmentView != null) {
            isFragmentOpened = true;
            fragmentView.requestLayout();
        }
    }

    /** setAvatarAnimationProgress (ProfileActivity.java:9797-9835) */
    @androidx.annotation.Keep
    public void setAvatarAnimationProgress(float progress) {
        avatarAnimationProgress = currentExpandAnimatorValue = progress;
        if (listView != null) {
            listView.setAlpha(progress);
            listView.setTranslationX(dp(48) - dp(48) * progress);
        }
        // The shimmer is the list's sibling, not a row of it: it follows the same fade and slide.
        if (progressView != null) {
            progressView.setAlpha(progress);
            progressView.setTranslationX(dp(48) - dp(48) * progress);
        }
        // Upstream's ordinary transition (its `playProfileAnimation == 2` blocks are the expanded
        // photo's) blends the backdrop from the screen it is leaving - transparent, so the screen
        // behind shows through - to the profile's own surface, and leaves the title, the status and
        // the action row on the profile's palette. Nothing here has to be undone when the flight
        // lands; the white labels, the avatar's average colour and the expanded action row belong
        // to the explicit pull (setAvatarExpandProgress).
        if (topView != null) {
            int from = androidx.core.graphics.ColorUtils.setAlphaComponent(
                    getThemedColor(Theme.key_actionBarDefault), 0);
            topView.setTransitionColor(androidx.core.graphics.ColorUtils.blendARGB(
                    from, getThemedColor(Theme.key_windowBackgroundGray), progress));
        }
        updateActionsPosition();
        needLayout(true);
    }

    private void restoreTransitionColors() {
        if (topView != null) {
            topView.setTransitionColor(0);
        }
        if (nameTextView == null) {
            return;
        }
        nameTextView.setTextColor(getThemedColor(Theme.key_profile_title));
        onlineTextView.setTextColor(getThemedColor(Theme.key_actionBarDefaultSubtitle));
        actionBar.setItemsColor(getThemedColor(Theme.key_actionBarDefaultIcon), false);
        actionBar.setItemsBackgroundColor(getThemedColor(Theme.key_avatar_actionBarSelectorBlue), false);
        if (listView != null) {
            listView.setAlpha(1f);
            listView.setTranslationX(0f);
        }
        if (progressView != null) {
            progressView.setAlpha(1f);
            progressView.setTranslationX(0f);
        }
    }

    /**
     * ProfileActivity.java:8623-8690: the capsule's photo along the flight path, seeded with this
     * host's actual capsule geometry (X, Y and scaled source size, {@link #forUserFromAvatar}).
     * Upstream's type 2 ends on the full-width expanded photo; this screen lands in the collapsed
     * header's own rest instead - the round 96 dp avatar under the action bar - so an ordinary tap
     * opens a normal profile and the photo only opens further on a deliberate pull. The avatar's
     * round corners are kept, not opened.
     */
    private void openAnimationAvatarLayout(float newTop) {
        float avX = prevAvatarTranslation;
        float avY = prevAvatarY;

        avatarScale = lerp(prevAvatarSize / AndroidUtilities.density, 96, avatarAnimationProgress) / 100f;
        pullUpProgress = 0.0f;

        final FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) avatarContainer.getLayoutParams();
        final int prevWidth = params.width;
        final int prevHeight = params.height;
        params.width = dp(100);
        params.height = dp(100);
        avatarContainer.setScaleX(avatarScale);
        avatarContainer.setScaleY(avatarScale);

        // The rest the collapsed header's own needLayout puts the avatar at (its `startY` at
        // diff == 1): the 100 dp frame below the action bar, centered. Upstream's end state is the
        // full-width square (translation (0, 0), scale 138/100); this screen's is that rest.
        final int statusBar = actionBar.getOccupyStatusBar() ? AndroidUtilities.statusBarHeight : 0;
        final float restX = listView.getMeasuredWidth() / 2f - (params.width * avatarScale * 0.5f);
        final float restY = (float) Math.ceil(statusBar + ActionBar.getCurrentActionBarHeight()
                - dp(21) + actionBar.getTranslationY());
        avatarContainer.setTranslationX(AndroidUtilities.lerp(avX, restX, avatarAnimationProgress));
        avatarContainer.setTranslationY(AndroidUtilities.lerp((float) Math.ceil(avY), restY, avatarAnimationProgress));
        // The frame is the collapsed header's own 100 dp one for the whole flight - only the
        // transform moves - so a frame that leaves its bounds unchanged must not ask for another
        // layout pass (upstream requests one there because its container's size really grows).
        if (params.width != prevWidth || params.height != prevHeight) {
            avatarContainer.requestLayout();
        }

        avatarImage.setRoundRadiusForExpand(getSmallAvatarRoundRadius());
        avatarImage.setBlurRadiusProgressForExpand(avatarAnimationProgress, avatarScale, false);

        // needLayout (ProfileActivity.java:8752-8755): the title starts at the capsule's own title
        // and rides the avatar's growing bottom edge down to its rest place below the picture.
        final float diff = calculateHeaderExtraDiff();
        final float endNameY = statusBar
                + ActionBar.getCurrentActionBarHeight() / 2f * (1f + diff)
                - dp(21)
                + actionBar.getTranslationY();
        final float avatarBottom = (float) Math.floor(endNameY)
                + (avatarContainer.getHeight() * avatarContainer.getScaleY() + dpf2(8)) * avatarAnimationProgress;
        final float nameX = this.nameX;
        final float onlineX = this.onlineX;
        nameTextView.setTranslationX(nameX);
        nameTextView.setTranslationY(avatarBottom + dp(1.3f) + dp(7) * diff);
        onlineTextView.setTranslationX(onlineX);
        onlineTextView.setTranslationY(avatarBottom + dp(24) + (float) Math.floor(11 * AndroidUtilities.density) * diff);
    }

    /**
     * backwardAnimationLayout (ProfileActivity.java:8193-8290): the reverse of the flight, driven
     * by the values captured when the close began. The avatar travels from wherever the header
     * rested (scale, X, Y) back to the capsule's 42 dp spot, and the title and status slide back
     * toward the capsule's own title line, losing their scale on the way. Upstream's Telegram-only
     * overlays (stories, gifts, the rating) and its second title copy are left out.
     */
    private void backwardAnimationLayout() {
        if (expandAnimator != null && expandAnimator.isRunning()) {
            expandAnimator.cancel();
        }
        // The animator's progress is the diff upstream reads off the ramping extraHeight
        // (`extraHeight = initialAnimationExtraHeight * progress`, ProfileActivity.java:9853).
        final float backwardDiff = Utilities.clamp01(avatarAnimationProgress);
        final float backwardDiffHalf = (backwardDiff - 0.5f) / 0.5f;
        final int statusBar = actionBar.getOccupyStatusBar() ? AndroidUtilities.statusBarHeight : 0;

        avatarScale = lerp(prevAvatarSize / dp(100f), backwardInitialValues[0], backwardDiff);
        avatarX = lerp(prevAvatarTranslation, backwardInitialValues[1], backwardDiff);
        avatarY = lerp(prevAvatarY, backwardInitialValues[2], backwardDiff);
        pullUpProgress = lerp(backwardInitialValues[11], 0f, backwardDiff);
        final FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) avatarContainer.getLayoutParams();
        final int prevWidth = params.width;
        final int prevHeight = params.height;
        params.width = (int) lerp(dp(100), backwardInitialValues[14], backwardDiff);
        params.height = (int) lerp(dp(100), backwardInitialValues[15], backwardDiff);
        // The reverse of the flight's own frame rule (see openAnimationAvatarLayout): an ordinary
        // close leaves the avatar's 100 dp frame unchanged, so a frame that does not move its
        // bounds must not ask for another layout pass.
        if (params.width != prevWidth || params.height != prevHeight) {
            avatarContainer.requestLayout();
        }
        avatarContainer.setScaleX(avatarScale);
        avatarContainer.setScaleY(avatarScale);
        avatarContainer.setTranslationX(avatarX);
        avatarContainer.setTranslationY(avatarY);
        avatarImage.setAlpha(1f);
        avatarContainer.setAlpha(1f);
        // The corners travel from the radius the close actually started at - the header's round
        // one for an ordinary close, the square a deliberate pull left it - back to the capsule's.
        avatarImage.setRoundRadiusForExpand((int) lerp(
                getSmallAvatarRoundRadius(), backwardInitialValues[16], backwardDiff));
        avatarImage.setBlurRadiusProgressForExpand(backwardDiff, avatarScale, true);
        if (expandedAvatarBound) {
            avatarImage.setForegroundAlpha(backwardDiff);
        }

        final float minEndNameY = statusBar
                + ActionBar.getCurrentActionBarHeight() / 2f
                - 21 * AndroidUtilities.density
                + actionBar.getTranslationY();
        final float minNameY = (float) Math.floor(minEndNameY) + dp(1.3f);
        final float minOnlineY = minNameY + dpf2(22.7f);

        float nameScale = lerp(1f, backwardInitialValues[7], backwardDiff);
        nameY = AndroidUtilities.lerp(minNameY, backwardInitialValues[8], backwardDiff);
        onlineY = AndroidUtilities.lerp(minOnlineY, backwardInitialValues[9], backwardDiff);
        float nameX = lerp(prevAvatarTranslation - dp(109) + dp(48), backwardInitialValues[12], backwardDiff);
        float onlineX = lerp(prevAvatarTranslation - dp(109) + dp(48), backwardInitialValues[13], backwardDiff);

        nameTextView.setTranslationX(nameX);
        nameTextView.setTranslationY(nameY);
        onlineTextView.setTranslationX(onlineX);
        onlineTextView.setTranslationY(onlineY);
        nameTextView.setScaleX(nameScale);
        nameTextView.setScaleY(nameScale);
        this.nameX = nameX;
        this.onlineX = onlineX;

        final int newTop = statusBar + ActionBar.getCurrentActionBarHeight();
        updateExtraViews(newTop);
        needLayoutText(backwardDiff, (int) backwardInitialValues[10], true);

        if (actionsView != null) {
            actionsView.setAlpha(AndroidUtilities.lerp(0, backwardInitialValues[3], backwardDiffHalf));
        }
    }

    private void captureBackwardInitialValues() {
        backwardTransitionFromExtraHeight = extraHeight;
        backwardInitialValues[0] = avatarScale;
        backwardInitialValues[1] = avatarContainer == null ? 0f : avatarContainer.getTranslationX();
        backwardInitialValues[2] = avatarContainer == null ? 0f : avatarContainer.getTranslationY();
        backwardInitialValues[3] = actionsView == null ? 1f : actionsView.getAlpha();
        backwardInitialValues[14] = avatarContainer.getLayoutParams().width;
        backwardInitialValues[15] = avatarContainer.getLayoutParams().height;
        backwardInitialValues[16] = avatarImage == null
                ? getSmallAvatarRoundRadius() : avatarImage.getRoundRadiusForExpand();
        // ProfileActivity.java:8168-8174: the title's scale, its Y and the online line's Y, the
        // width it was laid out with, where the pull-up left the gooey, and the X both titles
        // were translated to - the values backwardAnimationLayout() lerps away from.
        if (nameTextView == null || onlineTextView == null) {
            return;
        }
        backwardInitialValues[7] = nameTextView.getScaleX();
        backwardInitialValues[8] = nameTextView.getTranslationY();
        backwardInitialValues[9] = onlineTextView.getTranslationY();
        backwardInitialValues[10] = nameTextView.getLayoutParams() == null
                ? 0f : nameTextView.getLayoutParams().width;
        backwardInitialValues[11] = pullUpProgress;
        backwardInitialValues[12] = nameTextView.getTranslationX();
        backwardInitialValues[13] = onlineTextView.getTranslationX();
    }

    /** updateExtraViews (ProfileActivity.java:8802-8817); the emoji-status and action placements are Telegram-only. */
    private void updateExtraViews(float newTop) {
        if (topView != null) {
            topView.invalidate();
        }
        updateActionsPosition();
    }

    /** updateActionsPosition (ProfileActivity.java:11198-11230); the call and music actions are Telegram-only. */
    private void updateActionsPosition() {
        if (actionsView == null || listView == null) {
            return;
        }
        final int newTop = (actionBar.getOccupyStatusBar() ? AndroidUtilities.statusBarHeight : 0)
                + ActionBar.getCurrentActionBarHeight();
        actionsView.isOpeningLayout = openAnimationInProgress;
        if (openAnimationInProgress && avatarFlight && avatarContainer != null) {
            float vh = avatarContainer.getHeight() * avatarContainer.getScaleY();
            actionsView.clipHeight = avatarContainer.getY() + vh;
            actionsView.setAlpha(avatarAnimationProgress);
            actionsView.updatePosition(listView.getMeasuredWidth(), AndroidUtilities.dp(74));
        } else {
            actionsView.clipHeight = -1;
            float bottom = extraHeight + newTop;
            float height = Math.min(AndroidUtilities.dp(74), bottom - newTop);
            actionsView.updatePosition(bottom - height, height);
        }
    }

    /**
     * Whether the header's action row currently shows [key] (one of [ProfileActionsView]'s KEY_*):
     * the observable answer to what the site said this reader may do.
     */
    public boolean hasAction(int key) {
        return actionsView != null && actionsView.hasAction(key);
    }

    /** updateGooey (ProfileActivity.java:6142); the topic and stories branches are Telegram-only. */
    private void updateGooey() {
        avatarGooey.setHideProgress(pullUpProgress);
        updateHeaderBlur();
    }

    /** fixLayout (ProfileActivity.java:8996) */
    private void fixLayout() {
        if (fragmentView == null) {
            return;
        }
        fragmentView.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                if (fragmentView != null) {
                    checkListViewScroll();
                    needLayout(true);
                    fragmentView.getViewTreeObserver().removeOnPreDrawListener(this);
                }
                return true;
            }
        });
    }

    @Override
    public void onResume() {
        super.onResume();
        fixLayout();
    }

    /**
     * Upstream's header backdrop (ProfileActivity.java:1214), the view that paints the screen's
     * background over the rows scrolling under the header. The ordinary opening blends into
     * the theme surface; the expanded photo supplies its own backdrop colour on a pull.
     */
    private class TopView extends FrameLayout {

        private final Paint paint = new Paint();
        private int transitionColor;

        public TopView(Context context) {
            super(context);
            setWillNotDraw(false);
        }

        void setTransitionColor(int color) {
            transitionColor = color;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            // Upstream also updates action colours while painting its header, including theme animation.
            final int actionColor = getThemedColor(Theme.key_windowBackgroundWhite);
            actionsView.setActionsColor(actionColor, false);
            if (buttonsGlass != null) {
                buttonsGlass.setButtonColor(actionColor, false);
            }
            final int height = ActionBar.getCurrentActionBarHeight() + (actionBar.getOccupyStatusBar() ? AndroidUtilities.statusBarHeight : 0);
            final float v = height + extraHeight;
            // Unlike SharedMediaLayout, the forum pager does not draw above its own top.
            // Keep the info rows behind the header when the activity strip takes over the fade.
            final int y1 = (int) v;
            if (y1 != 0) {
                paint.setColor(transitionColor != 0 ? transitionColor : getThemedColor(Theme.key_windowBackgroundGray));
                canvas.drawRect(0, 0, getMeasuredWidth(), y1, paint);
            }
        }
    }

    /**
     * The root of the screen, upstream's {@code NestedFrameLayout}
     * (ProfileActivity.java:1710-1810): while the tab area is pinned to the list's top, a drag the
     * outer list cannot take is handed to the visible page's own list, so the pages scroll the way
     * SharedMediaLayout's do.
     */
    private class NestedFrameLayout extends FrameLayout implements NestedScrollingParent3 {

        private final NestedScrollingParentHelper nestedScrollingParentHelper =
                new NestedScrollingParentHelper(this);

        NestedFrameLayout(Context context) {
            super(context);
        }

        @Override
        protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            // The head room is settled before the children lay out, so the seeded offset is
            // what this very pass places the first row with.
            settleHeaderInList();
            super.onLayout(changed, left, top, right, bottom);
            checkListViewScroll();
            // Root tabs can lay out again without a scroll or another onResume/pre-draw hook.
            // Header translations depend on the children's measured bounds, not just extraHeight.
            if (!openAnimationInProgress) {
                needLayout(false);
            }
        }

        @Override
        public boolean onStartNestedScroll(@NonNull View child, @NonNull View target, int axes, int type) {
            return mediaView != null && axes == ViewCompat.SCROLL_AXIS_VERTICAL;
        }

        @Override
        public void onNestedScrollAccepted(@NonNull View child, @NonNull View target, int axes, int type) {
            nestedScrollingParentHelper.onNestedScrollAccepted(child, target, axes, type);
        }

        @Override
        public void onStopNestedScroll(@NonNull View target, int type) {
            nestedScrollingParentHelper.onStopNestedScroll(target, type);
        }

        @Override
        public void onNestedScroll(@NonNull View target, int dxConsumed, int dyConsumed,
                                   int dxUnconsumed, int dyUnconsumed, int type, @NonNull int[] consumed) {
            // ProfileActivity.NestedFrameLayout.onNestedScroll: an upward drag the outer list
            // cannot take continues into the page's list while the tab area is pinned.
            RecyclerListView pageList = currentPageList();
            if (target == listView && pageList != null && mediaView != null && mediaView.getTop() == 0) {
                consumed[1] = dyUnconsumed;
                pageList.scrollBy(0, dyUnconsumed);
            }
        }

        @Override
        public void onNestedScroll(@NonNull View target, int dxConsumed, int dyConsumed,
                                   int dxUnconsumed, int dyUnconsumed, int type) {
            // The Parent3 overload above is the one the platform calls.
        }

        @Override
        public void onNestedPreScroll(@NonNull View target, int dx, int dy, @NonNull int[] consumed, int type) {
            // ProfileActivity.NestedFrameLayout.onNestedPreScroll: a drag down the pinned tab area
            // returns its page to the top before the outer list scrolls back up.
            if (target != listView || mediaView == null || listView == null) {
                return;
            }
            int top = mediaView.getTop();
            if (dy < 0 && top <= 0) {
                RecyclerListView pageList = currentPageList();
                if (pageList != null) {
                    LinearLayoutManager manager = (LinearLayoutManager) pageList.getLayoutManager();
                    int pos = manager == null ? RecyclerView.NO_POSITION : manager.findFirstVisibleItemPosition();
                    if (pos != RecyclerView.NO_POSITION) {
                        View holder = manager.findViewByPosition(pos);
                        int childTop = holder != null ? holder.getTop() : -1;
                        int paddingTop = pageList.getPaddingTop();
                        if (childTop != paddingTop || pos != 0) {
                            consumed[1] = pos != 0 ? dy : Math.max(dy, childTop - paddingTop);
                            pageList.scrollBy(0, dy);
                        }
                    }
                }
            }
        }
    }

    /** One row of the info list. */
    private static class Row {
        final int type;
        final String label;
        final CharSequence value;

        private Row(int type, String label, CharSequence value) {
            this.type = type;
            this.label = label;
            this.value = value;
        }

        static Row section(String label) {
            return new Row(TYPE_SECTION, label, null);
        }

        static Row detail(String label, CharSequence value) {
            return new Row(TYPE_DETAIL, label, value);
        }

        static Row bio(CharSequence text) {
            return new Row(TYPE_BIO, "关于我", text);
        }

        static Row shadow(String section) {
            return new Row(TYPE_SHADOW, section, null);
        }

        static Row media() {
            return new Row(TYPE_MEDIA, null, null);
        }

        static Row state(CharSequence text) {
            return new Row(TYPE_STATE, null, text == null ? "" : text.toString());
        }
    }
}
