package io.github.baba983.nativedo.settings;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.net.Uri;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.ImageLoader;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.Utilities;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.utils.wallpaper.WallpaperFiles;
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

import io.github.baba983.nativedo.topic.DiscourseReactionPicker;

/**
 * The appearance page: the theme list, the accent colours and night mode, built from upstream's
 * own cells.
 *
 * <p>Upstream's chat-settings page ({@code ThemeActivity} BASIC) is not hosted: its theme picker
 * waits for Telegram's server themes forever, and its other rows (name colour, app icons,
 * stickers, sharing a theme) need a Telegram account. Its wallpaper list and its accent editor's
 * Apply both send Telegram requests, so neither is offered here; the chat background is picked
 * from solid colours or the reader's own photos and stored only on the device. Every switch goes through
 * {@code needSetDayNightTheme}, which the shell applies locally; upstream's night-mode page is
 * hosted as it is, since it touches no server.</p>
 */
public class AppearanceFragment extends BaseFragment {

    private static final int ROW_NIGHT = 1;
    private static final int ROW_PHOTO = 2;
    private static final int ROW_QUICK_REACTION = 3;
    /** ThemeActivity's own text-size range. */
    private static final int MIN_FONT_SIZE = 12;
    private static final int MAX_FONT_SIZE = 30;
    private static final int PICK_WALLPAPER = 0x4e44;

    /** Solid backgrounds: the logo's off-white and charcoal, then soft tints for light and dark themes. */
    private static final int[] BACKGROUND_COLORS = {
            0xFFF0F0F0, 0xFFF5EBD7, 0xFFDDE7F2, 0xFFDDEFE3, 0xFFE6E0F2,
            0xFF1C1C1E, 0xFF2A241B, 0xFF1E2630, 0xFF1D2620,
    };

    private UniversalRecyclerView listView;
    private ThemesHorizontalListCell themesCell;
    private LinearLayout accentsRow;
    private LinearLayout backgroundsRow;
    private final ArrayList<Theme.ThemeInfo> defaultThemes = new ArrayList<>();
    private final ArrayList<Theme.ThemeInfo> customThemes = new ArrayList<>();

