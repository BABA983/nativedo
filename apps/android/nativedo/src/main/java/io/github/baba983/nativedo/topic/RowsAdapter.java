package io.github.baba983.nativedo.topic;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.ui.Components.DialogsItemAnimator;
import org.telegram.ui.Components.RecyclerAnimationScrollHelper;
import org.telegram.ui.Components.RecyclerItemsEnterAnimator;
import org.telegram.ui.Components.RecyclerListView;

import java.util.ArrayList;
import java.util.List;

/**
 * The rows of a list of chat-list cells. The screen changes its data and says so once; the list
 * hears only about the rows that differ from what it last drew, as upstream's {@code
 * DialogsAdapter.updateList} does, and goes back to its top the way {@code
 * DialogsActivity.scrollToTop} does.
 */
public abstract class RowsAdapter extends RecyclerListView.SelectionAdapter {

    private static final Object AVATAR = new Object();
    private RecyclerListView list;
    private DialogsItemAnimator animator;
    private RecyclerItemsEnterAnimator entrance;
    private RecyclerAnimationScrollHelper topScroll;
    private List<Long> ids = new ArrayList<>();
    private List<Object> contents = new ArrayList<>();

    /** Which row this is, wherever it stands. Rows that are not the site's take negative ids. */
    @Override
    public abstract long getItemId(int position);

    /** Everything the row draws, to be compared with what it drew before. */
    protected abstract Object content(int position);

    /** A frame of {@link #scrollToTop}, for a screen whose header follows its list. */
    protected void onTopScroll() {
    }

    @Override
    public void onAttachedToRecyclerView(@NonNull RecyclerView recyclerView) {
        super.onAttachedToRecyclerView(recyclerView);
        list = (RecyclerListView) recyclerView;
        list.setItemAnimator(null);
        animator = new DialogsItemAnimator(list) {
            @Override
            public boolean canReuseUpdatedViewHolder(RecyclerView.ViewHolder holder, List<Object> payloads) {
                return payloads.contains(AVATAR) || super.canReuseUpdatedViewHolder(holder, payloads);
            }

            @Override
            public boolean animateChange(RecyclerView.ViewHolder oldHolder, RecyclerView.ViewHolder newHolder,
                                         ItemHolderInfo info, int fromX, int fromY, int toX, int toY) {
                // Like DefaultItemAnimator: RecyclerView expects only one finish for a reused holder.
                if (oldHolder == newHolder) {
                    return animateMove(oldHolder, info, fromX, fromY, toX, toY);
                }
                return super.animateChange(oldHolder, newHolder, info, fromX, fromY, toX, toY);
            }
        };
        topScroll = new RecyclerAnimationScrollHelper(list, (LinearLayoutManager) list.getLayoutManager());
        topScroll.forceUseStableId = true;
        topScroll.isDialogs = true;
        topScroll.setScrollListener(this::onTopScroll);
    }

    public static boolean animationsEnabled() {
        return org.telegram.messenger.SharedConfig.animationsEnabled()
                && (android.os.Build.VERSION.SDK_INT < 26 || android.animation.ValueAnimator.areAnimatorsEnabled());
    }

    /** Called only by the first non-empty read, never by rebinds or a diff. */
    public void enterRows(int first) {
        if (list != null && list.isShown() && animationsEnabled()) {
            entrance = new RecyclerItemsEnterAnimator(list, false);
            // Upstream includes positions >= from - 1. Leave any section header alone.
            entrance.showItemsAnimated(first + 1);
        }
    }

    public void stopAnimations() {
        if (list == null) return;
        if (entrance != null) {
            entrance.cancel();
            entrance.dispatchDraw();
            list.setItemsEnterAnimator(null);
            entrance = null;
        }
        list.setItemAnimator(null);
    }

    @Override
    public void onDetachedFromRecyclerView(@NonNull RecyclerView recyclerView) {
        stopAnimations();
        list = null;
        super.onDetachedFromRecyclerView(recyclerView);
    }

    /** Every row is drawn again: another list altogether, or other colours. */
    @Override
    public void notifyDataSetChanged() {
        remember();
        super.notifyDataSetChanged();
    }

    /**
     * The data changed under the same list. [animated] slides the rows to their new places, for a
     * list read again; rows added at the end just stand there. A reader at the first row still sees
     * the first row afterwards, and further down the row they were reading stays where it was.
     */
    public void rowsChanged(boolean animated) {
        if (list == null || ids.isEmpty() || list.fastScrollAnimationRunning) {
            notifyDataSetChanged();
            return;
        }
        final List<Long> oldIds = ids;
        final List<Object> oldContents = contents;
        remember();
        final DiffUtil.DiffResult changes = DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override
            public int getOldListSize() {
                return oldIds.size();
            }

            @Override
            public int getNewListSize() {
                return ids.size();
            }

            @Override
            public boolean areItemsTheSame(int before, int after) {
                return oldIds.get(before).equals(ids.get(after));
            }

            @Override
            public boolean areContentsTheSame(int before, int after) {
                return oldContents.get(before).equals(contents.get(after));
            }
        });
        final LinearLayoutManager manager = (LinearLayoutManager) list.getLayoutManager();
        final android.view.View first = manager.findFirstVisibleItemPosition() == 0
                ? manager.findViewByPosition(0) : null;
        list.setItemAnimator(animated && list.isShown() && animationsEnabled() ? animator : null);
        changes.dispatchUpdatesTo(this);
        if (first != null) {
            manager.scrollToPositionWithOffset(0, first.getTop() - list.getPaddingTop());
        }
    }

    /** One row's picture landed. */
    public void redrawRow(long id) {
        final int position = ids.indexOf(id);
        if (list == null || position < 0) {
            return;
        }
        // Rebind the incoming cell without fading the whole row again.
        notifyItemChanged(position, AVATAR);
    }

    /** Back to the first row in one short slide, however far down the reader is. */
    public void scrollToTop() {
        if (list == null || !list.canScrollVertically(-1)) {
            return;
        }
        list.stopScroll();
        // The helper gives up while rows are still sliding to their new places.
        animator.endAnimations();
        topScroll.setScrollDirection(RecyclerAnimationScrollHelper.SCROLL_DIRECTION_UP);
        topScroll.scrollToPosition(0, 0, false, true);
    }

    private void remember() {
        ids = new ArrayList<>();
        contents = new ArrayList<>();
        for (int position = 0; position < getItemCount(); position++) {
            ids.add(getItemId(position));
            contents.add(content(position));
        }
    }
}
