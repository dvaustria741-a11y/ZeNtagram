package com.feurstagram.extension;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Instants probe: while on, writes the <em>structure</em> of Instagram's JSON responses to a
 * text file in Downloads, so the response that carries other people's instants (and the key
 * that holds the full-size file) can be found without a debug build or a PC.
 *
 * <p>Only shapes are written: key names, value types, array sizes, the host and first path
 * segments of links, and the names (not values) of their query parameters. Strings, ids,
 * tokens, names and message text are never written. A short allowlist of harmless keys
 * (width, height, type, ...) keeps its value so candidate sizes can be told apart.
 *
 * <p>Each request path is sampled a few times, so the file stays small. It is rewritten as
 * responses arrive and closed when the setting is turned off.
 */
final class InstantsProbe {

    private static final String KEY = "instants_probe";
    private static final int SAMPLES_PER_PATH = 2;
    private static final int SAMPLES_GRAPHQL = 40;
    private static final int MAX_BODY_BYTES = 4 * 1024 * 1024;
    private static final int MAX_DESCRIPTION = 24_000;
    private static final int MAX_FILE = 1_500_000;
    private static final int MAX_INDEX_PATHS = 400;
    private static final int MAX_DEPTH = 14;
    private static final long FLUSH_DELAY_MS = 2_000L;

    private static final Set<String> KEEP_VALUE = new HashSet<>(Arrays.asList(
            "width", "height", "type", "media_type", "product_type", "duration", "mime_type",
            "format", "quality", "has_audio", "video_codec", "is_dash"));
    private static final Pattern SAFE_VALUE = Pattern.compile("[A-Za-z0-9_.:/ -]{1,40}");
    private static final Pattern DIGITS = Pattern.compile("[0-9]{5,}");

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Object LOCK = new Object();
    private static final Object WRITE_LOCK = new Object();

    // Guarded by LOCK
    private static final Map<String, Integer> SAMPLES = new HashMap<>();
    private static final Map<String, Integer> REQUESTS = new java.util.TreeMap<>();
    private static StringBuilder content;
    private static Uri file;
    private static boolean flushScheduled;
    private static boolean truncated;
    private static int session;
    private static String layoutText;
    private static String notesText;
    private static long notesAt;

    private InstantsProbe() {}

    static boolean isEnabled() {
        try {
            return Config.getBlocked(KEY, false);
        } catch (Throwable t) {
            return false;
        }
    }

    /** Whether the response to {@code uri} should be buffered for {@link #record}. Called per response. */
    static boolean wants(URI uri) {
        if (!isEnabled()) {
            end();
            return false;
        }
        if (uri == null || uri.getPath() == null) return false;
        synchronized (LOCK) {
            if (truncated) return false;
            int seen = SAMPLES.containsKey(uri.getPath()) ? SAMPLES.get(uri.getPath()) : 0;
            return seen < (uri.getPath().contains("graphql") ? SAMPLES_GRAPHQL : SAMPLES_PER_PATH);
        }
    }

    static int bodyLimit() {
        return MAX_BODY_BYTES;
    }

    /** Counts one request path, whatever its response turns out to be. Never throws. */
    static void noteRequest(URI uri) {
        try {
            if (uri == null || uri.getPath() == null || !isEnabled()) return;
            synchronized (LOCK) {
                startSession();
                String key = uri.getHost() + " " + cleanPath(uri.getPath());
                if (REQUESTS.size() >= MAX_INDEX_PATHS && !REQUESTS.containsKey(key)) return;
                Integer n = REQUESTS.get(key);
                REQUESTS.put(key, n == null ? 1 : n + 1);
                scheduleFlush();
            }
        } catch (Throwable ignored) {
            // the probe must never touch the request
        }
    }

