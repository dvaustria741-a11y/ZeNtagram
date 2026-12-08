package com.feurstagram.extension;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Extra swatches for the Notes Bubble Editor.
 *
 * The editor flattens its swatch pages into one list and cuts it into pages of 6, so the new
 * colors go after the last stock swatch: page 6 holds six solid colors, page 7 holds six
 * combined colors and page 8 holds the moving color ({@link NoteMovingColor}).
 *
 * A swatch is a single ARGB int, so a combined color is shown as its first color. When a note
 * is posted with that exact first color, {@link #gradient} also writes the whole list of colors
 * into the request. EXPERIMENT: the request key is the field name the response model uses; that
 * the server accepts it as input is not verified.
 *
 * Every bubble and the viewer sheet already draw a gradient when the note's theme carries a
 * color list, so {@link #themeGradient} fills that list in when a theme is built with a combined
 * color's first color and no list of its own. A Settings choice turns that off, to see what the
 * server itself delivers.
 *
 * {@link #injectGradientIntoJson} is the server-side path: it intercepts the finished
 * note_customization JSON string before it hits the wire and injects background_gradient_colors
 * as a JSON array. The server may store and return it to recipients; whether it does is unknown
 * until tested on a second account. The existing {@link #gradient} builder-reflection path is
 * kept as a fallback for builds where the JSON string hook cannot be resolved.
 */
public final class NoteBubbleColors {

    /** Cobalt, Deep Sky, Cyan, Ocean Teal, Emerald, Midnight. All dark enough for white text. */
    static final int[] EXTRA = {
        0xFF3D5AFE, // Cobalt
        0xFF0277BD, // Deep Sky
        0xFF0097A7, // Cyan
        0xFF00838F, // Ocean Teal
        0xFF059669, // Emerald
        0xFF1A237E, // Midnight
    };

    /**
     * Combined colors. The first color of each is its swatch and its identity, so it must not
     * equal any other swatch: Sunset, Aurora, Rainbow, Berry, Ocean, Candy.
     */
    static final int[][] COMBOS = {
        {0xFFFF5E62, 0xFFFF9966},
        {0xFF00C6FF, 0xFF0072FF},
        {0xFFFF3B30, 0xFFFF9500, 0xFFFFCC00, 0xFF34C759, 0xFF007AFF, 0xFFAF52DE},
        {0xFF8E2DE2, 0xFFF953C6},
        {0xFF2193B0, 0xFF6DD5ED},
        {0xFFFF6FD8, 0xFF3813C2},
    };

    private NoteBubbleColors() {
    }

    /**
     * The stock last page of 6 swatches, then the 6 solid, the 6 combined and the moving one. Called in
     * place of the page's array build.
     */
    public static Integer[] withExtraColors(Integer a, Integer b, Integer c, Integer d, Integer e, Integer f) {
        Integer[] out = new Integer[6 + EXTRA.length + COMBOS.length + 1];
        out[0] = a;
        out[1] = b;
        out[2] = c;
        out[3] = d;
        out[4] = e;
        out[5] = f;
        for (int i = 0; i < EXTRA.length; i++) {
            out[6 + i] = EXTRA[i];
        }
        for (int i = 0; i < COMBOS.length; i++) {
            out[6 + EXTRA.length + i] = COMBOS[i][0];
        }
        out[6 + EXTRA.length + COMBOS.length] = NoteMovingColor.SWATCH;
        return out;
    }

    /**
     * Called by the patch right after background_color_hex is written. [builder] is the request
     * builder, [stockHex] the hex just written, [spec] is "listMethod|addMethod|key": the
     * builder's method that opens a list under a key, that list's method that adds a string,
     * and the key. Does nothing unless [stockHex] is the first color of a combined color.
     */
    public static void gradient(Object builder, String stockHex, String spec) {
        try {
            String[] hexes = comboHexes(stockHex);
            if (hexes == null || builder == null || spec == null) return;
            String[] parts = spec.split("\\|", 3);
            if (parts.length != 3) return;

            Method open = builder.getClass().getMethod(parts[0], String.class);
            open.setAccessible(true);
            Object list = open.invoke(builder, parts[2]);
            if (list == null) return;
            Method add = list.getClass().getMethod(parts[1], String.class);
            add.setAccessible(true);
            for (String hex : hexes) {
                add.invoke(list, hex);
            }
        } catch (Throwable ignored) {
            // The note is posted with its first color only.
        }
    }

    /**
     * Server-side gradient injection — JSON string interception path.
     *
     * Called by NoteGradientPatch at every return site of the method that serializes
     * note_customization to a JSON string, before that string reaches the POST body.
     *
     * Reads background_color_hex from the JSON itself to decide whether to inject.
     * If the hex is the first color of a COMBO, injects background_gradient_colors as a
     * JSON array of the combo's hex strings.
     *
     * Skips injection when:
     *   - The JSON already carries a server-provided gradient (non-marked, length >= 2).
     *     Counts the server list for the Settings display and returns the JSON unchanged.
     *   - The hex is not a combo color.
     *   - Parsing fails for any reason (returns json unchanged — never throws).
     *
     * UNKNOWN: whether the server accepts background_gradient_colors as an input field,
     * stores it, and returns it to recipients. Verify on a second account after the first
     * successful build. The NoteThemeProbe in Settings shows what the server sends back.
     */
    public static String injectGradientIntoJson(String json) {
        try {
            if (json == null || json.isEmpty()) return json;

            JSONObject obj = new JSONObject(json);

            // Read background_color_hex from the JSON — no extra parameters needed.
            String backgroundHex = obj.optString("background_color_hex", null);
            if (backgroundHex == null || backgroundHex.isEmpty()) return json;

            String[] hexes = comboHexes(backgroundHex);
            if (hexes == null || hexes.length < 2) return json;

            // If background_gradient_colors is already present, check its origin.
            if (obj.has("background_gradient_colors")) {
                JSONArray existing = obj.optJSONArray("background_gradient_colors");
                if (existing != null && existing.length() >= 2) {
                    // Check if it's a server list (not marked by us with alpha FE).
                    String first = existing.optString(0, "");
                    if (!first.startsWith("#FE")) {
                        // Server delivered a real gradient — count it and leave it.
                        countServerList();
                        return json;
                    }
                    // Otherwise it's our own marked list — replace it with the fresh one below.
                }
            }

            // Inject the gradient as a JSON array.
            JSONArray gradient = new JSONArray();
            for (String hex : hexes) gradient.put(hex);
            obj.put("background_gradient_colors", gradient);
            return obj.toString();

        } catch (Throwable t) {
            // Never break the note post — return original JSON untouched.
            return json;
        }
    }

    /**
     * Called by the patch at the start of the NoteCustomTheme constructor with its background hex
     * and its list of gradient hexes. Returns the list to store. Never throws.
     *
     * A list this phone filled in is marked: its hexes start with alpha FE instead of FF, which
     * looks the same. The app saves themes, so a filled list comes back later; the mark tells it
     * apart from a list the server sent. With "only what the server sends" on, marked lists are
     * dropped and only a server list is shown; every server list for a combined color is counted.
     */
    @SuppressWarnings("rawtypes")
    public static List themeGradient(String background, List stock) {
        try {
            int[] combo = comboForHex(background);
            boolean moving = combo == null && isMovingHex(background);
            if (moving) combo = NoteMovingColor.STOPS;
            if (combo == null) return stock;

            boolean ours = isMarked(stock);
            if (stock != null && stock.size() >= 2 && !ours) {
                if (!moving) countServerList();
                return stock;
            }
            if (paintsHere()) {
                return ours ? stock : Arrays.asList(markedHexes(combo));
            }
            // Only what the server sends. The one exception is the note you just posted: the
            // app builds its theme from the editor with a list of just the swatch color, and
            // shows it until the server's copy arrives. Show what was posted, so your own bubble
            // matches what others get. Marked, so it is dropped again when the app loads it back.
            if (isEditorList(stock, background)) return Arrays.asList(markedHexes(combo));
            return ours ? null : stock;
        } catch (Throwable t) {
            return stock;
        }
    }

    static final String KEY_PAINT = "note_combo_paint";
    private static final String SERVER_ONLY = "server";

    /** True unless the user chose to see only what the server delivers. */
    static boolean paintsHere() {
        try {
            return !SERVER_ONLY.equals(Config.getString(KEY_PAINT, ""));
        } catch (Throwable t) {
            return true;
        }
    }

    static final String KEY_SERVER_LISTS = "note_combo_server_lists";

    static String paintLabel() {
        String mode = paintsHere() ? "Painted on this phone" : "Only what the server sends (test)";
        return mode + " · server color lists seen: " + serverListsSeen();
    }

    /** How often a note with a combined color came with a color list from the server. */
    static long serverListsSeen() {
        try {
            return Config.getLong(KEY_SERVER_LISTS, 0L);
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static void countServerList() {
        try {
            Config.putLong(KEY_SERVER_LISTS, serverListsSeen() + 1L);
        } catch (Throwable ignored) {
            // The count is only for the test.
        }
    }

    static void pickPaint(Context context, Runnable changed) {
        String[] labels = {"Painted on this phone", "Only what the server sends (test)"};
        NoteMusicDialog.show(context, "Combined colors", labels, paintsHere() ? 0 : 1, which -> {
            Config.putString(KEY_PAINT, which == 0 ? "" : SERVER_ONLY);
            changed.run();
        });
    }

    // --- Pure functions -----------------------------------------------------------------

    /** True when [background] is the moving color's swatch. It is a gradient on every screen but moves only in the old ones. */
    static boolean isMovingHex(String background) {
        return parseArgb(background) == (NoteMovingColor.SWATCH & 0xFFFFFFFFL);
    }

    /** The combined color whose first color is the hex [background], or null. */
    static int[] comboForHex(String background) {
        long argb = parseArgb(background);
        return argb < 0L ? null : comboFor((int) argb);
    }

    /** The colors of [combo] as "#FExxxxxx": this phone's own marker, alpha FE instead of FF. */
    static String[] markedHexes(int[] combo) {
        String[] out = new String[combo.length];
        for (int i = 0; i < combo.length; i++) {
            out[i] = String.format(Locale.US, "#FE%06X", combo[i] & 0xFFFFFF);
        }
        return out;
    }

    /** True when [list] holds exactly one hex and it is the background: the editor's own list. */
    @SuppressWarnings("rawtypes")
    static boolean isEditorList(List list, String background) {
        if (list == null || list.size() != 1 || !(list.get(0) instanceof String)) return false;
        long only = parseArgb((String) list.get(0));
        return only >= 0L && only == parseArgb(background);
    }

    /** True when [list] is a list this phone filled in. */
    @SuppressWarnings("rawtypes")
    static boolean isMarked(List list) {
        if (list == null || list.isEmpty() || !(list.get(0) instanceof String)) return false;
        String first = (String) list.get(0);
        return first.length() == 9 && first.startsWith("#FE");
    }

    /** The colors of the combined color whose first color is [argb], or null. */
    static int[] comboFor(int argb) {
        for (int[] combo : COMBOS) {
            if (combo[0] == argb) return combo;
        }
        return null;
    }

    /** The hex list of the combined color whose first color is [stockHex], in the same format. */
    static String[] comboHexes(String stockHex) {
        long argb = parseArgb(stockHex);
        if (argb < 0L) return null;
        for (int[] combo : COMBOS) {
            if ((combo[0] & 0xFFFFFFFFL) == argb) {
                boolean withAlpha = stockHex.length() == 9;
                String[] out = new String[combo.length];
                for (int i = 0; i < combo.length; i++) {
                    out[i] = withAlpha
                            ? String.format(Locale.US, "#%08X", combo[i])
                            : String.format(Locale.US, "#%06X", combo[i] & 0xFFFFFF);
                }
                return out;
            }
        }
        return null;
    }

    /** "#RRGGBB" or "#AARRGGBB" to an unsigned ARGB value, or -1 when it is neither. */
    static long parseArgb(String hex) {
        if (hex == null) return -1L;
        String t = hex.startsWith("#") ? hex.substring(1) : hex;
        try {
            if (t.length() == 6) return 0xFF000000L | Long.parseLong(t, 16);
            if (t.length() == 8) return Long.parseLong(t, 16);
        } catch (NumberFormatException e) {
            return -1L;
        }
        return -1L;
    }
}
