package io.github.baba983.nativedo.settings;

import android.content.Context;
import android.view.View;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.ActionBar.SimpleActionBarDoneButton;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.CacheControlActivity.ClearCacheButton;
import org.telegram.ui.Cells.CheckBoxCell;
import org.telegram.ui.Cells.LoadingCell;
import org.telegram.ui.Components.CacheChart;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.SlideChooseView;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalFragment;

import java.util.ArrayList;

/**
 * What the app's caches cost and the button that empties them, drawn the way Telegram's cells
 * draw a settings value.
 *
 * <p>The caches are telegram-shaped because the loaders are: avatars, post images, emoji and
 * attachments are written into the directories upstream's {@code FileLoader} reads, so the same
 * measurement and cleanup upstream's storage screen performs apply here. This screen is our own
 * rather than a hosted {@code CacheControlActivity} because hosting would open Telegram's
 * file-path index database ({@code FilePathDatabase}) and its per-file deletion path writes to
 * it - a Telegram artifact this client deliberately does not create. The measurement and the
 * sweep here cover the same directories, and neither touches the session store the reader's
 * login lives in.</p>
 */
public class StorageFragment extends UniversalFragment {

    private static final int[] GROUPS = {StorageLoader.IMAGES, StorageLoader.DOCUMENTS, StorageLoader.OTHER};
    private static final String[] LABELS = {"图片与视频", "文件", "其他缓存"};
    private static final int APPLY = 5;
    static final int ROW_PREVIEWS = 7;
    static final int ROW_LIMIT = 8;
    static final int ROW_KEEP = 9;

    /** The chart's segments, in the rows' order; upstream draws the last one ("other") first. */
    private static final int[] CHART_COLORS = {
            Theme.key_statisticChartLine_lightblue,
            Theme.key_statisticChartLine_green,
            Theme.key_statisticChartLine_golden,
    };
    private static final int[] CHART_PARTICLES = {
            org.telegram.messenger.R.raw.cache_photos,
            org.telegram.messenger.R.raw.cache_documents,
            org.telegram.messenger.R.raw.cache_other,
    };

    private CacheChart chart;
    private ClearCacheButton clearButton;
    private SimpleActionBarDoneButton applyButton;
    private SlideChooseView keepSlider, limitSlider;
    private StorageSizes sizes;
    private int selected = StorageLoader.ALL;
    private int measurement;
    private boolean measuring = true;
    private boolean clearing;

    /** The day/night switch recolors this page in place, like the settings tab's own. */
    private final org.telegram.messenger.NotificationCenter.NotificationCenterDelegate themeObserver =
            (id, account, args) -> {
                if (id != org.telegram.messenger.NotificationCenter.needSetDayNightTheme) {
                    return;
                }
                chart.updateColors();
                clearButton.updateColors();
                notifyRowsChanged();
                if (simpleActionBar != null) {
                    simpleActionBar.updateColors();
                    simpleActionBar.invalidate();
                }
                if (fragmentView != null) {
                    fragmentView.invalidate();
                }
            };

    /** Upstream's simple glass header, the same one its storage screen uses. */
    @Override
    protected boolean useSimpleActionBar() {
        return true;
    }

    // The chart's central amount scrolls directly behind the title.
    @Override
    protected boolean useFadeDrawableForActionBar() {
        return false;
    }

    @Override
    public boolean isSupportEdgeToEdge() {
        return true;
    }

    @Override
    protected CharSequence getTitle() {
        return "存储使用";
    }

