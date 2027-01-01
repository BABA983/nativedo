// SPDX-License-Identifier: GPL-2.0-or-later
// Port of the reply panel ChatActivity hosts on its composer
// (org/telegram/ui/ChatActivity.java + org/telegram/ui/Components/ChatReplyContainer.java).

package io.github.baba983.nativedo.topic;

import android.content.Context;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.drawable.Drawable;
import android.text.Editable;
import android.text.NoCopySpan;
import android.text.Spanned;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagePreviewParams;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBarMenuSubItem;
import org.telegram.ui.ActionBar.ActionBarPopupWindow.ActionBarPopupWindowLayout;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.ChatMessageCell;
import org.telegram.ui.Cells.TextSelectionHelper.ChatListTextSelectionHelper;
import org.telegram.ui.ChatActivity.ReplyQuote;
import org.telegram.ui.Components.BlurBehindDrawable;
import org.telegram.ui.Components.BluredView;
import org.telegram.ui.Components.ChatActivityEnterTopView;
import org.telegram.ui.Components.ChatActivityEnterView;
import org.telegram.ui.Components.ChatReplyContainer;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.MessagePreviewView;
import org.telegram.ui.Components.blur3.BlurredBackgroundDrawableViewFactory;

import java.util.function.BiFunction;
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
    private Block active;

    // The marker follows edits outside this range. Never rediscover ownership by searching draft text.
    private static final class Block implements NoCopySpan {
        final MessageObject source;
        final int start, end;
        final String original, prefix, value;

        Block(MessageObject source, int start, int end, String prefix, String body) {
            this.source = source;
            this.start = start;
            this.end = end;
            original = source.richLayout == null ? null : source.richLayout.joinedText.toString();
            this.prefix = prefix;
            value = prefix + body + "\n\n";
        }

        boolean intact(Editable draft) {
            int at = draft.getSpanStart(this);
            return at >= 0 && draft.getSpanEnd(this) == at + value.length()
                    && value.contentEquals(draft.subSequence(at, at + value.length()));
        }
    }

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

    public void insertQuote(MessageObject source, int start, int end, String body) {
        var field = composer.getEditField();
        int a = field.getSelectionStart(), b = field.getSelectionEnd();
        int cursor = Math.max(0, Math.min(a, b));
        if (active != null && active.intact(field.getText()) && cursor > field.getText().getSpanStart(active)) {
            cursor = Math.max(cursor, field.getText().getSpanEnd(active));
        }
        Block block = new Block(source, start, end, cursor == 0 ? "" : "\n\n", body);
        writeBlock(cursor, 0, block);
        if (a >= 0 && b >= 0 && a != b && Math.max(a, b) + block.value.length() <= field.length()) {
            field.setSelection(a >= cursor ? a + block.value.length() : a, b >= cursor ? b + block.value.length() : b);
        }
    }

    private void writeBlock(int at, int length, Block block) {
        Editable draft = composer.getEditField().getText();
        if (active != null) draft.removeSpan(active);
        active = null;
        composer.replaceWithText(at, length, block == null ? "" : block.value, true);
        draft = composer.getEditField().getText();
        if (block != null && block.original != null && block.start >= 0 && block.end > block.start
                && block.end <= block.original.length() && at + block.value.length() <= draft.length()
                && block.value.contentEquals(draft.subSequence(at, at + block.value.length()))) {
            draft.setSpan(block, at, at + block.value.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            active = block;
        }
    }

    // BluredView snapshots its parent twice. Exclude both overlays from those draws.
    public static boolean drawInBackground(View host, View child) {
        return host.getTag(BlurBehindDrawable.TAG_DRAWING_AS_BACKGROUND) == null
                || !(child instanceof BluredView || child instanceof MessagePreviewView);
    }

    /** Resolve the selectable bubble on tap: a restored draft can outlive the loaded window. */
    public void show(CharSequence name, CharSequence text, Runnable onJump, Supplier<MessageObject> resolve,
            BiFunction<MessageObject, String, String> format) {
        show(name, text, () -> {
            MessageObject source = resolve.get();
            if (source != null) {
                openPreview(source, resolve, format, onJump);
                return;
            }
            showOptions("跳到原消息", onJump, CANCEL_REPLY);
        }, false);
    }

    private void showOptions(CharSequence jump, Runnable onJump, CharSequence remove) {
        ItemOptions menu = ItemOptions.makeOptions(owner, reply);
        options = menu;
        menu.setOnDismiss(() -> {
            if (options == menu) options = null;
        }).add(R.drawable.msg_viewintopic, jump, onJump)
                .add(R.drawable.msg_cancel, remove, this::cancel)
                .show();
    }

    private void openPreview(MessageObject source, Supplier<MessageObject> resolve,
            BiFunction<MessageObject, String, String> format, Runnable onJump) {
        if (preview != null || !(owner.getFragmentView() instanceof ViewGroup host)) return;
        String original = source.richLayout.joinedText.toString();
        Block editing = active != null && active.source == source && active.original.equals(original)
                && active.intact(composer.getEditField().getText()) ? active : null;
        class Reply extends MessagePreviewParams implements NativeDoHooks.ReplyActions, MessagePreviewView.ResourcesDelegate {
            boolean closed;
            Reply() { super(false, true, false); }
            @Override public int getColor(int key) { return Theme.getColor(key, owner.getResourceProvider()); }
            @Override public Drawable getWallpaperDrawable() { return Theme.getCachedWallpaper(); }
            @Override public boolean isWallpaperMotion() { return Theme.isWallpaperMotion(); }
            @Override public void copy(int start, int end) {
                if (!valid() || start < 0 || end <= start || end > original.length()) return;
                SiteTextSelection.copySelection(owner, original.substring(start, end), source.richLayout, start, end);
            }
            public boolean initialQuote(View view) {
                if (!(view instanceof ChatMessageCell cell)) return false;
                var range = SiteTextSelection.visibleRange(cell, true);
                if (range == null) return false;
                quoteStart = range.getLower();
                quoteEnd = range.getUpper();
                return true;
            }
            @Override public void bindMenu(ActionBarMenuSubItem item, ActionBarPopupWindowLayout menu,
                    ActionBarMenuSubItem clear, ChatListTextSelectionHelper selection) {
                item.setTextAndIcon("跳到原消息", R.drawable.msg_viewintopic);
                item.setOnClickListener(v -> {
                    if (!closed && dismissPreview(true)) onJump.run();
                });
                if (editing == null || clear == null) return;
                clear.setTextAndIcon("清除本段", R.drawable.menu_quote_delete);
                ((View) clear.getParent()).setOnClickListener(v -> {
                    if (closed) return;
                    if (valid()) writeBlock(composer.getEditField().getText().getSpanStart(editing), editing.value.length(), null);
                    dismissPreview(true);
                });
                for (boolean add : new boolean[]{false, true}) {
                    var action = new ActionBarMenuSubItem(host.getContext(), true, false, false, this);
                    action.setTextAndIcon(add ? "另加一段" : "更新本段", add ? R.drawable.menu_quote_specific : R.drawable.group_edit);
                    action.setOnClickListener(v -> {
                        if (closed) return;
                        confirm(selection.selectionStart, selection.selectionEnd, add);
                        dismissPreview(true);
                    });
                    menu.addView(action, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 48));
                }
            }

            boolean valid() {
                if (closed || preview == null || !preview.isShowing() || owner.isFinished || resolve.get() != source
                        || source.richLayout == null || !original.contentEquals(source.richLayout.joinedText)) return false;
                MessageObject copy = replyMessage.previewMessages.get(0);
                return copy.richLayout != null && original.contentEquals(copy.richLayout.joinedText)
                        && (editing == null || editing == active && editing.intact(composer.getEditField().getText()));
            }

            void confirm(int start, int end, boolean add) {
                if (!valid() || start < 0 || end <= start || end > original.length()) return;
                String selected = original.substring(start, end);
                if (selected.trim().isEmpty()) return;
                String body = format.apply(source, selected);
                if (editing == null || add) {
                    insertQuote(source, start, end, body);
                } else if (start != editing.start || end != editing.end) {
                    writeBlock(composer.getEditField().getText().getSpanStart(editing), editing.value.length(),
                            new Block(source, start, end, editing.prefix, body));
                }
            }
        }
        Reply params = new Reply();
        params.updateReply(source, null, source.getDialogId(), editing == null ? null : ReplyQuote.from(source, editing.start, editing.end));
        // Discourse bodies live in richLayout, not messageText or caption.
        params.replyMessage.hasText = true;
        BluredView blur = new BluredView(host.getContext(), host, owner.getResourceProvider());
        preview = new MessagePreviewView(host.getContext(), null, glass, params, null, null,
                source.currentAccount, params, MessagePreviewView.TAB_REPLY, false) {
            @Override protected void onQuoteSelectedPart() {
                // dismiss() also calls this for rich selections, after clearing isShowing().
                if (preview == this && isShowing()) params.confirm(params.quoteStart, params.quoteEnd, false);
            }

            @Override protected void removeReply() {
                if (preview == this && dismissPreview(true)) cancel();
            }

            @Override protected void onDismiss(boolean keyboard) {
                params.closed = true;
                if (preview == this) preview = null;
                blur.animate().alpha(0).start();
            }

            @Override protected void onFullDismiss(boolean keyboard) {
                params.attach(null);
                host.removeView(blur);
                blur.drawable.clear();
            }
        };
        params.attach(preview);
        host.addView(blur, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        blur.setAlpha(0);
        blur.animate().alpha(1).start();
        host.addView(preview, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
    }

    public boolean dismissPreview(boolean invoked) {
        if (preview == null || !preview.isShowing()) return false;
        if (invoked) preview.dismiss(false);
        return true;
    }

    // ChatActivity's compact edit layout keeps the tappable target beside two icon actions.
    // A forum post has one Markdown body, not a Telegram media object to replace.
    void showPostEdit(CharSequence label, Runnable attach, Runnable jump, Runnable rich, Runnable preview) {
        if (topView.getEditView() == null) {
            var actions = new ChatActivityEnterTopView.EditView(composer.getContext());
            actions.setMotionEventSplittingEnabled(false);
            topView.addEditView(actions, LayoutHelper.createFrame(96, LayoutHelper.MATCH_PARENT,
                    Gravity.RIGHT, 0, 0, 48, 0));
            addAction(actions, R.drawable.msg_edit, "富文本", rich);
            addAction(actions, R.drawable.msg_views, "Markdown 预览", preview);
        }
        show(label, "添加图片或附件", attach, true);
        topView.setEditSuggestionMode(true);
        reply.setLayoutParams(LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT,
                Gravity.NO_GRAVITY, 0, 0, 52 + 96, 0));
        reply.current().icon.setImageResource(R.drawable.nav_edit_attach);
        if (jump != null) reply.setOnLongClickListener(v -> {
            jump.run();
            return true;
        });
    }

    private void addAction(ChatActivityEnterTopView.EditView actions, int icon, String label, Runnable action) {
        var button = new ChatActivityEnterTopView.EditViewButton(composer.getContext()) {
            @Override public void updateColors() {
                int color = Theme.getColor(Theme.key_chat_replyPanelName, owner.getResourceProvider());
                getImageView().setColorFilter(color, PorterDuff.Mode.MULTIPLY);
                setBackground(Theme.createInsetRoundRectDrawable(color & 0x19ffffff, AndroidUtilities.dp(19),
                        AndroidUtilities.dp(4), AndroidUtilities.dp(3), 0, AndroidUtilities.dp(3)));
            }
        };
        button.setGravity(Gravity.CENTER);
        ImageView image = new ImageView(composer.getContext());
        image.setImageResource(icon);
        button.addImageView(image, LayoutHelper.createLinear(24, 24));
        button.updateColors();
        button.setContentDescription(label);
        button.setOnClickListener(v -> action.run());
        actions.addButton(button, LayoutHelper.createLinear(48, LayoutHelper.MATCH_PARENT));
    }

    void updateColors() {
        if (topView.getEditView() != null) topView.getEditView().updateColors();
    }

    void updatePostEdit(boolean busy, boolean hasText) {
        if (!topView.isEditMode()) return;
        reply.setEnabled(!busy);
        close.setEnabled(!busy);
        var buttons = topView.getEditView().getButtons();
        buttons[0].setEnabled(!busy);
        buttons[1].setEnabled(!busy && hasText);
        buttons[1].setAlpha(hasText ? 1f : 0.4f);
    }

    private void clearPostActions() {
        if (!topView.isEditMode()) return;
        topView.setEditSuggestionMode(false);
        reply.setLayoutParams(LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT,
                Gravity.NO_GRAVITY, 0, 0, 52, 0));
        reply.setOnLongClickListener(null);
        reply.setLongClickable(false);
        reply.setEnabled(true);
        close.setEnabled(true);
    }

    public void showEdit(CharSequence label, CharSequence excerpt, Runnable onJump) {
        show(label, excerpt, onJump, true);
    }

    void showSource(CharSequence label, CharSequence excerpt, Runnable onJump) {
        show(label, excerpt, () -> showOptions("查看原楼层", onJump, "移除引用"), false);
        close.setContentDescription("移除引用");
    }

    private void show(CharSequence name, CharSequence text, Runnable onTap, boolean editing) {
        clearPostActions();
        dismissPreview(true);
        if (options != null) options.dismiss();
        options = null;
        if (showingEdit != null && showingEdit != editing) {
            reply.switchLayouts();
        }
        showingEdit = editing;
        reply.setOnClickListener(v -> onTap.run());
        close.setContentDescription(editing ? CANCEL_EDIT : CANCEL_REPLY);
        reply.current().icon.setImageResource(editing
                ? org.telegram.messenger.R.drawable.group_edit : org.telegram.messenger.R.drawable.ic_ab_reply);
        reply.current().name.setText(name);
        reply.current().obj.setText(text);
        composer.showTopView(true, false);
    }

    /** Puts the strip away without telling the screen; the caller owns the reply target's store. */
    public void hide() {
        clearPostActions();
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
