package io.github.baba983.nativedo.bookmarks;

import org.telegram.messenger.FileLog;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.Components.AlertsCreator;
import org.telegram.ui.Components.BulletinFactory;

import java.time.Instant;
import java.util.Calendar;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongConsumer;

import io.github.baba983.nativedo.core.di.AppContainer;
import io.github.baba983.nativedo.topic.TopicLoadFailure;

/** When the site should remind the reader of a bookmark: a few usual times, or upstream's own picker. */
public final class BookmarkReminders {

    private BookmarkReminders() {
    }

    /** [name] is the bookmark's note, which the write has to repeat; [onSet] gets the new time. */
    public static void ask(BaseFragment fragment, AppContainer container, long bookmarkId, String name,
            Consumer<String> onSet) {
        int generation = container.getSessionCoordinator().currentRequestContext().getGeneration();
        BooleanSupplier active = () -> !fragment.isFinished && !fragment.isPaused() && fragment.getParentActivity() != null
                && generation == container.getSessionCoordinator().currentRequestContext().getGeneration();
        choose(fragment, seconds -> {
            if (!active.getAsBoolean()) return;
            String at = Instant.ofEpochSecond(seconds).toString();
            BookmarksLoader.INSTANCE.setReminder(container, bookmarkId, name, at, () -> {
                if (active.getAsBoolean()) {
                    onSet.accept(at);
                    confirmed(fragment, seconds);
                }
                return kotlin.Unit.INSTANCE;
            }, error -> {
                FileLog.e("bookmark reminder failed", error);
                if (active.getAsBoolean()) note(fragment, R.raw.error, TopicLoadFailure.textOf(error));
                return kotlin.Unit.INSTANCE;
            });
        });
    }

    static void choose(BaseFragment fragment, LongConsumer onTime) {
        if (fragment.getParentActivity() == null || fragment.isFinished) {
            return;
        }
        Calendar soon = Calendar.getInstance();
        soon.add(Calendar.HOUR_OF_DAY, 3);
        Calendar tomorrow = morning();
        Calendar monday = morning();
        while (monday.get(Calendar.DAY_OF_WEEK) != Calendar.MONDAY) {
            monday.add(Calendar.DAY_OF_YEAR, 1);
        }
        Calendar[] times = {soon, tomorrow, monday};
        CharSequence[] names = {"3 小时后", "明天上午 8:00", "下周一上午 8:00", "选择时间…"};
        fragment.showDialog(new BottomSheet.Builder(fragment.getParentActivity(), false, fragment.getResourceProvider())
                .setTitle("什么时候提醒你", true)
                .setItems(names, (dialog, which) -> {
                    if (which < times.length) {
                        onTime.accept(seconds(times[which]));
                    } else if (fragment.getParentActivity() != null) {
                        AlertsCreator.createDatePickerDialog(fragment.getParentActivity(), "提醒时间", "设置提醒",
                                seconds(soon), (notify, date, repeat) -> onTime.accept(date));
                    }
                })
                .create());
    }

    static void confirmed(BaseFragment fragment, long seconds) {
        note(fragment, R.raw.contact_check, seconds == 0
                ? "已取消提醒" : LocaleController.formatShortDateTime(seconds) + " 提醒你");
    }

    private static void note(BaseFragment fragment, int icon, String text) {
        if (fragment.getParentActivity() != null && !fragment.isFinished) {
            BulletinFactory.of(fragment).createSimpleBulletin(icon, text, true).show();
        }
    }

    /** Eight in the morning, from tomorrow on. */
    private static Calendar morning() {
        Calendar time = Calendar.getInstance();
        time.add(Calendar.DAY_OF_YEAR, 1);
        time.set(Calendar.HOUR_OF_DAY, 8);
        time.set(Calendar.MINUTE, 0);
        time.set(Calendar.SECOND, 0);
        return time;
    }

    private static long seconds(Calendar time) {
        return time.getTimeInMillis() / 1000L;
    }
}