    @Override
    public View createView(Context context) {
        setHasOwnBackground(true);
        chart = new CacheChart(context, CHART_COLORS.length, CHART_COLORS, CacheChart.TYPE_CACHE, CHART_PARTICLES) {
            @Override
            protected void onSectionDown(int index, boolean down) {
                if (down && !measuring && !clearing && index >= 0 && index < GROUPS.length) {
                    listView.highlightRow(() -> listView.findPositionByItemId(GROUPS[index]), 0);
                } else {
                    listView.removeHighlightRow();
                }
            }
        };
        // As in DataUsage2Activity, let the list intercept scrolls. Disallowing interception
        // makes RecyclerListView clear the selector immediately after onSectionDown.
        chart.setInterceptTouch(false);
        chart.setTag(RecyclerListView.TAG_NOT_SECTION);
        clearButton = new ClearCacheButton(context);
        // The public button exposes setSize, but only its inner frame receives taps.
        clearButton.getChildAt(0).setOnClickListener(v -> confirmClear());
        keepSlider = slider(context, StorageJanitor.KEEP_DAYS, true);
        limitSlider = slider(context, StorageJanitor.LIMIT_MB, false);
        super.createView(context);
        applyButton = simpleActionBar.createDoneButton(APPLY, "应用");
        applyButton.setContentDescription("应用自动清理设置");
        simpleActionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) finishFragment();
                else if (id == APPLY) confirmLimits();
            }
        });
        org.telegram.ui.ActionBar.ThemeBind.backgroundColor(simpleActionBar, Theme.key_windowBackgroundGray, getResourceProvider());
        listView.setSections();
        listView.setSectionsDrawBackground(true);
        listView.setCaptureSectionsDecoratorAllowed(true);
        listView.setVerticalScrollBarEnabled(false);
        loadSizes();
        org.telegram.messenger.NotificationCenter.getGlobalInstance().addObserver(
                themeObserver, org.telegram.messenger.NotificationCenter.needSetDayNightTheme);
        return fragmentView;
    }

    @Override
    protected RecyclerListView getListViewForSimpleGlass() {
        return listView;
    }

    private void loadSizes() {
        int request = ++measurement;
        measuring = true;
        notifyRowsChanged();
        StorageLoader.INSTANCE.sizes(loaded -> {
            if (request != measurement || isFinished) return kotlin.Unit.INSTANCE;
            sizes = loaded;
            measuring = false;
            // UItem's round-checkbox diff ignores the value and enabled state. Rebind
            // after measurement even if all three check marks stayed the same.
            updateSelection(false);
            return kotlin.Unit.INSTANCE;
        });
    }

    private long bytes(int group) {
        if (sizes == null) return 0;
        if (group == StorageLoader.IMAGES) return sizes.getImagesAndVideos();
        if (group == StorageLoader.DOCUMENTS) return sizes.getDocuments();
        return sizes.getOtherCache();
    }

    private long selectedBytes() {
        long total = 0;
        for (int group : GROUPS) {
            if ((selected & group) != 0) total += bytes(group);
        }
        return total;
    }

    private void updateSelection(boolean animateRows) {
        CacheChart.SegmentSize[] segments = new CacheChart.SegmentSize[GROUPS.length];
        for (int i = 0; i < GROUPS.length; i++) {
            segments[i] = CacheChart.SegmentSize.of(bytes(GROUPS[i]), (selected & GROUPS[i]) != 0);
        }
        chart.setSegments(sizes.getTotal(), true, segments);
        listView.adapter.update(animateRows);
    }

    private void notifyRowsChanged() {
        if (listView != null && listView.adapter != null) {
            listView.adapter.update(true);
        }
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asCustom(chart));
        // UniversalAdapter binds round checkbox rows to upstream CheckBoxCell.
        for (int i = 0; i < GROUPS.length; i++) {
            int group = GROUPS[i];
            int color = CHART_COLORS[i];
            UItem row = UItem.asRoundCheckbox(group, LABELS[i])
                    .setChecked((selected & group) != 0).setEnabled(!measuring && !clearing);
            row.textValue = sizeText(bytes(group));
            items.add(row.onBind(view -> {
                CheckBoxCell cell = (CheckBoxCell) view;
                cell.getValueTextView().setText(row.textValue);
                cell.setCheckBoxColor(color, Theme.key_windowBackgroundWhiteGrayIcon, Theme.key_checkboxCheck);
            }));
        }
        clearButton.setSize(selected == StorageLoader.ALL, selectedBytes());
        if (measuring || clearing) clearButton.setDisabled(true);
        items.add(UItem.asCustom(clearButton, LayoutHelper.WRAP_CONTENT));
        items.add(UItem.asShadow(measuring
                ? "正在计算缓存占用…"
                : "共 " + sizeText(sizes.getTotal()) + "，已选 " + sizeText(selectedBytes())
                        + "。清理后需要时会重新下载，不影响登录状态、草稿与阅读进度。"));

        Context context = getContext();
        if (context == null) {
            return;
        }
        items.add(UItem.asHeader("移动网络"));
        items.add(UItem.asCheck(ROW_PREVIEWS, "只加载预览图")
                .setChecked(MediaDataSettings.previewsOnMobile(context)));
        items.add(UItem.asShadow("打开后，用移动网络或按流量计费的网络时，图片先显示预览，点开图片再下载原图。附件在任何网络下都要点按才下载。"));
        items.add(UItem.asHeader(ROW_KEEP, "保留时间"));
        items.add(UItem.asCustom(keepSlider));
        items.add(UItem.asHeader(ROW_LIMIT, "缓存上限"));
        items.add(UItem.asCustom(limitSlider));
        items.add(UItem.asShadow("超过保留时间的缓存，以及总量超出上限时最早的缓存，会在打开应用时自动删除，需要时再重新下载。"));
        updateApplyButton();
    }

    private void updateApplyButton() {
        Context context = getContext();
        if (applyButton == null || context == null) return;
        boolean changed = StorageJanitor.KEEP_DAYS[keepSlider.getSelectedIndex()] != StorageJanitor.keepDays(context)
                || StorageJanitor.LIMIT_MB[limitSlider.getSelectedIndex()] != StorageJanitor.limitMb(context);
        applyButton.setActive(changed && !clearing && !measuring, applyButton.isLaidOut());
    }

    private static String keepText(int days) {
        switch (days) {
            case 0: return "永久";
            case 7: return "1 周";
            case 30: return "1 个月";
            default: return days + " 天";
        }
    }

    private static String limitText(int mb) {
        if (mb == 0) {
            return "不限";
        }
        return mb >= 1024 ? (mb / 1024) + " GB" : mb + " MB";
    }

    /** The slider reports intermediate stops even on a cancelled drag. Only Apply may sweep. */
    private SlideChooseView slider(Context context, int[] values, boolean keep) {
        String[] labels = new String[values.length];
        int current = keep ? StorageJanitor.keepDays(context) : StorageJanitor.limitMb(context);
        int selected = 0;
        for (int i = 0; i < values.length; i++) {
            labels[i] = keep ? keepText(values[i]) : limitText(values[i]);
            if (values[i] == current) selected = i;
        }
        SlideChooseView slider = new SlideChooseView(context, getResourceProvider());
        slider.setOptions(selected, labels);
        slider.setCallback(index -> updateApplyButton());
        return slider;
    }

    private void confirmLimits() {
        Context context = getParentActivity();
        if (context == null || measuring || clearing || isFinished || !applyButton.isActive() || getVisibleDialog() != null) return;
        int days = StorageJanitor.KEEP_DAYS[keepSlider.getSelectedIndex()];
        int limit = StorageJanitor.LIMIT_MB[limitSlider.getSelectedIndex()];
        showConfirmation(new AlertDialog.Builder(context, getResourceProvider())
                .setTitle("应用自动清理设置")
                .setMessage("保留时间：" + keepText(days) + "\n缓存上限：" + limitText(limit)
                        + "\n应用后会立即清理超出新限制的缓存。")
                .setPositiveButton("应用", (dialog, which) -> {
                    if (getVisibleDialog() != dialog || clearing || measuring || isFinished) return;
                    StorageJanitor.update(context, days, limit, startClearing());
                }));
    }

    private String sizeText(long bytes) {
        return AndroidUtilities.formatFileSize(bytes);
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        if (!item.enabled || clearing) return;
        if (item.id == StorageLoader.IMAGES || item.id == StorageLoader.DOCUMENTS || item.id == StorageLoader.OTHER) {
            if (measuring) return;
            selected ^= item.id;
            updateSelection(true);
        } else if (item.id == ROW_PREVIEWS) {
            MediaDataSettings.setPreviewsOnMobile(getContext(), !MediaDataSettings.previewsOnMobile(getContext()));
            notifyRowsChanged();
        }
    }

    private void confirmClear() {
        if (getParentActivity() == null || measuring || clearing || selectedBytes() == 0) {
            return;
        }
        int confirmed = selected;
        ArrayList<String> names = new ArrayList<>();
        for (int i = 0; i < GROUPS.length; i++) {
            if ((confirmed & GROUPS[i]) != 0) names.add(LABELS[i]);
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(getParentActivity());
        builder.setTitle("清理缓存");
        builder.setMessage("将清理" + android.text.TextUtils.join("、", names) + "，共 " + sizeText(selectedBytes())
                + "。登录状态与草稿不受影响。");
        builder.setPositiveButton("清理", (dialog, which) -> {
            if (getVisibleDialog() == dialog && !clearing && !measuring && !isFinished) clear(confirmed);
        });
        showConfirmation(builder).redPositive();
    }

    private AlertDialog showConfirmation(AlertDialog.Builder builder) {
        AlertDialog alert = builder.setNegativeButton("取消", null).create();
        showDialog(alert);
        if (alert.getButton(AlertDialog.BUTTON_NEGATIVE) instanceof android.widget.TextView cancel) {
            cancel.setSingleLine(false);
            cancel.setEllipsize(null);
        }
        return alert;
    }

    /** Both sweeps only report completion, so show indeterminate progress for slow work. */
    private Runnable startClearing() {
        clearing = true;
        notifyRowsChanged();
        BottomSheet progress = new BottomSheet(getParentActivity(), false);
        progress.fixNavigationBar();
        progress.setCanDismissWithTouchOutside(false);
        progress.setCanDismissWithSwipe(false);
        progress.setCancelable(false);
        progress.setTitle("正在清理缓存…");
        progress.setCustomView(new LoadingCell(getParentActivity()));
        Runnable showProgress = () -> {
            if (!isFinished && !isPaused && clearing) showDialog(progress);
        };
        AndroidUtilities.runOnUIThread(showProgress, 150);
        return () -> {
            AndroidUtilities.cancelRunOnUIThread(showProgress);
            if (getVisibleDialog() == progress) dismissCurrentDialog();
            clearing = false;
            if (!isFinished) loadSizes();
        };
    }

    private void clear(int confirmed) {
        Runnable finish = startClearing();
        StorageLoader.INSTANCE.clear(confirmed, freed -> {
            finish.run();
            if (!isFinished && getParentActivity() != null) {
                org.telegram.ui.Components.BulletinFactory.of(this).createSimpleBulletin(
                        org.telegram.messenger.R.raw.contact_check,
                        "缓存已清理", "已释放 " + AndroidUtilities.formatFileSize(freed)).show();
            }
            return kotlin.Unit.INSTANCE;
        });
    }

    @Override
    public void onFragmentDestroy() {
        org.telegram.messenger.NotificationCenter.getGlobalInstance().removeObserver(
                themeObserver, org.telegram.messenger.NotificationCenter.needSetDayNightTheme);
        super.onFragmentDestroy();
    }
}
