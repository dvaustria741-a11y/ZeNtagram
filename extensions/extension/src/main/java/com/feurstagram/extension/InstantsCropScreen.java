package com.feurstagram.extension;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

/**
 * Full-screen crop/position preview shown before the photo is armed.
 *
 * The photo fills the view and can be dragged and pinched. A dark vignette
 * covers everything outside the squircle frame; a white outline marks the
 * frame boundary so the user can see exactly what will be sent.
 *
 * The frame is centered and sized to match the actual Instants viewfinder
 * proportions (FRAME_W_FRACTION wide, FRAME_ASPECT tall).
 */
final class InstantsCropScreen extends View {

    interface Listener {
        void onCropChanged(float left, float top, float right, float bottom);
    }

    private static final float MAX_ZOOM        = 6f;
    // Mirror the constants from InstantsGallery so the preview matches what will be sent.
    private static final float FRAME_W_FRACTION = 522f / 720f;
    private static final float FRAME_ASPECT     = 527f / 522f;

    private final Bitmap   source;
    private final Listener listener;
    private final Paint bitmapPaint   = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint vignettePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outlinePaint  = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path  squirclePath  = new Path();
    private final Path  vignettePath  = new Path();
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector      dragDetector;

    // Frame bounds within this view (px)
    private int frameL, frameT, frameW, frameH;
    // Pan/zoom state (absolute: tx,ty are the top-left of the scaled bitmap in view coords)
    private float scale = 1f;
    private float cover = 1f;
    private float tx;
    private float ty;

    InstantsCropScreen(Context context, Bitmap source, Listener listener) {
        super(context);
        this.source   = source;
        this.listener = listener;

        float density = context.getResources().getDisplayMetrics().density;

        vignettePaint.setColor(0xAA000000);

        outlinePaint.setStyle(Paint.Style.STROKE);
        outlinePaint.setColor(0xFFFFFFFF);
        outlinePaint.setStrokeWidth(2f * density);

        scaleDetector = new ScaleGestureDetector(context,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector d) {
                float next  = Math.min(Math.max(scale * d.getScaleFactor(), cover), cover * MAX_ZOOM);
                float ratio = next / scale;
                tx    = d.getFocusX() - (d.getFocusX() - tx) * ratio;
                ty    = d.getFocusY() - (d.getFocusY() - ty) * ratio;
                scale = next;
                clamp();
                invalidate();
                return true;
            }
        });

        dragDetector = new GestureDetector(context,
                new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onScroll(MotionEvent e1, MotionEvent e2,
                                              float dx, float dy) {
                tx -= dx;
                ty -= dy;
                clamp();
                invalidate();
                return true;
            }
        });
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        if (w <= 0 || h <= 0 || source.getWidth() <= 0 || source.getHeight() <= 0) return;

        frameW = Math.round(w * FRAME_W_FRACTION);
        frameH = Math.round(frameW * FRAME_ASPECT);
        frameL = (w - frameW) / 2;
        frameT = (h - frameH) / 2;

        // Build squircle path translated to frame position.
        Path local = new Path();
        InstantsCropView.squircle(local, frameW, frameH);
        squirclePath.reset();
        squirclePath.addPath(local, frameL, frameT);

        // Vignette: full-view rect minus squircle interior (even-odd fill).
        vignettePath.reset();
        vignettePath.addRect(0, 0, w, h, Path.Direction.CW);
        vignettePath.addPath(squirclePath);
        vignettePath.setFillType(Path.FillType.EVEN_ODD);

        // Cover: photo fills the frame at minimum scale.
        cover = Math.max(frameW / (float) source.getWidth(),
                         frameH / (float) source.getHeight());
        scale = cover;
        tx = frameL + (frameW - source.getWidth()  * scale) / 2f;
        ty = frameT + (frameH - source.getHeight() * scale) / 2f;
        report();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        // 1. Full photo (extends beyond the frame so the user can drag into the frame).
        canvas.save();
        canvas.translate(tx, ty);
        canvas.scale(scale, scale);
        canvas.drawBitmap(source, 0, 0, bitmapPaint);
        canvas.restore();

        // 2. Dark vignette outside the squircle.
        canvas.drawPath(vignettePath, vignettePaint);

        // 3. White squircle outline.
        canvas.drawPath(squirclePath, outlinePaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
        scaleDetector.onTouchEvent(event);
        if (!scaleDetector.isInProgress()) dragDetector.onTouchEvent(event);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) report();
        return true;
    }

    private void clamp() {
        scale = Math.min(Math.max(scale, cover), cover * MAX_ZOOM);
        // Photo must always cover the frame rect so no black shows inside the squircle.
        float maxTx = (float) frameL;
        float minTx = frameL + frameW - source.getWidth()  * scale;
        float maxTy = (float) frameT;
        float minTy = frameT + frameH - source.getHeight() * scale;
        tx = Math.min(maxTx, Math.max(minTx, tx));
        ty = Math.min(maxTy, Math.max(minTy, ty));
    }

    private void report() {
        if (frameW <= 0 || frameH <= 0 || scale <= 0f) return;
        float bw = source.getWidth();
        float bh = source.getHeight();
        listener.onCropChanged(
                (frameL - tx) / scale / bw,
                (frameT - ty) / scale / bh,
                (frameL + frameW - tx) / scale / bw,
                (frameT + frameH - ty) / scale / bh);
    }
}
