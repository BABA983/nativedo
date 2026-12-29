package io.github.baba983.nativedo.topic;

import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.ChatActivityEnterView;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.MediaActionDrawable;
import org.telegram.ui.Components.RadialProgress2;
import org.telegram.ui.Components.SizeNotifierFrameLayout;
import org.telegram.ui.Components.blur3.drawable.color.BlurredBackgroundProvider;
import org.telegram.ui.Components.blur3.drawable.color.impl.BlurredBackgroundProviderImpl;
import org.telegram.ui.Components.chat.ChatInputViewsContainer;
import org.telegram.ui.Components.inset.WindowInsetsStateHolder;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import io.github.baba983.nativedo.app.GlassPanelHost;
import io.github.baba983.nativedo.app.NativeDoActivity;
import io.github.baba983.nativedo.hooks.NativeDoHooks;

/**
 * The composer's delegate for a field that writes to linux.do.
 *
 * <p>Upstream's interface spans its entire chat input: recording, stickers, editing and slow mode.
 * This base leaves unsupported callbacks inert; a Discourse screen supplies its own text/send
 * actions and binds its local recording host without invoking Telegram's account services.</p>
 *
 * <p>It is also the seam upstream's microphone gesture reaches (see
 * {@link NativeDoHooks.ComposerRecordHost}): upstream's single touch call site hands this delegate
 * in, and it forwards to the one recording host its screen bound. No process-wide table is involved,
 * and a screen that never bound a host (or a real Telegram composer, whose delegate is not this
 * class) forwards to nothing and keeps upstream's own gesture.</p>
 *
 * <p>Media the reader's keyboard or clipboard commits reaches the same kind of instance seam (see
 * {@link NativeDoHooks.ComposerMediaInputHost}): a screen with an upload path overrides
 * {@link #onComposerMediaInput}, and the base answers by releasing the read grant without
 * attaching anything, so no commit can fall into Telegram's send or photo-edit path.</p>
 */
