package io.github.baba983.nativedo.topic;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.graphics.Rect;
import android.text.Editable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.utils.TextWatcherImpl;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Cells.GraySectionCell;
import org.telegram.ui.Components.BottomSheetWithRecyclerListView;
import org.telegram.ui.Components.FragmentSearchField;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

import io.github.baba983.nativedo.core.model.CategorySummary;
import io.github.baba983.nativedo.core.model.Tag;

/**
 * A searchable sheet: the home feed's tag filter and the new-topic category picker choose one, and
 * {@link TopicTagsSheet} builds a new topic's several tags on the same list.
 * It is built the way upstream's {@code CountrySelectBottomSheet} builds its list (a floating
 * search field and section header over a {@link UniversalAdapter}), minus its Telegram data and its
 * multi-select. One tap picks an option and closes the sheet; a clearable sheet's section offers
 * 清除 to drop the one in hand.
 */
public class SearchPickerSheet extends BottomSheetWithRecyclerListView {

    public interface Listener {
        /** The index of the reader's choice in the options, or -1 to drop the one in hand. */
        void onPicked(int index);
    }

    /** One row: what it shows, what a query matches, and the value on its right (or null). */
    public static final class Option {
        final CharSequence label;
        final String searchText;
        @Nullable final String value;

        public Option(CharSequence label, String searchText, @Nullable String value) {
            this.label = label;
            this.searchText = searchText.toLowerCase(Locale.ROOT);
            this.value = value;
        }
    }

    /** The home feed's tag filter: each tag with its topic count; null drops the tag in hand. */
    public static SearchPickerSheet forTags(BaseFragment fragment, List<Tag> tags, @Nullable Tag selected,
                                            Consumer<Tag> onPicked) {
        List<Option> options = new ArrayList<>();
        int checked = -1;
        for (int index = 0; index < tags.size(); index++) {
            Tag tag = tags.get(index);
            options.add(new Option("#" + tag.getName(), tag.getName(),
                    tag.getCount() > 0 ? String.valueOf(tag.getCount()) : null));
            if (selected != null && selected.getName().equals(tag.getName())) {
                checked = index;
            }
        }
        return new SearchPickerSheet(fragment, "按标签筛选", "搜索标签", "标签", options, checked,
                selected != null, index -> onPicked.accept(index < 0 ? null : tags.get(index)));
    }

    /** A new topic's category: each with the site's color dot, and a child names its parent. */
    public static SearchPickerSheet forCategories(BaseFragment fragment, List<CategorySummary> categories,
                                                  @Nullable CategorySummary selected,
                                                  Consumer<CategorySummary> onPicked) {
        List<Option> options = new ArrayList<>();
        int checked = -1;
        for (int index = 0; index < categories.size(); index++) {
            CategorySummary category = categories.get(index);
            String parent = null;
            Integer parentId = category.getParentCategoryId();
            for (CategorySummary other : categories) {
                if (parentId != null && other.getId() == parentId) {
                    parent = other.getName();
                }
            }
            options.add(new Option(CategoryLabels.of(category),
                    category.getName() + " " + category.getSlug() + (parent == null ? "" : " " + parent), parent));
            if (selected != null && selected.getId() == category.getId()) {
                checked = index;
            }
        }
        return new SearchPickerSheet(fragment, "选择分类", "搜索分类", "分类", options, checked,
                false, index -> {
                    if (index >= 0) {
                        onPicked.accept(categories.get(index));
                    }
                });
    }

    private final CharSequence title;
    private final List<Option> options;
    private final GraySectionCell section;
    private final String sectionTitle;
    private final boolean clearable;
    private final int selected;
    private final Listener listener;
    private String query = "";
    private UniversalAdapter adapter;
    private final FrameLayout searchContainer;
    private final Rect listClip = new Rect();

