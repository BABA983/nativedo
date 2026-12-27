package io.github.baba983.nativedo.topic;

import android.content.Context;
import android.graphics.Color;
import android.os.Bundle;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.StrikethroughSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.LocaleController;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.EmptyTextProgressView;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Stories.recorder.ButtonWithCounterView;

import java.util.List;

import io.github.baba983.nativedo.app.NativeDo;
import io.github.baba983.nativedo.core.di.AppContainer;
import io.github.baba983.nativedo.core.model.CategorySummary;
import io.github.baba983.nativedo.core.model.PostRevision;
import io.github.baba983.nativedo.sessionui.SessionUi;

/**
 * What a post said before: one edit at a time, newest first, as the site compares it. The body is
 * the post's markdown, so a changed link or picture shows too.
 */
public class PostHistoryFragment extends BaseFragment {

    private static final String ARG_POST_ID = "post_id";

    private AppContainer container;
    private ScrollView scrollView;
    private TextView textView;
    private ButtonWithCounterView previousButton;
    private ButtonWithCounterView nextButton;
    private EmptyTextProgressView stateView;
    private PostRevision shown;
    /** The edit asked for last, which is what a retry asks for again; null is the newest. */
    private Integer wanted;
    private int request;

    public PostHistoryFragment(Bundle args) {
        super(args);
    }

    public static PostHistoryFragment forPost(long postId) {
        Bundle args = new Bundle();
        args.putLong(ARG_POST_ID, postId);
        return new PostHistoryFragment(args);
    }

