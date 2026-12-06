package com.feurstagram.extension;

/**
 * Extra swatches for the Notes Bubble Editor.
 *
 * The editor flattens its swatch pages into one list and cuts it into pages of 6, so the new
 * colors go after the last stock swatch: they fill a 6th page and no stock swatch moves.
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

    private NoteBubbleColors() {
    }

    /** The stock last page of 6 swatches, then the 6 extra ones. Called in place of the page's array build. */
    public static Integer[] withExtraColors(Integer a, Integer b, Integer c, Integer d, Integer e, Integer f) {
        Integer[] out = new Integer[6 + EXTRA.length];
        out[0] = a;
        out[1] = b;
        out[2] = c;
        out[3] = d;
        out[4] = e;
        out[5] = f;
        for (int i = 0; i < EXTRA.length; i++) {
            out[6 + i] = EXTRA[i];
        }
        return out;
    }
}
