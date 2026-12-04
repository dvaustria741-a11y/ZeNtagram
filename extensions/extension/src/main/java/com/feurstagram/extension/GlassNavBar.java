package com.feurstagram.extension;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;

import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * "Glass navigation bar". Draws the bottom tab bar as a rounded pill inside the bar's own bounds,
 * with a thin light edge, a capsule behind the selected tab that slides to the next one, and, on
 * Android 12 and newer, a blur of what is behind the pill.
 *
 * <p>Method taken from HushGram's Glass tab bar (https://github.com/SysAdminDoc/HushGram, GPL-3.0),
 * which is far larger and which this is not a port of. What is borrowed: Instagram's tab bar is
 * {@code tab_bar} and its screens are {@code layout_container_main}, both in one frame, with the
 * screens held above the bar by a bottom margin as tall as the bar. The blur needs the screens to
 * run under the bar, so while it is on that margin is set to 0 and put back when it is off. The
 * pill then blurs the views drawn under it, recorded into a {@link RenderNode} of their own and
 * blurred with a {@link RenderEffect}, never read back from the screen. HushGram lists these
 * limits too: a video in a SurfaceView cannot be recorded, so it shows as a clear gap in the blur.
 *
 * <p>Written blind and unrun: not built, not seen on a device. The bar's layout is untouched
 * except for that one margin. If the blur throws three times it stays off until the app restarts
 * and the pill is the plain tint.
 */
final class GlassNavBar {

    private static final String CONTENT = "layout_container_main";

    private static final int SIDE_DP = 14;
    private static final int TOP_DP = 6;
    private static final int BOTTOM_DP = 8;
    private static final int EDGE_DP = 1;
    private static final int CAPSULE_INSET_DP = 4;
    private static final int BLUR_DP = 18;
    private static final float DOWNSAMPLE = 4f;
    private static final long SLIDE_MS = 220L;
    private static final int MAX_BLUR_FAILURES = 3;

    // Colors as ARGB. The blurred pill is lighter than the plain one, which has no blur to help.
    private static final int NIGHT_FILL_BLUR = 0x661B1B1F;
    private static final int NIGHT_FILL_PLAIN = 0xCC1B1B1F;
    private static final int NIGHT_EDGE = 0x33FFFFFF;
    private static final int NIGHT_CAPSULE = 0x38FFFFFF;
    private static final int DAY_FILL_BLUR = 0x66F4F4F7;
    private static final int DAY_FILL_PLAIN = 0xCCF4F4F7;
    private static final int DAY_EDGE = 0x1F000000;
    private static final int DAY_CAPSULE = 0x22000000;

    /** What each bar had before this class changed it. A null value means it had no background. */
    private static final Map<ViewGroup, Drawable> ORIGINAL = new WeakHashMap<>();
    /** The pill currently on each bar. */
    private static final Map<ViewGroup, Pill> PILL = new WeakHashMap<>();
    private static final Map<ViewGroup, Boolean> WATCHED = new WeakHashMap<>();
    /** The screens' bottom margin before it was set to 0, per bar. */
    private static final Map<ViewGroup, Integer> CONTENT_MARGIN = new WeakHashMap<>();

    private static int contentId = -1; // -1 not looked up yet, 0 not found
    private static int blurFailures;

    private GlassNavBar() {}

    static boolean isEnabled() {
        try {
            return Config.getBlocked("glass_nav_bar", false);
        } catch (Throwable t) {
            return false;
        }
    }

