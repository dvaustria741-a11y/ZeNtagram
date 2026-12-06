package com.feurstagram.extension;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Plain-Java checks for the pure helpers; run from the repo root with:
 *   java -m jdk.compiler/com.sun.tools.javac.Main -d /tmp/cfn \
 *     extensions/extension/src/main/java/com/feurstagram/extension/CloseFriendsNames.java \
 *     tests/java/com/feurstagram/extension/CloseFriendsNamesCheck.java
 *   java -cp /tmp/cfn com.feurstagram.extension.CloseFriendsNamesCheck
 */
public final class CloseFriendsNamesCheck {
    private static int failed;

    private static void eq(Object expected, Object actual, String what) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        System.out.println((ok ? "PASS  " : "FAIL  ") + what + (ok ? "" : "  expected=" + expected + " actual=" + actual));
        if (!ok) failed++;
    }

    public static void main(String[] args) {
        Set<String> names = new HashSet<>(Arrays.asList("zenkaidev", "a.b_c", "lany"));
        eq("zenkaidev", CloseFriendsNames.match("zenkaidev · 1h", names), "header with dot separator and age");
        eq("zenkaidev", CloseFriendsNames.match("ZenKaiDev", names), "case-insensitive");
        eq("zenkaidev", CloseFriendsNames.match("@zenkaidev", names), "leading at-sign");
        eq("a.b_c", CloseFriendsNames.match("a.b_c • 3m", names), "dots and underscores stay in the word");
        eq(null, CloseFriendsNames.match("zenkaidev2 · 1h", names), "longer name is not a match");
        eq(null, CloseFriendsNames.match("Zen", names), "display name is not a username");
        eq(null, CloseFriendsNames.match("", names), "empty text");
        eq(null, CloseFriendsNames.match(null, names), "null text");
        eq(null, CloseFriendsNames.match("zenkaidev", new HashSet<String>()), "empty list");
        eq("lany", CloseFriendsNames.match("XXL · LANY", names), "any word matches, which is why the bubble is skipped");
        eq(null, CloseFriendsNames.match(new String(new char[5000]).replace('\0', 'x') + " zenkaidev", names),
                "text past the length bound is ignored");

        eq(208, CloseFriendsNames.buttonLeft(200, 8, 52, 1080, 8), "button after the row");
        eq(1020, CloseFriendsNames.buttonLeft(1040, 8, 52, 1080, 8), "clamped inside the host");
        eq(8, CloseFriendsNames.buttonLeft(-50, 8, 52, 1080, 8), "never left of the margin");

        eq(948, CloseFriendsNames.alignRight(1000, 52, 1080, 8), "right-aligned to the bubble edge");
        eq(1020, CloseFriendsNames.alignRight(1200, 52, 1080, 8), "right-aligned, clamped inside the host");

        System.out.println(failed == 0 ? "\nall checks pass" : "\n" + failed + " FAILED");
        if (failed != 0) System.exit(1);
    }
}
