package io.github.baba983.nativedo.settings;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.ImageLoader;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.Utilities;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.Cells.ChatListCell;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.Stories.recorder.ButtonWithCounterView;
import org.telegram.ui.Cells.TextCell;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.RLottieDrawable;
import org.telegram.ui.DialogsActivity;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.utils.wallpaper.WallpaperFiles;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.ChatMessageCell;
import org.telegram.ui.Cells.RadioColorCell;
import org.telegram.ui.Cells.ThemePreviewMessagesCell;
import org.telegram.ui.Cells.ThemesHorizontalListCell;
import org.telegram.ui.Cells.WallpaperCell;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalFragment;
import org.telegram.ui.ThemeActivity;
import org.telegram.ui.WallpapersListActivity.ColorWallpaper;

import java.util.ArrayList;
import java.util.Collections;

import io.github.baba983.nativedo.hooks.NativeDoHooks;
import io.github.baba983.nativedo.topic.DiscourseReactionPicker;

/**
 * The appearance page: the theme list, the accent colours and night mode, built from upstream's
 * own cells.
 *
 * <p>Upstream's chat-settings page ({@code ThemeActivity} BASIC) is not hosted: its theme picker
 * waits for Telegram's server themes forever, and its other rows (name colour, app icons,
 * stickers, sharing a theme) need a Telegram account. The browser and editor use local accents
 * without Telegram's theme upload or wallpaper catalogue. The chat background is picked
 * from solid colours or the reader's own photos and stored only on the device. Every switch goes through
 * {@code needSetDayNightTheme}, which the shell applies locally. The local night page omits
 * location lookup and cloud theme editing.</p>
 */
public class AppearanceFragment extends UniversalFragment {

    static final int ROW_NIGHT = 1;
    static final int ROW_PHOTO = 2;
    static final int ROW_QUICK_REACTION = 3;
    static final int ROW_BACKGROUND = 5;
    static final int ROW_BROWSE = 4;
    static final int ROW_COLOR = 6;
    static final int ROW_TEXT_SIZE = 100;
    static final int ROW_BUBBLE_RADIUS = 30;
    static final int ROW_CHAT_LIST = 31;
    /** ThemeActivity's own text-size range. */
    private static final int MIN_FONT_SIZE = 12;
    private static final int MAX_FONT_SIZE = 30;
    private static final int PICK_WALLPAPER = 0x4e44;

    /** Solid backgrounds: the logo's off-white and charcoal, then soft tints for light and dark themes. */
    private static final int[] BACKGROUND_COLORS = {
            0xFFF0F0F0, 0xFFF5EBD7, 0xFFDDE7F2, 0xFFDDEFE3, 0xFFE6E0F2,
            0xFF1C1C1E, 0xFF2A241B, 0xFF1E2630, 0xFF1D2620,
    };

    private HorizontalScrollView backgroundsScroll;
    private ThemesHorizontalListCell themesCell;
    private TextCell dayNightCell;
    private RLottieDrawable sun;
    private ThemePreviewMessagesCell preview;
    private UItem bubbleRadius;
    private ChatListCell chatList;
    private LocalThemeAccents accents;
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
    protected CharSequence getTitle() {
        return "外观";
    }

