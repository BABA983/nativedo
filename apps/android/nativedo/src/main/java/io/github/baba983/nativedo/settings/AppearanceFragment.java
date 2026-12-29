package io.github.baba983.nativedo.settings;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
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
import org.telegram.messenger.R;
import org.telegram.messenger.Utilities;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.Cells.TextCell;
import org.telegram.ui.Components.AlertsCreator;
import org.telegram.ui.Components.RLottieDrawable;
import org.telegram.ui.DialogsActivity;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.utils.wallpaper.WallpaperFiles;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.ChatMessageCell;
import org.telegram.ui.Cells.RadioColorCell;
import org.telegram.ui.Cells.ThemePreviewMessagesCell;
import org.telegram.ui.Cells.ThemesHorizontalListCell;
import org.telegram.ui.Cells.WallpaperCell;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalRecyclerView;
import org.telegram.ui.ThemeActivity;
import org.telegram.ui.WallpapersListActivity.ColorWallpaper;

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
    private static final int ROW_BROWSE = 4;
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
    private TextCell dayNightCell;
    private RLottieDrawable sun;
    private ThemePreviewMessagesCell preview;
    private LinearLayout accentsRow;
    private LinearLayout backgroundsRow;
    private final ArrayList<Theme.ThemeInfo> defaultThemes = new ArrayList<>();
    private final ArrayList<Theme.ThemeInfo> customThemes = new ArrayList<>();

    // Even resetting an already-default background supersedes a photo still being decoded.
    private int wallpaperChoice;
    private int pickerChoice;
    private Theme.ThemeInfo pickerTheme;
    private int pickerAccent;

    private final NotificationCenter.NotificationCenterDelegate themeObserver = (id, account, args) -> {
        if (id != NotificationCenter.needSetDayNightTheme && id != NotificationCenter.didSetNewTheme
                && id != NotificationCenter.didSetNewWallpapper) {
            return;
        }
        if (id != NotificationCenter.didSetNewWallpapper) {
            wallpaperChoice++;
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
        themesCell = new ThemesHorizontalListCell(context, this, ThemeActivity.THEME_TYPE_THEMES_BROWSER,
                defaultThemes, customThemes) {
            @Override
            protected void showOptionsForTheme(Theme.ThemeInfo theme) {
                if (getParentActivity() == null) return;
                String mode = theme.isDark() ? "夜间" : "日间";
                showDialog(new AlertDialog.Builder(getParentActivity()).setTitle(theme.getName())
                        .setItems(new String[]{"应用主题", "设为" + mode + "切换主题"}, (dialog, which) -> {
                            if (which == 0) {
                                selectTheme(theme, this);
                            } else {
                                context.getSharedPreferences("themeconfig", Activity.MODE_PRIVATE).edit()
                                        .putString(theme.isDark() ? "lastDarkTheme" : "lastDayTheme", theme.getKey()).apply();
                            }
                        }).create());
            }
        };
        themesCell.setDrawDivider(Theme.getCurrentTheme().hasAccentColors());
        themesCell.setFocusable(false);
        dayNightCell = new TextCell(context);
        dayNightCell.setBackground(Theme.getSelectorDrawable(false));
        sun = new RLottieDrawable(R.raw.sun_outline, AndroidUtilities.dp(28), AndroidUtilities.dp(28), true, null);
        sun.setPlayInDirectionOfCustomEndFrame(true);
        dayNightCell.setOnClickListener(v -> switchDayNight());
        updateDayNight();
        preview = new ThemePreviewMessagesCell(context, parentLayout, 0);
        // Type 0 normally resolves the reply author from a Telegram account. This sample
        // has no account, so give the preview local text and an explicit sender instead.
        for (ChatMessageCell cell : preview.getCells()) {
            org.telegram.messenger.MessageObject sample = cell.getMessageObject();
            if (sample.replyMessageObject != null) {
                sample.customReplyName = "小林";
                sample.replyMessageObject.applyNewText("早上好！");
                sample.applyNewText("今天有值得一读的话题吗？");
            } else {
                sample.applyNewText("有，我刚收藏了一篇。");
            }
            sample.resetLayout();
        }
        preview.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);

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
                    items.add(UItem.asHeader("文字大小"));
                    items.add(UItem.asIntSlideView(0, MIN_FONT_SIZE, SharedConfig.fontSize, MAX_FONT_SIZE,
                            size -> String.valueOf(size), this::setFontSize));
                    items.add(UItem.asCustom(preview, LayoutHelper.WRAP_CONTENT));
                    items.add(UItem.asShadow("帖子与聊天消息的正文大小，重新打开帖子后生效。"));
                    items.add(UItem.asHeader("主题"));
                    items.add(UItem.asCustom(themesCell, 148));
                    if (Theme.getCurrentTheme().hasAccentColors()) {
                        items.add(UItem.asCustom(accentsScroll, 64));
                    }
                    items.add(UItem.asCustom(dayNightCell, LayoutHelper.WRAP_CONTENT));
                    items.add(UItem.asButton(ROW_BROWSE, R.drawable.msg_colors, "浏览主题"));
                    items.add(UItem.asShadow("长按主题可指定日间或夜间切换时使用的主题。"));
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
                    } else if (item.id == ROW_BROWSE) {
                        ArrayList<Theme.ThemeInfo> themes = new ArrayList<>(defaultThemes);
                        themes.addAll(customThemes);
                        String[] names = new String[themes.size()];
                        for (int i = 0; i < names.length; i++) names[i] = themes.get(i).getName();
                        showDialog(AlertsCreator.createSingleChoiceDialog(getParentActivity(), names, "浏览主题",
                                themes.indexOf(Theme.getCurrentTheme()), (dialog, which) -> {
                                    themesCell.selectTheme(themes.get(which), view);
                                    themesCell.scrollToCurrentTheme(listView.getWidth(), true);
                                }));
                    } else if (item.id == ROW_QUICK_REACTION) {
                        DiscourseReactionPicker.configure(this, () -> listView.adapter.update(true));
                    } else if (item.id == ROW_PHOTO) {
                        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                        intent.addCategory(Intent.CATEGORY_OPENABLE);
                        intent.setType("image/*");
                        pickerChoice = ++wallpaperChoice;
                        pickerTheme = Theme.getActiveTheme();
                        pickerAccent = pickerTheme.currentAccentId;
                        try {
                            startActivityForResult(intent, PICK_WALLPAPER);
                        } catch (android.content.ActivityNotFoundException | SecurityException unavailable) {
                            pickerTheme = null;
                            BulletinFactory.of(this).createErrorBulletin("无法打开图片选择器").show();
                        }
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

    private void updateDayNight() {
        boolean dark = Theme.isCurrentThemeDark();
        if (!sun.isRunning()) sun.setCurrentFrame(dark ? sun.getFramesCount() - 1 : 0);
        dayNightCell.setTextAndIcon(dark ? "切换到日间模式" : "切换到夜间模式", sun, true);
        dayNightCell.imageLeft += 2;
        dayNightCell.getImageView().setColorFilter(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText4));
    }

    // DefaultThemesPreviewCell's day/night action, without its account-backed emoji themes.
    private void switchDayNight() {
        if (DialogsActivity.switchingTheme) return;
        boolean dark = !Theme.isCurrentThemeDark();
        String fallback = dark ? "Dark Blue" : "Blue";
        String name = getContext().getSharedPreferences("themeconfig", Activity.MODE_PRIVATE)
                .getString(dark ? "lastDarkTheme" : "lastDayTheme", fallback);
        Theme.ThemeInfo target = Theme.getTheme(name);
        if (target == null || target.info != null || target.isDark() != dark) target = Theme.getTheme(fallback);
        DialogsActivity.switchingTheme = true;
        sun.setCustomEndFrame(dark ? sun.getFramesCount() - 1 : 0);
        View icon = dayNightCell.getImageView();
        dayNightCell.getImageView().playAnimation();
        int[] pos = new int[2];
        icon.getLocationInWindow(pos);
        pos[0] += icon.getWidth() / 2;
        pos[1] += icon.getHeight() / 2 + AndroidUtilities.dp(3);
        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.needSetDayNightTheme,
                target, false, pos, -1, dark, icon, dayNightCell, (Runnable) () -> Theme.turnOffAutoNight(this));
        // Outside selectTheme(), the private theme tiles read their check mark only on attach.
        themesCell.setAdapter(themesCell.getAdapter());
        themesCell.scrollToCurrentTheme(listView.getWidth(), false);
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
        for (ChatMessageCell cell : preview.getCells()) {
            cell.getMessageObject().resetLayout();
            cell.requestLayout();
        }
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
        updateDayNight();
        themesCell.setDrawDivider(Theme.getCurrentTheme().hasAccentColors());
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
            if (themeInfo.pathToFile != null) {
                // ThemesHorizontalListCell.parseTheme otherwise fetches missing WLS wallpapers.
                themeInfo.badWallpaper = true;
                customThemes.add(themeInfo);
            } else {
                defaultThemes.add(themeInfo);
            }
        }
        Collections.sort(defaultThemes, (a, b) -> Integer.compare(a.sortIndex, b.sortIndex));
    }

    private void fillAccents(Context context) {
        Theme.ThemeInfo theme = Theme.getCurrentTheme();
        if (accentsRow.getTag() == theme && theme.themeAccents != null
                && accentsRow.getChildCount() == theme.themeAccents.size()) {
            for (int i = 0; i < accentsRow.getChildCount(); i++) {
                RadioColorCell view = (RadioColorCell) accentsRow.getChildAt(i);
                Theme.ThemeAccent accent = theme.themeAccents.get(i);
                boolean selected = accent.id == theme.currentAccentId;
                view.setCheckColor(accent.accentColor, accent.accentColor);
                if (selected && !view.isChecked()) scrollToAccent(view, true);
                view.setChecked(selected, true);
                view.setSelected(selected);
            }
            return;
        }
        boolean restoreFocus = accentsRow.hasFocus();
        accentsRow.removeAllViews();
        accentsRow.setTag(theme);
        if (theme.themeAccents == null) {
            return;
        }
        for (Theme.ThemeAccent accent : theme.themeAccents) {
            RadioColorCell view = new RadioColorCell(context);
            boolean selected = accent.id == theme.currentAccentId;
            String name = colorName(accent.accentColor) + " " + (accentsRow.getChildCount() + 1);
            view.setTextAndValue(name, selected);
            view.setContentDescription("强调色：" + name);
            view.setSelected(selected);
            view.setCheckColor(accent.accentColor, accent.accentColor);
            if (selected) {
                view.addOnLayoutChangeListener((v, left, top, right, bottom, ol, ot, or, ob) -> {
                    if (!v.isSelected()) return;
                    if (restoreFocus) v.requestFocus();
                    scrollToAccent(v, false);
                });
            }
            view.setFocusable(true);
            view.setOnClickListener(v -> {
                if (accent.id != Theme.getCurrentTheme().currentAccentId) {
                    Theme.switchThemeWithReveal(theme, false, accent.id, v);
                    Theme.turnOffAutoNight(this);
                }
            });
            accentsRow.addView(view, LayoutHelper.createLinear(128, 50, Gravity.CENTER_VERTICAL));
        }
    }

    private void scrollToAccent(View view, boolean animated) {
        HorizontalScrollView scroll = (HorizontalScrollView) accentsRow.getParent();
        int margin = Math.min(AndroidUtilities.dp(52), Math.max(0, (scroll.getWidth() - view.getWidth()) / 2));
        int x = Math.max(view.getRight() + margin - scroll.getWidth(), Math.min(scroll.getScrollX(), view.getLeft() - margin));
        if (animated) scroll.smoothScrollTo(x, 0);
        else scroll.scrollTo(x, 0);
    }

    private static String colorName(int color) {
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        if (hsv[1] < 0.1f) return "灰色";
        String[] names = {"红色", "橙色", "黄色", "黄绿", "绿色", "青绿", "青色", "天蓝", "蓝色", "紫色", "紫红", "玫红"};
        return names[Math.round(hsv[0] / 30) % names.length];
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
        RadioColorCell reset = new RadioColorCell(context);
        reset.setTextAndValue("默认", isDefault);
        reset.setContentDescription("默认背景");
        reset.setSelected(isDefault);
        reset.setOnClickListener(v -> applyLocalWallpaper(null));
        backgroundsRow.addView(reset, LayoutHelper.createLinear(108, 50, Gravity.CENTER_VERTICAL));
        String[] names = {"浅灰", "米黄", "浅蓝", "浅绿", "淡紫", "炭灰", "深棕", "深蓝", "深绿"};
        for (int i = 0; i < BACKGROUND_COLORS.length; i++) {
            int color = BACKGROUND_COLORS[i];
            boolean selected = current != null && current.isColor() && current.color == color;
            // The two-argument constructor generates a gradient, not a solid wallpaper.
            ColorWallpaper wallpaper = new ColorWallpaper(Theme.COLOR_BACKGROUND_SLUG, color, 0, 0);
            WallpaperCell view = new WallpaperCell(context, 1) {
                @Override
                protected void onWallpaperClick(Object choice, int index) {
                    Theme.OverrideWallpaperInfo info = new Theme.OverrideWallpaperInfo();
                    info.slug = wallpaper.slug;
                    info.color = wallpaper.color;
                    applyLocalWallpaper(info);
                }
            };
            view.setParams(1, true, true);
            view.setSize(AndroidUtilities.dp(64));
            view.setWallpaper(0, 0, wallpaper, selected ? wallpaper : null, null, false);
            View choice = view.getChildAt(0);
            choice.setContentDescription("纯色背景：" + names[i]);
            choice.setSelected(selected);
            backgroundsRow.addView(view, LayoutHelper.createLinear(64, 67, Gravity.CENTER_VERTICAL, 4, 0, 4, 0));
        }
    }

    private static boolean isPhotoBackground() {
        Theme.OverrideWallpaperInfo current = Theme.getActiveTheme().overrideWallpaper;
        return current != null && !current.isDefault() && !current.isColor() && !TextUtils.isEmpty(current.fileName);
    }

    private void applyLocalWallpaper(Theme.OverrideWallpaperInfo info) {
        wallpaperChoice++;
        Theme.getActiveTheme().setOverrideWallpaper(info);
        Theme.reloadWallpaper(true);
    }

    /** The picked photo, scaled to the screen with its EXIF rotation applied, becomes the background. */
    @Override
    public void onActivityResultFragment(int requestCode, int resultCode, Intent data) {
        if (requestCode != PICK_WALLPAPER) return;
        Theme.ThemeInfo theme = pickerTheme;
        pickerTheme = null;
        if (isFinished || finishing || theme == null || pickerChoice != wallpaperChoice
                || theme != Theme.getActiveTheme() || pickerAccent != theme.currentAccentId
                || resultCode != Activity.RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        int choice = pickerChoice;
        Uri uri = data.getData();
        int accent = pickerAccent;
        Theme.OverrideWallpaperInfo previous = theme.overrideWallpaper;
        String name = theme.generateWallpaperName(null, false);
        Utilities.globalQueue.postRunnable(() -> {
            float side = Math.max(AndroidUtilities.displaySize.x, AndroidUtilities.displaySize.y);
            Bitmap bitmap = ImageLoader.loadBitmap(null, uri, side, side, true);
            java.io.File picture = WallpaperFiles.userPicture(name);
            boolean saved = bitmap != null
                    && WallpaperFiles.saveBitmap(bitmap, Bitmap.CompressFormat.JPEG, 87, picture);
            AndroidUtilities.runOnUIThread(() -> {
                if (choice != wallpaperChoice || isFinished || finishing || theme != Theme.getActiveTheme()
                        || accent != theme.currentAccentId || previous != theme.overrideWallpaper) {
                    if (saved) Utilities.globalQueue.postRunnable(picture::delete);
                    return;
                }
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
                theme.setOverrideWallpaper(info);
                Theme.reloadWallpaper(true);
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
        wallpaperChoice++;
        NotificationCenter.getGlobalInstance().removeObserver(themeObserver, NotificationCenter.needSetDayNightTheme);
        NotificationCenter.getGlobalInstance().removeObserver(themeObserver, NotificationCenter.didSetNewTheme);
        NotificationCenter.getGlobalInstance().removeObserver(themeObserver, NotificationCenter.didSetNewWallpapper);
        super.onFragmentDestroy();
    }
}
