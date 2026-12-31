package io.github.baba983.nativedo.settings;

import android.graphics.Color;
import android.view.View;
import android.view.ViewGroup;

import androidx.recyclerview.widget.RecyclerView;

import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.ThemeActivity;
import org.telegram.ui.ThemePreviewActivity;

import java.util.ArrayList;
import java.util.function.Consumer;
import java.util.function.Function;

import io.github.baba983.nativedo.hooks.NativeDoHooks;

/** Embed the browser's accent row in the main appearance page. */
final class LocalThemeAccents extends ThemeActivity implements NativeDoHooks.AccentRowHost {
    private Function<ViewGroup, View> createRow;
    private Consumer<View> animateCheck;
    private Theme.ThemeInfo theme;
    private ArrayList<Theme.ThemeAccent> localAccents;
    private int selected;
    RecyclerListView row;
    private final boolean night;

    LocalThemeAccents() {
        this(false);
    }

    LocalThemeAccents(boolean night) {
        super(night ? THEME_TYPE_NIGHT : THEME_TYPE_THEMES_BROWSER);
        this.night = night;
    }

    @Override
    public void bindAccentRow(Function<ViewGroup, View> create, Consumer<View> animate) {
        createRow = create;
        animateCheck = animate;
    }

    void refresh(BaseFragment host, ViewGroup parent) {
        if (Theme.getPreviousTheme() != null) return; // The editor may have inserted a temporary copy.
        Theme.ThemeInfo current = night ? Theme.getCurrentNightTheme() : Theme.getCurrentTheme();
        ArrayList<Theme.ThemeAccent> accents = new ArrayList<>();
        if (current.hasAccentColors()) accents.addAll(current.themeAccents);
        NativeDoHooks.localAccents(accents);
        if (theme == current && accents.equals(localAccents)) {
            if (row == null) return;
            if (selected == current.currentAccentId) {
                // Editing a custom accent changes its colors in place without changing its id.
                row.getAdapter().notifyDataSetChanged();
                return;
            }
            selected = current.currentAccentId;
            for (int i = 0; i < row.getChildCount(); i++) {
                View child = row.getChildAt(i);
                child.setSelected(((Theme.ThemeAccent) child.getTag()).id == selected);
                animateCheck.accept(child);
            }
            int index = accents.indexOf(current.getAccent(false));
            if (index >= 0) row.smoothScrollToPosition(index);
            return;
        }
        theme = current;
        selected = current.currentAccentId;
        row = null;
        localAccents = accents;
        if (accents.isEmpty()) return;
        row = (RecyclerListView) createRow.apply(parent);
        @SuppressWarnings("unchecked") // Telegram's RecyclerView.getAdapter() returns a raw Adapter.
        RecyclerView.Adapter<RecyclerView.ViewHolder> original = row.getAdapter();
        row.setOnItemLongClickListener((RecyclerListView.OnItemLongClickListener) null);
        row.setOnItemClickListener((RecyclerListView.OnItemClickListener) null);
        row.setAdapter(new RecyclerListView.SelectionAdapter() {
            @Override public int getItemCount() { return accents.size(); }
            @Override public boolean isEnabled(RecyclerView.ViewHolder holder) { return true; }
            @Override public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int type) {
                return original.onCreateViewHolder(parent, type);
            }
            @Override public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
                original.onBindViewHolder(holder, position);
                Theme.ThemeAccent accent = accents.get(position);
                View view = holder.itemView;
                view.setTag(accent);
                view.setFocusable(true);
                view.setOnClickListener(v -> {
                    if (current != (night ? Theme.getCurrentNightTheme() : Theme.getCurrentTheme())
                            || Theme.getPreviousTheme() != null) return;
                    if (current.currentAccentId == accent.id) {
                        host.presentFragment(new ThemePreviewActivity(current, false,
                                ThemePreviewActivity.SCREEN_TYPE_ACCENT_COLOR, accent.id >= 100, night));
                        return;
                    } else if (night && current != Theme.getActiveTheme()) {
                        current.setCurrentAccentId(accent.id);
                        Theme.saveThemeAccents(current, true, false, true, false);
                    } else {
                        Theme.switchThemeWithReveal(current, night, accent.id, v);
                        if (!night) Theme.turnOffAutoNight(host);
                    }
                    if (night) refresh(host, parent);
                });
                view.setSelected(current.currentAccentId == accent.id);
                view.setContentDescription("强调色：" + colorName(accent.accentColor) + " " + (position + 1));
            }
        });
        int index = accents.indexOf(current.getAccent(false));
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