    @Override
    public View createView(Context context) {
        setHasOwnBackground(true);
        loadThemes();
        themesCell = new ThemesHorizontalListCell(context, this, ThemeActivity.THEME_TYPE_THEMES_BROWSER,
                defaultThemes, customThemes) {
            @Override
            protected void showOptionsForTheme(Theme.ThemeInfo theme) {
                showThemeOptions(AppearanceFragment.this, theme, this);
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
        preview = messagePreview(context, this);

        chatList = new ChatListCell(context) {
            @Override
            protected void didSelectChatType(boolean threeLines) {
                if (SharedConfig.useThreeLinesLayout == threeLines) return;
                SharedConfig.setUseThreeLinesLayout(threeLines);
            }
        };

        accents = new LocalThemeAccents();
        accents.refresh(this, themesCell);

        backgroundsScroll = new HorizontalScrollView(context);
        backgroundsScroll.setHorizontalScrollBarEnabled(false);
        backgroundsRow = new LinearLayout(context);
        backgroundsRow.setOrientation(LinearLayout.HORIZONTAL);
        backgroundsRow.setPadding(AndroidUtilities.dp(15), 0, AndroidUtilities.dp(15), 0);
        backgroundsScroll.addView(backgroundsRow);
        fillBackgrounds(context);

        super.createView(context);
        listView.setSections();
        listView.setSectionsDrawBackground(true);
        listView.setCaptureSectionsDecoratorAllowed(true);
        listView.setVerticalScrollBarEnabled(false);
        NotificationCenter.getGlobalInstance().addObserver(themeObserver, NotificationCenter.needSetDayNightTheme);
        NotificationCenter.getGlobalInstance().addObserver(themeObserver, NotificationCenter.didSetNewTheme);
        NotificationCenter.getGlobalInstance().addObserver(themeObserver, NotificationCenter.didSetNewWallpapper);
        return fragmentView;
    }

    private static ThemePreviewMessagesCell messagePreview(Context context, BaseFragment host) {
        ThemePreviewMessagesCell preview = new ThemePreviewMessagesCell(context, host.getParentLayout(), 0);
        bindLocalPreview(preview);
        preview.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        return preview;
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asHeader(ROW_TEXT_SIZE, "文字大小"));
        items.add(UItem.asIntSlideView(0, MIN_FONT_SIZE, SharedConfig.fontSize, MAX_FONT_SIZE,
                size -> String.valueOf(size), this::setFontSize));
        items.add(UItem.asCustom(preview, LayoutHelper.WRAP_CONTENT));
        items.add(UItem.asHeader(ROW_BUBBLE_RADIUS, "消息圆角"));
        if (bubbleRadius == null || bubbleRadius.intValue != SharedConfig.bubbleRadius) {
            bubbleRadius = UItem.asIntSlideView(0, 0, SharedConfig.bubbleRadius, 17, String::valueOf, radius -> {
                bubbleRadius.intValue = SharedConfig.bubbleRadius = radius;
                MessagesController.getGlobalMainSettings().edit().putInt("bubbleRadius", radius).apply();
                refreshPreview();
            });
        }
        items.add(bubbleRadius);
        items.add(UItem.asShadow("重新打开帖子后，正文大小和消息圆角生效。"));
        items.add(UItem.asHeader(ROW_CHAT_LIST, "列表行数"));
        items.add(UItem.asCustom(chatList, LayoutHelper.WRAP_CONTENT));
        items.add(UItem.asShadow(null));
        items.add(UItem.asHeader("主题"));
        items.add(UItem.asCustom(themesCell, 148));
        if (accents.row != null) {
            items.add(UItem.asCustom(accents.row, 62));
        }
        items.add(UItem.asCustom(dayNightCell, LayoutHelper.WRAP_CONTENT));
        items.add(UItem.asButton(ROW_BROWSE, R.drawable.msg_colors, "浏览主题"));
        items.add(UItem.asShadow("长按主题可指定日间或夜间切换时使用的主题。"));
        items.add(UItem.asHeader(ROW_BACKGROUND, "聊天背景"));
        items.add(UItem.asCustom(backgroundsScroll, 88));
        Theme.OverrideWallpaperInfo wallpaper = Theme.getActiveTheme().overrideWallpaper;
        items.add(UItem.asButton(ROW_COLOR, "自定义纯色背景", wallpaper != null && wallpaper.isColor()
                ? String.format("#%06X", wallpaper.color & 0xffffff) : null));
        items.add(UItem.asButton(ROW_PHOTO, "从相册选择图片", isPhotoBackground() ? "使用中" : null));
        items.add(UItem.asShadow("背景只保存在本机，跟随当前主题。"));
        items.add(UItem.asButton(ROW_QUICK_REACTION, "双击反应", DiscourseReactionPicker.label(contentView.getContext())));
        items.add(UItem.asShadow("打开帖子后可选择站点允许的反应。帖子和聊天共用此设置，不可用时双击不发送。"));
        items.add(UItem.asHeader("夜间模式"));
        items.add(UItem.asButton(ROW_NIGHT, "自动夜间模式", LocalNightFragment.modeName(Theme.selectedAutoNightType)));
        items.add(UItem.asShadow(null));
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == ROW_NIGHT) {
            presentFragment(new LocalNightFragment());
        } else if (item.id == ROW_BROWSE) {
            presentFragment(new ThemeBrowser());
        } else if (item.id == ROW_COLOR) {
            Theme.ThemeInfo theme = Theme.getActiveTheme();
            int accent = theme.currentAccentId;
            int choice = wallpaperChoice;
            Theme.OverrideWallpaperInfo previous = theme.overrideWallpaper;
            int initial = previous != null && previous.isColor() ? previous.color
                    : Theme.getColor(Theme.key_chat_wallpaper);
            showDialog(new SolidWallpaperPicker(getParentActivity(), getResourceProvider(), initial, color -> {
                if (!isFinished && !finishing && theme == Theme.getActiveTheme() && accent == theme.currentAccentId
                        && choice == wallpaperChoice && previous == theme.overrideWallpaper) {
                    applySolidWallpaper(color);
                }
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
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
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
        refreshPreview();
    }

    private void refreshPreview() {
        for (ChatMessageCell cell : preview.getCells()) {
            cell.getMessageObject().resetLayout();
            cell.requestLayout();
            cell.invalidate();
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
        accents.refresh(this, themesCell);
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

    private static final class ThemeBrowser extends ThemeActivity implements NativeDoHooks.LocalThemeBrowser {
        ThemeBrowser() {
            super(THEME_TYPE_THEMES_BROWSER);
        }

        @Override public void bindPreview(ThemePreviewMessagesCell preview) {
            bindLocalPreview(preview);
        }

        @Override public void showOptions(Theme.ThemeInfo theme, ThemesHorizontalListCell cell) {
            showThemeOptions(this, theme, cell);
        }
    }

    private static void bindLocalPreview(ThemePreviewMessagesCell preview) {
        // Type 0 normally resolves the reply author from a Telegram account.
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
    }

    private static void showThemeOptions(BaseFragment host, Theme.ThemeInfo theme, ThemesHorizontalListCell cell) {
        if (host.getParentActivity() == null) return;
        String mode = theme.isDark() ? "夜间" : "日间";
        host.showDialog(new AlertDialog.Builder(host.getParentActivity()).setTitle(theme.getName())
                .setItems(new String[]{"应用主题", "设为" + mode + "切换主题"}, (dialog, which) -> {
                    if (which == 0) {
                        cell.selectTheme(theme, cell);
                        cell.scrollToCurrentTheme(cell.getWidth(), true);
                    } else {
                        host.getContext().getSharedPreferences("themeconfig", Activity.MODE_PRIVATE).edit()
                                .putString(theme.isDark() ? "lastDarkTheme" : "lastDayTheme", theme.getKey()).apply();
                    }
                }).create());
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
                    wallpaperChoice++;
                    presentFragment(new WallpaperPreview(null, wallpaper.color));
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

    private void applySolidWallpaper(int color) {
        Theme.OverrideWallpaperInfo info = new Theme.OverrideWallpaperInfo();
        info.slug = Theme.COLOR_BACKGROUND_SLUG;
        info.color = color;
        applyLocalWallpaper(info);
    }

    private void applyLocalWallpaper(Theme.OverrideWallpaperInfo info) {
        wallpaperChoice++;
        Theme.getActiveTheme().setOverrideWallpaper(info);
        Theme.reloadWallpaper(true);
    }

    /** Keep the decoded photo in memory until the reader confirms the preview. */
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
        Utilities.globalQueue.postRunnable(() -> {
            float side = Math.max(AndroidUtilities.displaySize.x, AndroidUtilities.displaySize.y);
            Bitmap bitmap = ImageLoader.loadBitmap(null, uri, side, side, true);
            AndroidUtilities.runOnUIThread(() -> {
                if (choice != wallpaperChoice || isFinished || finishing || !isLastFragment() || theme != Theme.getActiveTheme()
                        || accent != theme.currentAccentId || previous != theme.overrideWallpaper) {
                    return;
                }
                if (bitmap == null) {
                    BulletinFactory.of(this).createErrorBulletin("无法读取这张图片").show();
                } else {
                    presentFragment(new WallpaperPreview(bitmap, 0));
                }
            });
        });
    }

    private final class WallpaperPreview extends BaseFragment {
        private final Theme.ThemeInfo theme = Theme.getActiveTheme();
        private final Theme.OverrideWallpaperInfo previous = theme.overrideWallpaper;
        private final int accent = theme.currentAccentId;
        private final int choice = wallpaperChoice;
        private final Bitmap bitmap;
        private final int color;
        private boolean saving;
        private ButtonWithCounterView apply;

        WallpaperPreview(Bitmap bitmap, int color) {
            this.bitmap = bitmap;
            this.color = color;
        }

        @Override public View createView(Context context) {
            actionBar.setTitle("背景预览");
            actionBar.setBackButtonImage(R.drawable.ic_ab_back);
            actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
                @Override public void onItemClick(int id) {
                    if (id == -1) finishFragment();
                }
            });
            FrameLayout root = new FrameLayout(context);
            ThemePreviewMessagesCell messages = messagePreview(context, this);
            messages.setGravity(Gravity.CENTER_VERTICAL);
            messages.setOverrideBackground(bitmap == null ? new ColorDrawable(color)
                    : new BitmapDrawable(context.getResources(), bitmap));
            root.addView(messages, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
            apply = new ButtonWithCounterView(context, getResourceProvider()).setRound();
            apply.setText("设置背景");
            apply.setLoading(saving);
            apply.setOnClickListener(v -> confirm());
            root.addView(apply, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 48, Gravity.BOTTOM, 16, 0, 16, 16));
            return fragmentView = root;
        }

        @Override public void onTransitionAnimationStart(boolean open, boolean backward) {
            super.onTransitionAnimationStart(open, backward);
            // System Back can close the layout directly without calling finishFragment().
            if (!open && backward) setFinishing(true);
        }

        private boolean current() {
            return !isFinished && !finishing && isLastFragment() && choice == wallpaperChoice
                    && theme == Theme.getActiveTheme() && accent == theme.currentAccentId
                    && previous == theme.overrideWallpaper;
        }

        private void confirm() {
            if (saving) return;
            if (!current()) {
                finishFragment();
                return;
            }
            if (bitmap == null) {
                applySolidWallpaper(color);
                finishFragment();
                return;
            }
            saving = true;
            apply.setLoading(true);
            String name = theme.generateWallpaperName(null, false);
            java.io.File picture = WallpaperFiles.userPicture(name);
            Utilities.globalQueue.postRunnable(() -> {
                boolean saved = WallpaperFiles.saveBitmap(bitmap, Bitmap.CompressFormat.JPEG, 87, picture);
                AndroidUtilities.runOnUIThread(() -> {
                    if (!current()) {
                        if (saved) Utilities.globalQueue.postRunnable(picture::delete);
                        if (isLastFragment() && !finishing && !isFinished) finishFragment();
                        return;
                    }
                    if (!saved) {
                        saving = false;
                        apply.setLoading(false);
                        BulletinFactory.of(this).createErrorBulletin("无法保存这张图片").show();
                        return;
                    }
                    Theme.OverrideWallpaperInfo info = new Theme.OverrideWallpaperInfo();
                    info.slug = "";
                    info.fileName = info.originalFileName = name;
                    applyLocalWallpaper(info);
                    finishFragment();
                });
            });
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
