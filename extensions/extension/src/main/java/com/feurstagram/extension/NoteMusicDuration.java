package com.feurstagram.extension;

import android.app.AlertDialog;
import android.content.Context;
import android.util.Log;

/**
 * Length of the clip in the Notes music editor.
 *
 * <p>The patch swaps the 30 000 ms cap in the sheet's onViewCreated for {@link #capMs()}, so the
 * Settings choice applies the next time the sheet opens. It also makes the "30" circle on the
 * sheet tappable and opens {@link #showPicker} from it; that choice changes the open clip only.
 *
 * <p>Values above 60 s, and the full song, are not confirmed to be kept by Instagram's server.
 */
public final class NoteMusicDuration {

    /** The sheet host (the patched Notes sheet class) applies a picked choice to its clip. */
    public interface Host {
        void notePick(int choice);
    }

    static final String KEY = "note_music_clip_seconds";
    /** Stored value meaning the whole track. */
    static final int FULL_SONG = 0;
    static final int DEFAULT_SECONDS = 60;
    /** Settings and picker order. */
    static final int[] CHOICES = {15, 30, 45, 60, 90, FULL_SONG};
    /** Beyond this the server is not known to keep the clip. */
    static final int VERIFIED_MAX_SECONDS = 60;

    private static final int NO_CAP_MS = Integer.MAX_VALUE;
    private static final String TAG = "NoteMusic";

    private NoteMusicDuration() {}

    /** The cap in milliseconds for the sheet's onViewCreated; no cap for the full song. */
    public static int capMs() {
        try {
            return toMs(Config.getLong(KEY, DEFAULT_SECONDS));
        } catch (Throwable t) {
            return DEFAULT_SECONDS * 1000;
        }
    }

    /**
     * Stored choice to a cap in milliseconds. {@link #FULL_SONG} gives {@link Integer#MAX_VALUE}
     * (the sheet then keeps the track length). Anything unlisted gives the default. Pure.
     */
    static int toMs(long choice) {
        if (choice == FULL_SONG) return NO_CAP_MS;
        for (int allowed : CHOICES) {
            if (allowed == choice) return allowed * 1000;
        }
        return DEFAULT_SECONDS * 1000;
    }

    /** A stored value as a listed choice; the default when it is not listed. Pure. */
    static int normalize(long stored) {
        for (int allowed : CHOICES) {
            if (allowed == stored) return allowed;
        }
        return DEFAULT_SECONDS;
    }

    /** The choice stored in Settings. */
    static int choice() {
        try {
            return normalize(Config.getLong(KEY, DEFAULT_SECONDS));
        } catch (Throwable t) {
            return DEFAULT_SECONDS;
        }
    }

    static void setChoice(int choice) {
        Config.putLong(KEY, choice);
    }

    /** True when the server is not known to keep a clip of this choice. Pure. */
    static boolean unverified(int choice) {
        return choice == FULL_SONG || choice > VERIFIED_MAX_SECONDS;
    }

    static String label(int choice) {
        return choice == FULL_SONG ? "Full song" : choice + " seconds";
    }

    /**
     * Clip length in milliseconds for a choice on a track: the choice, cut to the track length.
     * Returns -1 when the track length is unknown. Pure.
     */
    public static int resolveMs(int choice, int trackMs) {
        if (trackMs <= 0) return -1;
        return Math.min(toMs(normalize(choice)), trackMs);
    }

    /** Latest start that keeps the clip inside the track; never negative. Pure. */
    public static int clampStartMs(int startMs, int durationMs, int trackMs) {
        int latest = trackMs - durationMs;
        if (latest < 0) return 0;
        return Math.max(0, Math.min(startMs, latest));
    }

    /**
     * Choices worth offering for a track: lengths shorter than the track, then the full song.
     * A length equal to or longer than the track is the full song already. Pure.
     */
    static int[] listed(int trackMs) {
        int count = 0;
        for (int c : CHOICES) {
            if (c != FULL_SONG && c * 1000L < trackMs) count++;
        }
        int[] out = new int[count + 1];
        int n = 0;
        for (int c : CHOICES) {
            if (c != FULL_SONG && c * 1000L < trackMs) out[n++] = c;
        }
        out[n] = FULL_SONG;
        return out;
    }

    /**
     * Called from the patched duration button of the Notes sheet.
     *
     * @param host      the sheet, implementing {@link Host} through the patch
     * @param currentMs length of the clip now
     * @param trackMs   length of the whole track
     */
    public static void showPicker(Context context, Object host, int currentMs, int trackMs) {
        try {
            if (!(host instanceof Host) || trackMs <= 0) return;
            final Host target = (Host) host;
            final int[] options = listed(trackMs);
            String[] labels = new String[options.length];
            int checked = -1;
            for (int i = 0; i < options.length; i++) {
                labels[i] = label(options[i]) + (unverified(options[i]) ? " (not verified)" : "");
                if (checked < 0 && resolveMs(options[i], trackMs) == currentMs) checked = i;
            }
            new AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("Notes music clip")
                    .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                        dialog.dismiss();
                        try {
                            target.notePick(options[which]);
                        } catch (Throwable t) {
                            Log.w(TAG, "apply failed", t);
                        }
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
        } catch (Throwable t) {
            Log.w(TAG, "picker failed", t);
        }
    }
}
