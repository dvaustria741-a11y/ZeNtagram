package com.feurstagram.extension;

import android.app.AlertDialog;
import android.content.Context;
import android.widget.Toast;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Length of the clip in the Notes music editor.
 *
 * <ul>
 *   <li>{@link #clipMs(int)}: called from the sheet's onViewCreated in place of the 30 000 ms
 *       cap. Applies the next time the sheet opens.</li>
 *   <li>{@link #onDurationClick(Object, String)}: called from the sheet's duration-button
 *       handler, which does nothing in Notes. Shows a list and applies the choice to the open
 *       sheet.</li>
 * </ul>
 *
 * Only the 60 s choice is confirmed to reach other people. Longer clips and the full song
 * are not confirmed to be kept by Instagram's server.
 */
public final class NoteMusicDuration {

    static final String KEY = "note_music_clip_seconds";
    static final int DEFAULT_SECONDS = NoteMusicClip.DEFAULT_SECONDS;
    /** Choices in order; 0 is the full song. */
    static final int[] SECONDS = NoteMusicClip.SECONDS;

    private NoteMusicDuration() {}

    /** Called by the patch with the track length in ms. */
    public static int clipMs(int trackMs) {
        return NoteMusicClip.clipMs(trackMs, storedSeconds());
    }

    /** The stored choice, normalized; 0 means the full song. */
    static int seconds() {
        return NoteMusicClip.normalizeSeconds(storedSeconds());
    }

    static void setSeconds(int seconds) {
        Config.putLong(KEY, NoteMusicClip.normalizeSeconds(seconds));
    }

    private static long storedSeconds() {
        try {
            return Config.getLong(KEY, DEFAULT_SECONDS);
        } catch (Throwable t) {
            return DEFAULT_SECONDS;
        }
    }

    /**
     * Called by the patch at the top of the delegate's duration-button handler. Returns true
     * when it took the click. False leaves the stock behaviour, which is nothing in Notes.
     *
     * @param sheet  the Notes music sheet
     * @param layout names the patch resolved in this build, see {@link NoteMusicClip#parseLayout}
     */
    public static boolean onDurationClick(Object sheet, String layout) {
        try {
            String[] names = NoteMusicClip.parseLayout(layout);
            if (names == null || sheet == null) return false;
            Context context = hostContext(sheet);
            if (context == null) return false;
            // Resolve everything first so a missing name fails before any UI shows.
            Handles probe = Handles.open(sheet, names);
            if (probe == null) return false;

            probe.pause();
            showChoices(context, sheet, names);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void showChoices(Context context, Object sheet, String[] names) {
        String[] items = new String[SECONDS.length];
        int checked = -1;
        int current = seconds();
        for (int i = 0; i < SECONDS.length; i++) {
            String text = NoteMusicClip.label(SECONDS[i]);
            items[i] = NoteMusicClip.unverified(SECONDS[i]) ? text + " (not verified)" : text;
            if (SECONDS[i] == current) checked = i;
        }
        new AlertDialog.Builder(context)
                .setTitle("Notes music clip")
                .setSingleChoiceItems(items, checked, (dialog, which) -> {
                    dialog.dismiss();
                    applyChoice(context, sheet, names, SECONDS[which]);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static void applyChoice(Context context, Object sheet, String[] names, int seconds) {
        try {
            Handles handles = Handles.open(sheet, names);
            if (handles == null) throw new IllegalStateException("sheet changed");
            int trackMs = handles.trackMs();
            int clip = NoteMusicClip.clipMs(trackMs, seconds);
            if (clip == NoteMusicClip.UNKNOWN_TRACK) {
                toast(context, "Track length unknown, clip not changed");
                return;
            }
            setSeconds(seconds);
            int start = NoteMusicClip.clampStartMs(handles.startMs(), trackMs, clip);
            handles.apply(clip, start);
        } catch (Throwable t) {
            toast(context, "Could not change the clip length");
        }
    }

    private static void toast(Context context, String text) {
        try {
            Toast.makeText(context, text, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
            // Nothing else to tell the user with.
        }
    }

    /** Fragment.getActivity(), else getContext(). Both are androidx names, not obfuscated. */
    private static Context hostContext(Object sheet) {
        for (String getter : new String[] {"getActivity", "getContext"}) {
            try {
                Object value = sheet.getClass().getMethod(getter).invoke(sheet);
                if (value instanceof Context) return (Context) value;
            } catch (Throwable ignored) {
                // Try the next getter.
            }
        }
        return null;
    }

    /**
     * Reflection handles into the sheet, resolved from names the patch read out of this build.
     * Names: sheet.track, sheet.editor, track.duration, track.start, track.asset,
     * asset.length, editor.relayout, editor.pause.
     */
    private static final class Handles {
        final Object editor;
        final Object track;
        final Object asset;
        final Field duration;
        final Field start;
        final Field length;
        final Method relayout;
        final Method pause;

        private Handles(Object editor, Object track, Object asset, Field duration, Field start,
                        Field length, Method relayout, Method pause) {
            this.editor = editor;
            this.track = track;
            this.asset = asset;
            this.duration = duration;
            this.start = start;
            this.length = length;
            this.relayout = relayout;
            this.pause = pause;
        }

        static Handles open(Object sheet, String[] n) throws Exception {
            Class<?> sheetClass = sheet.getClass();
            Object track = field(sheetClass, n[0], null).get(sheet);
            Object editor = field(sheetClass, n[1], null).get(sheet);
            if (track == null || editor == null) return null;

            Class<?> trackClass = track.getClass();
            Field duration = field(trackClass, n[2], int.class);
            Field start = field(trackClass, n[3], int.class);
            Object asset = field(trackClass, n[4], null).get(track);
            if (asset == null) return null;
            Field length = field(asset.getClass(), n[5], int.class);

            Method relayout = null;
            Method pause = null;
            for (Class<?> c = editor.getClass(); c != null; c = c.getSuperclass()) {
                for (Method m : c.getDeclaredMethods()) {
                    Class<?>[] p = m.getParameterTypes();
                    if (relayout == null && m.getName().equals(n[6]) && p.length == 3
                            && p[1] == int.class && p[2] == boolean.class
                            && p[0].isInstance(asset)) {
                        relayout = m;
                    }
                    if (pause == null && m.getName().equals(n[7]) && p.length == 0) {
                        pause = m;
                    }
                }
            }
            if (relayout == null || pause == null) return null;
            relayout.setAccessible(true);
            pause.setAccessible(true);
            return new Handles(editor, track, asset, duration, start, length, relayout, pause);
        }

        private static Field field(Class<?> owner, String name, Class<?> type) throws Exception {
            for (Class<?> c = owner; c != null; c = c.getSuperclass()) {
                try {
                    Field f = c.getDeclaredField(name);
                    if (type != null && f.getType() != type) {
                        throw new NoSuchFieldException(name + " is not " + type);
                    }
                    f.setAccessible(true);
                    return f;
                } catch (NoSuchFieldException next) {
                    if (c.getSuperclass() == null) throw next;
                }
            }
            throw new NoSuchFieldException(name);
        }

        int trackMs() throws Exception {
            return length.getInt(asset);
        }

        int startMs() throws Exception {
            return start.getInt(track);
        }

        void pause() throws Exception {
            pause.invoke(editor);
        }

        /** Same order as the sheet's own setup: store the values, then lay the trim window out. */
        void apply(int clipMs, int startMs) throws Exception {
            duration.setInt(track, clipMs);
            start.setInt(track, startMs);
            relayout.invoke(editor, asset, startMs, false);
        }
    }
}
