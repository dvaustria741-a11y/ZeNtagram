package com.feurstagram.extension;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * People you follow who do not follow you back.
 *
 * Feurstagram sends no requests of its own. It reads the Followers and Following
 * lists that Instagram loads when you open them (see {@link ResponseFilter}), keeps
 * them, and compares them once both have been read to the end. A list counts as
 * complete only if its first page was seen and its last page came without a
 * {@code next_max_id}.
 */
final class FollowLists {

    private FollowLists() {}

    private static final Pattern LIST_PATH = Pattern.compile("/friendships/(\\d+)/(followers|following)/?$");
    private static final String PREF_KEY = "follow_lists_v1";
    private static final int MAX_USERS = 20_000;
    private static final int MAX_PAGE_USERS = 500;
    private static final int MAX_OWNERS = 2;
    private static final int PAGE_ROWS = 300;
    private static final Object LOCK = new Object();

    static final class User {
        final String id;
        final String name;
        final String fullName;

        User(String id, String name, String fullName) {
            this.id = id;
            this.name = name;
            this.fullName = fullName;
        }
    }

    static final class Page {
        final List<User> users;
        final String nextMaxId;

        Page(List<User> users, String nextMaxId) {
            this.users = users;
            this.nextMaxId = nextMaxId;
        }
    }

    /** What has been read for one account's lists. */
    static final class Lists {
        final String owner;
        final LinkedHashMap<String, User> followers = new LinkedHashMap<>();
        final LinkedHashMap<String, User> following = new LinkedHashMap<>();
        boolean followersStarted, followingStarted, followersDone, followingDone;
        long followersAt, followingAt, updated;

        Lists(String owner) {
            this.owner = owner;
        }

        boolean ready() {
            return followersDone && followingDone;
        }
    }

    private static final Map<String, Lists> OWNERS = new LinkedHashMap<>();
    private static boolean loaded;

    // --- Reading what Instagram loads ----------------------------------------------

    static boolean isList(URI uri) {
        if (uri == null || uri.getPath() == null) return false;
        if (!LIST_PATH.matcher(uri.getPath()).find()) return false;
        String query = queryParam(uri.getRawQuery(), "query");
        return query == null || query.isEmpty();
    }

    private static final Object NOTE_LOCK = new Object();
    private static final List<String> NOTES = new ArrayList<>();

    /** Remembers the shape (digits replaced by #) of the last few follow-related request paths. */
    static void noteRequest(URI uri) {
        if (uri == null || uri.getPath() == null) return;
        String path = uri.getPath();
        if (!path.toLowerCase(Locale.ROOT).contains("follow")) return;
        String shape = path.replaceAll("\\d+", "#");
        synchronized (NOTE_LOCK) {
            if (NOTES.contains(shape)) return;
            NOTES.add(shape);
            if (NOTES.size() > 4) NOTES.remove(0);
        }
    }

    static void onList(URI uri, byte[] body) {
        if (uri == null || body == null || !isList(uri)) return;
        Matcher match = LIST_PATH.matcher(uri.getPath());
        if (!match.find()) return;
        String owner = match.group(1);
        boolean followers = "followers".equals(match.group(2));
        String maxId = queryParam(uri.getRawQuery(), "max_id");
        boolean first = maxId == null || maxId.isEmpty();
        Page page = parsePage(new String(body, StandardCharsets.UTF_8));
        if (page == null) return;
        long now = System.currentTimeMillis();
        synchronized (LOCK) {
            ensureLoaded();
            Lists lists = OWNERS.get(owner);
            if (lists == null) {
                lists = new Lists(owner);
                OWNERS.put(owner, lists);
            }
            LinkedHashMap<String, User> target = followers ? lists.followers : lists.following;
            boolean started = followers ? lists.followersStarted : lists.followingStarted;
            if (first) {
                target.clear();
                started = true;
            } else if (!started) {
                return;
            }
            for (User user : page.users) {
                if (target.size() >= MAX_USERS) break;
                target.put(user.id, user);
            }
            boolean done = page.nextMaxId.isEmpty();
            if (followers) {
                lists.followersStarted = started;
                lists.followersDone = done;
                lists.followersAt = now;
            } else {
                lists.followingStarted = started;
                lists.followingDone = done;
                lists.followingAt = now;
            }
            lists.updated = now;
            trimOwners();
            persist();
        }
    }

