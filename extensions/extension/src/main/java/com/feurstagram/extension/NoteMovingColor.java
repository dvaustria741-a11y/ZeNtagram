package com.feurstagram.extension;

import android.view.View;

import java.lang.reflect.Method;
import java.util.WeakHashMap;

/**
 * A bubble color that moves: a slow loop through cyan, blue, violet and pink.
 *
 * Page 8 of the Bubble Editor has one swatch, {@link #SWATCH}. It is posted as that plain color,
 * so the server and other people only ever get a solid color. The movement is drawn here: when a
 * bubble view is given exactly that color, it is handed a new color every {@link #FRAME_MS}
 * through its own setBubbleBackgroundColor. Only a phone running this patch can show it, so it
 * is local to patched phones by design.
 */
public final class NoteMovingColor {

    /** The swatch and its identity. Must not equal any other swatch. */
    public static final int SWATCH = 0xFF7C4DFF;

    static final int[] STOPS = {0xFF00E5FF, 0xFF2979FF, 0xFF8E2DE2, 0xFFFF4FD8};
    static final long PERIOD_MS = 9000L;
    static final long FRAME_MS = 40L;

    private static final WeakHashMap<View, Flow> FLOWS = new WeakHashMap<>();
    private static boolean applying;

    private NoteMovingColor() {}

    /**
     * Called by the patch at the start of setBubbleBackgroundColor of both bubble views. Our own
     * calls come back through here and are ignored.
     */
    public static void onBubbleColor(View view, int color) {
        try {
            if (applying || view == null) return;
            if (color == SWATCH) {
                start(view);
            } else {
                stop(view);
            }
        } catch (Throwable ignored) {
            // The bubble keeps the color it was given.
        }
    }

    // --- Pure functions -----------------------------------------------------------------

    /** The color at [phase] of the loop, 0 up to but not including 1. */
    static int colorAt(float phase) {
        float wrapped = phase - (float) Math.floor(phase);
        float scaled = wrapped * STOPS.length;
        int from = (int) Math.floor(scaled) % STOPS.length;
        float fraction = scaled - (float) Math.floor(scaled);
        return mix(STOPS[from], STOPS[(from + 1) % STOPS.length], fraction);
    }

    static int mix(int a, int b, float t) {
        int r = channel(a, b, t, 16);
        int g = channel(a, b, t, 8);
        int bl = channel(a, b, t, 0);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    private static int channel(int a, int b, float t, int shift) {
        int from = (a >> shift) & 0xFF;
        int to = (b >> shift) & 0xFF;
        return Math.round(from + (to - from) * t);
    }

    // --- Movement -----------------------------------------------------------------------

    private static void start(View view) throws Exception {
        Flow flow = FLOWS.get(view);
        if (flow == null) {
            flow = new Flow(view);
            FLOWS.put(view, flow);
            view.addOnAttachStateChangeListener(flow);
        }
        flow.wanted = true;
        view.removeCallbacks(flow);
        view.post(flow);
    }

    private static void stop(View view) {
        Flow flow = FLOWS.get(view);
        if (flow == null) return;
        flow.wanted = false;
        view.removeCallbacks(flow);
    }

    private static final class Flow implements Runnable, View.OnAttachStateChangeListener {
        private final View view;
        private final Method setter;
        boolean wanted = true;

        Flow(View view) throws Exception {
            this.view = view;
            this.setter = view.getClass().getMethod("setBubbleBackgroundColor", int.class);
        }

        @Override
        public void run() {
            if (!wanted || !view.isAttachedToWindow()) return;
            float phase = (android.os.SystemClock.uptimeMillis() % PERIOD_MS) / (float) PERIOD_MS;
            applying = true;
            try {
                setter.invoke(view, colorAt(phase));
            } catch (Throwable t) {
                wanted = false;
                return;
            } finally {
                applying = false;
            }
            view.postDelayed(this, FRAME_MS);
        }

        @Override
        public void onViewAttachedToWindow(View v) {
            if (wanted) {
                v.removeCallbacks(this);
                v.post(this);
            }
        }

        @Override
        public void onViewDetachedFromWindow(View v) {
            v.removeCallbacks(this);
        }
    }
}
