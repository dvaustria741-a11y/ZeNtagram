package com.feurstagram.extension;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

/**
 * The picked photo shown over the Instants viewfinder. Drag to move, pinch to zoom,
 * the round X discards it. Reports the visible part of the photo as fractions of its
 * size, which is what the next shutter press sends.
 */
final class InstantsCropView extends View {

    interface Listener {
        void onCrop(float left, float top, float right, float bottom);
        void onDiscard();
    }

    private static final float MAX_ZOOM = 6f;

    private final Bitmap source;
    private final Listener listener;
    private final float radius;
    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint chipPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint crossPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clip = new Path();
    private final RectF bounds = new RectF();
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector dragDetector;

    private float scale = 1f;
    private float cover = 1f;
    private float tx;
    private float ty;
    private float chipRadius;
    private float chipCx;
    private float chipCy;
    private boolean chipDown;

    InstantsCropView(Context context, Bitmap source, float radiusPx, Listener listener) {
        super(context);
        this.source = source;
        this.listener = listener;
        this.radius = radiusPx;
        float density = context.getResources().getDisplayMetrics().density;
        chipRadius = 16 * density;
        chipPaint.setColor(0x99000000);
        crossPaint.setColor(0xFFFFFFFF);
        crossPaint.setStyle(Paint.Style.STROKE);
        crossPaint.setStrokeWidth(2 * density);
        crossPaint.setStrokeCap(Paint.Cap.ROUND);
        setContentDescription("Photo to send. Drag to move, pinch to zoom.");
        scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector detector) {
                float next = Math.min(Math.max(scale * detector.getScaleFactor(), cover), cover * MAX_ZOOM);
                float ratio = next / scale;
                tx = detector.getFocusX() - (detector.getFocusX() - tx) * ratio;
                ty = detector.getFocusY() - (detector.getFocusY() - ty) * ratio;
                scale = next;
                clamp();
                invalidate();
                return true;
            }
        });
        dragDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) {
                return true;
            }
            @Override public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                tx -= dx;
                ty -= dy;
                clamp();
                invalidate();
                return true;
            }
        });
    }

    Bitmap source() {
        return source;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        if (w <= 0 || h <= 0 || source.getWidth() <= 0 || source.getHeight() <= 0) return;
        cover = Math.max(w / (float) source.getWidth(), h / (float) source.getHeight());
        scale = cover;
        tx = (w - source.getWidth() * scale) / 2f;
        ty = (h - source.getHeight() * scale) / 2f;
        bounds.set(0, 0, w, h);
        clip.reset();
        clip.addRoundRect(bounds, radius, radius, Path.Direction.CW);
        float margin = chipRadius / 2f;
        chipCx = w - chipRadius - margin;
        chipCy = chipRadius + margin;
        report();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.save();
        canvas.clipPath(clip);
        canvas.translate(tx, ty);
        canvas.scale(scale, scale);
        canvas.drawBitmap(source, 0, 0, bitmapPaint);
        canvas.restore();
        canvas.drawCircle(chipCx, chipCy, chipRadius, chipPaint);
        float arm = chipRadius * 0.4f;
        canvas.drawLine(chipCx - arm, chipCy - arm, chipCx + arm, chipCy + arm, crossPaint);
        canvas.drawLine(chipCx - arm, chipCy + arm, chipCx + arm, chipCy - arm, crossPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            chipDown = Math.hypot(event.getX() - chipCx, event.getY() - chipCy) <= chipRadius * 1.4f;
        }
        if (chipDown) {
            if (action == MotionEvent.ACTION_UP) listener.onDiscard();
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) chipDown = false;
            return true;
        }
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
        scaleDetector.onTouchEvent(event);
        if (!scaleDetector.isInProgress()) dragDetector.onTouchEvent(event);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) report();
        return true;
    }

    private void clamp() {
        scale = Math.min(Math.max(scale, cover), cover * MAX_ZOOM);
        tx = Math.min(0f, Math.max(getWidth() - source.getWidth() * scale, tx));
        ty = Math.min(0f, Math.max(getHeight() - source.getHeight() * scale, ty));
    }

    private void report() {
        if (getWidth() <= 0 || getHeight() <= 0 || scale <= 0f) return;
        float bw = source.getWidth();
        float bh = source.getHeight();
        listener.onCrop(-tx / scale / bw, -ty / scale / bh,
                (getWidth() - tx) / scale / bw, (getHeight() - ty) / scale / bh);
    }
}