    /** Adds one finished response. Never throws. */
    static void record(URI uri, int status, byte[] body) {
        try {
            if (uri == null || body == null) return;
            String path = uri.getPath();
            String text = new String(body, StandardCharsets.UTF_8).trim();
            boolean json = text.startsWith("{") || text.startsWith("[");
            synchronized (LOCK) {
                if (truncated) return;
                startSession();
                int seen = SAMPLES.containsKey(path) ? SAMPLES.get(path) : 0;
                SAMPLES.put(path, seen + 1);
                content.append("## ").append(cleanPath(path)).append(" http=").append(status)
                        .append(" bytes=").append(body.length)
                        .append(" query=").append(queryNames(uri.getRawQuery())).append('\n');
                if (!json) {
                    content.append("(not JSON)\n\n");
                } else {
                    String lower = text.length() > 400_000 ? text.substring(0, 400_000).toLowerCase(Locale.ROOT)
                            : text.toLowerCase(Locale.ROOT);
                    if (lower.contains("quicksnap") || lower.contains("instant")) {
                        content.append("(mentions quicksnap or instant)\n");
                    }
                    if (lower.contains("note")) {
                        content.append("(mentions note)\n");
                    }
                    content.append(describe(text)).append('\n');
                }
                if (content.length() > MAX_FILE) {
                    content.append("# file size limit reached, recording stopped\n");
                    truncated = true;
                }
                scheduleFlush();
            }
        } catch (Throwable ignored) {
            // the probe must never touch the response
        }
    }

    // Called with LOCK held.
    private static void startSession() {
        if (content != null) return;
        content = new StringBuilder();
        Context context = Config.getAppContext();
        if (context == null) return;
        final int owner = session;
        new Thread(() -> {
            String text;
            try {
                text = InstantsCache.layout(context);
            } catch (Throwable t) {
                text = "(could not list)\n";
            }
            synchronized (LOCK) {
                if (owner == session) layoutText = text;
            }
        }, "feurstagram-probe-layout").start();
    }

