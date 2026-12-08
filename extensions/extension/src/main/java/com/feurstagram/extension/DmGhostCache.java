package com.feurstagram.extension;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URI;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

/**
 * Detects unsent ("deleted") DM items by watching Instagram's thread GET responses.
 *
 * <h3>How it works</h3>
 * When a thread is opened, Instagram's client fetches
 * {@code GET /api/v1/direct_v2/threads/<thread_id>/}. The response body is intercepted by
 * {@link ResponseFilter}. Each item in {@code thread.items[]} is processed here:
 * <ul>
 *   <li>Items with real content ({@code item_type} ≠ {@code "placeholder"}) are cached by
 *   {@code item_id} the first time they are seen.</li>
 *   <li>When a later response contains the <em>same</em> {@code item_id} with
 *   {@code item_type == "placeholder"} (Instagram's tombstone for an unsent message), the
 *   cached content is preserved and flagged as a ghost.</li>
 * </ul>
 *
 * <h3>Limitations</h3>
 * <ul>
 *   <li>HTTP only: messages unsent while the thread is open arrive via MQTT/Iris and are not
 *   caught here. The ghost inbox surfaces items from the next thread GET after an unsend.</li>
 *   <li>Content that arrives before the toggle is enabled is never cached.</li>
 *   <li>Media items (photos, videos, audio) are recorded as {@code [photo]}, {@code [video]},
 *   etc. — the binary content is never stored.</li>
 * </ul>
 *
 * <h3>Storage</h3>
 * SharedPreferences only ({@code feurstagram_prefs}), no additional database.
 * Keys: {@code dmghost_item_<item_id>} → JSON object; {@code dmghost_thread_<thread_id>} →
 * JSON array of item IDs for that thread. Total capped at {@link #MAX_ITEMS}.
 */
public final class DmGhostCache {

    private DmGhostCache() {}

    // --- Configuration -------------------------------------------------------

    static final String KEY_ENABLED = "ghost_dm_cache";

    private static final int MAX_ITEMS       = 200;
    private static final int DM_BODY_CAP     = 4 * 1024 * 1024;

    public static boolean isEnabled() {
        return Config.getBlocked(KEY_ENABLED, false);
    }

    // --- URI matching --------------------------------------------------------

    /** Body cap forwarded to {@link ResponseFilter} so it matches {@code FOLLOW_LIST_CAP}. */
    static int bodyLimit() { return DM_BODY_CAP; }

    /**
     * True when {@code uri} is a DM thread GET we want to intercept.
     * Paths in the wild: {@code /api/v1/direct_v2/threads/<id>/} and
     * {@code /direct_v2/thread/<id>/} (older API surface).
     */
    public static boolean isThread(URI uri) {
        if (uri == null || !isEnabled()) return false;
        String path = uri.getPath();
        if (path == null) return false;
        return path.contains("/direct_v2/threads/") || path.contains("/direct_v2/thread/");
    }

    // --- Response processing -------------------------------------------------

    /** Called from {@link ResponseFilter} with the full thread GET response body. */
    public static void onThread(URI uri, byte[] body) {
        if (body == null || body.length == 0) return;
        try {
            JSONObject root = new JSONObject(new String(body, "UTF-8"));
            // Single-thread GET wraps the payload under "thread".
            JSONObject thread = root.optJSONObject("thread");
            if (thread == null) return;
            String threadId = thread.optString("thread_id", null);
            if (threadId == null || threadId.isEmpty()) return;
            JSONArray items = thread.optJSONArray("items");
            if (items == null) return;
            processItems(threadId, items);
        } catch (Throwable ignored) {
            // malformed or unexpected JSON: skip silently
        }
    }