    private final NotificationCenter.NotificationCenterDelegate themeObserver = (id, account, args) -> {
        if (id != NotificationCenter.needSetDayNightTheme && id != NotificationCenter.didSetNewTheme
                && id != NotificationCenter.didSetNewWallpapper) {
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

        HorizontalScrollView backgroundsScroll = new HorizontalScrollView(context);
        backgroundsScroll.setHorizontalScrollBarEnabled(false);
        backgroundsRow = new LinearLayout(context);
        backgroundsRow.setOrientation(LinearLayout.HORIZONTAL);
        backgroundsRow.setPadding(AndroidUtilities.dp(15), 0, AndroidUtilities.dp(15), 0);
        backgroundsScroll.addView(backgroundsRow);
        fillBackgrounds(context);

        listView = new UniversalRecyclerView(this,
                (items, adapter) -> {
                    items.add(UItem.asHeader("主题"));
                    items.add(UItem.asCustom(themesCell, 148));
                    items.add(UItem.asCustom(accentsScroll, 64));
                    items.add(UItem.asShadow("强调色跟随当前主题保存，浅色与深色主题可以各选一种。"));
                    items.add(UItem.asHeader("文字大小"));
                    items.add(UItem.asIntSlideView(0, MIN_FONT_SIZE, SharedConfig.fontSize, MAX_FONT_SIZE,
                            size -> String.valueOf(size), this::setFontSize));
                    items.add(UItem.asShadow("帖子与聊天消息的正文大小，重新打开帖子后生效。"));
                    items.add(UItem.asHeader("聊天背景"));
                    items.add(UItem.asCustom(backgroundsScroll, 88));
                    items.add(UItem.asButton(ROW_PHOTO, "从相册选择图片", isPhotoBackground() ? "使用中" : null));
                    items.add(UItem.asShadow("背景只保存在本机，跟随当前主题。"));
                    items.add(UItem.asButton(ROW_QUICK_REACTION, "双击反应", DiscourseReactionPicker.label(context)));
                    items.add(UItem.asShadow("打开帖子后可选择站点允许的反应。帖子和聊天共用此设置，不可用时双击不发送。"));
                    items.add(UItem.asHeader("夜间模式"));
                    items.add(UItem.asButton(ROW_NIGHT, "自动夜间模式", nightModeName()));
                    items.add(UItem.asShadow(null));
                },
                (item, view, position, x, y) -> {
                    if (item.id == ROW_NIGHT) {
                        presentFragment(new ThemeActivity(ThemeActivity.THEME_TYPE_NIGHT));
                    } else if (item.id == ROW_QUICK_REACTION) {
                        DiscourseReactionPicker.configure(this, () -> listView.adapter.update(true));
                    } else if (item.id == ROW_PHOTO) {
                        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                        intent.addCategory(Intent.CATEGORY_OPENABLE);
                        intent.setType("image/*");
                        startActivityForResult(intent, PICK_WALLPAPER);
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
        NotificationCenter.getGlobalInstance().addObserver(themeObserver, NotificationCenter.didSetNewWallpapper);
        return fragmentView;
    }

    /**
     * ThemeActivity.setFontSize: the size every message cell reads, kept where upstream keeps it
     * ({@code mainconfig}/{@code fons_size}), and the shared message paints rebuilt for it.
     */
    private void setFontSize(int size) {
        if (size == SharedConfig.fontSize) {
            return;
        }
        SharedConfig.fontSize = size;
        SharedConfig.fontSizeIsDefault = false;
        ApplicationLoader.applicationContext.getSharedPreferences("mainconfig", Activity.MODE_PRIVATE)
                .edit().putInt("fons_size", size).apply();
        Theme.createCommonMessageResources();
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
        fillBackgrounds(fragmentView.getContext());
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

    /**
     * The theme's own background first, then the solid colours. Each choice is stored the way
     * upstream's wallpaper preview stores one ({@code setOverrideWallpaper}, then a reload); its
     * Apply is not used because it also uploads the background to a Telegram account.
     */
    private void fillBackgrounds(Context context) {
        backgroundsRow.removeAllViews();
        Theme.OverrideWallpaperInfo current = Theme.getActiveTheme().overrideWallpaper;
        boolean isDefault = current == null || current.isDefault();
        SwatchView reset = new SwatchView(context, 0, isDefault, "默认");
        reset.setOnClickListener(v -> setBackground(null));
        backgroundsRow.addView(reset, LayoutHelper.createLinear(48, 72, Gravity.CENTER_VERTICAL, 4, 8, 4, 8));
        for (int color : BACKGROUND_COLORS) {
            boolean selected = current != null && current.isColor() && current.color == color;
            SwatchView view = new SwatchView(context, color, selected, null);
            view.setOnClickListener(v -> {
                Theme.OverrideWallpaperInfo info = new Theme.OverrideWallpaperInfo();
                info.slug = Theme.COLOR_BACKGROUND_SLUG;
                info.color = color;
                setBackground(info);
            });
            backgroundsRow.addView(view, LayoutHelper.createLinear(48, 72, Gravity.CENTER_VERTICAL, 4, 8, 4, 8));
        }
    }

    private static boolean isPhotoBackground() {
        Theme.OverrideWallpaperInfo current = Theme.getActiveTheme().overrideWallpaper;
        return current != null && !current.isDefault() && !current.isColor() && !TextUtils.isEmpty(current.fileName);
    }

    private static void setBackground(Theme.OverrideWallpaperInfo info) {
        Theme.getActiveTheme().setOverrideWallpaper(info);
        Theme.reloadWallpaper(true);
    }

    /** The picked photo, scaled to the screen with its EXIF rotation applied, becomes the background. */
    @Override
    public void onActivityResultFragment(int requestCode, int resultCode, Intent data) {
        if (requestCode != PICK_WALLPAPER || resultCode != Activity.RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        Theme.ThemeInfo theme = Theme.getActiveTheme();
        String name = theme.generateWallpaperName(null, false);
        Utilities.globalQueue.postRunnable(() -> {
            float side = Math.max(AndroidUtilities.displaySize.x, AndroidUtilities.displaySize.y);
            Bitmap bitmap = ImageLoader.loadBitmap(null, uri, side, side, true);
            boolean saved = bitmap != null
                    && WallpaperFiles.saveBitmap(bitmap, Bitmap.CompressFormat.JPEG, 87, WallpaperFiles.userPicture(name));
            AndroidUtilities.runOnUIThread(() -> {
                if (!saved) {
                    if (getParentActivity() != null) {
                        BulletinFactory.of(this).createErrorBulletin("无法读取这张图片").show();
                    }
                    return;
                }
                Theme.OverrideWallpaperInfo info = new Theme.OverrideWallpaperInfo();
                info.slug = "";
                info.fileName = name;
                info.originalFileName = name;
                setBackground(info);
            });
        });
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
        NotificationCenter.getGlobalInstance().removeObserver(themeObserver, NotificationCenter.didSetNewWallpapper);
        super.onFragmentDestroy();
    }

    /**
     * One background: a rounded card of its colour, ringed in the accent when it is the current one.
     * The theme-default card has no fill of its own and carries a label instead.
     */
    private static final class SwatchView extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint label = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final boolean selected;
        private final String text;

        SwatchView(Context context, int color, boolean selected, String text) {
            super(context);
            this.selected = selected;
            this.text = text;
            fill.setColor(text != null ? Theme.getColor(Theme.key_windowBackgroundGray) : color);
            border.setStyle(Paint.Style.STROKE);
            border.setStrokeWidth(AndroidUtilities.dp(1));
            border.setColor(Theme.getColor(Theme.key_divider));
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(AndroidUtilities.dp(2));
            ring.setColor(Theme.getColor(Theme.key_featuredStickers_addButton));
            label.setTextSize(AndroidUtilities.dp(12));
            label.setTextAlign(Paint.Align.CENTER);
            label.setColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
            setContentDescription(text != null ? "默认背景" : "纯色背景");
            setSelected(selected);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float inset = AndroidUtilities.dp(selected ? 4 : 1);
            rect.set(inset, inset, getWidth() - inset, getHeight() - inset);
            float radius = AndroidUtilities.dp(8);
            canvas.drawRoundRect(rect, radius, radius, fill);
            canvas.drawRoundRect(rect, radius, radius, border);
            if (text != null) {
                canvas.drawText(text, getWidth() / 2f, getHeight() / 2f - (label.descent() + label.ascent()) / 2f, label);
            }
            if (selected) {
                rect.set(AndroidUtilities.dp(1), AndroidUtilities.dp(1),
                        getWidth() - AndroidUtilities.dp(1), getHeight() - AndroidUtilities.dp(1));
                canvas.drawRoundRect(rect, AndroidUtilities.dp(10), AndroidUtilities.dp(10), ring);
            }
        }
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
