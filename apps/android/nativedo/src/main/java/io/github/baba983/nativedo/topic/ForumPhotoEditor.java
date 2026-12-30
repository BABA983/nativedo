// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.baba983.nativedo.topic;

import android.app.Activity;
import android.graphics.BitmapFactory;
import android.webkit.MimeTypeMap;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.MediaController.PhotoEntry;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.VideoEditedInfo;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.PhotoViewer;

import java.io.File;
import java.io.IOException;
import java.util.function.Consumer;

import io.github.baba983.nativedo.hooks.NativeDoHooks;

/** Single local still. Only the host can upload the result or change a post. */
public final class ForumPhotoEditor extends NativeDoHooks.LocalPhotoProvider {
    public interface Callback {
        /** The caller owns the returned file and must delete it after use. */
        void ready(File edited, String caption, boolean replace);
    }

    private final BaseFragment owner;
    private final Activity activity;
    private final boolean canReplace;
    private final Callback callback;
    private String caption;

    private ForumPhotoEditor(BaseFragment owner, boolean canReplace, Callback callback) {
        this.owner = owner;
        this.activity = owner.getParentActivity();
        this.canReplace = canReplace;
        this.callback = callback;
    }

    public static void prepare(BaseFragment owner, File original, boolean canReplace,
                               Consumer<NativeDoHooks.LocalPhotoProvider> ready, Callback callback) {
        ForumPhotoEditor editor = new ForumPhotoEditor(owner, canReplace, callback);
        if (!editor.active()) return;
        Utilities.globalQueue.postRunnable(() -> {
            editor.entry = workingCopy(original, editor.activity.getCacheDir());
            AndroidUtilities.runOnUIThread(() -> {
                if (editor.entry != null) ready.accept(editor);
                else if (editor.active()) BulletinFactory.of(owner).createErrorBulletin("无法编辑这张图片").show();
            });
        });
    }

    private boolean active() {
        return activity != null && !activity.isFinishing() && !activity.isDestroyed()
                && owner.getParentActivity() == activity && !owner.isFinished && !owner.isPaused();
    }

    // PhotoEntry.deleteAll also deletes path. Never give it the forum cache file, even on cancel.
    private static PhotoEntry workingCopy(File original, File cache) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(original.getAbsolutePath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || "image/gif".equals(bounds.outMimeType)) return null;
        String extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(bounds.outMimeType);
        if (extension == null) return null;
        File copy = null;
        try {
            copy = File.createTempFile("forum-", "." + extension, cache);
            if (AndroidUtilities.copyFile(original, copy) && copy.length() > 0 && copy.length() == original.length()) {
                PhotoEntry photo = localPhoto(copy, bounds.outWidth, bounds.outHeight);
                if (!photo.isLivePhoto()) return photo;
            }
        } catch (IOException | SecurityException ignored) {
            // No fallback to the original.
        }
        if (copy != null) copy.delete();
        return null;
    }

    @Override public CharSequence getTitleFor(int index) { return "编辑图片副本"; }
    @Override public boolean isPhotoChecked(int index) { return true; }
    @Override public boolean canCaptureMorePhotos() { return false; }
    @Override public boolean allowSendingSubmenu() { return false; }

    @Override
    public void sendButtonPressed(int index, VideoEditedInfo video, boolean notify, int date, int repeat, boolean document) {
        // Read the field while visible. The last keyboard edit need not be in entry.caption yet.
        CharSequence text = PhotoViewer.getInstance().getCurrentCaptionText();
        caption = text == null ? "" : text.toString();
    }

    @Override
    public void onClose() {
        super.onClose();
        // PhotoViewer posts its window removal immediately before notifying the provider.
        AndroidUtilities.runOnUIThread(this::chooseDestination);
    }

    private void chooseDestination() {
        if (entry.thumbPath != null) new File(entry.thumbPath).delete();
        if (caption == null || !active()) {
            entry.deleteAll();
            return;
        }
        // imagePath is the flattened render. A missing render after edits is never a caption-only copy.
        boolean changed = entry.isPainted || entry.isCropped || entry.isFiltered || entry.savedFilterState != null
                || entry.paintPath != null || entry.filterPath != null || entry.fullPaintPath != null
                || entry.croppedPaintPath != null || (entry.cropState != null && !entry.cropState.isEmpty())
                || (entry.mediaEntities != null && !entry.mediaEntities.isEmpty());
        File result = new File(entry.imagePath != null ? entry.imagePath : entry.path);
        if (entry.editedInfo != null || (changed && entry.imagePath == null)
                || !result.isFile() || !result.canRead() || result.length() == 0) {
            entry.deleteAll();
            BulletinFactory.of(owner).createErrorBulletin("无法保存编辑结果，原图未改动").show();
            return;
        }
        if (!canReplace) {
            deliver(result, false);
            entry.deleteAll();
            return;
        }
        AlertDialog dialog = new AlertDialog.Builder(activity, owner.getResourceProvider())
                .setTitle("使用图片副本")
                .setItems(new String[]{"用副本回复", "仅替换图片（不修改正文）"}, (d, which) -> deliver(result, which == 1))
                .setNegativeButton("取消", null).create();
        if (owner.showDialog(dialog, d -> entry.deleteAll()) == null) entry.deleteAll();
    }

    private void deliver(File result, boolean replace) {
        if (caption == null || !active()) return;
        // Detach only the chosen file from deleteAll before dismissing the dialog.
        if (entry.imagePath != null) entry.imagePath = null;
        else entry.path = null;
        String text = replace ? "" : caption;
        caption = null;
        AndroidUtilities.runOnUIThread(() -> {
            if (active()) callback.ready(result, text, replace);
            else result.delete();
        });
    }
}
