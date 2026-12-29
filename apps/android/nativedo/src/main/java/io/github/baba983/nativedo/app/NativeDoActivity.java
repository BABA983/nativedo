package io.github.baba983.nativedo.app;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.app.Activity;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewAnimationUtils;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.ValueCallback;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.window.BackEvent;
import android.window.OnBackAnimationCallback;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import android.widget.FrameLayout;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.core.graphics.ColorUtils;
import androidx.core.util.Consumer;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.AnimationNotificationsLocker;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MediaController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.browser.Browser;
import org.telegram.ui.ActionBar.ActionBarLayout;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.BottomSheetTabs;
import org.telegram.ui.ActionBar.BottomSheetTabsOverlay;
import org.telegram.ui.ActionBar.DrawerLayoutContainer;
import org.telegram.ui.ActionBar.INavigationLayout;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ArticleViewer;
import org.telegram.ui.Components.Easings;
import org.telegram.ui.Components.inset.WindowAnimatedInsetsProvider;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.ContentPreviewViewer;
import org.telegram.ui.DialogsActivity;
import org.telegram.ui.PhotoViewer;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

import io.github.baba983.nativedo.auth.LoginWebViewFragment;
import io.github.baba983.nativedo.auth.SessionStarter;
import io.github.baba983.nativedo.auth.device.BrowserAuthLoginController;
import io.github.baba983.nativedo.chat.ChatChannelFragment;
import io.github.baba983.nativedo.core.di.AppContainer;
import io.github.baba983.nativedo.core.session.AppSessionState;
import io.github.baba983.nativedo.core.session.SessionExpiredReason;
import io.github.baba983.nativedo.core.session.SessionFreshness;
import io.github.baba983.nativedo.hooks.NativeDoHooks;
import io.github.baba983.nativedo.messagecenter.MessageCenterFragment;
import io.github.baba983.nativedo.notifications.SystemNotifications;
import io.github.baba983.nativedo.sessionui.SessionUi;
import io.github.baba983.nativedo.settings.LinkOpenSettings;

/**
 * NativeDo's shell: it hosts upstream's {@link DrawerLayoutContainer} and {@link ActionBarLayout},
 * gates everything on the Discourse session, and pushes our fragments into them.
 *
 * <p>{@code LaunchActivity.onCreate()} starts Telegram's account services and gates navigation on
 * {@code UserConfig.isClientActivated()}. This host instead wires the public navigation, insets and
 * theme APIs to the Discourse session; the tab shell itself is
 * {@link NativeDoMainTabsActivity}, presented as the root fragment the way upstream presents its
 * own {@code MainTabsActivity}.</p>
 */
