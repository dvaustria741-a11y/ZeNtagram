package com.feurstagram.extension;

import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;

import java.util.ArrayDeque;
import java.util.WeakHashMap;

/**
 * Draws a combined color on the creation screen's preview bubble. A combined color is posted as
 * its first color (see {@link NoteBubbleColors}), so when the preview is given exactly that color
 * its body card gets the whole list as a top to bottom gradient, and its first background is put
 * back when another color arrives.
 *
 * Tray bubbles and the viewer sheet need nothing here: the app draws a gradient from the note's
 * theme, which {@link NoteBubbleColors#themeGradient} fills in.
 */
public final class NoteBubbleCombo {

    private static final String CARD = "CardView";

    private static final WeakHashMap<View, Runnable> PENDING = new WeakHashMap<>();
    private static final WeakHashMap<View, Drawable> ORIGINAL = new WeakHashMap<>();

    private NoteBubbleCombo() {}

    /** Called for every color a bubble view is given. Never throws. */
    public static void onBubbleColor(View view, int color) {
        try {
            if (view == null) return;
            Runnable old = PENDING.remove(view);
            if (old != null) view.removeCallbacks(old);

            int[] colors = NoteBubbleColors.comboFor(color);
            if (colors == null) {
                restore(view);
                return;
            }
            // The app paints its solid color after this call returns, so paint after it.
            Runnable apply = () -> {
                try {
                    paint(view, colors);
                } catch (Throwable ignored) {
                    // The bubble keeps its first color.
                }
            };
            PENDING.put(view, apply);
            view.post(apply);
        } catch (Throwable ignored) {
            // The bubble keeps the color it was given.
        }
    }

    private static void paint(View view, int[] colors) {
        View card = bodyCard(view);
        if (card == null) return;
        if (!ORIGINAL.containsKey(card)) ORIGINAL.put(card, card.getBackground());
        GradientDrawable gradient = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colors);
        gradient.setCornerRadius(radiusOf(card));
        card.setBackground(gradient);
    }

    private static void restore(View view) {
        View card = bodyCard(view);
        if (card == null || !ORIGINAL.containsKey(card)) return;
        card.setBackground(ORIGINAL.remove(card));
    }

    /** The largest visible card under the preview bubble: its body. */
    private static View bodyCard(View root) {
        View best = null;
        long bestArea = 0;
        ArrayDeque<View> queue = new ArrayDeque<>();
        queue.add(root);
        while (!queue.isEmpty()) {
            View v = queue.poll();
            if (v.getClass().getSimpleName().equals(CARD) && v.getVisibility() == View.VISIBLE) {
                long area = (long) v.getWidth() * v.getHeight();
                if (area > bestArea) {
                    bestArea = area;
                    best = v;
                }
            }
            if (v instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) v;
                for (int i = 0; i < group.getChildCount(); i++) queue.add(group.getChildAt(i));
            }
        }
        return best;
    }

    private static float radiusOf(View card) {
        try {
            Object radius = card.getClass().getMethod("getRadius").invoke(card);
            if (radius instanceof Float) return (Float) radius;
        } catch (Throwable ignored) {
            // Fall through to a plain pill.
        }
        return card.getHeight() / 2f;
    }
}