    // --- Pure helpers ----------------------------------------------------------------

    /** One page of a followers or following response, or null if it is not one. */
    static Page parsePage(String json) {
        try {
            JSONObject root = new JSONObject(json);
            JSONArray array = root.optJSONArray("users");
            if (array == null) return null;
            List<User> users = new ArrayList<>();
            int count = Math.min(array.length(), MAX_PAGE_USERS);
            for (int i = 0; i < count; i++) {
                JSONObject entry = array.optJSONObject(i);
                if (entry == null) continue;
                String id = entry.optString("pk", "");
                if (id.isEmpty()) id = entry.optString("pk_id", "");
                String name = entry.optString("username", "");
                if (id.isEmpty() || name.isEmpty()) continue;
                users.add(new User(id, name, entry.optString("full_name", "")));
            }
            String next = root.isNull("next_max_id") ? "" : root.optString("next_max_id", "");
            return new Page(users, next);
        } catch (Exception e) {
            return null;
        }
    }

    /** People in following whose id is not among the follower ids, by username. */
    static List<User> notFollowingBack(Collection<User> following, Set<String> followerIds) {
        List<User> out = new ArrayList<>();
        for (User user : following) {
            if (!followerIds.contains(user.id)) out.add(user);
        }
        Collections.sort(out, new Comparator<User>() {
            @Override public int compare(User a, User b) {
                return a.name.toLowerCase(Locale.ROOT).compareTo(b.name.toLowerCase(Locale.ROOT));
            }
        });
        return out;
    }

    /** Value of a query parameter, or null if absent. */
    static String queryParam(String rawQuery, String key) {
        if (rawQuery == null || rawQuery.isEmpty()) return null;
        for (String part : rawQuery.split("&")) {
            int eq = part.indexOf('=');
            String name = eq < 0 ? part : part.substring(0, eq);
            if (!name.equals(key)) continue;
            if (eq < 0) return "";
            try {
                return URLDecoder.decode(part.substring(eq + 1), "UTF-8");
            } catch (Exception e) {
                return part.substring(eq + 1);
            }
        }
        return null;
    }

    // --- Storage ---------------------------------------------------------------------

    private static void ensureLoaded() {
        if (loaded) return;
        String stored = Config.getString(PREF_KEY, null);
        if (stored == null && Config.getAppContext() == null) return;
        loaded = true;
        if (stored == null || stored.isEmpty()) return;
        try {
            JSONArray owners = new JSONObject(stored).optJSONArray("owners");
            if (owners == null) return;
            for (int i = 0; i < owners.length(); i++) {
                JSONObject o = owners.optJSONObject(i);
                if (o == null) continue;
                Lists lists = new Lists(o.optString("o", ""));
                if (lists.owner.isEmpty()) continue;
                lists.followersStarted = o.optBoolean("fs");
                lists.followingStarted = o.optBoolean("gs");
                lists.followersDone = o.optBoolean("fd");
                lists.followingDone = o.optBoolean("gd");
                lists.followersAt = o.optLong("ft");
                lists.followingAt = o.optLong("gt");
                lists.updated = o.optLong("u");
                readUsers(o.optJSONArray("ers"), lists.followers);
                readUsers(o.optJSONArray("ing"), lists.following);
                OWNERS.put(lists.owner, lists);
            }
        } catch (Exception ignored) {
            OWNERS.clear();
        }
    }

    private static void readUsers(JSONArray array, Map<String, User> into) {
        if (array == null) return;
        for (int i = 0; i < array.length() && into.size() < MAX_USERS; i++) {
            JSONArray row = array.optJSONArray(i);
            if (row == null || row.length() < 2) continue;
            String id = row.optString(0, "");
            String name = row.optString(1, "");
            if (id.isEmpty() || name.isEmpty()) continue;
            into.put(id, new User(id, name, row.optString(2, "")));
        }
    }

