package io.github.baba983.nativedo.search;

import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Cells.GroupCreateUserCell;
import org.telegram.ui.Components.UItem;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

import io.github.baba983.nativedo.core.di.AppContainer;
import io.github.baba983.nativedo.topic.SearchPickerSheet;

/** Picks whose posts a search is about. Only the site knows its people, so it does the searching. */
final class SearchAuthorSheet extends SearchPickerSheet {

    private final UserSearch search;
    private List<GroupCreateUserCell> rows;

    SearchAuthorSheet(BaseFragment fragment, AppContainer container, Consumer<String> onPicked) {
        super(fragment, "选择作者", "搜索用户名", "输入用户名查找", Collections.emptyList(), -1, false, null);
        search = new UserSearch(container, section(), resourcesProvider, found -> {
            rows = found;
            List<Option> options = new ArrayList<>();
            for (GroupCreateUserCell cell : rows) {
                String username = ((TLRPC.User) cell.getObject()).username;
                options.add(new Option("@" + username, username, null));
            }
            setOptions(options);
        }, user -> {
            onPicked.accept(user.username);
            dismiss();
        });
    }

    @Override
    protected void onQuery(String text) {
        search.query(text);
    }

    @Override
    protected UItem createRow(int index, Option option) {
        return UItem.asCustom(index, rows.get(index));
    }

    @Override
    public void dismiss() {
        search.cancel();
        super.dismiss();
    }
}
