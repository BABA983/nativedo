package io.github.baba983.nativedo.settings;

import android.app.Activity;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.browser.Browser;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ArticleViewer;
import org.telegram.ui.Cells.TextCell;
import org.telegram.ui.Cells.TextCheckCell;
import org.telegram.ui.Components.AlertsCreator;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalFragment;
import org.telegram.ui.web.AddressBarList;
import org.telegram.ui.web.BrowserHistory;
import org.telegram.ui.web.HistoryFragment;
import org.telegram.ui.web.SearchEngine;
import org.telegram.ui.web.WebBrowserSettings.WebsiteView;
import org.telegram.ui.web.WebMetadataCache;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.TreeSet;

import io.github.baba983.nativedo.hooks.NativeDoHooks;
import io.github.baba983.nativedo.settings.LinkOpenSettings.Mode;

/** Local browser preference on upstream cells; no account settings or shared-cookie deletion. */
public class BrowserSettingsFragment extends UniversalFragment {

    static final int IN_APP = 1, CUSTOM_TAB = 2, ADD = 4, CLEAR_DOMAINS = 5,
            SAVE = 6, HISTORY = 7, CLEAR_HISTORY = 8, CACHE = 9, SEARCH = 10, SUGGESTIONS = 11,
            SERIF = 12, COLORS = 13, READING_SIZE = 14;
    private final LinkOpenSettings settings = LinkOpenSettings.INSTANCE;
    private final WeakReference<ArticleViewer> origin;
    private UItem readingSize;

    public BrowserSettingsFragment() {
        origin = null;
    }

    public BrowserSettingsFragment(ArticleViewer viewer) {
        origin = new WeakReference<>(viewer);
    }

    private void openHistoryEntry(BrowserHistory.Entry entry) {
        Activity activity = getParentActivity();
        if (isFinished || activity == null || activity.isFinishing() || activity.isDestroyed()
                || entry == null || entry.url == null || entry.url.isEmpty()) return;
        if (origin == null) {
            Browser.openUrl(activity, entry.url);
            return;
        }
        // HistoryFragment has already popped itself. Close only its owning settings sheet.
        if (parentDialog == null || !parentDialog.isShowing()) return;
        ArticleViewer viewer = origin.get();
        origin.clear();
        finishFragment();
        // openHistoryEntry would launch a new browser if the original web page was released.
        if (!NativeDoHooks.browserHostPresent(activity) || viewer == null || viewer.sheet == null || !viewer.sheet.isShown()) return;
        ArticleViewer.PageLayout page = viewer.getCurrentPageLayout();
        if (page != null && page.isWeb() && page.getWebView() != null && page.getWebView().isAttachedToWindow()) {
            viewer.openHistoryEntry(entry);
        }
    }

    /** Upstream's own browser-settings screen uses the simple glass header. */
    @Override
    protected boolean useSimpleActionBar() {
        return true;
    }

    @Override
    protected CharSequence getTitle() {
        return "浏览器设置";
    }

    @Override
    public View createView(Context context) {
        final View view = super.createView(context);
        listView.setSections();
        listView.setSectionsDrawBackground(true);
        BrowserHistory.getHistory(loaded -> refresh());
        return view;
    }

    private void refresh() {
        if (listView != null && getContext() != null) listView.adapter.update(true);
    }

    @Override
    public void onResume() {
        super.onResume();
        refresh();
    }

