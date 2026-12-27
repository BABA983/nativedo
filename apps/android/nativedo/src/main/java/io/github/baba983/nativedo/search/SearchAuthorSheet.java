package io.github.baba983.nativedo.search;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.ui.ActionBar.BaseFragment;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

import io.github.baba983.nativedo.core.di.AppContainer;
import io.github.baba983.nativedo.core.model.SearchUserSummary;
import io.github.baba983.nativedo.topic.DiscourseLoader;
import io.github.baba983.nativedo.topic.SearchPickerSheet;

/** Picks whose posts a search is about. Only the site knows its people, so it does the searching. */
final class SearchAuthorSheet extends SearchPickerSheet {

    private static final int SEARCH_DELAY_MS = 250;

    private final AppContainer container;
    private final Consumer<String> onPicked;
    private final List<SearchUserSummary> people = new ArrayList<>();
    private String term = "";
    private int request;
    private final Runnable load = this::load;

    SearchAuthorSheet(BaseFragment fragment, AppContainer container, Consumer<String> onPicked) {
        super(fragment, "选择作者", "搜索用户名", "输入用户名查找", Collections.emptyList(), -1, false, null);
        this.container = container;
        this.onPicked = onPicked;
    }

    @Override
    protected void onQuery(String text) {
        request++;
        term = text;
        AndroidUtilities.cancelRunOnUIThread(load);
        show(Collections.emptyList(), term.isEmpty() ? "输入用户名查找" : "正在查找…");
        if (!term.isEmpty()) AndroidUtilities.runOnUIThread(load, SEARCH_DELAY_MS);
    }

    private void load() {
        final int asked = ++request;
        section().setText("正在查找…");
        DiscourseLoader.INSTANCE.searchPeople(container, term, found -> {
            if (asked == request) {
                show(found, found.isEmpty() ? "没有找到这个用户" : "用户");
            }
            return kotlin.Unit.INSTANCE;
        }, error -> {
            if (asked == request) {
                FileLog.e("author search failed: " + error.getClass().getSimpleName());
                section().setText("没能查到用户", "重试", view -> load());
            }
            return kotlin.Unit.INSTANCE;
        });
    }

    private void show(List<SearchUserSummary> found, String heading) {
        people.clear();
        people.addAll(found);
        section().setText(heading);
        List<Option> options = new ArrayList<>();
        for (SearchUserSummary person : people) {
            options.add(new Option("@" + person.getUsername(), person.getUsername(),
                    person.getName().isEmpty() ? null : person.getName()));
        }
        setOptions(options);
    }

    @Override
    protected void pick(int index) {
        if (index < 0 || index >= people.size()) return;
        onPicked.accept(people.get(index).getUsername());
        dismiss();
    }

    @Override
    public void dismiss() {
        request++;
        AndroidUtilities.cancelRunOnUIThread(load);
        super.dismiss();
    }
}
