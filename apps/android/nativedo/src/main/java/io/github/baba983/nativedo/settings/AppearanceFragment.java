package io.github.baba983.nativedo.settings;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.NotificationCenter;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.ThemesHorizontalListCell;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalRecyclerView;
import org.telegram.ui.ThemeActivity;

import java.util.ArrayList;
import java.util.Collections;

/**
 * The appearance page: the theme list, the accent colours and night mode, built from upstream's
 * own cells.
 *
 * <p>Upstream's chat-settings page ({@code ThemeActivity} BASIC) is not hosted: its theme picker
 * waits for Telegram's server themes forever, and its other rows (name colour, app icons,
 * stickers, sharing a theme) need a Telegram account. Its wallpaper list and its accent editor's
 * Apply both send Telegram requests, so neither is offered here. Every switch goes through
 * {@code needSetDayNightTheme}, which the shell applies locally; upstream's night-mode page is
 * hosted as it is, since it touches no server.</p>
 */
public class AppearanceFragment extends BaseFragment {

    private static final int ROW_NIGHT = 1;

    private UniversalRecyclerView listView;
    private ThemesHorizontalListCell themesCell;
    private LinearLayout accentsRow;
    private final ArrayList<Theme.ThemeInfo> defaultThemes = new ArrayList<>();
    private final ArrayList<Theme.ThemeInfo> customThemes = new ArrayList<>();

    private final NotificationCenter.NotificationCenterDelegate themeObserver = (id, account, args) -> {
        if (id != NotificationCenter.needSetDayNightTheme && id != NotificationCenter.didSetNewTheme) {
            return;
        }
        // The shell applies the switch on the same notification; refresh after it has.
        AndroidUtilities.runOnUIThread(this::refresh);
    };

    @Override
    protected boolean useSimpleActionBar() {
        return true;
    }

    @Override
    public boolean isSupportEdgeToEdge() {
        return true;
    }

