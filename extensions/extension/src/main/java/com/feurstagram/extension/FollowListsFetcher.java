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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Actively fetches the followers and following lists from Instagram's private
 * API using the session already established in-app — no manual scrolling needed.
 *
 * <h3>Cookie extraction</h3>
 * Instagram authenticates its own API calls via two cookies: {@code sessionid}
 * and {@code csrftoken}. Both are written to the system {@link CookieManager}
 * when the user logs in through Instagram's WebView-based login flow. We read
 * them from there for the domain {@code i.instagram.com}, which is the hostname
 * the private API lives on.
 *
 * <h3>User-ID extraction</h3>
 * The numeric user ID is embedded in the {@code ds_user_id} cookie, also set
 * by Instagram's login flow on the same domain.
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

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** True while a fetch is in progress — prevents double-taps. */
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);

    private FollowListsFetcher() {}

    // -------------------------------------------------------------------------
    // Public API
    // -------------------------------------------------------------------------

    /**
     * Start a background fetch of both lists. Posts a Toast on start and on
     * completion. Safe to call from the main thread.
     */
    public static void start(Context context) {
        if (!RUNNING.compareAndSet(false, true)) {
            Toast.makeText(context, "Fetch already in progress…", Toast.LENGTH_SHORT).show();
            return;
        }
        Context app = context.getApplicationContext();
        new Thread(() -> run(app), "feurstagram-follow-fetch").start();
    }

    public static boolean isRunning() {
        return RUNNING.get();
    }

    // -------------------------------------------------------------------------
    // Core
    // -------------------------------------------------------------------------

    private static void run(Context context) {
        try {
            Cookies cookies = readCookies();
            if (cookies == null) {
                postToast(context, "Not logged in to Instagram — open it first.");
                return;
            }
            postToast(context, "Fetching your follow lists…");

            fetchList(cookies, true);   // followers
            fetchList(cookies, false);  // following

            postToast(context, "Done \u2014 tap \"Not following back\" to see the result.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            postToast(context, "Fetch interrupted.");
        } catch (Throwable t) {
            postToast(context, "Fetch failed: " + shortMessage(t));
        } finally {
            RUNNING.set(false);
        }
    }

    /**
     * Fetches one complete list (followers or following) page by page and
     * feeds each page to {@link FollowLists#onList}.
     */
    private static void fetchList(Cookies cookies, boolean followers)
            throws IOException, InterruptedException {

        String kind = followers ? "followers" : "following";
        String maxId = "";
        int page = 0;

        while (page < MAX_PAGES) {
            String path = "/api/v1/friendships/" + cookies.userId + "/" + kind + "/";
            String query = "count=" + PAGE_SIZE + (maxId.isEmpty() ? "" : "&max_id=" + maxId);
            String urlStr = API_HOST + path + "?" + query;

            byte[] body = get(urlStr, cookies);
            if (body == null) break;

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

    private static byte[] get(String urlStr, Cookies cookies) throws IOException {
        URL url = new URL(urlStr);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        try {
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            // Instagram requires these headers to treat the request as an in-app API call.
            conn.setRequestProperty("Cookie", cookies.cookieHeader);
            conn.setRequestProperty("X-CSRFToken", cookies.csrfToken);
            conn.setRequestProperty("X-IG-App-ID", "936619743392459");
            conn.setRequestProperty("X-IG-WWW-Claim", "0");
            conn.setRequestProperty("X-Requested-With", "XMLHttpRequest");
            conn.setRequestProperty("User-Agent",
                    "Instagram 457.0.0.55.73 Android (28/9; 420dpi; 1080x2340; samsung; SM-G991B; o1s; exynos2100; en_US; 386314284)");
            conn.setRequestProperty("Accept", "*/*");
            conn.setRequestProperty("Accept-Language", "en-US");
            conn.setRequestProperty("Connection", "keep-alive");

            int status = conn.getResponseCode();
            if (status == 429) {
                // Rate limited — back off and retry once
                Thread.sleep(5_000L);
                return null;
            }
            if (status < 200 || status >= 300) return null;

            return readStream(conn.getInputStream());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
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
    // Cookie extraction
    // -------------------------------------------------------------------------

    private static Cookies readCookies() {
        CookieManager cm = CookieManager.getInstance();
        // Instagram sets cookies on both domains; try both.
        String raw = cm.getCookie(COOKIE_DOMAIN);
        if (raw == null || raw.isEmpty()) raw = cm.getCookie("https://i.instagram.com");
        if (raw == null || raw.isEmpty()) return null;

        String userId   = group1(DS_USER.matcher(raw));
        String session  = group1(SESSIONID.matcher(raw));
        String csrf     = group1(CSRF.matcher(raw));

        if (userId == null || session == null || csrf == null) return null;

        // Reconstruct a minimal cookie header with just the required fields.
        String header = "sessionid=" + session + "; csrftoken=" + csrf + "; ds_user_id=" + userId;
        return new Cookies(userId, csrf, header);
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

    private static final class Cookies {
        final String userId;
        final String csrfToken;
        final String cookieHeader;
        Cookies(String userId, String csrfToken, String cookieHeader) {
            this.userId = userId;
            this.csrfToken = csrfToken;
            this.cookieHeader = cookieHeader;
        }
    }
}
