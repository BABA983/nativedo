// SPDX-License-Identifier: GPL-2.0-or-later
// Search state and animation wiring adapted from Telegram's SearchViewPager.
/*
 * This is the source code of Telegram for Android v. 5.x.x.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2013-2018.
 */
package io.github.baba983.nativedo.search;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.DialogCell;
import org.telegram.ui.Cells.GraySectionCell;
import org.telegram.ui.Cells.HashtagSearchCell;
import org.telegram.ui.Cells.ProfileSearchCell;
import org.telegram.ui.Cells.TextCell;
import org.telegram.ui.Cells.TextSettingsCell;
import org.telegram.ui.Components.FlickerLoadingView;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerItemsEnterAnimator;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.StickerEmptyView;
import org.telegram.ui.Components.ViewPagerFixed;
import org.telegram.ui.Components.blur3.drawable.BlurredBackgroundDrawable;
import org.telegram.ui.Components.blur3.drawable.color.impl.BlurredBackgroundProviderImpl;
import org.telegram.ui.DialogsActivity;
import org.telegram.ui.SearchTabsAndFiltersLayout;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

import io.github.baba983.nativedo.R;
import io.github.baba983.nativedo.app.GlassPanelHost;
import io.github.baba983.nativedo.core.di.AppContainer;
import io.github.baba983.nativedo.core.model.CategorySummary;
import io.github.baba983.nativedo.core.model.SearchResult;
import io.github.baba983.nativedo.core.model.SearchUserSummary;
import io.github.baba983.nativedo.core.model.Tag;
import io.github.baba983.nativedo.core.model.TopicSummary;
import io.github.baba983.nativedo.sessionui.SessionUi;
import io.github.baba983.nativedo.sessionui.SessionUiAction;
import io.github.baba983.nativedo.sessionui.SessionUiState;
import io.github.baba983.nativedo.topic.CategoryLabels;
import io.github.baba983.nativedo.topic.DiscourseAvatars;
import io.github.baba983.nativedo.topic.DiscourseLoader;
import io.github.baba983.nativedo.topic.DiscourseRows;
import io.github.baba983.nativedo.topic.TopicLoadFailure;

/**
 * The site's search, as upstream's own search panel: a {@link ViewPagerFixed} whose pill
 * {@link ViewPagerFixed.TabsView} carries the kinds of hit this site has, over a page per kind.
 *
 * <p>The shape is DialogsActivity's search: the pager's tabs are created with
 * {@code createTabsView(false, ViewPagerFixed.SELECTOR_TYPE_BUBBLE_STYLE)} (7494-7500) and the tab
 * capsule is a {@code SearchTabsAndFiltersLayout} with the top panel's blur background at radius 18
 * and padding 6.666 (4715-4723). Every page lists its rows through an upstream cell: a topic or post
 * hit is the topic list's own {@link DialogCell} row, a person a {@link ProfileSearchCell} (the cell
 * upstream draws a person with in its own search), a tag or category the {@link HashtagSearchCell}
 * upstream draws a search result tag with.</p>
 *
 * <p>Three of the five pages are the site's generic search answer, {@code /search.json}: the topics
 * it matched, the posts, and the people - the same three fields the pushed search screen read. The
 * other two are the site's own lists, {@code /categories.json} and {@code /tags.json}, narrowed to
 * what the reader typed; that is what upstream does with its own folders, which have no server-side
 * search either. A hit opens what it is: a topic or a post its topic at the floor it was found on, a
 * person their site profile, a category or tag the home list filtered by it.</p>
 */
public class SearchPanel extends FrameLayout {

    /** What a chosen row asks the screen to do. */
    public interface Delegate {

        void openTopic(TopicSummary topic);

        RecyclerListView.OnItemLongClickListenerExtended resultLongPress(
                java.util.function.BiFunction<View, Integer, TopicSummary> hitAt);

        RecyclerListView.OnItemLongClickListenerExtended personLongPress(
                java.util.function.IntFunction<SearchUserSummary> personAt);

        void openPerson(SearchUserSummary person);

        void filterByCategory(CategorySummary category);

        void filterByTag(Tag tag);

        /** Puts one of the reader's last searches back in the field. */
        void searchAgain(String query);

        void confirmClearHistory(Runnable confirmed);

        void clearingHistoryFailed(Throwable error);

        void recoverSearch(boolean verification, Runnable retry);
    }

    static final int PAGE_TOPICS = 0;
    static final int PAGE_POSTS = 1;
    static final int PAGE_USERS = 2;
    static final int PAGE_CATEGORIES = 3;
    static final int PAGE_TAGS = 4;
    static final int PAGE_COUNT = 5;

    /**
     * How long the field waits after the last keystroke before the site is asked. The pushed screen
     * waited 300ms, and that is the delay upstream's own search adapter uses
     * (DialogsSearchAdapter.java:1278, 1324).
     */
    private static final int SEARCH_DELAY_MS = 300;

    /**
     * The pill capsule's own height: DialogsActivity adds its search capsule at
     * {@code SEARCH_TABS_HEIGHT} and lays it at {@code actionBar.getMeasuredHeight()} (4717,
     * onLayout 1286-1290); the capsule sits at this panel's {@link #topInset} and the lists keep
     * that plus the field's 4dp blur reach as their first-row padding.
     */
    private static final int TABS_HEIGHT_DP = DialogsActivity.SEARCH_TABS_HEIGHT;