    public SearchPickerSheet(BaseFragment fragment, CharSequence title, String hint, String sectionTitle,
                             List<Option> options, int selected, boolean clearable, Listener listener) {
        super(fragment.getParentActivity(), fragment, true, true, false, false, false,
                ActionBarType.SLIDING, fragment.getResourceProvider());
        this.title = title;
        this.sectionTitle = sectionTitle;
        this.clearable = clearable;
        this.options = new ArrayList<>(options);
        this.selected = selected;
        this.listener = listener;
        // The base class read the title before this one was set.
        updateTitle();
        occupyNavigationBar = true;
        drawNavigationBar = false;
        showShadow = false;

        AndroidUtilities.enableEdgeToEdge(getWindow());
        FragmentSearchField searchField = new FragmentSearchField(getContext(), resourcesProvider);
        recyclerListView.setPadding(backgroundPaddingLeft, 0, backgroundPaddingLeft, AndroidUtilities.navigationBarHeight);
        recyclerListView.setClipToPadding(false);
        recyclerListView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                    AndroidUtilities.hideKeyboard(searchField.editText);
                }
            }

            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                followList();
            }
        });
        recyclerListView.setOnItemClickListener((view, position) -> {
            // Position 0 is the sheet's own header row; the adapter's items start after it.
            UItem item = position > 0 ? adapter.getItem(position - 1) : null;
            if (item == null || item.viewType != UniversalAdapter.VIEW_TYPE_RADIO
                    && item.viewType != UniversalAdapter.VIEW_TYPE_ROUND_CHECKBOX) {
                return;
            }
            pick(item.id);
        });

        searchField.editText.setHint(hint);
        searchField.editText.addTextChangedListener(new TextWatcherImpl() {
            @Override
            public void afterTextChanged(Editable s) {
                onQuery(s.toString().trim());
            }
        });
        section = new GraySectionCell(getContext(), 18, resourcesProvider);
        section.setTranslationY(dp(48));
        setHeading(sectionTitle);

        searchContainer = new FrameLayout(getContext());
        searchContainer.setPadding(backgroundPaddingLeft, 0, backgroundPaddingLeft, 0);
        searchContainer.addView(searchField, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 40, Gravity.TOP, 10, 0, 10, 0));
        searchContainer.addView(section, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 32, Gravity.TOP));
        containerView.addView(searchContainer, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 40 + 8 + 32, Gravity.TOP));

        recyclerListView.addItemDecoration(new RecyclerView.ItemDecoration() {
            @Override
            public void onDrawOver(@NonNull android.graphics.Canvas c, @NonNull RecyclerView parent, @NonNull RecyclerView.State state) {
                followList();
            }
        });
        adapter.update(false);
    }

    /** The id [createRow] gave the row, which is its index here; -1 is the section's 清除. */
    protected void pick(int index) {
        listener.onPicked(index);
        dismiss();
    }

    /** The search field's text changed: the rows are searched here. */
    protected void onQuery(String text) {
        query = text.toLowerCase(Locale.ROOT);
        adapter.update(true);
        // Only local filters use this heading. Remote pickers own their loading and retry actions.
        boolean empty = !query.isEmpty() && options.stream().noneMatch(option -> option.searchText.contains(query));
        setHeading(empty ? "没有找到结果" : sectionTitle);
    }

    private void setHeading(String heading) {
        if (clearable) section.setText(heading, "清除", v -> pick(-1));
        else section.setText(heading);
    }

    protected UItem createRow(int index, Option option) {
        // UniversalAdapter switches DialogRadioCell's radio to the opposite side for empty
        // values. Keep the value column even when this option has nothing to show there.
        String value = option.value == null || option.value.isEmpty() ? " " : option.value;
        UItem row = UItem.asRadio(index, option.label, value);
        row.checked = index == selected;
        return row;
    }

    /** Puts other rows in the sheet, for one whose site does the searching. */
    protected void setOptions(List<Option> next) {
        options.clear();
        options.addAll(next);
        adapter.update(true);
    }

    protected GraySectionCell section() {
        return section;
    }

    @Override
    protected CharSequence getTitle() {
        return title;
    }

    @Override
    protected RecyclerListView.SelectionAdapter createAdapter(RecyclerListView listView) {
        adapter = new UniversalAdapter(listView, getContext(), currentAccount, 0, true, this::fillItems, resourcesProvider);
        adapter.setApplyBackground(false);
        return adapter;
    }

    @Override
    protected void onContainerLayout(int l, int t, int r, int b) {
        super.onContainerLayout(l, t, r, b);
        followList();
    }

    /** The rows a query leaves, each a radio with its value; the option in hand is checked. */
    private void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        // The constructor's fields are not set yet while the base class builds the adapter.
        if (options == null) {
            return;
        }
        int room = AndroidUtilities.displaySize.y - ActionBar.getCurrentActionBarHeight();
        final int header = dp(8 + 40 + 8 + 32);
        items.add(UItem.asSpace(0, header));
        room -= header;
        for (int index = 0; index < options.size(); index++) {
            Option option = options.get(index);
            if (!query.isEmpty() && !option.searchText.contains(query)) {
                continue;
            }
            items.add(createRow(index, option));
            room -= dp(50);
        }
        // Enough space below a short result that the search field does not drop with the list.
        items.add(UItem.asSpace(1, Math.max(0, room)));
    }

    /** CountrySelectBottomSheet.checkUi_searchFieldY and _listViewClip: the field rides the list's top. */
    private void followList() {
        float top = AndroidUtilities.displaySize.y;
        for (int i = 0; i < recyclerListView.getChildCount(); ++i) {
            View child = recyclerListView.getChildAt(i);
            if (recyclerListView.getChildAdapterPosition(child) >= 1 && child.getY() < top) {
                top = child.getY();
            }
        }
        float y = Math.max(AndroidUtilities.statusBarHeight + ActionBar.getCurrentActionBarHeight(), top + dp(8));
        if (searchContainer.getTranslationY() != y) {
            searchContainer.setTranslationY(y);
        }
        int clipTop = AndroidUtilities.statusBarHeight + ActionBar.getCurrentActionBarHeight() + dp(56);
        if (listClip.top != clipTop || listClip.bottom != containerView.getMeasuredHeight()) {
            listClip.set(0, clipTop, containerView.getMeasuredWidth(), containerView.getMeasuredHeight());
            recyclerListView.setClipBounds(listClip);
            recyclerListView.invalidate();
        }
    }
}
