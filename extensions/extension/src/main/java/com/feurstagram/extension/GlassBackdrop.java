package com.feurstagram.extension;

import android.graphics.Canvas;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.view.View;
import android.view.ViewGroup;

import java.util.ArrayList;
import java.util.List;

/**
 * What is under a glass view, as a render node: the views painted before it inside a root view,
 * recorded at a quarter of their size and blurred by the effect on the node, never read back from
 * the screen. Android 12 and newer only; nothing touches this class before that check passes.
 * Method from HushGram's glass bars (https://github.com/SysAdminDoc/HushGram, GPL-3.0), written
 * here in far less code and not run yet.
 *
 * <p>"Painted before" means the earlier children of every view on the path from the root down to
 * the glass view, in child order. Elevation, custom draw order and a child's scale or rotation are
 * not followed. The glass view itself is never drawn into its own backdrop, so it cannot recurse.
 * A video in a SurfaceView cannot be recorded and leaves a clear gap.
 */
final class GlassBackdrop {

    static final float DOWNSAMPLE = 4f;

    private final RenderNode node = new RenderNode("feurstagram-glass");
    private int width = -1;
    private int height = -1;
    private float effectRadius = -1f;

    /**
     * Records the views painted before [box] inside [root]. [area] is the glass in box coordinates
     * and [pad] how far past it the recording reaches, so the blur has something to blur at the
     * edge. False when [box] is not inside [root] or nothing is painted before it, in which case
     * there is nothing to blur.
     */
    boolean record(View box, ViewGroup root, RectF area, float pad, float blurPx) {
        // The views from the box up to the child of root that holds it.
        List<View> path = new ArrayList<>();
        View at = box;
        while (at != null && at != root) {
            path.add(at);
            at = at.getParent() instanceof View ? (View) at.getParent() : null;
        }
        if (at != root || path.isEmpty()) return false;

        // Where the box sits in the root's own coordinates.
        float boxX = 0f;
        float boxY = 0f;
        for (View view : path) {
            ViewGroup parent = (ViewGroup) view.getParent();
            boxX += view.getX() - parent.getScrollX();
            boxY += view.getY() - parent.getScrollY();
        }

        float scale = 1f / DOWNSAMPLE;
        int w = Math.max(1, (int) Math.ceil((area.width() + 2 * pad) * scale));
        int h = Math.max(1, (int) Math.ceil((area.height() + 2 * pad) * scale));
        float radius = Math.max(1f, blurPx * scale);
        if (w != width || h != height || radius != effectRadius) {
            node.setPosition(0, 0, w, h);
            node.setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP));
            width = w;
            height = h;
            effectRadius = radius;
        }

        boolean drew = false;
        Canvas recording = node.beginRecording(w, h);
        try {
            recording.scale(scale, scale);
            recording.translate(-(boxX + area.left - pad), -(boxY + area.top - pad));
            ViewGroup level = root;
            for (int k = path.size() - 1; k >= 0; k--) {
                View next = path.get(k);
                int index = level.indexOfChild(next);
                for (int i = 0; i < index; i++) {
                    View child = level.getChildAt(i);
                    if (child == null || child.getVisibility() != View.VISIBLE || child.getAlpha() <= 0f) continue;
                    int saved = recording.save();
                    recording.translate(child.getX() - level.getScrollX(), child.getY() - level.getScrollY());
                    child.draw(recording);
                    recording.restoreToCount(saved);
                    drew = true;
                }
                // Down into the next view on the path; its own earlier children come next round.
                recording.translate(next.getX() - level.getScrollX(), next.getY() - level.getScrollY());
                if (k > 0) level = (ViewGroup) next;
            }
        } finally {
            node.endRecording();
        }
        return drew;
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
