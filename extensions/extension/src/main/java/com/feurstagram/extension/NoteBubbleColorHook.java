package com.feurstagram.extension;

import android.view.View;

/**
 * The one call the patch puts at the start of setBubbleBackgroundColor on the bubble views. It
 * passes the color on to the moving color and to the combined colors.
 */
public final class NoteBubbleColorHook {

    private NoteBubbleColorHook() {}

    public static void onBubbleColor(View view, int color) {
        NoteMovingColor.onBubbleColor(view, color);
        NoteBubbleCombo.onBubbleColor(view, color);
    }
}
