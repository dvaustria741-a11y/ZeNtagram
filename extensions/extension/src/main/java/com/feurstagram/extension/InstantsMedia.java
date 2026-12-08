package com.feurstagram.extension;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Remembers the last full-size images Instagram downloaded from its image servers while an
 * Instants screen was open, so {@link InstantsSaver} can save the original file instead of a
 * screen capture.
 *
 * <p>Found in the probe file of 2026-12-02: no API response lists other people's instants, but
 * their pictures arrive through the same network hook as every other image, as plain
 * {@code fbcdn.net} responses with HTTP 200. So the response bodies are copied here as they
 * pass, unchanged and without touching the request. Thumbnails and avatars are skipped by
 * size. Which of the kept images belongs to the instant on screen is not known, so the saver
 * shows them and lets the user choose.
 *
 * <p>Images are kept in the app's cache directory, at most {@link #MAX_ITEMS}, newest first,
 * and are cleared by Android whenever it needs the space.
 */
final class InstantsMedia {

    /** One kept image. */
    static final class Item {
        final File file;
        final String extension;
        final long capturedAt;

        Item(File file, String extension, long capturedAt) {
            this.file = file;
            this.extension = extension;
            this.capturedAt = capturedAt;
        }

        String mime() {
            return InstantsMedia.mime(extension);
        }
    }

