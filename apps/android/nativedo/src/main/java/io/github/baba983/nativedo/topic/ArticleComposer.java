package io.github.baba983.nativedo.topic;

import android.app.Activity;

import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.ChatActivityEnterView;
import org.telegram.ui.Components.SizeNotifierFrameLayout;

import io.github.baba983.nativedo.hooks.NativeDoHooks;

/** Post bodies use the original three-line affordance. Chat channels have no article destination. */
class ArticleComposer extends ChatActivityEnterView implements NativeDoHooks.ArticleComposer {
    private final Runnable expand;

    ArticleComposer(Activity activity, SizeNotifierFrameLayout parent, Theme.ResourcesProvider resources,
            Runnable expand) {
        super(activity, parent, null, true, resources);
        this.expand = expand;
    }

    @Override
    public void openRichEditor() {
        expand.run();
    }

    @Override
    public void openRichEditorWithHtml(CharSequence before, String html, CharSequence after) {
        DiscourseRichText.pasteHtml(getEditField(), html);
    }
}
