package io.github.baba983.nativedo.topic;

import android.content.Context;
import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import io.github.baba983.nativedo.chat.ChatLoader;
import io.github.baba983.nativedo.core.di.AppContainer;

/**
 * The one real URI-to-markup upload path, shared by every composer that can attach a file.
 *
 * <p>A reply, a new topic and a private message all attach the same way: a local file is read,
 * uploaded to the site with the session's own credentials, and the answer becomes the Markdown the
 * site's composer would have written. Only the field it lands in differs. This class is that path
 * with no screen attached, so a host can hand it any URI - the system picker's result, or a
 * FileProvider URI a recorder wrote itself - without going through an Activity result.</p>
 *
 * <p>{@link ChatLoader#stageAttachment} copies the file off the screen's thread, as it does for a
 * chat message, and {@link DiscourseLoader#uploadReplyMedia} uploads the copy and builds the markup
 * from the site's answer; a site that refuses the upload reports the failure here rather than
 * pretending it landed.</p>
 */
public final class DiscourseAttachmentUpload {

    /** What the host screen does as the upload starts, lands, or fails. */
    public interface Sink {
        /** A closed composer cannot take a result or start the next file. */
        boolean isActive();

        /** One busy interval for the entire selection, including local copies. */
        void onUploadingChanged(boolean uploading);

        /** The site accepted the file; this is the Markdown to put in the field. */
        void onUploaded(String markup);

        /** The file could not be read or the site refused it; the field is untouched. */
        void onUploadFailed(Throwable error);
    }

    private DiscourseAttachmentUpload() {
    }

    /**
     * Preserve selection order; a rejected file stops the batch without losing earlier inserts.
     * A single keyboard grant ends after copying. A multi-file export owns all its files until finish.
     */
    static void upload(@NonNull Context context, @NonNull AppContainer container,
            java.util.List<Uri> uris, @Nullable Runnable releasePermission,
            DiscourseComposerDelegate.UploadProgress progress, @NonNull Sink sink) {
        final int generation = container.getSessionCoordinator().currentRequestContext().getGeneration();
        final var owner = container.getSessionStore().snapshot();
        final var files = new java.util.ArrayList<>(uris);
        class Batch {
            int index;
            boolean finished;
            kotlinx.coroutines.Job request;

            // Invalidate first: cancelling Retrofit may synchronously deliver a failure. A provider
            // copy already in progress still owns its read grant and must discard its own result.
            void finish(Throwable error) {
                if (finished) return;
                finished = true;
                if (request != null) request.cancel(null);
                if (files.size() > 1 && releasePermission != null) releasePermission.run();
                progress.bind(null);
                if (!sink.isActive()) return;
                sink.onUploadingChanged(false);
                if (error != null) sink.onUploadFailed(error);
            }

            // The account can change during a local copy as well as during the HTTP request.
            boolean stillOwned() {
                if (finished) return false;
                if (!sink.isActive()) {
                    finish(null);
                    return false;
                }
                var current = container.getSessionStore().snapshot();
                if (generation != container.getSessionCoordinator().currentRequestContext().getGeneration()
                        || !java.util.Objects.equals(owner == null ? null : owner.getUsername(),
                                current == null ? null : current.getUsername())) {
                    finish(new java.io.IOException("登录状态已改变，请重新选择附件"));
                    return false;
                }
                return true;
            }

            void next(Runnable grant) {
                Uri uri = files.get(index++);
                int current = index;
                progress.report(current, files.size(), 0f);
                request = ChatLoader.INSTANCE.stageAttachment(container, context, uri, grant, picked -> {
                    request = null;
                    if (!stillOwned()) {
                        picked.discard();
                        return kotlin.Unit.INSTANCE;
                    }
                    request = DiscourseLoader.INSTANCE.uploadReplyMedia(container, picked, markup -> {
                        request = null;
                        picked.discard();
                        if (stillOwned()) {
                            sink.onUploaded(markup);
                            if (index < files.size() && stillOwned()) next(null);
                            else finish(null);
                        }
                        return kotlin.Unit.INSTANCE;
                    }, error -> {
                        request = null;
                        picked.discard();
                        finish(error);
                        return kotlin.Unit.INSTANCE;
                    }, fraction -> {
                        if (current == index && stillOwned()) progress.report(current, files.size(), fraction);
                        return kotlin.Unit.INSTANCE;
                    });
                    return kotlin.Unit.INSTANCE;
                }, error -> {
                    request = null;
                    finish(error);
                    return kotlin.Unit.INSTANCE;
                });
            }
        }
        if (!files.isEmpty()) {
            Batch batch = new Batch();
            progress.bind(() -> batch.finish(null));
            sink.onUploadingChanged(true);
            batch.next(files.size() == 1 ? releasePermission : null);
        }
    }
}