    private static void trimOwners() {
        while (OWNERS.size() > MAX_OWNERS) {
            String oldest = null;
            long oldestAt = Long.MAX_VALUE;
            for (Lists lists : OWNERS.values()) {
                if (lists.updated < oldestAt) {
                    oldestAt = lists.updated;
                    oldest = lists.owner;
                }
            }
            if (oldest == null) return;
            OWNERS.remove(oldest);
        }
    }

    private static void persist() {
        try {
            JSONArray owners = new JSONArray();
            for (Lists lists : OWNERS.values()) {
                JSONObject o = new JSONObject();
                o.put("o", lists.owner);
                o.put("fs", lists.followersStarted);
                o.put("gs", lists.followingStarted);
                o.put("fd", lists.followersDone);
                o.put("gd", lists.followingDone);
                o.put("ft", lists.followersAt);
                o.put("gt", lists.followingAt);
                o.put("u", lists.updated);
                o.put("ers", writeUsers(lists.followers.values()));
                o.put("ing", writeUsers(lists.following.values()));
                owners.put(o);
            }
            Config.putString(PREF_KEY, new JSONObject().put("owners", owners).toString());
        } catch (Exception ignored) {
        }
    }

    private static JSONArray writeUsers(Collection<User> users) {
        JSONArray array = new JSONArray();
        for (User user : users) {
            JSONArray row = new JSONArray();
            row.put(user.id);
            row.put(user.name);
            row.put(user.fullName);
            array.put(row);
        }
        return array;
    }

    /** The account to show: the newest with both lists complete, else the newest touched. */
    private static Lists best() {
        synchronized (LOCK) {
            ensureLoaded();
            Lists ready = null;
            Lists any = null;
            for (Lists lists : OWNERS.values()) {
                if (any == null || lists.updated > any.updated) any = lists;
                if (lists.ready() && (ready == null || lists.updated > ready.updated)) ready = lists;
            }
            return ready != null ? ready : any;
        }
    }

    private static void clear() {
        synchronized (LOCK) {
            OWNERS.clear();
            loaded = true;
            Config.putString(PREF_KEY, "");
        }
    }

    // --- Settings page ---------------------------------------------------------------

    static String summary() {
        Lists lists = best();
        if (lists == null) return "Open your Followers and Following once";
        if (!lists.ready()) return "Lists not fully read yet";
        Set<String> followerIds = new HashSet<>(lists.followers.keySet());
        return notFollowingBack(lists.following.values(), followerIds).size() + " do not follow you back";
    }

