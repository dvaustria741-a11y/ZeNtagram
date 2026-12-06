package com.feurstagram.extension;

import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;

import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;

/**
 * Draws a combined color on a bubble. A combined color is posted as its first color (see
 * {@link NoteBubbleColors}), so when a bubble view is given exactly that color it is repainted
 * with the whole list as a top to bottom gradient.
 *
 * The tray bubble has its own gradient method, which the app uses for server gradients and which
 * it also undoes when the bubble is bound to another note. The creation screen's preview bubble
 * has none, so its body card gets a gradient drawable here and its first background is put back
 * when another color arrives.
 *
 * Only a phone running this patch paints this from the first color. If the server keeps the
 * color list that the patch sends with the post, the app paints it itself on every phone.
 */
public final class NoteBubbleCombo {

    private static final String TRAY_BUBBLE = "NoteBubbleView";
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

    private static void paint(View view, int[] colors) throws Exception {
        if (view.getClass().getSimpleName().equals(TRAY_BUBBLE)) {
            List<Integer> list = new ArrayList<>(colors.length);
            for (int c : colors) list.add(c);
            Method method = view.getClass().getMethod("setGradientBackground", List.class);
            method.invoke(view, list);
            return;
        }
        View card = bodyCard(view);
        if (card == null) return;
        if (!ORIGINAL.containsKey(card)) ORIGINAL.put(card, card.getBackground());
        GradientDrawable gradient = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colors);
        gradient.setCornerRadius(radiusOf(card));
        card.setBackground(gradient);
    }

    private static void restore(View view) {
        if (view.getClass().getSimpleName().equals(TRAY_BUBBLE)) return; // the app undoes its own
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
