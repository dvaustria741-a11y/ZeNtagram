package com.feurstagram.extension;

/**
 * Plain-Java checks for NoteEmoji; run from the repo root with:
 *   java -m jdk.compiler/com.sun.tools.javac.Main -d /tmp/nem \
 *     extensions/extension/src/main/java/com/feurstagram/extension/NoteEmoji.java \
 *     tests/java/com/feurstagram/extension/NoteEmojiCheck.java
 *   java -cp /tmp/nem com.feurstagram.extension.NoteEmojiCheck
 */
public final class NoteEmojiCheck {
    private static int failed;

    private static void eq(Object expected, Object actual, String what) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        System.out.println((ok ? "PASS  " : "FAIL  ") + what + (ok ? "" : "  expected=" + expected + " actual=" + actual));
        if (!ok) failed++;
    }

    public static void main(String[] args) {
        eq("\uD83D\uDE0A", NoteEmoji.clean("\uD83D\uDE0A"), "one face");
        eq("\uD83D\uDE0A", NoteEmoji.clean("  \uD83D\uDE0A \n"), "trimmed");
        eq("\u2764\uFE0F", NoteEmoji.clean("\u2764\uFE0F"), "heart with variation selector");
        eq("\uD83D\uDC4D\uD83C\uDFFD", NoteEmoji.clean("\uD83D\uDC4D\uD83C\uDFFD"), "thumb with skin tone");
        eq("\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67", NoteEmoji.clean("\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"),
                "zero width joiner family");
        eq("\uD83C\uDDF5\uD83C\uDDED", NoteEmoji.clean("\uD83C\uDDF5\uD83C\uDDED"), "flag from two regional indicators");
        eq("1\uFE0F\u20E3", NoteEmoji.clean("1\uFE0F\u20E3"), "keycap");
        eq("\u2B50", NoteEmoji.clean("\u2B50"), "star");

        eq(null, NoteEmoji.clean(null), "null");
        eq(null, NoteEmoji.clean(""), "empty");
        eq(null, NoteEmoji.clean("   "), "blank");
        eq(null, NoteEmoji.clean("a"), "letter");
        eq(null, NoteEmoji.clean("1"), "digit without keycap");
        eq(null, NoteEmoji.clean("\uD83D\uDE0Aa"), "emoji and letter");
        eq(null, NoteEmoji.clean("\uD83D\uDE0A \uD83D\uDE0A"), "inner space");
        eq(null, NoteEmoji.clean("\u200D"), "joiner alone");
        eq(null, NoteEmoji.clean("\uFE0F"), "selector alone");
        StringBuilder long33 = new StringBuilder();
        for (int i = 0; i < 17; i++) long33.append("\uD83D\uDE0A");
        eq(null, NoteEmoji.clean(long33.toString()), "over the unit limit (34 units)");
        eq(32, NoteEmoji.MAX_UNITS, "limit value");

        System.out.println(failed == 0 ? "\nALL PASS" : "\n" + failed + " FAILED");
        System.exit(failed == 0 ? 0 : 1);
    }
}
