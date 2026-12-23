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
        /** The upload is on its way; the entry that opened the picker should show it. */
        void onUploadStarted();

        /** The site accepted the file; this is the Markdown to put in the field. */
        void onUploaded(String markup);

        /** The file could not be read or the site refused it; the field is untouched. */
        void onUploadFailed(Throwable error);
    }

    private DiscourseAttachmentUpload() {
    }

    /**
     * Preserve selection order; a rejected file stops the batch without losing earlier inserts.
     * [releasePermission] returns a keyboard's read grant once the first file, its only one, is copied.
     */
    public static void upload(@NonNull Context context, @NonNull AppContainer container,
            java.util.List<Uri> uris, @Nullable Runnable releasePermission, @NonNull Sink sink) {
        final int generation = container.getSessionCoordinator().currentRequestContext().getGeneration();
        final var owner = container.getSessionStore().snapshot();
        java.util.Iterator<Uri> remaining = new java.util.ArrayList<>(uris).iterator();
        Sink sequential = new Sink() {
            @Override
            public void onUploadStarted() {
                sink.onUploadStarted();
            }

            @Override
            public void onUploaded(String markup) {
                var current = container.getSessionStore().snapshot();
                if (generation != container.getSessionCoordinator().currentRequestContext().getGeneration()
                        || !java.util.Objects.equals(owner == null ? null : owner.getUsername(),
                                current == null ? null : current.getUsername())) {
                    sink.onUploadFailed(new java.io.IOException("登录状态已改变，请重新选择附件"));
                    return;
                }
                sink.onUploaded(markup);
                if (remaining.hasNext()) upload(context, container, remaining.next(), null, this);
            }

            @Override
            public void onUploadFailed(Throwable error) {
                sink.onUploadFailed(error);
            }
        };
        if (remaining.hasNext()) upload(context, container, remaining.next(), releasePermission, sequential);
    }

    /**
     * Uploads [uri] for [container]'s session and reports the result to [sink]. A URI whose bytes
     * cannot be read fails before any request, so a missing file never reaches the site.
     */
    private static void upload(Context context, AppContainer container, Uri uri,
            Runnable releasePermission, Sink sink) {
        sink.onUploadStarted();
        ChatLoader.INSTANCE.stageAttachment(container, context, uri, releasePermission, picked -> {
            // The copy exists only for this request; a retry picks the file again.
            DiscourseLoader.INSTANCE.uploadReplyMedia(container, picked, markup -> {
                picked.getFile().delete();
                sink.onUploaded(markup);
                return kotlin.Unit.INSTANCE;
            }, error -> {
                picked.getFile().delete();
                sink.onUploadFailed(error);
                return kotlin.Unit.INSTANCE;
            });
            return kotlin.Unit.INSTANCE;
        }, error -> {
            sink.onUploadFailed(error);
            return kotlin.Unit.INSTANCE;
        });
    }
}
