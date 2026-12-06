package com.feurstagram.extension;

/**
 * Extra swatch for the Notes Bubble Editor.
 *
 * The editor flattens its swatch pages into one list and cuts it into pages of 6, so the new
 * color goes after the last stock swatch: it opens a 6th page and no stock swatch moves.
 */
public final class NoteBubbleColors {

    /** Cobalt, 0xFF3D5AFE. */
    static final int COBALT = 0xFF3D5AFE;

    private NoteBubbleColors() {
    }

    /** The stock last page of 6 swatches, then Cobalt. Called in place of the page's array build. */
    public static Integer[] withCobalt(Integer a, Integer b, Integer c, Integer d, Integer e, Integer f) {
        return new Integer[] {a, b, c, d, e, f, COBALT};
    }
}