    private final Theme.ResourcesProvider resourcesProvider;
    private final Delegate delegate;
    private final ViewPagerFixed pager;
    private final ViewPagerFixed.TabsView tabsView;
    private final SearchTabsAndFiltersLayout tabsContainer;
    /**
     * The bar's occupied height and the navigation bar's, so the capsule sits under the bar and the
     * rows keep their first slot below it whatever the window insets say; the container above this
     * panel is full height, so this panel places its own controls against them (the topic list
     * hands the bar's measured height in).
     */
    private int topInset;
    private int bottomInset;
    private final List<Page> pages = new ArrayList<>();
    private AppContainer container;
    private String query = "";
    /** The conditions picked beside the words, as the site's own search syntax. */
    private String filters = "";
    /** The next page of topics and posts; one answer feeds both lists. */
    private int nextPage = 1;
    private boolean hasMore;
    private boolean loadingMore;
    private SearchFailure moreFailure;
    /** The site answers no page past this one. */
    private static final int LAST_PAGE = 10;
    /** The reader's last searches, shown while nothing is asked. */
    private final List<String> recent = new ArrayList<>();
    private int historyGeneration;
    private boolean clearingHistory;
    private Runnable pendingSearch;
    private Runnable onScrolled;
    private int requestGeneration;
    private boolean destroyed;
    private boolean categoriesRequested;
    private boolean tagsRequested;
    /** Whether the site's own list (categories, tags) has been read; drives that page's state. */
    private boolean categoriesLoaded;
    private boolean tagsLoaded;

    /** The site's answer, one list per page. */
    private final List<TopicSummary> topicHits = new ArrayList<>();
    private final List<TopicSummary> postHits = new ArrayList<>();
    private final List<SearchUserSummary> userHits = new ArrayList<>();
    private final List<CategorySummary> allCategories = new ArrayList<>();
    private final List<Tag> allTags = new ArrayList<>();
    private final List<CategorySummary> categoryHits = new ArrayList<>();
    private final List<Tag> tagHits = new ArrayList<>();
    /** The synthetic site user each topic hit draws a picture for, parallel to the hit list. */
    private final List<TLRPC.User> topicPeers = new ArrayList<>();
    private final List<TLRPC.User> postPeers = new ArrayList<>();
    private final List<TLRPC.User> userPeers = new ArrayList<>();

    public SearchPanel(Context context, Theme.ResourcesProvider resourcesProvider, Delegate delegate,
            GlassPanelHost glassHost) {
        super(context);
        this.resourcesProvider = resourcesProvider;
        this.delegate = delegate;

        String[] titles = {
                context.getString(R.string.search_tab_topics),
                context.getString(R.string.search_tab_posts),
                context.getString(R.string.search_tab_users),
                context.getString(R.string.search_tab_categories),
                context.getString(R.string.search_tab_tags),
        };
        for (int kind = 0; kind < PAGE_COUNT; kind++) {
            pages.add(new Page(kind, titles[kind]));
        }

        pager = new ViewPagerFixed(context, resourcesProvider) {
            @Override
            protected int tabMarginDp() {
                return 16;
            }
        };
        pager.setAdapter(new PagesAdapter());
        addView(pager, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        // DialogsActivity's search tab capsule (4715-4723): the pill tabs inside the top panel's
        // glass, radius 18 and padding 6.666, 7dp of inner padding, 4dp in from each side. The
        // capsule draws from the screen's own host, not a host of its own: that host records the
        // result-only page the top controls read through, so one recording serves the bar's band,
        // the field's glass and this capsule - and the capsule is never part of what is recorded
        // (a source that drew the capsule would sample itself).
        tabsContainer = new SearchTabsAndFiltersLayout(context);
        tabsContainer.setPadding(0, AndroidUtilities.dp(7), 0, AndroidUtilities.dp(7));
        BlurredBackgroundDrawable background = glassHost.createPanel(
                tabsContainer, BlurredBackgroundProviderImpl.topPanel(resourcesProvider));
        background.setRadius(AndroidUtilities.dp(18));
        background.setPadding(AndroidUtilities.dp(6.666f));
        tabsContainer.setBlurredBackground(background);
        tabsView = pager.createTabsView(
                false, ViewPagerFixed.SELECTOR_TYPE_BUBBLE_STYLE);
        tabsContainer.addView(tabsView, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.FILL));
        addView(tabsContainer, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, TABS_HEIGHT_DP, Gravity.TOP, 4, 0, 4, 0));

