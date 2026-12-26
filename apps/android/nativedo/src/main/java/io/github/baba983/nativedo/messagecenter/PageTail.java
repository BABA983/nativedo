package io.github.baba983.nativedo.messagecenter;

import android.content.Context;
import android.view.View;

import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.LoadingCell;
import org.telegram.ui.Cells.TextSettingsCell;
import org.telegram.ui.Components.RecyclerListView;

/** The optional last row of a message-center list. Never part of the site's rows or cursor. */
public enum PageTail {
    NONE(0), LOADING(4), RETRY(5);

    public final int type;

    PageTail(int type) {
        this.type = type;
    }

    public int count() {
        return this == NONE ? 0 : 1;
    }

    public static boolean isTail(int type) {
        return type == LOADING.type || type == RETRY.type;
    }

    public static RecyclerListView.Holder create(Context context, int type, Theme.ResourcesProvider provider) {
        View cell;
        if (type == LOADING.type) {
            cell = new LoadingCell(context);
            cell.setContentDescription("正在加载更多");
        } else {
            TextSettingsCell retry = new TextSettingsCell(context, provider);
            retry.setText("加载失败，点击重试", false);
            cell = retry;
        }
        return new RecyclerListView.Holder(cell);
    }
}
