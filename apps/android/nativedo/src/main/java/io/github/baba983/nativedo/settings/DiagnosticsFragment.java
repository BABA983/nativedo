package io.github.baba983.nativedo.settings;

import android.app.Activity;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.view.View;

import androidx.core.content.FileProvider;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.Utilities;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalFragment;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;

import io.github.baba983.nativedo.core.session.SessionDiagnostics;

/** Explicit consent and sharing of the client's bounded, allowlisted session evidence. */
public class DiagnosticsFragment extends UniversalFragment {
    private static final int RECORD = 1, EXPORT = 2, CLEAR = 3, SAVE = 4, REPORT = 5, COPY_CRASH = 6;
    /** The system's document creator; what it answers is written by [onActivityResultFragment]. */
    private static final int SAVE_REQUEST = 4701;
    private int activeAction;
    private volatile boolean destroyed;
    /** The export awaiting a destination, kept only between the export callback and the picker. */
    private File pendingSave;

    @Override
    protected CharSequence getTitle() {
        return "诊断";
    }

    /** Upstream's simple glass header, the same one its settings sub-pages use. */
    @Override
    protected boolean useSimpleActionBar() {
        return true;
    }

    @Override
    protected RecyclerListView getListViewForSimpleGlass() {
        return listView;
    }

