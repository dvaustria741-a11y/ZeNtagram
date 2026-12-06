package com.feurstagram.extension;

import java.util.Collection;
import java.util.Locale;

/** Pure text matching for {@link CloseFriendsButton}; no Android types, so it is checkable off-device. */
final class CloseFriendsNames {

    private CloseFriendsNames() {}

    /**
     * The first word of {@code text} that is a name in {@code lowerNames}, lower-cased, else null.
     * Words are runs of letters, digits, dots, underscores and a leading at-sign, so a header such as
     * "zenkaidev · 1h" yields "zenkaidev". {@code lowerNames} must already be lower-case.
     */
    static String match(CharSequence text, Collection<String> lowerNames) {
        if (text == null || lowerNames == null || lowerNames.isEmpty()) return null;
        int length = Math.min(text.length(), 200);
        int start = -1;
        for (int i = 0; i <= length; i++) {
            boolean word = i < length && isWordChar(text.charAt(i));
            if (word && start < 0) start = i;
            if (!word && start >= 0) {
                String candidate = text.subSequence(start, i).toString();
                if (candidate.startsWith("@")) candidate = candidate.substring(1);
                candidate = candidate.toLowerCase(Locale.ROOT);
                if (!candidate.isEmpty() && lowerNames.contains(candidate)) return candidate;
                start = -1;
            }
        }
        return null;
    }

    private static boolean isWordChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                || c == '.' || c == '_' || c == '@';
    }

    /** Where a button goes after a row: past its right edge by {@code gap}, kept inside {@code hostWidth}. */
    static int buttonLeft(int rowRight, int gap, int buttonWidth, int hostWidth, int margin) {
        int wanted = rowRight + gap;
        int most = hostWidth - buttonWidth - margin;
        return Math.max(margin, Math.min(wanted, most));
    }

    /** Left edge of a button of {@code width} whose right edge sits at {@code rightEdge}, kept inside the host. */
    static int alignRight(int rightEdge, int width, int hostWidth, int margin) {
        return buttonLeft(rightEdge - width, 0, width, hostWidth, margin);
    }
}
