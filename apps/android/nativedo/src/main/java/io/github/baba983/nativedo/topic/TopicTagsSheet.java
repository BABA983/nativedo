package io.github.baba983.nativedo.topic;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.UItem;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

import io.github.baba983.nativedo.core.di.AppContainer;
import io.github.baba983.nativedo.core.model.Tag;
import io.github.baba983.nativedo.core.model.TagChoices;

/**
 * The tags of a topic being written. Which ones a topic may carry depends on its category, on the
 * reader and on the tags it already has, and only the site knows those rules, so every query and
 * every choice asks it again - as the web composer's own tag field does. The chosen tags stay on
 * top, where a tap takes one off; the sheet stays open until the reader is done.
 */
public final class TopicTagsSheet extends SearchPickerSheet {

    private static final int SEARCH_DELAY_MS = 250;

    private final AppContainer container;
    private final Integer categoryId;
    private final Consumer<List<Tag>> onChanged;
    private final Consumer<String> onRequirement;
    private final List<Tag> chosen;
    /** The rows: the chosen tags, then what the site offers beside them. */
    private final List<Tag> rows = new ArrayList<>();
    private List<Tag> offered = Collections.emptyList();
    private String search = "";
    private int request;
    private final Runnable load = this::load;

    public TopicTagsSheet(BaseFragment fragment, AppContainer container, Integer categoryId,
            List<Tag> chosen, Consumer<List<Tag>> onChanged, Consumer<String> onRequirement) {
        super(fragment, "选择标签", "搜索标签", "标签", Collections.emptyList(), -1, false, null);
        this.container = container;
        this.categoryId = categoryId;
        this.chosen = new ArrayList<>(chosen);
        this.onChanged = onChanged;
        this.onRequirement = onRequirement;
        refresh(false);
    }

    @Override
    protected void onQuery(String text) {
        search = text;
        refresh(true);
    }

    private void refresh(boolean debounce) {
        AndroidUtilities.cancelRunOnUIThread(load);
        request++;
        offered = Collections.emptyList();
        section().setText("正在读取标签…", "完成", v -> dismiss());
        showRows();
        if (debounce) AndroidUtilities.runOnUIThread(load, SEARCH_DELAY_MS);
        else load();
    }

    @Override
    protected void pick(int id) {
        if (!chosen.removeIf(tag -> tag.getId() == id)) {
            Tag match = offered.stream().filter(tag -> tag.getId() == id).findFirst().orElse(null);
            if (match == null) return;
            chosen.add(match);
        }
        onChanged.accept(new ArrayList<>(chosen));
        refresh(false);
    }

    /** A row goes by its tag's id, so it is the same row wherever the next answer puts it. */
    @Override
    protected UItem createRow(int index, Option option) {
        return UItem.asRoundCheckbox(Math.toIntExact(rows.get(index).getId()), option.label)
                .setChecked(isChosen(rows.get(index)));
    }

    private boolean isChosen(Tag tag) {
        for (Tag other : chosen) {
            if (other.getId() == tag.getId()) {
                return true;
            }
        }
        return false;
    }

    private void load() {
        final int asked = request;
        DiscourseLoader.INSTANCE.topicTags(container, search, categoryId, tagIds(chosen), choices -> {
            if (asked == request) {
                offered = choices.getTags();
                showRows();
                String hint = requirement(choices);
                onRequirement.accept(hint);
                if (rows.size() == chosen.size() && !search.isEmpty()) {
                    hint = hint == null ? "没有找到结果" : "无结果 · " + hint;
                } else if (hint == null) {
                    hint = rows.isEmpty() ? "没有可用的标签" : "标签";
                }
                section().setText(hint, "完成", v -> dismiss());
            }
            return kotlin.Unit.INSTANCE;
        }, error -> {
            if (asked == request) {
                FileLog.e("topic tags failed: " + error.getClass().getSimpleName());
                section().setText("标签读取失败", "重试", v -> refresh(false));
            }
            return kotlin.Unit.INSTANCE;
        });
    }

    static List<Long> tagIds(List<Tag> tags) {
        List<Long> ids = new ArrayList<>();
        for (Tag tag : tags) ids.add(tag.getId());
        return ids;
    }

    static String requirement(TagChoices choices) {
        return choices.getRequiredGroup() == null ? null
                : "「" + choices.getRequiredGroup() + "」至少选 " + choices.getRequiredCount() + " 个";
    }

    private void showRows() {
        rows.clear();
        rows.addAll(chosen);
        for (Tag tag : offered) {
            if (!isChosen(tag)) {
                rows.add(tag);
            }
        }
        List<Option> options = new ArrayList<>();
        for (Tag tag : rows) {
            options.add(new Option("#" + tag.getName(), tag.getName(), null));
        }
        setOptions(options);
    }

    @Override
    public void dismiss() {
        request++;
        AndroidUtilities.cancelRunOnUIThread(load);
        super.dismiss();
    }
}
