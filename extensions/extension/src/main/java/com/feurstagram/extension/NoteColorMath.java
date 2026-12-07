package com.feurstagram.extension;

import java.util.List;
import java.util.Locale;

/**
 * Pure helpers for the Notes bubble color lists. No Android classes, so they run in plain Java
 * (see tests/java/com/feurstagram/extension/NoteColorMathCheck.java).
 */
final class NoteColorMath {

    private NoteColorMath() {}

    /**
     * True when [colors] holds exactly the colors of [expected], in the same order, comparing the
     * red, green and blue parts only. A color is an Integer (ARGB, as the bubble view gets it) or a
     * "#RRGGBB" / "#AARRGGBB" string (as the theme holds it). Alpha is ignored on purpose: this
     * phone marks the lists it fills in with alpha FE (see NoteBubbleColors), and a list the server
     * sends back carries FF.
     */
    static boolean sameRgb(List<?> colors, int[] expected) {
        if (colors == null || expected == null || colors.size() != expected.length) return false;
        for (int i = 0; i < expected.length; i++) {
            long rgb = rgbOf(colors.get(i));
            if (rgb < 0L || rgb != (expected[i] & 0xFFFFFF)) return false;
        }
        return true;
    }

    /** The red, green and blue parts of [color] (0 to 0xFFFFFF), or -1 when it is not a color. */
    static long rgbOf(Object color) {
        if (color instanceof Integer) return ((Integer) color) & 0xFFFFFF;
        if (!(color instanceof String)) return -1L;
        String text = (String) color;
        String t = text.startsWith("#") ? text.substring(1) : text;
        if (t.length() != 6 && t.length() != 8) return -1L;
        try {
            return Long.parseLong(t, 16) & 0xFFFFFF;
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    /** [colors] as hex strings: "#AARRGGBB" with [withAlpha], else "#RRGGBB". */
    static String[] hexes(int[] colors, boolean withAlpha) {
        String[] out = new String[colors.length];
        for (int i = 0; i < colors.length; i++) {
            out[i] = withAlpha
                    ? String.format(Locale.US, "#%08X", colors[i])
                    : String.format(Locale.US, "#%06X", colors[i] & 0xFFFFFF);
        }
        return out;
    }
}
