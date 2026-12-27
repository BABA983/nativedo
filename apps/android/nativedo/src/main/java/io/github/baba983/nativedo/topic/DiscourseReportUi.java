package io.github.baba983.nativedo.topic;

import android.app.Activity;
import android.content.DialogInterface;
import android.text.Html;
import android.text.InputFilter;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.R;
import org.telegram.messenger.utils.TextWatcherImpl;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.TextInfoPrivacyCell;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.LayoutHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;

import io.github.baba983.nativedo.core.di.AppContainer;
import io.github.baba983.nativedo.core.model.ReportReason;

/**
 * Reporting a post or a chat message, in the two steps a Telegram report takes: a sheet with the
 * site's reasons, then what the chosen one means, with a field when the site wants words for it.
 */
public final class DiscourseReportUi {

    /** Discourse's own limit on a report's message. */
    private static final int MAX_MESSAGE_LENGTH = 500;
    /** Reports nobody: it writes to the author. */
    private static final String KEY_NOTIFY_USER = "notify_user";
    private static final String KEY_ILLEGAL = "illegal";

    /** Makes the write and calls exactly one of the two. */
    public interface Sender {
        void send(ReportReason reason, String message, Runnable done, Consumer<Throwable> failed);
    }

    private DiscourseReportUi() {
    }

    public static void show(BaseFragment fragment, AppContainer container, String author,
            BooleanSupplier current, Predicate<ReportReason> offered, Sender sender) {
        var previous = fragment.getVisibleDialog();
        DiscourseLoader.INSTANCE.reportReasons(container, reasons -> {
            if (fragment.getParentActivity() == null || fragment.isFinished || fragment.isPaused()
                    || !current.getAsBoolean() || (fragment.getVisibleDialog() != null && fragment.getVisibleDialog() != previous)) {
                return kotlin.Unit.INSTANCE;
            }
            List<ReportReason> choices = new ArrayList<>();
            for (ReportReason reason : reasons) {
                if (offered.test(reason)) {
                    choices.add(reason);
                }
            }
            if (choices.isEmpty()) {
                showProblem(fragment, "站点现在不允许你举报它，你可能已经举报过了");
                return kotlin.Unit.INSTANCE;
            }
            CharSequence[] names = new CharSequence[choices.size()];
            for (int index = 0; index < names.length; index++) {
                names[index] = nameOf(choices.get(index), author);
            }
            fragment.showDialog(new BottomSheet.Builder(fragment.getParentActivity(), false, fragment.getResourceProvider())
                    .setTitle("举报", true)
                    .setItems(names, (dialog, which) ->
                            confirm(fragment, author, choices.get(which), current, sender))
                    .create());
            return kotlin.Unit.INSTANCE;
        }, error -> {
            if (current.getAsBoolean()) showFailure(fragment, error);
            return kotlin.Unit.INSTANCE;
        });
    }

    /** What a report needs before its reasons can be shown did not arrive. */
    public static void showFailure(BaseFragment fragment, Throwable error) {
        FileLog.e("report failed", error);
        showProblem(fragment, "无法读取举报理由，请稍后再试");
    }

    private static void showProblem(BaseFragment fragment, String text) {
        if (fragment.getParentActivity() != null && !fragment.isFinished) {
            BulletinFactory.of(fragment).createSimpleBulletin(R.raw.error, text, true).show();
        }
    }