    private static void processItems(String threadId, JSONArray items) throws Exception {
        SharedPreferences prefs = prefs();
        if (prefs == null) return;
        SharedPreferences.Editor edit = prefs.edit();
        boolean changed = false;
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            String itemId = item.optString("item_id", null);
            if (itemId == null || itemId.isEmpty()) continue;
            String itemType = item.optString("item_type", "");
            if ("placeholder".equals(itemType)) {
                if (ghostOnPlaceholder(prefs, edit, itemId)) changed = true;
            } else {
                if (cacheItem(prefs, edit, threadId, item, itemId, itemType)) changed = true;
            }
        }
        if (changed) {
            edit.apply();
            pruneIfNeeded(prefs);
        }
    }

    /**
     * Cache a live item on first arrival. Returns true if a new entry was written.
     * Never overwrites an item already flagged as a ghost.
     */
    private static boolean cacheItem(SharedPreferences prefs, SharedPreferences.Editor edit,
                                     String threadId, JSONObject item, String itemId,
                                     String itemType) {
        String key = "dmghost_item_" + itemId;
        if (prefs.contains(key)) return false; // already seen
        String text = extractText(item, itemType);
        // Instagram DM timestamps are microseconds since epoch.
        long timestampMs = item.optLong("timestamp", 0) / 1000L;
        long senderId    = item.optLong("user_id", 0);
        try {
            JSONObject stored = new JSONObject();
            stored.put("thread_id",    threadId);
            stored.put("item_type",    itemType);
            stored.put("text",         text != null ? text : "");
            stored.put("sender_id",    senderId);
            stored.put("timestamp_ms", timestampMs);
            stored.put("ghosted",      false);
            edit.putString(key, stored.toString());

            // Append to this thread's item ID index.
            String indexKey = "dmghost_thread_" + threadId;
            JSONArray ids   = new JSONArray(prefs.getString(indexKey, "[]"));
            ids.put(itemId);
            edit.putString(indexKey, ids.toString());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Mark a cached item as a ghost after Instagram reported it as a placeholder.
     * Returns true if the item was in cache and not yet flagged.
     */
    private static boolean ghostOnPlaceholder(SharedPreferences prefs,
                                               SharedPreferences.Editor edit, String itemId) {
        String key    = "dmghost_item_" + itemId;
        String stored = prefs.getString(key, null);
        if (stored == null) return false;
        try {
            JSONObject obj = new JSONObject(stored);
            if (obj.optBoolean("ghosted", false)) return false;
            obj.put("ghosted", true);
            edit.putString(key, obj.toString());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    // --- Content extraction --------------------------------------------------

    private static String extractText(JSONObject item, String itemType) {
        try {
            switch (itemType) {
                case "text":
                    return item.optString("text", null);
                case "like":
                    return "\u2665 " + item.optString("like", "\u2764");
                case "link": {
                    JSONObject link = item.optJSONObject("link");
                    if (link != null) {
                        String url   = link.optString("link_url", "");
                        String title = link.optString("text", "");
                        return title.isEmpty() ? url : title + " \u2014 " + url;
                    }
                    return "[link]";
                }
                case "reel_share": {
                    JSONObject rs = item.optJSONObject("reel_share");
                    if (rs != null) {
                        String shareType = rs.optString("type", "");
                        String replyText = rs.optString("text", "");
                        if (!replyText.isEmpty()) return "[story reply] " + replyText;
                        if ("reaction".equals(shareType)) return "[story reaction]";
                    }
                    return "[story share]";
                }
                case "media_share":
                    return "[post share]";
                case "clip":
                    return "[reel]";
                case "voice_media":
                    return "[voice message]";
                case "media":
                    return "[photo/video]";
                case "animated_media":
                    return "[GIF]";
                case "xma_link":
                case "xma_media_share":
                    return "[shared content]";
                case "action_log":
                    return "[action]";
                default:
                    return "[" + itemType + "]";
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    // --- Read API ------------------------------------------------------------

    /** A single ghosted message, stripped of its original item_id key. */
    public static final class GhostItem {
        public final String itemId;
        public final String threadId;
        public final String itemType;
        public final String text;
        public final long   senderId;
        public final long   timestampMs;

        GhostItem(String itemId, String threadId, String itemType, String text,
                  long senderId, long timestampMs) {
            this.itemId      = itemId;
            this.threadId    = threadId;
            this.itemType    = itemType;
            this.text        = text;
            this.senderId    = senderId;
            this.timestampMs = timestampMs;
        }
    }

    /** All ghosted items across all threads, newest first. */
    public static List<GhostItem> allGhosted() {
        SharedPreferences prefs = prefs();
        if (prefs == null) return Collections.emptyList();
        List<GhostItem> out = new ArrayList<>();
        for (String key : prefs.getAll().keySet()) {
            if (!key.startsWith("dmghost_item_")) continue;
            String stored = prefs.getString(key, null);
            if (stored == null) continue;
            try {
                JSONObject obj = new JSONObject(stored);
                if (!obj.optBoolean("ghosted", false)) continue;
                String itemId = key.substring("dmghost_item_".length());
                out.add(new GhostItem(
                    itemId,
                    obj.optString("thread_id", ""),
                    obj.optString("item_type", ""),
                    obj.optString("text", ""),
                    obj.optLong("sender_id", 0),
                    obj.optLong("timestamp_ms", 0)
                ));
            } catch (Throwable ignored) {}
        }
        Collections.sort(out, (a, b) -> Long.compare(b.timestampMs, a.timestampMs));
        return out;
    }

    public static String summary() {
        if (!isEnabled()) return "Off \u2014 enable in Privacy";
        int count = allGhosted().size();
        return count == 0 ? "On, none found yet" : count + " found";
    }

    // --- Settings page -------------------------------------------------------

    /**
     * Build the DM ghost inbox section-page content. Called by {@link Settings} via
     * {@code pages.open("DM ghost inbox", ..., DmGhostCache::buildGhostInbox)}.
     */
    public static void buildGhostInbox(Context context, LinearLayout column) {
        if (!isEnabled()) {
            LinearLayout off = Settings.addGroup(context, column);
            Settings.makeRow(context, off,
                "Cache deleted messages is off",
                "Go to Settings \u2192 Privacy \u2192 Ghost mode and enable \u201cCache deleted "
                + "messages\u201d. Then open any thread where a message may have been unsent.");
            Settings.sealGroup(context, off);
            return;
        }

        List<GhostItem> items = allGhosted();

        if (items.isEmpty()) {
            LinearLayout empty = Settings.addGroup(context, column);
            Settings.makeRow(context, empty,
                "None found yet",
                "Open a thread where someone may have unsent a message. If a message was sent "
                + "to you and then deleted, its content appears here the next time you open "
                + "that thread.");
            Settings.sealGroup(context, empty);
            return;
        }

        // Group items by thread ID.
        // For now show a flat list; thread names are not available without additional hooking.
        LinearLayout group = Settings.addSection(context, column,
            items.size() + (items.size() == 1 ? " deleted message" : " deleted messages"));

        SimpleDateFormat sdf = new SimpleDateFormat("MMM d, h:mm a", Locale.getDefault());
        for (GhostItem gi : items) {
            String time  = gi.timestampMs > 0 ? sdf.format(new Date(gi.timestampMs)) : "";
            String label = (gi.text == null || gi.text.isEmpty())
                ? ("[" + gi.itemType + "]") : gi.text;
            // Truncate very long text
            if (label.length() > 120) label = label.substring(0, 120) + "\u2026";
            String sub = "Sender " + gi.senderId
                + (time.isEmpty() ? "" : " \u00b7 " + time)
                + " \u00b7 thread " + gi.threadId.substring(0,
                    Math.min(8, gi.threadId.length())) + "\u2026";
            Settings.makeRow(context, group, label, sub);
        }
        Settings.sealGroup(context, group);

        android.widget.Button clear = Settings.makeButton(
            context, "Clear ghost inbox",
            Settings.SURFACE_CONTAINER_HIGH, Settings.ON_SURFACE, true);
        clear.setOnClickListener(v -> {
            clearAll();
            column.removeAllViews();
            buildGhostInbox(context, column);
        });
        column.addView(clear, Settings.stackedButtonParams(context, 12));
    }

    // --- Maintenance ---------------------------------------------------------

    public static void clearAll() {
        SharedPreferences prefs = prefs();
        if (prefs == null) return;
        SharedPreferences.Editor edit = prefs.edit();
        for (String k : new HashSet<>(prefs.getAll().keySet())) {
            if (k.startsWith("dmghost_item_") || k.startsWith("dmghost_thread_"))
                edit.remove(k);
        }
        edit.apply();
    }

    private static void pruneIfNeeded(SharedPreferences prefs) {
        try {
            List<String> itemKeys = new ArrayList<>();
            for (String k : prefs.getAll().keySet()) {
                if (k.startsWith("dmghost_item_")) itemKeys.add(k);
            }
            if (itemKeys.size() <= MAX_ITEMS) return;
            // Collect (timestamp, key) pairs; drop the oldest.
            List<long[]> timed = new ArrayList<>();
            for (int i = 0; i < itemKeys.size(); i++) {
                String stored = prefs.getString(itemKeys.get(i), "{}");
                long ts = 0;
                try { ts = new JSONObject(stored).optLong("timestamp_ms", 0); } catch (Throwable ignored) {}
                timed.add(new long[]{ts, i});
            }
            Collections.sort(timed, (a, b) -> Long.compare(a[0], b[0]));
            int toDrop = itemKeys.size() - MAX_ITEMS;
            SharedPreferences.Editor edit = prefs.edit();
            for (int i = 0; i < toDrop && i < timed.size(); i++) {
                edit.remove(itemKeys.get((int) timed.get(i)[1]));
            }
            edit.apply();
        } catch (Throwable ignored) {}
    }

    // -------------------------------------------------------------------------

    private static SharedPreferences prefs() {
        Context ctx = Config.getAppContext();
        return ctx == null ? null
            : ctx.getSharedPreferences("feurstagram_prefs", Context.MODE_PRIVATE);
    }
}
