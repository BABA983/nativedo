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
import org.telegram.ui.Components.LayoutHelper;

import java.util.ArrayList;
import java.util.List;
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
        TextView hint = text(rows, colors, Theme.key_dialogTextGray3, 14);
        hint.setText("先选最想要的，再依次往下；再点一次取消。没选的算弃权。");
        AlertDialog.Builder builder = new AlertDialog.Builder(fragment.getParentActivity(), colors)
                .setTitle("排序投票")
                .setView(rows)
                .setPositiveButton("投票", (dialog, which) -> onVote.accept(PollVoteSelection.ranked(poll, order)))
                .setNegativeButton("取消", null);
        if (voted) {
            builder.setNeutralButton("撤回投票",
                    (dialog, which) -> onVote.accept(new PollVoteSelection(new ArrayList<>(), true)));
        }
        AlertDialog dialog = builder.create();
        List<TextView> options = new ArrayList<>();
        Runnable update = () -> {
            for (int index = 0; index < options.size(); index++) {
                PostPollOption option = poll.getOptions().get(index);
                int rank = order.indexOf(option.getId()) + 1;
                options.get(index).setText((rank == 0 ? "◯" : DiscoursePolls.rankMark(rank)) + " " + option.getLabel());
                options.get(index).setContentDescription(option.getLabel() + (rank == 0 ? "，未选" : "，第 " + rank));
            }
            View send = dialog.getButton(DialogInterface.BUTTON_POSITIVE);
            if (send != null) {
                send.setEnabled(!order.isEmpty());
                send.setAlpha(order.isEmpty() ? 0.5f : 1f);
            }
        };
        for (PostPollOption option : poll.getOptions()) {
            TextView row = text(rows, colors, Theme.key_dialogTextBlack, 16);
            row.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_dialogButtonSelector, colors), Theme.RIPPLE_MASK_ALL));
            row.setOnClickListener(v -> {
                if (!order.remove(option.getId())) {
                    order.add(option.getId());
                }
                update.run();
            });
            options.add(row);
        }
        dialog.setOnShowListener(d -> update.run());
        update.run();
        fragment.showDialog(dialog);
    }

    private static TextView text(LinearLayout rows, Theme.ResourcesProvider colors, int color, int size) {
        TextView view = new TextView(rows.getContext());
        view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, size);
        view.setTextColor(Theme.getColor(color, colors));
        view.setPadding(dp(24), dp(12), dp(24), dp(12));
        rows.addView(view, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        return view;
    }
}