    /** Blur on top of the glass: the sub-setting, Android 12 or newer, and no repeated failures. */
    static boolean blurEnabled() {
        try {
            return isEnabled() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    && blurFailures < MAX_BLUR_FAILURES && Config.getBlocked("glass_nav_blur", true);
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean highlightEnabled() {
        try {
            return isEnabled() && Config.getBlocked("glass_nav_highlight", true);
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
            // Instagram sets the bar's background and the screens' margin again from time to time.
            observer.addOnGlobalLayoutListener(() -> apply(bar));
            // Scrolling moves what is under the pill. Invalidating only marks the bar for the next
            // frame, so it costs one redraw of the bar per frame at most.
            observer.addOnScrollChangedListener(() -> {
                if (PILL.get(bar) != null && blurEnabled()) bar.invalidate();
            });
        } catch (Throwable ignored) {
            // the bar keeps Instagram's own look
        }
    }

    /** Puts the pill on, or the earlier background back, depending on the settings. Never throws. */
    static void apply(ViewGroup bar) {
        try {
            boolean on = isEnabled();
            syncContent(bar, on && blurEnabled());
            Pill ours = PILL.get(bar);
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
            Pill pill = new Pill(bar);
            PILL.put(bar, pill);
            bar.setBackground(pill);
        } catch (Throwable ignored) {
            // leave the bar as it is
        }
    }

    /**
     * Lets the screens run under the bar, or puts their margin back. Only a margin exactly as tall
     * as the bar is touched, so a screen that has none, or another one, is left alone.
     */
    private static void syncContent(ViewGroup bar, boolean floating) {
        Integer saved = CONTENT_MARGIN.get(bar);
        if (saved == null && !floating) return;
        View content = findContent(bar);
        if (content == null) return;
        ViewGroup.LayoutParams params = content.getLayoutParams();
        if (!(params instanceof ViewGroup.MarginLayoutParams)) return;
        ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) params;
        if (floating) {
            int height = bar.getHeight();
            if (height <= 0 || Math.abs(margins.bottomMargin - height) > 1) return;
            if (saved == null) CONTENT_MARGIN.put(bar, margins.bottomMargin);
            margins.bottomMargin = 0;
            content.setLayoutParams(margins);
        } else {
            margins.bottomMargin = saved;
            CONTENT_MARGIN.remove(bar);
            content.setLayoutParams(margins);
        }
    }

    private static View findContent(ViewGroup bar) {
        if (!(bar.getParent() instanceof ViewGroup)) return null;
        if (contentId == -1) contentId = Hiders.resolveId(bar.getContext(), CONTENT);
        if (contentId == 0) return null;
        ViewGroup parent = (ViewGroup) bar.getParent();
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if (child.getId() == contentId) return child;
        }
        return null;
    }

    /** The pill: fill, optional blur behind it, the sliding capsule and the edge. */
    private static final class Pill extends Drawable {
        private final WeakReference<ViewGroup> bar;
        private final boolean night;
        private final float density;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint capsule = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();
        private final RectF shape = new RectF();
        private final Path clip = new Path();
        private Backdrop backdrop;

        // Where the capsule is, where it is going, and when it started.
        private boolean haveCapsule;
        private float fromLeft, fromRight, toLeft, toRight, nowLeft, nowRight;
        private long slideStart;

