package io.github.baba983.nativedo.topic;

import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;

import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.ui.ActionBar.ActionBarPopupWindow.ActionBarPopupWindowLayout;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Cells.DialogCell;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.RecyclerListView;

import java.util.function.BiFunction;
import java.util.function.Consumer;

import io.github.baba983.nativedo.chat.ChatChannelFragment;

/** DialogsActivity's long press and non-destructive edge swipe share one gesture owner. */
public final class MessageRowGestures extends ItemTouchHelper.SimpleCallback implements RecyclerListView.OnItemLongClickListenerExtended {
    public interface Press {
        boolean show(DialogCell cell, int position, boolean avatar, MessageRowGestures gestures);
    }

    private final RecyclerListView list;
    private final BaseFragment owner;
    private final Press press;
    private final ItemTouchHelper helper = new ItemTouchHelper(this);
    private BaseFragment passive;
    private View row;
    private RecyclerView.ViewHolder sliding;
    private Runnable commit;
    private float startX;

    public static RecyclerListView create(Context context, BaseFragment owner, boolean pullToRefresh,
            BiFunction<View, Integer, Runnable> swipe, Press press) {
        return new RecyclerListView(context) {
            final MessageRowGestures gestures = new MessageRowGestures(this, owner, press);

            @Override public boolean dispatchTouchEvent(MotionEvent event) {
                gestures.beforeDispatch(event, swipe);
                boolean handled = super.dispatchTouchEvent(event);
                // Leave vertical pulls to FeedRefreshLayout; all other starts belong to the pager.
                ViewParent pager = getParent();
                if (pullToRefresh && pager != null) pager = pager.getParent();
                if (gestures.row != null && pager != null) pager.requestDisallowInterceptTouchEvent(true);
                return handled;
            }
        };
    }

    private MessageRowGestures(RecyclerListView list, BaseFragment owner, Press press) {
        super(0, 0);
        this.list = list;
        this.owner = owner;
        this.press = press;
        list.setOnItemLongClickListener(this);
        helper.attachToRecyclerView(list);
    }

    @Override public boolean onItemClick(View view, int position, float x, float y) {
        if (!(view instanceof DialogCell cell) || sliding != null || view.getTranslationX() != 0
                || owner.getParentActivity() == null || owner.getParentLayout() == null || owner.isPaused()
                || owner.getParentLayout().isInPreviewMode() || list.getChildAdapterPosition(view) != position) return false;
        row = null;
        commit = null;
        boolean avatar = (x != 0 || y != 0) && !AndroidUtilities.isTablet() && cell.isPointInsideAvatar(x, y);
        return press.show(cell, position, avatar, this);
    }

    public boolean show(DialogCell cell, BaseFragment target, Consumer<ItemOptions> fill) {
        boolean preview = target instanceof TopicFragment || target instanceof ChatChannelFragment;
        if (preview && AndroidUtilities.displaySize.x > AndroidUtilities.displaySize.y) {
            if (!owner.presentFragmentAsPreview(target)) return false;
            passive = target;
            return true;
        }
        ItemOptions options = ItemOptions.makeOptions(owner, cell, false, false, preview)
                .setScrimViewBackground(list.getClipBackground(cell));
        fill.accept(options);
        options.setMinWidth(190);
        if (!preview) {
            options.show();
            return true;
        }
        options.setOnDismiss(target::finishPreviewFragment);
        ActionBarPopupWindowLayout menu = (ActionBarPopupWindowLayout) options.getLayout();
        if (target instanceof TopicFragment topic) topic.previewMenu = menu;
        else ((ChatChannelFragment) target).setPreviewMenu(menu);
        owner.getParentLayout().setHighlightActionButtons(true);
        if (owner.presentFragmentAsPreviewWithMenu(target, menu)) return true;
        owner.getParentLayout().setHighlightActionButtons(false);
        return false;
    }

    @Override public void onMove(float dx, float dy) {
        if (passive != null && passive.getParentLayout() != null) passive.movePreviewFragment(dy);
    }

    @Override public void onLongClickRelease() {
        if (passive != null && passive.isInPreviewMode()) passive.finishPreviewFragment();
        passive = null;
    }

    private void beforeDispatch(MotionEvent event, BiFunction<View, Integer, Runnable> swipe) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            row = null;
            commit = null;
            startX = event.getX();
            if (owner.isPaused() || startX < list.getWidth() - AndroidUtilities.dp(72)) return;
            View child = list.findChildViewUnder(startX, event.getY());
            if (!(child instanceof DialogCell) || child.getTranslationX() != 0) return;
            commit = swipe.apply(child, list.getChildAdapterPosition(child));
            if (commit != null) row = child;
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                || action == MotionEvent.ACTION_POINTER_DOWN) {
            View released = row;
            Runnable actionOnRelease = commit;
            row = null;
            commit = null;
            // The pinned helper also releases on CANCEL. Only a single-finger UP can commit.
            if (action == MotionEvent.ACTION_UP && released != null && sliding != null && sliding.itemView == released
                    && released.getParent() == list && !owner.isPaused() && owner.getParentActivity() != null
                    && startX - event.getX() >= list.getWidth() * .45f
                    && helper.checkHorizontalSwipe(sliding, ItemTouchHelper.LEFT) != 0) actionOnRelease.run();
        }
    }

    @Override public int getSwipeDirs(RecyclerView recycler, RecyclerView.ViewHolder holder) {
        // The helper asks again on release. Always recover rather than remove the cell.
        return sliding == null && holder.itemView == row ? ItemTouchHelper.LEFT : 0;
    }

    @Override public void onSelectedChanged(RecyclerView.ViewHolder holder, int state) {
        super.onSelectedChanged(holder, state);
        sliding = holder;
        if (holder != null) list.cancelClickRunnables(true);
    }

    @Override public boolean isLongPressDragEnabled() { return false; }
    @Override public float getSwipeThreshold(RecyclerView.ViewHolder holder) { return .45f; }
    @Override public float getSwipeEscapeVelocity(float velocity) { return Float.MAX_VALUE; }
    @Override public boolean onMove(RecyclerView list, RecyclerView.ViewHolder from, RecyclerView.ViewHolder to) { return false; }
    @Override public void onSwiped(RecyclerView.ViewHolder holder, int direction) { }
}