    private static final int MAX_ITEMS = 12;
    private static final int MIN_BYTES = 30_000;
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final int MAX_SEEN = 300;
    static final String DIRECTORY = "feurstagram-instants";

    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "feurstagram-instants-media");
        t.setDaemon(true);
        return t;
    });

    private static final Object LOCK = new Object();
    private static final LinkedList<Item> ITEMS = new LinkedList<>();
    private static final Set<String> SEEN = new HashSet<>();
    private static int counter;

    private InstantsMedia() {}

    /** Whether the response to {@code uri} should be copied for {@link #add}. Called per response. */
    static boolean wants(URI uri, int status) {
        if (status != 200 || uri == null || !InstantsGallery.isInstantsOpen()) return false;
        if (!isImageServer(uri.getHost()) || extension(uri.getPath()) == null) return false;
        synchronized (LOCK) {
            return !SEEN.contains(uri.getPath());
        }
    }

    static int bodyLimit() {
        return MAX_BYTES;
    }

    /** Keeps one finished response if it is big enough to be a full-size picture. Never throws. */
    static void add(URI uri, byte[] body) {
        try {
            if (uri == null || body == null || !looksFullSize(body.length)) return;
            String extension = extension(uri.getPath());
            Context context = Config.getAppContext();
            if (extension == null || context == null) return;
            synchronized (LOCK) {
                if (!SEEN.add(uri.getPath())) return;
                if (SEEN.size() > MAX_SEEN) SEEN.clear();
            }
            WRITER.execute(() -> store(context, body, extension));
        } catch (Throwable ignored) {
            // keeping pictures must never touch the response
        }
    }

    /** One video address Instagram's player asked for while an Instants screen was open. */
    static final class VideoSource {
        final String url;
        final long notedAt;

        VideoSource(String url, long notedAt) {
            this.url = url;
            this.notedAt = notedAt;
        }
    }

    private static final int MAX_VIDEOS = 8;
    private static final LinkedList<VideoSource> VIDEOS = new LinkedList<>();

    /**
     * Notes the address of a video request. The body is not copied: the player reads videos in
     * ranges, so the saver downloads the whole file itself later. Never throws.
     */
    static void noteVideo(URI uri, int status) {
        try {
            if ((status != 200 && status != 206) || uri == null || !InstantsGallery.isInstantsOpen()) return;
            if (!isVideoServer(uri.getHost()) || !isVideoPath(uri.getPath())) return;
            String url = withoutRange(uri.toString());
            String key = uri.getPath();
            synchronized (LOCK) {
                for (int i = 0; i < VIDEOS.size(); i++) {
                    if (key.equals(pathOf(VIDEOS.get(i).url))) {
                        VIDEOS.remove(i);
                        break;
                    }
                }
                VIDEOS.addFirst(new VideoSource(url, System.currentTimeMillis()));
                while (VIDEOS.size() > MAX_VIDEOS) VIDEOS.removeLast();
            }
            android.util.Log.i("InstantsMedia", "video noted host=" + uri.getHost() + " path=" + key);
        } catch (Throwable ignored) {
            // noting videos must never touch the response
        }
    }

    /** The noted video addresses, newest first. */
    static List<VideoSource> recentVideos() {
        synchronized (LOCK) {
            return new ArrayList<>(VIDEOS);
        }
    }

    /** The kept images, newest first. */
    static List<Item> recent() {
        synchronized (LOCK) {
            return new ArrayList<>(ITEMS);
        }
    }

    private static void store(Context context, byte[] body, String extension) {
        File directory = new File(context.getCacheDir(), DIRECTORY);
        if (!directory.isDirectory() && !directory.mkdirs()) return;
        long now = System.currentTimeMillis();
        int n;
        synchronized (LOCK) {
            n = counter++;
        }
        File file = new File(directory, now + "-" + n + "." + extension);
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(body);
        } catch (IOException e) {
            file.delete();
            return;
        }
        synchronized (LOCK) {
            ITEMS.addFirst(new Item(file, extension, now));
            while (ITEMS.size() > MAX_ITEMS) ITEMS.removeLast().file.delete();
        }
    }

    // -------------------------------------------------------------------------
    // Pure helpers
    // -------------------------------------------------------------------------

    /** Instagram's image servers: {@code *.fbcdn.net}. */
    static boolean isImageServer(String host) {
        return host != null && host.endsWith(".fbcdn.net");
    }

    /** Hosts that serve Instagram videos: the picture servers and {@code *.cdninstagram.com}. Unverified for Instants. */
    static boolean isVideoServer(String host) {
        return host != null && (host.endsWith(".fbcdn.net") || host.endsWith(".cdninstagram.com"));
    }

    static boolean isVideoPath(String path) {
        return path != null && path.toLowerCase(Locale.ROOT).endsWith(".mp4");
    }

    /** Drops the byte-range query parameters so the whole file is requested. Pure. */
    static String withoutRange(String url) {
        int q = url.indexOf('?');
        if (q < 0) return url;
        StringBuilder out = new StringBuilder(url.substring(0, q));
        char separator = '?';
        for (String part : url.substring(q + 1).split("&")) {
            if (part.isEmpty()) continue;
            String name = part.contains("=") ? part.substring(0, part.indexOf('=')) : part;
            if (name.equals("bytestart") || name.equals("byteend")) continue;
            out.append(separator).append(part);
            separator = '&';
        }
        return out.toString();
    }

    private static String pathOf(String url) {
        try {
            return URI.create(url).getPath();
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    /** The file extension of a CDN path when it is a picture type, else null. */
    static String extension(String path) {
        if (path == null) return null;
        int dot = path.lastIndexOf('.');
        if (dot < 0 || dot < path.lastIndexOf('/')) return null;
        String extension = path.substring(dot + 1).toLowerCase(Locale.ROOT);
        switch (extension) {
            case "jpg":
            case "jpeg":
            case "webp":
            case "png":
                return extension;
            default:
                return null;
        }
    }

    static String mime(String extension) {
        switch (extension) {
            case "png":
                return "image/png";
            case "webp":
                return "image/webp";
            default:
                return "image/jpeg";
        }
    }

    /**
     * Size gate. In the probe file, avatars and small thumbnails were mostly under 25 KB and the
     * full-size pictures 130 to 160 KB. The limit is a guess and may need tuning.
     */
    static boolean looksFullSize(int bytes) {
        return bytes >= MIN_BYTES && bytes <= MAX_BYTES;
    }
}
