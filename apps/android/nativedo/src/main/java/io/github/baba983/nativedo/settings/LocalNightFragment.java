package io.github.baba983.nativedo.settings;

import android.app.TimePickerDialog;
import android.content.Context;
import android.os.Build;
import android.view.View;

import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.BrightnessControlCell;
import org.telegram.ui.Cells.TextInfoPrivacyCell;
import org.telegram.ui.Cells.ThemeTypeCell;
import org.telegram.ui.Cells.ThemesHorizontalListCell;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalFragment;
import org.telegram.ui.ThemeActivity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Locale;

/** ThemeActivity's night controls without location, remote themes or the upload editor. */
final class LocalNightFragment extends UniversalFragment {
    private static final int FROM = 10, TO = 11;
    private final ArrayList<ThemeTypeCell> modes = new ArrayList<>();
    private BrightnessControlCell brightness;
    private TextInfoPrivacyCell threshold;
    private ThemesHorizontalListCell themes;
    private LocalThemeAccents accents;

    @Override protected boolean useSimpleActionBar() { return true; }
    @Override public boolean isSupportEdgeToEdge() { return true; }
    @Override protected RecyclerListView getListViewForSimpleGlass() { return listView; }
    @Override protected CharSequence getTitle() { return "自动夜间模式"; }

    @Override public View createView(Context context) {
        setHasOwnBackground(true);
        if (Theme.autoNightScheduleByLocation) {
            Theme.autoNightScheduleByLocation = false;
            Theme.saveAutoNightThemeConfig();
            Theme.checkAutoNightThemeConditions(true);
        }
        modes.clear();
        int last = Build.VERSION.SDK_INT >= 29 ? Theme.AUTO_NIGHT_TYPE_SYSTEM : Theme.AUTO_NIGHT_TYPE_AUTOMATIC;
        for (int i = Theme.AUTO_NIGHT_TYPE_NONE; i <= last; i++) {
            int mode = i;
            ThemeTypeCell cell = new ThemeTypeCell(context);
            cell.setValue(modeName(mode), mode == Theme.selectedAutoNightType, mode != last);
            cell.setBackground(Theme.getSelectorDrawable(false));
            cell.setOnClickListener(v -> {
                if (Theme.selectedAutoNightType == mode) return;
                Theme.selectedAutoNightType = mode;
                updateSettings();
            });
            modes.add(cell);
        }
        threshold = new TextInfoPrivacyCell(context);
        brightness = new BrightnessControlCell(context, BrightnessControlCell.TYPE_DEFAULT) {
            @Override protected void didChangedValue(float value) {
                Theme.autoNightBrighnessThreshold = value;
                updateThreshold();
                Theme.checkAutoNightThemeConditions(true);
            }
        };
        brightness.setProgress(Theme.autoNightBrighnessThreshold);
        updateThreshold();

        ArrayList<Theme.ThemeInfo> builtIn = new ArrayList<>(), imported = new ArrayList<>();
        for (Theme.ThemeInfo theme : Theme.themes) {
            if (theme.info != null || theme.isLight()) continue;
            if (theme.pathToFile == null) builtIn.add(theme);
            else {
                theme.badWallpaper = true;
                imported.add(theme);
            }
        }
        Collections.sort(builtIn, (a, b) -> Integer.compare(a.sortIndex, b.sortIndex));
        accents = new LocalThemeAccents(true);
        themes = new ThemesHorizontalListCell(context, this, ThemeActivity.THEME_TYPE_NIGHT, builtIn, imported) {
            @Override protected void updateRows() { updateSettings(); }
        };
        themes.setFocusable(false);
        super.createView(context);
        listView.setSections();
        listView.setSectionsDrawBackground(true);
        listView.setCaptureSectionsDecoratorAllowed(true);
        return fragmentView;
    }

    static String modeName(int mode) {
        switch (mode) {
            case Theme.AUTO_NIGHT_TYPE_SYSTEM: return "跟随系统";
            case Theme.AUTO_NIGHT_TYPE_SCHEDULED: return "定时";
            case Theme.AUTO_NIGHT_TYPE_AUTOMATIC: return "按亮度";
            default: return "关闭";
        }
    }

    private void updateThreshold() {
        threshold.setText("环境亮度低于 " + (int) (Theme.autoNightBrighnessThreshold * 100) + "% 时切换到夜间模式。");
    }

    private void updateSettings() {
        Theme.saveAutoNightThemeConfig();
        Theme.checkAutoNightThemeConditions(true);
        listView.adapter.update(true);
    }

    @Override public void onPause() {
        super.onPause();
        // Persist slider changes once, not on every drag event.
        Theme.saveAutoNightThemeConfig();
    }

    private static String time(int minutes) {
        return String.format(Locale.ROOT, "%02d:%02d", minutes / 60, minutes % 60);
    }

    @Override protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        int mode = Theme.selectedAutoNightType;
        for (int i = 0; i < modes.size(); i++) {
            ThemeTypeCell cell = modes.get(i);
            cell.setTypeChecked(i == mode);
            cell.setSelected(i == mode);
            items.add(UItem.asCustom(cell, LayoutHelper.WRAP_CONTENT));
        }
        items.add(UItem.asShadow(null));
        if (mode == Theme.AUTO_NIGHT_TYPE_SCHEDULED) {
            items.add(UItem.asHeader("夜间时段"));
            items.add(UItem.asButton(FROM, "开始时间", time(Theme.autoNightDayStartTime)));
            items.add(UItem.asButton(TO, "结束时间", time(Theme.autoNightDayEndTime)));
            items.add(UItem.asShadow(null));
        } else if (mode == Theme.AUTO_NIGHT_TYPE_AUTOMATIC) {
            items.add(UItem.asHeader("亮度阈值"));
            items.add(UItem.asCustom(brightness, LayoutHelper.WRAP_CONTENT));
            items.add(UItem.asCustomShadow(threshold, LayoutHelper.WRAP_CONTENT));
        }
        if (mode != Theme.AUTO_NIGHT_TYPE_NONE) {
            accents.refresh(this, themes);
            themes.setDrawDivider(accents.row != null);
            items.add(UItem.asHeader("夜间主题"));
            items.add(UItem.asCustom(themes, 148));
            if (accents.row != null) items.add(UItem.asCustom(accents.row, 62));
            items.add(UItem.asShadow(null));
        }
    }

    @Override protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id != FROM && item.id != TO) return;
        boolean from = item.id == FROM;
        int initial = from ? Theme.autoNightDayStartTime : Theme.autoNightDayEndTime;
        showDialog(new TimePickerDialog(getParentActivity(), (picker, hour, minute) -> {
            int time = hour * 60 + minute;
            if (from) Theme.autoNightDayStartTime = time;
            else Theme.autoNightDayEndTime = time;
            updateSettings();
        }, initial / 60, initial % 60, true));
    }

    @Override protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }
}
