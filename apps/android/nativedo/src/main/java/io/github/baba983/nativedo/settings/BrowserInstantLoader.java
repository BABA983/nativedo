// SPDX-License-Identifier: GPL-2.0-or-later
// Local-only adaptation of Telegram's WebInstantView.Loader.
package io.github.baba983.nativedo.settings;

import android.app.Activity;
import android.content.Context;
import android.view.View;
import android.webkit.URLUtil;
import android.webkit.WebView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ArticleViewer;
import org.telegram.ui.web.BotWebViewContainer.MyWebView;
import org.telegram.ui.web.WebInstantView;

import java.util.ArrayList;
import java.util.Objects;

import io.github.baba983.nativedo.hooks.NativeDoHooks;

/** One UI-thread attempt per page revision. Never starts or cancels a Telegram request. */
final class BrowserInstantLoader extends WebInstantView.Loader {
    private final ArrayList<Runnable> listeners = new ArrayList<>();
    private Extraction pending;
    private TLRPC.WebPage page;
    private boolean started, cancelled;
    private final Runnable timeout = () -> complete(null);

    BrowserInstantLoader(int account) {
        super(account);
    }

    @Override public void start(MyWebView source) {
        if (!started) retryLocal(source);
    }

    @Override public void retryLocal(MyWebView source) {
        if (cancelled) return;
        started = true;
        release();
        currentUrl = source == null ? null : source.getUrl();
        currentProgress = source == null ? 0 : source.getProgress();
        currentIsLoaded = source != null && source.isPageLoaded();
        Activity activity = source == null ? null : AndroidUtilities.findActivity(source.getContext());
        if (!(URLUtil.isHttpUrl(currentUrl) || URLUtil.isHttpsUrl(currentUrl)) || source.isUrlDangerous()
                || activity == null || activity.isFinishing() || activity.isDestroyed()) {
            notifyListeners();
            return;
        }
        Extraction attempt = pending = new Extraction(activity);
        attempt.url = currentUrl;
        AndroidUtilities.runOnUIThread(timeout, 15_000);
        try {
            // Use the upstream in-memory DOM path. Its archive path shares archive.mht across
            // tabs and leaves a copy of the reader's authenticated page on disk.
            attempt.getHTML(source, true, html -> {
                if (pending != attempt) return;
                if (html == null || activity.isFinishing() || activity.isDestroyed()
                        || !Objects.equals(currentUrl, source.getUrl())) {
                    complete(null);
                    return;
                }
                attempt.readHTML(currentUrl, html, json -> {
                    if (pending != attempt) return;
                    TLRPC.WebPage result = null;
                    if (json != null && json.optJSONArray("content") != null
                            && json.optJSONArray("content").length() > 0
                            && !activity.isFinishing() && !activity.isDestroyed()
                            && Objects.equals(currentUrl, source.getUrl())) {
                        try {
                            result = attempt.parseJSON(currentUrl, json);
                        } catch (Exception ignored) {
                            // Malformed reader output is a normal failure, not a URL to log.
                        }
                    }
                    complete(result);
                });
            });
        } catch (RuntimeException unavailable) {
            if (pending == attempt) complete(null);
        }
    }

    private void complete(TLRPC.WebPage result) {
        Extraction attempt = pending;
        if (attempt == null) return;
        release();
        if (result != null && result.cached_page != null) {
            page = attempt.webpage = result;
            WebInstantView.instants.put(page, attempt);
        }
        notifyListeners();
    }

    @Override public boolean isDone() { return cancelled || started && pending == null; }
    @Override public TLRPC.WebPage getWebPage() { return page; }

    @Override public Runnable listen(Runnable listener) {
        if (!cancelled) listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    private void notifyListeners() {
        for (Runnable listener : new ArrayList<>(listeners)) listener.run();
    }

    @Override public void cancel() {
        if (cancelled) return;
        cancelled = true;
        release();
        listeners.clear();
    }

    @Override public void recycle() { cancel(); }

    private void release() {
        AndroidUtilities.cancelRunOnUIThread(timeout);
        if (pending != null) {
            pending.detach();
            pending = null;
        }
        if (page != null) {
            // Opening Instant View transfers this snapshot to the sheet's history. The sheet
            // recycles it on pop or destruction even if the underlying document reloads first.
            if (ArticleViewer.activeSheets.stream().noneMatch(viewer -> viewer.pagesStack.contains(page))) {
                WebInstantView.recycle(page);
            }
            page = null;
        }
    }

    private static final class Extraction extends WebInstantView implements NativeDoHooks.InstantParser {
        private Activity activity;
        private WebView parser;
        private boolean[] done;

        Extraction(Activity activity) { this.activity = activity; }
        @Override public Context context() { return activity; }

        @Override public void attached(WebView parser, boolean[] done) {
            this.parser = parser;
            this.done = done;
        }

        void detach() {
            activity = null;
            // A normal JS reply already removed both views. On cancellation mark upstream's
            // callback consumed before destroying the parser so a queued reply cannot run twice.
            if (parser != null && parser.getParent() instanceof View) {
                done[0] = true;
                View container = (View) parser.getParent();
                AndroidUtilities.removeFromParent(parser);
                AndroidUtilities.removeFromParent(container);
                parser.destroy();
            }
            parser = null;
        }
    }
}
