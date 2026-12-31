package io.github.baba983.nativedo.topic;

import android.content.Intent;
import android.graphics.PorterDuff;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenu;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ActionBar.ThemeBind;
import org.telegram.ui.Cells.ChatMessageCell;
import org.telegram.ui.Components.AnimatedTextView;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.blur3.drawable.color.BlurredBackgroundProvider;
import org.telegram.ui.Components.chat.layouts.ChatActivityActionsButtonsLayout;

import io.github.baba983.nativedo.app.GlassPanelHost;

import java.util.LinkedHashSet;
import java.util.function.ToLongFunction;

/**
 * Several messages picked at once, as ChatActivity's {@code addToSelectedMessages} does: the bar
 * turns into its action mode with the count, copy and share, and every row shows its check box. A
 * message is known by the site's id, so the bubbles of one post are picked together.
 */
public final class MessageSelection {

    public static final int MENU_ITEM_COPY = 101;
    public static final int MENU_ITEM_SHARE = 102;

    private final BaseFragment fragment;
    private final ToLongFunction<MessageObject> idOf;
    private final java.util.function.Function<LinkedHashSet<Long>, CharSequence> textOf;
    private final LinkedHashSet<Long> picked = new LinkedHashSet<>();
    private PostListView list;
    private View header;
    private AnimatedTextView count;
    private Runnable modeChanged;

    /**
     * [idOf] names the message a bubble draws, 0 for one that cannot be picked. [textOf] writes the
     * picked messages out in the order the screen shows them.
     */
    public MessageSelection(BaseFragment fragment, ToLongFunction<MessageObject> idOf,
            java.util.function.Function<LinkedHashSet<Long>, CharSequence> textOf) {
        this.fragment = fragment;
        this.idOf = idOf;
        this.textOf = textOf;
    }

