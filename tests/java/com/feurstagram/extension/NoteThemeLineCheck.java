package com.feurstagram.extension;

import java.util.Arrays;
import java.util.Collections;

/**
 * Plain-Java checks for NoteThemeLine; run from the repo root with:
 *   java -m jdk.compiler/com.sun.tools.javac.Main -d /tmp/ntl \
 *     extensions/extension/src/main/java/com/feurstagram/extension/NoteThemeLine.java \
 *     tests/java/com/feurstagram/extension/NoteThemeLineCheck.java
 *   java -cp /tmp/ntl com.feurstagram.extension.NoteThemeLineCheck
 */
public final class NoteThemeLineCheck {
    private static int failed;

    private static void eq(Object expected, Object actual, String what) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        System.out.println((ok ? "PASS  " : "FAIL  ") + what + (ok ? "" : "  expected=" + expected + " actual=" + actual));
        if (!ok) failed++;
    }

    public static void main(String[] args) {
        // A plain custom color is not interesting; each server-side extra makes a theme interesting.
        eq(false, NoteThemeLine.interesting(null, null, null, false, null), "plain theme");
        eq(false, NoteThemeLine.interesting("", "", "", false, Collections.singletonList("#7C4DFF")), "empty strings and a one color list");
        eq(true, NoteThemeLine.interesting("abc", null, null, false, null), "customization id");
        eq(true, NoteThemeLine.interesting(null, "EFFECT/x", null, false, null), "effect");
        eq(true, NoteThemeLine.interesting(null, null, "#FFFFFF", false, null), "stroke color");
        eq(true, NoteThemeLine.interesting(null, null, null, true, null), "attribution");
        eq(true, NoteThemeLine.interesting(null, null, null, false, Arrays.asList("#111111", "#222222")), "two color list");

        eq("activation=A bg=#112233 id=42 list=[#111111,#222222] uses=3",
                NoteThemeLine.format("A", null, null, "#112233", null, "42", null, null, null,
                        Arrays.asList("#111111", "#222222"), false, "3"),
                "format keeps set fields in a fixed order");
        eq("", NoteThemeLine.format(null, null, null, null, null, null, null, null, null, null, false, null), "format of nothing");
        eq("bg=#1 attribution=yes", NoteThemeLine.format(null, null, null, "#1", null, null, null, null, null, null, true, null),
                "attribution flag");

        eq("b\na", NoteThemeLine.push("a", "b", 10, 1000), "new line goes first");
        eq("a\nb", NoteThemeLine.push("b\na", "a", 10, 1000), "a repeated line moves to the front");
        eq("c\nb", NoteThemeLine.push("b\na", "c", 2, 1000), "line limit drops the oldest");
        eq("c\nb", NoteThemeLine.push("b\naaaaaaaaaa", "c", 10, 5), "char limit drops the oldest");
        eq("x", NoteThemeLine.push(null, "x", 10, 1000), "empty log");
        eq("a", NoteThemeLine.push("a", "", 10, 1000), "empty line changes nothing");
        eq("", NoteThemeLine.push(null, null, 10, 1000), "null both");

        eq(0, NoteThemeLine.count(null), "count of null");
        eq(0, NoteThemeLine.count(""), "count of empty");
        eq(2, NoteThemeLine.count("a\nb"), "count of two");

        System.out.println(failed == 0 ? "\nall checks pass" : "\n" + failed + " FAILED");
        if (failed != 0) System.exit(1);
    }
}