    @Override
    protected RecyclerListView getListViewForSimpleGlass() {
        return listView;
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        final Context context = getContext();
        Mode mode = settings.mode(context);
        items.add(UItem.asHeader("打开链接"));
        items.add(UItem.asRippleCheck(IN_APP, "内置浏览器").setChecked(mode == Mode.IN_APP));
        items.add(UItem.asShadow("本站话题、版块等仍在应用内打开。"));
        if (mode != Mode.IN_APP) {
            items.add(UItem.asCheck(CUSTOM_TAB, "自定义标签页").setChecked(mode == Mode.CUSTOM_TAB));
            items.add(UItem.asShadow("开启后使用带关闭按钮的自定义标签页，关闭后直接打开外部浏览器。"));
        }

        items.add(UItem.asHeader(mode == Mode.IN_APP ? "始终在外部打开" : "始终在内置浏览器打开"));
        items.add(UItem.asButton(ADD, "添加域名例外").accent());
        TreeSet<String> domains = new TreeSet<>(settings.exceptions(context));
        for (String domain : domains) {
            items.add(WebsiteView.Factory.as(domain, null, 0));
        }
        if (!domains.isEmpty()) items.add(UItem.asButton(CLEAR_DOMAINS, "清空例外列表").red());
        items.add(UItem.asShadow("域名和 www 前缀视为同一网站，不包含其他子域名。"));
        if (mode != Mode.IN_APP) return;

        items.add(UItem.asHeader("搜索与显示"));
        items.add(UItem.asButton(SEARCH, R.drawable.msg_search, "搜索引擎", SearchEngine.getCurrent().name));
        items.add(UItem.asRippleCheck(SUGGESTIONS, "地址栏搜索建议").setChecked(settings.suggestsSearches(context)));
        items.add(UItem.asShadow("开启后，输入的地址或关键词会在提交前发送给所选搜索引擎。"));
        items.add(UItem.asRippleCheck(COLORS, "跟随网页颜色").setChecked(SharedConfig.adaptableColorInBrowser));
        items.add(UItem.asHeader("阅读字号"));
        // The adapter compares slider options by identity. Unrelated toggles must not replace it.
        if (readingSize == null || readingSize.intValue != SharedConfig.ivFontSize) {
            readingSize = UItem.asIntSlideView(0, 12, SharedConfig.ivFontSize, 30, String::valueOf, size -> {
                readingSize.intValue = SharedConfig.ivFontSize = size;
                MessagesController.getGlobalMainSettings().edit().putInt("iv_font_size", size).apply();
            }).setId(READING_SIZE);
        }
        items.add(readingSize);
        items.add(UItem.asRippleCheck(SERIF, "阅读时使用衬线字体").setChecked(serif(context)));
        items.add(UItem.asShadow("阅读模式仅在本机提取正文，字体设置在新打开的阅读页面生效。"));

        items.add(UItem.asHeader("隐私与存储"));
        items.add(UItem.asRippleCheck(SAVE, "保存浏览历史").setChecked(settings.savesHistory(context)));
        int pages = BrowserHistory.historyLoaded ? BrowserHistory.getHistory().size() : 0;
        if (pages > 0) {
            items.add(UItem.asButton(HISTORY, R.drawable.menu_clear_recent, "查看浏览历史", String.valueOf(pages)));
        }
        if (pages > 0 || !AddressBarList.getRecentSearches(context).isEmpty()) {
            items.add(UItem.asButton(CLEAR_HISTORY, R.drawable.menu_clear_cache, "清除浏览历史").red());
        }
        items.add(UItem.asButton(CACHE, R.drawable.menu_clear_cache, "清除网站信息缓存"));
        items.add(UItem.asShadow("浏览历史包括访问的网页和地址栏搜索词。关闭保存不会删除已有历史。清除历史或网站信息缓存不会退出登录。"));
    }