    @Override
    protected View createView(Context context) {
        setHasOwnBackground(true);
        simpleActionBar.setTitle("外观");
        simpleActionBar.setBackButtonImage(org.telegram.messenger.R.drawable.ic_ab_back);
        simpleActionBar.setActionBarMenuOnItemClick(new org.telegram.ui.ActionBar.ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                }
            }
        });
        simpleActionBar.setBackground(null);

        loadThemes();
        themesCell = new ThemesHorizontalListCell(context, this, ThemeActivity.THEME_TYPE_BASIC,
                defaultThemes, customThemes);
        themesCell.setDrawDivider(false);
        themesCell.setFocusable(false);

        HorizontalScrollView accentsScroll = new HorizontalScrollView(context);
        accentsScroll.setHorizontalScrollBarEnabled(false);
        accentsRow = new LinearLayout(context);
        accentsRow.setOrientation(LinearLayout.HORIZONTAL);
        accentsRow.setPadding(AndroidUtilities.dp(15), 0, AndroidUtilities.dp(15), 0);
        accentsScroll.addView(accentsRow);
        fillAccents(context);

        listView = new UniversalRecyclerView(this,
                (items, adapter) -> {
                    items.add(UItem.asHeader("主题"));
                    items.add(UItem.asCustom(themesCell, 148));
                    items.add(UItem.asCustom(accentsScroll, 64));
                    items.add(UItem.asShadow("强调色跟随当前主题保存，浅色与深色主题可以各选一种。"));
                    items.add(UItem.asHeader("夜间模式"));
                    items.add(UItem.asButton(ROW_NIGHT, "自动夜间模式", nightModeName()));
                    items.add(UItem.asShadow(null));
                },
                (item, view, position, x, y) -> {
                    if (item.id == ROW_NIGHT) {
                        presentFragment(new ThemeActivity(ThemeActivity.THEME_TYPE_NIGHT));
                    }
                },
                (item, view, position, x, y) -> false);
        listView.setSections();
        listView.setSectionsDrawBackground(true);
        listView.setCaptureSectionsDecoratorAllowed(true);
        listView.setVerticalScrollBarEnabled(false);

        FrameLayout contentView = new FrameLayout(context);
        contentView.addView(listView, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.FILL));
        fragmentView = contentView;
        NotificationCenter.getGlobalInstance().addObserver(themeObserver, NotificationCenter.needSetDayNightTheme);
        NotificationCenter.getGlobalInstance().addObserver(themeObserver, NotificationCenter.didSetNewTheme);
        return fragmentView;
    }

    @Override
    protected RecyclerListView getListViewForSimpleGlass() {
        return listView;
    }

    @Override
    public void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        if (fragmentView == null) {
            return;
        }
        loadThemes();
        themesCell.notifyDataSetChanged(listView.getWidth());
        fillAccents(fragmentView.getContext());
        if (simpleActionBar != null) {
            simpleActionBar.updateColors();
        }
        if (listView.adapter != null) {
            listView.adapter.update(true);
        }
        fragmentView.invalidate();
    }

    /** Upstream's built-in themes, and any theme file the reader imported, as its own page splits them. */
    private void loadThemes() {
        defaultThemes.clear();
        customThemes.clear();
        for (Theme.ThemeInfo themeInfo : Theme.themes) {
            if (themeInfo.info != null) {
                continue; // a Telegram cloud theme: it cannot be downloaded here
            }
            (themeInfo.pathToFile != null ? customThemes : defaultThemes).add(themeInfo);
        }
        Collections.sort(defaultThemes, (a, b) -> Integer.compare(a.sortIndex, b.sortIndex));
    }

    private void fillAccents(Context context) {
        accentsRow.removeAllViews();
        Theme.ThemeInfo theme = Theme.getCurrentTheme();
        if (theme.themeAccents == null) {
            return;
        }
        for (Theme.ThemeAccent accent : theme.themeAccents) {
            AccentView view = new AccentView(context, accent.accentColor, accent.id == theme.currentAccentId);
            view.setOnClickListener(v -> {
                if (accent.id != Theme.getCurrentTheme().currentAccentId) {
                    Theme.switchThemeWithReveal(theme, false, accent.id, v);
                    Theme.turnOffAutoNight(this);
                }
            });
            accentsRow.addView(view, LayoutHelper.createLinear(52, 52, Gravity.CENTER_VERTICAL, 2, 6, 2, 6));
        }
    }

    private static String nightModeName() {
        switch (Theme.selectedAutoNightType) {
            case Theme.AUTO_NIGHT_TYPE_SYSTEM:
                return "跟随系统";
            case Theme.AUTO_NIGHT_TYPE_SCHEDULED:
                return "定时";
            case Theme.AUTO_NIGHT_TYPE_AUTOMATIC:
                return "按亮度";
            default:
                return "关闭";
        }
    }

    @Override
    public void onFragmentDestroy() {
        NotificationCenter.getGlobalInstance().removeObserver(themeObserver, NotificationCenter.needSetDayNightTheme);
        NotificationCenter.getGlobalInstance().removeObserver(themeObserver, NotificationCenter.didSetNewTheme);
        super.onFragmentDestroy();
    }

    /** One accent: a filled circle, ringed when it is the current one, as upstream's accent list draws it. */
    private static final class AccentView extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final boolean selected;

        AccentView(Context context, int color, boolean selected) {
            super(context);
            this.selected = selected;
            fill.setColor(color);
            ring.setColor(color);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(AndroidUtilities.dp(2));
            setContentDescription("强调色");
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            if (selected) {
                canvas.drawCircle(cx, cy, AndroidUtilities.dp(20), ring);
                canvas.drawCircle(cx, cy, AndroidUtilities.dp(14), fill);
            } else {
                canvas.drawCircle(cx, cy, AndroidUtilities.dp(18), fill);
            }
        }
    }
}
