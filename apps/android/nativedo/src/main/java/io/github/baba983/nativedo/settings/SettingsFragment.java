package io.github.baba983.nativedo.settings;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.graphics.Canvas;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.Insets;
import androidx.core.math.MathUtils;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.browser.Browser;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ActionBar.ThemeBind;
import org.telegram.ui.Cells.SettingsSearchCell;
import org.telegram.ui.Components.AlertsCreator;
import org.telegram.ui.Components.AvatarDrawable;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.CubicBezierInterpolator;
import org.telegram.ui.Components.IconBackgroundColors;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.ProfileGooeyView;
import org.telegram.ui.Components.SizeNotifierFrameLayout;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalFragment;
import org.telegram.ui.Components.UniversalRecyclerView;
import org.telegram.ui.DialogsActivity;
import org.telegram.ui.LiteModeSettingsActivity;
import org.telegram.ui.ProfileActivity.SearchAdapter.SearchResult;
import org.telegram.ui.SettingsActivity.SettingCell;
import org.telegram.ui.SettingsActivity.SuggestionCell;
import org.telegram.ui.web.AddressBarList;
import org.telegram.ui.web.BrowserHistory;
import org.telegram.utils.glass.BaseFragmentSimpleGlass;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;

import io.github.baba983.nativedo.app.NativeDo;
import io.github.baba983.nativedo.app.NativeDoActivity;
import io.github.baba983.nativedo.app.NativeDoMainTabsActivity;
import io.github.baba983.nativedo.app.SiteLinks;
import io.github.baba983.nativedo.auth.LoginWebViewFragment;
import io.github.baba983.nativedo.core.di.AppContainer;
import io.github.baba983.nativedo.core.network.DohSettings;
import io.github.baba983.nativedo.core.network.EdgeNodeSelector;
import io.github.baba983.nativedo.core.session.AppSessionState;
import io.github.baba983.nativedo.core.session.SessionSnapshot;
import io.github.baba983.nativedo.notifications.SystemNotifications;
import io.github.baba983.nativedo.profile.ProfileQrFragment;
import io.github.baba983.nativedo.sessionui.SessionUi;
import io.github.baba983.nativedo.sessionui.SessionUiState;
import io.github.baba983.nativedo.topic.DiscourseAvatars;
import io.github.baba983.nativedo.topic.DiscourseLoader;

/**
 * linux.do's settings: what the reader changes about the app, drawn the way upstream's own settings
 * screen draws itself.
 *
 * <p>Upstream's {@code SettingsActivity} cannot be this screen - its rows read Telegram's account,
 * suggestions, stars and attach-menu bots through {@code MessagesController} - but its skeleton can:
 * a {@code UniversalRecyclerView} with a custom avatar header on top
 * ({@code asCustomShadow(topView, 200 - 12)}), section headers, {@code SettingCell} rows with the
 * gradient icon squares from {@code IconBackgroundColors}, and a check row for the browser toggle
 * exactly as {@code WebBrowserSettings} writes it. Every existing entry is kept, regrouped the way
 * Telegram groups its settings.</p>
 */
public class SettingsFragment extends BaseFragment implements NativeDoMainTabsActivity.TabPage {

    private static final int ROW_THEME = 1;
    private static final int ROW_OPEN_IN_APP = 2;
    private static final int ROW_VERIFY = 4;
    private static final int ROW_DEVICE_LOGIN = 5;
    private static final int ROW_SIGN_OUT = 6;
    private static final int ROW_NOTIFICATIONS = 7;
    private static final int ROW_PRIVACY = 8;
    private static final int ROW_STORAGE = 9;
    private static final int ROW_POWER = 10;
    private static final int ROW_HELP_ABOUT = 11;
    private static final int ROW_HELP_FAQ = 12;
    private static final int ROW_HELP_TOS = 13;
    private static final int ROW_HELP_PRIVACY = 14;
    /** Signing in, offered in the account section whenever the session is not usable. */
    private static final int ROW_SIGN_IN = 15;
    /** The reader's private messages: the inbox, the sent box and the unread ones. */
    private static final int ROW_DIAGNOSTICS = 17;
    /** The DoH switch: encrypted DNS for the native stack, off until the reader turns it on. */
    private static final int ROW_DOH_ENABLED = 18;
    /** The DoH provider the switch resolves through. */
    private static final int ROW_DOH_PROVIDER = 19;
    /** The address-family preference when a node race passes on both families. */
    private static final int ROW_DOH_FAMILY = 20;
    /** The reader's own edge node entries, checked against Cloudflare's ranges before use. */
    private static final int ROW_DOH_CUSTOM = 21;
    /** Manual re-race of the pinned edge node. */
    private static final int ROW_DOH_RERACE = 22;
    /** Browser authorization login: approve in the reader's own signed-in browser. */
    private static final int ROW_BROWSER_LOGIN = 23;
    private static final int ROW_DOH_EDGE = 24;
    private static final int ROW_DOH_CLEAR = 25;
    private static final int ROW_DOH_CHECK = 26;
    private static final int ROW_CHECK_UPDATE = 27;
    private static final int ROW_HOME_FEED = 28;
    private static final int ROW_DEVICES = 29;
    private static final int ROW_SYSTEM_NOTIFICATIONS = 30;
    private static final int ROW_DEFAULT_LINKS = 31;
    private static final int ROW_LEADERBOARD = 32;
    private static final int ROW_CONNECT = 33;
    private static final int ROW_INVITE = 34;
    private static final int ROW_BROWSER_SETTINGS = 35;

    /** Upstream's header block: a 120dp avatar container and the two titles, 200dp minus the 12dp
     * the list adds above it ({@code SettingsActivity.fillItems}'s {@code asCustomShadow(topView,
     * 200 - 12)}). */
    private static final int HEADER_HEIGHT_DP = 200 - 12;

    private AppContainer container;
    private boolean hasMainTabs;
    private String username = "";
    private String displayName = "";
    private String avatarTemplate = "";
    /** The reader's trust level, once `/u/{username}.json` has answered; -1 until then. */
    private int trustLevel = -1;

    /** Whether the session is usable: the account section and the header read from this. */
    private boolean authenticated;
    /** The session value the screen last acted on, so a change can be told from a repeat. */
    private AppSessionState lastSessionState;
    /** The state the header shows while the session is not usable; null while authenticated. */
    private SessionUiState accountStateUi;
    /** The session-state observer; cancelled with the views and started again with the next ones. */
    private kotlinx.coroutines.Job sessionObserver;
    /**
     * Whether [createView]'s views are the live ones. The recovery WebView's completion callback can
     * fire after this screen's views are gone (a destroyed tab), and it must not dereference or
     * re-read onto them; the observer is dropped with the views for the same reason.
     */
    private boolean viewsAlive;
    private Object updateCheck;

    /**
     * The debug-only dev-tools section, or {@code null} in a release build (see {@link DebugTools}).
     * It is a field so the rows and their taps are built from one place.
     */
    private final DebugTools debugTools = DebugTools.load();

    private FrameLayout contentView;
    private UniversalRecyclerView listView;
    private ActionBarMenuItem searchItem;
    private String restoreQuery;
    private android.os.Parcelable restoreResults;
    private SessionUiState dismissedSuggestion;
    /** Upstream's fading band under the header, made from the fragment's own glass factory. */
    private View actionBarFadeView;
    private FrameLayout topView;
    private FrameLayout avatarContainer;
    private FrameLayout avatarTouchView;
    private ProfileGooeyView avatarGooey;
    private BackupImageView avatarView;
    private AvatarDrawable avatarDrawable;
    private float avatarHideCenterY;
    private float avatarHideScale;
    private float avatarHideShown = -1;
    private float avatarListY;
    private float avatarShownY;
    private float avatarHiddenY;
    private TextView titleView;
    private TextView subtitleView;
    private TextView versionView;
    private TLRPC.User avatarUser;

    private ValueAnimator actionBarVisibleAnimator;
    private boolean actionBarVisible;

    /**
     * The day/night switch recolours this page in place (its views are not rebuilt when the tab
     * host is the only fragment on the stack; see NativeDoActivity's theme handler): the rows are
     * built again the way {@code SettingsActivity} builds them, and the bar and its background
     * repaint.
     */
    private final org.telegram.messenger.NotificationCenter.NotificationCenterDelegate themeObserver =
            (id, account, args) -> {
                if (id != org.telegram.messenger.NotificationCenter.needSetDayNightTheme) {
                    return;
                }
                if (contentView != null) {
                    contentView.setBackgroundColor(getThemedColor(Theme.key_windowBackgroundGray));
                }
                if (searchItem != null) {
                    searchItem.updateColor();
                }
                if (listView != null && listView.adapter != null) {
                    listView.adapter.update(false);
                }
                if (actionBarFadeView != null) {
                    actionBarFadeView.invalidate();
                }
                if (simpleActionBar != null) {
                    simpleActionBar.updateColors();
                    simpleActionBar.invalidate();
                }
                if (fragmentView != null) {
                    fragmentView.invalidate();
                }
            };

    /** The tab host's strip height, added to the navigation bar's own so the last row clears both. */
    private int additionNavigationBarHeight;
    private boolean networkOnly;