    private boolean serif(Context context) {
        return context.getSharedPreferences("articles", Context.MODE_PRIVATE).getInt("font_type", 0) == 1;
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        Context context = getContext();
        if (item.instanceOf(WebsiteView.Factory.class)) {
            String domain = item.text.toString();
            ItemOptions.makeOptions((ViewGroup) fragmentView, view).setDimAlpha(40)
                    .add(R.drawable.menu_delete_old, "移除", () -> {
                        settings.removeException(context, domain);
                        refresh();
                    }).show();
            return;
        }
        switch (item.id) {
            case IN_APP: settings.setInApp(context, !settings.isInApp(context)); break;
            case CUSTOM_TAB:
                settings.setCustomTabs(context, !item.checked);
                ((TextCheckCell) view).setChecked(!item.checked);
                break;
            case ADD:
                AlertsCreator.showAddBrowserException(context, getResourceProvider(), settings.isInApp(context), domain -> {
                    if (!settings.addException(context, domain)) {
                        AlertsCreator.showSimpleAlert(this, "请输入有效域名，例如 example.com。");
                    }
                    refresh();
                });
                return;
            case CLEAR_DOMAINS:
                confirm("清空当前例外列表？", () -> settings.clearExceptions(context));
                return;
            case SEARCH:
                ArrayList<SearchEngine> engines = SearchEngine.getSearchEngines();
                if (engines.isEmpty()) {
                    AlertsCreator.showSimpleAlert(this, "当前仅可使用默认搜索引擎。");
                    return;
                }
                String[] names = new String[engines.size()];
                for (int i = 0; i < engines.size(); i++) names[i] = engines.get(i).name;
                showDialog(AlertsCreator.createSingleChoiceDialog(getParentActivity(), names, "搜索引擎",
                        engines.indexOf(SearchEngine.getCurrent()), (dialog, index) -> {
                            SharedConfig.setSearchEngineType(index);
                            ((TextCell) view).setValue(SearchEngine.getCurrent().name, true);
                            refresh();
                        }));
                return;
            case SUGGESTIONS: settings.setSearchSuggestions(context, !settings.suggestsSearches(context)); break;
            case SERIF:
                context.getSharedPreferences("articles", Context.MODE_PRIVATE).edit()
                        .putInt("font_type", serif(context) ? 0 : 1).apply();
                break;
            case COLORS: SharedConfig.toggleBrowserAdaptableColors(); break;
            case SAVE: settings.setSaveHistory(context, !settings.savesHistory(context)); break;
            case HISTORY:
                presentFragment(new HistoryFragment(null, this::openHistoryEntry));
                return;
            case CLEAR_HISTORY:
                confirm("清除全部网页访问记录和地址栏搜索词？", () -> {
                    AddressBarList.clearRecentSearches(context);
                    // Wait for the initial disk read so it cannot restore the cleared entries.
                    if (BrowserHistory.getHistory(loaded -> clearHistory()) != null) clearHistory();
                });
                return;
            case CACHE:
                confirm("清除网站标题、图标和配色缓存？不会退出登录。", () -> {
                    // Drain any pending metadata load/save first. Never touch the shared WebView profile.
                    Utilities.globalQueue.postRunnable(() -> AndroidUtilities.runOnUIThread(() -> {
                        WebMetadataCache cache = WebMetadataCache.getInstance();
                        cache.clear();
                        cache.save();
                    }));
                });
                return;
            default: return;
        }
        if (item.viewType == UniversalAdapter.VIEW_TYPE_CHECKRIPPLE) {
            TextCheckCell cell = (TextCheckCell) view;
            boolean checked = !item.checked;
            cell.setChecked(checked);
            cell.setBackgroundColorAnimated(checked, getThemedColor(checked
                    ? Theme.key_windowBackgroundChecked : Theme.key_windowBackgroundUnchecked));
        }
        refresh();
    }

    private void clearHistory() {
        BrowserHistory.clearHistory();
        // A writer may already have serialized the old list. Delete again behind it,
        // before the next visit can schedule a save on the same queue.
        Utilities.globalQueue.postRunnable(() -> BrowserHistory.getHistoryFile().delete());
        refresh();
    }

    private void confirm(String message, Runnable action) {
        showDialog(new AlertDialog.Builder(getContext(), getResourceProvider()).setTitle(message)
                .setPositiveButton("清除", (dialog, which) -> {
                    action.run();
                    refresh();
                }).setNegativeButton("取消", null).makeRed(AlertDialog.BUTTON_POSITIVE).create());
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }

    @Override
    public boolean isSupportEdgeToEdge() {
        return true;
    }
}
