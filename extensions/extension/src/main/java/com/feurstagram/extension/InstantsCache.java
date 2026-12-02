package com.feurstagram.extension;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Looks in the app's own data directories for recently written picture files, as candidates
 * for the instant on screen when its picture was not seen on the network (Instagram shows
 * pictures it already has on disk without downloading them again, which {@link InstantsMedia}
 * cannot see).
 *
 * <p>Instagram's image cache layout is not known here (the probe file of 2026-12-03 showed no
 * pictures under the cache or external cache folders), so nothing is assumed about names or
 * folders: every file in the data directories that is big enough and whose first bytes say
 * JPEG, PNG or WebP is a candidate, newest first, and {@link InstantsMatcher} decides which
 * one is on screen. The files are only read, never changed.
 */
final class InstantsCache {

    private static final int MAX_DEPTH = 8;
    private static final int MAX_VISITED = 30_000;
    private static final int MAX_ACCEPTED = 60;
    private static final long MAX_AGE_MS = 14L * 24 * 60 * 60 * 1000;
    private static final int MAX_LAYOUT_LINES = 300;
    private static final int LAYOUT_DEPTH = 3;
    /** Folders that hold code, settings or databases, never pictures worth saving. */
    private static final java.util.Set<String> SKIPPED = new java.util.HashSet<>(java.util.Arrays.asList(
            "databases", "shared_prefs", "lib", "code_cache"));

    private InstantsCache() {}

    /** Recent picture files from the data directories, newest first. Off the main thread. */
    static List<InstantsMedia.Item> scan(Context context) {
        List<File> files = new ArrayList<>();
        long now = System.currentTimeMillis();
        int[] visited = {0};
        for (File root : roots(context)) {
            collect(root, 0, now, files, visited);
        }
        Collections.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));

        List<InstantsMedia.Item> found = new ArrayList<>();
        for (File file : files) {
            if (found.size() >= MAX_ACCEPTED) break;
            String extension = extensionOf(file);
            if (extension != null) found.add(new InstantsMedia.Item(file, extension, file.lastModified()));
        }
        return found;
    }

    /**
     * Where the big files are: directory paths (relative to the app's directories), how many
     * files and how many big ones they hold. Names of directories only, no file names or content.
     */
    static String layout(Context context) {
        StringBuilder out = new StringBuilder();
        for (File root : roots(context)) {
            if (root == null) continue;
            out.append(label(context, root)).append('\n');
            ArrayDeque<File> queue = new ArrayDeque<>();
            queue.add(root);
            int[] lines = {0};
            while (!queue.isEmpty() && lines[0] < MAX_LAYOUT_LINES) {
                File dir = queue.poll();
                File[] children = dir.listFiles();
                if (children == null) continue;
                int files = 0, big = 0;
                long newest = 0;
                List<File> subdirs = new ArrayList<>();
                for (File child : children) {
                    if (child.isDirectory()) {
                        subdirs.add(child);
                    } else {
                        files++;
                        if (InstantsMedia.looksFullSize((int) Math.min(child.length(), Integer.MAX_VALUE))) big++;
                        newest = Math.max(newest, child.lastModified());
                    }
                }
                String path = dir.equals(root) ? "." : dir.getAbsolutePath().substring(root.getAbsolutePath().length());
                path = path.replaceAll("[0-9]{5,}", "<id>");
                out.append("  ").append(path).append(": files=").append(files).append(" big=").append(big)
                        .append(" newest_min_ago=")
                        .append(newest == 0 ? "-" : String.valueOf((System.currentTimeMillis() - newest) / 60_000L))
                        .append(" subdirs=").append(subdirs.size()).append('\n');
                lines[0]++;
                if (relativeDepth(root, dir) < LAYOUT_DEPTH) queue.addAll(subdirs);
            }
        }
        return out.toString();
    }

    private static List<File> roots(Context context) {
        List<File> roots = new ArrayList<>();
        File data = context.getDataDir();
        if (data != null) roots.add(data);
        File external = context.getExternalCacheDir();
        if (external != null) roots.add(external);
        return roots;
    }

    private static String label(Context context, File root) {
        return root.equals(context.getDataDir()) ? "dataDir (cache, files, app_*, no_backup and the rest)"
                : "externalCacheDir";
    }

    private static int relativeDepth(File root, File dir) {
        int depth = 0;
        for (File f = dir; f != null && !f.equals(root); f = f.getParentFile()) depth++;
        return depth;
    }

    private static void collect(File dir, int depth, long now, List<File> out, int[] visited) {
        if (depth > MAX_DEPTH || visited[0] > MAX_VISITED) return;
        if (dir.getName().equals(InstantsMedia.DIRECTORY) || SKIPPED.contains(dir.getName())) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (++visited[0] > MAX_VISITED) return;
            if (child.isDirectory()) {
                collect(child, depth + 1, now, out, visited);
            } else if (InstantsMedia.looksFullSize((int) Math.min(child.length(), Integer.MAX_VALUE))
                    && now - child.lastModified() <= MAX_AGE_MS) {
                out.add(child);
            }
        }
    }

    private static String extensionOf(File file) {
        byte[] head = new byte[12];
        try (InputStream in = new FileInputStream(file)) {
            int read = 0;
            while (read < head.length) {
                int n = in.read(head, read, head.length - read);
                if (n < 0) break;
                read += n;
            }
            if (read < head.length) return null;
        } catch (IOException e) {
            return null;
        }
        return extension(head);
    }

    /** The picture type named by the first 12 bytes of a file (jpg, png, webp), else null. Pure. */
    static String extension(byte[] head) {
        if (head == null || head.length < 12) return null;
        if ((head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xD8 && (head[2] & 0xFF) == 0xFF) return "jpg";
        if ((head[0] & 0xFF) == 0x89 && head[1] == 'P' && head[2] == 'N' && head[3] == 'G') return "png";
        String riff = new String(head, 0, 4, java.nio.charset.StandardCharsets.US_ASCII);
        String webp = new String(head, 8, 4, java.nio.charset.StandardCharsets.US_ASCII);
        if (riff.equals("RIFF") && webp.toUpperCase(Locale.ROOT).equals("WEBP")) return "webp";
        return null;
    }
}