    @Override
    public View createView(Context context) {
        SessionDiagnostics.initialize(context);
        View view = super.createView(context);
        listView.setSections();
        listView.setSectionsDrawBackground(true);
        return view;
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asCheck(RECORD, "记录会话诊断")
                .setEnabled(activeAction == 0)
                .setChecked(SessionDiagnostics.isEnabled(getContext())));
        items.add(UItem.asShadow("默认关闭。仅记录会话事件、状态码、Cookie 是否存在及轮换标记，不记录 Cookie 值、账号、网址、正文或草稿。最多保留两份各 256 KiB 的日志，选择会在重启后保留。"));
        items.add(action(EXPORT, "分享诊断日志"));
        items.add(action(SAVE, "保存诊断日志到文件"));
        items.add(UItem.asShadow("导出的是包含应用版本与 Android 版本的 ZIP：分享交给系统分享面板，保存则由你在系统文件选择器里挑位置（例如下载目录），两条路都不会自动上传。登录失效后仍可导出。关闭记录不会删除已有日志。"));
        items.add(action(CLEAR, "清除诊断日志").red());
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader("闪退与反馈"));
        items.add(action(REPORT, "反馈问题"));
        boolean hasCrash = !io.github.baba983.nativedo.diagnostics.CrashReports.reports(getContext()).isEmpty();
        if (hasCrash) {
            items.add(action(COPY_CRASH, "复制最近一次闪退报告"));
        }
        items.add(UItem.asShadow("应用闪退时会在本机留下一份报告，最多保留 5 份，并随诊断日志一起导出。报告只含应用和系统版本、出错的代码位置，异常信息里的网址、用户名、邮箱、IP、Cookie 与令牌已脱敏。「反馈问题」会在浏览器里打开 GitHub 的问题模板"
                + (hasCrash ? "，并附上最近一次闪退报告" : "") + "，提交前你可以检查和修改全部内容。"));
    }

    private UItem action(int id, String label) {
        return (activeAction == id ? UItem.asButtonLoadingValue(id, label) : UItem.asButton(id, label))
                .setEnabled(activeAction == 0);
    }

    private boolean canUpdate() {
        return !destroyed && !isFinishing() && getParentActivity() != null;
    }

    private void setActiveAction(int action) {
        activeAction = action;
        listView.adapter.update(true);
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        if (activeAction != 0 || !canUpdate()) return;
        if (item.id == RECORD) {
            if (SessionDiagnostics.isEnabled(getContext())) {
                SessionDiagnostics.setEnabled(getContext(), false);
                listView.adapter.update(true);
            } else {
                showDialog(new AlertDialog.Builder(getParentActivity())
                        .setTitle("记录会话诊断")
                        .setMessage("开启后将保留脱敏的会话事件，帮助排查登录失效。不会记录凭据或正文，也不会自动上传。你可以随时关闭并清除日志。")
                        .setPositiveButton("开启", (dialog, which) -> {
                            if (!canUpdate() || activeAction != 0) return;
                            SessionDiagnostics.setEnabled(getContext(), true);
                            listView.adapter.update(true);
                        }).setNegativeButton("取消", null).create());
            }
        } else if (item.id == REPORT) {
            String report = io.github.baba983.nativedo.diagnostics.CrashReports.latest(getContext());
            try {
                getParentActivity().startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse(io.github.baba983.nativedo.diagnostics.CrashReports.issueUrl(report))));
            } catch (Exception e) {
                notice(true, "无法打开浏览器", "请在浏览器中访问 " + io.github.baba983.nativedo.diagnostics.CrashReports.ISSUE_URL);
            }
        } else if (item.id == COPY_CRASH) {
            String report = io.github.baba983.nativedo.diagnostics.CrashReports.latest(getContext());
            if (report != null && org.telegram.messenger.AndroidUtilities.addToClipboard(report)) {
                org.telegram.ui.Components.BulletinFactory.of(this).createCopyBulletin("闪退报告已复制").show();
            } else {
                notice(true, "复制失败", "无法复制闪退报告，请稍后重试。");
            }
        } else if (item.id == EXPORT || item.id == SAVE) {
            setActiveAction(item.id);
            final Context context = getContext().getApplicationContext();
            SessionDiagnostics.export(context, file -> {
                if (!canUpdate()) return;
                if (file != null && activeAction == SAVE) {
                    chooseDestination(file);
                    return;
                }
                setActiveAction(0);
                if (file == null) {
                    notice(true, "导出失败", "无法创建诊断日志，请稍后重试。");
                    return;
                }
                try {
                    Uri uri = FileProvider.getUriForFile(context, context.getPackageName() + ".provider", file);
                    Intent send = new Intent(Intent.ACTION_SEND).setType("application/zip")
                            .putExtra(Intent.EXTRA_STREAM, uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    send.setClipData(ClipData.newRawUri("会话诊断", uri));
                    getParentActivity().startActivity(Intent.createChooser(send, "分享诊断日志"));
                } catch (Exception ignored) {
                    notice(true, "分享失败", "无法打开系统分享，请稍后重试。");
                }
            });
        } else if (item.id == CLEAR) {
            AlertDialog alert = new AlertDialog.Builder(getParentActivity())
                    .setTitle("清除诊断日志")
                    .setMessage("删除本机的会话诊断日志、闪退报告与导出 ZIP，不影响登录或草稿。已分享出去的文件无法撤回；如果记录仍开启，后续事件会继续记录。")
                    .setPositiveButton("清除", (dialog, which) -> {
                        if (!canUpdate() || activeAction != 0) return;
                        setActiveAction(CLEAR);
                        io.github.baba983.nativedo.diagnostics.CrashReports.clear(getContext());
                        SessionDiagnostics.clear(getContext(), success -> {
                            if (!canUpdate()) return;
                            setActiveAction(0);
                            notice(!success, success ? "日志已清除" : "清除失败",
                                    success ? "本机诊断日志与导出文件已删除。" : "部分文件无法删除，请稍后重试。");
                        });
                    }).setNegativeButton("取消", null).create();
            showDialog(alert);
            alert.redPositive();
        }
    }

    private void chooseDestination(File file) {
        pendingSave = file;
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        Intent create = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/zip")
                .putExtra(Intent.EXTRA_TITLE, "session-diagnostics-" + stamp + ".zip");
        try {
            startActivityForResult(create, SAVE_REQUEST);
        } catch (Exception ignored) {
            pendingSave = null;
            setActiveAction(0);
            notice(true, "保存失败", "无法打开系统文件选择器，请稍后重试。");
        }
    }

    /** A finished action's result as upstream's two-line Bulletin, not a dialog to dismiss. */
    private void notice(boolean failed, String title, String message) {
        org.telegram.ui.Components.BulletinFactory.of(this).createSimpleBulletin(
                failed ? org.telegram.messenger.R.raw.chats_infotip : org.telegram.messenger.R.raw.contact_check,
                title, message).show();
    }

    /**
     * The document creator's answer: copy the exported ZIP to the place the reader picked. A
     * cancelled picker and a failed write both leave the cached export alone, so the next attempt
     * (or a share) still has it.
     */
    @Override
    public void onActivityResultFragment(int requestCode, int resultCode, Intent data) {
        if (requestCode != SAVE_REQUEST || pendingSave == null || !canUpdate()) return;
        File source = pendingSave;
        pendingSave = null;
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) {
            setActiveAction(0);
            if (resultCode == Activity.RESULT_OK) notice(true, "保存失败", "没有收到保存位置，请重试。");
            return;
        }
        Context context = getContext().getApplicationContext();
        Uri destination = data.getData();
        Utilities.globalQueue.postRunnable(() -> {
            if (destroyed) return;
            boolean saved = copyArchive(context, source, destination);
            AndroidUtilities.runOnUIThread(() -> {
                if (!canUpdate()) return;
                setActiveAction(0);
                if (saved) {
                    notice(false, "已保存", "诊断日志已写入你选择的位置，可以回到浏览器上传它。");
                } else {
                    notice(true, "保存失败", "无法写入所选位置，请换一个位置重试。");
                }
            });
        });
    }

    private static boolean copyArchive(Context context, File source, Uri destination) {
        try (InputStream in = new FileInputStream(source);
             OutputStream out = context.getContentResolver().openOutputStream(destination)) {
            if (out == null) return false;
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
            }
        } catch (Exception ignored) {
            return false;
        }
        return true;
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }

    @Override
    public void onFragmentDestroy() {
        destroyed = true;
        pendingSave = null;
        super.onFragmentDestroy();
    }

    @Override
    public boolean isSupportEdgeToEdge() {
        return true;
    }
}