    // Called with LOCK held.
    private static String snapshot() {
        StringBuilder out = new StringBuilder("# Feurstagram Instants probe, ")
                .append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date()))
                .append("\n# Structure only: keys, types, link hosts and query parameter names.\n\n")
                .append("## Request index (every request path seen while the probe was on)\n");
        for (Map.Entry<String, Integer> e : REQUESTS.entrySet()) {
            out.append(e.getValue()).append("  ").append(e.getKey()).append('\n');
        }
        if (layoutText != null) {
            out.append("\n## Cache layout (directories only)\n").append(layoutText);
        }
        if (notesText != null) {
            out.append("\n## Notes database (structure only)\n").append(notesText);
        }
        return out.append('\n').append(content).toString();
    }

    private static void end() {
        synchronized (LOCK) {
            if (content == null) return;
            flush();
            content = null;
            file = null;
            truncated = false;
            session++;
            layoutText = null;
            notesText = null;
            notesAt = 0;
            SAMPLES.clear();
            REQUESTS.clear();
        }
    }

    // Called with LOCK held. At most every 15 seconds, re-reads the notes database in the background.
    private static void refreshNotes() {
        long now = System.currentTimeMillis();
        if (now - notesAt < 15_000L) return;
        notesAt = now;
        Context context = Config.getAppContext();
        if (context == null) return;
        final int owner = session;
        new Thread(() -> {
            String text;
            try {
                text = NotesDbProbe.describe(context);
            } catch (Throwable t) {
                text = "(failed)\n";
            }
            synchronized (LOCK) {
                if (owner != session) return;
                notesText = text;
                scheduleFlush();
            }
        }, "feurstagram-probe-notes").start();
    }

    // Called with LOCK held.
    private static void scheduleFlush() {
        refreshNotes();
        if (flushScheduled) return;
        flushScheduled = true;
        MAIN.postDelayed(() -> {
            synchronized (LOCK) {
                flushScheduled = false;
                flush();
            }
        }, FLUSH_DELAY_MS);
    }

    // Called with LOCK held; the write itself happens off this thread.
    private static void flush() {
        Context context = Config.getAppContext();
        if (context == null || content == null) return;
        if (Build.VERSION.SDK_INT < 29) return;
        final String snapshot = snapshot();
        final Uri existing = file;
        final int owner = session;
        new Thread(() -> write(context, existing, owner, snapshot), "feurstagram-probe").start();
    }

    private static void write(Context context, Uri existing, int owner, String snapshot) {
        synchronized (WRITE_LOCK) {
            try {
                ContentResolver resolver = context.getContentResolver();
                Uri uri = existing;
                boolean created = false;
                if (uri == null) {
                    synchronized (LOCK) {
                        uri = owner == session ? file : null;
                    }
                }
                if (uri == null) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Downloads.DISPLAY_NAME, "Feurstagram-instants-probe-"
                            + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date()) + ".txt");
                    values.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
                    values.put(MediaStore.Downloads.RELATIVE_PATH, "Download");
                    uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (uri == null) return;
                    synchronized (LOCK) {
                        if (owner == session) file = uri;
                    }
                    created = true;
                }
                try (OutputStream out = resolver.openOutputStream(uri, "wt")) {
                    if (out != null) out.write(snapshot.getBytes(StandardCharsets.UTF_8));
                }
                if (created) {
                    MAIN.post(() -> Toast.makeText(context,
                            "Probe file started in Downloads", Toast.LENGTH_SHORT).show());
                }
            } catch (Throwable ignored) {
                // best effort; the next flush retries
            }
        }
    }

    // -------------------------------------------------------------------------
    // Pure description of a JSON document
    // -------------------------------------------------------------------------

    /** One line per leaf: its path and type. No string, id or token value is ever included. */
    static String describe(String json) {
        StringBuilder out = new StringBuilder();
        try {
            walk(out, "$", null, new JSONTokener(json).nextValue(), 0);
        } catch (Exception e) {
            out.append("  (not parseable as JSON)\n");
        }
        return out.toString();
    }

    private static void walk(StringBuilder out, String path, String key, Object value, int depth) {
        if (out.length() > MAX_DESCRIPTION) return;
        if (depth > MAX_DEPTH) {
            out.append(path).append(": (too deep)\n");
            return;
        }
        if (value instanceof JSONObject) {
            JSONObject object = (JSONObject) value;
            if (object.length() == 0) {
                out.append(path).append(": {}\n");
                return;
            }
            Iterator<String> keys = object.keys();
            while (keys.hasNext()) {
                String name = keys.next();
                walk(out, path + "." + keyLabel(name), name, object.opt(name), depth + 1);
            }
        } else if (value instanceof JSONArray) {
            JSONArray array = (JSONArray) value;
            if (array.length() == 0) {
                out.append(path).append("[]: empty\n");
                return;
            }
            out.append(path).append("[]: array(").append(array.length()).append(")\n");
            walk(out, path + "[]", key, array.opt(0), depth + 1);
        } else if (value instanceof String) {
            out.append(path).append(": ").append(describeString((String) value, key)).append('\n');
        } else if (value == null || value == JSONObject.NULL) {
            out.append(path).append(": null\n");
        } else if (value instanceof Boolean) {
            out.append(path).append(": bool").append(KEEP_VALUE.contains(key) ? "=" + value : "").append('\n');
        } else {
            out.append(path).append(": num").append(KEEP_VALUE.contains(key) ? "=" + value : "").append('\n');
        }
    }

    /** A key as shown: ids used as map keys are not user data we want in the file. */
    static String keyLabel(String name) {
        return DIGITS.matcher(name).matches() ? "<id>" : name;
    }

    static String describeString(String value, String key) {
        if (value.startsWith("http://") || value.startsWith("https://")) {
            try {
                URI uri = URI.create(value);
                String path = uri.getPath() == null ? "" : uri.getPath();
                String[] parts = path.split("/");
                StringBuilder kept = new StringBuilder();
                for (int i = 1; i < parts.length && i <= 2; i++) kept.append('/').append(parts[i]);
                if (parts.length > 3) kept.append("/…");
                return "url " + uri.getHost() + kept + " ?" + queryNames(uri.getRawQuery());
            } catch (Exception e) {
                return "url (unparseable)";
            }
        }
        if (KEEP_VALUE.contains(key) && SAFE_VALUE.matcher(value).matches()) return "str=" + value;
        return "str(" + value.length() + ")";
    }

    /** A request path with long digit runs (account, track and media ids) replaced by {@code <id>}. Pure. */
    static String cleanPath(String path) {
        return path == null ? "" : path.replaceAll("[0-9]{5,}", "<id>");
    }

    /** The parameter names of a raw query, comma separated; values are dropped. */
    static String queryNames(String rawQuery) {
        if (rawQuery == null || rawQuery.isEmpty()) return "-";
        StringBuilder names = new StringBuilder();
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            String name = eq < 0 ? pair : pair.substring(0, eq);
            if (name.isEmpty()) continue;
            if (names.length() > 0) names.append(',');
            names.append(name.length() > 40 ? name.substring(0, 40) : name);
        }
        return names.length() == 0 ? "-" : names.toString();
    }
}
