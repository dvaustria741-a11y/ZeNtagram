package com.feurstagram.extension;

import android.app.AlertDialog;
import android.content.Context;
import android.text.InputType;
import android.widget.EditText;
import android.widget.Toast;

import java.util.Locale;

/**
 * Text color for new Notes.
 *
 * The note request carries {@code text_color_hex} and {@code secondary_text_color_hex} inside
 * {@code note_customization}, for every note type. The patch calls {@link #textColor} and
 * {@link #secondaryTextColor} on the value just before it is written into that request. Nothing
 * here changes the editor preview: the choice shows once the note is posted, and only if the
 * server keeps it.
 */
public final class NoteStyleOverride {

    static final String KEY_TEXT_COLOR = "note_text_color";

    /** ARGB presets, 0 is "no override". The last entry opens the hex box. */
    static final long[] COLOR_VALUES = {
        0L, 0xFFFFFFFFL, 0xFF000000L, 0xFFFFD54FL, 0xFF69F0AEL, 0xFF4FC3F7L, 0xFFFF80ABL, 0xFFB388FFL, 0xFFFF5252L, -1L,
    };
    static final String[] COLOR_LABELS = {
        "Default", "White", "Black", "Gold", "Mint", "Sky", "Pink", "Lavender", "Red", "Custom hex",
    };

    /** The theme class the post request reads, and the parameter count of its one constructor. */
    private static final String THEME_CLASS =
            "com.instagram.direct.inbox.notes.models.domain.notecustomtheme.NoteCustomTheme";
    private static final int THEME_CTOR_PARAMS = 12;

    /** Alpha of the secondary text, used when the app's own value carries an alpha. */
    private static final int SECONDARY_ALPHA = 0xB3;

    private NoteStyleOverride() {}

    // --- Called by the patch ------------------------------------------------------------

    /**
     * The theme the request is about to read. A note posted with the default bubble has none, and
     * the request then skips note_customization entirely, so a chosen text color
     * would never be sent. With a style chosen, a theme that has only the activation type takes
     * its place: the request skips the block when that type is null, so it must be set. Without a
     * chosen style, or when the theme cannot be built, the stock value is returned untouched.
     */
    public static Object theme(Object stock) {
        if (stock != null) return stock;
        try {
            if (!hasStyle(chosenColor())) return null;
            return NoteActivation.newTheme(Class.forName(THEME_CLASS), THEME_CTOR_PARAMS, NoteActivation.USER_LED);
        } catch (Throwable t) {
            return null;
        }
    }

    public static String textColor(String stock) {
        try {
            return restyle(stock, chosenColor(), false);
        } catch (Throwable t) {
            return stock;
        }
    }

    public static String secondaryTextColor(String stock) {
        try {
            return restyle(stock, chosenColor(), true);
        } catch (Throwable t) {
            return stock;
        }
    }

    // --- Pure functions -----------------------------------------------------------------

    /**
     * The hex string to send for [argb]. [stock] is what the app was about to send: its length
     * says whether this build writes an alpha (#AARRGGBB, 9 chars) or not (#RRGGBB, 7 chars).
     * Returns [stock] when there is no override (argb 0).
     */
    static String restyle(String stock, long argb, boolean secondary) {
        if (argb == 0L) return stock;
        int rgb = (int) (argb & 0xFFFFFFL);
        boolean withAlpha = stock != null && stock.length() == 9;
        if (!withAlpha) return String.format(Locale.US, "#%06X", rgb);
        int alpha = secondary ? SECONDARY_ALPHA : 0xFF;
        return String.format(Locale.US, "#%02X%06X", alpha, rgb);
    }

    static boolean hasStyle(long argb) {
        return argb != 0L;
    }

    /** "#RRGGBB" or "RRGGBB" to opaque ARGB, or 0 when it is not a 6 digit hex. */
    static long parseHex(String text) {
        if (text == null) return 0L;
        String t = text.trim();
        if (t.startsWith("#")) t = t.substring(1);
        if (t.length() != 6) return 0L;
        try {
            return 0xFF000000L | Long.parseLong(t, 16);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    // --- Stored choice ------------------------------------------------------------------

    static long chosenColor() {
        return Config.getLong(KEY_TEXT_COLOR, 0L);
    }

    static String colorLabel() {
        long value = chosenColor();
        if (value == 0L) return COLOR_LABELS[0];
        for (int i = 0; i < COLOR_VALUES.length - 1; i++) {
            if (COLOR_VALUES[i] == value) return COLOR_LABELS[i];
        }
        return String.format(Locale.US, "#%06X", (int) (value & 0xFFFFFFL));
    }

    // --- Pickers, called from Settings --------------------------------------------------

    static void pickTextColor(Context context, Runnable changed) {
        long current = chosenColor();
        int checked = COLOR_VALUES.length - 1;
        for (int i = 0; i < COLOR_VALUES.length - 1; i++) {
            if (COLOR_VALUES[i] == current) checked = i;
        }
        if (current == 0L) checked = 0;
        NoteMusicDialog.show(context, "Notes text color", COLOR_LABELS, checked, which -> {
            if (which == COLOR_VALUES.length - 1) {
                askHex(context, changed);
                return;
            }
            Config.putLong(KEY_TEXT_COLOR, COLOR_VALUES[which]);
            changed.run();
        });
    }

    private static void askHex(Context context, Runnable changed) {
        EditText input = new EditText(context);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setHint("#RRGGBB");
        input.setTextColor(Settings.ON_SURFACE);
        input.setHintTextColor(Settings.ON_SURFACE_VARIANT);
        new AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Custom text color")
                .setView(input)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (dialog, which) -> {
                    long parsed = parseHex(input.getText().toString());
                    if (parsed == 0L) {
                        Toast.makeText(context, "Use 6 hex digits, like #FFD54F", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    Config.putLong(KEY_TEXT_COLOR, parsed);
                    changed.run();
                })
                .show();
    }
}
