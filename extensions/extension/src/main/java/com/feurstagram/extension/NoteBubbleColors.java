package com.feurstagram.extension;

import android.content.Context;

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

    // --- Customization ID mapping (non-local gradient path) ---------------------

    /**
     * Config key for the combo-color-to-customization-id map.
     * Format: "hexColor1:id1,hexColor2:id2,...".
     * Written by recordComboId() when NoteThemeProbe sees a server theme whose background
     * matches a COMBO first color. Read by customizationId() at POST time.
     */
    static final String KEY_COMBO_IDS = "note_combo_ids";

    /**
     * Returns the server-side customization_id for the combo color whose first color is [hex],
     * when NoteThemeProbe has seen and stored one. Returns null when no mapping is known.
     *
     * Once a mapping exists, the next note posted with that combo color will carry the real
     * server id. The server then resolves the full gradient theme — including
     * background_color_gradient_hexes — and returns it to every client, including stock
     * Instagram, making the gradient visible to recipients without ZeNtagram.
     */
    public static String customizationId(String hex) {
        try {
            if (comboForHex(hex) == null) return null;
            String map = Config.getString(KEY_COMBO_IDS, "");
            if (map.isEmpty()) return null;
            for (String entry : map.split(",")) {
                String[] parts = entry.split(":", 2);
                if (parts.length == 2 && parts[0].equals(hex)) return parts[1];
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Called by NoteThemeProbe when it observes a server theme. When [background] is the
     * first color of a COMBO and [id] is non-null, persists the mapping so injectCustomizationId
     * can use it on the next post with this combo color. Silently updates stale mappings.
     * Never throws.
     */
    public static void recordComboId(String background, String id) {
        try {
            if (background == null || id == null || id.isEmpty()) return;
            if (comboForHex(background) == null) return;
            String existing = Config.getString(KEY_COMBO_IDS, "");
            if (!existing.isEmpty()) {
                for (String entry : existing.split(",")) {
                    String[] parts = entry.split(":", 2);
                    if (parts.length == 2 && parts[0].equals(background)) {
                        if (parts[1].equals(id)) return;
                        Config.putString(KEY_COMBO_IDS, existing.replace(entry, background + ":" + id));
                        return;
                    }
                }
            }
            Config.putString(KEY_COMBO_IDS,
                existing.isEmpty() ? background + ":" + id : existing + "," + background + ":" + id);
        } catch (Throwable ignored) {}
    }

    /**
     * Injects customization_id into the note creation request using the probe-collected mapping.
     *
     * Called by NoteComboColorPatch immediately after gradient(), with the same registers:
     *   builder      — the request builder instance (LX/01dp at build time)
     *   backgroundHex — the background_color_hex just written to the request
     *   putMethodName — the obfuscated static put method name on the builder (e.g. "A00")
     *
     * Uses reflection on the builder class so the patch does not hard-code the obfuscated
     * method name. The put method signature is (builderClass, Object, String) -> V, static.
     * Does nothing — and never throws — when no mapping is known for this hex.
     */
    public static void injectCustomizationId(Object builder, String backgroundHex, String putMethodName) {
        try {
            String id = customizationId(backgroundHex);
            if (id == null || builder == null || putMethodName == null) return;
            java.lang.reflect.Method put = builder.getClass().getMethod(
                putMethodName, builder.getClass(), Object.class, String.class);
            put.setAccessible(true);
            put.invoke(null, builder, id, "customization_id");
        } catch (Throwable ignored) {
            // The note is posted without customization_id; gradient hexes path still runs.
        }
    }
}
