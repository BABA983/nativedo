package io.github.baba983.nativedo.topic;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.DialogInterface;
import android.util.TypedValue;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.CheckBoxCell;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalRecyclerView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import io.github.baba983.nativedo.core.model.PostPoll;
import io.github.baba983.nativedo.core.model.PostPollOption;

/** The order a ranked poll is voted with: options are tapped from the most wanted down. */
final class RankedPollUi {

    private RankedPollUi() {
    }

    static void ask(BaseFragment fragment, PostPoll poll, Consumer<PollVoteSelection> onVote) {
        if (fragment.getParentActivity() == null) {
            return;
        }
        Theme.ResourcesProvider colors = fragment.getResourceProvider();
        List<String> order = new ArrayList<>(poll.getRankedDigests());
        boolean voted = !order.isEmpty();
        LinearLayout rows = new LinearLayout(fragment.getParentActivity());
        rows.setOrientation(LinearLayout.VERTICAL);
        TextView hint = new TextView(rows.getContext());
        hint.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        hint.setTextColor(Theme.getColor(Theme.key_dialogTextGray3, colors));
        hint.setPadding(dp(24), dp(12), dp(24), dp(12));
        hint.setText("先选最想要的，再依次往下；长按已选项拖动排序，再点一次取消。没选的算弃权。");
        rows.addView(hint, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        Map<String, UItem> options = new LinkedHashMap<>();
        for (PostPollOption option : poll.getOptions()) {
            CheckBoxCell row = new CheckBoxCell(rows.getContext(), CheckBoxCell.TYPE_CHECK_BOX_ROUND, 24, colors);
            row.setMultiline(true);
            row.getTextView().setPadding(0, dp(12), 0, dp(12));
            row.setMinimumHeight(dp(50));
            row.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, colors));
            row.setText(option.getLabel(), "", false, false);
            row.getCheckBoxRound().setColor(Theme.key_dialogCheckboxSquareBackground,
                    Theme.key_dialogCheckboxSquareUnchecked, Theme.key_dialogCheckboxSquareCheck);
            row.getCheckBoxRound().setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            row.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_dialogButtonSelector, colors), Theme.RIPPLE_MASK_ALL));
            UItem item = UItem.asCustom(row, LayoutHelper.WRAP_CONTENT);
            item.object = option.getId();
            options.put(option.getId(), item);
        }
        order.retainAll(options.keySet());
        UniversalRecyclerView list = new UniversalRecyclerView(rows.getContext(), fragment.getCurrentAccount(),
                fragment.getClassGuid(), true, (items, adapter) -> {
                    // The adapter's section bounds constrain both the source and the drop target.
                    if (order.size() > 1) adapter.reorderSectionStart();
                    for (String id : order) items.add(options.get(id));
                    if (order.size() > 1) adapter.reorderSectionEnd();
                    for (String id : options.keySet()) {
                        if (!order.contains(id)) items.add(options.get(id));
                    }
                }, null, null, colors);
        DiscoursePollLayout.prepareOptions(list);
        rows.addView(list, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        AlertDialog.Builder builder = new AlertDialog.Builder(fragment.getParentActivity(), colors)
                .setTitle("排序投票")
                .setView(rows)
                .setPositiveButton("投票", (dialog, which) -> onVote.accept(PollVoteSelection.ranked(poll, new ArrayList<>(order))))
                .setNegativeButton("取消", null);
        if (voted) {
            builder.setNeutralButton("撤回投票",
                    (dialog, which) -> onVote.accept(new PollVoteSelection(new ArrayList<>(), true)));
        }
        AlertDialog dialog = builder.create();
        Runnable update = () -> {
            for (PostPollOption option : poll.getOptions()) {
                int rank = order.indexOf(option.getId()) + 1;
                CheckBoxCell row = (CheckBoxCell) options.get(option.getId()).view;
                row.getCheckBoxRound().setChecked(rank - 1, rank != 0, row.isAttachedToWindow());
                row.setContentDescription(option.getLabel() + (rank == 0 ? "，未选" : "，第 " + rank));
                DiscoursePollLayout.bindMoves(list, row, rank - 1, order.size());
            }
            View send = dialog.getButton(DialogInterface.BUTTON_POSITIVE);
            if (send != null) {
                send.setEnabled(!order.isEmpty());
                send.setAlpha(order.isEmpty() ? 0.5f : 1f);
            }
        };
        list.listenReorder((section, items) -> {
            order.clear();
            for (UItem item : items) order.add((String) item.object);
            update.run();
        });
        for (String id : options.keySet()) {
            options.get(id).view.setOnClickListener(v -> {
                if (list.isReordering()) return;
                if (!order.remove(id)) order.add(id);
                list.adapter.update(true);
                update.run();
            });
        }
        dialog.setOnShowListener(d -> update.run());
        update.run();
        fragment.showDialog(dialog);
    }
}
