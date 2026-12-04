package com.feurstagram.extension;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * "Glass navigation bar". Draws the bottom tab bar as a rounded, see-through pill inside the
 * bar's own bounds, with a thin light edge, ends fully rounded. Nothing is resized or moved, so Instagram's layout is
 * untouched; the pill is only the bar's background.
 *
 * <p>This is a lean version of the idea behind HushGram's Glass tab bar
 * (https://github.com/SysAdminDoc/HushGram, GPL-3.0), not a port of it. It is a tint, not a
 * blur: what scrolls under the bar shows through dimmed, not frosted. The tab highlight and the
 * sliding indicator of the original are not here. Turning the setting off puts the bar's earlier
 * background back.
 */
final class GlassNavBar {

    private static final int SIDE_DP = 14;
    private static final int TOP_DP = 6;
    private static final int BOTTOM_DP = 8;
    private static final int EDGE_DP = 1;

    // Colors as ARGB. Alpha 0xCC keeps icons readable without a blur behind them.
    private static final int NIGHT_FILL = 0xCC1B1B1F;
    private static final int NIGHT_EDGE = 0x33FFFFFF;
    private static final int DAY_FILL = 0xCCF4F4F7;
    private static final int DAY_EDGE = 0x1F000000;

    /** What each bar had before this class changed it. A null value means it had no background. */
    private static final Map<ViewGroup, Drawable> ORIGINAL = new WeakHashMap<>();
    /** The pill currently on each bar. */
    private static final Map<ViewGroup, Drawable> PILL = new WeakHashMap<>();
    private static final Map<ViewGroup, Boolean> WATCHED = new WeakHashMap<>();

    private GlassNavBar() {}

    static boolean isEnabled() {
        try {
            return Config.getBlocked("glass_nav_bar", false);
        } catch (Throwable t) {
            return false;
        }
    }

    /** Start following one tab bar; safe to call again for the same bar. */
    static void install(ViewGroup bar) {
        if (bar == null) return;
        try {
            apply(bar);
            synchronized (WATCHED) {
                if (WATCHED.put(bar, Boolean.TRUE) != null) return;
            }
            ViewTreeObserver observer = bar.getViewTreeObserver();
            if (observer == null || !observer.isAlive()) return;
            // Instagram sets the bar's background again on theme and state changes.
            observer.addOnGlobalLayoutListener(() -> apply(bar));
        } catch (Throwable ignored) {
            // the bar keeps Instagram's own look
        }
    }

    /** Puts the pill on, or the earlier background back, depending on the setting. Never throws. */
    static void apply(ViewGroup bar) {
        try {
            boolean on = isEnabled();
            Drawable ours = PILL.get(bar);
            if (!on) {
                if (ours != null) {
                    if (bar.getBackground() == ours) bar.setBackground(ORIGINAL.get(bar));
                    PILL.remove(bar);
                    ORIGINAL.remove(bar);
                }
                return;
            }
            Drawable current = bar.getBackground();
            if (ours != null && current == ours) return;
            // Keep the first real background; a background Instagram set over our pill replaces it.
            if (current != null && current != ours) ORIGINAL.put(bar, current);
            else if (!ORIGINAL.containsKey(bar)) ORIGINAL.put(bar, null);
            Drawable pill = pill(bar.getContext());
            PILL.put(bar, pill);
            bar.setBackground(pill);
        } catch (Throwable ignored) {
            // leave the bar as it is
        }
    }

    private static Drawable pill(Context context) {
        float density = context.getResources().getDisplayMetrics().density;
        boolean night = (context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        return new Pill(night ? NIGHT_FILL : DAY_FILL, night ? NIGHT_EDGE : DAY_EDGE,
                SIDE_DP * density, TOP_DP * density, BOTTOM_DP * density,
                Math.max(1f, EDGE_DP * density));
    }

    /**
     * The pill itself. A plain Drawable, not an InsetDrawable: it reports no padding, so setting
     * it as the bar's background never changes the bar's own padding or its children's place.
     */
    private static final class Pill extends Drawable {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();
        private final float side;
        private final float top;
        private final float bottom;
        private final float edgeWidth;

        Pill(int fillColor, int edgeColor, float side, float top, float bottom, float edgeWidth) {
            this.side = side;
            this.top = top;
            this.bottom = bottom;
            this.edgeWidth = edgeWidth;
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(fillColor);
            edge.setStyle(Paint.Style.STROKE);
            edge.setColor(edgeColor);
            edge.setStrokeWidth(edgeWidth);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect bounds = getBounds();
            // The edge is drawn inside the fill's outline, so half its width is kept in.
            float half = edgeWidth / 2f;
            box.set(bounds.left + side + half, bounds.top + top + half,
                    bounds.right - side - half, bounds.bottom - bottom - half);
            if (box.width() <= 0f || box.height() <= 0f) return;
            float radius = box.height() / 2f;
            canvas.drawRoundRect(box, radius, radius, fill);
            canvas.drawRoundRect(box, radius, radius, edge);
        }

        @Override public void setAlpha(int alpha) {
            fill.setAlpha(alpha);
            edge.setAlpha(alpha);
            invalidateSelf();
        }

        @Override public void setColorFilter(ColorFilter filter) {
            fill.setColorFilter(filter);
            edge.setColorFilter(filter);
            invalidateSelf();
        }

        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