        Pill(ViewGroup bar) {
            this.bar = new WeakReference<>(bar);
            Context context = bar.getContext();
            density = context.getResources().getDisplayMetrics().density;
            night = (context.getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
            fill.setStyle(Paint.Style.FILL);
            capsule.setStyle(Paint.Style.FILL);
            capsule.setColor(night ? NIGHT_CAPSULE : DAY_CAPSULE);
            edge.setStyle(Paint.Style.STROKE);
            edge.setColor(night ? NIGHT_EDGE : DAY_EDGE);
            edge.setStrokeWidth(Math.max(1f, EDGE_DP * density));
        }

        @Override
        public void draw(Canvas canvas) {
            ViewGroup view = bar.get();
            Rect bounds = getBounds();
            // The edge is drawn inside the fill's outline, so half its width is kept in.
            float half = edge.getStrokeWidth() / 2f;
            box.set(bounds.left + SIDE_DP * density + half, bounds.top + TOP_DP * density + half,
                    bounds.right - SIDE_DP * density - half, bounds.bottom - BOTTOM_DP * density - half);
            if (view == null || box.width() <= 0f || box.height() <= 0f) return;
            float radius = box.height() / 2f;

            boolean blurred = blurEnabled() && canvas.isHardwareAccelerated() && drawBlur(canvas, view, radius);
            fill.setColor(night ? (blurred ? NIGHT_FILL_BLUR : NIGHT_FILL_PLAIN)
                    : (blurred ? DAY_FILL_BLUR : DAY_FILL_PLAIN));
            canvas.drawRoundRect(box, radius, radius, fill);
            if (highlightEnabled()) drawCapsule(canvas, view);
            canvas.drawRoundRect(box, radius, radius, edge);
        }

        private boolean drawBlur(Canvas canvas, ViewGroup view, float radius) {
            try {
                if (backdrop == null) backdrop = new Backdrop();
                float pad = BLUR_DP * density;
                if (!backdrop.record(view, box, pad, BLUR_DP * density)) return false;
                clip.reset();
                clip.addRoundRect(box, radius, radius, Path.Direction.CW);
                int saved = canvas.save();
                try {
                    canvas.clipPath(clip);
                    backdrop.draw(canvas, box.left - pad, box.top - pad);
                } finally {
                    canvas.restoreToCount(saved);
                }
                blurFailures = 0;
                return true;
            } catch (Throwable t) {
                blurFailures++;
                return false;
            }
        }

        /** The lighter capsule behind the tab Instagram marks selected, sliding when it changes. */
        private void drawCapsule(Canvas canvas, ViewGroup view) {
            View selected = null;
            for (int i = 0; i < view.getChildCount(); i++) {
                View tab = view.getChildAt(i);
                if (tab.isSelected() && tab.getVisibility() == View.VISIBLE && tab.getWidth() > 0) {
                    selected = tab;
                    break;
                }
            }
            if (selected == null) return;
            float inset = CAPSULE_INSET_DP * density;
            float top = box.top + inset;
            float bottom = box.bottom - inset;
            if (bottom <= top) return;
            float targetLeft = Math.max(selected.getX() + inset, box.left + inset);
            float targetRight = Math.min(selected.getX() + selected.getWidth() - inset, box.right - inset);
            if (targetRight <= targetLeft) return;

            long now = SystemClock.uptimeMillis();
            if (!haveCapsule) {
                haveCapsule = true;
                nowLeft = fromLeft = toLeft = targetLeft;
                nowRight = fromRight = toRight = targetRight;
                slideStart = now - SLIDE_MS;
            } else if (targetLeft != toLeft || targetRight != toRight) {
                fromLeft = nowLeft;
                fromRight = nowRight;
                toLeft = targetLeft;
                toRight = targetRight;
                slideStart = now;
            }
            float t = Math.min(1f, (now - slideStart) / (float) SLIDE_MS);
            float eased = 1f - (1f - t) * (1f - t);
            nowLeft = fromLeft + (toLeft - fromLeft) * eased;
            nowRight = fromRight + (toRight - fromRight) * eased;
            shape.set(nowLeft, top, nowRight, bottom);
            float round = shape.height() / 2f;
            canvas.drawRoundRect(shape, round, round, capsule);
            if (t < 1f) invalidateSelf(); // keep the slide going until it lands
        }

        /** The pill's translucency is in its own colors, so a view-level alpha is not applied to it. */
        @Override public void setAlpha(int alpha) {}

        @Override public void setColorFilter(ColorFilter filter) {
            edge.setColorFilter(filter);
            capsule.setColorFilter(filter);
            fill.setColorFilter(filter);
            invalidateSelf();
        }

        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /**
     * What is under the pill, as a render node: the views drawn before the bar in its frame,
     * recorded at a quarter of their size and blurred by the effect on the node. Android 12 and
     * newer only; nothing else touches this class before that check passes.
     */
    private static final class Backdrop {
        private final RenderNode node = new RenderNode("feurstagram-glass");
        private int width = -1;
        private int height = -1;
        private float effectRadius = -1f;

        /**
         * Records the screens under the pill. [box] is the pill in the bar's coordinates, [pad] is
         * how far past it the recording reaches so the blur has something to blur at the edge.
         * False when the bar is not in a frame with screens drawn before it.
         */
        boolean record(ViewGroup bar, RectF box, float pad, float blurPx) {
            if (!(bar.getParent() instanceof ViewGroup)) return false;
            ViewGroup parent = (ViewGroup) bar.getParent();
            int index = parent.indexOfChild(bar);
            if (index <= 0) return false;
            float scale = 1f / DOWNSAMPLE;
            int w = Math.max(1, (int) Math.ceil((box.width() + 2 * pad) * scale));
            int h = Math.max(1, (int) Math.ceil((box.height() + 2 * pad) * scale));
            float radius = Math.max(1f, blurPx * scale);
            if (w != width || h != height || radius != effectRadius) {
                node.setPosition(0, 0, w, h);
                node.setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP));
                width = w;
                height = h;
                effectRadius = radius;
            }
            float originX = bar.getX() + box.left - pad;
            float originY = bar.getY() + box.top - pad;
            Canvas recording = node.beginRecording(w, h);
            try {
                recording.scale(scale, scale);
                recording.translate(-originX, -originY);
                for (int i = 0; i < index; i++) {
                    View child = parent.getChildAt(i);
                    if (child == null || child.getVisibility() != View.VISIBLE || child.getAlpha() <= 0f) continue;
                    int saved = recording.save();
                    recording.translate(child.getX(), child.getY());
                    child.draw(recording);
                    recording.restoreToCount(saved);
                }
            } finally {
                node.endRecording();
            }
            return true;
        }

        /** Draws the recorded node with its top left at (left, top) in the canvas. */
        void draw(Canvas canvas, float left, float top) {
            int saved = canvas.save();
            canvas.translate(left, top);
            canvas.scale(DOWNSAMPLE, DOWNSAMPLE);
            canvas.drawRenderNode(node);
            canvas.restoreToCount(saved);
        }
    }
}
