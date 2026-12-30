// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.baba983.nativedo.topic;

import android.media.MediaExtractor;
import android.media.MediaFormat;

import org.telegram.messenger.MediaController;
import org.telegram.messenger.VideoEditedInfo;
import org.telegram.messenger.video.MediaCodecVideoConvertor;

import java.io.File;
import java.io.IOException;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

import io.github.baba983.nativedo.hooks.NativeDoHooks;

/** MediaController's codec path without its message queue, account or upload notifications. */
final class LocalVideoExport {
    static void write(MediaController.PhotoEntry entry, File output, BooleanSupplier cancelled, IntConsumer progress) throws IOException {
        VideoEditedInfo info = entry.editedInfo;
        if (info == null || entry.path == null || info.originalPath == null
                || !new File(entry.path).getCanonicalFile().equals(new File(info.originalPath).getCanonicalFile())
                || entry.coverPath != null || (entry.isMuted && !info.muted)
                || ((entry.isCropped || entry.cropState != null && !entry.cropState.isEmpty()) && info.cropState == null)
                || ((entry.isFiltered || entry.savedFilterState != null) && info.filterState == null)
                || ((entry.isPainted || entry.paintPath != null || entry.croppedPaintPath != null) && info.paintPath == null)
                || (info.paintPath != null && !new File(info.paintPath).isFile())
                || (info.blurPath != null && !new File(info.blurPath).isFile())
                || ((entry.mediaEntities != null && !entry.mediaEntities.isEmpty()
                    || entry.croppedMediaEntities != null && !entry.croppedMediaEntities.isEmpty())
                    && (info.mediaEntities == null || info.mediaEntities.isEmpty()))
                || (info.start > 0 && info.startTime <= 0) || (info.end > 0 && info.end < 1 && info.endTime <= 0)
                || info.resultWidth <= 0 || info.resultHeight <= 0 || info.isPhoto || info.isSticker
                || info.messagePath != null || info.messageVideoMaskPath != null || info.backgroundPath != null
                || !info.mixedSoundInfos.isEmpty() || cancelled.getAsBoolean()) throw new IOException();

        long end = info.endTime > 0 ? info.endTime : info.originalDuration;
        long duration = end - Math.max(0, info.startTime);
        if (duration <= 0 || end > info.originalDuration) throw new IOException();
        boolean swap = info.rotationValue == 90 || info.rotationValue == 270;
        var listener = new NativeDoHooks.LocalVideoListener() {
            int last;
            @Override public boolean checkConversionCanceled() { return cancelled.getAsBoolean(); }
            @Override public void didWriteData(long size, float fraction) {
                int percent = Math.min(99, (int) (fraction * 100));
                if (percent > last) progress.accept(last = percent);
            }
        };
        // Force decoding for a trim: copying tracks can include frames before the cut's keyframe.
        var params = MediaCodecVideoConvertor.ConvertVideoParams.of(entry.path, output, info.videoOffset,
                info.rotationValue, false, info.originalWidth, info.originalHeight,
                swap ? info.resultHeight : info.resultWidth, swap ? info.resultWidth : info.resultHeight,
                info.framerate <= 0 ? 25 : Math.min(59, info.framerate), info.bitrate, info.originalBitrate,
                info.startTime, info.endTime, -1, true, duration, listener, info);
        // Upstream returns true for an error. A failed mux can still leave a nonempty file.
        if (new MediaCodecVideoConvertor().convertVideo(params) || cancelled.getAsBoolean()) throw new IOException();
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(output.getAbsolutePath());
            int track = MediaController.findTrack(extractor, false);
            if (track < 0 || (info.muted && MediaController.findTrack(extractor, true) >= 0)) throw new IOException();
            extractor.selectTrack(track);
            long actual = extractor.getTrackFormat(track).getLong(MediaFormat.KEY_DURATION);
            if (extractor.getSampleTime() < 0 || actual <= 0 || Math.abs(actual - duration) > 250_000) throw new IOException();
        } finally {
            extractor.release();
        }
    }
}
