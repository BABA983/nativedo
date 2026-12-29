// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.baba983.nativedo.profile;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.AnimatorSet;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;

import androidx.core.content.FileProvider;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.messenger.Utilities;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.QrShare.QrShareView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/** QrShareActivity starts QrShareServer unconditionally. Its view accepts a local link directly. */
public class ProfileQrFragment extends BaseFragment implements QrShareView.Delegate {
    private static final int SAVE_REQUEST = 7824;
    private QrShareView qr;
    private boolean opened;
    private boolean picking;
    private boolean exporting;
    private long readyAt;

    public static ProfileQrFragment forProfile(String username, String displayName, String avatarTemplate, String url) {
        Bundle args = new Bundle();
        args.putString("username", username);
        args.putString("url", url);
        return new ProfileQrFragment(args);
    }

    public ProfileQrFragment(Bundle args) {
        super(args);
    }

    public String getLink() {
        return getArguments().getString("url", "");
    }

    @Override public ActionBar createActionBar(Context context) { return null; }
    @Override public boolean isSupportEdgeToEdge() { return true; }
    @Override public boolean drawEdgeNavigationBar() { return false; }
    @Override public boolean isLightStatusBar() { return false; }
    @Override public int getNavigationBarColor() { return Color.BLACK; }

    @Override
    protected View createView(Context context) {
        setHasOwnBackground(true);
        String username = getArguments().getString("username", "");
        TextPaint caption = new TextPaint();
        caption.setTypeface(AndroidUtilities.getTypeface("fonts/rcondensedbold.ttf"));
        caption.setTextSize(AndroidUtilities.dp(19));
        FrameLayout frame = new FrameLayout(context) {
            @Override
            protected void onMeasure(int width, int height) {
                // Upstream locks portrait. Its card height is 0.797 of the view width. Keep
                // the entire scene between the controls in a short window instead of rotating it.
                int w = MeasureSpec.getSize(width), h = MeasureSpec.getSize(height);
                int gutter = Math.max(0, (w - Math.round(h * 0.72f)) / 2);
                setPadding(gutter, 0, gutter, 0);
                super.onMeasure(width, height);
            }

            @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
                super.onSizeChanged(w, h, oldw, oldh);
                // QrShareView.nameLayout wraps up to three lines even when they would cover
                // the finder. Reserve its 20dp margins and @ glyph at the smallest type size.
                int card = Math.round((w - getPaddingLeft() - getPaddingRight()) * 0.745f);
                int lines = card < AndroidUtilities.dp(240) ? 1 : 2;
                int available = (card - AndroidUtilities.dp(40)) * lines - AndroidUtilities.dp(44);
                if (qr != null) qr.setLinks(getLink(), TextUtils.ellipsize(username.toUpperCase(), caption,
                        Math.max(0, available), TextUtils.TruncateAt.MIDDLE).toString(), true);
            }

            @Override protected void dispatchDraw(Canvas canvas) {
                super.dispatchDraw(canvas);
                // renderShareImage draws the live code. RimTune.INTRO_MS runs from its first
                // draw, and can outlast QrShareActivity's 860 ms transition.
                if (readyAt == 0 && qr != null && qr.getAlpha() > 0) readyAt = SystemClock.uptimeMillis() + 920;
            }
        };
        qr = new QrShareView(context, currentAccount, getLink(), username, true, this);
        qr.setThemeEditable(false);
        qr.setScanHidden(true);
        qr.setContentDescription("个人主页二维码 " + getLink());
        frame.addView(qr, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.CENTER));
        qr.setRevealOpening(true);
        if (opened) {
            qr.setReveal(1f);
            frame.setBackgroundColor(Color.BLACK);
        } else if (AndroidUtilities.isTablet()) qr.setRevealStatic();
        else qr.setReveal(0f);
        fragmentView = frame;
        return frame;
    }

    @Override
    public void onTransitionAnimationEnd(boolean isOpen, boolean backward) {
        super.onTransitionAnimationEnd(isOpen, backward);
        if (isOpen && qr != null) {
            opened = true;
            qr.setReveal(1f);
            fragmentView.setBackgroundColor(Color.BLACK);
        }
    }

    @Override
    public AnimatorSet onCustomTransitionAnimation(boolean isOpen, Runnable callback) {
        QrShareView view = qr;
        if (view == null || AndroidUtilities.isTablet()) return null;
        view.setRevealOpening(isOpen);
        view.setReveal(isOpen ? 0f : 1f);
        ValueAnimator reveal = ValueAnimator.ofFloat(isOpen ? 0f : 1f, isOpen ? 1f : 0f);
        reveal.addUpdateListener(a -> view.setReveal((float) a.getAnimatedValue()));
        AnimatorSet set = new AnimatorSet();
        set.playTogether(reveal);
        set.setDuration(isOpen ? 860 : 200);
        set.setInterpolator(new LinearInterpolator()); // QrShareView applies the spring.
        set.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                view.setReveal(isOpen ? 1f : 0f);
                callback.run();
            }
        });
        AndroidUtilities.runOnUIThread(set::start);
        return set;
    }

    @Override public void onClose() { finishFragment(); }

    @Override
    public void onShare(String link) {
        if (getParentActivity() == null || exporting || picking) return;
        showDialog(new BottomSheet.Builder(getParentActivity(), false, getResourceProvider())
                .setItems(new String[]{"分享二维码图片", "分享个人主页链接"}, new int[]{R.drawable.msg_share, R.drawable.msg_link},
                        (dialog, which) -> {
                            if (which == 0) export(null);
                            else share(null);
                        }).create());
    }

    private void share(Uri image) {
        if (getParentActivity() == null || qr == null) return;
        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, getLink());
        if (image != null) {
            send.setType("image/png").putExtra(Intent.EXTRA_STREAM, image).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
        try {
            getParentActivity().startActivity(Intent.createChooser(send, null));
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            BulletinFactory.of(this).createErrorBulletin("无法打开分享菜单").show();
        }
    }

    @Override
    public void onSave() {
        if (getParentActivity() == null || picking || exporting) return;
        picking = true;
        try {
            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("image/png").putExtra(Intent.EXTRA_TITLE, "linux-do.png"), SAVE_REQUEST);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            picking = false;
            BulletinFactory.of(this).createErrorBulletin("无法打开系统文件选择器").show();
        }
    }

    @Override
    public void onActivityResultFragment(int requestCode, int resultCode, Intent data) {
        if (requestCode != SAVE_REQUEST || !picking) return;
        picking = false;
        if (resultCode != Activity.RESULT_OK || qr == null) return;
        Uri destination = data == null ? null : data.getData();
        if (destination == null || !"content".equals(destination.getScheme())) {
            BulletinFactory.of(this).createErrorBulletin("保存失败").show();
            return;
        }
        export(destination);
    }

    // Null destination means share. Keep the provider grant usable after leaving the page.
    private void export(Uri destination) {
        QrShareView view = qr;
        if (view == null || exporting) return;
        long remaining = readyAt - SystemClock.uptimeMillis();
        if (remaining > 0) {
            exporting = true;
            AndroidUtilities.runOnUIThread(() -> {
                exporting = false;
                if (qr == view && isLastFragment()) export(destination);
            }, remaining);
            return;
        }
        Bitmap image = view.getCurrentLink() == null ? null : view.renderShareImage();
        if (image == null) {
            if (destination == null) share(null);
            else BulletinFactory.of(this).createErrorBulletin("保存失败").show();
            return;
        }
        exporting = true;
        Context context = view.getContext().getApplicationContext();
        Utilities.globalQueue.postRunnable(() -> {
            File file = null;
            Uri result = null;
            try {
                if (destination == null) {
                    File cache = new File(context.getCacheDir(), "profile-qr");
                    cache.mkdirs();
                    File[] previous = cache.listFiles();
                    if (previous != null) {
                        long cutoff = System.currentTimeMillis() - 86400000L;
                        for (File old : previous) if (old.lastModified() < cutoff) old.delete();
                    }
                    file = File.createTempFile("profile-", ".png", cache);
                }
                try (OutputStream out = file != null ? new FileOutputStream(file) : context.getContentResolver().openOutputStream(destination)) {
                    if (out == null || !image.compress(Bitmap.CompressFormat.PNG, 100, out)) throw new IOException();
                }
                result = file == null ? destination : FileProvider.getUriForFile(context, context.getPackageName() + ".provider", file);
            } catch (IOException | RuntimeException failed) {
                if (file != null) file.delete();
            } finally {
                image.recycle();
            }
            Uri uri = result;
            File cached = file;
            AndroidUtilities.runOnUIThread(() -> {
                exporting = false;
                if (qr != view || isFinished || !isLastFragment()) {
                    if (cached != null) Utilities.globalQueue.postRunnable(cached::delete);
                    return;
                }
                if (destination == null) share(uri);
                else if (uri == null) BulletinFactory.of(this).createErrorBulletin("保存失败").show();
                else BulletinFactory.of(this).createSimpleBulletin(R.raw.contact_check, "已保存二维码").show();
            });
        });
    }

    private void release() {
        if (qr != null) qr.release();
        qr = null;
        readyAt = 0;
        picking = false;
    }

    @Override public void clearViews() { release(); super.clearViews(); }
    @Override public void onFragmentDestroy() { release(); super.onFragmentDestroy(); }

    // The read-only scene has no scanner, gift owner, paid code or theme editor.
    @Override public void onScan() {}
    @Override public void onBuyGifts() {}
    @Override public void onPremiumSubscribe() {}
    @Override public void onSceneLight(boolean light) {}
    @Override public void onEmojiPanel(boolean visible, float top, float alpha) {}
    @Override public void onEmojiPanelBounds(float l, float r, float b, float sl, float st, float sr, float sb, float radius) {}
    @Override public void onFeeMode(int mode) {}
    @Override public void onResetCode() {}
    @Override public void onThemeChanged() {}
}