    /** The views it works on: the list, and the header the action mode takes the place of. */
    public void attach(PostListView list, View header, java.util.function.IntFunction<MessageObject> row,
            java.util.function.Consumer<ChatMessageCell> quickReact, Runnable modeChanged) {
        this.list = list;
        this.header = header;
        this.modeChanged = modeChanged;
        // A cached row can return without a bind after the selection changed off screen.
        list.addOnChildAttachStateChangeListener(new RecyclerView.OnChildAttachStateChangeListener() {
            @Override public void onChildViewAttachedToWindow(View view) {
                if (view instanceof ChatMessageCell cell) bind(cell);
            }

            @Override public void onChildViewDetachedFromWindow(View view) {}
        });
        // RecyclerListView asks the cell first. Only an unclaimed press reaches these listeners.
        list.setOnItemClickListener(new RecyclerListView.OnItemClickListenerExtended() {
            private MessageObject tapped;

            @Override
            public boolean hasDoubleTap(View view, int position) {
                if (!(view instanceof ChatMessageCell cell) || !canPress(cell)) return false;
                if (list.getPressedChildView() == cell) tapped = cell.getMessageObject();
                return tapped == cell.getMessageObject() && !tapped.isSendError();
            }

            @Override
            public void onItemClick(View view, int position, float x, float y) {
                if (!(view instanceof ChatMessageCell cell)) return;
                if (isActive()) {
                    if (!list.selectingText()) toggle(cell.getMessageObject());
                    return;
                }
                if (!canPress(cell)) return;
                MessageObject message = cell.getMessageObject();
                if (message.isSendError()) {
                    // Failed sends have a row-wide retry menu, including the error icon outside the bubble.
                    cell.post(() -> {
                        if (canPress(cell) && cell.getMessageObject() == message && message.isSendError()) {
                            cell.getDelegate().didLongPress(cell, x, y);
                        }
                    });
                } else if (cell.isInsideBackground(x, y)) {
                    cell.getDelegate().didLongPress(cell, x, y);
                }
            }

            @Override
            public void onDoubleTap(View view, int position, float x, float y) {
                if (view instanceof ChatMessageCell cell && canPress(cell)
                        && list.getPressedChildView() == cell) quickReact.accept(cell);
            }
        });
        list.setOnItemLongClickListener((view, position, x, y) -> {
            if (!(view instanceof ChatMessageCell cell) || list.isMultiselect() || list.selectingText()
                    || (!isActive() && !canPress(cell))) return false;
            MessageObject message = cell.getMessageObject();
            if (message == null || row.apply(position) != message) return false;
            if (!isActive() && !cell.isInsideBackground(x, y)) {
                if (message.isSendError()) return false;
                // A pinned run's tail can draw its avatar over another cell's left gutter.
                for (int i = 0; i < list.getChildCount(); i++) {
                    if (!(list.getChildAt(i) instanceof ChatMessageCell owner)) continue;
                    var avatar = owner.getAvatarImage();
                    if (avatar != null && avatar.getVisible() && avatar.isInsideImage(
                            x + cell.getX() - owner.getSlidingOffsetX() - owner.getCheckBoxTranslation(),
                            y + cell.getY())) return false;
                }
            }
            if (message.isSendError()) {
                if (isActive()) return false;
                cell.getDelegate().didLongPress(cell, x, y);
                return true;
            }
            long anchor = idOf.applyAsLong(message);
            if (anchor == 0) return false;
            // Dragging back restores the selection at finger-down, including earlier ranges.
            var before = new LinkedHashSet<>(picked);
            boolean remove = before.contains(anchor);
            int top = cell.getTop() - list.getPaddingTop();
            toggle(message);
            if (!isActive()) return true;
            // Making room for checkboxes can wrap reactions on rows above the finger.
            if (before.isEmpty() && list.getLayoutManager() instanceof androidx.recyclerview.widget.LinearLayoutManager manager) {
                manager.scrollToPositionWithOffset(position, top);
            }
            list.startMultiselect(position, false, new RecyclerListView.onMultiSelectionChanged() {
                @Override public boolean canSelect(int index) {
                    // A post can span several consecutive bubbles. Only its edge nearest the
                    // anchor changes the selection, including when the reader drags back.
                    MessageObject target = row.apply(index);
                    if (target == null || !isActive() || row.apply(position) != message) return false;
                    long id = idOf.applyAsLong(target);
                    MessageObject nearer = row.apply(index < position ? index + 1 : index - 1);
                    return id != 0 && id != anchor && before.contains(id) == remove
                            && (nearer == null || idOf.applyAsLong(nearer) != id);
                }

                @Override public void onSelectionChanged(int index, boolean selected, float x, float y) {
                    MessageObject target = row.apply(index);
                    if (picked.contains(idOf.applyAsLong(target)) != (selected != remove)) toggle(target);
                }

                @Override public int checkPosition(int index, boolean fromTop) { return index; }
                @Override public boolean limitReached() { return false; }
                @Override public void getPaddings(int[] paddings) {
                    paddings[0] = list.getPaddingTop();
                    paddings[1] = list.getPaddingBottom();
                }
                @Override public void scrollBy(int dy) { list.scrollBy(0, dy); }
            });
            return true;
        });
    }

    private boolean canPress(ChatMessageCell cell) {
        return !fragment.isFinished && !fragment.isInPreviewMode() && !isActive() && !list.selectingText()
                && cell.getParent() == list && cell.getMessageObject() != null;
    }

    public boolean isActive() {
        return !picked.isEmpty();
    }

