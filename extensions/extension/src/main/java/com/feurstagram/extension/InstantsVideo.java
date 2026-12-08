package com.feurstagram.extension;

import android.content.ContentResolver;
import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaMuxer;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;

/**
 * Gallery video for the Instants camera. A picked video is copied to the app cache (audio kept, or
 * remuxed without its audio track when muting) and armed. The next time Instagram builds its
 * recorded-video job, {@link #takePending} hands it that file instead of the one the camera just
 * recorded, so Instagram's own compose and upload path processes it exactly like a recording. The
 * user starts that job by holding the shutter, for any length of time.
 *
 * <p>No length limit is applied here. Whether Instagram's compose step or the server rejects long or
 * large videos was not verified.
 */
final class InstantsVideo {

    static final String KEY_MUTE = "instants_video_mute";
    static final String KEY_UNMUTED_VIEWER = "instants_unmuted_viewer";

    /** Instagram creates the Instants video player muted. This is false when the setting asks for sound. */
    static boolean viewerStartsMuted(boolean stock) {
        try {
            return stock && !Config.getBlocked(KEY_UNMUTED_VIEWER, true);
        } catch (Throwable t) {
            return stock;
        }
    }

    private static final Object LOCK = new Object();
    private static File pending;

    private InstantsVideo() {}

    static boolean muteEnabled() {
        try {
            return Config.getBlocked(KEY_MUTE, false);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Injected by the patch at the start of the recorded-video job's constructor. Returns the armed
     * gallery video once, else the recorded file untouched.
     */
    static File takePending(File recorded) {
        File armed;
        synchronized (LOCK) {
            armed = pending;
            pending = null;
        }
        boolean used = armed != null && armed.isFile() && armed.length() > 0;
        swapped = used;
        return used ? armed : recorded;
    }

    private static volatile boolean swapped;

    /**
     * The composition shifts the crop by this camera-preview offset. A gallery video was never shown in the
     * preview, so it gets 0, which is a plain centred crop; a camera recording keeps its own offset.
     */
    static Float cropOffset(Float stock) {
        if (!swapped) return stock;
        swapped = false;
        return 0f;
    }

    static boolean hasPending() {
        synchronized (LOCK) {
            return pending != null;
        }
    }

    static void discard() {
        File old;
        synchronized (LOCK) {
            old = pending;
            pending = null;
        }
        if (old != null) old.delete();
    }

    static void arm(File file) {
        File old;
        synchronized (LOCK) {
            old = pending;
            pending = file;
        }
        if (old != null && !old.equals(file)) old.delete();
        InstantsGallery.clearPhoto();
    }

    /**
     * Copies the picked video into the cache, without its audio when {@code mute} is set. Blocking,
     * call off the main thread. Returns null if the file has no readable video track.
     */
    static File prepare(Context context, Uri uri, boolean mute) throws IOException {
        File dir = new File(context.getCacheDir(), "instants_video");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cache directory");
        File[] stale = dir.listFiles();
        if (stale != null) for (File f : stale) f.delete();
        File copy = new File(dir, "gallery_" + System.currentTimeMillis() + ".mp4");
        ContentResolver resolver = context.getContentResolver();
        try (InputStream in = resolver.openInputStream(uri); OutputStream out = new FileOutputStream(copy)) {
            if (in == null) throw new IOException("cannot open the video");
            byte[] buffer = new byte[256 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        }
        if (!hasVideoTrack(copy)) {
            copy.delete();
            return null;
        }
        if (!mute) return copy;
        File silent = new File(dir, "gallery_silent_" + System.currentTimeMillis() + ".mp4");
        try {
            remuxVideoOnly(copy, silent);
        } catch (IOException | RuntimeException e) {
            silent.delete();
            copy.delete();
            throw new IOException("could not remove the audio: " + e.getClass().getSimpleName(), e);
        }
        copy.delete();
        return silent;
    }

    /** True if the file has at least one audio track. */
    static boolean hasAudioTrack(File file) {
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(file.getPath());
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                String mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) return true;
            }
            return false;
        } catch (IOException | RuntimeException e) {
            return false;
        } finally {
            extractor.release();
        }
    }

    private static boolean hasVideoTrack(File file) {
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(file.getPath());
            return videoTrackIndex(extractor) >= 0;
        } catch (IOException | RuntimeException e) {
            return false;
        } finally {
            extractor.release();
        }
    }

    private static int videoTrackIndex(MediaExtractor extractor) {
        for (int i = 0; i < extractor.getTrackCount(); i++) {
            String mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
            if (isVideoMime(mime)) return i;
        }
        return -1;
    }

    static boolean isVideoMime(String mime) {
        return mime != null && mime.startsWith("video/");
    }

    /** Copies the first video track sample by sample, without re-encoding, keeping the rotation. */
    private static void remuxVideoOnly(File source, File target) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        MediaMuxer muxer = null;
        boolean started = false;
        try {
            extractor.setDataSource(source.getPath());
            int track = videoTrackIndex(extractor);
            if (track < 0) throw new IOException("no video track");
            MediaFormat format = extractor.getTrackFormat(track);
            muxer = new MediaMuxer(target.getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int rotation = readRotation(source);
            if (rotation == 90 || rotation == 180 || rotation == 270) muxer.setOrientationHint(rotation);
            int outTrack = muxer.addTrack(format);
            extractor.selectTrack(track);
            muxer.start();
            started = true;
            int capacity = format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)
                    ? Math.max(format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE), 1 << 20) : 4 << 20;
            ByteBuffer buffer = ByteBuffer.allocate(capacity);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            while (true) {
                buffer.clear();
                int size = extractor.readSampleData(buffer, 0);
                if (size < 0) break;
                info.offset = 0;
                info.size = size;
                info.presentationTimeUs = extractor.getSampleTime();
                info.flags = (extractor.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                        ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                muxer.writeSampleData(outTrack, buffer, info);
                extractor.advance();
            }
        } finally {
            extractor.release();
            if (muxer != null) {
                try {
                    if (started) muxer.stop();
                } catch (RuntimeException ignored) {
                }
                muxer.release();
            }
        }
    }

    private static int readRotation(File file) {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(file.getPath());
            return parseRotation(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION));
        } catch (RuntimeException e) {
            return 0;
        } finally {
            try {
                retriever.release();
            } catch (Exception ignored) {
            }
        }
    }

    /** Rotation in degrees from the metadata string; anything unreadable is 0. */
    static int parseRotation(String value) {
        if (value == null) return 0;
        try {
            int degrees = Integer.parseInt(value.trim());
            return ((degrees % 360) + 360) % 360;
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