public class NativeDoActivity extends Activity implements NotificationCenter.NotificationCenterDelegate,
        INavigationLayout.INavigationLayoutDelegate, NativeDoHooks.WebRequestHost {

    private static final int WEB_PICK = 0x4e60, WEB_GRANT = 0x4e61;
    private WebView requestingPage;
    private String requestingUrl;
    private ValueCallback<Uri[]> webFiles;
    private boolean multipleFiles;
    private Consumer<Boolean> webGrant;
    private java.lang.ref.WeakReference<PermissionRequest> webPrompt = new java.lang.ref.WeakReference<>(null);
    private java.lang.ref.WeakReference<WebView> promptPage = new java.lang.ref.WeakReference<>(null);
    private static final ArrayList<WeakReference<NativeDoActivity>> startedShells = new ArrayList<>();
    private static WeakReference<NativeDoActivity> tabsOwner = new WeakReference<>(null);

    private ActionBarLayout actionBarLayout;
    /** The per-activity sheet stack LaunchActivity normally owns. */
    private final ArrayList<INavigationLayout> sheetFragmentsStack = new ArrayList<>();
    /** Upstream's browser hands its minimized pages to its host's overlay; this is that view. */
    private BottomSheetTabsOverlay browserTabsOverlay;
    /**
     * The browser host bound to this instance. Held here so destroy can clear exactly this
     * registration, never a newer instance's.
     */
    private NativeDoHooks.BrowserHost browserHost;
    private DrawerLayoutContainer drawerLayoutContainer;
    private FrameLayout contentView;
    /**
     * The root's IME-animation relay, as LaunchActivity holds it (472): fragments subscribe their
     * {@code WindowInsetsStateHolder}s to it so the animated inset follows the keyboard finger-
     * for-finger instead of snapping between the two end states.
     */
    private WindowAnimatedInsetsProvider rootAnimatedInsetsListener;

    public WindowAnimatedInsetsProvider getRootAnimatedInsetsListener() {
        return rootAnimatedInsetsListener;
    }
    /**
     * The back callbacks, held as {@link Object} exactly as upstream's {@code LaunchActivity} holds
     * them (870-871): the API-33 and API-34 types only exist on those platforms, so neither is a
     * field type the class can name everywhere.
     */
    private Object onBackAnimationCallback;
    private Object onBackInvokedCallback;
    /**
     * The day/night circular reveal's snapshot, the way upstream's {@code LaunchActivity} draws it:
     * the old look in an {@link ImageView} over (or under) the layout while a circular clip animates.
     */
    private ImageView themeSwitchImageView;
    /** The system-bar colors stay put while the reveal runs, as in upstream's handler. */
    private boolean isNavigationBarColorFrozen;
    /**
     * Whether the session gate has answered *and* the answer was a signed-in reader. A VIEW link
     * arriving while the gate is still asking, or while the login page is up, is kept pending
     * rather than presented: the topic is private content, and opening it before the gate says the
     * reader may see it is exactly what the gate exists to stop. The login page's own completion
     * flips this true (see {@link #onSessionResolved} and {@link #signedOut}).
     */
    private boolean sessionAuthenticated;
    /**
     * Ignores stale gate answers after sign-out until the login page confirms a new session.
     */
    private boolean signedOutByReader;
    // Sign-out and a subsequent sign-in can both finish before an old callback returns.
    private int gateGeneration;
    /**
     * Watches the session for this shell's whole life: a recovery the launch's own gate did not ask
     * for (a retry from the home, a verification) makes the reader signed in here too, and a session
     * that is lost makes a VIEW link pending again. Cancelled in {@link #onDestroy}.
     */
    private kotlinx.coroutines.Job sessionObserver;
    /** The topic a VIEW link asked for, and the floor it named; 0 while there is none. */
    private long pendingTopicId;
    private int pendingFloor;
    /** The address of another of the site's pages a VIEW link asked for (a category, a tag, a chat). */
    private String pendingLink;
    /** A shade tap is bound to its recipient. A null link then means the notification list. */
    private String pendingReader;
    /** What another app shared, until the reader says what to write with it. */
    private SharedContent pendingShare;
    /** The root tab a restored shell should open; 0 (the first tab) unless a recreation named one. */
    private int restoredTabPosition;
    private Bundle restoredChannel;

    /**
     * Set once {@link #onDestroy} has run. The session gate's answer is a network round-trip, so it
     * can land after the shell that asked for it was destroyed (a slow revalidation across a
     * configuration change, say); the answer is dropped rather than built on a dead host.
     */
    private boolean destroyed;

    /** A scheduled night theme's minute check while the shell is in front; see {@link #onResume}. */
    private final Runnable autoNightTick = new Runnable() {
        @Override
        public void run() {
            if (Theme.selectedAutoNightType == Theme.AUTO_NIGHT_TYPE_SCHEDULED) {
                Theme.checkAutoNightThemeConditions();
            }
            AndroidUtilities.runOnUIThread(this, 60_000);
        }
    };

    /**
     * How many shell instances are alive, in LaunchActivity's shape (266, 6856-6859): the viewer
     * singletons are torn down only when the last one goes, so a configuration change's replacement
     * activity never has the viewer it may already own destroyed under it.
     */
    private static int activeInstanceCount;

    /** Saved-instance keys: the root tab and the pending notification or nearest topic/channel. */
    private static final String STATE_TAB = "nativedo_tab";
    private static final String STATE_NOTIFICATION = "nativedo_notification";
    private static final String STATE_CHANNEL = "nativedo_channel";
    private static final String STATE_TOPIC_ID = "nativedo_topic_id";
    private static final String STATE_TOPIC_FLOOR = "nativedo_topic_floor";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        activeInstanceCount++;
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        setTheme(org.telegram.messenger.R.style.Theme_TMessages);
        super.onCreate(savedInstanceState);
        if (Build.VERSION.SDK_INT >= 31) {
            getSplashScreen().setOnExitAnimationListener(this::playSplashExit);
        }

        // LaunchActivity:729-730, in upstream's order: the window is told to lay out behind the
        // system bars before the edge-to-edge helper registers the cutout mode and the un-enforced
        // navigation-bar contrast. The activity overload is the one that also zeroes the
        // navigation-bar divider.
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        AndroidUtilities.enableEdgeToEdge(this);
        if (Build.VERSION.SDK_INT >= 24) {
            AndroidUtilities.isInMultiwindow = isInMultiWindowMode();
        }
        AndroidUtilities.checkDisplaySize(this, getResources().getConfiguration());
        Theme.createCommonResources(this);
        Theme.createDialogsResources(this);
        Theme.createChatResources(this, false);
        Theme.createCommonMessageResources();
        BrandAccent.applyOnce(this);

        // Upstream's in-app browser finds its host through LaunchActivity: its static instance,
        // its bottom-sheet tabs and the safe last fragment of its ActionBarLayout. This shell is
        // not a LaunchActivity, so it answers those questions itself through the same single seam
        // every other upstream edit uses. The overlay is created first because the layout asks for
        // it while the tabs are built, exactly as LaunchActivity's does.
        browserTabsOverlay = new BottomSheetTabsOverlay(this);
        browserHost = new NativeDoHooks.BrowserHost() {
            @Override
            public BottomSheetTabs getBottomSheetTabs() {
                return actionBarLayout == null ? null : actionBarLayout.getBottomSheetTabs();
            }

            @Override
            public BottomSheetTabsOverlay getBottomSheetTabsOverlay() {
                return browserTabsOverlay;
            }

            @Override
            public BaseFragment getLastFragment() {
                if (!sheetFragmentsStack.isEmpty()) {
                    return sheetFragmentsStack.get(sheetFragmentsStack.size() - 1).getLastFragment();
                }
                return actionBarLayout == null ? null : actionBarLayout.getLastFragment();
            }

            @Override
            public BaseFragment getSafeLastFragment() {
                if (!sheetFragmentsStack.isEmpty()) {
                    return sheetFragmentsStack.get(sheetFragmentsStack.size() - 1).getSafeLastFragment();
                }
                return actionBarLayout == null ? null : actionBarLayout.getSafeLastFragment();
            }

            @Override
            public void checkSystemBarColors() {
                updateSystemBarColors();
            }

            @Override
            public ArrayList<INavigationLayout> getSheetFragmentsStack() {
                return sheetFragmentsStack;
            }

            @Override
            public BaseFragment createBrowserSettings(org.telegram.ui.ArticleViewer viewer) {
                return new io.github.baba983.nativedo.settings.BrowserSettingsFragment(viewer);
            }
        };
        // Bound to this activity, not to the process: two live shells (a launcher instance and a
        // VIEW link's second instance) each answer their own hooks, and this one's destroy can
        // clear only its own registration.
        NativeDoHooks.setBrowserHost(this, browserHost);

        // The upstream layout owns system/IME insets and the browser's minimized tabs. It does not
        // know about the root tab strip: that belongs to NativeDoMainTabsActivity, which pads its
        // own pages and steps its strip aside for the browser through this shell.
        actionBarLayout = new ActionBarLayout(this, true) {
            @Override
            public void relayout() {
                super.relayout();
                // Tabs appearing and disappearing is the browser telling the layout the bottom bar
                // changes hands; the shell's own strip yields to it.
                if (drawerLayoutContainer != null && contentView != null) {
                    updateBrowserTabs();
                }
            }
        };
        actionBarLayout.setFragmentStack(new ArrayList<>());
        // LaunchActivity:552. The one answer this shell takes from the delegate is
        // needCloseLastFragment below: a back that would close the last fragment is the activity's
        // own leave, the way upstream's answers it.
        actionBarLayout.setDelegate(this);
        // LaunchActivity:565-568: the bars follow the fragment the layout now shows. Opening a
        // screen, closing one or replacing the stack recomputes the status-bar icon tint and the
        // navigation-bar band from the new top fragment.
        actionBarLayout.setFragmentStackChangedListener(() -> {
            updateSystemBarColors();
            // A held link opens when the screen in front is the root again: a recovery WebView's
            // close animation reports its own end here, so no delay is guessed.
            tryOpenPendingTopic();
        });
        // LaunchActivity:553 loads the chat wallpaper here, so a chat screen can draw it at once.
        Theme.loadWallpaper(true);

        drawerLayoutContainer = new DrawerLayoutContainer(this);
        drawerLayoutContainer.setActionBarLayout(actionBarLayout);
        drawerLayoutContainer.setParentActionBarLayout(actionBarLayout);
        actionBarLayout.setDrawerLayoutContainer(drawerLayoutContainer);

        contentView = new FrameLayout(this);
        contentView.addView(drawerLayoutContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // The snapshot sits at index 0 for a switch to night (under the layout, which the circular
        // reveal un-clips) and is inserted at index 1 for a switch to day (over the layout, shrinking
        // away); both insertions are the way upstream's handler does it.
        themeSwitchImageView = new ImageView(this);
        themeSwitchImageView.setVisibility(View.GONE);
        drawerLayoutContainer.addView(actionBarLayout.getView(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        contentView.addView(browserTabsOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(contentView);
        rootAnimatedInsetsListener = new WindowAnimatedInsetsProvider(contentView);
        ViewCompat.setOnApplyWindowInsetsListener(contentView, (view, insets) -> {
            ViewCompat.dispatchApplyWindowInsets(drawerLayoutContainer, insets);
            return WindowInsetsCompat.CONSUMED;
        });
        updateSystemBarColors();
        ViewCompat.requestApplyInsets(contentView);
        NotificationCenter.getGlobalInstance().addObserver(this, NotificationCenter.needSetDayNightTheme);
        // LaunchActivity's global observer group: a screen (or a sheet) that changes what the bars
        // must look like asks for the recompute; the applied-theme notification does the same after
        // Theme has recoloured everything.
        NotificationCenter.getGlobalInstance().addObserver(this, NotificationCenter.needCheckSystemBarColors);
        NotificationCenter.getGlobalInstance().addObserver(this, NotificationCenter.didSetNewTheme);

        // LaunchActivity:735-849 verbatim in shape. API 34 gets the animation callback (the layout
        // follows the finger: ActionBarLayout.onBackStarted/onBackProgress transform the page and
        // onBackCancelled/onBackInvoked end or undo it); API 33 gets the plain callback, which pops
        // on invoke only. The 34 callback starts the layout lazily on the first progressed event,
        // because Android delivers onBackStarted before it knows whether the gesture will commit.
        // No tablet branch: this host has one actionBarLayout. The checks LaunchActivity's
        // onBackPressed(boolean) makes before any of this (sheets, PhotoViewer, ArticleViewer) are
        // below, adapted to the consumers this app has.
        if (Build.VERSION.SDK_INT >= 34) {
            if (onBackAnimationCallback == null) {
                onBackAnimationCallback = new OnBackAnimationCallback() {
                    private AnimationNotificationsLocker locker = new AnimationNotificationsLocker();
                    private boolean locked;

                    private boolean started = false;
                    private boolean invoked = false;

                    @Override
                    public void onBackInvoked() {
                        invoked = true;
                        if (locked) {
                            locker.unlock();
                            locked = false;
                        }

                        if (!onBackPressed(true))
                            return;
                        if (actionBarLayout != null) {
                            actionBarLayout.onBackInvoked();
                        } else {
                            onBackPressed();
                        }
                    }

                    @Override
                    public void onBackStarted(@NonNull BackEvent backEvent) {
                        started = true;
                        invoked = false;
                        predictiveBackStarted = false;
                    }

                    private void onBackStartedInternal(BackEvent backEvent) {
                        if (!onBackPressed(false)) return;
                        if (actionBarLayout != null) {
                            boolean started = actionBarLayout.onBackStarted(backEvent.getTouchX(), backEvent.getTouchY());
                            if (started && !locked) {
                                locker.lock();
                                locked = true;
                            }
                        }
                    }

                    private static final float LAZY_START = 0.015f;
                    private boolean predictiveBackStarted;

                    @Override
                    public void onBackProgressed(@NonNull BackEvent backEvent) {
                        if (started && invoked) return;

                        final float progress = backEvent.getProgress();
                        if (!predictiveBackStarted && progress > LAZY_START) {
                            predictiveBackStarted = true;
                            onBackStartedInternal(backEvent);
                        }

                        final float fixedProgress = Math.max(0, progress - LAZY_START) / (1 - LAZY_START);

                        if (actionBarLayout != null) {
                            actionBarLayout.onBackProgress(fixedProgress);
                        }
                    }

                    @Override
                    public void onBackCancelled() {
                        started = false;
                        invoked = false;
                        if (locked) {
                            locker.unlock();
                            locked = false;
                        }

                        if (actionBarLayout != null) {
                            actionBarLayout.onBackCancelled();
                        }
                    }
                };
            }
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                    (OnBackAnimationCallback) onBackAnimationCallback
            );
        } else if (Build.VERSION.SDK_INT >= 33) {
            if (onBackInvokedCallback == null) {
                onBackInvokedCallback = new OnBackInvokedCallback() {
                    @Override
                    public void onBackInvoked() {
                        if (!onBackPressed(true))
                            return;
                        if (actionBarLayout != null) {
                            actionBarLayout.onBackInvoked();
                        } else {
                            onBackPressed();
                        }
                    }
                };
            }
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                    (OnBackInvokedCallback) onBackInvokedCallback
            );
        }

        // The session lives in cookies, so what to open with cannot be decided synchronously. When
        // the shared jar may hold a session the real tab shell is presented at once and loads
        // itself when the session lands; a link is only *read* here, never opened before the gate.
        AppContainer container = NativeDo.container(this);
        if (savedInstanceState == null) {
            // A browser-authorization return completes the login itself; a linux.do link is the
            // reader saying what to open, read before the session is answered so the answer can
            // act on it.
            if (BrowserAuthLoginController.Companion.isAuthRedirect(getIntent().getData())) {
                // Anonymous startup clears the pending browser nonce. Let the return consume
                // it first, and only run the ordinary gate if the return did not sign us in.
                observeSession(container);
                handleBrowserAuthRedirect(getIntent().getData(), true);
                return;
            }
            readIntent(getIntent());
        } else {
            restoreNavigation(savedInstanceState);
        }
        // The launch's own gate answers once; this observer is what carries a later recovery (a
        // retry from the home, a verification) back to this shell, so a held link still opens.
        observeSession(container);
        startSessionGate(container);
    }

    private void startSessionGate(AppContainer container) {
        if (actionBarLayout.getFragmentStack().isEmpty() && (container.getCookieJar().hasAuthenticatedCookies()
                || container.getDeviceKeyStore().isKeyModeEnabled())) {
            presentRootForRestore();
        }
        int generation = gateGeneration;
        SessionStarter.INSTANCE.start(container, state -> {
            if (generation == gateGeneration && !(state instanceof AppSessionState.Restoring)) {
                onSessionResolved(state);
            }
            return kotlin.Unit.INSTANCE;
        });
    }

    /**
     * A linux.do topic link opened while the app is already up. The reader asked for a topic, so it
     * is pushed on top of whatever they were reading, the same as a row tap from a feed - but only
     * once the gate has said the reader is signed in. While the gate is still asking, or while the
     * login page is up, the link is only kept as the pending route: the login page's completion
     * opens it, so a link that arrives during login is not lost and is not shown before the reader
     * may see it.
     */
    @Override
    protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (BrowserAuthLoginController.Companion.isAuthRedirect(intent.getData())) {
            handleBrowserAuthRedirect(intent.getData(), false);
            return;
        }
        if (!readIntent(intent)) return;
        restoredChannel = null;
        if (sessionAuthenticated) openPendingTopic();
    }

    /**
     * The browser login's outcome as the screen's own Bulletin. It waits a frame past the session
     * gate, which may have just replaced the stack, so it lands on the screen the reader now sees.
     */
    private void showLoginBulletin(boolean success) {
        AndroidUtilities.runOnUIThread(() -> {
            BaseFragment last = actionBarLayout == null ? null : actionBarLayout.getLastFragment();
            if (destroyed || !org.telegram.ui.Components.BulletinFactory.canShowBulletin(last)) {
                return;
            }
            org.telegram.ui.Components.BulletinFactory factory = org.telegram.ui.Components.BulletinFactory.of(last);
            if (success) {
                factory.createSuccessBulletin("浏览器授权登录成功").show();
            } else {
                factory.createErrorBulletin("浏览器授权登录失败，请重试").show();
            }
        }, 300);
    }

    /**
     * A browser-authorization login returning through {@code discourse://auth_redirect}: the
     * controller opens the sealed payload, exchanges the one-time password for a cookie
     * session and commits it through the coordinator. A stale return (a cold-start replay of
     * an old link) is ignored silently; a real failure leaves the login page up.
     */
    private void handleBrowserAuthRedirect(android.net.Uri uri, boolean coldStart) {
        AppContainer container = NativeDo.container(this);
        int generation = gateGeneration;
        container.getBrowserAuthLoginController().handleRedirectAsync(uri, result -> {
            if (destroyed || generation != gateGeneration) {
                return kotlin.Unit.INSTANCE;
            }
            AppSessionState state = container.getSessionCoordinator().getSessionState().getValue();
            if (result instanceof BrowserAuthLoginController.Result.Success
                    && state instanceof AppSessionState.Authenticated
                    && ((BrowserAuthLoginController.Result.Success) result).getUsername()
                        .equals(((AppSessionState.Authenticated) state).getUsername())) {
                if (!completeExternalLoginIfGated()) {
                    gateGeneration++;
                    onSessionResolved(state);
                }
                showLoginBulletin(true);
            } else {
                if (result instanceof BrowserAuthLoginController.Result.Failed) {
                    showLoginBulletin(false);
                }
                if (coldStart) {
                    startSessionGate(container);
                }
            }
            return kotlin.Unit.INSTANCE;
        });
    }

    /**
     * Holds what another app shared, or the page of the site a VIEW intent names: a topic by its
     * number and floor, read by the app's own Discourse URL rule, and any other page the app has a
     * screen for by its address. Anything else is left alone.
     */
    private boolean readIntent(android.content.Intent intent) {
        if (intent == null) return false;
        SharedContent shared = SharedContent.from(this, intent);
        String reader = null;
        String url = shared == null ? intent.getDataString() : null;
        String baseUrl = NativeDo.container(this).getBaseUrl();
        if (SystemNotifications.ACTION_OPEN.equals(intent.getAction())) {
            reader = intent.getStringExtra(SystemNotifications.EXTRA_READER);
            if (reader == null || reader.isEmpty()) return false;
            if (url != null) {
                okhttp3.HttpUrl resolved = io.github.baba983.nativedo.core.web.WebUrlUtilsKt.resolveSameOrigin(url, baseUrl);
                if (resolved == null) return false;
                url = resolved.toString();
            }
        } else if (shared == null && !Intent.ACTION_VIEW.equals(intent.getAction())) {
            return false;
        }
        io.github.baba983.nativedo.core.web.DiscourseTopicLink link =
                io.github.baba983.nativedo.core.web.DiscourseLinks.topicLink(url, baseUrl);
        if (shared == null && reader == null && link == null && SiteLinks.screenFor(url, baseUrl) == null) {
            return false;
        }
        // Only the latest valid request survives the gate, including its recipient.
        pendingShare = shared;
        pendingReader = reader;
        pendingLink = link == null ? url : null;
        pendingTopicId = link == null ? 0 : link.getTopicId();
        pendingFloor = link == null ? 0 : link.getFloor();
        return true;
    }

    /**
     * The shell's strip lives in {@link NativeDoMainTabsActivity}, so the states that used to hide
     * this activity's own strip - the home search opening, the browser's minimized pages taking
     * the bottom bar - are forwarded to the host fragment that owns it. A screen pushed from a
     * page covers the strip, and the login page leaves no host on the stack, so neither needs a
     * flag here.
     */
    public void setSearchOpen(boolean open) {
        if (actionBarLayout == null) {
            return;
        }
        for (BaseFragment stacked : actionBarLayout.getFragmentStack()) {
            if (stacked instanceof NativeDoMainTabsActivity) {
                ((NativeDoMainTabsActivity) stacked).setSearchOpen(open);
            }
        }
    }

    /** Whether upstream's browser has a minimized page; its strip occupies the bottom bar then. */
    private boolean browserTabsExpanded() {
        BottomSheetTabs browserTabs = actionBarLayout == null ? null : actionBarLayout.getBottomSheetTabs();
        return browserTabs != null && !browserTabs.getTabs().isEmpty();
    }

    /** The strip yields to the browser's minimized pages through the host fragment's own state. */
    private void updateBrowserTabs() {
        if (actionBarLayout == null) {
            return;
        }
        boolean expanded = browserTabsExpanded();
        for (BaseFragment stacked : actionBarLayout.getFragmentStack()) {
            if (stacked instanceof NativeDoMainTabsActivity) {
                ((NativeDoMainTabsActivity) stacked).setBrowserTabsExpanded(expanded);
            }
        }
    }

    private void updateSystemBarColors() {
        // While the reveal is running upstream keeps the system-bar colours from before the switch;
        // recomputing them here would paint the bars in the new theme before the circle reaches
        // them. The reveal itself resets the flag and calls this again when it ends.
        if (isNavigationBarColorFrozen) {
            return;
        }
        updateSystemBarColors(true, true, true);
    }

    /**
     * LaunchActivity's {@code checkSystemBarColors} (1115-1185), for the two bars this shell owns.
     * {@code useCurrentFragment} is upstream's own flag: when false the navigation bar takes the
     * window's default gray instead of the top fragment's colour - the notifications the screens
     * post carry it.
     */
    private void updateSystemBarColors(boolean useCurrentFragment, boolean checkStatusBar, boolean checkNavigationBar) {
        if (actionBarLayout == null || drawerLayoutContainer == null || contentView == null) {
            return;
        }
        BaseFragment fragment = actionBarLayout.getLastFragment();
        if (fragment != null && (fragment.isRemovingFromStack() || fragment.isInPreviewMode())) {
            List<BaseFragment> stack = actionBarLayout.getFragmentStack();
            fragment = stack.size() > 1 ? stack.get(stack.size() - 2) : null;
        }
        if (checkStatusBar) {
            // Upstream's own answer (1120-1146): the top fragment decides, unless a sheet over it
            // owns the bar (the article viewer says whether its page is light); with no fragment at
            // all the tint follows the theme's action-bar colour.
            boolean enable;
            if (fragment != null) {
                enable = fragment.isLightStatusBar();
                if (fragment.getParentLayout() instanceof ActionBarLayout) {
                    ActionBarLayout layout = (ActionBarLayout) fragment.getParentLayout();
                    BaseFragment sheetFragment = layout.getSheetFragment(false);
                    if (sheetFragment != null && sheetFragment.getLastSheet() != null) {
                        BaseFragment.AttachedSheet sheet = sheetFragment.getLastSheet();
                        if (sheet.isShown()) {
                            enable = sheet.isAttachedLightStatusBar();
                        }
                    } else if (fragment.sheetsStack != null && !fragment.sheetsStack.isEmpty()) {
                        BaseFragment.AttachedSheet sheet =
                                fragment.sheetsStack.get(fragment.sheetsStack.size() - 1);
                        if (sheet.isShown()) {
                            enable = sheet.isAttachedLightStatusBar();
                        }
                    }
                }
            } else {
                enable = ColorUtils.calculateLuminance(
                        Theme.getColor(Theme.key_actionBarDefault, null, true)) > 0.7f;
            }
            AndroidUtilities.setLightStatusBar(this, enable);
        }
        if (checkNavigationBar) {
            int navigationColor = fragment != null && useCurrentFragment
                    ? fragment.getNavigationBarColor()
                    : Theme.getColor(Theme.key_windowBackgroundGray);
            // A sheet above the screen (the in-app browser is one) owns the bar color; upstream's
            // own checkSystemBarColors carries the same rule.
            navigationColor = sheetNavigationBarColor(fragment, navigationColor);
            BaseFragment sheetFragment = actionBarLayout.getSheetFragment(false);
            if (sheetFragment != null) {
                navigationColor = sheetNavigationBarColor(sheetFragment, navigationColor);
            }
            drawerLayoutContainer.setInternalNavigationBarColor(navigationColor);
            BottomSheetTabs browserTabs = actionBarLayout.getBottomSheetTabs();
            if (browserTabs != null) {
                browserTabs.setNavigationBarColor(navigationColor);
            }
            AndroidUtilities.setLightNavigationBar(this,
                    AndroidUtilities.computePerceivedBrightness(navigationColor) >= 0.721f);
        }
        contentView.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        // The tab strip belongs to the root fragment, and a theme change has to reach it even while
        // a screen that fragment pushed (the appearance page) is on top: every host in the stack is
        // told, not only the last fragment.
        for (BaseFragment stacked : actionBarLayout.getFragmentStack()) {
            if (stacked instanceof NativeDoMainTabsActivity) {
                ((NativeDoMainTabsActivity) stacked).updateColors();
            }
        }
    }

    private int sheetNavigationBarColor(BaseFragment fragment, int color) {
        if (fragment == null || fragment.sheetsStack == null) {
            return color;
        }
        for (BaseFragment.AttachedSheet sheet : fragment.sheetsStack) {
            if (sheet.attachedToParent()) {
                color = sheet.getNavigationBarColor(color);
            }
        }
        return color;
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.needCheckSystemBarColors) {
            // LaunchActivity:7555-7558. The screens post their ask with the flag: true means the
            // navigation bar takes the fragment's own colour, false the window's default gray.
            if (!isNavigationBarColorFrozen) {
                updateSystemBarColors(args.length > 0 && (boolean) args[0], true, true);
            }
            return;
        }
        if (id == NotificationCenter.didSetNewTheme) {
            // LaunchActivity:7330-7350: a theme change recolours the bars, but the circular reveal
            // freezes the navigation bar and a running transition owns the screen for now.
            boolean checkNavigationBarColor = args.length > 1 && (boolean) args[1];
            if (checkNavigationBarColor && !isNavigationBarColorFrozen
                    && !actionBarLayout.isTransitionAnimationInProgress()) {
                updateSystemBarColors(args.length > 2 && (boolean) args[2], true, true);
            }
            return;
        }
        if (id != NotificationCenter.needSetDayNightTheme) {
            return;
        }
        Theme.ThemeInfo theme = (Theme.ThemeInfo) args[0];
        boolean nightTheme = (Boolean) args[1];
        int[] pos = args.length > 2 ? (int[]) args[2] : null;
        int accentId = args.length > 3 ? (Integer) args[3] : -1;
        boolean toDark = args.length > 4 && args[4] != null && (Boolean) args[4];
        Runnable calcInBackgroundEnd = args.length > 7 ? (Runnable) args[7] : null;

        // The menu's own switch carries the icon's centre; upstream's handler turns that into a
        // circular reveal of the new theme, and the per-view colour animation is skipped for it
        // (`instant`) because the reveal is what the reader sees. A switch that arrives while a
        // reveal is still running is applied without one of its own. Every switch reaches here
        // with a position: upstream's theme cells and accent views pass the view they start from.
        boolean instant = false;
        if (pos != null && themeSwitchImageView.getVisibility() != View.VISIBLE) {
            try {
                int w = drawerLayoutContainer.getMeasuredWidth();
                int h = drawerLayoutContainer.getMeasuredHeight();
                isNavigationBarColorFrozen = true;
                invalidateCachedViews(drawerLayoutContainer);

                Bitmap bitmap = null;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    bitmap = AndroidUtilities.getBitmapFromWindow(getWindow());
                }
                if (bitmap == null) {
                    bitmap = AndroidUtilities.snapshotView(drawerLayoutContainer);
                }
                contentView.removeView(themeSwitchImageView);
                themeSwitchImageView = new ImageView(this);
                if (toDark) {
                    contentView.addView(themeSwitchImageView, 0, LayoutHelper.createFrame(
                            LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
                } else {
                    contentView.addView(themeSwitchImageView, 1, LayoutHelper.createFrame(
                            LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
                }
                themeSwitchImageView.setImageBitmap(bitmap);
                themeSwitchImageView.setVisibility(View.VISIBLE);
                float finalRadius = (float) Math.max(
                        Math.sqrt((w - pos[0]) * (w - pos[0]) + (h - pos[1]) * (h - pos[1])),
                        Math.sqrt(pos[0] * pos[0] + (h - pos[1]) * (h - pos[1])));
                float finalRadius2 = (float) Math.max(
                        Math.sqrt((w - pos[0]) * (w - pos[0]) + pos[1] * pos[1]),
                        Math.sqrt(pos[0] * pos[0] + pos[1] * pos[1]));
                finalRadius = Math.max(finalRadius, finalRadius2);
                Animator anim = ViewAnimationUtils.createCircularReveal(
                        toDark ? drawerLayoutContainer : themeSwitchImageView, pos[0], pos[1],
                        toDark ? 0 : finalRadius, toDark ? finalRadius : 0);
                anim.setDuration(400);
                anim.setInterpolator(Easings.easeInOutQuad);
                anim.addListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        drawerLayoutContainer.invalidate();
                        themeSwitchImageView.invalidate();
                        themeSwitchImageView.setImageDrawable(null);
                        themeSwitchImageView.setVisibility(View.GONE);
                        DialogsActivity.switchingTheme = false;
                    }
                });
                // Upstream holds the system-bar colours through the reveal and sets them once the
                // circle has passed the navigation bar; the same delay and constant here.
                AndroidUtilities.runOnUIThread(() -> {
                    if (isNavigationBarColorFrozen) {
                        isNavigationBarColorFrozen = false;
                        updateSystemBarColors();
                    }
                }, toDark ? (h - pos[1]) / AndroidUtilities.dp(2.25f) : 50);
                anim.start();
                instant = true;
            } catch (Throwable e) {
                FileLog.e(e);
                try {
                    themeSwitchImageView.setImageDrawable(null);
                    contentView.removeView(themeSwitchImageView);
                    DialogsActivity.switchingTheme = false;
                } catch (Exception e2) {
                    FileLog.e(e2);
                }
                isNavigationBarColorFrozen = false;
            }
        } else if (pos == null) {
            DialogsActivity.switchingTheme = false;
        }

        if (accentId != -1) {
            theme.setCurrentAccentId(accentId);
            Theme.saveThemeAccents(theme, true, false, true, false);
        }
        // Theme's save=true also saves to a Telegram account. Keep only the local preference
        // read by its startup loader, and use its public local-only application path.
        Theme.applyTheme(theme, false, nightTheme);
        if (!nightTheme) {
            getSharedPreferences("mainconfig", MODE_PRIVATE).edit().putString("theme", theme.getKey()).apply();
        }
        INavigationLayout.ThemeAnimationSettings settings = new INavigationLayout.ThemeAnimationSettings(
                theme, accentId, nightTheme, instant);
        settings.applyTheme = settings.applyTrulyTheme = false;
        settings.animationProgress = progress -> updateSystemBarColors();
        settings.afterAnimationRunnable = () -> {
            DialogsActivity.switchingTheme = false;
            updateSystemBarColors();
        };
        actionBarLayout.animateThemedValues(settings, null);
        if (calcInBackgroundEnd != null) {
            calcInBackgroundEnd.run();
        }
        updateSystemBarColors();
        // Upstream's own theme path recolours in place: the host fragment returns theme
        // descriptions that reach its pages (ViewPagerActivity.getThemeDescriptions, 241-250),
        // and each mounted page repaints itself. No view is rebuilt, so the strip, the feed and
        // the reader's place in it survive the switch - only their colours change under the
        // reveal. The fragments below a pushed screen are still cleared by upstream's own
        // animation (ActionBarLayout.animateThemedValues), which is what makes a screen pushed
        // from the home come back in the new theme.
    }

    /**
     * The recursive invalidation upstream's handler runs before a reveal snapshot, so no view with
     * a cached hardware layer keeps drawing the old theme while the circle grows.
     */
    private void invalidateCachedViews(View parent) {
        if (parent.getLayerType() != View.LAYER_TYPE_NONE) {
            parent.invalidate();
        }
        if (parent instanceof ViewGroup) {
            ViewGroup viewGroup = (ViewGroup) parent;
            for (int i = 0; i < viewGroup.getChildCount(); i++) {
                invalidateCachedViews(viewGroup.getChildAt(i));
            }
        }
    }

    @Override
    protected void onDestroy() {
        // The gate's answer may still be on its way; from here on it lands on a dead shell.
        destroyed = true;
        finishWebRequest(null, false);
        stopSessionObservation();
        // LaunchActivity:6856-6861. The shell count is decremented first, so the shared viewers
        // are released only when this was the last one: a configuration change's replacement
        // activity owns them now, and clearing them here would take the replacement's window and
        // its in-app browser with it. The host registration is per activity, so this instance
        // clears exactly its own and a newer instance's host survives even when this one dies
        // last.
        activeInstanceCount--;
        NativeDoHooks.clearBrowserHost(this, browserHost);
        if (activeInstanceCount == 0) {
            releaseSharedViewers();
        }
        // makeSheet creates independent viewers outside both the singleton and fragment stack.
        // release() removes them from activeSheets; minimized tabs already left it. Check the
        // current attachment, not the context captured before a tab moved to another window.
        for (ArticleViewer viewer : new ArrayList<>(ArticleViewer.activeSheets)) {
            if (viewer.sheet.fragment != null && viewer.sheet.fragment.getParentActivity() == this) {
                viewer.sheet.dismissInstant();
            }
        }
        NotificationCenter.getGlobalInstance().removeObserver(this, NotificationCenter.needSetDayNightTheme);
        NotificationCenter.getGlobalInstance().removeObserver(this, NotificationCenter.needCheckSystemBarColors);
        NotificationCenter.getGlobalInstance().removeObserver(this, NotificationCenter.didSetNewTheme);
        // LaunchActivity:6886-6894. (Upstream's API-33 branch tests the wrong field at 6891 - the
        // plain callback is the one registered there - so this unregisters the one it registered.)
        if (Build.VERSION.SDK_INT >= 34) {
            if (onBackAnimationCallback instanceof OnBackAnimationCallback) {
                getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback((OnBackAnimationCallback) onBackAnimationCallback);
            }
        } else if (Build.VERSION.SDK_INT >= 33) {
            if (onBackInvokedCallback instanceof OnBackInvokedCallback) {
                getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback((OnBackInvokedCallback) onBackInvokedCallback);
            }
        }
        // LaunchActivity:6897-6898. Upstream tells every screen on the stack it is gone before the
        // activity finishes; that is where a screen releases what it subscribed to (the tab host's
        // message-bus handle, for one). The fragments are not AndroidX fragments, so the framework
        // will not do it for them.
        clearFragments();
        super.onDestroy();
    }

    /**
     * LaunchActivity.clearFragments (1265-1280): each screen is told it is destroyed, then the
     * layout's stack is emptied. The layout's stack is the live list (see the constructor's
     * {@code setFragmentStack}), the same one upstream clears, so the removal needs no animation and
     * no second {@code onFragmentDestroy} through the pop path.
     */
    private void clearFragments() {
        if (actionBarLayout == null) {
            return;
        }
        List<BaseFragment> stack = actionBarLayout.getFragmentStack();
        for (BaseFragment fragment : new ArrayList<>(stack)) {
            fragment.onFragmentDestroy();
        }
        stack.clear();
    }

    /**
     * LaunchActivity.onDestroyStaticResources (6884-6945), for the viewers this client can open: a
     * {@link PhotoViewer} (a post's full-screen image), an {@link ArticleViewer} (the in-app browser)
     * and a {@link ContentPreviewViewer} each hold a window and global observers, and none of them
     * should outlive the last activity that could show them.
     */
    private void releaseSharedViewers() {
        if (PhotoViewer.hasInstance()) {
            PhotoViewer.getInstance().destroyPhotoViewer();
        }
        if (ArticleViewer.hasInstance()) {
            ArticleViewer.getInstance().destroyArticleViewer();
        }
        if (ContentPreviewViewer.hasInstance()) {
            ContentPreviewViewer.getInstance().destroy();
        }
    }

    // Unlike LaunchActivity's process-wide broadcast, a picker must never answer a second tab.
    private boolean currentPage(WebView view) {
        if (destroyed || view == null || !view.isAttachedToWindow() || browserHost == null) return false;
        BaseFragment top = browserHost.getSafeLastFragment();
        if (top == null || !(top.getParentLayout() instanceof ActionBarLayout layout)) return false;
        BaseFragment fragment = layout.getSheetFragment(false);
        if (fragment == null || !(fragment.getLastSheet() instanceof ArticleViewer.Sheet)) return false;
        ArticleViewer.Sheet sheet = (ArticleViewer.Sheet) fragment.getLastSheet();
        return sheet.isShown() && sheet.getArticleViewer().getLastWebView() == view;
    }

    @Override
    public void chooseWebFiles(WebView source, ValueCallback<Uri[]> result, WebChromeClient.FileChooserParams params) {
        if (webFiles != null || webGrant != null || !currentPage(source)) {
            result.onReceiveValue(null);
            return;
        }
        requestingPage = source;
        requestingUrl = source.getUrl();
        webFiles = result;
        try {
            Intent intent = params.createIntent();
            multipleFiles = params.getMode() == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE;
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multipleFiles);
            startActivityForResult(intent, WEB_PICK);
        } catch (RuntimeException unavailable) {
            finishWebRequest(null, false);
        }
    }

    @Override
    public boolean blockWebPermission(WebView source, PermissionRequest request) {
        Uri origin = request.getOrigin();
        Uri page = source.getUrl() == null ? Uri.EMPTY : Uri.parse(source.getUrl());
        String[] resources = request.getResources();
        boolean supported = resources.length == 1 || resources.length == 2;
        for (String resource : resources) {
            supported &= PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resource)
                    || PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(resource);
        }
        // Telegram labels its prompt with the top page. Never show that label for an iframe
        // from a different origin, or transfer the prompt to a newly navigated document.
        if (!supported || webGrant != null || !currentPage(source) || !"https".equals(page.getScheme())
                || !"https".equals(origin.getScheme()) || page.getHost() == null
                || !page.getHost().equalsIgnoreCase(origin.getHost())
                || (page.getPort() == -1 ? 443 : page.getPort()) != (origin.getPort() == -1 ? 443 : origin.getPort())) {
            request.deny();
            return true;
        }
        webPrompt = new java.lang.ref.WeakReference<>(request);
        promptPage = new java.lang.ref.WeakReference<>(source);
        return false;
    }

    @Override
    public void cancelWebPermission(PermissionRequest request) {
        if (webPrompt.get() != request) return;
        webPrompt.clear();
        promptPage.clear();
        if (webGrant != null) webGrant = ignored -> {};
    }

    @Override
    public void requestWebPermissions(WebView source, String[] permissions, Consumer<Boolean> result) {
        // The site's own Telegram permission dialog has already been accepted. Never add a
        // device permission just because a web page asks for it.
        if (webFiles != null || webGrant != null || !currentPage(source) || promptPage.get() != source
                || webPrompt.get() == null || !android.webkit.URLUtil.isHttpsUrl(source.getUrl())) {
            result.accept(false);
            return;
        }
        boolean granted = true;
        for (String permission : permissions) {
            if (!android.Manifest.permission.RECORD_AUDIO.equals(permission) && !android.Manifest.permission.CAMERA.equals(permission)) {
                result.accept(false);
                return;
            }
            granted &= checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED;
        }
        if (granted) {
            result.accept(true);
            return;
        }
        requestingPage = source;
        requestingUrl = source.getUrl();
        webGrant = result;
        try {
            requestPermissions(permissions, WEB_GRANT);
        } catch (RuntimeException denied) {
            finishWebRequest(null, false);
        }
    }

    @Override
    public void invalidateWebRequests(WebView source) {
        // Reserve the request code until Android returns, even for a reload of the same URL.
        if (source == promptPage.get()) promptPage.clear();
        if (source == requestingPage) requestingPage = null;
    }

    private void finishWebRequest(Uri[] files, boolean granted) {
        boolean valid = currentPage(requestingPage) && java.util.Objects.equals(requestingUrl, requestingPage.getUrl());
        ValueCallback<Uri[]> picker = webFiles;
        Consumer<Boolean> grant = webGrant;
        requestingPage = null;
        requestingUrl = null;
        webFiles = null;
        webGrant = null;
        if (picker != null) picker.onReceiveValue(valid ? files : null);
        if (grant != null) grant.accept(valid && granted);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == WEB_GRANT) {
            if (webGrant != null) {
                boolean allowed = permissions.length > 0 && grantResults.length == permissions.length;
                for (int result : grantResults) allowed &= result == android.content.pm.PackageManager.PERMISSION_GRANTED;
                finishWebRequest(null, allowed);
            }
            return;
        }
        // LaunchActivity forwards to the top fragment; ViewPagerActivity forwards to its active tab.
        BaseFragment fragment = actionBarLayout == null ? null : actionBarLayout.getLastFragment();
        if (fragment != null) {
            fragment.onRequestPermissionsResultFragment(requestCode, permissions, grantResults);
        }
    }

    /**
     * The app going to the background is an app-wide fact, and a screen that counts reading time has
     * to know it: upstream's fragments are not AndroidX fragments and are only told what the layout
     * is told, so the activity forwards its own lifecycle the way Telegram's shell does.
     */
    /**
     * Android 12+: the splash waits for the N to finish drawing itself, then zooms through it while
     * fading out, so the app is revealed behind the mark instead of the splash just vanishing.
     */
    @android.annotation.TargetApi(31)
    private void playSplashExit(android.window.SplashScreenView splash) {
        long wait = 0;
        java.time.Instant start = splash.getIconAnimationStart();
        java.time.Duration length = splash.getIconAnimationDuration();
        if (start != null && length != null) {
            wait = Math.max(0, start.toEpochMilli() + length.toMillis() - System.currentTimeMillis());
        }
        View icon = splash.getIconView();
        if (icon != null) {
            icon.animate().scaleX(8f).scaleY(8f).setStartDelay(wait).setDuration(450)
                    .setInterpolator(new android.view.animation.AccelerateInterpolator(1.6f)).start();
        }
        splash.animate().alpha(0f).setStartDelay(wait + 150).setDuration(300)
                .withEndAction(splash::remove).start();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Re-registering here is what makes the shell in front own the context-less hooks: a
        // second instance created over this one registers on its own create, and this one takes
        // the host back when it is resumed again.
        if (browserHost != null) {
            NativeDoHooks.setBrowserHost(this, browserHost);
        }
        // LaunchActivity:6977-6983: the app-wide "in front" flag the viewers read, and the heavy
        // drawing gate that goes with it, follow the shell's resume.
        NotificationCenter.getGlobalInstance()
                .postNotificationName(NotificationCenter.startAllHeavyOperations, 4096);
        ApplicationLoader.mainInterfacePaused = false;
        // LaunchActivity:7260. Recheck missed MediaStore updates without creating a gallery.
        MediaController.checkGallery();
        if (Theme.selectedAutoNightType == Theme.AUTO_NIGHT_TYPE_SYSTEM
                || Theme.selectedAutoNightType == Theme.AUTO_NIGHT_TYPE_SCHEDULED) {
            Theme.checkAutoNightThemeConditions();
        }
        // LaunchActivity re-checks a schedule from its minute tick; the shell has none, so the
        // switch time is also caught while the app stays open.
        AndroidUtilities.cancelRunOnUIThread(autoNightTick);
        AndroidUtilities.runOnUIThread(autoNightTick, 60_000);
        if (actionBarLayout != null) {
            actionBarLayout.onResume();
            updateSystemBarColors();
        }
        // LaunchActivity:7016-7018. An open PhotoViewer is told the app is in front again: its
        // video seeks back to where it was and its paint view, if any, resumes.
        if (ownsPhotoViewer() && PhotoViewer.getInstance().isVisible()) {
            PhotoViewer.getInstance().onResume();
        }
        // At most once a day, a release newer than this build is offered over the screen in front.
        if (io.github.baba983.nativedo.update.AppUpdates.enabled) {
            okhttp3.OkHttpClient client = NativeDo.container(this).getRoutes().getTransport();
            io.github.baba983.nativedo.update.AppUpdates.checkDaily(this, client, info -> {
                BaseFragment top = actionBarLayout == null ? null : actionBarLayout.getLastFragment();
                if (top != null && !isFinishing()) {
                    io.github.baba983.nativedo.update.UpdateDialogs.show(top, info, client);
                }
            });
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        // LaunchActivity:6732-6733. PhotoViewer's video controls ask this flag before they hide,
        // and the theme's ambient sensor asks it before it reacts; a value stuck at its default
        // true would leave the controls on screen and the sensor deaf.
        NotificationCenter.getGlobalInstance()
                .postNotificationName(NotificationCenter.stopAllHeavyOperations, 4096);
        ApplicationLoader.mainInterfacePaused = true;
        AndroidUtilities.cancelRunOnUIThread(autoNightTick);
        if (actionBarLayout != null) {
            actionBarLayout.onPause();
        }
        // LaunchActivity:6764-6766. A PhotoViewer left open as the app leaves the front closes a
        // live gesture and drops its looping; without this it keeps playing behind the next app.
        if (ownsPhotoViewer() && PhotoViewer.getInstance().isVisible()) {
            PhotoViewer.getInstance().onPause();
        }
    }

    /**
     * Upstream's activity handles the same configuration set (the manifest keeps this activity
     * across them), and a rotation must reach the layout math: {@code checkDisplaySize} refreshes
     * density, display size, refresh rate and the touch slop, {@code resetTabletFlag} lets the
     * tablet decision be remade. The system auto-night watch is the other winner of a uiMode
     * change (LaunchActivity:7117-7160).
     */
    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        AndroidUtilities.checkDisplaySize(this, newConfig);
        AndroidUtilities.setPreferredMaxRefreshRate(getWindow());
        super.onConfigurationChanged(newConfig);
        AndroidUtilities.resetTabletFlag();
        if (Theme.selectedAutoNightType == Theme.AUTO_NIGHT_TYPE_SYSTEM) {
            Theme.checkAutoNightThemeConditions();
        }
    }

    /** LaunchActivity:7147-7152. Upstream's fragments ask this before they lay out a split. */
    @Override
    public void onMultiWindowModeChanged(boolean isInMultiWindowMode) {
        AndroidUtilities.isInMultiwindow = isInMultiWindowMode;
        super.onMultiWindowModeChanged(isInMultiWindowMode);
    }

    /** LaunchActivity:8353-8357: the layout passes the low-memory hint to its fragments. */
    @Override
    public void onLowMemory() {
        super.onLowMemory();
        if (actionBarLayout != null) {
            actionBarLayout.onLowMemory();
        }
    }

    private boolean ownsPhotoViewer() {
        return PhotoViewer.hasInstance() && PhotoViewer.getInstance().getParentActivity() == this;
    }

    // Browser has one process-wide connection. Prefer the last started window, falling back
    // to the previous one if it is still visible. Never bind twice while a connection is pending.
    private static void syncCustomTabs() {
        startedShells.removeIf(ref -> ref.get() == null);
        NativeDoActivity next = !startedShells.isEmpty() && NativeDoHooks.useCustomTabs(false)
                ? startedShells.get(startedShells.size() - 1).get() : null;
        NativeDoActivity previous = tabsOwner.get();
        if (previous == next) return;
        if (previous != null) Browser.unbindCustomTabsService(previous);
        tabsOwner = new WeakReference<>(next);
        if (next != null) Browser.bindCustomTabsService(next);
    }

    /**
     * The message bus belongs to the app, not to a screen: the host is the one place that knows
     * whether the app is in front, so it is the one that tells the session. The session itself
     * follows sign-in and sign-out, so a logged-out app has nothing polling.
     */
    @Override
    protected void onStart() {
        super.onStart();
        startedShells.add(new WeakReference<>(this));
        LinkOpenSettings.INSTANCE.setModeChanged(NativeDoActivity::syncCustomTabs);
        syncCustomTabs();
        NativeDo.container(this).getMessageBusSession().onForeground();
        io.github.baba983.nativedo.notifications.SystemNotifications.onForeground();
        NativeDo.container(this).getBrowserClearanceRefresher().onForeground();
        // Upstream's daily cache and log cleanup runs from LaunchActivity, which this app replaces.
        io.github.baba983.nativedo.settings.StorageJanitor.onForeground(this);
        offerCrashReport();
    }

    /**
     * After a crash, the next launch asks once whether to report it: the redacted report goes to
     * GitHub's bug template in the browser, or to the clipboard, and nothing is sent by itself.
     * The question is asked once per crash whatever the answer; 设置 → 诊断 keeps the report.
     */
    private void offerCrashReport() {
        String report = io.github.baba983.nativedo.diagnostics.CrashReports.takePending(this);
        if (report == null) {
            return;
        }
        getWindow().getDecorView().post(() -> {
            if (isFinishing() || destroyed) {
                return;
            }
            new org.telegram.ui.ActionBar.AlertDialog.Builder(this)
                    .setTitle("应用上次异常退出")
                    .setMessage("可以把这次闪退反馈给我们。报告只含应用版本、系统版本和出错的代码位置，网址、用户名、邮箱、IP 与 Cookie 已经脱敏；提交前你可以在 GitHub 上看到全部内容。")
                    .setPositiveButton("去反馈", (dialog, which) -> openCrashIssue(report))
                    .setNeutralButton("复制报告", (dialog, which) -> copyCrashReport(report))
                    .setNegativeButton("忽略", null)
                    .create().show();
        });
    }

    private void copyCrashReport(String report) {
        // The session gate can still be replacing the first fragment when the prompt closes.
        org.telegram.ui.Components.BulletinFactory factory = org.telegram.ui.Components.BulletinFactory.of(contentView, null);
        if (AndroidUtilities.addToClipboard(report)) {
            factory.createCopyBulletin("闪退报告已复制").show();
        } else {
            factory.createErrorBulletin("无法复制闪退报告，请在设置 → 诊断中重试").show();
        }
    }

    /** GitHub's new-issue page in the system browser, where the reader is signed in to GitHub. */
    private void openCrashIssue(String report) {
        try {
            startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse(io.github.baba983.nativedo.diagnostics.CrashReports.issueUrl(report))));
        } catch (Exception e) {
            copyCrashReport(report);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        startedShells.removeIf(ref -> ref.get() == this);
        syncCustomTabs();
        if (startedShells.isEmpty()) LinkOpenSettings.INSTANCE.setModeChanged(null);
        if (ownsPhotoViewer()) {
            PhotoViewer.getInstance().onStop();
        }
        NativeDo.container(this).getMessageBusSession().onBackground();
        io.github.baba983.nativedo.notifications.SystemNotifications.onBackground(this);
        // No foreground service keeps audio alive behind other apps; the strip resumes it on return.
        io.github.baba983.nativedo.topic.SiteAudio.onBackground();
        NativeDo.container(this).getBrowserClearanceRefresher().onBackground();
    }

    /**
     * Upstream's fragments ask the system for a result through the layout, so the layout's host has
     * to hand the answer back: the top screen is the one that asked.
     */
    @Override
    protected void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == WEB_PICK) {
            if (webFiles == null) return;
            ArrayList<Uri> files = new ArrayList<>();
            if (resultCode == RESULT_OK && data != null) {
                android.content.ClipData clip = data.getClipData();
                if (clip == null) files.add(data.getData());
                else for (int i = 0; i < clip.getItemCount(); i++) files.add(clip.getItemAt(i).getUri());
            }
            for (Uri file : files) {
                if (file == null || !"content".equals(file.getScheme()) || file.getAuthority() == null
                        || file.getAuthority().startsWith(getPackageName())) {
                    finishWebRequest(null, false);
                    return;
                }
            }
            finishWebRequest(files.isEmpty() || (!multipleFiles && files.size() > 1) ? null : files.toArray(new Uri[0]), false);
            return;
        }
        java.util.List<BaseFragment> stack = actionBarLayout.getFragmentStack();
        if (!stack.isEmpty()) {
            stack.get(stack.size() - 1).onActivityResultFragment(requestCode, resultCode, data);
        }
    }

    /** Presents the tab shell as the root, replacing whatever was there. */
    private void presentRoot() {
        if (actionBarLayout == null) {
            return;
        }
        actionBarLayout.removeAllFragments();
        presentForCertain(NativeDoMainTabsActivity.forTab(restoredTabPosition));
        // Consumed: a later root (after a sign-out and sign-in) starts on the first tab.
        restoredTabPosition = 0;
    }

    /**
     * Presents the root before the session has answered, at the tab a recreation named. Added
     * without an animation: there is no previous screen to travel from, and the layout must not be
     * left mid-transition when the answer arrives in the same turn.
     */
    private void presentRootForRestore() {
        if (actionBarLayout == null) {
            return;
        }
        actionBarLayout.addFragmentToStack(NativeDoMainTabsActivity.forTab(restoredTabPosition));
        // Consumed: a later root starts on the first tab.
        restoredTabPosition = 0;
    }

    /**
     * The session gate's answer. The root may already be up ({@link #presentRootForRestore}): a
     * confirmed reader opens the held link over it; a recoverable expiry keeps the root and lets its
     * home show the recovery state; a session the site never had falls through to the login page.
     */
    private void onSessionResolved(AppSessionState state) {
        // The answer may outlive the shell (a network round-trip across a configuration change), or
        // arrive after the reader signed out and withdrew the gate: dropped either way.
        if (destroyed || signedOutByReader) {
            return;
        }
        String stateName = state == null ? "null" : state.getClass().getSimpleName();
        Bundle channel = restoredChannel;
        restoredChannel = null;
        if (state instanceof AppSessionState.Authenticated reader) {
            sessionAuthenticated = true;
            // The home loads itself from the session it observes; only the link this launch held
            // is opened here, once, over the root that is already up. The root is only
            // pre-presented when the jar looked signed-in at launch, which a key-mode session
            // (no cookies at all) never satisfies - an empty stack here must still present it,
            // and a login page still showing as root must still swap to it.
            if (actionBarLayout != null && actionBarLayout.getFragmentStack().isEmpty()) {
                FileLog.e("session gate: state=" + stateName + " stack empty, presenting root");
                presentRootForRestore();
            } else if (actionBarLayout != null && !actionBarLayout.getFragmentStack().isEmpty()
                    && actionBarLayout.getFragmentStack().get(0) instanceof LoginWebViewFragment) {
                FileLog.e("session gate: state=" + stateName + " login page is root, swapping to root");
                showRootOrPendingTopic();
            }
            if (channel != null && reader.getFreshness() == SessionFreshness.Verified
                    && reader.getUsername().equals(channel.getString("reader"))
                    && NativeDo.container(this).getBaseUrl().equals(channel.getString("site"))
                    && actionBarLayout != null && actionBarLayout.getLastFragment() instanceof NativeDoMainTabsActivity) {
                presentForCertain(new ChatChannelFragment(channel));
            }
            openPendingTopic();
        } else if (state instanceof AppSessionState.Expired
                && isRecoverable((AppSessionState.Expired) state)) {
            // Recovery/verification, not a logout: the root stays and its home offers the explicit
            // SessionUi action (challenge page, or a retry). A link stays pending - private content
            // is never opened on a session that has not been confirmed.
            sessionAuthenticated = false;
            if (actionBarLayout != null && actionBarLayout.getFragmentStack().isEmpty()) {
                FileLog.e("session gate: state=" + stateName + " stack empty, presenting root for recovery");
                presentRootForRestore();
            }
        } else {
            // A session the site never had, or one it has proven gone (or whose cookies are
            // missing): the login page is where the reader establishes one.
            sessionAuthenticated = false;
            presentLogin();
        }
        FileLog.e("session gate: state=" + stateName + " top=" + gateTopName());
    }

    private String gateTopName() {
        if (actionBarLayout == null) {
            return "no-layout";
        }
        BaseFragment top = actionBarLayout.getLastFragment();
        return top == null ? "empty" : top.getClass().getSimpleName();
    }

    /** Whether an expired session can be recovered in place - a challenge or a transient failure. */
    private static boolean isRecoverable(AppSessionState.Expired expired) {
        SessionExpiredReason reason = expired.getReason();
        return reason == SessionExpiredReason.RecoveryFailed
                || reason == SessionExpiredReason.ChallengeRequired;
    }

    /**
     * Watches the session for this shell's whole life. A recovery the launch's own gate did not ask
     * for (a retry from the home, a verification) lands here, so a VIEW link stays pending only
     * until the reader is confirmed rather than forever.
     */
    private void observeSession(AppContainer container) {
        stopSessionObservation();
        sessionObserver = SessionUi.observe(container, state -> {
            onSessionObserved(state);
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
     * A session value. It keeps the gate's mark current - a recovery makes the reader signed in
     * even though the launch's own gate already answered, and a lost session makes a VIEW link
     * pending again - then opens the link this launch is holding, once the root is in front.
     */
    private void onSessionObserved(AppSessionState state) {
        if (destroyed || signedOutByReader) {
            return;
        }
        sessionAuthenticated = state instanceof AppSessionState.Authenticated;
        // A later recovery (a retry, a verification, a key probe) landing on an empty stack
        // must still put the root up; the launch gate only answers once.
        if (sessionAuthenticated && actionBarLayout != null
                && actionBarLayout.getFragmentStack().isEmpty()) {
            FileLog.e("session gate: observed Authenticated with empty stack, presenting root");
            presentRootForRestore();
        }
        NativeDo.container(this).getBrowserClearanceRefresher().onSessionChanged(
                state instanceof AppSessionState.Authenticated);
        tryOpenPendingTopic();
    }

    /**
     * Opens the topic this launch has held, once the reader is confirmed and the root is the screen
     * in front. A recovery WebView may still be running its close animation, and {@code
     * presentFragment} refuses while a transition runs; the fragment-stack callback reports when it
     * is done, so the wait is on the navigation lifecycle rather than a guessed delay.
     */
    private void tryOpenPendingTopic() {
        if (destroyed || !sessionAuthenticated || !hasPendingLink() || actionBarLayout == null) {
            return;
        }
        if (actionBarLayout.checkTransitionAnimation()) {
            return;
        }
        if (!(actionBarLayout.getLastFragment() instanceof NativeDoMainTabsActivity)) {
            return;
        }
        openPendingTopic();
    }

    /**
     * A login that completed outside the WebView gate (the device-code flow) while the gate
     * page is the root: the same root swap the WebView login's own callback performs.
     * Returns false when the gate is not showing, so the caller just pops back to whatever
     * screen opened it (the settings device-login entry while already signed in).
     */
    public boolean completeExternalLoginIfGated() {
        if (destroyed || actionBarLayout == null) {
            return false;
        }
        java.util.List<BaseFragment> stack = actionBarLayout.getFragmentStack();
        if (stack.isEmpty() || !(stack.get(0) instanceof LoginWebViewFragment)) {
            return false;
        }
        gateGeneration++;
        signedOutByReader = false;
        sessionAuthenticated = true;
        showRootOrPendingTopic();
        return true;
    }

    /**
     * The login page, for a session the site never had. Its own completion makes the reader signed
     * in: the root is presented (a first launch has none) and the held link opens over it.
     */
    private void presentLogin() {
        if (actionBarLayout == null) {
            return;
        }
        // A rejected restore may already have pre-presented the tab shell. The gate must
        // replace it, not leave it reachable with Back or hide the login root from callbacks.
        actionBarLayout.removeAllFragments();
        int generation = gateGeneration;
        LoginWebViewFragment login = new LoginWebViewFragment(() -> {
            if (generation == gateGeneration) {
                completeExternalLoginIfGated();
            }
        });
        presentForCertain(login);
    }

    /**
     * Opens a screen nobody can ask for a second time: a root, or the screen a link held. The
     * layout refuses a screen while another is still opening or closing - a login can finish while
     * its own page slides in - so a refused one is put on the stack without its animation.
     */
    private void presentForCertain(BaseFragment fragment) {
        if (!actionBarLayout.presentFragment(fragment, false)) {
            FileLog.e("present refused, adding without animation: " + fragment.getClass().getSimpleName()
                    + " over " + gateTopName());
            actionBarLayout.addFragmentToStack(fragment);
        }
    }

    /**
     * The roots first, then the topic a link asked for on top of them, so back returns to the feed
     * rather than leaving the app. A plain launch has no pending link and just shows the feed.
     */
    private void showRootOrPendingTopic() {
        if (!hasPendingLink()) {
            presentRoot();
            return;
        }
        // A link wants two screens at once: the feed, so back returns to it, and the topic over it.
        // Presenting both in the same turn drops the second - the first transition is still running
        // and presentFragment refuses while one is - so the feed goes on the stack without an
        // animation and the topic is presented over it.
        actionBarLayout.removeAllFragments();
        actionBarLayout.addFragmentToStack(NativeDoMainTabsActivity.forTab(restoredTabPosition));
        restoredTabPosition = 0;
        openPendingTopic();
    }

    private boolean hasPendingLink() {
        return pendingTopicId != 0 || pendingLink != null || pendingShare != null || pendingReader != null;
    }

    /** Asks what the shared content is for; the form it goes to keeps the draft it already holds. */
    private void offerShared(SharedContent shared) {
        BaseFragment front = actionBarLayout == null ? null : actionBarLayout.getLastFragment();
        if (front == null) {
            return;
        }
        front.showDialog(new org.telegram.ui.ActionBar.AlertDialog.Builder(this)
                .setTitle("分享到 linux.do")
                .setItems(new CharSequence[]{"发新帖", "写私信"}, (dialog, which) -> present(
                        (which == 0 ? io.github.baba983.nativedo.topic.NewTopicFragment.create()
                                : io.github.baba983.nativedo.topic.NewTopicFragment.privateMessage(null))
                                .withShared(shared)))
                .setNegativeButton("取消", null)
                .create());
    }

    private void openPendingTopic() {
        if (pendingReader != null) {
            AppContainer container = NativeDo.container(this);
            AppSessionState state = container.getSessionCoordinator().getSessionState().getValue();
            // Offline reading can use a snapshot. Keep the notification pending until the site
            // identifies the reader through a native check or the same-origin login page.
            if (!(state instanceof AppSessionState.Authenticated reader)
                    || reader.getFreshness() == SessionFreshness.Cached) return;
            boolean matches = pendingReader.equals(reader.getUsername());
            pendingReader = null;
            if (!matches || (pendingLink == null && pendingTopicId == 0)) {
                pendingLink = null;
                pendingTopicId = 0;
                presentForCertain(MessageCenterFragment.create(MessageCenterFragment.PAGE_NOTIFICATIONS));
                return;
            }
        }
        if (pendingShare != null) {
            SharedContent shared = pendingShare;
            pendingShare = null;
            offerShared(shared);
            return;
        }
        if (pendingLink != null) {
            String url = pendingLink;
            pendingLink = null;
            BaseFragment screen = SiteLinks.screenFor(url, NativeDo.container(this).getBaseUrl());
            if (screen != null) {
                presentForCertain(screen);
            } else {
                SiteLinks.openWebPage(this, url);
            }
            return;
        }
        long topicId = pendingTopicId;
        if (topicId == 0) {
            return;
        }
        pendingTopicId = 0;
        Integer floor = pendingFloor > 0 ? pendingFloor : null;
        pendingFloor = 0;
        // A link that names the topic already on top is not a second screen: a link re-delivered to
        // {@link #onNewIntent}, and a recreation that has already restored the topic, must not stack
        // a duplicate of the screen the reader is reading. A cold start, and the login completion
        // that follows it, reach here with the tab host on top, so they still open the topic.
        if (isTopicOnTop(topicId, floor)) {
            return;
        }
        presentForCertain(io.github.baba983.nativedo.topic.TopicFragment.forFloor(topicId, null, floor));
    }

    /** Whether the screen on top is the given topic at the same floor (no floor means the topic's). */
    private boolean isTopicOnTop(long topicId, Integer floor) {
        if (actionBarLayout == null) {
            return false;
        }
        java.util.List<BaseFragment> stack = actionBarLayout.getFragmentStack();
        if (stack.isEmpty()) {
            return false;
        }
        BaseFragment top = stack.get(stack.size() - 1);
        if (!(top instanceof io.github.baba983.nativedo.topic.TopicFragment)) {
            return false;
        }
        Bundle args = top.getArguments();
        if (args == null || args.getLong("topic_id", 0) != topicId) {
            return false;
        }
        int onTopFloor = args.getInt("floor", 0);
        int wantedFloor = floor == null ? 0 : floor;
        return onTopFloor == wantedFloor;
    }

    /** Read navigation now; the session gate decides whether to present it. */
    private void restoreNavigation(Bundle state) {
        int tab = state.getInt(STATE_TAB, 0);
        restoredTabPosition = tab >= 0 ? tab : 0;
        Bundle notification = state.getBundle(STATE_NOTIFICATION);
        if (notification != null) {
            String reader = notification.getString("reader");
            if (reader == null || reader.isEmpty()
                    || !NativeDo.container(this).getBaseUrl().equals(notification.getString("site"))) return;
            pendingReader = reader;
            pendingLink = notification.getString("link");
            pendingTopicId = notification.getLong(STATE_TOPIC_ID, 0);
            pendingFloor = notification.getInt(STATE_TOPIC_FLOOR, 0);
            return;
        }
        restoredChannel = state.getBundle(STATE_CHANNEL);
        long topicId = state.getLong(STATE_TOPIC_ID, 0);
        if (topicId > 0) {
            pendingTopicId = topicId;
            pendingFloor = state.getInt(STATE_TOPIC_FLOOR, 0);
        }
    }

    /** Save navigation only, never a conversation's contents or an in-flight write. */
    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (actionBarLayout == null) {
            return;
        }
        List<BaseFragment> stack = actionBarLayout.getFragmentStack();
        for (BaseFragment fragment : stack) {
            if (fragment instanceof NativeDoMainTabsActivity) {
                outState.putInt(STATE_TAB, ((NativeDoMainTabsActivity) fragment).getSelectedTabPosition());
            }
        }
        // A waiting tap supersedes the visible stack. Never restore its target as an unguarded topic.
        if (pendingReader != null) {
            Bundle notification = new Bundle();
            notification.putString("site", NativeDo.container(this).getBaseUrl());
            notification.putString("reader", pendingReader);
            notification.putString("link", pendingLink);
            notification.putLong(STATE_TOPIC_ID, pendingTopicId);
            notification.putInt(STATE_TOPIC_FLOOR, pendingFloor);
            outState.putBundle(STATE_NOTIFICATION, notification);
            return;
        }
        // A channel opened from a topic wins over the topic underneath, and vice versa.
        for (int index = stack.size() - 1; index >= 0; index--) {
            BaseFragment fragment = stack.get(index);
            if (fragment.isInPreviewMode()) continue;
            if (fragment instanceof ChatChannelFragment) {
                Bundle channel = new Bundle();
                fragment.saveSelfArgs(channel);
                if (!channel.isEmpty()) outState.putBundle(STATE_CHANNEL, channel);
                if (index == stack.size() - 1) return;
                break;
            }
            if (fragment instanceof io.github.baba983.nativedo.topic.TopicFragment) {
                Bundle args = fragment.getArguments();
                if (args != null) {
                    long topicId = args.getLong("topic_id", 0);
                    if (topicId > 0) {
                        outState.putLong(STATE_TOPIC_ID, topicId);
                        int floor = currentReadingFloor(topicId, args.getInt("floor", 0));
                        if (floor > 0) {
                            outState.putInt(STATE_TOPIC_FLOOR, floor);
                        }
                    }
                }
                break;
            }
        }
        BaseFragment last = stack.isEmpty() ? null : stack.get(stack.size() - 1);
        if (last != null) {
            last.saveSelfArgs(outState);
        }
    }

    /**
     * The floor the reader is on now. The fragment's arguments only carry the floor the screen was
     * *opened* at - a feed row's post number, a link's floor - which a reader who has since scrolled
     * past is no longer on; restoring from it would send them back down a thread they had already
     * read. The device's own read position for the topic is the current floor (the same position the
     * topic screen resumes from when it is opened without one), so it wins; the opening floor is
     * only the fallback for a topic that has no stored position yet.
     *
     * <p>The stored position is per reader (its key is the base URL, the username and the topic), so
     * it is read only while a signed-in identity exists; an anonymous shell has no position of its
     * own and keeps the opening floor.</p>
     */
    private int currentReadingFloor(long topicId, int openedAtFloor) {
        AppContainer container = NativeDo.container(this);
        io.github.baba983.nativedo.core.session.SessionSnapshot snapshot = container.getSessionStore().snapshot();
        if (snapshot == null || snapshot.getUsername() == null || snapshot.getUsername().isEmpty()) {
            return openedAtFloor;
        }
        io.github.baba983.nativedo.feature.topic.data.TopicReadPositionKey key =
                new io.github.baba983.nativedo.feature.topic.data.TopicReadPositionKey(
                        container.getBaseUrl(), snapshot.getUsername(), topicId);
        return Math.max(openedAtFloor, container.getTopicReadPositionStore().load(key));
    }

    /**
     * The reader signed out. The session is gone, so every screen built on it is gone too: the
     * login page replaces the stack, and the tab shell comes back once there is a reader again.
     */
    public void signedOut() {
        if (actionBarLayout == null) {
            return;
        }
        // The reader is gone, so the gate's mark goes with the session: a VIEW link that arrives
        // while the login page is up must stay pending, not open private content (onNewIntent).
        sessionAuthenticated = false;
        // A gate answer still in flight belongs to the session the reader just closed; it is stale
        // and must not re-open the gate (see onSessionResolved).
        signedOutByReader = true;
        gateGeneration++;
        presentLogin();
    }

    /** Pushes a screen on top of the current one; back returns to it. */
    public void present(BaseFragment fragment) {
        actionBarLayout.presentFragment(fragment, false);
    }

    /**
     * A short note on whatever screen is in front, for the outcome of a write whose own screen the
     * reader has left.
     */
    public void showNote(int iconRawId, String text) {
        BaseFragment front = isFinishing() || isDestroyed() || actionBarLayout == null
                ? null : actionBarLayout.getSafeLastFragment();
        if (front == null || !org.telegram.ui.Components.BulletinFactory.canShowBulletin(front)) {
            return;
        }
        org.telegram.ui.Components.BulletinFactory.of(front)
                .createSimpleBulletin(iconRawId, text, true).show();
    }

    /** Replaces the current screen, for a step that must not stay in the back stack. */
    public void replace(BaseFragment fragment) {
        actionBarLayout.presentFragment(fragment, true);
    }

    /**
     * Back on the activity goes through the same consumers upstream's {@code LaunchActivity}
     * consults, then the layout: it is the layout that pops a fragment, closes a sheet or animates
     * the predictive-back gesture to its end (LaunchActivity:8300-8320).
     */
    @Override
    public void onBackPressed() {
        if (!onBackPressed(true)) {
            return;
        }
        if (actionBarLayout != null) {
            actionBarLayout.onBackPressed();
        } else {
            super.onBackPressed();
        }
    }

    /**
     * Whether this back belongs to the layout at all, and - with {@code invoked} - the doing of it.
     * LaunchActivity:8322-8355, with the consumers this host actually has: the browser's minimized
     * tabs overlay takes the back first, then the full-screen viewers. {@code invoked == false} is
     * the gesture-start question ("would you consume this?"), so nothing may be dismissed then; a
     * viewer that answers false stops the page from starting its predictive-back shrink.
     */
    public boolean onBackPressed(boolean invoked) {
        if (browserTabsOverlay != null && browserTabsOverlay.isOpen) {
            if (invoked) browserTabsOverlay.onBackPressed();
            return false;
        }
        // Telegram-only consumers of upstream's list (passcode, secret media, the debug drawer)
        // are absent here; every viewer this client can show is asked, in upstream's own order
        // (ContentPreviewViewer, PhotoViewer, ArticleViewer).
        if (ContentPreviewViewer.hasInstance() && ContentPreviewViewer.getInstance().isVisible()) {
            if (invoked) ContentPreviewViewer.getInstance().closeWithMenu();
            return false;
        }
        if (ownsPhotoViewer() && PhotoViewer.getInstance().isVisible()) {
            if (invoked) PhotoViewer.getInstance().closePhoto(true, false);
            return false;
        }
        if (ArticleViewer.hasInstance() && ArticleViewer.getInstance().isVisible()) {
            if (invoked) ArticleViewer.getInstance().close(true, false);
            return false;
        }
        return true;
    }

    /**
     * The way upstream's non-tablet branch leaves the app (LaunchActivity:8694-8714): closing the
     * last fragment is {@code finish()}, not an empty layout. The back callback reaches this
     * through {@code ActionBarLayout.onBackInvoked() -> onBackPressed() -> closeLastFragment()},
     * so at the root the gesture hands the back to the system's own finish - and the system's
     * back-to-home animation - instead of a pop this shell has nothing to reveal behind.
     */
    @Override
    public boolean needCloseLastFragment(INavigationLayout layout) {
        if (layout.getFragmentStack().size() <= 1) {
            finish();
            return false;
        }
        return true;
    }
}