    /** The tab host builds its pages with the bundle that says a strip is under them. */
    public SettingsFragment(Bundle args) {
        super(args);
    }

    public SettingsFragment() {
        super();
    }

    /** The network section on its own, for the login page, which is reached before any session. */
    public static SettingsFragment network() {
        Bundle args = new Bundle();
        args.putBoolean("network", true);
        return new SettingsFragment(args);
    }

    /**
     * Upstream's simple glass header, as its own settings screen uses it: the bar floats over the
     * list and fades its title in once the header scrolls under it.
     */
    @Override
    protected boolean useSimpleActionBar() {
        return true;
    }

    /** The page draws its own action-bar fade band; upstream's settings screen does the same. */
    @Override
    protected boolean useFadeDrawableForActionBar() {
        return false;
    }

    /** Upstream binds this list as the simple-glass capture source; without it the root View is null. */
    @Nullable
    @Override
    protected RecyclerListView getListViewForSimpleGlass() {
        return listView;
    }

    @Override
    protected View createView(Context context) {
        setHasOwnBackground(true);
        // The page's own strip location: its bar belongs to its screen, and the tab host's glass
        // strip floats over the pages, never under them.
        hasMainTabs = arguments != null && arguments.getBoolean("hasMainTabs", false);
        networkOnly = arguments != null && arguments.getBoolean("network", false);
        additionNavigationBarHeight = hasMainTabs ? AndroidUtilities.dp(DialogsActivity.MAIN_TABS_HEIGHT_WITH_MARGINS) : 0;
        // Bulletins anchor above the tab strip, not just the system navigation bar: the
        // fragment's own default delegate only knows the system inset, so a hint shown over
        // the root tab page would land behind the capsule.
        org.telegram.ui.Components.Bulletin.addDelegate(this, new org.telegram.ui.Components.Bulletin.Delegate() {
            @Override
            public int getBottomOffset(int tag) {
                return AndroidUtilities.navigationBarHeight + additionNavigationBarHeight;
            }
        });

        container = NativeDo.container(getParentActivity());
        // The account the header and the account section name, taken from the session before the
        // views are built; the observer keeps it truthful when the session changes while the tab is
        // open.
        lastSessionState = container.getSessionCoordinator().getSessionState().getValue();
        applySession(lastSessionState);

        // Upstream's settings action bar floats over the list and its title only appears once the
        // header scrolls under it (SettingsActivity.updateActionBarVisible). The tab page has no
        // back: the shell owns the root; a settings page presented on top of another screen keeps
        // the back arrow.
        updateProfileQrButton();
        simpleActionBar.setTitle(networkOnly ? "网络设置" : "设置");
        simpleActionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id != -1) {
                    return;
                }
                if (hasMainTabs && !username.isEmpty()) {
                    presentFragment(ProfileQrFragment.forProfile(
                            username, displayName, avatarTemplate, profileUrl()));
                } else if (!hasMainTabs && onBackPressed(true)) {
                    finishFragment();
                }
            }
        });
        simpleActionBar.setBackground(null);

        contentView = new SizeNotifierFrameLayout(context) {
            @Override
            protected void dispatchDraw(Canvas canvas) {
                updateAvatarHide();
                super.dispatchDraw(canvas);
                glassEngine.invalidate();
            }
        };
        contentView.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray));

        if (!networkOnly) {
            searchItem = simpleActionBar.createMenu().addItem(0,
                    org.telegram.messenger.R.drawable.outline_header_search, resourceProvider).setIsSearchField(true);
            searchItem.setSearchFieldHint("搜索设置");
            searchItem.setActionBarMenuItemSearchListener(new ActionBarMenuItem.ActionBarMenuItemSearchListener() {
                @Override
                public void onSearchExpand() {
                    updateProfileQrButton();
                    updateActionBarVisible(false, true);
                    if (LinkOpenSettings.INSTANCE.isInApp(getContext())) {
                        BrowserHistory.getHistory(loaded -> {
                            if (viewsAlive && simpleActionBar.isSearchFieldVisible()) listView.adapter.update(false);
                        });
                    }
                }

                @Override
                public void onSearchCollapse() {
                    updateProfileQrButton();
                    simpleActionBar.setSearchFieldText("");
                }

                @Override
                public void onTextChanged(EditText editText) {
                    if (!viewsAlive || editText != simpleActionBar.getSearchField()) return;
                    listView.stopScroll();
                    listView.adapter.update(false);
                    listView.layoutManager.scrollToPositionWithOffset(0, 0);
                }
            });
        }
        listView = new UniversalRecyclerView(this,
                (items, adapter) -> fillItems(items),
                (item, view, position, x, y) -> {
                    // A delayed tap on a recycled result must never fall through to the underlying action.
                    if (view instanceof SettingsSearchCell) {
                        if (item.object instanceof SearchResult) selectResult((SearchResult) item.object);
                    } else if (!simpleActionBar.isSearchFieldVisible() && !(item.object instanceof SearchResult)) {
                        onClick(item);
                    }
                },
                (item, view, position, x, y) -> false);
        listView.setSections();
        listView.setSectionsDrawBackground(true);
        listView.setCaptureSectionsDecoratorAllowed(true);
        // Upstream's own list starts under the status bar; the 12dp is what its header shadow item
        // is offset by. The simple glass sets the same padding again with the real insets.
        BaseFragmentSimpleGlass.setListViewParams(listView, 0, 0, AndroidUtilities.dp(12), additionNavigationBarHeight);
        listView.setClipToPadding(false);
        listView.setVerticalScrollBarEnabled(false);
        listView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                updateActionBarVisible(false, true);
                updateAvatarHide();
            }

            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    snapAvatarHide();
                } else if (newState == RecyclerView.SCROLL_STATE_DRAGGING && viewsAlive && simpleActionBar.isSearchFieldVisible()) {
                    AndroidUtilities.hideKeyboard(fragmentView);
                }
            }
        });
        contentView.addView(listView, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.FILL));

        // Upstream's own fading band under the glass bar (SettingsActivity's actionBarFadeView).
        actionBarFadeView = new View(context);
        actionBarFadeView.setBackground(getBaseSimpleGlass().createActionBarFadeDrawable(actionBarFadeView));
        contentView.addView(actionBarFadeView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 0, Gravity.TOP));
        contentView.addView(simpleActionBar, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP | Gravity.FILL_HORIZONTAL));

        buildHeader(context);
        // Upstream's version footer (SettingsActivity's versionView): the same 14dp gray line the
        // Telegram settings screen ends with, carrying this app's own version.
        versionView = new TextView(context);
        versionView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        versionView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText4));
        versionView.setPadding(AndroidUtilities.dp(21), AndroidUtilities.dp(10), AndroidUtilities.dp(21), AndroidUtilities.dp(10));
        versionView.setGravity(Gravity.CENTER);
        versionView.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector), Theme.RIPPLE_MASK_ALL));
        versionView.setText(appVersionName());
        // The adapter filled its list before the header existed (the list is built first, as
        // upstream builds it); this is the update that hands it the header, the way upstream
        // SettingsActivity re-runs its adapter at the end of createView.
        listView.adapter.update(false);

        ViewCompat.setOnApplyWindowInsetsListener(contentView, (view, insets) -> {
            final Insets systemInsets = AndroidUtilities.getDefaultWindowInsets(insets, false);
            updateActionBarFadeHeight(systemInsets.top);
            BaseFragmentSimpleGlass.setListViewParams(listView, systemInsets.top, systemInsets.bottom,
                    AndroidUtilities.dp(12), additionNavigationBarHeight);
            return WindowInsetsCompat.CONSUMED;
        });

        fragmentView = contentView;
        updateActionBarFadeHeight(mSystemInsets.top);
        updateActionBarVisible(true, false);
        ViewCompat.requestApplyInsets(contentView);
        org.telegram.messenger.NotificationCenter.getGlobalInstance().addObserver(
                themeObserver, org.telegram.messenger.NotificationCenter.needSetDayNightTheme);
        observeSession();
        viewsAlive = true;
        if (restoreQuery != null && searchItem != null) {
            simpleActionBar.openSearchField(false, false);
            simpleActionBar.setSearchFieldText(restoreQuery);
            if (restoreResults != null) listView.layoutManager.onRestoreInstanceState(restoreResults);
            restoreResults = null;
            restoreQuery = null;
        }
        return contentView;
    }

    /** Upstream's own height for the fade band: the status bar plus the bar row. */
    private void updateActionBarFadeHeight(int insetTop) {
        if (actionBarFadeView == null) {
            return;
        }
        final int height = insetTop + ActionBar.getCurrentActionBarHeight();
        final ViewGroup.LayoutParams params = actionBarFadeView.getLayoutParams();
        if (params.height != height) {
            params.height = height;
            actionBarFadeView.setLayoutParams(params);
        }
    }

    /** A second tap on the reader's tab: the list goes back to its top. */
    @Override
    public void onParentScrollToTop() {
        if (listView != null) {
            listView.smoothScrollToPosition(0);
        }
    }

    /**
     * The rows are read again whenever this page comes back to the front, the way upstream's own
     * settings pages re-run their adapters in {@code onResume}: a choice can also be flipped in a
     * hosted screen this page pushed (the appearance page's In-App Browser row writes the same
     * stored choice as the 链接 row here), and the row must not keep showing the old state.
     */
    @Override
    public void onResume() {
        super.onResume();
        if (listView != null && listView.adapter != null) {
            listView.adapter.update(true);
        }
    }

    @Override
    public void onPause() {
        updateCheck = null;
        AndroidUtilities.cancelRunOnUIThread(refreshDohStatus);
        super.onPause();
    }

    // ------------------------------------------------------------------ session state

    /**
     * The tab host rebuilds a page's views (a theme switch) without destroying the fragment: the
     * observer belongs to the views, so it is dropped here and started again from
     * {@link #createView}.
     */
    @Override
    public void clearViews() {
        if (searchItem != null && simpleActionBar.isSearchFieldVisible()) {
            restoreQuery = simpleActionBar.getSearchField().getText().toString();
            restoreResults = listView.layoutManager.onSaveInstanceState();
        }
        viewsAlive = false;
        updateCheck = null;
        searchItem = null;
        AndroidUtilities.cancelRunOnUIThread(refreshDohStatus);
        stopSessionObservation();
        super.clearViews();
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
     * A new session value. The first one for this view was already applied in {@link #createView},
     * so a repeated value changes nothing. A different one re-derives the account the header names
     * and re-reads its trust level: the rows are rebuilt so the account section never claims a
     * session that is gone, and an account that changed is not kept on screen.
     */
    private void onSessionState(AppSessionState state) {
        if (SessionUi.identity(lastSessionState).equals(SessionUi.identity(state))) {
            return;
        }
        lastSessionState = state;
        applySession(state);
        updateProfileQrButton();
        refreshHeader();
        if (authenticated) {
            fetchTrustLevel();
        }
        if (listView != null && listView.adapter != null) {
            listView.adapter.update(false);
        }
    }

    /**
     * The identity the header and the account section name, from the session's own snapshot. An
     * expired session may keep the last snapshot (the header still knows whose account it was), but
     * the account is no longer usable.
     */
    private void applySession(AppSessionState state) {
        SessionSnapshot snapshot = null;
        if (state instanceof AppSessionState.Authenticated) {
            snapshot = ((AppSessionState.Authenticated) state).getSnapshot();
        } else if (state instanceof AppSessionState.Expired) {
            snapshot = ((AppSessionState.Expired) state).getSnapshot();
        } else if (state instanceof AppSessionState.Restoring) {
            snapshot = ((AppSessionState.Restoring) state).getSnapshot();
        }
        authenticated = state instanceof AppSessionState.Authenticated;
        accountStateUi = SessionUi.stateFor(state);
        if (dismissedSuggestion != accountStateUi) dismissedSuggestion = null;
        username = snapshot != null && snapshot.getUsername() != null ? snapshot.getUsername() : "";
        displayName = snapshot != null && snapshot.getDisplayName() != null ? snapshot.getDisplayName() : "";
        avatarTemplate = snapshot != null && snapshot.getAvatarTemplate() != null ? snapshot.getAvatarTemplate() : "";
        username = authenticated ? username : "";
        displayName = authenticated ? displayName : "";
        avatarTemplate = authenticated ? avatarTemplate : "";
    }

    /** Re-derives the header's title, subtitle and picture from the account just applied. */
    private void refreshHeader() {
        if (titleView != null) {
            String title = authenticated
                    ? (displayName.isEmpty() ? username : displayName)
                    : "未登录";
            titleView.setText(title);
        }
        if (subtitleView != null) {
            subtitleView.setText(accountSubtitle());
        }
        if (container != null) {
            avatarUser = DiscourseAvatars.INSTANCE.user(
                    username, displayName, avatarTemplate, container.getBaseUrl());
        }
        if (avatarDrawable != null && avatarUser != null) {
            avatarDrawable.setInfo(avatarUser);
        }
        bindAvatar();
        if (authenticated) {
            fetchAvatar();
        }
    }

    /** Upstream's settings left button: the account's QR on the main tab, back on a pushed page. */
    private void updateProfileQrButton() {
        if (simpleActionBar == null) {
            return;
        }
        if (!hasMainTabs || simpleActionBar.isSearchFieldVisible()) {
            simpleActionBar.setBackButtonImage(org.telegram.messenger.R.drawable.ic_ab_back);
            simpleActionBar.setBackButtonContentDescription(
                    org.telegram.messenger.LocaleController.getString(
                            org.telegram.messenger.R.string.AccDescrGoBack));
        } else if (!username.isEmpty()) {
            simpleActionBar.setBackButtonImage(org.telegram.messenger.R.drawable.outline_header_qr_24);
            simpleActionBar.setBackButtonContentDescription(
                    org.telegram.messenger.LocaleController.getString(
                            org.telegram.messenger.R.string.QrCode));
        } else {
            simpleActionBar.setBackButtonDrawable(null);
        }
    }

    private String profileUrl() {
        String base = container == null ? "" : container.getBaseUrl().replaceAll("/+$", "");
        return base + "/u/" + username;
    }

    /**
     * A recovery/login completion ran: the observer will have applied the new session, but the
     * header is rebuilt here as well so the screen is truthful even before the next emission. A
     * completion that lands after this screen's views are gone changes nothing here - the observer
     * belonged to those views, and the next [createView] applies the session it finds.
     */
    private void onSessionRecovered() {
        if (!viewsAlive || container == null) {
            return;
        }
        lastSessionState = container.getSessionCoordinator().getSessionState().getValue();
        applySession(lastSessionState);
        refreshHeader();
        if (authenticated) {
            fetchTrustLevel();
        }
        if (listView != null && listView.adapter != null) {
            listView.adapter.update(true);
        }
    }

    /** The account section's login action, or the recovery action, behind one WebView. */
    private void openSessionWebView(boolean verification) {
        if (getParentActivity() == null) {
            return;
        }
        LoginWebViewFragment[] holder = new LoginWebViewFragment[1];
        holder[0] = new LoginWebViewFragment(() -> {
            holder[0].finishFragment();
            onSessionRecovered();
        }, verification);
        presentFragment(holder[0]);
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
     * Upstream's header, with its own constants: a 120dp container 23-12dp from the top, a 90dp
     * round picture 15dp into it, the 22sp bold title at 138.333-12dp and the 13sp subtitle at
     * 168-12dp ({@code SettingsActivity.createView}). Telegram's camera button, avatar progress
     * and version row have nothing behind them here and are left out.
     */
    private void buildHeader(Context context) {
        topView = new FrameLayout(context);

        // The list's own copy of the avatar's place: it takes the touches, scrolls with the header,
        // and is the anchor the gooey overlay follows.
        avatarTouchView = new FrameLayout(context);
        topView.addView(avatarTouchView, LayoutHelper.createFrame(
                120, 120, Gravity.CENTER_HORIZONTAL | Gravity.TOP, 0, 23 - 12, 0, 0));
        topView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> updateAvatarHide());

        avatarGooey = new ProfileGooeyView(context) {
            @Override
            public boolean dispatchTouchEvent(MotionEvent event) {
                return false;
            }
        };
        avatarContainer = new FrameLayout(context);
        avatarContainer.setPivotX(0);
        avatarContainer.setPivotY(0);
        avatarGooey.addView(avatarContainer, LayoutHelper.createFrame(
                90, 90, Gravity.TOP | Gravity.LEFT));

        avatarView = new BackupImageView(context);
        avatarView.setRoundRadius(AndroidUtilities.dp(90));
        avatarContainer.addView(avatarView, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        // Above the list, below the fading bar; the overlay itself never consumes touches.
        avatarGooey.setVisibility(networkOnly ? View.GONE : View.VISIBLE);
        contentView.addView(avatarGooey, contentView.indexOfChild(listView) + 1,
                LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        titleView = new TextView(context);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 22);
        titleView.setTypeface(AndroidUtilities.bold());
        titleView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        titleView.setGravity(Gravity.CENTER);
        titleView.setSingleLine();
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setText(authenticated ? (displayName.isEmpty() ? username : displayName) : "未登录");
        topView.addView(titleView, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT,
                Gravity.CENTER_HORIZONTAL | Gravity.TOP, 16, 138.333f - 12, 16, 0));

        subtitleView = new TextView(context);
        subtitleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        subtitleView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        subtitleView.setGravity(Gravity.CENTER);
        subtitleView.setSingleLine();
        subtitleView.setEllipsize(TextUtils.TruncateAt.END);
        subtitleView.setText(accountSubtitle());
        topView.addView(subtitleView, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT,
                Gravity.CENTER_HORIZONTAL | Gravity.TOP, 0, 168 - 12, 0, 0));

        avatarDrawable = new AvatarDrawable();
        avatarUser = DiscourseAvatars.INSTANCE.user(
                username, displayName, avatarTemplate, container.getBaseUrl());
        avatarDrawable.setInfo(avatarUser);
        bindAvatar();
        fetchAvatar();
        fetchTrustLevel();
    }

    /**
     * Moves the gooey avatar after its place in the list and hides it into the camera cutout while
     * the list scrolls it up, the way upstream's SettingsActivity does.
     */
    private void updateAvatarHide() {
        if (simpleActionBar == null || avatarGooey == null || avatarContainer == null || avatarTouchView == null) {
            return;
        }
        float y = avatarTouchView.getHeight() / 2f;
        float alpha = 1f;
        View view = avatarTouchView;
        while (view != null && view != fragmentView && view.getParent() instanceof View) {
            y += view.getY();
            alpha *= view.getAlpha();
            view = (View) view.getParent();
        }
        // Closing search can jump straight to a row with the header still off screen.
        if (simpleActionBar.isSearchFieldVisible() || view != fragmentView
                || !avatarTouchView.isAttachedToWindow() || avatarTouchView.getHeight() == 0) {
            if (avatarHideShown != 0) {
                avatarHideShown = 0;
                avatarGooey.setHideProgress(1f);
            }
            return;
        }
        final float shownY = y - getListItemTop(topView) + listView.getPaddingTop();
        final float hiddenY = avatarGooey.getHiddenAvatarCenterY(-AndroidUtilities.dp(16));
        final float shown = MathUtils.clamp((y - hiddenY) / Math.max(1, shownY - hiddenY), 0f, 1f);
        final float centerY = Math.max(y, hiddenY);
        avatarListY = y;
        avatarShownY = shownY;
        avatarHiddenY = hiddenY;

        final float size = AndroidUtilities.dp(90);
        final float scale = AndroidUtilities.lerp(
                AndroidUtilities.dp(avatarGooey.getHiddenAvatarSizeDp()), size, shown)
                / size * avatarTouchView.getScaleX();
        final float translationX = avatarGooey.getWidth() / 2f - size * scale / 2f;
        if (centerY == avatarHideCenterY && scale == avatarHideScale && shown == avatarHideShown
                && alpha == avatarGooey.getAlpha() && translationX == avatarContainer.getTranslationX()) {
            return;
        }
        avatarHideCenterY = centerY;
        avatarHideScale = scale;
        avatarHideShown = shown;
        avatarGooey.setAlpha(alpha);
        avatarContainer.setScaleX(scale);
        avatarContainer.setScaleY(scale);
        avatarContainer.setTranslationX(translationX);
        avatarContainer.setTranslationY(centerY - size * scale / 2f);
        avatarGooey.setHideProgress(1f - shown);
    }

    /** The list does not stop with the avatar half hidden: it scrolls on to the shown or hidden avatar. */
    private void snapAvatarHide() {
        if (!viewsAlive || simpleActionBar.isSearchFieldVisible() || avatarHideShown <= 0 || avatarHideShown >= 1) {
            return;
        }
        if (avatarHideShown >= 0.5f) {
            listView.smoothScrollBy(0, (int) -(avatarShownY - avatarListY),
                    CubicBezierInterpolator.EASE_OUT_QUINT);
        } else {
            listView.smoothScrollBy(0, (int) Math.ceil(avatarListY - avatarHiddenY),
                    CubicBezierInterpolator.EASE_OUT_QUINT);
        }
    }

    /** Top of the list item holding {@code view}, in the list. */
    private float getListItemTop(View view) {
        float top = 0;
        while (view != null && view != listView && view.getParent() instanceof View) {
            top += view.getY();
            view = (View) view.getParent();
        }
        return top;
    }

    /** Upstream's account header line: the username, plus the reader's trust level once known. */
    private String accountSubtitle() {
        if (!authenticated) {
            return shortStateLabel(accountStateUi);
        }
        if (username.isEmpty()) {
            return "";
        }
        String subtitle = "@" + username;
        if (trustLevel >= 0) {
            subtitle += " · 信任等级 " + trustLevel;
        }
        return subtitle;
    }

    /** A one-line label for the header while the session is not usable. */
    private static String shortStateLabel(SessionUiState state) {
        if (state == null) {
            return "";
        }
        switch (state) {
            case SignIn:
                return "未登录";
            case Expired:
                return "登录已失效";
            case Challenge:
                return "需要站点验证";
            case Retry:
            case Forbidden:
                return "暂时无法验证登录";
            case Restoring:
            default:
                return "正在同步登录状态";
        }
    }

    /**
     * The trust level is not in the session snapshot, so the reader's own profile payload is read
     * once for it. A failed read leaves the header as it was; the number is decoration, not state.
     */
    private void fetchTrustLevel() {
        if (container == null || !authenticated || username.isEmpty()) {
            return;
        }
        final String asked = username;
        SettingsLoader.INSTANCE.trustLevel(container, asked, level -> {
            if (!asked.equals(username)) {
                return kotlin.Unit.INSTANCE;
            }
            trustLevel = level;
            if (subtitleView != null) {
                subtitleView.setText(accountSubtitle());
            }
            return kotlin.Unit.INSTANCE;
        });
    }

    /** The header's picture once the site's bytes are on disk; the initials stand in until then. */
    private void bindAvatar() {
        if (avatarView == null || avatarUser == null) {
            return;
        }
        ImageLocation avatar = DiscourseAvatars.INSTANCE.imageLocation(avatarUser);
        if (avatar != null) {
            avatarView.setImage(avatar, "90_90", avatarDrawable, avatarUser);
        } else {
            avatarView.setImageDrawable(avatarDrawable);
        }
    }

    private void fetchAvatar() {
        String url = DiscourseAvatars.INSTANCE.url(avatarTemplate, container.getBaseUrl(),
                DiscourseAvatars.DEFAULT_SIZE);
        if (url != null && avatarUser != null && !DiscourseAvatars.INSTANCE.isCached(avatarUser)) {
            DiscourseLoader.INSTANCE.cacheAvatar(container, url, avatarUser, () -> {
                bindAvatar();
                return kotlin.Unit.INSTANCE;
            });
        }
    }

    /**
     * Upstream's cells and gradient icons, grouped into appearance, site preferences,
     * personal items, account and help. Telegram-only account controls are not exposed.
     */
    private void fillItems(ArrayList<UItem> items) {
        // A theme switch rebuilds this list while the screen sits under another one, detached
        // from the activity; the local choices are read from the application's preferences then.
        Context context = getContext() != null ? getContext() : ApplicationLoader.applicationContext;
        if (networkOnly) {
            items.add(UItem.asSpace(ActionBar.getCurrentActionBarHeight()));
            fillNetworkItems(items, context);
            items.add(UItem.asShadow("DoH 不一定能修好登录网页，因为网页由系统 WebView 加载。仍打不开时，请开启系统代理，"
                    + "或返回后改用“浏览器授权登录”。"));
            return;
        }
        if (searchItem == null) return; // The detached adapter may still receive a theme refresh.
        if (simpleActionBar.isSearchFieldVisible()) {
            items.add(UItem.asSpace(ActionBar.getCurrentActionBarHeight()));
            String query = simpleActionBar.getSearchField().getText().toString().trim().toLowerCase(Locale.ROOT);
            ArrayList<UItem> rows = new ArrayList<>();
            fillSettingsRows(rows, context);
            addSearchResults(items, rows, query);
            return;
        }
        items.add(UItem.asCustomShadow(topView, HEADER_HEIGHT_DP));
        addSessionSuggestion(items);
        fillSettingsRows(items, context);
        if (debugTools != null && debugTools.isAvailable()) {
            debugTools.fillItems(items);
        }
        items.add(UItem.asCustomShadow(versionView));
    }

    private void addSessionSuggestion(ArrayList<UItem> items) {
        SessionUiState state = accountStateUi;
        if (state == null || state == dismissedSuggestion) return;
        String message, action;
        switch (state) {
            case Challenge -> { message = "完成站点验证后可继续使用当前账号。"; action = "打开验证页"; }
            case Expired -> { message = "请重新登录以恢复账号功能。"; action = "重新登录"; }
            case Retry -> { message = "请检查网络连接后重试。"; action = "重试"; }
            default -> { return; }
        }
        items.add(SuggestionCell.Factory.of(shortStateLabel(state), message, "稍后", v -> {
            if (!viewsAlive || state != accountStateUi || simpleActionBar.isSearchFieldVisible()) return;
            dismissedSuggestion = state;
            listView.adapter.update(true);
        }, action, v -> {
            if (!viewsAlive || state != accountStateUi || simpleActionBar.isSearchFieldVisible()) return;
            if (state == SessionUiState.Retry) {
                io.github.baba983.nativedo.auth.SessionStarter.INSTANCE.start(container, ignored -> kotlin.Unit.INSTANCE);
            } else {
                openSessionWebView(state == SessionUiState.Challenge);
            }
        }));
        items.add(UItem.asShadow(null));
    }

    private void fillSettingsRows(ArrayList<UItem> items, Context context) {
        items.add(UItem.asHeader("外观"));
        items.add(SettingCell.Factory.of(ROW_THEME,
                IconBackgroundColors.ORANGE.top, IconBackgroundColors.ORANGE.bottom,
                org.telegram.messenger.R.drawable.settings_chat, "主题", "配色与夜间模式"));
        items.add(SettingCell.Factory.of(ROW_POWER,
                IconBackgroundColors.ORANGE_DEEP.top, IconBackgroundColors.ORANGE_DEEP.bottom,
                org.telegram.messenger.R.drawable.settings_power, "省电模式", "模糊与动画的取舍"));
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader("偏好设置"));
        items.add(SettingCell.Factory.of(ROW_PRIVACY,
                IconBackgroundColors.GREEN.top, IconBackgroundColors.GREEN.bottom,
                org.telegram.messenger.R.drawable.settings_privacy, "隐私", "资料可见性与私信"));
        items.add(SettingCell.Factory.of(ROW_NOTIFICATIONS,
                IconBackgroundColors.RED.top, IconBackgroundColors.RED.bottom,
                org.telegram.messenger.R.drawable.settings_sounds, "通知", "点赞、提及与跟踪"));
        items.add(SettingCell.Factory.of(ROW_STORAGE,
                IconBackgroundColors.BLUE_DEEP.top, IconBackgroundColors.BLUE_DEEP.bottom,
                org.telegram.messenger.R.drawable.settings_data, "存储使用", "缓存占用与清理"));
        items.add(SettingCell.Factory.of(ROW_DEVICES,
                IconBackgroundColors.ORANGE.top, IconBackgroundColors.ORANGE.bottom,
                org.telegram.messenger.R.drawable.settings_devices, "登录设备", "管理在哪里登录了 linux.do"));
        items.add(SettingCell.Factory.of(ROW_HOME_FEED,
                IconBackgroundColors.CYAN.top, IconBackgroundColors.CYAN.bottom,
                org.telegram.messenger.R.drawable.settings_folders, "默认首页",
                "启动时打开「" + HomeFeedSettings.label(HomeFeedSettings.feed(context)) + "」"));
        items.add(SettingCell.Factory.of(ROW_BROWSER_SETTINGS,
                IconBackgroundColors.CYAN.top, IconBackgroundColors.CYAN.bottom,
                org.telegram.messenger.R.drawable.msg_openin, "浏览器设置", "链接打开方式、搜索与浏览历史"));
        items.add(SettingCell.Factory.of(ROW_DEFAULT_LINKS,
                IconBackgroundColors.BLUE.top, IconBackgroundColors.BLUE.bottom,
                org.telegram.messenger.R.drawable.msg_link, "默认打开 linux.do 链接", "在系统设置里允许，其他应用里的链接就会打开这里"));
        items.add(UItem.asRippleCheck(ROW_SYSTEM_NOTIFICATIONS, "系统通知")
                .setChecked(SystemNotifications.isOn(context)));
        items.add(UItem.asRippleCheck(ROW_OPEN_IN_APP, "在应用内打开链接")
                .setChecked(LinkOpenSettings.INSTANCE.isInApp(context)));
        items.add(UItem.asShadow("系统通知在离开应用后约每 15 分钟检查一次，系统省电时会更晚。默认首页在下次打开应用时生效。可在浏览器设置中选择打开方式和域名例外。本站的话题、版块、标签、聊天和个人主页仍在本应用内打开。"));

        fillNetworkItems(items, context);

        items.add(UItem.asHeader("账号"));
        if (authenticated) {
            if (container.getDeviceKeyStore().isKeyModeEnabled()) {
                items.add(SettingCell.Factory.of(ROW_SIGN_IN,
                        IconBackgroundColors.GREEN.top, IconBackgroundColors.GREEN.bottom,
                        org.telegram.messenger.R.drawable.settings_account, "网页登录", "设备码登录不能回帖和收发私信"));
            }
            items.add(SettingCell.Factory.of(ROW_VERIFY,
                    IconBackgroundColors.GREEN.top, IconBackgroundColors.GREEN.bottom,
                    org.telegram.messenger.R.drawable.settings_privacy, "打开验证页", "重新通过站点的验证"));
            items.add(SettingCell.Factory.of(ROW_DEVICE_LOGIN,
                    IconBackgroundColors.PURPLE.top, IconBackgroundColors.PURPLE.bottom,
                    org.telegram.messenger.R.drawable.settings_devices, "设备码登录", "在站内浏览器里确认授权码"));
            items.add(SettingCell.Factory.of(ROW_BROWSER_LOGIN,
                    IconBackgroundColors.BLUE_LIGHT.top, IconBackgroundColors.BLUE_LIGHT.bottom,
                    org.telegram.messenger.R.drawable.settings_privacy, "浏览器授权登录", "在系统浏览器里确认授权"));
            items.add(UItem.asButton(ROW_SIGN_OUT, "退出登录").red());
        } else {
            // The session is not usable - signed out, expired or challenged. The account row is
            // honest about that and offers the only thing that helps: signing in at the site.
            items.add(UItem.asButton(ROW_SIGN_IN, "登录 linux.do"));
            items.add(SettingCell.Factory.of(ROW_DEVICE_LOGIN,
                    IconBackgroundColors.PURPLE.top, IconBackgroundColors.PURPLE.bottom,
                    org.telegram.messenger.R.drawable.settings_devices, "设备码登录", "在站内浏览器里确认授权码"));
            items.add(SettingCell.Factory.of(ROW_BROWSER_LOGIN,
                    IconBackgroundColors.BLUE_LIGHT.top, IconBackgroundColors.BLUE_LIGHT.bottom,
                    org.telegram.messenger.R.drawable.settings_privacy, "浏览器授权登录", "在系统浏览器里确认授权"));
        }
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader("站点页面"));
        items.add(SettingCell.Factory.of(ROW_LEADERBOARD,
                IconBackgroundColors.ORANGE.top, IconBackgroundColors.ORANGE.bottom,
                org.telegram.messenger.R.drawable.msg_stats, "排行榜"));
        items.add(SettingCell.Factory.of(ROW_CONNECT,
                IconBackgroundColors.CYAN.top, IconBackgroundColors.CYAN.bottom,
                org.telegram.messenger.R.drawable.msg_openprofile, "Connect", "信任等级进度与授权应用"));
        items.add(SettingCell.Factory.of(ROW_INVITE,
                IconBackgroundColors.GREEN.top, IconBackgroundColors.GREEN.bottom,
                org.telegram.messenger.R.drawable.msg_invited, "邀请"));
        items.add(UItem.asShadow("这些页面在网页里打开，第一次可能需要在那里登录。"));

        items.add(UItem.asHeader("帮助"));
        items.add(SettingCell.Factory.of(ROW_DIAGNOSTICS,
                IconBackgroundColors.BLUE_LIGHT.top, IconBackgroundColors.BLUE_LIGHT.bottom,
                org.telegram.messenger.R.drawable.settings_faq, "诊断", "闪退反馈与会话日志"));
        items.add(SettingCell.Factory.of(ROW_HELP_ABOUT,
                IconBackgroundColors.ORANGE.top, IconBackgroundColors.ORANGE.bottom,
                org.telegram.messenger.R.drawable.settings_ask, "关于 linux.do"));
        items.add(SettingCell.Factory.of(ROW_HELP_FAQ,
                IconBackgroundColors.BLUE_LIGHT.top, IconBackgroundColors.BLUE_LIGHT.bottom,
                org.telegram.messenger.R.drawable.settings_faq, "常见问题"));
        items.add(SettingCell.Factory.of(ROW_HELP_TOS,
                IconBackgroundColors.PURPLE.top, IconBackgroundColors.PURPLE.bottom,
                org.telegram.messenger.R.drawable.settings_features, "服务条款"));
        items.add(SettingCell.Factory.of(ROW_HELP_PRIVACY,
                IconBackgroundColors.GREEN.top, IconBackgroundColors.GREEN.bottom,
                org.telegram.messenger.R.drawable.settings_policy, "隐私政策"));
        items.add(SettingCell.Factory.of(ROW_CHECK_UPDATE,
                IconBackgroundColors.GREEN.top, IconBackgroundColors.GREEN.bottom,
                org.telegram.messenger.R.drawable.settings_data, "检查更新", null,
                updateCheck == null ? null : "检查中…").setEnabled(updateCheck == null));
        items.add(UItem.asShadow(null));
    }

    // Project live account and DoH rows, adding child destinations only under visible parents.
    // The cell binds SearchResult without constructing Telegram's account/FAQ adapter.
    private void addSearchResults(ArrayList<UItem> items, ArrayList<UItem> rows, String query) {
        String section = "";
        LinkedHashMap<Integer, SearchResult> results = new LinkedHashMap<>();
        for (UItem row : rows) {
            if (row.viewType == UniversalAdapter.VIEW_TYPE_HEADER) {
                section = row.text.toString();
            } else if (row.id > 0 && row.text != null && row.enabled) {
                String title = row.text.toString();
                int icon = row.iconResId != 0 ? row.iconResId : org.telegram.messenger.R.drawable.settings_chat;
                Runnable open = switch (row.id) {
                    case ROW_THEME, ROW_POWER, ROW_PRIVACY, ROW_NOTIFICATIONS, ROW_STORAGE,
                            ROW_DEVICES, ROW_BROWSER_SETTINGS, ROW_DIAGNOSTICS -> () -> onClick(row);
                    default -> null;
                };
                if (title.toLowerCase(Locale.ROOT).contains(query) || section.contains(query)
                        || (row.subtext != null && row.subtext.toString().toLowerCase(Locale.ROOT).contains(query))) {
                    results.put(row.id, new SearchResult(row.id, title, null, "设置", section, icon, open));
                }
                // Negative GUIDs are stable across pages whose local row IDs overlap.
                switch (row.id) {
                    case ROW_BROWSER_SETTINGS -> {
                        Context context = ApplicationLoader.applicationContext;
                        addChild(results, query, row, -7, "内置浏览器", BrowserSettingsFragment::new, BrowserSettingsFragment.IN_APP);
                        addChild(results, query, row, -2, "添加域名例外", BrowserSettingsFragment::new, BrowserSettingsFragment.ADD);
                        if (!LinkOpenSettings.INSTANCE.exceptions(context).isEmpty()) {
                            addChild(results, query, row, -8, "清空例外列表", BrowserSettingsFragment::new, BrowserSettingsFragment.CLEAR_DOMAINS);
                        }
                        if (LinkOpenSettings.INSTANCE.isInApp(context)) {
                            addChild(results, query, row, -1, "搜索引擎", BrowserSettingsFragment::new, BrowserSettingsFragment.SEARCH);
                            addChild(results, query, row, -9, "地址栏搜索建议", BrowserSettingsFragment::new, BrowserSettingsFragment.SUGGESTIONS);
                            addChild(results, query, row, -10, "跟随网页颜色", BrowserSettingsFragment::new, BrowserSettingsFragment.COLORS);
                            addChild(results, query, row, -11, "阅读字号", BrowserSettingsFragment::new, BrowserSettingsFragment.READING_SIZE);
                            addChild(results, query, row, -3, "阅读时使用衬线字体", BrowserSettingsFragment::new, BrowserSettingsFragment.SERIF);
                            addChild(results, query, row, -12, "保存浏览历史", BrowserSettingsFragment::new, BrowserSettingsFragment.SAVE);
                            boolean pages = BrowserHistory.historyLoaded && !BrowserHistory.getHistory().isEmpty();
                            if (pages) {
                                addChild(results, query, row, -13, "查看浏览历史", BrowserSettingsFragment::new, BrowserSettingsFragment.HISTORY);
                            }
                            if (pages || !AddressBarList.getRecentSearches(context).isEmpty()) {
                                addChild(results, query, row, -14, "清除浏览历史", BrowserSettingsFragment::new, BrowserSettingsFragment.CLEAR_HISTORY);
                            }
                            addChild(results, query, row, -15, "清除网站信息缓存", BrowserSettingsFragment::new, BrowserSettingsFragment.CACHE);
                        } else {
                            addChild(results, query, row, -16, "自定义标签页", BrowserSettingsFragment::new, BrowserSettingsFragment.CUSTOM_TAB);
                        }
                    }
                    case ROW_STORAGE -> {
                        addChild(results, query, row, -17, "只加载预览图", StorageFragment::new, StorageFragment.ROW_PREVIEWS);
                        addChild(results, query, row, -18, "保留时间", StorageFragment::new, StorageFragment.ROW_KEEP);
                        addChild(results, query, row, -4, "缓存上限", StorageFragment::new, StorageFragment.ROW_LIMIT);
                    }
                    case ROW_THEME -> {
                        addChild(results, query, row, -19, "文字大小", AppearanceFragment::new, AppearanceFragment.ROW_TEXT_SIZE);
                        addChild(results, query, row, -20, "浏览主题", AppearanceFragment::new, AppearanceFragment.ROW_BROWSE);
                        addChild(results, query, row, -5, "聊天背景", AppearanceFragment::new, AppearanceFragment.ROW_BACKGROUND);
                        addChild(results, query, row, -21, "自定义纯色背景", AppearanceFragment::new, AppearanceFragment.ROW_COLOR);
                        addChild(results, query, row, -22, "从相册选择图片", AppearanceFragment::new, AppearanceFragment.ROW_PHOTO);
                        addChild(results, query, row, -6, "双击反应", AppearanceFragment::new, AppearanceFragment.ROW_QUICK_REACTION);
                        addChild(results, query, row, -23, "自动夜间模式", AppearanceFragment::new, AppearanceFragment.ROW_NIGHT);
                        addChild(results, query, row, -24, "消息圆角", AppearanceFragment::new, AppearanceFragment.ROW_BUBBLE_RADIUS);
                        addChild(results, query, row, -25, "列表行数", AppearanceFragment::new, AppearanceFragment.ROW_CHAT_LIST);
                    }
                }
            }
        }
        if (query.isEmpty()) {
            var recent = RecentSettings.visible(history().getString("recent", ""), results);
            if (recent.isEmpty()) {
                items.add(UItem.asShadow("输入关键词搜索设置"));
                return;
            }
            items.add(UItem.asGraySection("最近访问", "清除", v -> {
                history().edit().remove("recent").apply();
                if (viewsAlive) listView.adapter.update(false);
            }));
            for (SearchResult result : recent) items.add(SettingsSearchCell.Factory.of(result.searchTitle, result));
        } else {
            for (SearchResult result : results.values()) {
                items.add(SettingsSearchCell.Factory.of(AndroidUtilities.highlightText(result.searchTitle, query, resourceProvider), result));
            }
            if (results.isEmpty()) items.add(UItem.asShadow("未找到相关设置"));
        }
    }

    private static android.content.SharedPreferences history() {
        return ApplicationLoader.applicationContext.getSharedPreferences("settings_search", Context.MODE_PRIVATE);
    }

    private void addChild(LinkedHashMap<Integer, SearchResult> results, String query, UItem parent, int guid,
                          String title, java.util.function.Supplier<UniversalFragment> create, int id) {
        String page = parent.text.toString();
        if (!title.contains(query) && !page.contains(query)) return;
        results.put(guid, new SearchResult(guid, title, null, "设置", page, parent.iconResId, () -> {
            UniversalFragment destination = create.get();
            destination.whenFullyVisible(() -> locate(destination.listView, id));
            presentFragment(destination);
        }));
    }

    private static void locate(UniversalRecyclerView list, int id) {
        int position = list.findPositionByItemId(id);
        if (position < 0) return;
        list.layoutManager.scrollToPositionWithOffset(position, ActionBar.getCurrentActionBarHeight());
        androidx.core.view.OneShotPreDrawListener.add(list, () -> list.highlightRow(() -> list.findPositionByItemId(id)));
    }

    @Override
    public boolean onBackPressed(boolean invoked) {
        if (viewsAlive && simpleActionBar.isSearchFieldVisible()) {
            if (invoked) simpleActionBar.closeSearchField();
            return false;
        }
        return super.onBackPressed(invoked);
    }

    @Override
    public boolean isSwipeBackEnabled(MotionEvent event) {
        return (!viewsAlive || !simpleActionBar.isSearchFieldVisible()) && super.isSwipeBackEnabled(event);
    }

    @Override
    public boolean canParentTabsSlide(MotionEvent event, boolean forward) {
        return isSwipeBackEnabled(event);
    }

    private void selectResult(SearchResult result) {
        if (!viewsAlive || !simpleActionBar.isSearchFieldVisible()) return;
        var prefs = history();
        prefs.edit().putString("recent", RecentSettings.visit(prefs.getString("recent", ""), result.guid)).apply();
        if (result.openRunnable != null) {
            result.openRunnable.run();
            return;
        }
        // Switches, logout, web links and other actions require a separate, deliberate tap.
        simpleActionBar.closeSearchField();
        int position = listView.findPositionByItemId(result.guid);
        if (position < 0) return;
        UItem row = listView.adapter.getItem(position);
        if (!TextUtils.equals(row.text, result.searchTitle)) return;
        locate(listView, result.guid);
    }

    private void fillNetworkItems(ArrayList<UItem> items, Context context) {
        items.add(UItem.asHeader("网络"));
        items.add(UItem.asRippleCheck(ROW_DOH_ENABLED, "DoH 解析")
                .setChecked(io.github.baba983.nativedo.core.network.DohSettings.INSTANCE.isEnabled(context)));
        items.add(SettingCell.Factory.of(ROW_DOH_PROVIDER,
                IconBackgroundColors.BLUE_LIGHT.top, IconBackgroundColors.BLUE_LIGHT.bottom,
                org.telegram.messenger.R.drawable.settings_privacy, "DoH 服务商",
                io.github.baba983.nativedo.core.network.DohSettings.INSTANCE.provider(context).getName()));
        items.add(SettingCell.Factory.of(ROW_DOH_FAMILY,
                IconBackgroundColors.BLUE_LIGHT.top, IconBackgroundColors.BLUE_LIGHT.bottom,
                org.telegram.messenger.R.drawable.settings_privacy, "IP 协议",
                dohFamilyLabel(io.github.baba983.nativedo.core.network.DohSettings.INSTANCE.family(context))));
        AndroidUtilities.cancelRunOnUIThread(refreshDohStatus);
        if (DohSettings.INSTANCE.isEnabled(context)) {
            boolean edge = DohSettings.INSTANCE.edgeEnabled(context);
            items.add(UItem.asRippleCheck(ROW_DOH_EDGE, "自动优选节点").setChecked(edge));
            if (edge) {
                items.add(SettingCell.Factory.of(ROW_DOH_CUSTOM,
                        IconBackgroundColors.BLUE_LIGHT.top, IconBackgroundColors.BLUE_LIGHT.bottom,
                        org.telegram.messenger.R.drawable.settings_privacy, "自定义节点", dohCustomLabel()));
                items.add(UItem.asButton(ROW_DOH_RERACE, "重新优选节点"));
            }
            items.add(UItem.asButton(ROW_DOH_CHECK, "测试主站连接"));
            items.add(UItem.asButton(ROW_DOH_CLEAR, "清除 DNS 缓存"));
            AndroidUtilities.runOnUIThread(refreshDohStatus, 750);
        }
        shownStatus = dohStatusText();
        items.add(UItem.asShadow(shownStatus));
    }

    /** The reader asked: unlike the daily check, every outcome is answered. */
    private void checkForUpdate() {
        if (!viewsAlive || updateCheck != null) return;
        if (!io.github.baba983.nativedo.update.AppUpdates.enabled) {
            showBulletin("调试版不检查更新");
            return;
        }
        Object request = new Object();
        updateCheck = request;
        listView.adapter.update(true);
        okhttp3.OkHttpClient client = container.getRoutes().getTransport();
        io.github.baba983.nativedo.update.AppUpdates.check(getContext(), client, (newer, error) -> {
            if (request != updateCheck || !viewsAlive || getParentActivity() == null) return;
            updateCheck = null;
            listView.adapter.update(true);
            if (newer != null) {
                io.github.baba983.nativedo.update.UpdateDialogs.show(this, newer, client);
            } else {
                showBulletin(error != null ? "检查更新失败，请稍后重试" : "已是最新版本");
            }
        });
    }

    private void showBulletin(String text) {
        org.telegram.ui.Components.BulletinFactory.of(this)
                .createSimpleBulletin(org.telegram.messenger.R.raw.chats_infotip, text, true).show();
    }

    /** The installed app's own version, the way upstream's footer names its build. */
    private static String appVersionName() {
        try {
            PackageInfo info = ApplicationLoader.applicationContext.getPackageManager().getPackageInfo(
                    ApplicationLoader.applicationContext.getPackageName(), 0);
            return "NativeDo v" + info.versionName + " (" + info.versionCode + ") · "
                    + io.github.baba983.nativedo.BuildConfig.GIT_COMMIT;
        } catch (Exception e) {
            return "NativeDo";
        }
    }

    private void onClick(UItem item) {
        // The debug rows own their ids; a tap they handle ends here.
        if (debugTools != null && debugTools.onItemClick(item.id, this)) {
            return;
        }
        if (item.id == ROW_THEME) {
            presentFragment(new AppearanceFragment());
        } else if (item.id == ROW_OPEN_IN_APP) {
            // The reader's choice; the browser hook reads the same preference on the next link.
            LinkOpenSettings.INSTANCE.setInApp(getContext(), !LinkOpenSettings.INSTANCE.isInApp(getContext()));
            listView.adapter.update(true);
        } else if (item.id == ROW_SYSTEM_NOTIFICATIONS) {
            if (getParentActivity() != null) {
                SystemNotifications.toggle(getParentActivity());
                listView.adapter.update(true);
            }
        } else if (item.id == ROW_DOH_ENABLED) {
            DohSettings.INSTANCE.setEnabled(getContext(), !DohSettings.INSTANCE.isEnabled(getContext()));
            applyDohSettings();
        } else if (item.id == ROW_DOH_EDGE) {
            DohSettings.INSTANCE.setEdgeEnabled(getContext(), !DohSettings.INSTANCE.edgeEnabled(getContext()));
            applyDohSettings();
        } else if (item.id == ROW_DOH_CHECK) {
            container.getRoutes().checkSite();
            listView.adapter.update(true);
        } else if (item.id == ROW_DOH_CLEAR) {
            container.getRoutes().clearCache();
            listView.adapter.update(true);
        } else if (item.id == ROW_DOH_PROVIDER) {
            showDohProviderPicker();
        } else if (item.id == ROW_DOH_FAMILY) {
            showDohFamilyPicker();
        } else if (item.id == ROW_DOH_CUSTOM) {
            showDohCustomEditor();
        } else if (item.id == ROW_DOH_RERACE) {
            if (!container.getRoutes().getSelector().reraceNow()) {
                org.telegram.ui.Components.BulletinFactory.of(this)
                        .createSimpleBulletin(org.telegram.messenger.R.raw.chats_infotip, "请稍后再试", true).show();
            }
            listView.adapter.update(true);
        } else if (item.id == ROW_PRIVACY) {
            presentFragment(new PreferencesFragment(PreferencesFragment.MODE_PRIVACY));
        } else if (item.id == ROW_NOTIFICATIONS) {
            presentFragment(new PreferencesFragment(PreferencesFragment.MODE_NOTIFICATIONS));
        } else if (item.id == ROW_STORAGE) {
            presentFragment(new StorageFragment());
        } else if (item.id == ROW_DEVICES) {
            presentFragment(new PreferencesFragment(PreferencesFragment.MODE_DEVICES));
        } else if (item.id == ROW_HOME_FEED) {
            chooseHomeFeed();
        } else if (item.id == ROW_BROWSER_SETTINGS) {
            presentFragment(new BrowserSettingsFragment());
        } else if (item.id == ROW_DEFAULT_LINKS) {
            openDefaultLinkSettings();
        } else if (item.id == ROW_DIAGNOSTICS) {
            presentFragment(new DiagnosticsFragment());
        } else if (item.id == ROW_POWER) {
            // Upstream's own power-saving page: its flags are what this shell's blur, liquid glass
            // and list compression read (SharedConfig/LiteMode), so the page changes this client.
            presentFragment(new LiteModeSettingsActivity());
        } else if (item.id == ROW_VERIFY) {
            openSessionWebView(true);
        } else if (item.id == ROW_SIGN_IN) {
            // A challenged session recovers on the site's challenge page; a signed-out or expired
            // one signs in on the login page.
            openSessionWebView(accountStateUi == SessionUiState.Challenge);
        } else if (item.id == ROW_DEVICE_LOGIN) {
            presentFragment(new io.github.baba983.nativedo.auth.device.DeviceLoginFragment());
        } else if (item.id == ROW_BROWSER_LOGIN) {
            io.github.baba983.nativedo.auth.device.BrowserAuthLogin.start(this, null);
        } else if (item.id == ROW_SIGN_OUT) {
            confirmSignOut();
        } else if (item.id == ROW_LEADERBOARD) {
            openSitePage("/leaderboard");
        } else if (item.id == ROW_CONNECT) {
            Browser.openUrl(getParentActivity(), "https://connect.linux.do/");
        } else if (item.id == ROW_INVITE) {
            openSitePage("/new-invite");
        } else if (item.id == ROW_HELP_ABOUT) {
            openSitePage("/about");
        } else if (item.id == ROW_HELP_FAQ) {
            openSitePage("/faq");
        } else if (item.id == ROW_HELP_TOS) {
            openSitePage("/tos");
        } else if (item.id == ROW_HELP_PRIVACY) {
            openSitePage("/privacy");
        } else if (item.id == ROW_CHECK_UPDATE) {
            checkForUpdate();
        }
    }

    /**
     * The system's own page for the links this app may open. Only the reader can allow them there:
     * the site does not vouch for this app, so the system never does it by itself.
     */
    private void openDefaultLinkSettings() {
        if (getParentActivity() == null) {
            return;
        }
        String page = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S
                ? android.provider.Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS
                : android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS;
        try {
            getParentActivity().startActivity(new android.content.Intent(page,
                    android.net.Uri.parse("package:" + getParentActivity().getPackageName())));
        } catch (Exception e) {
            org.telegram.messenger.FileLog.e(e);
        }
    }

    /** A linux.do page opened in the app's own browser, the way upstream opens its help pages. */
    private void openSitePage(String path) {
        if (getParentActivity() == null || container == null) {
            return;
        }
        SiteLinks.openWebPage(getParentActivity(), container.getBaseUrl() + path.substring(1));
    }

    /**
     * Upstream's fade (SettingsActivity.updateActionBarVisible, 13.4.3:575-605): the title fades in
     * only once the list has scrolled past the head, and the bar is transparent while the head is in
     * view. 13.3/13.4 changed no line of this path; the bar's own glass and menu rendering come from
     * the subtree's {@code SimpleActionBar}.
     */
    private void updateActionBarVisible(boolean force, boolean animated) {
        final boolean visible;
        if (networkOnly || simpleActionBar.isSearchFieldVisible()) {
            visible = true;
        } else if (listView.getChildCount() > 0) {
            final View firstChild = listView.getChildAt(0);
            visible = listView.getChildAdapterPosition(firstChild) > 0
                    || firstChild.getY() + firstChild.getHeight() < simpleActionBar.getHeight();
        } else {
            visible = false;
        }
        if (actionBarVisible == visible && !force) {
            return;
        }
        actionBarVisible = visible;
        if (actionBarVisibleAnimator != null) {
            actionBarVisibleAnimator.cancel();
            actionBarVisibleAnimator = null;
        }
        if (!animated) {
            setActionBarVisibilityFactor(visible ? 1.0f : 0.0f);
        } else {
            actionBarVisibleAnimator = ValueAnimator.ofFloat(
                    simpleActionBar.getTitlesAlpha(), visible ? 1.0f : 0.0f);
            actionBarVisibleAnimator.addUpdateListener(a -> {
                setActionBarVisibilityFactor((float) a.getAnimatedValue());
            });
            actionBarVisibleAnimator.setInterpolator(CubicBezierInterpolator.EASE_OUT_QUINT);
            actionBarVisibleAnimator.setDuration(420);
            actionBarVisibleAnimator.start();
        }
    }

    /** Upstream's fade: the title and the band under it move together. */
    private void setActionBarVisibilityFactor(float factor) {
        if (simpleActionBar == null) {
            return; // the fade outlived the views: the tab host dropped them for a theme switch
        }
        simpleActionBar.setTitlesAlpha(factor);
        if (actionBarFadeView != null) {
            actionBarFadeView.setAlpha(factor);
        }
    }

    private static String dohFamilyLabel(String family) {
        switch (family) {
            case io.github.baba983.nativedo.core.network.DohSettings.FAMILY_V4:
                return "IPv4 优先";
            case io.github.baba983.nativedo.core.network.DohSettings.FAMILY_V6:
                return "IPv6 优先";
            default:
                return "自动";
        }
    }

    private String dohCustomLabel() {
        int count = io.github.baba983.nativedo.core.network.DohSettings.INSTANCE
                .customNodes(getContext()).size();
        return count == 0 ? "未设置" : count + " 个";
    }

    private void applyDohSettings() {
        container.getRoutes().applySettings();
        listView.adapter.update(true);
    }

    private String shownStatus;
    private final Runnable refreshDohStatus = new Runnable() {
        @Override public void run() {
            if (!viewsAlive || listView == null || !DohSettings.INSTANCE.isEnabled(getContext())) return;
            if (!dohStatusText().equals(shownStatus)) listView.adapter.update(false);
            else AndroidUtilities.runOnUIThread(this, 750);
        }
    };

    private String dohStatusText() {
        if (!DohSettings.INSTANCE.isEnabled(getContext())) {
            return "开启后使用所选服务商加密解析，失败时回落到系统 DNS。";
        }
        String status = container.getRoutes().status();
        if (!DohSettings.INSTANCE.edgeEnabled(getContext())) return status;
        EdgeNodeSelector selector = container.getRoutes().getSelector();
        EdgeNodeSelector.Winner winner = selector.getWinner();
        if (selector.isRacing()) return status + "\n正在优选节点…";
        if (winner == null) return status + "\n未选出节点，继续使用 DoH 解析。";
        return status + "\n优选节点：" + winner.getIp().getHostAddress() + " · " + winner.getLatencyMs() + " ms"
                + (winner.getCustom() ? "（自定义）" : "");
    }

    /** The address-family list, stored where the race picker reads it. */
    private void showDohFamilyPicker() {
        if (getParentActivity() == null) {
            return;
        }
        String[] values = {
                io.github.baba983.nativedo.core.network.DohSettings.FAMILY_AUTO,
                io.github.baba983.nativedo.core.network.DohSettings.FAMILY_V4,
                io.github.baba983.nativedo.core.network.DohSettings.FAMILY_V6,
        };
        String[] labels = {"自动", "IPv4 优先", "IPv6 优先"};
        int selected = java.util.Arrays.asList(values).indexOf(DohSettings.INSTANCE.family(getContext()));
        showDialog(org.telegram.ui.Components.AlertsCreator.createSingleChoiceDialog(
                getParentActivity(), labels, "IP 协议", selected, (dialog, which) -> {
                    DohSettings.INSTANCE.setFamily(getContext(), values[which]);
                    applyDohSettings();
                }));
    }

    /** Multi-line custom node entry; the selector range-checks and caps it on read. */
    private void showDohCustomEditor() {
        if (getParentActivity() == null) {
            return;
        }
        AlertsCreator.ThemedCursorEditText input = new AlertsCreator.ThemedCursorEditText(getParentActivity());
        input.setHint("每行一个 IP 或域名，最多 8 个");
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setLines(3);
        input.setGravity(Gravity.TOP | Gravity.LEFT);
        input.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        ThemeBind.textColor(input, Theme.key_dialogTextBlack, getResourceProvider());
        ThemeBind.hintTextColor(input, Theme.key_groupcreate_hintText, getResourceProvider());
        input.setCursorWidth(1.5f);
        input.setCursorColorKey(Theme.key_windowBackgroundWhiteBlueText4, getResourceProvider());
        input.setBackground(null);
        FrameLayout inputContainer = new FrameLayout(getParentActivity());
        inputContainer.addView(input, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT,
                Gravity.LEFT | Gravity.TOP, 20, 4, 20, 8));
        java.util.List<String> current = io.github.baba983.nativedo.core.network.DohSettings.INSTANCE
                .customNodes(getContext());
        input.setText(String.join("\n", current));
        input.setSelection(input.getText().length());
        AlertDialog.Builder builder = new AlertDialog.Builder(getParentActivity());
        builder.setTitle("自定义节点");
        builder.setView(inputContainer);
        builder.setPositiveButton("保存", (dialog, which) -> {
            java.util.List<String> entries = new java.util.ArrayList<>();
            for (String line : input.getText().toString().split("[,\\n\\s]+")) {
                String entry = line.trim();
                if (!entry.isEmpty()) {
                    entries.add(entry);
                }
            }
            DohSettings.INSTANCE.setCustomNodes(getContext(), entries);
            applyDohSettings();
        });
        builder.setNegativeButton("取消", null);
        showDialog(builder.create());
    }

    /** The DoH provider list: the same catalogue the DNS delegate reads its preference from. */
    private void showDohProviderPicker() {
        if (getParentActivity() == null) {
            return;
        }
        java.util.List<io.github.baba983.nativedo.core.network.DohProvider> providers =
                io.github.baba983.nativedo.core.network.DohSettings.INSTANCE.getPROVIDERS();
        String[] labels = new String[providers.size()];
        String currentId = DohSettings.INSTANCE.provider(getContext()).getId();
        int selected = -1;
        for (int index = 0; index < providers.size(); index++) {
            labels[index] = providers.get(index).getName();
            if (providers.get(index).getId().equals(currentId)) selected = index;
        }
        showDialog(org.telegram.ui.Components.AlertsCreator.createSingleChoiceDialog(
                getParentActivity(), labels, "DoH 服务商", selected, (dialog, which) -> {
                    DohSettings.INSTANCE.setProvider(getContext(), providers.get(which));
                    applyDohSettings();
                }));
    }

    /**
     * Leaving the account is not something to do by a stray tap, so it asks - and the site is told
     * before the screen changes, because the cookies are what the app's session is made of: opening
     * the login page before they are gone would open it with the reader still signed in.
     */
    private void confirmSignOut() {
        if (getParentActivity() == null) {
            return;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(getParentActivity());
        builder.setTitle("退出登录");
        builder.setMessage("将清除这台设备上的登录状态，回到登录页。");
        builder.setPositiveButton("退出登录", (dialog, which) -> {
            SettingsLoader.INSTANCE.signOut(container, () -> {
                if (getParentActivity() instanceof NativeDoActivity) {
                    ((NativeDoActivity) getParentActivity()).signedOut();
                }
                return kotlin.Unit.INSTANCE;
            });
        });
        builder.setNegativeButton("取消", null);
        AlertDialog alert = builder.create();
        showDialog(alert);
        alert.redPositive();
    }

    @Override
    public void onFragmentDestroy() {
        viewsAlive = false;
        AndroidUtilities.cancelRunOnUIThread(refreshDohStatus);
        if (actionBarVisibleAnimator != null) {
            actionBarVisibleAnimator.cancel();
            actionBarVisibleAnimator = null;
        }
        org.telegram.messenger.NotificationCenter.getGlobalInstance().removeObserver(
                themeObserver, org.telegram.messenger.NotificationCenter.needSetDayNightTheme);
        stopSessionObservation();
        super.onFragmentDestroy();
    }

    /** The home tab's list, from the site's own; the tab host applies it on next launch. */
    private void chooseHomeFeed() {
        if (getParentActivity() == null) {
            return;
        }
        int selected = java.util.Arrays.asList(HomeFeedSettings.VALUES)
                .indexOf(HomeFeedSettings.feed(getParentActivity()));
        showDialog(org.telegram.ui.Components.AlertsCreator.createSingleChoiceDialog(
                getParentActivity(), HomeFeedSettings.LABELS, "默认首页", selected, (dialog, which) -> {
                    HomeFeedSettings.setFeed(getParentActivity(), HomeFeedSettings.VALUES[which]);
                    if (listView != null && listView.adapter != null) {
                        listView.adapter.update(true);
                    }
                }));
    }
}
