package com.feurstagram.extension;

/**
 * Pure rules for the Notes music clip length. No Android types, so every method can be
 * checked off-device.
 *
 * Stored value: seconds, or {@link #FULL_SONG} (0) for the whole track.
 * All times are milliseconds, the unit of the track length the sheet reads.
 */
final class NoteMusicClip {

    static final int DEFAULT_SECONDS = 60;
    static final int FULL_SONG = 0;
    static final int[] SECONDS = {15, 30, 45, 60, 90, FULL_SONG};

    /**
     * Returned by {@link #clipMs(int, long)} when the track length is unknown. It is larger
     * than any track length, so the sheet's own "cap above track length" branch skips the
     * write and keeps what it had before, exactly as the stock code does.
     */
    static final int UNKNOWN_TRACK = Integer.MAX_VALUE;

    /** Field and method names the patch resolved in this Instagram build. */
    static final int LAYOUT_PARTS = 8;

    private NoteMusicClip() {}

    /** A stored value to one of the listed choices; the default for anything else. */
    static int normalizeSeconds(long stored) {
        for (int allowed : SECONDS) {
            if (allowed == stored) return allowed;
        }
        return DEFAULT_SECONDS;
    }

    /** Clip length in ms for a track of {@code trackMs}: the choice, never beyond the track. */
    static int clipMs(int trackMs, long storedSeconds) {
        if (trackMs <= 0) return UNKNOWN_TRACK;
        int seconds = normalizeSeconds(storedSeconds);
        if (seconds == FULL_SONG) return trackMs;
        return (int) Math.min(seconds * 1000L, (long) trackMs);
    }

    /** Moves the start back so that start + clip stays inside the track. */
    static int clampStartMs(int startMs, int trackMs, int clipMs) {
        if (trackMs <= 0 || clipMs <= 0) return startMs;
        long latest = Math.max(0L, (long) trackMs - clipMs);
        return (int) Math.max(0L, Math.min((long) startMs, latest));
    }

    static String label(int seconds) {
        return seconds == FULL_SONG ? "Full song" : seconds + " seconds";
    }

    /** Only 60 s was heard on a second account. Longer clips and the full song were not. */
    static boolean unverified(int seconds) {
        return seconds == FULL_SONG || seconds > 60;
    }

    /** The patch joins the resolved names with '|'. Null unless there are exactly eight. */
    static String[] parseLayout(String layout) {
        if (layout == null) return null;
        String[] parts = layout.split("\\|", -1);
        if (parts.length != LAYOUT_PARTS) return null;
        for (String part : parts) {
            if (part.isEmpty()) return null;
        }
        return parts;
    }
}
