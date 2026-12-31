package io.github.baba983.nativedo.settings;

import android.graphics.Color;
import android.view.View;
import android.view.ViewGroup;

import androidx.recyclerview.widget.RecyclerView;

import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.ThemeActivity;

import java.util.ArrayList;
import java.util.function.Consumer;
import java.util.function.Function;

import io.github.baba983.nativedo.hooks.NativeDoHooks;

/** Use only the browser's accent row. Never attach the account-backed browser page. */
final class LocalThemeAccents extends ThemeActivity implements NativeDoHooks.AccentRowHost {
    private Function<ViewGroup, View> createRow;
    private Consumer<View> animateCheck;
    private Theme.ThemeInfo theme;
    private ArrayList<Integer> localPositions;
    private int selected;
    RecyclerListView row;

    LocalThemeAccents() {
        super(THEME_TYPE_THEMES_BROWSER);
    }

    @Override
    public void bindAccentRow(Function<ViewGroup, View> create, Consumer<View> animate) {
        createRow = create;
        animateCheck = animate;
    }

    void refresh(AppearanceFragment host, ViewGroup parent) {
        Theme.ThemeInfo current = Theme.getCurrentTheme();
        if (theme == current) {
            if (row == null || selected == current.currentAccentId) return;
            selected = current.currentAccentId;
            for (int i = 0; i < row.getChildCount(); i++) {
                View child = row.getChildAt(i);
                child.setSelected(((Theme.ThemeAccent) child.getTag()).id == selected);
                animateCheck.accept(child);
            }
            int index = localPositions.indexOf(current.themeAccents.indexOf(current.getAccent(false)));
            if (index >= 0) row.smoothScrollToPosition(index);
            return;
        }
        theme = current;
        selected = current.currentAccentId;
        row = null;
        if (!current.hasAccentColors()) return;

        // Preserve upstream's item creation and binding, excluding the editor tile and cloud accents.
        ArrayList<Integer> positions = new ArrayList<>();
        for (int i = 0; i < current.themeAccents.size(); i++) {
            if (current.themeAccents.get(i).info == null) positions.add(i);
        }
        if (positions.isEmpty()) return;
        localPositions = positions;
        row = (RecyclerListView) createRow.apply(parent);
        @SuppressWarnings("unchecked") // Telegram's RecyclerView.getAdapter() returns a raw Adapter.
        RecyclerView.Adapter<RecyclerView.ViewHolder> original = row.getAdapter();
        row.setOnItemLongClickListener((RecyclerListView.OnItemLongClickListener) null);
        row.setOnItemClickListener((RecyclerListView.OnItemClickListener) null);
        row.setAdapter(new RecyclerListView.SelectionAdapter() {
            @Override public int getItemCount() { return positions.size(); }
            @Override public boolean isEnabled(RecyclerView.ViewHolder holder) { return true; }
            @Override public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int type) {
                return original.onCreateViewHolder(parent, type);
            }
            @Override public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
                int index = positions.get(position);
                original.onBindViewHolder(holder, index);
                Theme.ThemeAccent accent = current.themeAccents.get(index);
                View view = holder.itemView;
                view.setTag(accent);
                view.setFocusable(true);
                view.setOnClickListener(v -> {
                    if (current == Theme.getCurrentTheme() && current.currentAccentId != accent.id) {
                        Theme.switchThemeWithReveal(current, false, accent.id, v);
                        Theme.turnOffAutoNight(host);
                    }
                });
                view.setSelected(current.currentAccentId == accent.id);
                view.setContentDescription("强调色：" + colorName(accent.accentColor) + " " + (position + 1));
            }
        });
        int index = positions.indexOf(current.themeAccents.indexOf(current.getAccent(false)));
        if (index >= 0) row.scrollToPosition(index);
    }

    private static String colorName(int color) {
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        if (hsv[1] < 0.1f) return "灰色";
        String[] names = {"红色", "橙色", "黄色", "黄绿", "绿色", "青绿", "青色", "天蓝", "蓝色", "紫色", "紫红", "玫红"};
        return names[Math.round(hsv[0] / 30) % names.length];
    }
}
