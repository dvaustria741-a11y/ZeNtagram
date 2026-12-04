package com.feurstagram.extension;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Hidden accounts: usernames whose posts the home feed leaves out. The list is
 * one line per username in {@link #KEY}. A username is matched the way
 * Instagram writes it: lower case, trimmed, without a leading @. The feed
 * parser asks {@link Block#filterFeedMedia} about every post, which asks here.
 */
final class HiddenAccounts {
    static final String KEY = "hidden_accounts";

    /** The longest username Instagram allows. */
    static final int MAX_LENGTH = 30;

    private static final class Snapshot {
        final String raw;
        final Set<String> names;

        Snapshot(String raw, Set<String> names) {
            this.raw = raw;
            this.names = names;
        }
    }

    private static volatile Snapshot snapshot;

    private HiddenAccounts() {
    }

    /**
     * The username of whoever posted {@code media}, an Instagram Media, or null
     * when it doesn't say. The patch writes the body, which reads the post's user
     * and that user's username. Null as built.
     */
    static String authorOfMedia(Object media) {
        return null;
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

    /** The names in {@code raw}, each once, in the order added. */
    static List<String> parse(String raw) {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        if (raw != null && !raw.isEmpty()) {
            for (String line : raw.split("\n")) {
                String name = normalize(line);
                if (name != null) names.add(name);
            }
        }
        return new ArrayList<>(names);
    }

    static String serialize(List<String> names) {
        StringBuilder out = new StringBuilder();
        for (String name : names) {
            if (out.length() > 0) out.append('\n');
            out.append(name);
        }
        return out.toString();
    }

    static List<String> list() {
        return parse(Config.getString(KEY, ""));
    }

    static int count() {
        return list().size();
    }

    /** Adds {@code typed}; answers the name as kept, or null when it isn't a username. */
    static synchronized String add(String typed) {
        String name = normalize(typed);
        if (name == null) return null;
        List<String> names = list();
        if (!names.contains(name)) {
            names.add(name);
            Config.putString(KEY, serialize(names));
        }
        return name;
    }

    static synchronized void remove(String name) {
        String wanted = normalize(name);
        if (wanted == null) return;
        List<String> names = list();
        if (names.remove(wanted)) Config.putString(KEY, serialize(names));
    }

    /** The names the feed leaves out now, parsed once per change of the list. */
    static Set<String> hidden() {
        String raw = Config.getString(KEY, "");
        Snapshot last = snapshot;
        if (last != null && last.raw.equals(raw)) return last.names;
        Set<String> names = raw == null || raw.isEmpty()
                ? Collections.<String>emptySet()
                : Collections.unmodifiableSet(new HashSet<>(parse(raw)));
        snapshot = new Snapshot(raw == null ? "" : raw, names);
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
