package com.feurstagram.extension;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.text.format.DateUtils;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Accounts that have you on their Close Friends list, as far as Instagram shows it to you.
 *
 * <p>Nobody's list is ever sent to anyone else, so this cannot read a list. It reads what the
 * server already delivered to you: a Note whose audience is Close Friends, or a Story tray entry
 * that carries Close Friends media, can only reach you if its author has you on that list. Each
 * such author is kept here. An account that never shared Close Friends content with you is not
 * in the list, so the list can only be shorter than the truth. Nothing is sent anywhere and
 * nothing here changes what other people see: it is a local list.
 *
 * <p>It is shown from the note viewer sheet: {@link CloseFriendsButton} puts a View button next
 * to the account's name when that account is in the list, and the button opens {@link #build}.
 *
 * <p>Sources (457.0.0.55.73):
 * <ul>
 *   <li>Notes: the Note model has an audience enum whose {@code CLOSE_FRIENDS} constant is what
 *       the note UI compares with to show the green star. Read from the parsed Note.</li>
 *   <li>Stories: the tray entry's {@code has_besties_media} flag and its user. Read from the
 *       parsed tray entry. That the flag means "shared with the viewer's Close Friends access"
 *       is inferred from its name; check it on the phone.</li>
 *   <li>Instants and Posts: no Close Friends flag was found for them in this build, so they have
 *       no source and the page says so.</li>
 * </ul>
 *
 * <p>The patch writes the bodies of the stand-ins below and calls {@link #onNote} and
 * {@link #onReel}. Every stand-in answers null as built.
 */
public final class CloseFriendsOf {

    static final int SOURCE_NOTE = 1;
    static final int SOURCE_STORY = 2;
    private static final int SOURCE_MASK = SOURCE_NOTE | SOURCE_STORY;

    private static final String CLOSE_FRIENDS_AUDIENCE = "CLOSE_FRIENDS";
    private static final String PREF_KEY = "close_friends_of_v1";
    private static final int FORMAT_VERSION = 1;
    private static final int MAX_ACCOUNTS = 8;
    private static final int MAX_FRIENDS = 5_000;
    private static final int MAX_NAME_LENGTH = 64;
    private static final int MAX_ID_LENGTH = 20;
    private static final int PAGE_ROWS = 300;
    private static final long SAVE_EVERY_MS = DateUtils.HOUR_IN_MILLIS;

    private static final String INSTANTS_STATUS = "No Close Friends flag found in this build's code";
    private static final String POSTS_STATUS = "No Close Friends flag found in this build's code";

    private static final Object LOCK = new Object();
    private static final Map<String, LinkedHashMap<String, Friend>> ACCOUNTS = new LinkedHashMap<>();
    private static boolean loaded;

    /** Bumped whenever the list changes, so the Notes button can cache what it reads. */
    private static final AtomicInteger REVISION = new AtomicInteger();
    private static final AtomicInteger NOTES_READ = new AtomicInteger();
    private static final AtomicInteger NOTES_UNREADABLE = new AtomicInteger();
    private static final AtomicInteger NOTES_CLOSE_FRIENDS = new AtomicInteger();
    private static final AtomicInteger REELS_READ = new AtomicInteger();
    private static final AtomicInteger REELS_CLOSE_FRIENDS = new AtomicInteger();

    private CloseFriendsOf() {}

    /** One account that showed Close Friends content to you. */
    static final class Friend {
        final String id;
        final String name;
        final int sources;
        final long first;
        final long last;

        Friend(String id, String name, int sources, long first, long last) {
            this.id = id;
            this.name = name;
            this.sources = sources;
            this.first = first;
            this.last = last;
        }
    }

    // --- Stand-ins the patch fills in (null as built) ----------------------------------

    /** The name of a parsed Note's audience constant, or null when it can't be read. */
    static String noteAudience(Object note) {
        return null;
    }

    /** The User who wrote a parsed Note. */
    static Object noteAuthor(Object note) {
        return null;
    }

    /** A story tray entry's has_besties_media, null when absent or unread. */
    static Boolean reelHasBestiesMedia(Object reel) {
        return null;
    }

    /** The User a story tray entry belongs to. */
    static Object reelUser(Object reel) {
        return null;
    }

    /** The account id of an Instagram User. */
    static String userId(Object user) {
        return null;
    }

    /** The username of an Instagram User. */
    static String username(Object user) {
        return null;
    }

    // --- Called by the patch -----------------------------------------------------------

    /** Every Note the parser builds. Never throws. */
    public static void onNote(Object note) {
        try {
            if (note == null) return;
            String audience = noteAudience(note);
            if (audience == null) {
                NOTES_UNREADABLE.incrementAndGet();
                return;
            }
            NOTES_READ.incrementAndGet();
            if (!isCloseFriendsAudience(audience)) return;
            NOTES_CLOSE_FRIENDS.incrementAndGet();
            record(noteAuthor(note), SOURCE_NOTE);
        } catch (Throwable ignored) {
            // never break Instagram's parser over the list
        }
    }

    /** Every story tray entry the parser builds, and null where it gives up. Never throws. */
    public static void onReel(Object reel) {
        try {
            if (reel == null) return;
            REELS_READ.incrementAndGet();
            if (!Boolean.TRUE.equals(reelHasBestiesMedia(reel))) return;
            REELS_CLOSE_FRIENDS.incrementAndGet();
            record(reelUser(reel), SOURCE_STORY);
        } catch (Throwable ignored) {
            // never break Instagram's parser over the list
        }
    }

    // --- Pure helpers ------------------------------------------------------------------

    static boolean isCloseFriendsAudience(String constantName) {
        return CLOSE_FRIENDS_AUDIENCE.equals(constantName);
    }

    /** A username Instagram could have sent: letters, digits, dots and underscores. */
    static boolean isPlausibleName(String name) {
        if (name == null || name.isEmpty() || name.length() > MAX_NAME_LENGTH) return false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '.' || c == '_';
            if (!ok) return false;
        }
        return true;
    }

    static boolean isPlausibleId(String id) {
        if (id == null || id.isEmpty() || id.length() > MAX_ID_LENGTH) return false;
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    /** The key a friend is kept under: its id, else its lower-cased username, else null. */
    static String keyOf(String id, String name) {
        if (isPlausibleId(id)) return id;
        if (isPlausibleName(name)) return "@" + name.toLowerCase(Locale.ROOT);
        return null;
    }

    static boolean isOwn(String viewer, String id) {
        return viewer != null && !viewer.isEmpty() && viewer.equals(id);
    }

    /** The friend after one more sighting: sources added, newest name and time kept. */
    static Friend merge(Friend old, String id, String name, int source, long now) {
        String cleanId = isPlausibleId(id) ? id : "";
        String cleanName = isPlausibleName(name) ? name : "";
        if (old == null) return new Friend(cleanId, cleanName, source & SOURCE_MASK, now, now);
        return new Friend(
                cleanId.isEmpty() ? old.id : cleanId,
                cleanName.isEmpty() ? old.name : cleanName,
                (old.sources | source) & SOURCE_MASK,
                Math.min(old.first, now),
                Math.max(old.last, now));
    }

    /** Whether a sighting is worth a write to the preferences. */
    static boolean needsSave(Friend old, Friend updated) {
        return old == null
                || old.sources != updated.sources
                || !old.name.equals(updated.name)
                || !old.id.equals(updated.id)
                || updated.last - old.last >= SAVE_EVERY_MS;
    }

    static String sourceLabel(int sources) {
        StringBuilder sb = new StringBuilder();
        if ((sources & SOURCE_NOTE) != 0) sb.append("Note");
        if ((sources & SOURCE_STORY) != 0) sb.append(sb.length() == 0 ? "" : ", ").append("Story");
        return sb.length() == 0 ? "Unknown" : sb.toString();
    }

    static List<Friend> newestFirst(Collection<Friend> friends) {
        List<Friend> list = new ArrayList<>(friends);
        Collections.sort(list, new Comparator<Friend>() {
            @Override
            public int compare(Friend a, Friend b) {
                return Long.compare(b.last, a.last);
            }
        });
        return list;
    }

    static String encode(Map<String, LinkedHashMap<String, Friend>> accounts) {
        try {
            JSONObject all = new JSONObject();
            for (Map.Entry<String, LinkedHashMap<String, Friend>> account : accounts.entrySet()) {
                JSONArray list = new JSONArray();
                for (Friend friend : account.getValue().values()) {
                    JSONObject o = new JSONObject();
                    o.put("i", friend.id);
                    o.put("n", friend.name);
                    o.put("s", friend.sources);
                    o.put("f", friend.first);
                    o.put("l", friend.last);
                    list.put(o);
                }
                all.put(account.getKey(), list);
            }
            JSONObject root = new JSONObject();
            root.put("v", FORMAT_VERSION);
            root.put("a", all);
            return root.toString();
        } catch (JSONException e) {
            return "";
        }
    }

    /** What {@link #encode} wrote; anything unreadable or out of bounds is left out. */
    static Map<String, LinkedHashMap<String, Friend>> decode(String raw) {
        Map<String, LinkedHashMap<String, Friend>> out = new LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) return out;
        try {
            JSONObject root = new JSONObject(raw);
            if (root.optInt("v", 0) != FORMAT_VERSION) return out;
            JSONObject all = root.optJSONObject("a");
            if (all == null) return out;
            Iterator<String> viewers = all.keys();
            while (viewers.hasNext() && out.size() < MAX_ACCOUNTS) {
                String viewer = viewers.next();
                JSONArray list = all.optJSONArray(viewer);
                if (list == null) continue;
                LinkedHashMap<String, Friend> friends = new LinkedHashMap<>();
                for (int i = 0; i < list.length() && friends.size() < MAX_FRIENDS; i++) {
                    JSONObject o = list.optJSONObject(i);
                    if (o == null) continue;
                    String id = o.optString("i", "");
                    String name = o.optString("n", "");
                    int sources = o.optInt("s", 0);
                    long first = o.optLong("f", 0L);
                    long last = o.optLong("l", 0L);
                    String key = keyOf(id, name);
                    if (key == null || (sources & SOURCE_MASK) == 0 || sources != (sources & SOURCE_MASK)) continue;
                    if (first <= 0L || last < first) continue;
                    friends.put(key, new Friend(isPlausibleId(id) ? id : "", isPlausibleName(name) ? name : "",
                            sources, first, last));
                }
                out.put(viewer, friends);
            }
        } catch (JSONException e) {
            return new LinkedHashMap<>();
        }
        return out;
    }

    // --- Recording ---------------------------------------------------------------------

    /** The signed-in account: the feed hook's, else the last captured request's, else "". */
    private static String viewer() {
        String id = HiddenAccounts.current();
        if (id != null && !id.isEmpty()) return id;
        SessionCapture.Session session = SessionCapture.latest();
        return session == null || session.userId == null ? "" : session.userId;
    }

    private static void record(Object user, int source) {
        if (user == null) return;
        String id = userId(user);
        String name = username(user);
        String key = keyOf(id, name);
        if (key == null) return;
        String viewer = viewer();
        if (isOwn(viewer, id)) return;
        long now = System.currentTimeMillis();
        synchronized (LOCK) {
            ensureLoaded();
            adoptUnknown(viewer);
            LinkedHashMap<String, Friend> friends = ACCOUNTS.get(viewer);
            if (friends == null) {
                if (ACCOUNTS.size() >= MAX_ACCOUNTS) return;
                friends = new LinkedHashMap<>();
                ACCOUNTS.put(viewer, friends);
            }
            Friend old = friends.get(key);
            Friend updated = merge(old, id, name, source, now);
            if (old == null && friends.size() >= MAX_FRIENDS) dropOldest(friends);
            friends.put(key, updated);
            if (old == null || !old.name.equals(updated.name)) REVISION.incrementAndGet();
            if (needsSave(old, updated)) save();
        }
    }

    private static void dropOldest(LinkedHashMap<String, Friend> friends) {
        String oldestKey = null;
        long oldest = Long.MAX_VALUE;
        for (Map.Entry<String, Friend> e : friends.entrySet()) {
            if (e.getValue().last < oldest) {
                oldest = e.getValue().last;
                oldestKey = e.getKey();
            }
        }
        if (oldestKey != null) friends.remove(oldestKey);
    }

    /** Callers hold {@link #LOCK}. */
    private static void ensureLoaded() {
        if (loaded) return;
        loaded = true;
        ACCOUNTS.putAll(decode(Config.getString(PREF_KEY, "")));
    }

    /**
     * Callers hold {@link #LOCK}. Sightings made before the signed-in account was known are kept
     * under "" and join the first account that is known, the way Hidden accounts treats names
     * added before an account was seen.
     */
    private static void adoptUnknown(String viewer) {
        if (viewer.isEmpty()) return;
        LinkedHashMap<String, Friend> pending = ACCOUNTS.get("");
        if (pending == null) return;
        LinkedHashMap<String, Friend> own = ACCOUNTS.get(viewer);
        if (own == null) own = new LinkedHashMap<>();
        for (Map.Entry<String, Friend> e : pending.entrySet()) {
            Friend mine = own.get(e.getKey());
            if (mine == null || mine.last < e.getValue().last) own.put(e.getKey(), e.getValue());
        }
        ACCOUNTS.remove("");
        ACCOUNTS.put(viewer, own);
        REVISION.incrementAndGet();
        save();
    }

    /** Callers hold {@link #LOCK}. */
    private static void save() {
        String encoded = encode(ACCOUNTS);
        if (!encoded.isEmpty()) Config.putString(PREF_KEY, encoded);
    }

    private static List<Friend> current() {
        String viewer = viewer();
        synchronized (LOCK) {
            ensureLoaded();
            adoptUnknown(viewer);
            LinkedHashMap<String, Friend> friends = ACCOUNTS.get(viewer);
            return friends == null ? new ArrayList<Friend>() : newestFirst(friends.values());
        }
    }

    static int revision() {
        return REVISION.get();
    }

    /** Lower-cased usernames in the signed-in account's list; accounts seen without a name are left out. */
    static Set<String> currentNames() {
        Set<String> names = new HashSet<>();
        for (Friend friend : current()) {
            if (!friend.name.isEmpty()) names.add(friend.name.toLowerCase(Locale.ROOT));
        }
        return names;
    }

    private static void clear() {
        String viewer = viewer();
        synchronized (LOCK) {
            ensureLoaded();
            ACCOUNTS.remove(viewer);
            REVISION.incrementAndGet();
            save();
        }
    }

    // --- Settings page -----------------------------------------------------------------

    static void build(Context context, LinearLayout column) {
        column.removeAllViews();
        List<Friend> friends = current();

        LinearLayout seen = Settings.addSection(context, column, "Read since Instagram started");
        Settings.makeRow(context, seen, "Notes", notesLine());
        Settings.makeRow(context, seen, "Stories",
                REELS_READ.get() == 0 ? "None loaded yet. Open the Stories tray."
                        : REELS_READ.get() + " read, " + REELS_CLOSE_FRIENDS.get() + " with Close Friends media");
        Settings.makeRow(context, seen, "Signed-in account",
                viewer().isEmpty() ? "Not seen yet. Sightings wait until it is." : "Known");
        Settings.makeRow(context, seen, "Instants", INSTANTS_STATUS);
        Settings.makeRow(context, seen, "Posts", POSTS_STATUS);
        Settings.sealGroup(context, seen);

        LinearLayout group = Settings.addSection(context, column,
                friends.size() + (friends.size() == 1 ? " account has" : " accounts have") + " you in Close Friends");
        if (friends.isEmpty()) {
            Settings.makeRow(context, group, "Nobody seen yet",
                    "Open the Notes tray and the Stories tray, then come back.");
            Settings.sealGroup(context, group);
        } else {
            showRows(context, group, friends, 0);
        }

        TextView help = new TextView(context);
        help.setText("Built only from what Instagram sends you. An account shows up after it shared a "
                + "Close Friends Note or Story with you, so accounts that never did are not here, and an "
                + "account that removed you stays until you clear the list. Nobody else can see this list.");
        Settings.body(help);
        help.setPadding(Settings.dp(context, 4), Settings.dp(context, 12), Settings.dp(context, 4), 0);
        column.addView(help);

        if (!friends.isEmpty()) {
            Button clear = Settings.makeButton(context, "Clear this list", 0, Settings.ON_SURFACE, false);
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

    private static String notesLine() {
        int read = NOTES_READ.get();
        int unreadable = NOTES_UNREADABLE.get();
        if (read == 0 && unreadable == 0) return "None loaded yet. Open the Notes tray.";
        String line = read + " read, " + NOTES_CLOSE_FRIENDS.get() + " for Close Friends";
        return unreadable == 0 ? line : line + ", " + unreadable + " with an unreadable audience";
    }

    private static void showRows(Context context, LinearLayout group, List<Friend> friends, int from) {
        int to = Math.min(friends.size(), from + PAGE_ROWS);
        long now = System.currentTimeMillis();
        for (int i = from; i < to; i++) {
            Friend friend = friends.get(i);
            String title = friend.name.isEmpty() ? "Account " + friend.id : "@" + friend.name;
            String age = DateUtils.getRelativeTimeSpanString(friend.last, now, DateUtils.MINUTE_IN_MILLIS)
                    .toString();
            LinearLayout row = Settings.makeRow(context, group, title,
                    sourceLabel(friend.sources) + " · last " + age);
            if (!friend.name.isEmpty()) row.setOnClickListener(v -> openProfile(context, friend.name));
        }
        if (to < friends.size()) {
            Button more = Settings.makeButton(context, "Show more (" + (friends.size() - to) + " left)",
                    0, Settings.ON_SURFACE, false);
            final int next = to;
            more.setOnClickListener(v -> {
                group.removeView(more);
                showRows(context, group, friends, next);
            });
            group.addView(more, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            Settings.sealGroup(context, group);
        }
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