public abstract class DiscourseComposerDelegate
        implements ChatActivityEnterView.ChatActivityEnterViewDelegate, NativeDoHooks.ComposerRecordHost,
        NativeDoHooks.ComposerMediaInputHost {

    /** The recording host bound to the owning screen, or null when none is bound. */
    private NativeDoHooks.ComposerRecordHost recordHost;

    public static BlurredBackgroundProvider prepareIsland(ChatInputViewsContainer input, GlassPanelHost glass,
            Theme.ResourcesProvider resources) {
        input.setClipChildren(false);
        input.getInputIslandBubbleContainer().setClipChildren(false);
        BlurredBackgroundProvider provider = BlurredBackgroundProviderImpl.bottomPanelChatActivity(resources);
        input.setInputIslandBubbleDrawable(glass.createPanel(input, provider));
        input.setUnderKeyboardBackgroundDrawable(glass.createPanel(input, provider));
        return provider;
    }

    public final void bindEditor(ChatActivityEnterView view, ChatInputViewsContainer input,
            WindowInsetsStateHolder insets, Runnable updateActions, Runnable positionList) {
        view.shouldDrawBackground = false;
        view.setMinimumHeight(AndroidUtilities.dp(51));
        view.setInAppInsetsController(insets);
        view.setViewParentForEmoji(input.getInAppKeyboardBubbleContainer());
        view.setAllowStickersAndGifs(false, false, false);
        view.setDelegate(this);
        view.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            updateActions.run();
            // The field's touch bounds can extend past the animated island.
            if (bottom - top != oldBottom - oldTop) positionList.run();
        });
        input.getInputIslandBubbleContainer().addView(view, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.LEFT | Gravity.BOTTOM, 7, 0, 7, 0));
    }

    /** ChatActivityEnterView.createDoneButton's slot, without a Telegram message to edit. */
    public static ChatActivityEnterView.SendButton installEditDone(ChatActivityEnterView view,
            Theme.ResourcesProvider resources, BooleanSupplier editing) {
        ChatActivityEnterView.SendButton done = new ChatActivityEnterView.SendButton(view.getContext(),
                org.telegram.messenger.R.drawable.input_done, resources, true) {
            @Override public boolean isOpen() { return true; }
            @Override public boolean isInactive() { return !isEnabled(); }
        };
        done.setVisibility(View.GONE);
        done.setContentDescription("提交修改");
        done.setOnClickListener(v -> {
            if (editing.getAsBoolean() && v.isEnabled()) view.sendMessage();
        });
        int side = ChatActivityEnterView.DEFAULT_HEIGHT;
        view.textFieldContainer.addView(done, LayoutHelper.createFrame(side, side, Gravity.BOTTOM | Gravity.RIGHT));
        return done;
    }

    /** ChatActivity.getChatWindowInsets: the attachment window owns its IME, including animation frames. */
    public static WindowInsetsStateHolder installPageInsets(BaseFragment page, SizeNotifierFrameLayout root,
            ChatInputViewsContainer input, Supplier<DiscourseAttachSheet> attachment, Runnable positionList) {
        int ime = WindowInsetsCompat.Type.ime();
        WindowInsetsStateHolder holder = new WindowInsetsStateHolder(() -> {
            input.checkInsets();
            positionList.run();
        }) {
            @Override
            protected WindowInsetsCompat filterInsets(WindowInsetsCompat insets) {
                DiscourseAttachSheet sheet = attachment.get();
                if (insets == null || sheet == null || !(sheet.isShowing() && !sheet.isDismissed()
                        || sheet.isGramSendDismissalInProgress())) return insets;
                return new WindowInsetsCompat.Builder(insets).setInsets(ime, Insets.NONE).setVisible(ime, false).build();
            }
        };
        input.setWindowInsetsProvider(holder);
        if (page.getParentActivity() instanceof NativeDoActivity) {
            holder.setupAnimatedInsetsProvider(
                    ((NativeDoActivity) page.getParentActivity()).getRootAnimatedInsetsListener(), root);
        }
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            int previous = holder.getInsets(ime).bottom;
            holder.setInsets(insets);
            // An edge-to-edge root need not lay out again, especially for a same-height emoji swap.
            if (previous != holder.getInsets(ime).bottom) root.notifyHeightChanged();
            return page.onInsetsInternal(view, insets);
        });
        return holder;
    }

    public static void releasePageInsets(BaseFragment page, SizeNotifierFrameLayout root, WindowInsetsStateHolder holder) {
        ViewCompat.setOnApplyWindowInsetsListener(root, null);
        if (page.getParentActivity() instanceof NativeDoActivity) {
            ((NativeDoActivity) page.getParentActivity()).getRootAnimatedInsetsListener()
                    .unsubscribeFromWindowInsetsAnimation(holder);
        }
        holder.reset();
    }

    /** The send slot stays in place even when the field is empty and the paperclip is fading. */
    static UploadProgress installUploadProgress(ChatActivityEnterView composer) {
        UploadProgress progress = new UploadProgress(composer.getContext());
        progress.setVisibility(View.GONE);
        int side = ChatActivityEnterView.DEFAULT_HEIGHT;
        composer.textFieldContainer.addView(progress, LayoutHelper.createFrame(side, side, Gravity.BOTTOM | Gravity.RIGHT));
        return progress;
    }

    static final class UploadProgress extends android.widget.TextView {
        private final RadialProgress2 ring = new RadialProgress2(this);
        private Runnable cancelBatch;

        UploadProgress(android.content.Context context) {
            super(context);
            ring.setColorKeys(Theme.key_chat_inLoader, Theme.key_chat_inLoaderSelected,
                    Theme.key_chat_inMediaIcon, Theme.key_chat_inMediaIconSelected);
            ring.setCircleRadius(AndroidUtilities.dp(21));
            // Leave the center of Telegram's progress ring free for both the file and its progress.
            ring.setIcon(MediaActionDrawable.ICON_EMPTY, false, false);
            setGravity(Gravity.CENTER);
            setIncludeFontPadding(false);
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 10);
            setTypeface(AndroidUtilities.bold());
            setOnClickListener(v -> cancel());
        }

        void cancel() {
            if (cancelBatch != null) cancelBatch.run();
        }

        void bind(Runnable cancel) {
            cancelBatch = cancel;
            setVisibility(cancel == null ? GONE : VISIBLE);
        }

        void report(int index, int count, float fraction) {
            ring.setProgress(fraction, false);
            String percent = (int) (100 * fraction) + "%";
            setTextColor(Theme.getColor(Theme.key_chat_inMediaIcon));
            setText(count > 1 ? index + "/" + count + "\n" + percent : percent);
            String status = fraction == 1f ? "100%，等待网站确认" : percent;
            setContentDescription("正在上传附件 " + index + "/" + count + "，" + status + "，点按取消本批上传");
            invalidate();
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            ring.onAttachedToWindow();
        }

        @Override protected void onDetachedFromWindow() {
            ring.onDetachedFromWindow();
            super.onDetachedFromWindow();
        }

        @Override protected void onDraw(android.graphics.Canvas canvas) {
            int x = getWidth() / 2, y = getHeight() / 2, radius = AndroidUtilities.dp(21);
            ring.setProgressRect(x - radius, y - radius, x + radius, y + radius);
            ring.draw(canvas);
            super.onDraw(canvas);
        }
    }

    /**
     * Binds the recording host for the composer this delegate belongs to; a null host unbinds it.
     * Only one host is ever bound, so a screen replacing its host swaps this reference rather than
     * growing a list.
     */
    public final void setRecordHost(NativeDoHooks.ComposerRecordHost host) {
        this.recordHost = host;
    }

    /** The recording host currently bound, or null. A host releases only its own binding. */
    public final NativeDoHooks.ComposerRecordHost getRecordHost() {
        return recordHost;
    }

    @Override
    public boolean onRecordTouch(MotionEvent event) {
        NativeDoHooks.ComposerRecordHost host = recordHost;
        return host != null && host.onRecordTouch(event);
    }

    @Override
    public boolean onComposerRecordStart(int account, int guid) {
        return recordHost != null && recordHost.onComposerRecordStart(account, guid);
    }

    @Override
    public void onComposerRecordStop(int send) {
        if (recordHost != null) recordHost.onComposerRecordStop(send);
    }

    @Override
    public void onComposerRecordTogglePause() {
        if (recordHost != null) recordHost.onComposerRecordTogglePause();
    }

    @Override
    public boolean isComposerRecordingPaused() {
        return recordHost != null && recordHost.isComposerRecordingPaused();
    }

    @Override
    public boolean onComposerRecordPermission(android.app.Activity activity) {
        if (recordHost != null) recordHost.onComposerRecordPermission(activity);
        return true;
    }

    @Override
    public int mapRecordInterfaceState(int state) {
        return recordHost == null ? state : recordHost.mapRecordInterfaceState(state);
    }

    @Override
    public void onComposerVoiceEditor(org.telegram.ui.Components.RecordedAudioPlayerView editor, Runnable clear) {
        if (recordHost != null) recordHost.onComposerVoiceEditor(editor, clear);
    }

    @Override
    public boolean onComposerVoiceSend() {
        return recordHost != null && recordHost.onComposerVoiceSend();
    }

    @Override
    public void onComposerVoiceTrim(long start, long end, Runnable done) {
        if (recordHost != null) recordHost.onComposerVoiceTrim(start, end, done);
    }

    /**
     * Media committed by the keyboard or pasted from the clipboard. A screen that attaches files
     * overrides this and hands the URI to its upload path; this base is the safe answer for every
     * other screen (and for a closed one): the read grant is released and nothing is attached.
     */
    @Override
    public void onComposerMediaInput(android.net.Uri uri, Runnable releasePermission) {
        if (releasePermission != null) {
            releasePermission.run();
        }
    }

    @Override
    public void needSendTyping() {
    }

    @Override
    public void onTextSelectionChanged(int start, int end) {
    }

    @Override
    public void onTextSpansChanged(CharSequence text) {
        // Formatting is an edit even when no characters changed. Reuse the owner's draft path
        // without sending a new typing/presence announcement for a selection menu action.
        onTextChanged(text, false, true);
    }

    @Override
    public void onAttachButtonHidden() {
    }

    @Override
    public void onAttachButtonShow() {
    }

    @Override
    public void onWindowSizeChanged(int size) {
    }

    @Override
    public void onStickersTab(boolean opened) {
    }

    @Override
    public void onMessageEditEnd(boolean loading) {
    }

    @Override
    public void didPressAttachButton() {
    }

    @Override
    public void needStartRecordVideo(int state, boolean notify, int scheduleDate, int scheduleRepeatPeriod, int ttl, long effectId, long stars) {
    }

    @Override
    public void toggleVideoRecordingPause() {
    }

    @Override
    public boolean isVideoRecordingPaused() {
        return false;
    }

    @Override
    public void needChangeVideoPreviewState(int state, float seekProgress) {
    }

    @Override
    public void onSwitchRecordMode(boolean video) {
    }

    @Override
    public void onPreAudioVideoRecord() {
    }

    @Override
    public void needStartRecordAudio(int state) {
    }

    @Override
    public void needShowMediaBanHint() {
    }

    @Override
    public void onStickersExpandedChange() {
    }

    @Override
    public void onUpdateSlowModeButton(android.view.View button, boolean show, CharSequence time) {
    }

    @Override
    public void onSendLongClick() {
    }

    @Override
    public void onAudioVideoInterfaceUpdated() {
    }
}
