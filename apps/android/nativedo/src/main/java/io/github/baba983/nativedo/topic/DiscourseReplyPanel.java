// SPDX-License-Identifier: GPL-2.0-or-later
// Port of the reply panel ChatActivity hosts on its composer
// (org/telegram/ui/ChatActivity.java + org/telegram/ui/Components/ChatReplyContainer.java).

package io.github.baba983.nativedo.topic;

import android.content.Context;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagePreviewParams;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBarMenuSubItem;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.ChatActivityEnterTopView;
import org.telegram.ui.Components.ChatActivityEnterView;
import org.telegram.ui.Components.ChatReplyContainer;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.MessagePreviewView;
import org.telegram.ui.Components.blur3.BlurredBackgroundDrawableViewFactory;

import java.util.function.BiConsumer;
import java.util.function.Supplier;

import io.github.baba983.nativedo.hooks.NativeDoHooks;

/**
 * The native reply panel ChatActivity puts over its composer, hosted on this screen's composer.
 *
 * <p>Upstream answers a message by showing a reply strip above the field - the target's author and
 * text, with a close button - not by writing anything into the field. This is that strip: it is
 * upstream's own {@link ChatActivityEnterTopView} carrying upstream's own {@link ChatReplyContainer},
 * added to the composer through upstream's own {@code addTopView}. The only thing this class supplies
 * is what the strip says and where a tap on it goes.</p>
 */
public final class DiscourseReplyPanel {

    /** The close button of a strip that is answering: upstream's own wording for it. */
    private static final CharSequence CANCEL_REPLY = "取消回复";
    /** The close button of a strip that is editing: a different action, so a different label. */
    private static final CharSequence CANCEL_EDIT = "取消编辑";

    private final ChatActivityEnterView composer;
    private final ChatActivityEnterTopView topView;
    private final ChatReplyContainer reply;
    private final ImageView close;
    private final BaseFragment owner;
    private final Runnable cancelAction;
    private final BlurredBackgroundDrawableViewFactory glass;
    private MessagePreviewView preview;
    private ItemOptions options;
    private Boolean showingEdit;

    public DiscourseReplyPanel(BaseFragment owner, ChatActivityEnterView composer, Theme.ResourcesProvider resourcesProvider,
            BlurredBackgroundDrawableViewFactory glass, Runnable cancelAction) {
        this.owner = owner;
        this.glass = glass;
        this.composer = composer;
        this.cancelAction = cancelAction;
        Context context = composer.getContext();

        topView = new ChatActivityEnterTopView(context);
        reply = new ChatReplyContainer(context, resourcesProvider);
        topView.addReplyView(reply, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT,
                Gravity.NO_GRAVITY, 0, 0, 52, 0));

        for (ChatReplyContainer.Layout layout : reply.layouts) layout.objHint.setVisibility(View.GONE);

        close = new ImageView(context);
        close.setColorFilter(new PorterDuffColorFilter(
                Theme.getColor(Theme.key_glass_defaultIcon, resourcesProvider), PorterDuff.Mode.MULTIPLY));
        close.setImageResource(org.telegram.messenger.R.drawable.input_clear);
        close.setScaleType(ImageView.ScaleType.CENTER);
        close.setBackgroundDrawable(Theme.createSelectorDrawable(
                Theme.getColor(Theme.key_listSelector, resourcesProvider), 1, AndroidUtilities.dp(19)));
        close.setContentDescription(CANCEL_REPLY);
        close.setOnClickListener(v -> cancel());
        topView.addView(close, LayoutHelper.createFrame(
                52, 46, Gravity.RIGHT | Gravity.TOP, 0, 0.5f, 0, 0));

