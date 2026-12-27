package io.github.baba983.nativedo.topic;

import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.Gravity;
import android.view.Menu;
import android.view.View;
import android.widget.FrameLayout;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.browser.Browser;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Cells.TextSelectionHelper;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.TextSelectionHint;
import org.telegram.ui.web.SearchEngine;

import java.util.function.Consumer;
import java.util.function.Function;

import io.github.baba983.nativedo.hooks.NativeDoHooks;

/** Actions belong to the screen that owns the selected cell, never the last opened channel. */
public class SiteTextSelection extends TextSelectionHelper.ChatListTextSelectionHelper implements NativeDoHooks.SelectionActions {
    private static final int TOPIC = 101, SITE = 102, WEB = 103, SHARE = 104, TRANSLATE = 105;
    private final BaseFragment owner;
    private final Function<MessageObject, String> link;
    private final Consumer<String> searchTopic;

    public SiteTextSelection(BaseFragment owner, Function<MessageObject, String> link, Consumer<String> searchTopic) {
        this.owner = owner;
        this.link = link;
        this.searchTopic = searchTopic;
    }

    @Override public int getParentTopPadding() {
        return parentView == null ? 0 : parentView.getPaddingTop();
    }

    @Override public int getParentBottomPadding() {
        return parentView == null ? 0 : parentView.getPaddingBottom();
    }

    public static boolean hasText(MessageObject message) {
        return message != null && message.richLayout != null && !message.richLayout.textBlocks.isEmpty()
                && !message.richLayout.joinedText.toString().trim().isEmpty();
    }

    /** The menu's dim layer is detached on every exit, including scroll and outside taps. */
    public static void showMenuHint(BaseFragment owner, int bottomInset) {
        if (!(owner.getFragmentView() instanceof FrameLayout host)) return;
        SharedPreferences prefs = host.getContext().getSharedPreferences("nativedo_settings", 0);
        if (prefs.getBoolean("selection_hint_shown", false)) return;
        for (int i = host.getChildCount() - 1; i >= 0; i--) {
            if (!(host.getChildAt(i) instanceof MenuDimLayer layer) || !layer.isAttachedToWindow()) continue;
            TextSelectionHint hint = new TextSelectionHint(host.getContext(), owner.getResourceProvider());
            layer.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View view) {}
                @Override public void onViewDetachedFromWindow(View view) {
                    view.removeOnAttachStateChangeListener(this);
                    hint.hide();
                    host.removeView(hint);
                }
            });
            host.addView(hint, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, 56, Gravity.BOTTOM | Gravity.LEFT,
                    8, 0, 8, 8 + bottomInset / AndroidUtilities.density));
            hint.show();
            prefs.edit().putBoolean("selection_hint_shown", true).apply();
            return;
        }
    }

    @Override public void addActions(Menu menu) {
        if (searchTopic != null) menu.add(0, TOPIC, 6, "话题内搜索");
        menu.add(0, SITE, 7, "站内搜索");
        menu.add(0, WEB, 8, "网页搜索");
        menu.add(0, SHARE, 9, "分享选文");
        menu.add(0, TRANSLATE, 10, "翻译选文");
    }

    @Override public boolean performAction(int id) {
        if (id < TOPIC || id > TRANSLATE) return false;
        if (owner.isFinished || owner.getParentActivity() == null || getSelectedCell() == null) return true;
        CharSequence selected = getSelectedText();
        if (selected == null || selected.length() == 0) return true;
        String text = selected.toString();
        String source = link.apply(getSelectedCell().getMessageObject());
        if (source == null) return true;
        clear(true);
        if (id == TOPIC && searchTopic != null) {
            searchTopic.accept(text);
        } else if (id == SITE) {
            Bundle args = new Bundle();
            args.putString("selectedQuery", text);
            owner.presentFragment(new TopicListFragment(args));
        } else if (id == WEB) {
            SearchEngine engine = SearchEngine.getCurrent();
            owner.showDialog(new AlertDialog.Builder(owner.getParentActivity(), owner.getResourceProvider())
                    .setTitle("网页搜索").setMessage("将所选文字发送给 " + engine.name + " 搜索？")
                    .setNegativeButton("取消", null).setPositiveButton("搜索", (dialog, which) -> {
                        if (!owner.isFinished && owner.getParentActivity() != null) {
                            Browser.openUrl(owner.getParentActivity(), engine.getSearchURL(text));
                        }
                    }).create());
        } else {
            Intent intent = id == SHARE
                    ? new Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, text + "\n" + source)
                    : new Intent(Intent.ACTION_PROCESS_TEXT).putExtra(Intent.EXTRA_PROCESS_TEXT, text)
                            .putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true);
            owner.getParentActivity().startActivity(Intent.createChooser(intent.setType("text/plain"),
                    id == SHARE ? "分享选文" : "选择翻译应用"));
        }
        return true;
    }
}