    private static void confirm(BaseFragment fragment, String author, ReportReason reason,
            BooleanSupplier current, Sender sender) {
        Activity activity = fragment.getParentActivity();
        if (activity == null || fragment.isFinished || !current.getAsBoolean()) {
            return;
        }
        Theme.ResourcesProvider colors = fragment.getResourceProvider();
        boolean toAuthor = KEY_NOTIFY_USER.equals(reason.getKey());
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        String about = Html.fromHtml(reason.getDescription()).toString().trim();
        if (KEY_ILLEGAL.equals(reason.getKey())) {
            about += "\n\n提交即表示你确认所写的内容准确且完整。";
        }
        TextInfoPrivacyCell description = new TextInfoPrivacyCell(activity, 24, colors);
        description.setTopPadding(4);
        description.setBottomPadding(8);
        description.setTextColorByKey(Theme.key_dialogTextBlack);
        description.setText(about);
        box.addView(description, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        EditTextBoldCursor input = null;
        if (reason.getNeedsMessage()) {
            input = new EditTextBoldCursor(activity);
            input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
            input.setMaxLines(6);
            input.setGravity(Gravity.TOP | Gravity.START);
            input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(MAX_MESSAGE_LENGTH)});
            input.setHint(toAuthor ? "写给对方的话" : "请说明原因，最好附上链接");
            input.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
            input.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, colors));
            input.setHintTextColor(Theme.getColor(Theme.key_dialogTextHint, colors));
            input.setCursorColor(Theme.getColor(Theme.key_dialogTextBlack, colors));
            input.setLineColors(Theme.getColor(Theme.key_dialogInputField, colors),
                    Theme.getColor(Theme.key_dialogInputFieldActivated, colors),
                    Theme.getColor(Theme.key_text_RedBold, colors));
            input.setBackground(null);
            input.setPadding(0, AndroidUtilities.dp(8), 0, AndroidUtilities.dp(8));
            box.addView(input, LayoutHelper.createLinear(
                    LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 24, 4, 24, 8));
        }
        final EditTextBoldCursor field = input;
        final String explanation = about;
        AlertDialog dialog = new AlertDialog.Builder(activity, colors)
                .setTitle(nameOf(reason, author))
                .setView(box)
                .setPositiveButton(toAuthor ? "发送" : "举报", (d, which) -> {
                    if (!d.isShowing() || !box.isEnabled() || !current.getAsBoolean()) return;
                    String message = field == null ? null : field.getText().toString().trim();
                    if (message != null && message.isEmpty()) return;
                    box.setEnabled(false);
                    if (field != null) field.setEnabled(false);
                    var progress = d.makeButtonLoading(which, false, false);
                    progress.init();
                    sender.send(reason, message, () -> {
                        if (d.isShowing() && current.getAsBoolean()) {
                            d.dismiss();
                            BulletinFactory.of(fragment).createSimpleBulletin(R.raw.contact_check,
                                    toAuthor ? "已发送给 @" + author : "已举报，版主会处理", true).show();
                        }
                    }, error -> {
                        if (!d.isShowing() || !current.getAsBoolean()) return;
                        progress.end();
                        box.setEnabled(true);
                        if (field != null) field.setEnabled(true);
                        description.setText(explanation + "\n\n没有提交成功：" + TopicLoadFailure.textOf(error));
                    });
                })
                .setNegativeButton("取消", (d, which) -> d.dismiss())
                .create();
        dialog.setDismissDialogByButtons(false);
        if (field != null) {
            field.addTextChangedListener(new TextWatcherImpl() {
                @Override
                public void afterTextChanged(android.text.Editable text) {
                    updateSubmit(dialog, field);
                }
            });
            dialog.setOnShowListener(d -> {
                updateSubmit(dialog, field);
                field.requestFocus();
                AndroidUtilities.showKeyboard(field);
            });
        }
        fragment.showDialog(dialog);
    }

    private static void updateSubmit(AlertDialog dialog, EditTextBoldCursor field) {
        View submit = dialog.getButton(DialogInterface.BUTTON_POSITIVE);
        if (submit != null) {
            boolean ready = !field.getText().toString().trim().isEmpty();
            submit.setEnabled(ready);
            submit.setAlpha(ready ? 1f : 0.5f);
        }
    }

    private static String nameOf(ReportReason reason, String author) {
        return reason.getName().replace("%{username}", author);
    }
}