        composer.addTopView(topView, 48);
    }

    /** Resolve the selectable bubble on tap: a restored draft can outlive the loaded window. */
    public void show(CharSequence name, CharSequence text, Runnable onJump, Supplier<MessageObject> resolve,
            BiConsumer<MessageObject, String> insert) {
        show(name, text, () -> {
            MessageObject source = resolve.get();
            if (source != null) {
                openPreview(source, resolve, insert, onJump);
                return;
            }
            ItemOptions menu = ItemOptions.makeOptions(owner, reply);
            options = menu;
            menu.setOnDismiss(() -> {
                if (options == menu) options = null;
            }).add(R.drawable.msg_viewintopic, "跳到原消息", onJump)
                    .add(R.drawable.msg_cancel, CANCEL_REPLY, this::cancel)
                    .show();
        }, false);
    }

    private void openPreview(MessageObject source, Supplier<MessageObject> resolve,
            BiConsumer<MessageObject, String> insert, Runnable onJump) {
        if (preview != null || !(owner.getFragmentView() instanceof ViewGroup host)) return;
        String original = source.richLayout.joinedText.toString();
        class Reply extends MessagePreviewParams implements NativeDoHooks.ReplyActions, MessagePreviewView.ResourcesDelegate {
            Reply() { super(false, true, false); }
            @Override public int getColor(int key) { return Theme.getColor(key, owner.getResourceProvider()); }
            @Override public Drawable getWallpaperDrawable() { return Theme.getCachedWallpaper(); }
            @Override public boolean isWallpaperMotion() { return Theme.isWallpaperMotion(); }
            @Override public void bindJump(ActionBarMenuSubItem item) {
                item.setTextAndIcon("跳到原消息", R.drawable.msg_viewintopic);
                item.setOnClickListener(v -> {
                    if (dismissPreview(true)) onJump.run();
                });
            }
        }
        Reply params = new Reply();
        params.updateReply(source, null, source.getDialogId(), null);
        // Discourse bodies live in richLayout, not messageText or caption.
        params.replyMessage.hasText = true;
        MessageObject copy = params.replyMessage.previewMessages.get(0);
        preview = new MessagePreviewView(host.getContext(), null, glass, params, null, null,
                source.currentAccount, params, MessagePreviewView.TAB_REPLY, false) {
            @Override protected void onQuoteSelectedPart() {
                // dismiss() also calls this for rich selections, after clearing isShowing().
                if (!isShowing() || preview != this || owner.isFinished || resolve.get() != source
                        || !original.contentEquals(source.richLayout.joinedText) || copy.richLayout == null
                        || !original.contentEquals(copy.richLayout.joinedText)) return;
                int start = params.quoteStart, end = params.quoteEnd;
                if (start < 0 || end <= start || end > original.length()) return;
                String selected = original.substring(start, end);
                if (!selected.trim().isEmpty()) insert.accept(source, selected);
            }

            @Override protected void removeReply() {
                if (dismissPreview(true)) cancel();
            }

            @Override protected void onDismiss(boolean keyboard) {
                if (preview == this) preview = null;
            }

            @Override protected void onFullDismiss(boolean keyboard) { params.attach(null); }
        };
        params.attach(preview);
        preview.setBackgroundColor(0x66000000);
        host.addView(preview, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
    }

    public boolean dismissPreview(boolean invoked) {
        if (preview == null || !preview.isShowing()) return false;
        if (invoked) preview.dismiss(false);
        return true;
    }

    /**
     * Shows the strip for the post the reader is editing. Cancelling an edit is a different action
     * from cancelling a reply, so the close button is labelled as one - the way upstream's reply
     * close reads its own wording per mode ({@code AccDescrCancelEdit} while editing,
     * {@code AccDescrCancelReply} while replying; ChatActivity 14799/15051).
     */
    public void showEdit(CharSequence label) {
        showEdit(label, "", null);
    }

    public void showEdit(CharSequence label, CharSequence excerpt, Runnable onJump) {
        show(label, excerpt, onJump, true);
    }

    private void show(CharSequence name, CharSequence text, Runnable onTap, boolean editing) {
        dismissPreview(true);
        if (options != null) options.dismiss();
        options = null;
        if (showingEdit != null && showingEdit != editing) {
            reply.switchLayouts();
        }
        showingEdit = editing;
        reply.setOnClickListener(onTap == null ? null : v -> onTap.run());
        close.setContentDescription(editing ? CANCEL_EDIT : CANCEL_REPLY);
        reply.setClickable(onTap != null);
        reply.current().icon.setImageResource(editing
                ? org.telegram.messenger.R.drawable.group_edit : org.telegram.messenger.R.drawable.ic_ab_reply);
        reply.current().name.setText(name);
        reply.current().obj.setText(text);
        composer.showTopView(true, false);
    }

    /** Puts the strip away without telling the screen; the caller owns the reply target's store. */
    public void hide() {
        dismissPreview(true);
        showingEdit = null;
        if (options != null) options.dismiss();
        options = null;
        reply.setOnClickListener(null);
        composer.hideTopView(true);
    }

    public void setCancelEnabled(boolean enabled) {
        close.setEnabled(enabled);
    }

    /** The close button was pressed: the screen forgets the target and the strip goes away. */
    private void cancel() {
        if (!close.isEnabled()) return;
        Runnable action = cancelAction;
        if (action != null) {
            action.run();
        }
    }

    boolean isShowing() {
        return composer.isTopViewVisible();
    }
}
