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

import io.github.baba983.nativedo.core.model.Tag;

/**
 * The home feed's tag filter: the site's tags in a sheet with a search field pinned over them,
 * built the way upstream's {@code CountrySelectBottomSheet} builds its list (a floating search
 * field and section header over a {@link UniversalAdapter}), minus its Telegram data and its
 * multi-select. One tap picks a tag and closes the sheet; the section's 清除 drops the one in hand.
 */
public class TagFilterSheet extends BottomSheetWithRecyclerListView {

    public interface Listener {
        /** The reader's choice: a tag, or null to drop the one in hand. */
        void onTagPicked(@Nullable Tag tag);
    }

    private final List<Tag> tags;
    private final Tag selected;
    private final Listener listener;
    private String query = "";
    private UniversalAdapter adapter;
    private final FrameLayout searchContainer;
    private final Rect listClip = new Rect();

    public TagFilterSheet(BaseFragment fragment, List<Tag> tags, @Nullable Tag selected, Listener listener) {
        super(fragment.getParentActivity(), fragment, true, true, false, false, false,
                ActionBarType.SLIDING, fragment.getResourceProvider());
        this.tags = new ArrayList<>(tags);
        this.selected = selected;
        this.listener = listener;
        occupyNavigationBar = true;
        drawNavigationBar = false;
        showShadow = false;

        AndroidUtilities.enableEdgeToEdge(getWindow());
        recyclerListView.setPadding(backgroundPaddingLeft, 0, backgroundPaddingLeft, AndroidUtilities.navigationBarHeight);
        recyclerListView.setClipToPadding(false);
        recyclerListView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                followList();
            }
        });
        recyclerListView.setOnItemClickListener((view, position) -> {
            // Position 0 is the sheet's own header row; the adapter's items start after it.
            UItem item = position > 0 ? adapter.getItem(position - 1) : null;
            if (item == null || item.viewType != UniversalAdapter.VIEW_TYPE_RADIO) {
                return;
            }
            pick(this.tags.get(item.id));
        });

        FragmentSearchField searchField = new FragmentSearchField(getContext(), resourcesProvider);
        searchField.editText.setHint("搜索标签");
        searchField.editText.addTextChangedListener(new TextWatcherImpl() {
            @Override
            public void afterTextChanged(Editable s) {
                query = s.toString().trim().toLowerCase(Locale.ROOT);
                adapter.update(true);
            }
        });
        GraySectionCell section = new GraySectionCell(getContext(), 18, resourcesProvider);
        section.setTranslationY(dp(48));
        if (selected != null) {
            section.setText("标签", "清除", v -> pick(null));
        } else {
            section.setText("标签");
        }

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

    private void pick(@Nullable Tag tag) {
        listener.onTagPicked(tag);
        dismiss();
    }

    @Override
    protected CharSequence getTitle() {
        return "按标签筛选";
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

    /** The rows a query leaves, each a radio with the tag's topic count; the tag in hand is checked. */
    private void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        // The constructor's fields are not set yet while the base class builds the adapter.
        if (tags == null) {
            return;
        }
        int room = AndroidUtilities.displaySize.y - ActionBar.getCurrentActionBarHeight();
        final int header = dp(8 + 40 + 8 + 32);
        items.add(UItem.asSpace(0, header));
        room -= header;
        for (int index = 0; index < tags.size(); index++) {
            Tag tag = tags.get(index);
            if (!query.isEmpty() && !tag.getName().toLowerCase(Locale.ROOT).contains(query)) {
                continue;
            }
            UItem row = UItem.asRadio(index, "#" + tag.getName(), tag.getCount() > 0 ? String.valueOf(tag.getCount()) : null);
            row.checked = selected != null && selected.getName().equals(tag.getName());
            items.add(row);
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