    @Override
    protected View createView(Context context) {
        container = NativeDo.container(getParentActivity());
        actionBar.setTitle("编辑历史");
        actionBar.setBackButtonImage(org.telegram.messenger.R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(true);
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                }
            }
        });

        FrameLayout frame = new FrameLayout(context);
        frame.setBackgroundColor(getThemedColor(Theme.key_windowBackgroundWhite));
        textView = new TextView(context);
        textView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        textView.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText));
        textView.setLineSpacing(AndroidUtilities.dp(3), 1f);
        textView.setPadding(AndroidUtilities.dp(20), AndroidUtilities.dp(16), AndroidUtilities.dp(20), AndroidUtilities.dp(16));
        textView.setTextIsSelectable(true);
        scrollView = new ScrollView(context);
        scrollView.addView(textView, LayoutHelper.createScroll(
                LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP));
        frame.addView(scrollView, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.TOP, 0, 0, 0, 51));
        stateView = new EmptyTextProgressView(context, null, resourceProvider);
        // The view consumes touches in its own constructor; the tap that retries has to get through.
        stateView.setOnTouchListener(null);
        stateView.setOnClickListener(view -> {
            if (view == stateView && view.isClickable()) load(wanted);
        });
        frame.addView(stateView, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.TOP, 0, 0, 0, 51));

        LinearLayout buttons = new LinearLayout(context);
        previousButton = createButton(context, "上一版", () -> shown.getPrevious());
        nextButton = createButton(context, "下一版", () -> shown.getNext());
        buttons.addView(previousButton, LayoutHelper.createLinear(0, 50, 1f));
        buttons.addView(nextButton, LayoutHelper.createLinear(0, 50, 1f));
        frame.addView(buttons, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 50, Gravity.BOTTOM));
        View line = new View(context);
        line.setBackgroundColor(getThemedColor(Theme.key_divider));
        frame.addView(line, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT, 1f / AndroidUtilities.density, Gravity.BOTTOM, 0, 0, 0, 50));
        fragmentView = frame;
        load(null);
        return fragmentView;
    }

    private ButtonWithCounterView createButton(Context context, String label, java.util.function.Supplier<Integer> revision) {
        ButtonWithCounterView button = new ButtonWithCounterView(context, false, getResourceProvider());
        button.setText(label, false);
        button.setOnClickListener(view -> load(revision.get()));
        return button;
    }

    @Override
    public void onFragmentDestroy() {
        request++;
        shown = null;
        if (stateView != null) stateView.setClickable(false);
        super.onFragmentDestroy();
    }

    private void load(Integer revision) {
        if (isFinished) return;
        final int asked = ++request;
        wanted = revision;
        previousButton.setEnabled(false);
        nextButton.setEnabled(false);
        scrollView.setVisibility(View.INVISIBLE);
        stateView.setClickable(false);
        stateView.setContentDescription(null);
        stateView.setVisibility(View.VISIBLE);
        stateView.showProgress();
        DiscourseLoader.INSTANCE.postRevision(container, getArguments().getLong(ARG_POST_ID), revision, loaded -> {
            if (asked == request) {
                show(loaded);
            }
            return kotlin.Unit.INSTANCE;
        }, error -> {
            if (asked == request && !(error instanceof java.util.concurrent.CancellationException)) {
                FileLog.e("post history failed", error);
                String message = SessionUi.text(stateView.getContext(), SessionUi.stateForLoadFailure(error)).toString();
                stateView.setText(message);
                stateView.setContentDescription(message);
                stateView.setClickable(true);
                stateView.showTextView();
            }
            return kotlin.Unit.INSTANCE;
        });
    }

    private void show(PostRevision revision) {
        shown = revision;
        stateView.setVisibility(View.GONE);
        scrollView.setVisibility(View.VISIBLE);
        scrollView.scrollTo(0, 0);
        actionBar.setSubtitle("第 " + revision.getVersion() + " 版，共 " + revision.getVersionCount() + " 版");
        previousButton.setEnabled(revision.getPrevious() != null);
        nextButton.setEnabled(revision.getNext() != null);
        bindText(revision, java.util.Collections.emptyList());
        if (revision.getCategories() != null) {
            DiscourseLoader.INSTANCE.categories(container, categories -> {
                if (shown == revision) {
                    bindText(revision, categories);
                }
                return kotlin.Unit.INSTANCE;
            }, error -> kotlin.Unit.INSTANCE);
        }
    }

    private void bindText(PostRevision revision, List<CategorySummary> categories) {
        SpannableStringBuilder text = new SpannableStringBuilder();
        text.append(revision.getEditor()).append(" · ").append(
                LocaleController.formatDateTime(DiscourseRows.epochSeconds(revision.getEditedAt()), true));
        if (!revision.getReason().isEmpty()) {
            text.append("\n原因：").append(revision.getReason());
        }
        text.setSpan(new android.text.style.ForegroundColorSpan(getThemedColor(Theme.key_windowBackgroundWhiteGrayText)),
                0, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.append("\n\n");
        // The first post's title comes with every edit, changed or not.
        if (revision.getTitleDiff().contains("ins") || revision.getTitleDiff().contains("del")) {
            text.append("标题：");
            appendDiff(text, Jsoup.parseBodyFragment(revision.getTitleDiff()).body(), 0);
            text.append("\n\n");
        }
        if (revision.getCategories() != null) {
            text.append("分类：").append(nameOf(revision.getCategories().getFirst(), categories))
                    .append(" → ").append(nameOf(revision.getCategories().getSecond(), categories)).append("\n\n");
        }
        if (revision.getTags() != null) {
            text.append("标签：").append(join(revision.getTags().getFirst()))
                    .append(" → ").append(join(revision.getTags().getSecond())).append("\n\n");
        }
        if (revision.getBodyDiff().isEmpty()) {
            text.append("站点没有给出这一版的正文对比");
        } else {
            Element diff = Jsoup.parseBodyFragment(revision.getBodyDiff()).body();
            Element rows = diff.childrenSize() == 1 && diff.child(0).childrenSize() > 0 ? diff.child(0) : diff;
            for (Node row : rows.childNodes()) {
                // A last line without its line break would run into the one that replaced it.
                if (text.charAt(text.length() - 1) != '\n') {
                    text.append('\n');
                }
                appendDiff(text, row, 0);
            }
        }
        textView.setText(text);
    }

    /**
     * Writes [node] out. A changed line has a faint ground and the words that changed in it, which
     * the site wraps in a span, a stronger one; removed words are also struck out, so the two do not
     * differ by color alone.
     */
    private void appendDiff(SpannableStringBuilder text, Node node, int change) {
        if (node instanceof TextNode) {
            text.append(((TextNode) node).getWholeText());
            return;
        }
        String name = node.nodeName();
        boolean line = name.equals("ins") || name.equals("del");
        int inside = name.equals("ins") ? 1 : name.equals("del") ? -1 : change;
        int start = text.length();
        for (Node child : node.childNodes()) {
            appendDiff(text, child, inside);
        }
        int end = text.length();
        while (end > start && text.charAt(end - 1) == '\n') {
            end--;
        }
        boolean words = line ? ((Element) node).select("span").isEmpty() : change != 0 && name.equals("span");
        if (end == start || !line && !words) {
            return;
        }
        int color = inside > 0 ? 0xFF31B545 : 0xFFE5484D;
        text.setSpan(new BackgroundColorSpan(Color.argb(words ? 0x55 : 0x1F,
                Color.red(color), Color.green(color), Color.blue(color))), start, end,
                // The line's ground goes down first; the last one drawn is the one that shows.
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE | (words ? 0 : 1 << Spanned.SPAN_PRIORITY_SHIFT));
        if (words && inside < 0) {
            text.setSpan(new StrikethroughSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }

    private static String nameOf(Integer id, List<CategorySummary> categories) {
        for (CategorySummary category : categories) {
            if (id != null && category.getId() == id) {
                return category.getName();
            }
        }
        return id == null ? "无" : "#" + id;
    }

    private static String join(List<String> tags) {
        return tags.isEmpty() ? "无" : String.join("、", tags);
    }
}