    public ChatActivityActionsButtonsLayout installActions(FrameLayout root, BlurredBackgroundProvider provider,
            GlassPanelHost glass, View.OnClickListener reply) {
        ChatActivityActionsButtonsLayout actions = new ChatActivityActionsButtonsLayout(
                root.getContext(), fragment.getResourceProvider(), provider, glass.getFactory());
        actions.setPadding(0, AndroidUtilities.dp(56), 0, 0);
        actions.setClipToPadding(false);
        actions.setVisibility(View.GONE);
        actions.setTotalVisibilityFactor(1f);
        // Telegram exposes the button, but not its label. This opens Android's share sheet.
        FrameLayout share = (FrameLayout) actions.getForwardButton();
        for (int i = 0; i < share.getChildCount(); i++) {
            if (share.getChildAt(i) instanceof TextView label) {
                label.setText("分享");
                var icon = label.getResources().getDrawable(R.drawable.msg_share).mutate();
                ThemeBind.drawableColorFilter(actions, icon, Theme.key_glass_defaultIcon,
                        fragment.getResourceProvider(), PorterDuff.Mode.MULTIPLY);
                label.setCompoundDrawablesWithIntrinsicBounds(icon, null, null, null);
            }
        }
        actions.setForwardButtonOnClickListener(v -> onItemClick(MENU_ITEM_SHARE));
        actions.setReplyButtonOnClickListener(reply);
        root.addView(actions, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 106, Gravity.BOTTOM));
        return actions;
    }

    public long singleId() {
        return picked.size() == 1 ? picked.iterator().next() : 0;
    }

    /** Picks [message], or puts it back; the first one enters the action mode, the last one leaves it. */
    public void toggle(MessageObject message) {
        long id = idOf.applyAsLong(message);
        if (id == 0 || list == null) {
            return;
        }
        if (picked.contains(id)) {
            remove(id);
            return;
        }
        boolean first = picked.isEmpty();
        picked.add(id);
        ActionBar bar = fragment.getActionBar();
        if (first) {
            if (!bar.actionModeIsExist(null)) {
                ActionBarMenu mode = bar.createActionMode();
                count = new AnimatedTextView(mode.getContext(), true, true, true);
                count.setTextSize(AndroidUtilities.dp(18));
                count.setTypeface(AndroidUtilities.bold());
                ThemeBind.textColor(count, Theme.key_actionBarActionModeDefaultIcon, fragment.getResourceProvider());
                count.setOnTouchListener((v, event) -> true);
                count.setEllipsizeByGradient(true);
                count.setRightPadding(AndroidUtilities.dp(8));
                count.getDrawable().setOverrideFullWidth(AndroidUtilities.dp(300));
                mode.addView(count, LayoutHelper.createLinear(0, LayoutHelper.MATCH_PARENT, 1.0f, 85, 0, 5, 0));
                mode.addItemWithWidth(MENU_ITEM_COPY, R.drawable.msg_copy, AndroidUtilities.dp(54), "复制");
                mode.addItemWithWidth(MENU_ITEM_SHARE, R.drawable.msg_share, AndroidUtilities.dp(54), "分享");
            }
            bar.showActionMode();
            header.animate().alpha(0f).setDuration(150).withEndAction(() -> {
                if (isActive()) {
                    header.setVisibility(View.INVISIBLE);
                }
            }).start();
            list.setPicking(true);
        }
        updateSelection(first);
    }

    /** A site deletion, unlike a toggle, must never select an unrelated message. */
    public void remove(long id) {
        if (!picked.remove(id)) return;
        if (picked.isEmpty()) leave();
        else updateSelection(false);
    }

    private void updateSelection(boolean first) {
        modeChanged.run();
        count.setText("已选 " + picked.size() + " 条", !first);
        updateRows();
    }

    public void clear() {
        if (!picked.isEmpty()) {
            picked.clear();
            leave();
        }
    }

    /** The action mode's own buttons; false for any other id. */
    public boolean onItemClick(int id) {
        if (id != MENU_ITEM_COPY && id != MENU_ITEM_SHARE) {
            return false;
        }
        String text = textOf.apply(picked).toString();
        if (id == MENU_ITEM_COPY) {
            clear();
            if (AndroidUtilities.addToClipboard(text)) {
                BulletinFactory.of(fragment).createCopyBulletin("已复制").show();
            }
        } else if (fragment.getParentActivity() != null && !text.isEmpty()) {
            // Opening the chooser doesn't mean anything was shared. Keep the selection until Back.
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_TEXT, text);
            fragment.getParentActivity().startActivity(Intent.createChooser(send, "分享"));
        }
        return true;
    }

    /** A row was bound: its check box and its tick, without a slide. */
    public void bind(ChatMessageCell cell) {
        bind(cell, false);
    }

    private void bind(ChatMessageCell cell, boolean animated) {
        long id = isActive() ? idOf.applyAsLong(cell.getMessageObject()) : 0;
        boolean on = picked.contains(id);
        cell.setCheckBoxVisible(id != 0, animated);
        cell.setDrawSelectionBackground(on);
        cell.setCheckPressed(!isActive(), on);
        cell.setChecked(on, on, animated);
    }

    private void leave() {
        fragment.getActionBar().hideActionMode();
        header.setVisibility(View.VISIBLE);
        header.animate().alpha(1f).setDuration(150).start();
        list.setPicking(false);
        modeChanged.run();
        updateRows();
    }

    private void updateRows() {
        for (int i = 0; i < list.getChildCount(); i++) {
            if (list.getChildAt(i) instanceof ChatMessageCell cell) bind(cell, true);
        }
        list.invalidate();
    }
}
