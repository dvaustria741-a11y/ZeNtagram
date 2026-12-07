package com.feurstagram.extension;

import android.view.View;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;

/**
 * A bubble color that moves: a slow loop through cyan, blue, violet and pink.
 *
 * Page 8 of the Bubble Editor has one swatch, {@link #SWATCH}. It is posted as that plain color,
 * so the server and other people only ever get a solid color. The movement is drawn here: when a
 * bubble view is given exactly that color, it is handed a new color every {@link #FRAME_MS}
 * through its own setBubbleBackgroundColor. Only a phone running this patch can show it, so it
 * is local to patched phones by design.
 *
 * A posted note comes back with a color list, which {@link NoteBubbleColors#themeGradient} fills
 * with the loop's stops. The tray bubble then draws it through setGradientBackground and never
 * calls setBubbleBackgroundColor, so {@link #onBubbleGradient} also watches that call: the loop's
 * stops start the movement, any other list stops it.
 */
public final class NoteMovingColor {

    /** The swatch and its identity. Must not equal any other swatch. */
    public static final int SWATCH = 0xFF7C4DFF;

    static final int[] STOPS = {0xFF00E5FF, 0xFF2979FF, 0xFF8E2DE2, 0xFFFF4FD8};
    static final long PERIOD_MS = 9000L;
    static final long FRAME_MS = 40L;
    /** The tray bubble is a gradient that is rebuilt each step, which costs more. */
    static final long GRADIENT_FRAME_MS = 70L;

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

    /**
     * Called by the patch at the start of setGradientBackground of the tray bubble. Our own calls
     * come back through here and are ignored.
     */
    public static void onBubbleGradient(View view, List<?> colors) {
        try {
            if (applying || view == null) return;
            if (isLoopList(colors)) {
                start(view);
            } else {
                stop(view);
            }
        } catch (Throwable ignored) {
            // The bubble keeps the colors it was given.
        }
    }

    // --- Pure functions -----------------------------------------------------------------

    /** True when [colors] is the loop's stop list, as the theme holds it (alpha FE) or the server sends it (FF). */
    static boolean isLoopList(List<?> colors) {
        return NoteColorMath.sameRgb(colors, STOPS);
    }

    /** The color at [phase] of the loop, 0 up to but not including 1. */
    static int colorAt(float phase) {
        float wrapped = phase - (float) Math.floor(phase);
        float scaled = wrapped * STOPS.length;
        int from = (int) Math.floor(scaled) % STOPS.length;
        float fraction = scaled - (float) Math.floor(scaled);
        return mix(STOPS[from], STOPS[(from + 1) % STOPS.length], fraction);
    }

    /** The 4 colors of the moving gradient at [phase]: the loop sampled at 4 even steps. */
    static int[] gradientAt(float phase) {
        int[] out = new int[STOPS.length];
        for (int i = 0; i < out.length; i++) {
            out[i] = colorAt(phase + i / (float) out.length);
        }
        return out;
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
        /** Only the tray bubble has it: the app's own gradient, which flows better than one color. */
        private final Method gradient;
        boolean wanted = true;

        Flow(View view) throws Exception {
            this.view = view;
            this.setter = view.getClass().getMethod("setBubbleBackgroundColor", int.class);
            Method method = null;
            if (view.getClass().getSimpleName().equals("NoteBubbleView")) {
                try {
                    method = view.getClass().getMethod("setGradientBackground", List.class);
                } catch (NoSuchMethodException ignored) {
                    // One color it is.
                }
            }
            this.gradient = method;
        }

        @Override
        public void run() {
            if (!wanted || !view.isAttachedToWindow()) return;
            float phase = (android.os.SystemClock.uptimeMillis() % PERIOD_MS) / (float) PERIOD_MS;
            applying = true;
            try {
                if (gradient != null) {
                    List<Integer> colors = new ArrayList<>();
                    for (int c : gradientAt(phase)) colors.add(c);
                    gradient.invoke(view, colors);
                } else {
                    setter.invoke(view, colorAt(phase));
                }
            } catch (Throwable t) {
                wanted = false;
                return;
            } finally {
                applying = false;
            }
            view.postDelayed(this, gradient != null ? GRADIENT_FRAME_MS : FRAME_MS);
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
