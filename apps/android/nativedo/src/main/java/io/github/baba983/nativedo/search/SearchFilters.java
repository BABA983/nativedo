package io.github.baba983.nativedo.search;

import android.view.View;

import org.telegram.messenger.FileLog;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Adapters.FiltersView;
import org.telegram.ui.Components.AlertsCreator;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.FragmentSearchField;
import org.telegram.ui.Components.ItemOptions;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import io.github.baba983.nativedo.core.di.AppContainer;
import io.github.baba983.nativedo.core.model.CategorySummary;
import io.github.baba983.nativedo.core.model.Tag;
import io.github.baba983.nativedo.topic.DiscourseLoader;
import io.github.baba983.nativedo.topic.SearchPickerSheet;

/**
 * The conditions a site search can carry beside its words: a category, a tag, an author and an age.
 * Each picked one is a chip in upstream's own search field, taken off the way upstream's are, and is
 * sent as the site's own search syntax.
 */
public final class SearchFilters implements FragmentSearchField.SearchFiltersListener {

    private static final int CATEGORY = 100;
    private static final int TAG = 101;
    private static final int AUTHOR = 102;
    private static final int AGE = 103;

    private static final String[] AGES = {"不限时间", "最近一天", "最近一周", "最近一个月", "最近一年"};
    /** `after:N` is N days back, counted from the start of the site's day. */
    private static final int[] AGE_DAYS = {0, 1, 7, 30, 365};

    /** One condition: its chip, and what the site is sent for it. */
    private static final class Picked {
        final FiltersView.MediaFilterData chip;
        final Object value;
        final String term;

        Picked(FiltersView.MediaFilterData chip, Object value, String term) {
            this.chip = chip;
            this.value = value;
            this.term = term;
        }
    }

    private final BaseFragment fragment;
    private final FragmentSearchField field;
    private final AppContainer container;
    private final Runnable onChanged;
    private final Map<Integer, Picked> picked = new TreeMap<>();
    private int generation;

    public SearchFilters(BaseFragment fragment, FragmentSearchField field, AppContainer container, Runnable onChanged) {
        this.fragment = fragment;
        this.field = field;
        this.container = container;
        this.onChanged = onChanged;
        field.setSearchFiltersListener(this);
    }

    /** The conditions as the site reads them, or nothing. */
    public String terms() {
        StringBuilder terms = new StringBuilder();
        for (Picked condition : picked.values()) {
            terms.append(terms.length() == 0 ? "" : " ").append(condition.term);
        }
        return terms.toString();
    }

    public void showMenu(View anchor) {
        // Bind the menu itself as well as its requests and sheets to this search.
        int search = generation;
        ItemOptions.makeOptions(fragment, anchor)
                .add(R.drawable.msg_folders, "分类", () -> pickCategory(search))
                .add(R.drawable.menu_tag_filter, "标签", () -> pickTag(search))
                .add(R.drawable.msg_contacts, "作者", () -> pickAuthor(search))
                .add(R.drawable.msg_calendar2, "时间", () -> pickAge(search))
                .show();
    }

    private boolean current(int search) {
        return search == generation && !fragment.isFinished && fragment.getParentActivity() != null;
    }

    /** The search is closing: the next one starts with no conditions. */
    public void clear() {
        generation++;
        picked.clear();
        field.clearSearchFilters();
    }

    @Override
    public void onSearchFilterCleared(FiltersView.MediaFilterData chip) {
        Picked condition = picked.get(chip.filterType);
        if (condition != null && condition.chip == chip) {
            picked.remove(chip.filterType);
            onChanged.run();
        }
    }

    @Override
    public void hideActionMode() {
    }

    private void set(int search, int kind, int icon, String title, Object value, String term) {
        if (!current(search)) return;
        final Picked before = picked.remove(kind);
        if (before != null) {
            field.removeSearchFilter(before.chip);
        }
        if (value != null) {
            final FiltersView.MediaFilterData chip = new FiltersView.MediaFilterData(icon, title, null, kind);
            picked.put(kind, new Picked(chip, value, term));
            field.addSearchFilter(chip);
        }
        onChanged.run();
    }

    private Object valueOf(int kind) {
        final Picked condition = picked.get(kind);
        return condition == null ? null : condition.value;
    }

    private void pickCategory(int search) {
        if (!current(search)) return;
        final List<CategorySummary> cached = container.getCategoryStore().cachedCategories();
        if (!cached.isEmpty()) {
            showCategories(search, cached);
            return;
        }
        DiscourseLoader.INSTANCE.categories(container, loaded -> {
            showCategories(search, loaded);
            return kotlin.Unit.INSTANCE;
        }, error -> readFailed(search, error));
    }

    private void showCategories(int search, List<CategorySummary> categories) {
        if (current(search)) {
            fragment.showDialog(SearchPickerSheet.forCategories(fragment, categories,
                    (CategorySummary) valueOf(CATEGORY), category -> set(search, CATEGORY, R.drawable.msg_folders,
                            category.getName(), category, "category:" + category.getId())));
        }
    }

    private void pickTag(int search) {
        if (!current(search)) return;
        DiscourseLoader.INSTANCE.tags(container, tags -> {
            if (current(search)) {
                fragment.showDialog(SearchPickerSheet.forTags(fragment, tags, (Tag) valueOf(TAG), tag ->
                        set(search, TAG, R.drawable.menu_tag_filter, tag == null ? null : "#" + tag.getName(), tag,
                                tag == null ? null : "tags:" + tag.getName())));
            }
            return kotlin.Unit.INSTANCE;
        }, error -> readFailed(search, error));
    }

    private void pickAuthor(int search) {
        if (!current(search)) return;
        fragment.showDialog(new SearchAuthorSheet(fragment, container, username ->
                set(search, AUTHOR, R.drawable.search_users_filled, username, username, "@" + username)));
    }

    private void pickAge(int search) {
        if (!current(search)) return;
        final Object days = valueOf(AGE);
        int selected = 0;
        for (int index = 0; index < AGE_DAYS.length; index++) {
            if (days != null && (Integer) days == AGE_DAYS[index]) {
                selected = index;
            }
        }
        fragment.showDialog(AlertsCreator.createSingleChoiceDialog(fragment.getParentActivity(), AGES, "时间", selected,
                (dialog, which) -> set(search, AGE, R.drawable.search_date_filled, AGES[which],
                        which == 0 ? null : (Object) AGE_DAYS[which], "after:" + AGE_DAYS[which])));
    }

    private kotlin.Unit readFailed(int search, Throwable error) {
        if (current(search)) {
            FileLog.e("search condition list failed", error);
            BulletinFactory.of(fragment).createErrorBulletin("没能读到可选的条件，请重试").show();
        }
        return kotlin.Unit.INSTANCE;
    }
}
