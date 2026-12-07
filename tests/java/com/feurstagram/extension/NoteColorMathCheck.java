package com.feurstagram.extension;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Plain-Java checks for NoteColorMath; run from the repo root with:
 *   java -m jdk.compiler/com.sun.tools.javac.Main -d /tmp/ncm \
 *     extensions/extension/src/main/java/com/feurstagram/extension/NoteColorMath.java \
 *     tests/java/com/feurstagram/extension/NoteColorMathCheck.java
 *   java -cp /tmp/ncm com.feurstagram.extension.NoteColorMathCheck
 */
public final class NoteColorMathCheck {
    private static int failed;

    /** The stops of NoteMovingColor.STOPS, copied here because that class needs Android. */
    private static final int[] STOPS = {0xFF00E5FF, 0xFF2979FF, 0xFF8E2DE2, 0xFFFF4FD8};

    private static void eq(Object expected, Object actual, String what) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        System.out.println((ok ? "PASS  " : "FAIL  ") + what + (ok ? "" : "  expected=" + expected + " actual=" + actual));
        if (!ok) failed++;
    }

    public static void main(String[] args) {
        // What the tray bubble gets after a post: the theme's marked list, parsed to ints.
        List<Object> marked = Arrays.asList(0xFE00E5FF, 0xFE2979FF, 0xFE8E2DE2, 0xFEFF4FD8);
        eq(true, NoteColorMath.sameRgb(marked, STOPS), "marked ints (alpha FE) match the loop stops");

        List<Object> server = Arrays.asList(0xFF00E5FF, 0xFF2979FF, 0xFF8E2DE2, 0xFFFF4FD8);
        eq(true, NoteColorMath.sameRgb(server, STOPS), "server ints (alpha FF) match the loop stops");

        List<Object> hexes = Arrays.asList("#FE00E5FF", "#2979FF", "#FF8E2DE2", "#FEFF4FD8");
        eq(true, NoteColorMath.sameRgb(hexes, STOPS), "hex strings with and without alpha match");

        eq(false, NoteColorMath.sameRgb(Arrays.asList(0xFF00E5FF, 0xFF2979FF, 0xFF8E2DE2), STOPS), "shorter list");
        eq(false, NoteColorMath.sameRgb(Arrays.asList(0xFF2979FF, 0xFF00E5FF, 0xFF8E2DE2, 0xFFFF4FD8), STOPS), "same colors, other order");
        eq(false, NoteColorMath.sameRgb(Arrays.asList(0xFF00E5FF, 0xFF2979FF, 0xFF8E2DE2, 0xFFFF4FD9), STOPS), "one channel off");
        eq(false, NoteColorMath.sameRgb(Collections.emptyList(), STOPS), "empty list");
        eq(false, NoteColorMath.sameRgb(null, STOPS), "null list");
        eq(false, NoteColorMath.sameRgb(marked, null), "null expected");
        eq(false, NoteColorMath.sameRgb(Arrays.asList("#ZZZZZZ", "#2979FF", "#8E2DE2", "#FF4FD8"), STOPS), "not a hex");
        eq(false, NoteColorMath.sameRgb(Arrays.asList(1.5, 2, 3, 4), STOPS), "not colors at all");

        eq(0x00E5FFL, NoteColorMath.rgbOf(0xFE00E5FF), "rgb of an int drops alpha");
        eq(0x2979FFL, NoteColorMath.rgbOf("#2979FF"), "rgb of #RRGGBB");
        eq(0x2979FFL, NoteColorMath.rgbOf("#FE2979FF"), "rgb of #AARRGGBB");
        eq(-1L, NoteColorMath.rgbOf("#12345"), "bad length");
        eq(-1L, NoteColorMath.rgbOf(null), "null color");

        eq("#FE00E5FF", NoteColorMath.hexes(new int[] {0xFE00E5FF}, true)[0], "hex with alpha");
        eq("#00E5FF", NoteColorMath.hexes(new int[] {0xFE00E5FF}, false)[0], "hex without alpha");

        System.out.println(failed == 0 ? "\nall checks pass" : "\n" + failed + " FAILED");
        if (failed != 0) System.exit(1);
    }
}
