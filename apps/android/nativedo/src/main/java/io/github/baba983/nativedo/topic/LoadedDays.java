package io.github.baba983.nativedo.topic;

import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.TreeSet;
import java.util.function.IntConsumer;

/** CalendarActivity needs Telegram history. Offer only days backed by this reading window. */
public final class LoadedDays {
    private LoadedDays() {}

    public static int midnight(int seconds) {
        Calendar day = Calendar.getInstance();
        day.setTimeInMillis(seconds * 1000L);
        day.set(Calendar.HOUR_OF_DAY, 0);
        day.set(Calendar.MINUTE, 0);
        day.set(Calendar.SECOND, 0);
        day.set(Calendar.MILLISECOND, 0);
        return (int) (day.getTimeInMillis() / 1000);
    }

    public static void show(BaseFragment fragment, List<MessageObject> rows, IntConsumer jump) {
        if (fragment.getParentActivity() == null) return;
        TreeSet<Integer> dates = new TreeSet<>();
        for (MessageObject row : rows) {
            // The unread divider is also TYPE_DATE, stamped with the time the screen opened.
            if (row.type != MessageObject.TYPE_DATE && row.messageOwner.date > 0) {
                dates.add(midnight(row.messageOwner.date));
            }
        }
        if (dates.isEmpty()) return;
        List<Integer> days = new ArrayList<>(dates);
        String[] labels = new String[days.size()];
        for (int i = 0; i < days.size(); i++) labels[i] = LocaleController.formatDateChat(days.get(i));
        fragment.showDialog(new AlertDialog.Builder(fragment.getParentActivity(), fragment.getResourceProvider())
                .setTitle("跳转到已加载的日期")
                .setItems(labels, (dialog, which) -> jump.accept(days.get(which)))
                .setNegativeButton("取消", null)
                .create());
    }
}
