package com.feurstagram.extension;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Hidden accounts: usernames whose posts the home feed leaves out, kept for each
 * signed-in account.
 *
 * <p>{@link #KEY} holds one line per name: the id of the account it was hidden for,
 * a tab, and the username. A line without a tab is a name kept before accounts were
 * told apart; it has an empty id, applies while no account is known, and goes to the
 * first account seen ({@link #homeSession}). A username is matched the way Instagram
 * writes it: lower case, trimmed, without a leading @.
 *
 * <p>The patch tells this class whose feed it is: first thing in the constructor of
 * the home feed's cache source, which Instagram makes once for each signed-in
 * session, it hands over that session. The account is saved so a start that opens
 * settings before the feed still edits that account's list.
 */
public final class HiddenAccounts {
    static final String KEY = "hidden_accounts";
    static final String ACCOUNT_KEY = "hidden_accounts_account";
    static final String FAVORITES_KEY = "hidden_in_favorites";

    /** The paging source of Favorites, its feed type's server value. */
    static final String FAVORITES = "favorites";

    /** The longest username Instagram allows. */
    static final int MAX_LENGTH = 30;

    private static final Object EDIT = new Object();

    private static final class Snapshot {
        final String raw;
        final String account;
        final Set<String> names;

        Snapshot(String raw, String account, Set<String> names) {
            this.raw = raw;
            this.account = account;
            this.names = names;
        }
    }

    private static volatile Snapshot snapshot;
    private static volatile String account;
    private static volatile String lastSource;

    private HiddenAccounts() {
    }

    /**
     * The username of whoever posted {@code media}, an Instagram Media, or null
     * when it doesn't say. The patch writes the body. Null as built.
     */
    static String authorOfMedia(Object media) {
        return null;
    }

    /**
     * The id of the account {@code session}, an Instagram UserSession, is signed in
     * to. The patch writes the body, which calls the session's getUserId(). Null as built.
     */
    static String accountOf(Object session) {
        return null;
    }

    /**
     * Injected first thing in the constructor of the home feed's cache source, with the
     * session it's made for. Keeps that session's account as the signed-in one. Never throws.
     */
    public static void homeSession(Object session) {
        try {
            if (session == null) return;
            String id = accountOf(session);
            if (id == null || id.isEmpty()) return;
            account = id;
            if (!id.equals(Config.getString(ACCOUNT_KEY, ""))) Config.putString(ACCOUNT_KEY, id);
            adoptPending(id);
        } catch (Throwable ignored) {
            // never break Instagram's feed over the list
        }
    }

    /**
     * Notes the paging source of the request for a page of the home feed being made:
     * {@link #FAVORITES} while the feed is on Favorites, null on For you. The page parsed
     * next is that request's.
     */
    static void noteSource(String source) {
        lastSource = source;
    }

    /** Whether a hidden account's post stays because the page is Favorites' and the option is on. */
    static boolean keptInFavorites() {
        return FAVORITES.equals(lastSource) && Config.getBlocked(FAVORITES_KEY, false);
    }

    /** The signed-in account: this run's, else the one saved last, else "" when none has been seen. */
    static String current() {
        String id = account;
        if (id != null) return id;
        String saved = Config.getString(ACCOUNT_KEY, "");
        return saved == null ? "" : saved;
    }

    /** {@code typed} as a username, or null when it isn't one. */
    static String normalize(String typed) {
        if (typed == null) return null;
        String name = typed.trim();
        while (name.startsWith("@")) name = name.substring(1).trim();
        name = name.toLowerCase(Locale.ROOT);
        if (name.isEmpty() || name.length() > MAX_LENGTH) return null;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '.' || c == '_';
            if (!ok) return null;
        }
        return name;
    }

    /** A line's account id and username, or null for a line that isn't one. */
    static String[] entry(String line) {
        int tab = line.indexOf('\t');
        String id = tab < 0 ? "" : line.substring(0, tab).trim();
        String name = normalize(tab < 0 ? line : line.substring(tab + 1));
        return name == null ? null : new String[] {id, name};
    }

    private static List<String> lines(String raw) {
        List<String> lines = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return lines;
        for (String line : raw.split("\n")) {
            if (!line.trim().isEmpty()) lines.add(line);
        }
        return lines;
    }

    /** The names {@code raw} keeps for {@code id} alone, each once, in the order added. */
    static List<String> namesFor(String raw, String id) {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        for (String line : lines(raw)) {
            String[] entry = entry(line);
            if (entry != null && entry[0].equals(id)) names.add(entry[1]);
        }
        return new ArrayList<>(names);
    }

    /** The names hidden for the signed-in account, in the order added. */
    static List<String> list() {
        return namesFor(Config.getString(KEY, ""), current());
    }

    static int count() {
        return list().size();
    }

    /** Hides {@code typed} for the signed-in account; answers the name as kept, or null when it isn't a username. */
    public static String add(String typed) {
        String name = normalize(typed);
        if (name == null) return null;
        synchronized (EDIT) {
            String id = current();
            String raw = Config.getString(KEY, "");
            if (namesFor(raw, id).contains(name)) return name;
            String line = id + "\t" + name;
            Config.putString(KEY, raw == null || raw.isEmpty() ? line : raw + "\n" + line);
        }
        return name;
    }

    /** Shows {@code name}'s posts again for the signed-in account. */
    static void remove(String name) {
        String wanted = normalize(name);
        if (wanted == null) return;
        synchronized (EDIT) {
            String id = current();
            StringBuilder kept = new StringBuilder();
            for (String line : lines(Config.getString(KEY, ""))) {
                String[] entry = entry(line);
                if (entry != null && entry[1].equals(wanted) && entry[0].equals(id)) continue;
                if (kept.length() > 0) kept.append('\n');
                kept.append(line);
            }
            Config.putString(KEY, kept.toString());
        }
    }

    /** Gives the names kept before any account was seen to {@code id}, the first account seen. */
    private static void adoptPending(String id) {
        synchronized (EDIT) {
            String raw = Config.getString(KEY, "");
            if (raw == null || raw.isEmpty()) return;
            StringBuilder adopted = new StringBuilder();
            boolean any = false;
            for (String line : lines(raw)) {
                String[] entry = entry(line);
                if (entry != null && entry[0].isEmpty()) {
                    line = id + "\t" + entry[1];
                    any = true;
                }
                if (adopted.length() > 0) adopted.append('\n');
                adopted.append(line);
            }
            if (any) Config.putString(KEY, adopted.toString());
        }
    }

    /** The names the feed leaves out now, parsed once per change of the list or the account. */
    static Set<String> hidden() {
        String raw = Config.getString(KEY, "");
        String id = current();
        Snapshot last = snapshot;
        if (last != null && last.raw.equals(raw) && last.account.equals(id)) return last.names;
        Set<String> names = raw == null || raw.isEmpty()
                ? Collections.<String>emptySet()
                : Collections.unmodifiableSet(new HashSet<>(namesFor(raw, id)));
        snapshot = new Snapshot(raw == null ? "" : raw, id, names);
        return names;
    }

    static boolean hides(String username) {
        if (username == null) return false;
        Set<String> names = hidden();
        return !names.isEmpty() && names.contains(username.toLowerCase(Locale.ROOT));
    }

    static String summary() {
        int n = count();
        return n == 0 ? "None" : n + (n == 1 ? " account" : " accounts");
    }
}