    static void build(Context context, LinearLayout column) {
        column.removeAllViews();
        Lists lists = best();

        LinearLayout status = Settings.addSection(context, column, "Lists read from Instagram");
        Settings.makeRow(context, status, "Followers", listStatus(lists, true));
        Settings.makeRow(context, status, "Following", listStatus(lists, false));
        Settings.sealGroup(context, status);

        if (lists == null || !lists.ready()) {
            // "Fetch now" button — no manual scrolling required.
            Button fetch = Settings.makeButton(context,
                    FollowListsFetcher.isRunning() ? "Fetching…" : "Fetch lists automatically",
                    Settings.PRIMARY, Settings.ON_PRIMARY, true);
            fetch.setEnabled(!FollowListsFetcher.isRunning());
            fetch.setOnClickListener(v -> {
                if (!FollowListsFetcher.isRunning()) {
                    fetch.setText("Fetching…");
                    fetch.setEnabled(false);
                    FollowListsFetcher.start(context, () -> {
                        if (column.isAttachedToWindow()) build(context, column);
                    });
                }
            });
            LinearLayout.LayoutParams fetchParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            fetchParams.topMargin = Settings.dp(context, 12);
            column.addView(fetch, fetchParams);

            TextView help = new TextView(context);
            help.setText("Tap the button above and Feurstagram will fetch your lists automatically. "
                    + "You can also scroll your Followers and Following lists in Instagram manually "
                    + "and come back here — either way works.");
            Settings.body(help);
            help.setPadding(Settings.dp(context, 4), Settings.dp(context, 8), Settings.dp(context, 4), 0);
            column.addView(help);

            String note = fetchNote();
            if (note != null) {
                TextView details = new TextView(context);
                details.setText(note);
                Settings.body(details);
                details.setTextSize(12f);
                details.setPadding(Settings.dp(context, 4), Settings.dp(context, 16), Settings.dp(context, 4), 0);
                column.addView(details);
            }
        } else {
            Set<String> followerIds = new HashSet<>(lists.followers.keySet());
            List<User> missing = notFollowingBack(lists.following.values(), followerIds);
            LinearLayout group = Settings.addSection(context, column,
                    missing.size() + " of " + lists.following.size() + " do not follow you back");
            if (missing.isEmpty()) {
                Settings.makeRow(context, group, "Everyone you follow follows you back", null);
                Settings.sealGroup(context, group);
            } else {
                showRows(context, column, group, missing, 0);
            }
        }

        if (lists != null) {
            Button clear = Settings.makeButton(context, "Clear saved lists", 0, Settings.ON_SURFACE, false);
            clear.setOnClickListener(v -> {
                clear();
                build(context, column);
            });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.topMargin = Settings.dp(context, 16);
            column.addView(clear, params);
        }
    }

    private static void showRows(Context context, LinearLayout column, LinearLayout group,
                                 List<User> users, int from) {
        int to = Math.min(users.size(), from + PAGE_ROWS);
        for (int i = from; i < to; i++) {
            User user = users.get(i);
            LinearLayout row = Settings.makeRow(context, group, "@" + user.name,
                    user.fullName.isEmpty() ? null : user.fullName);
            row.setOnClickListener(v -> openProfile(context, user.name));
        }
        if (to < users.size()) {
            Button more = Settings.makeButton(context, "Show more (" + (users.size() - to) + " left)",
                    0, Settings.ON_SURFACE, false);
            more.setOnClickListener(v -> {
                group.removeView(more);
                showRows(context, column, group, users, to);
            });
            group.addView(more, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            Settings.sealGroup(context, group);
        }
    }

    /** What to show under the button: how the last fetch ended and why no session was captured. */
    private static String fetchNote() {
        StringBuilder sb = new StringBuilder();
        String status = FollowListsFetcher.lastStatus();
        if (status != null) sb.append("Last fetch: ").append(status).append('\n');
        if (SessionCapture.latest() == null) sb.append(SessionCapture.diagnostics()).append('\n');
        synchronized (NOTE_LOCK) {
            if (NOTES.isEmpty()) sb.append("No follow-related request seen yet since the app started.");
            else sb.append("Follow-related requests seen: ").append(NOTES);
        }
        return sb.toString();
    }

    private static String listStatus(Lists lists, boolean followers) {
        if (lists == null) return "Not read yet";
        int size = followers ? lists.followers.size() : lists.following.size();
        boolean started = followers ? lists.followersStarted : lists.followingStarted;
        boolean done = followers ? lists.followersDone : lists.followingDone;
        long at = followers ? lists.followersAt : lists.followingAt;
        if (!started) return "Not read yet";
        String age = DateUtils.getRelativeTimeSpanString(at, System.currentTimeMillis(),
                DateUtils.MINUTE_IN_MILLIS).toString();
        return (done ? "Complete, " : "Still loading, ") + size + " people, " + age;
    }

    private static void openProfile(Context context, String username) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW,
                    Uri.parse("instagram://user?username=" + Uri.encode(username)));
            intent.setPackage(context.getPackageName());
            context.startActivity(intent);
        } catch (Throwable t) {
            Toast.makeText(context, "Could not open that profile", Toast.LENGTH_SHORT).show();
        }
    }
}
