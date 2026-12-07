package com.feurstagram.extension;

import java.util.List;

/**
 * Pure helpers for the Notes theme probe. No Android classes, so they run in plain Java
 * (see tests/java/com/feurstagram/extension/NoteThemeLineCheck.java).
 */
final class NoteThemeLine {

    private NoteThemeLine() {}

    /**
     * True when a theme carries something a plain custom color does not: a customization id, an
     * effect, a stroke color, an attribution, or a list of two or more gradient colors. Those are
     * the themes the server itself defines, which is what the probe is looking for.
     */
    static boolean interesting(String id, String effect, String stroke, boolean attribution, List<?> list) {
        return present(id) || present(effect) || present(stroke) || attribution
                || (list != null && list.size() >= 2);
    }

    /** One line holding every field that is set, as "key=value" pairs. */
    static String format(String activation, String effect, String font, String background, String emoji,
                         String id, String secondary, String stroke, String text, List<?> list,
                         boolean attribution, String numUses) {
        StringBuilder out = new StringBuilder();
        add(out, "activation", activation);
        add(out, "effect", effect);
        add(out, "font", font);
        add(out, "bg", background);
        add(out, "text", text);
        add(out, "secondary", secondary);
        add(out, "stroke", stroke);
        add(out, "emoji", emoji);
        add(out, "id", id);
        if (list != null) {
            StringBuilder colors = new StringBuilder();
            for (Object color : list) {
                if (colors.length() > 0) colors.append(',');
                colors.append(color);
            }
            add(out, "list", "[" + colors + "]");
        }
        if (attribution) add(out, "attribution", "yes");
        add(out, "uses", numUses);
        return out.toString();
    }

    /**
     * [log] with [line] first. A line already in the log moves to the front instead of repeating.
     * The log keeps at most [maxLines] lines and [maxChars] characters; the oldest go first.
     */
    static String push(String log, String line, int maxLines, int maxChars) {
        if (line == null || line.isEmpty()) return log == null ? "" : log;
        StringBuilder out = new StringBuilder(line);
        int lines = 1;
        if (log != null && !log.isEmpty()) {
            for (String old : log.split("\n")) {
                if (old.isEmpty() || old.equals(line)) continue;
                if (lines >= maxLines || out.length() + 1 + old.length() > maxChars) break;
                out.append('\n').append(old);
                lines++;
            }
        }
        return out.toString();
    }

    /** Number of lines in [log]. */
    static int count(String log) {
        if (log == null || log.isEmpty()) return 0;
        int n = 0;
        for (String line : log.split("\n")) {
            if (!line.isEmpty()) n++;
        }
        return n;
    }

    private static boolean present(String value) {
        return value != null && !value.isEmpty();
    }

    private static void add(StringBuilder out, String key, String value) {
        if (!present(value)) return;
        if (out.length() > 0) out.append(' ');
        out.append(key).append('=').append(value);
    }
}
