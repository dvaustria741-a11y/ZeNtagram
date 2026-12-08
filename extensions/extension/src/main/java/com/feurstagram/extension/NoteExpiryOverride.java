package com.feurstagram.extension;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

/**
 * The chosen lifetime of new Notes. It is only sent in the post request, never applied locally,
 * so it works only if the server honors it.
 */
public final class NoteExpiryOverride {

    private static final String KEY = "note_expiry_seconds";
    private static final String TAG = "feurstagram_note_expiry";
    private static final long NEVER = -1L;
    private static final long NEVER_AT = 9_999_999_999L;
    private static final long[] SECONDS = {0L, 151_200L, 259_200L, NEVER};
    private static final String[] LABELS = {"24h", "42h", "72h", "No expiry"};

    private NoteExpiryOverride() {}

    /** Unix seconds to send, or null to send nothing. */
    public static Long expiresAt() {
        try {
            return expiresAt(Config.getLong(KEY, 0L), System.currentTimeMillis() / 1000L);
        } catch (Throwable t) {
            return null;
        }
    }

    static Long expiresAt(long chosen, long now) {
        if (chosen == NEVER) return NEVER_AT;
        return chosen > 0L ? Long.valueOf(now + chosen) : null;
    }

    private static int index() {
        long chosen = Config.getLong(KEY, 0L);
        for (int i = 0; i < SECONDS.length; i++) {
            if (SECONDS[i] == chosen) return i;
        }
        return 0;
    }

    static String label() {
        return LABELS[index()];
    }

    static void pick(Context context, Runnable changed) {
        NoteMusicDialog.show(context, "Note duration", LABELS, index(), which -> {
            Config.putLong(KEY, SECONDS[which]);
            changed.run();
        });
    }

    /** Adds the duration button above the avatar's left edge. Never throws. */
    public static void attach(View root) {
        try {
            root.post(() -> add(root));
        } catch (Throwable ignored) {
            // The Settings row still works.
        }
    }

    private static void add(View root) {
        try {
            if (!(root instanceof ViewGroup) || root.findViewWithTag(TAG) != null) return;
            Context context = root.getContext();
            TextView button = new TextView(context);
            button.setTag(TAG);
            button.setId(View.generateViewId());
            button.setText(label());
            button.setTextColor(0xFFFFFFFF);
            button.setBackgroundColor(0xFF1E1F24);
            button.setGravity(Gravity.CENTER);
            int pad = Math.round(8 * context.getResources().getDisplayMetrics().density);
            button.setPadding(pad, pad, pad, pad);
            button.setOnClickListener(v -> pick(context, () -> button.setText(label())));
            ((ViewGroup) root).addView(button, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            button.post(() -> {
                button.setTranslationX(pad - button.getLeft());
                button.setTranslationY(root.getHeight() / 2f - button.getTop());
            });
        } catch (Throwable ignored) {
            // The Settings row still works.
        }
    }
}