        // Telegram's search list is its own white page (DialogsActivity gives the pager
        // {@code key_windowBackgroundWhite}, 7560-7562): the results sit on that white, not on the
        // feed's colours, so a row behind the header reads as a search row.
        setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite, resourcesProvider));
    }

    /** The site this panel asks; the screen hands in the container it booted with. */
    public void setContainer(AppContainer container) {
        this.container = container;
    }

    /**
     * The screen's own invalidation, run when a page is scrolled: the header's glass records the
     * rows a frame at a time, and a child's own scroll does not redraw the screen's view (the
     * topic list's own list invalidates its screen the same way). Null while no screen has set it.
     */
    public void setOnScrolled(Runnable onScrolled) {
        this.onScrolled = onScrolled;
    }

    /**
     * The controls' occupied height (the bar's measured height, status bar included) and the
     * navigation bar's. The panel's own container is full height now - the results reach behind the
     * bar - so the capsule and every page's first-row padding are placed against these, and a late
     * window inset moves them with the list instead of leaving a clip band behind.
     */
    public void setInsets(int topInset, int bottomInset) {
        this.topInset = topInset;
        this.bottomInset = bottomInset;
        if (tabsContainer != null) {
            ViewGroup.LayoutParams params = tabsContainer.getLayoutParams();
            if (params instanceof ViewGroup.MarginLayoutParams
                    && ((ViewGroup.MarginLayoutParams) params).topMargin != topInset) {
                ((ViewGroup.MarginLayoutParams) params).topMargin = topInset;
                tabsContainer.setLayoutParams(params);
            }
        }
        for (Page page : pages) {
            page.applyInsets(topInset, bottomInset);
        }
    }

    /**
     * The result-only content the screen's header glass records: the pages and their rows, without
     * the capsule that floats over them. The topic list hands it to the screen's {@link
     * GlassPanelHost} while the search is up.
     */
    public View resultsView() {
        return pager;
    }

    /**
     * The reader's query, debounced the way upstream waits: the site is asked once the typing
     * stops, and an answer to a query the reader has since changed is dropped.
     */
    public void search(String text) {
        if (destroyed) {
            return;
        }
        query = text == null ? "" : text.trim();
        requestGeneration++;
        hasMore = false;
        loadingMore = false;
        moreFailure = null;
        if (pendingSearch != null) {
            AndroidUtilities.cancelRunOnUIThread(pendingSearch);
            pendingSearch = null;
        }
        topicHits.clear();
        postHits.clear();
        userHits.clear();
        topicPeers.clear();
        postPeers.clear();
        userPeers.clear();
        for (int page = PAGE_TOPICS; page <= PAGE_USERS; page++) {
            pages.get(page).listView.scrollToPosition(0);
            if (page == PAGE_USERS ? query.isEmpty() : asked().isEmpty()) {
                pages.get(page).showIdle();
            } else {
                pages.get(page).showLoading();
            }
        }
        applySiteLists();
        if (asked().isEmpty()) {
            return;
        }
        if (!categoriesLoaded) {
            pages.get(PAGE_CATEGORIES).showLoading();
        }
        if (!tagsLoaded) {
            pages.get(PAGE_TAGS).showLoading();
        }
        ensureSiteLists();
        pendingSearch = () -> {
            pendingSearch = null;
            askTheSite();
        };
        AndroidUtilities.runOnUIThread(pendingSearch, SEARCH_DELAY_MS);
    }

    /** What the site is asked: the reader's words, then the conditions they picked. */
    private String asked() {
        return (query + " " + filters).trim();
    }

    /** The picked conditions changed; the words in the field are asked again with them. */
    public void setFilters(String filters) {
        this.filters = filters;
        search(query);
    }

    /** The search opened: the reader's last searches stand where the hits will. */
    public void loadRecent() {
        if (container == null || destroyed || clearingHistory) {
            return;
        }
        int generation = ++historyGeneration;
        DiscourseLoader.INSTANCE.recentSearches(container, terms -> {
            if (generation == historyGeneration) showRecent(terms);
            return kotlin.Unit.INSTANCE;
        }, error -> {
            // A site without a search log, or a device key: there is no history to offer.
            FileLog.e("recent searches failed", error);
            if (generation == historyGeneration) showRecent(java.util.Collections.emptyList());
            return kotlin.Unit.INSTANCE;
        });
    }

    public void resetHistory() {
        historyGeneration++;
        clearingHistory = false;
        showRecent(java.util.Collections.emptyList());
    }

    private void showRecent(List<String> terms) {
        if (destroyed) {
            return;
        }
        recent.clear();
        recent.addAll(terms);
        if (asked().isEmpty()) {
            pages.get(PAGE_TOPICS).showIdle();
        }
    }

    private void confirmClearRecent() {
        if (destroyed || clearingHistory || recent.isEmpty()) return;
        int generation = historyGeneration;
        delegate.confirmClearHistory(() -> {
            if (!destroyed && generation == historyGeneration && !recent.isEmpty()) clearRecent();
        });
    }

    private void clearRecent() {
        // Fence reads that started before confirmation, even across closing and reopening search.
        int generation = ++historyGeneration;
        clearingHistory = true;
        DiscourseLoader.INSTANCE.clearRecentSearches(container, () -> {
            if (!destroyed && generation == historyGeneration) resetHistory();
            return kotlin.Unit.INSTANCE;
        }, error -> {
            if (!destroyed && generation == historyGeneration) {
                clearingHistory = false;
                delegate.clearingHistoryFailed(error);
            }
            return kotlin.Unit.INSTANCE;
        });
    }

    /** DialogsActivity:7550 and SearchViewPager:1233 reset on entry, not while the old page fades out. */
    public void reset() {
        clear();
        pager.setPosition(PAGE_TOPICS);
        tabsView.selectTabWithId(PAGE_TOPICS, 1f);
        for (Page page : pages) {
            ((LinearLayoutManager) page.listView.getLayoutManager()).scrollToPositionWithOffset(0, 0);
        }
    }

    /** The search is closing: drop what is pending and put the pages back to their idle state. */
    public void clear() {
        if (!clearingHistory) historyGeneration++;
        filters = "";
        search("");
    }

    /** The owning fragment is gone; queued work must not update its retained views. */
    public void destroy() {
        destroyed = true;
        requestGeneration++;
        if (pendingSearch != null) {
            AndroidUtilities.cancelRunOnUIThread(pendingSearch);
            pendingSearch = null;
        }
        for (Page page : pages) {
            page.itemsEnterAnimator.cancel();
        }
    }

    /** Keep the action with the failed read: other tabs can receive different answers. */
    private final class SearchFailure {
        final String text;
        final SessionUiAction action;
        final int generation = requestGeneration;

        SearchFailure(Throwable error, boolean footer) {
            SessionUiState state = SessionUi.stateForLoadFailure(error);
            action = SessionUi.action(state);
            switch (TopicLoadFailure.of(error)) {
                case RateLimited:
                    text = getContext().getString(R.string.topic_failed_rate_limited);
                    break;
                case Unknown:
                    text = footer ? "加载失败，点击重试" : getContext().getString(R.string.search_failed);
                    break;
                default:
                    text = SessionUi.text(getContext(), state).toString();
            }
        }

        void resolve(Runnable retry) {
            if (destroyed || generation != requestGeneration) return;
            if (action == SessionUiAction.Retry) {
                retry.run();
            } else {
                delegate.recoverSearch(action == SessionUiAction.OpenVerification, () -> {
                    if (!destroyed && generation == requestGeneration) retry.run();
                });
            }
        }
    }

    /** The capsule arrives and leaves with the search animation, from 0.98 of its size. */
    public void setTabsVisibility(float factor) {
        tabsContainer.setAlpha(factor);
        float scale = 0.98f + 0.02f * factor;
        tabsContainer.setScaleX(scale);
        tabsContainer.setScaleY(scale);
        tabsContainer.setVisibility(factor > 0 ? View.VISIBLE : View.GONE);
    }

    /** Re-reads the theme colours, for the day/night switch. */
    public void updateColors() {
        // The capsule's own drawable is recoloured by the screen's host ({@code GlassPanelHost}
        // owns every drawable made from it), so only this panel's page colour is read here.
        setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite, resourcesProvider));
        tabsContainer.updateColors();
        for (Page page : pages) {
            page.notifyRows();
            // The pages are not rebuilt on the switch, so the empty view's text takes the new
            // colours the way upstream's own search re-applies them (FilteredSearchView:1965-1966).
            page.updateEmptyViewColors();
        }
    }

    /** One page's list, for the render harness and the screen's own checks. */
    RecyclerListView pageList(int page) {
        return pages.get(page).listView;
    }

    /** One page's shimmer view, for the render harness and the screen's own checks. */
    FlickerLoadingView pageLoadingView(int page) {
        return (FlickerLoadingView) pages.get(page).emptyView.progressView;
    }

    private void askTheSite() {
        final String asked = asked();
        if (container == null || destroyed || asked.isEmpty()) {
            return;
        }
        final int generation = ++requestGeneration;
        hasMore = false;
        loadingMore = false;
        moreFailure = null;
        ensureSiteLists();
        pages.get(PAGE_TOPICS).showLoading();
        pages.get(PAGE_POSTS).showLoading();
        // The site's own lists are read once; until that read has answered their pages shimmer
        // too, with the row type upstream's own search list uses for its hashtag rows.
        if (!categoriesLoaded) {
            pages.get(PAGE_CATEGORIES).showLoading();
        }
        if (!tagsLoaded) {
            pages.get(PAGE_TAGS).showLoading();
        }
        if (!query.isEmpty()) {
            askForPeople(generation);
        }
        DiscourseLoader.INSTANCE.search(container, asked, 1, result -> {
            if (!destroyed && generation == requestGeneration) {
                applyResults(result);
            }
            return kotlin.Unit.INSTANCE;
        }, error -> {
            FileLog.e("search failed", error);
            if (!destroyed && generation == requestGeneration) {
                pages.get(PAGE_TOPICS).showFailure(error);
                pages.get(PAGE_POSTS).showFailure(error);
            }
            return kotlin.Unit.INSTANCE;
        });
    }

    /** People have a route of their own; the search route answers topics and posts only. */
    private void askForPeople(int generation) {
        pages.get(PAGE_USERS).showLoading();
        DiscourseLoader.INSTANCE.searchPeople(container, query, people -> {
            if (destroyed || generation != requestGeneration) {
                return kotlin.Unit.INSTANCE;
            }
            userHits.clear();
            userHits.addAll(people);
            userPeers.clear();
            for (SearchUserSummary person : userHits) {
                userPeers.add(DiscourseAvatars.INSTANCE.user(
                        person.getUsername(), person.getName(), person.getAvatarTemplate(),
                        container.getBaseUrl(), person.getAnimatedAvatarUrl()));
            }
            pages.get(PAGE_USERS).showResults();
            fetchAvatars();
            return kotlin.Unit.INSTANCE;
        }, error -> {
            FileLog.e("people search failed", error);
            if (!destroyed && generation == requestGeneration) {
                pages.get(PAGE_USERS).showFailure(error);
            }
            return kotlin.Unit.INSTANCE;
        });
    }

    private void applyResults(SearchResult result) {
        topicHits.clear();
        postHits.clear();
        topicPeers.clear();
        postPeers.clear();
        nextPage = 1;
        append(result);
        pages.get(PAGE_TOPICS).showResults();
        pages.get(PAGE_POSTS).showResults();
    }

    /** One page behind what is shown; a hit the site moved between two pages is not drawn twice. */
    private void append(SearchResult result) {
        final String baseUrl = container.getBaseUrl();
        for (TopicSummary topic : result.getTopics()) {
            if (topicHits.stream().noneMatch(hit -> hit.getId() == topic.getId())) {
                topicHits.add(topic);
                topicPeers.add(DiscourseRows.topicAuthor(topic, baseUrl));
            }
        }
        for (TopicSummary post : result.getPosts()) {
            if (postHits.stream().noneMatch(hit ->
                    java.util.Objects.equals(hit.getTargetPostId(), post.getTargetPostId()))) {
                postHits.add(post);
                postPeers.add(DiscourseRows.topicAuthor(post, baseUrl));
            }
        }
        nextPage++;
        hasMore = result.getHasMore() && nextPage <= LAST_PAGE;
        fetchAvatars();
    }

    private void loadMore() {
        if (!hasMore || loadingMore || destroyed) {
            return;
        }
        final int generation = requestGeneration;
        loadingMore = true;
        moreFailure = null;
        notifyHits();
        DiscourseLoader.INSTANCE.search(container, asked(), nextPage, result -> {
            if (!destroyed && generation == requestGeneration) {
                loadingMore = false;
                append(result);
                notifyHits();
            }
            return kotlin.Unit.INSTANCE;
        }, error -> {
            FileLog.e("search page failed", error);
            if (!destroyed && generation == requestGeneration) {
                loadingMore = false;
                moreFailure = new SearchFailure(error, true);
                notifyHits();
            }
            return kotlin.Unit.INSTANCE;
        });
    }

    private void notifyHits() {
        pages.get(PAGE_TOPICS).notifyRows();
        pages.get(PAGE_POSTS).notifyRows();
    }

    /**
     * The site's categories and tags, read once and narrowed to the query here: neither list has a
     * search endpoint of its own, and upstream narrows its own folders the same way.
     */
    private void ensureSiteLists() {
        if (container == null) {
            return;
        }
        if (!categoriesRequested) {
            categoriesRequested = true;
            DiscourseLoader.INSTANCE.categories(container,
                    loaded -> {
                        if (destroyed) {
                            return kotlin.Unit.INSTANCE;
                        }
                        allCategories.clear();
                        allCategories.addAll(loaded);
                        categoriesLoaded = true;
                        applySiteLists();
                        return kotlin.Unit.INSTANCE;
                    },
                    error -> {
                        if (destroyed) {
                            return kotlin.Unit.INSTANCE;
                        }
                        categoriesRequested = false;
                        FileLog.e("search categories failed", error);
                        if (!asked().isEmpty() && !categoriesLoaded) {
                            pages.get(PAGE_CATEGORIES).showFailure(error);
                        }
                        return kotlin.Unit.INSTANCE;
                    });
        }
        if (!tagsRequested) {
            tagsRequested = true;
            DiscourseLoader.INSTANCE.tags(container,
                    loaded -> {
                        if (destroyed) {
                            return kotlin.Unit.INSTANCE;
                        }
                        allTags.clear();
                        allTags.addAll(loaded);
                        tagsLoaded = true;
                        applySiteLists();
                        return kotlin.Unit.INSTANCE;
                    },
                    error -> {
                        if (destroyed) {
                            return kotlin.Unit.INSTANCE;
                        }
                        tagsRequested = false;
                        FileLog.e("search tags failed", error);
                        if (!asked().isEmpty() && !tagsLoaded) {
                            pages.get(PAGE_TAGS).showFailure(error);
                        }
                        return kotlin.Unit.INSTANCE;
                    });
        }
    }

    /** What the site lists show for the query in the field: a name that contains it, or all. */
    private void applySiteLists() {
        categoryHits.clear();
        tagHits.clear();
        String needle = query.toLowerCase(Locale.ROOT);
        for (CategorySummary category : allCategories) {
            if (needle.isEmpty() || category.getName().toLowerCase(Locale.ROOT).contains(needle)) {
                categoryHits.add(category);
            }
        }
        for (Tag tag : allTags) {
            if (needle.isEmpty() || tag.getName().toLowerCase(Locale.ROOT).contains(needle)) {
                tagHits.add(tag);
            }
        }
        // Each page reports for itself: one list answering does not end the other's shimmer.
        if (categoriesLoaded) {
            pages.get(PAGE_CATEGORIES).showResults();
        } else if (query.isEmpty()) {
            pages.get(PAGE_CATEGORIES).showIdle();
        }
        if (tagsLoaded) {
            pages.get(PAGE_TAGS).showResults();
        } else if (query.isEmpty()) {
            pages.get(PAGE_TAGS).showIdle();
        }
    }

    /**
     * The rows draw the author's initials until their picture is on disk, so each row's avatar is
     * fetched once and the page is re-bound when it lands.
     */
    private void fetchAvatars() {
        if (container == null) {
            return;
        }
        String baseUrl = container.getBaseUrl();
        fetchAvatarsFor(topicHits, topicPeers, baseUrl);
        fetchAvatarsFor(postHits, postPeers, baseUrl);
        for (int index = 0; index < userHits.size() && index < userPeers.size(); index++) {
            String url = DiscourseAvatars.INSTANCE.url(
                    userHits.get(index).getAvatarTemplate(), baseUrl, DiscourseAvatars.DEFAULT_SIZE);
            fetchAvatar(url, userPeers.get(index));
        }
    }

    private void fetchAvatarsFor(List<TopicSummary> hits, List<TLRPC.User> peers, String baseUrl) {
        for (int index = 0; index < hits.size() && index < peers.size(); index++) {
            String url = DiscourseAvatars.INSTANCE.url(
                    hits.get(index).getAuthorAvatarTemplate(), baseUrl, DiscourseAvatars.DEFAULT_SIZE);
            fetchAvatar(url, peers.get(index));
        }
    }

    private void fetchAvatar(String url, TLRPC.User peer) {
        if (url == null || peer == null || DiscourseAvatars.INSTANCE.isCached(peer)) {
            return;
        }
        DiscourseLoader.INSTANCE.cacheAvatar(container, url, peer, () -> {
            if (!destroyed) {
                for (int page = PAGE_TOPICS; page <= PAGE_USERS; page++) {
                    pages.get(page).notifyRows();
                }
            }
            return kotlin.Unit.INSTANCE;
        });
    }

    /**
     * Upstream's own shimmer rows per kind of result: the message/dialog search list loads with
     * the dialog row (DialogsSearchAdapter:1628-1629), the people list with the profile search
     * cell (SearchAdapter:375-377), and the site's category/tag lists are the rows of upstream's
     * global search list, whose loading row is the same dialog row.
     */
    private static int upstreamLoadingViewType(int kind) {
        if (kind == PAGE_USERS) {
            return FlickerLoadingView.PROFILE_SEARCH_CELL;
        }
        return FlickerLoadingView.DIALOG_TYPE;
    }

    /** The pager's own pages: five of them, one kind of hit each. */
    private class PagesAdapter extends ViewPagerFixed.Adapter {

        @Override
        public int getItemCount() {
            return PAGE_COUNT;
        }

        @Override
        public int getItemViewType(int position) {
            return position;
        }

        @Override
        public View createView(int viewType) {
            return pages.get(viewType).container;
        }

        @Override
        public void bindView(View view, int position, int viewType) {
            // Each page's own adapter draws its rows; nothing changes when the pager re-binds one.
        }

        @Override
        public int getItemId(int position) {
            return position;
        }

        @Override
        public CharSequence getItemTitle(int position) {
            return pages.get(position).title;
        }
    }

    /** One page: its list, its empty/loading view, and the rows the site answered with. */
    private class Page {

        final int kind;
        final CharSequence title;
        final FrameLayout container;
        final RecyclerListView listView;
        final StickerEmptyView emptyView;
        final PageAdapter adapter;
        final RecyclerItemsEnterAnimator itemsEnterAnimator;
        final FlickerLoadingView loadingView;

        Page(int kind, CharSequence title) {
            this.kind = kind;
            this.title = title;
            Context context = getContext();
            container = new FrameLayout(context);
            listView = new RecyclerListView(context);
            listView.setLayoutManager(new LinearLayoutManager(context));
            adapter = new PageAdapter(kind);
            listView.setAdapter(adapter);
            boolean links = kind == PAGE_TOPICS || kind == PAGE_POSTS;
            DiscourseRows.enableRowActions(listView, links || kind == PAGE_USERS);
            listView.setVerticalScrollBarEnabled(false);
            listView.setClipToPadding(false);
            itemsEnterAnimator = new RecyclerItemsEnterAnimator(listView, true);
            listView.setOnItemClickListener((view, position) -> adapter.open(position));
            if (links) {
                listView.setOnItemLongClickListener(delegate.resultLongPress((view, position) -> {
                    List<TopicSummary> hits = kind == PAGE_POSTS ? postHits : topicHits;
                    if (!(view instanceof DialogCell) || position < 0 || position >= hits.size()
                            || adapter.showsRecent()) return null;
                    return hits.get(position);
                }));
            } else if (kind == PAGE_USERS) {
                listView.setOnItemLongClickListener(delegate.personLongPress(position ->
                        position < userHits.size() ? userHits.get(position) : null));
            }

            loadingView = new FlickerLoadingView(context, resourcesProvider);
            loadingView.setViewType(upstreamLoadingViewType(kind));
            // The pill capsule floats over the rows the way the home strip does: the pages keep
            // the capsule's height as padding, so the first row starts under it and the rows
            // scroll beneath (DialogsActivity's own search page padding, 14014-14026). The padding
            // is re-derived from the bar's height by applyInsets, so a late window inset moves it
            // with the list instead of leaving a clip band under the controls.
            applyInsets(topInset, bottomInset);
            emptyView = new StickerEmptyView(
                    context, loadingView, StickerEmptyView.STICKER_TYPE_SEARCH, resourcesProvider);
            emptyView.subtitle.setVisibility(View.GONE);
            emptyView.addView(loadingView, 0);
            emptyView.showProgress(true, false);
            container.addView(emptyView, LayoutHelper.createFrame(
                    LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
            container.addView(listView, LayoutHelper.createFrame(
                    LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
            listView.setAnimateEmptyView(true, RecyclerListView.EMPTY_VIEW_ANIMATION_TYPE_ALPHA);
            listView.setEmptyView(emptyView);
            // A row that moved is a row the header's glass has to re-record (the topic list's own
            // list invalidates its screen on every scrolled frame, 881-890).
            listView.addOnScrollListener(new RecyclerView.OnScrollListener() {
                @Override
                public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                    // SearchViewPager:317-323. The list shares the field's window token; hiding
                    // the IME does not clear focus, change the query or drop the chips.
                    if (!destroyed && newState == RecyclerView.SCROLL_STATE_DRAGGING && recyclerView.isShown()) {
                        AndroidUtilities.hideKeyboard(recyclerView);
                    }
                }

                @Override
                public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                    if (onScrolled != null) {
                        onScrolled.run();
                    }
                    // The next page is asked for ten rows ahead, as the home list does it.
                    if ((kind == PAGE_TOPICS || kind == PAGE_POSTS) && moreFailure == null
                            && ((LinearLayoutManager) listView.getLayoutManager()).findLastVisibleItemPosition()
                            >= adapter.getItemCount() - 10) {
                        // Posted, because a list cannot change while it scrolls; by then the page
                        // may have failed, and a failed one waits for a tap.
                        listView.post(() -> {
                            if (moreFailure == null) {
                                loadMore();
                            }
                        });
                    }
                }
            });
            showIdle();
        }

        /**
         * The first row's slot: the bar's own height plus the capsule's, so the rows rest on the
         * controls' lower edge; the bottom keeps the last row reachable above the navigation bar.
         * The list is not clipped to its padding, so a scrolled row is drawn up behind the header
         * instead of stopping under the controls.
         */
        void applyInsets(int topInset, int bottomInset) {
            listView.setPadding(0,
                    topInset + AndroidUtilities.dp(TABS_HEIGHT_DP) + AndroidUtilities.dp(4),
                    0, bottomInset + AndroidUtilities.dp(4));
            if (loadingView != null) {
                loadingView.setPaddingTop(listView.getPaddingTop());
            }
        }

        void notifyRows() {
            adapter.notifyDataSetChanged();
        }

        /** The rows changed: the list is told, and the empty view follows what is there now. */
        private void refresh(boolean loading, String emptyTitle, OnClickListener onClick) {
            itemsEnterAnimator.cancel();
            emptyView.setOnClickListener(onClick);
            emptyView.setClickable(onClick != null);
            emptyView.title.setText(emptyTitle);
            emptyView.showProgress(loading, listView.isAttachedToWindow());
            adapter.notifyDataSetChanged();
        }

        /** Nothing asked yet: the empty view says how to start. */
        void showIdle() {
            refresh(false, getContext().getString(R.string.search_idle), null);
        }

        /** The site is being asked: upstream's flicker skeleton runs while the answer is on its way. */
        void showLoading() {
            refresh(true, getContext().getString(R.string.search_idle), null);
        }

        /** An answer arrived; the empty view only remains if it has nothing for this page. */
        void showResults() {
            refresh(false, getContext().getString(R.string.search_no_results), view -> askTheSite());
            if (listView.isAttachedToWindow() && adapter.getItemCount() > 0) {
                itemsEnterAnimator.showItemsAnimated(0);
            }
        }

        void showFailure(Throwable error) {
            SearchFailure failure = new SearchFailure(error, false);
            refresh(false, failure.text, view -> failure.resolve(SearchPanel.this::askTheSite));
        }

        /** The day/night switch keeps these pages; their colours are re-applied in place. */
        void updateEmptyViewColors() {
            emptyView.title.setTextColor(
                    Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, resourcesProvider));
            emptyView.subtitle.setTextColor(
                    Theme.getColor(Theme.key_windowBackgroundWhiteGrayText, resourcesProvider));
            emptyView.invalidate();
        }
    }

    /** The rows of one page, drawn by the cell that fits the kind of hit it is. */
    private class PageAdapter extends RecyclerListView.SelectionAdapter {

        private final int kind;

        private static final int VIEW_TYPE_HIT = 0;
        private static final int VIEW_TYPE_MORE = 1;
        private static final int VIEW_TYPE_RECENT_HEADER = 2;
        private static final int VIEW_TYPE_RECENT = 3;

        PageAdapter(int kind) {
            this.kind = kind;
        }

        /** Nothing is asked, so the first page lists the reader's last searches under a header. */
        private boolean showsRecent() {
            return kind == PAGE_TOPICS && asked().isEmpty() && !recent.isEmpty();
        }

        @Override
        public int getItemViewType(int position) {
            if (showsRecent()) {
                return position == 0 ? VIEW_TYPE_RECENT_HEADER : VIEW_TYPE_RECENT;
            }
            return kind == PAGE_TOPICS && position == topicHits.size()
                    || kind == PAGE_POSTS && position == postHits.size() ? VIEW_TYPE_MORE : VIEW_TYPE_HIT;
        }

        /** The footer stands under rows only: a page with none has its own loading and empty states. */
        private int withFooter(int hits) {
            return hits > 0 && hasMore ? hits + 1 : hits;
        }

        /** The row that was tapped, sent to the screen as the thing it stands for. */
        private void open(int position) {
            final int type = getItemViewType(position);
            if (type == VIEW_TYPE_RECENT) {
                delegate.searchAgain(recent.get(position - 1));
                return;
            }
            if (type == VIEW_TYPE_MORE) {
                if (moreFailure != null) moreFailure.resolve(SearchPanel.this::loadMore);
                return;
            }
            switch (kind) {
                case PAGE_TOPICS:
                    if (position < topicHits.size()) {
                        delegate.openTopic(topicHits.get(position));
                    }
                    break;
                case PAGE_POSTS:
                    if (position < postHits.size()) {
                        delegate.openTopic(postHits.get(position));
                    }
                    break;
                case PAGE_USERS:
                    if (position < userHits.size()) {
                        delegate.openPerson(userHits.get(position));
                    }
                    break;
                case PAGE_CATEGORIES:
                    if (position < categoryHits.size()) {
                        delegate.filterByCategory(categoryHits.get(position));
                    }
                    break;
                case PAGE_TAGS:
                    if (position < tagHits.size()) {
                        delegate.filterByTag(tagHits.get(position));
                    }
                    break;
                default:
                    break;
            }
        }

        @Override
        public int getItemCount() {
            switch (kind) {
                case PAGE_TOPICS:
                    return showsRecent() ? recent.size() + 1 : withFooter(topicHits.size());
                case PAGE_POSTS:
                    return withFooter(postHits.size());
                case PAGE_USERS:
                    return userHits.size();
                case PAGE_CATEGORIES:
                    return categoryHits.size();
                case PAGE_TAGS:
                    return tagHits.size();
                default:
                    return 0;
            }
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Context context = parent.getContext();
            if (viewType != VIEW_TYPE_HIT) {
                final View row = viewType == VIEW_TYPE_MORE ? new TextSettingsCell(context, resourcesProvider)
                        : viewType == VIEW_TYPE_RECENT ? new TextCell(context, resourcesProvider)
                        : new GraySectionCell(context, resourcesProvider);
                row.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        AndroidUtilities.dp(viewType == VIEW_TYPE_RECENT_HEADER ? 32 : 50)));
                return new RecyclerListView.Holder(row);
            }
            if (kind == PAGE_USERS) {
                // The cell upstream draws a person with in its own search results.
                ProfileSearchCell cell = new ProfileSearchCell(context, resourcesProvider);
                cell.setLayoutParams(new RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                return new RecyclerListView.Holder(cell);
            }
            if (kind == PAGE_CATEGORIES || kind == PAGE_TAGS) {
                // Upstream's own search-result tag row: one line, the tag, a divider.
                HashtagSearchCell cell = new HashtagSearchCell(context);
                cell.setLayoutParams(new RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, AndroidUtilities.dp(49)));
                return new RecyclerListView.Holder(cell);
            }
            // A topic hit and a post hit are both a topic: the row the topic list draws, with the
            // excerpt the site sent. A post hit's excerpt is the post's own blurb.
            DialogCell cell = new DialogCell(null, context, false, false, 0, resourcesProvider);
            cell.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, AndroidUtilities.dp(72)));
            return new RecyclerListView.Holder(cell);
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            switch (holder.getItemViewType()) {
                case VIEW_TYPE_MORE:
                    holder.itemView.setEnabled(isEnabled(holder));
                    ((TextSettingsCell) holder.itemView).setText(
                            moreFailure == null ? "正在加载…" : moreFailure.text.replace('\n', '，'), false);
                    return;
                case VIEW_TYPE_RECENT_HEADER:
                    ((GraySectionCell) holder.itemView).setText("最近搜索", "清除", view -> confirmClearRecent());
                    return;
                case VIEW_TYPE_RECENT:
                    ((TextCell) holder.itemView).setTextAndIcon(recent.get(position - 1),
                            org.telegram.messenger.R.drawable.msg_recent, position < recent.size());
                    return;
                default:
                    break;
            }
            if (kind == PAGE_USERS) {
                ProfileSearchCell cell = (ProfileSearchCell) holder.itemView;
                SearchUserSummary person = userHits.get(position);
                TLRPC.User peer = position < userPeers.size() ? userPeers.get(position) : null;
                cell.setData(peer, null, highlight(person.getName()), highlight("@" + person.getUsername()), false, false);
                cell.useSeparator = position < getItemCount() - 1;
                bindAvatar(cell.avatarImage, peer);
                return;
            }
            if (kind == PAGE_CATEGORIES) {
                HashtagSearchCell cell = (HashtagSearchCell) holder.itemView;
                cell.setText(highlight(CategoryLabels.of(categoryHits.get(position))));
                cell.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, resourcesProvider));
                cell.setNeedDivider(position < getItemCount() - 1);
                return;
            }
            if (kind == PAGE_TAGS) {
                HashtagSearchCell cell = (HashtagSearchCell) holder.itemView;
                cell.setText(highlight("#" + tagHits.get(position).getName()));
                cell.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, resourcesProvider));
                cell.setNeedDivider(position < getItemCount() - 1);
                return;
            }
            boolean postHit = kind == PAGE_POSTS;
            List<TopicSummary> hits = postHit ? postHits : topicHits;
            List<TLRPC.User> peers = postHit ? postPeers : topicPeers;
            TopicSummary topic = hits.get(position);
            DialogCell cell = (DialogCell) holder.itemView;
            TLRPC.User peer = peers.get(position);
            MessagesController.getInstance(0).putUser(peer, true);
            DialogCell.CustomDialog row = DiscourseRows.topicRow(topic, false);
            TLRPC.TL_message message = new TLRPC.TL_message();
            message.id = (int) (topic.getTargetPostId() == null ? topic.getId() : topic.getTargetPostId());
            message.date = row.date;
            message.message = row.message;
            message.from_id = DiscourseRows.replierPeer(topic.getAuthorUsername());
            message.peer_id = message.from_id;
            HashMap<Long, TLRPC.User> users = new HashMap<>();
            users.put(peer.id, peer);
            MessageObject object = DiscourseRows.messageObject(message, users);
            object.setQuery(query);
            cell.setTitleOverride(topic.getTitle());
            cell.setDialog(peer.id, object, row.date, false, false);
            DiscourseRows.describeDialog(cell, row);
            cell.useSeparator = position < getItemCount() - 1;
            bindAvatar(cell.avatarImage, peer);
        }

        private CharSequence highlight(CharSequence text) {
            CharSequence marked = AndroidUtilities.highlightText(text, query.toLowerCase(Locale.ROOT), resourcesProvider);
            return marked == null ? text : marked;
        }

        private void bindAvatar(org.telegram.messenger.ImageReceiver avatarImage, TLRPC.User peer) {
            if (avatarImage == null || peer == null) {
                return;
            }
            ImageLocation location = DiscourseAvatars.INSTANCE.imageLocation(peer);
            if (location != null) {
                // The row's own drawable (the initials) stays as the placeholder.
                avatarImage.setImage(location, "50_50", null, null, peer, 0);
            }
        }

        @Override
        public boolean isEnabled(RecyclerView.ViewHolder holder) {
            if (holder.getItemViewType() == VIEW_TYPE_MORE) return hasMore && moreFailure != null && !loadingMore;
            return holder.getItemViewType() != VIEW_TYPE_RECENT_HEADER;
        }
    }
}
