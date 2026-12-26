package io.github.baba983.nativedo.topic;

import android.content.Intent;
import android.view.View;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenu;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.ChatMessageCell;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.NumberTextView;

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
    private NumberTextView count;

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
    public void attach(PostListView list, View header) {
        this.list = list;
        this.header = header;
    }

    public boolean isActive() {
        return !picked.isEmpty();
    }

    /** Picks [message], or puts it back; the first one enters the action mode, the last one leaves it. */
    public void toggle(MessageObject message) {
        long id = idOf.applyAsLong(message);
        if (id == 0 || list == null) {
            return;
        }
        boolean first = picked.isEmpty();
        if (!picked.remove(id)) {
            picked.add(id);
        }
        if (picked.isEmpty()) {
            leave();
            return;
        }
        ActionBar bar = fragment.getActionBar();
        if (first) {
            if (!bar.actionModeIsExist(null)) {
                ActionBarMenu mode = bar.createActionMode();
                count = new NumberTextView(mode.getContext());
                count.setTextSize(18);
                count.setTypeface(AndroidUtilities.bold());
                count.setTextColor(fragment.getThemedColor(Theme.key_actionBarActionModeDefaultIcon));
                mode.addView(count, LayoutHelper.createLinear(0, LayoutHelper.MATCH_PARENT, 1.0f, 65, 0, 0, 0));
                mode.addItemWithWidth(MENU_ITEM_COPY, R.drawable.msg_copy, AndroidUtilities.dp(54), "复制");
                mode.addItemWithWidth(MENU_ITEM_SHARE, R.drawable.msg_share, AndroidUtilities.dp(54), "分享");
            }
            bar.showActionMode();
            header.animate().alpha(0f).setDuration(150).withEndAction(() -> {
                if (isActive()) {
                    header.setVisibility(View.INVISIBLE);
                }
            }).start();
            list.setPickListener(cell -> toggle(cell.getMessageObject()));
        }
        count.setNumber(picked.size(), !first);
        updateRows(first);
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
        clear();
        if (id == MENU_ITEM_COPY) {
            if (AndroidUtilities.addToClipboard(text)) {
                BulletinFactory.of(fragment).createCopyBulletin("已复制").show();
            }
        } else if (fragment.getParentActivity() != null && !text.isEmpty()) {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_TEXT, text);
            fragment.getParentActivity().startActivity(Intent.createChooser(send, "分享"));
        }
        return true;
    }

    /** A row was bound: its check box and its tick, without a slide. */
    public void bind(ChatMessageCell cell) {
        boolean on = picked.contains(idOf.applyAsLong(cell.getMessageObject()));
        cell.setCheckBoxVisible(isActive(), false);
        cell.setChecked(on, on, false);
    }

    private void leave() {
        fragment.getActionBar().hideActionMode();
        header.setVisibility(View.VISIBLE);
        header.animate().alpha(1f).setDuration(150).start();
        list.setPickListener(null);
        updateRows(true);
    }

    private void updateRows(boolean visibility) {
        for (int i = 0; i < list.getChildCount(); i++) {
            if (!(list.getChildAt(i) instanceof ChatMessageCell cell)) continue;
            boolean on = picked.contains(idOf.applyAsLong(cell.getMessageObject()));
            if (visibility) {
                cell.setCheckBoxVisible(isActive(), true);
            }
            cell.setChecked(on, on, true);
        }
    }
}
