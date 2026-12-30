package io.github.baba983.nativedo.topic;

import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.Spanned;
import android.text.style.ReplacementSpan;
import android.text.style.URLSpan;
import android.view.Gravity;
import android.view.Menu;
import android.widget.FrameLayout;

import androidx.core.view.OneShotPreDrawListener;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.RichMessageLayout;
import org.telegram.messenger.browser.Browser;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Cells.ChatMessageCell;
import org.telegram.ui.Cells.TextSelectionHelper;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.ChatActivityEnterView;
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

    /** Bring the exact source into view before measuring its selection handles. */
    public void selectForQuote(int position, MessageObject source, Consumer<ChatMessageCell> select) {
        if (!(parentView instanceof RecyclerView list) || isInSelectionMode() || position < 0) return;
        LinearLayoutManager manager = (LinearLayoutManager) list.getLayoutManager();
        list.stopScroll();
        manager.scrollToPositionWithOffset(position, AndroidUtilities.dp(12));
        OneShotPreDrawListener.add(list, () -> {
            if (!owner.isFinished && !isInSelectionMode() && manager.findViewByPosition(position) instanceof ChatMessageCell cell
                    && cell.getMessageObject() == source) select.accept(cell);
        });
    }

    /** Insert before a selected draft range, retaining the range and its direction. */
    public static void insertQuote(ChatActivityEnterView composer, String body) {
        var field = composer.getEditField();
        int start = field.getSelectionStart(), end = field.getSelectionEnd();
        int cursor = Math.max(0, Math.min(start, end));
        String quote = (cursor == 0 ? "" : "\n\n") + body + "\n\n";
        composer.replaceWithText(cursor, 0, quote, true);
        if (start >= 0 && end >= 0 && start != end && Math.max(start, end) + quote.length() <= field.length()) {
            field.setSelection(start + quote.length(), end + quote.length());
        }
    }

    /** Start with reachable handles. The toolbar's Select All still covers the entire post. */
    public void selectVisibleText(ChatMessageCell cell) {
        if (parentView == null || cell.getParent() != parentView || !hasText(cell.getMessageObject())) return;
        RichMessageLayout rich = cell.getMessageObject().richLayout;
        int top = getParentTopPadding() - Math.round(cell.getY()) - cell.getTextY();
        int bottom = top + parentView.getHeight() - getParentTopPadding() - getParentBottomPadding()
                - AndroidUtilities.dp(24);
        int start = -1, end = -1;
        for (int i = 0; i < rich.textBlocks.size(); i++) {
            var block = rich.textBlocks.get(i);
            var layout = block.getLayout();
            int y = (int) block.getY();
            if (y >= bottom || y + layout.getHeight() <= top) continue;
            int first = layout.getLineForVertical(top - y);
            int last = layout.getLineForVertical(bottom - y);
            if (y + layout.getLineTop(first) < top) first++;
            if (y + layout.getLineBottom(last) > bottom) last--;
            if (first > last) continue;
            int offset = rich.textBlockCharOffsets.get(i);
            if (start < 0) start = offset + layout.getLineStart(first);
            end = offset + layout.getLineVisibleEnd(last);
        }
        if (start < 0 || end <= start) return;
        select(cell, start, end);
        cell.invalidate();
    }

    @Override protected boolean onCopyOverride() {
        if (getSelectedCell() == null || getSelectedCell().getMessageObject() == null) return true;
        CharSequence text = getText(getSelectedCell(), false);
        if (text == null || selectionStart < 0 || selectionStart >= selectionEnd || selectionEnd > text.length()) return true;
        RichMessageLayout rich = isRich ? getSelectedCell().getMessageObject().richLayout : null;
        copySelection(owner, text.subSequence(selectionStart, selectionEnd).toString(),
                rich != null && text == rich.joinedText ? rich : null, selectionStart, selectionEnd);
        return true; // handled even on failure: never retry the write through Telegram's fallback
    }

    static void copySelection(BaseFragment owner, String plain, RichMessageLayout rich, int start, int end) {
        if (owner.isFinished || owner.getParentActivity() == null || plain.isEmpty()) return;
        // A String also prevents addToClipboard from silently re-serializing spans on plain fallback.
        if (AndroidUtilities.addToClipboard(plain, selectionHtml(rich, plain, start, end))) {
            BulletinFactory.of(owner).createCopyBulletin("已复制").show();
        }
    }

    private static String selectionHtml(RichMessageLayout rich, String plain, int start, int end) {
        if (rich == null || start < 0 || end > rich.joinedText.length() || end - start != plain.length()
                || !plain.contentEquals(rich.joinedText.subSequence(start, end))) return null;
        try {
            for (int i = 0; i < rich.textBlocks.size(); i++) {
                int offset = rich.textBlockCharOffsets.get(i);
                if (offset >= end) break;
                CharSequence text = rich.textBlocks.get(i).getLayout().getText();
                if (offset + text.length() <= start) continue;
                RichMessageLayout.RichBlock block = rich.blocks.get(rich.textBlockBlockIndex.get(i));
                // Telegram exports the *whole* table for even a one-character intersection.
                if (!block.currVisible || block instanceof RichMessageLayout.RichTableBlock) return null;
                if (text instanceof Spanned spans) {
                    int from = Math.max(0, start - offset), to = Math.min(text.length(), end - offset);
                    // Inline buttons can carry separate copy text; a clipped link can disclose its full URL.
                    if (spans.getSpans(from, to, ReplacementSpan.class).length != 0) return null;
                    for (URLSpan url : spans.getSpans(from, to, URLSpan.class)) {
                        if (spans.getSpanStart(url) < from || spans.getSpanEnd(url) > to) return null;
                    }
                }
            }
            String html = rich.getSelectionHtml(start, end);
            // Android pastes the closing paragraph as two newlines, even for a single word.
            if (html != null && html.startsWith("<p>") && html.endsWith("</p>")) {
                String inline = html.substring(3, html.length() - 4).replace("</p><p>", "<br>");
                if (!inline.contains("</p>")) return inline;
            }
            return html;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /** The menu owns the hint until dismissal begins, including scroll and outside taps. */
    public static void showMenuHint(BaseFragment owner, int bottomInset) {
        if (!(owner.getFragmentView() instanceof FrameLayout host)) return;
        SharedPreferences prefs = host.getContext().getSharedPreferences("nativedo_settings", 0);
        if (prefs.getBoolean("selection_hint_shown", false)) return;
        for (int i = host.getChildCount() - 1; i >= 0; i--) {
            if (!(host.getChildAt(i) instanceof MenuDimLayer layer) || !layer.isAttachedToWindow()) continue;
            if (!layer.getHasHintSpace()) return;
            TextSelectionHint hint = new TextSelectionHint(host.getContext(), owner.getResourceProvider());
            layer.setSelectionHint(hint);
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
