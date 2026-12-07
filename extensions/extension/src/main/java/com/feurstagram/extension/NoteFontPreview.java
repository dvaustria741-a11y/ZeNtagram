package com.feurstagram.extension;

import android.graphics.Typeface;

/**
 * Typefaces for the rows of the Notes font list.
 *
 * These are Android system families picked by feel, not Instagram's own font files. The
 * font files the 457.0.0.55.73 APK ships are UI fonts (FBDisplayLightSlim, IGUIBetav9_*,
 * Optimistic_Display_*, instagram_signature, prism_sans and others); none of them is
 * identified as one of the nine Notes styles, and the code that applies a style to the
 * bubble was not found. So the list is only a hint of the look, never a match.
 */
final class NoteFontPreview {

    private NoteFontPreview() {}

    /** One typeface per entry of {@link NoteStyleOverride#FONT_VALUES}, same order. */
    static Typeface[] faces() {
        String[] values = NoteStyleOverride.FONT_VALUES;
        Typeface[] faces = new Typeface[values.length];
        for (int i = 0; i < values.length; i++) faces[i] = faceFor(values[i]);
        return faces;
    }

    static Typeface faceFor(String value) {
        switch (value == null ? "" : value) {
            case "bubble":     return Typeface.create("casual", Typeface.NORMAL);
            case "editor":     return Typeface.create("serif", Typeface.NORMAL);
            case "meme":       return Typeface.create("sans-serif-condensed", Typeface.BOLD);
            case "modern":     return Typeface.create("sans-serif-light", Typeface.NORMAL);
            case "poster":     return Typeface.create("sans-serif-black", Typeface.NORMAL);
            case "signature":  return Typeface.create("cursive", Typeface.NORMAL);
            case "standard":   return Typeface.create("sans-serif", Typeface.NORMAL);
            case "strong":     return Typeface.create("sans-serif", Typeface.BOLD);
            case "typewriter": return Typeface.create("monospace", Typeface.NORMAL);
            default:           return Typeface.DEFAULT;
        }
    }
}
