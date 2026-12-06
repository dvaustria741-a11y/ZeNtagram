package com.feurstagram.extension;

/**
 * Length of the clip in the Notes music editor. The patch swaps the 30 000 ms cap in the
 * sheet's onViewCreated for {@link #capMs()}, so the choice applies the next time the sheet
 * opens. Values above 60 s are not confirmed to be kept by Instagram's server.
 */
public final class NoteMusicDuration {

    static final String KEY = "note_music_clip_seconds";
    static final int DEFAULT_SECONDS = 60;
    static final int[] SECONDS = {15, 30, 45, 60, 90};

    private NoteMusicDuration() {}

    /** The stored length in milliseconds; the default when nothing valid is stored. */
    public static int capMs() {
        try {
            return toMs(Config.getLong(KEY, DEFAULT_SECONDS));
        } catch (Throwable t) {
            return DEFAULT_SECONDS * 1000;
        }
    }

    /** Seconds to milliseconds, for the listed lengths only. Pure. */
    static int toMs(long seconds) {
        for (int allowed : SECONDS) {
            if (allowed == seconds) return allowed * 1000;
        }
        return DEFAULT_SECONDS * 1000;
    }

    static int seconds() {
        return capMs() / 1000;
    }

    static void setSeconds(int seconds) {
        Config.putLong(KEY, seconds);
    }
}
