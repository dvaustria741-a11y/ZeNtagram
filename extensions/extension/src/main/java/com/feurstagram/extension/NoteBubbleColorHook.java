package com.feurstagram.extension;

import android.view.View;

import java.util.List;

/**
 * The calls the patch puts at the start of setBubbleBackgroundColor on the bubble views and of
 * setGradientBackground on the tray bubble. A color goes to the moving color and to the combined
 * colors; a gradient list goes to the moving color.
 */
public final class NoteBubbleColorHook {

    private NoteBubbleColorHook() {}

    public static void onBubbleColor(View view, int color) {
        NoteMovingColor.onBubbleColor(view, color);
        NoteBubbleCombo.onBubbleColor(view, color);
    }

    public static void onBubbleGradient(View view, List<?> colors) {
        NoteMovingColor.onBubbleGradient(view, colors);
    }
}
