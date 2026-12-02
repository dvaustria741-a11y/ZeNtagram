package com.feurstagram.extension;

import android.util.Base64;

import org.json.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Remembers the headers of the last request Instagram's own network layer sent to its
 * API, so {@link FollowListsFetcher} can replay them. The native app authenticates with
 * an {@code Authorization} header, not with WebView cookies, which is why reading the
 * cookie jar finds no session.
 *
 * <p>The hook ({@code NetworkBlockPatch}) hands over the Tigon request object before its
 * URI is read. Its class is obfuscated and its layout is not known here, so the request is
 * inspected reflectively: any field (one level deeper at most) that holds a map or a list
 * of name/value pairs containing an {@code authorization} entry is taken as the headers.
 * If this build keeps the headers somewhere else, nothing is captured and the fetcher says so.
 *
 * <p>The headers stay in memory only: never logged, stored or sent anywhere but back to
 * Instagram's API host.
 */
public final class SessionCapture {

    /** What the fetcher needs: every captured header, and the account's numeric id. */
    static final class Session {
        final Map<String, String> headers;
        final String userId;
        final long capturedAt;

        Session(Map<String, String> headers, String userId) {
            this.headers = Collections.unmodifiableMap(headers);
            this.userId = userId;
            this.capturedAt = System.currentTimeMillis();
        }
    }

    private static final long REFRESH_MS = 30_000L;
    private static final int MAX_FIELDS = 64;
    private static final int MAX_ENTRIES = 256;

    private static volatile Session latest;
    private static int misses;
    private static int calls;

    private SessionCapture() {}

    /** The last captured session, or null if none has been seen since the process started. */
    static Session latest() {
        return latest;
    }

    /** Called from the Tigon request hook with the request object. Never throws. */
    public static void onRequest(Object request) {
        try {
            if (request == null) return;
            Session current = latest;
            if (current != null && System.currentTimeMillis() - current.capturedAt < REFRESH_MS) return;
            // Until a capture works, scan the first requests, then only every 25th.
            if (current == null && misses >= 10 && (++calls % 25) != 0) return;

            URI uri = findUri(request);
            if (uri == null || uri.getHost() == null || !uri.getHost().endsWith("instagram.com")) return;

            Map<String, String> headers = findHeaders(request, 0);
            String userId = headers == null ? null : parseUserId(headers);
            if (headers == null || userId == null) {
                misses++;
                return;
            }
            latest = new Session(headers, userId);
        } catch (Throwable ignored) {
            misses++;
        }
    }

    // -------------------------------------------------------------------------
    // Pure parsing
    // -------------------------------------------------------------------------

    /**
     * The account id from a header map. Looks at the intended-user headers first, then at the
     * {@code Authorization: Bearer IGT:2:<base64 json>} token, whose JSON carries {@code ds_user_id}.
     * Returns null if neither yields a number.
     */
    static String parseUserId(Map<String, String> headers) {
        for (String name : new String[] {"ig-intended-user-id", "ig-u-ds-user-id"}) {
            String v = get(headers, name);
            if (isNumeric(v)) return v;
        }
        String auth = get(headers, "authorization");
        if (auth == null) return null;
        int at = auth.indexOf("IGT:2:");
        if (at < 0) return null;
        try {
            byte[] raw = Base64.decode(auth.substring(at + 6).trim(), Base64.DEFAULT);
            String id = new JSONObject(new String(raw, StandardCharsets.UTF_8)).optString("ds_user_id", "");
            return isNumeric(id) ? id : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Case-insensitive header lookup. */
    static String get(Map<String, String> headers, String name) {
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) return e.getValue();
        }
        return null;
    }

    private static boolean isNumeric(String s) {
        if (s == null || s.isEmpty() || s.length() > 20) return false;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) < '0' || s.charAt(i) > '9') return false;
        }
        return true;
    }

    // -------------------------------------------------------------------------
    // Reflective discovery
    // -------------------------------------------------------------------------

    private static URI findUri(Object request) throws IllegalAccessException {
        int seen = 0;
        for (Class<?> c = request.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (++seen > MAX_FIELDS) return null;
                if (Modifier.isStatic(f.getModifiers()) || f.getType() != URI.class) continue;
                f.setAccessible(true);
                return (URI) f.get(request);
            }
        }
        return null;
    }

    private static Map<String, String> findHeaders(Object owner, int depth) throws IllegalAccessException {
        int seen = 0;
        for (Class<?> c = owner.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (++seen > MAX_FIELDS) return null;
                if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
                f.setAccessible(true);
                Object value = f.get(owner);
                if (value == null) continue;

                Map<String, String> found = asHeaders(value);
                if (found != null) return found;

                if (depth == 0 && !isFramework(value.getClass())) {
                    found = findHeaders(value, 1);
                    if (found != null) return found;
                }
            }
        }
        return null;
    }

    private static boolean isFramework(Class<?> c) {
        String n = c.getName();
        return c.isArray() || n.startsWith("java.") || n.startsWith("android.")
                || n.startsWith("kotlin.") || n.startsWith("javax.");
    }

    /** A header map out of a Map or a collection of name/value objects, if it has an authorization entry. */
    private static Map<String, String> asHeaders(Object value) throws IllegalAccessException {
        Map<String, String> out = new LinkedHashMap<>();
        if (value instanceof Map) {
            int n = 0;
            for (Map.Entry<?, ?> e : ((Map<?, ?>) value).entrySet()) {
                if (++n > MAX_ENTRIES) return null;
                if (!(e.getKey() instanceof CharSequence)) return null;
                String v = text(e.getValue());
                if (v != null) out.put(e.getKey().toString(), v);
            }
        } else if (value instanceof Collection) {
            Collection<?> items = (Collection<?>) value;
            if (items.isEmpty() || items.size() > MAX_ENTRIES) return null;
            int nameField = -1;
            for (Object item : items) {
                if (item == null || isFramework(item.getClass())) return null;
                String[] pair = stringPair(item);
                if (pair == null) return null;
                if (nameField < 0) {
                    if (pair[0].equalsIgnoreCase("authorization")) nameField = 0;
                    else if (pair[1].equalsIgnoreCase("authorization")) nameField = 1;
                }
                if (nameField >= 0) out.put(pair[nameField], pair[1 - nameField]);
            }
            if (nameField < 0) return null;
        } else {
            return null;
        }
        return get(out, "authorization") == null ? null : out;
    }

    /** The two String fields of a name/value holder, in declaration order, or null. */
    private static String[] stringPair(Object item) throws IllegalAccessException {
        String[] pair = new String[2];
        int n = 0;
        for (Field f : item.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            if (f.getType() != String.class) return null;
            if (n == 2) return null;
            f.setAccessible(true);
            Object v = f.get(item);
            if (!(v instanceof String)) return null;
            pair[n++] = (String) v;
        }
        return n == 2 ? pair : null;
    }

    private static String text(Object value) {
        if (value instanceof CharSequence) return value.toString();
        if (value instanceof Collection) {
            StringBuilder sb = new StringBuilder();
            for (Object o : (Collection<?>) value) {
                if (!(o instanceof CharSequence)) return null;
                if (sb.length() > 0) sb.append(", ");
                sb.append(o);
            }
            return sb.toString();
        }
        return null;
    }
}
