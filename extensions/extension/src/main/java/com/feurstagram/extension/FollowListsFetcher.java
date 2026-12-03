package com.feurstagram.extension;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Actively fetches the followers and following lists from Instagram's private
 * API using the session already established in-app — no manual scrolling needed.
 *
 * <h3>Session</h3>
 * The native app authenticates with an {@code Authorization} header, not WebView
 * cookies. {@link SessionCapture} keeps the headers of the app's own last API request
 * and they are replayed here, so the fetch looks like the app's own traffic. Only if
 * nothing was captured are the WebView cookies ({@code sessionid}, {@code csrftoken},
 * {@code ds_user_id}) tried, which exist for web-based logins only.
 *
 * <h3>Pagination</h3>
 * Each page carries a {@code next_max_id} cursor. We re-use the same response
 * shape that {@link FollowLists#parsePage} already understands, so every page
 * is fed directly to {@link FollowLists#onList} with a synthetic URI that matches
 * the {@link FollowLists#LIST_PATH} pattern and the correct {@code max_id}
 * query parameter (empty for the first page, populated for subsequent ones).
 *
 * <h3>Rate limiting</h3>
 * Instagram's private API allows ~200 requests per hour per session before
 * returning 429. Each page holds up to 200 users, so a user with 20 000
 * followers needs 100 pages — close to the limit. We add a 350 ms inter-page
 * delay to stay well clear of it and to avoid triggering Instagram's automated
 * anomaly detection.
 */
public final class FollowListsFetcher {

    private static final String API_HOST = "https://i.instagram.com";
    private static final String COOKIE_DOMAIN = "https://www.instagram.com";
    private static final int PAGE_SIZE = 200;
    private static final long PAGE_DELAY_MS = 350L;
    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 20_000;
    private static final int MAX_PAGES = 150; // 150 × 200 = 30 000 users max

    private static final Pattern DS_USER = Pattern.compile("(?:^|;)\\s*ds_user_id=([^;]+)");
    private static final Pattern SESSIONID  = Pattern.compile("(?:^|;)\\s*sessionid=([^;]+)");
    private static final Pattern CSRF       = Pattern.compile("(?:^|;)\\s*csrftoken=([^;]+)");

    /** Headers of a captured request that must not be replayed on this GET. */
    private static final Set<String> SKIPPED_HEADERS = new HashSet<>(Arrays.asList(
            "host", "content-length", "content-type", "content-encoding", "accept-encoding",
            "transfer-encoding", "connection", "expect"));

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** True while a fetch is in progress — prevents double-taps. */
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);

    private static volatile String lastStatus;

    private FollowListsFetcher() {}

    // -------------------------------------------------------------------------
    // Public API
    // -------------------------------------------------------------------------

    /**
     * Start a background fetch of both lists. Posts a Toast on start and on
     * completion. Safe to call from the main thread.
     */
    public static void start(Context context) {
        start(context, null);
    }

    /** As {@link #start(Context)}; {@code onFinished} runs on the main thread when the fetch ends. */
    public static void start(Context context, Runnable onFinished) {
        if (!RUNNING.compareAndSet(false, true)) {
            Toast.makeText(context, "Fetch already in progress…", Toast.LENGTH_SHORT).show();
            return;
        }
        Context app = context.getApplicationContext();
        new Thread(() -> run(app, onFinished), "feurstagram-follow-fetch").start();
    }

    public static boolean isRunning() {
        return RUNNING.get();
    }

    // -------------------------------------------------------------------------
    // Core
    // -------------------------------------------------------------------------

    private static void run(Context context, Runnable onFinished) {
        try {
            Auth auth = readAuth();
            if (auth == null) {
                finish(context, "No session captured. Details are on this page.");
                return;
            }
            postToast(context, "Fetching your follow lists…");

            fetchList(auth, true);   // followers
            fetchList(auth, false);  // following

            finish(context, "Done.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            finish(context, "Fetch interrupted.");
        } catch (Throwable t) {
            finish(context, "Fetch failed: " + shortMessage(t));
        } finally {
            RUNNING.set(false);
            if (onFinished != null) MAIN.post(onFinished);
        }
    }

    private static void finish(Context context, String message) {
        lastStatus = message;
        postToast(context, message);
    }

    /** How the last fetch ended, or null if none ran since the process started. */
    static String lastStatus() {
        return lastStatus;
    }

    /**
     * Fetches one complete list (followers or following) page by page and
     * feeds each page to {@link FollowLists#onList}.
     */
    private static void fetchList(Auth auth, boolean followers)
            throws IOException, InterruptedException {

        String kind = followers ? "followers" : "following";
        String maxId = "";
        int page = 0;

        while (page < MAX_PAGES) {
            String path = "/api/v1/friendships/" + auth.userId + "/" + kind + "/";
            String query = "count=" + PAGE_SIZE + (maxId.isEmpty() ? "" : "&max_id=" + maxId);
            String urlStr = API_HOST + path + "?" + query;

            byte[] body = get(urlStr, auth);

            // Build the URI that FollowLists.isList() and onList() expect.
            // The first page has no max_id; subsequent ones carry it so
            // FollowLists knows not to clear the accumulated map.
            String uriStr = "https://i.instagram.com" + path
                    + (maxId.isEmpty() ? "" : "?max_id=" + maxId);
            URI uri = URI.create(uriStr);

            FollowLists.onList(uri, body);

            // Check if there is a next page
            String json = new String(body, StandardCharsets.UTF_8);
            String next = nextMaxId(json);
            if (next == null || next.isEmpty()) break;

            maxId = next;
            page++;

            if (page < MAX_PAGES) Thread.sleep(PAGE_DELAY_MS);
        }
    }

    // -------------------------------------------------------------------------
    // HTTP
    // -------------------------------------------------------------------------

    private static byte[] get(String urlStr, Auth auth) throws IOException, InterruptedException {
        URL url = new URL(urlStr);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        try {
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            for (Map.Entry<String, String> header : auth.headers.entrySet()) {
                if (!SKIPPED_HEADERS.contains(header.getKey().toLowerCase(Locale.ROOT))) {
                    conn.setRequestProperty(header.getKey(), header.getValue());
                }
            }
            // The body is read as plain bytes, so ask for an uncompressed one.
            conn.setRequestProperty("Accept-Encoding", "identity");

            int status = conn.getResponseCode();
            if (status == 429) {
                Thread.sleep(5_000L);
                throw new IOException("Rate limited (HTTP 429), try again later");
            }
            if (status == 401 || status == 403) {
                throw new IOException("Instagram refused the session (HTTP " + status + ")");
            }
            if (status < 200 || status >= 300) throw new IOException("HTTP " + status);

            return readStream(conn.getInputStream());
        } finally {
            conn.disconnect();
        }
    }

    private static byte[] readStream(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
        return out.toByteArray();
    }

    // -------------------------------------------------------------------------
    // Session
    // -------------------------------------------------------------------------

    /**
     * The headers of Instagram's own last API request when one was captured; otherwise the
     * WebView cookies, which only exist for web-based logins.
     */
    private static Auth readAuth() {
        SessionCapture.Session session = SessionCapture.latest();
        if (session != null) return new Auth(session.userId, session.headers);
        return readCookies();
    }

    private static Auth readCookies() {
        CookieManager cm = CookieManager.getInstance();
        // Instagram sets cookies on both domains; try both.
        String raw = cm.getCookie(COOKIE_DOMAIN);
        if (raw == null || raw.isEmpty()) raw = cm.getCookie("https://i.instagram.com");
        if (raw == null || raw.isEmpty()) return null;

        String userId   = group1(DS_USER.matcher(raw));
        String session  = group1(SESSIONID.matcher(raw));
        String csrf     = group1(CSRF.matcher(raw));

        if (userId == null || session == null || csrf == null) return null;

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Cookie", "sessionid=" + session + "; csrftoken=" + csrf + "; ds_user_id=" + userId);
        headers.put("X-CSRFToken", csrf);
        headers.put("X-IG-App-ID", "936619743392459");
        headers.put("X-IG-WWW-Claim", "0");
        headers.put("X-Requested-With", "XMLHttpRequest");
        headers.put("User-Agent",
                "Instagram 457.0.0.55.73 Android (28/9; 420dpi; 1080x2340; samsung; SM-G991B; o1s; exynos2100; en_US; 386314284)");
        headers.put("Accept", "*/*");
        headers.put("Accept-Language", "en-US");
        return new Auth(userId, headers);
    }

    private static String group1(Matcher m) {
        return m.find() ? m.group(1).trim() : null;
    }

    // -------------------------------------------------------------------------
    // JSON helpers
    // -------------------------------------------------------------------------

    private static String nextMaxId(String json) {
        try {
            JSONObject root = new JSONObject(json);
            if (root.isNull("next_max_id")) return null;
            String v = root.optString("next_max_id", "");
            return v.isEmpty() ? null : v;
        } catch (Exception e) {
            return null;
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static void postToast(Context context, String msg) {
        MAIN.post(() -> Toast.makeText(context, msg, Toast.LENGTH_LONG).show());
    }

    private static String shortMessage(Throwable t) {
        String m = t.getMessage();
        return m != null && m.length() <= 80 ? m : t.getClass().getSimpleName();
    }

    private static final class Auth {
        final String userId;
        final Map<String, String> headers;
        Auth(String userId, Map<String, String> headers) {
            this.userId = userId;
            this.headers = headers;
        }
    }
}
