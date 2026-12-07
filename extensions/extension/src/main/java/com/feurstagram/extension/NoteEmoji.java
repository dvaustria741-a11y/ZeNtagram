package com.feurstagram.extension;

/**
 * Checks the text typed for a Notes bubble emoji. Pure Java, no Android classes.
 *
 * The note request carries the emoji as a plain string ({@code custom_emoji}). This check only
 * keeps obvious non-emoji text out (letters, spaces, symbols outside the emoji blocks). It is a
 * range table, not the full Unicode emoji data, so a rare new emoji can be refused here. Whether
 * the server accepts a given emoji is decided by the server and is unverified.
 */
final class NoteEmoji {

    /** UTF-16 units. Long enough for a family or flag sequence, short enough to be one emoji. */
    static final int MAX_UNITS = 32;

    private static final int ZWJ = 0x200D;
    private static final int KEYCAP = 0x20E3;

    private NoteEmoji() {}

    /** The trimmed emoji, or null when [input] is empty, too long or holds anything else. */
    static String clean(String input) {
        if (input == null) return null;
        String text = input.trim();
        if (text.isEmpty() || text.length() > MAX_UNITS) return null;
        boolean keycap = text.indexOf(KEYCAP) >= 0;
        boolean found = false;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (isEmoji(cp)) {
                found = true;
            } else if (isModifier(cp)) {
                continue;
            } else if (keycap && isKeycapBase(cp)) {
                found = true;
            } else {
                return null;
            }
        }
        return found ? text : null;
    }

    /** Joiner, variation selectors, combining keycap and tag characters used inside sequences. */
    static boolean isModifier(int cp) {
        return cp == ZWJ || cp == KEYCAP || cp == 0xFE0F || cp == 0xFE0E
                || (cp >= 0xE0020 && cp <= 0xE007F);
    }

    private static boolean isKeycapBase(int cp) {
        return cp == '#' || cp == '*' || (cp >= '0' && cp <= '9');
    }

    static boolean isEmoji(int cp) {
        if (cp >= 0x1F000 && cp <= 0x1FAFF) return true; // pictographs, flags, skin tones, faces
        if (cp >= 0x2600 && cp <= 0x27BF) return true;   // misc symbols and dingbats
        if (cp >= 0x2300 && cp <= 0x23FF) return true;   // watch, hourglass, keyboard
        switch (cp) {
            case 0x00A9: case 0x00AE: case 0x203C: case 0x2049: case 0x2122: case 0x2139:
            case 0x24C2: case 0x25B6: case 0x25C0: case 0x2934: case 0x2935: case 0x3030:
            case 0x303D: case 0x3297: case 0x3299: case 0x2B50: case 0x2B55: case 0x2B1B:
            case 0x2B1C:
                return true;
            default:
                break;
        }
        return (cp >= 0x2194 && cp <= 0x2199) || cp == 0x21A9 || cp == 0x21AA
                || cp == 0x25AA || cp == 0x25AB || (cp >= 0x25FB && cp <= 0x25FE)
                || (cp >= 0x2B05 && cp <= 0x2B07);
    }
}
