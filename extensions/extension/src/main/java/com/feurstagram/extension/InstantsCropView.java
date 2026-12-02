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
 * The picked photo shown in place of the Instants viewfinder. It is sized to exactly
 * the viewfinder's bounding rect. It paints solid black first to cover the live camera
 * in the corners, then clips the photo to the viewfinder's squircle shape so the camera
 * is completely hidden. Drag to move, pinch to zoom, the round X discards.
 */
final class InstantsCropView extends View {

    interface Listener {
        void onCrop(float left, float top, float right, float bottom);
        void onDiscard();
    }

    private static final float MAX_ZOOM = 6f;

    // Viewfinder corner radii as fractions of its width, measured from a screen recording
    // of the live preview: tight at the top, wide at the bottom.
    private static final float TOP_RADIUS     = 0.09f;
    private static final float BOTTOM_RADIUS  = 0.32f;
    // Control-point length of a corner curve, as a fraction of its radius. A circle is 0.5523;
    // a larger value gives the softer, squircle-like corner the viewfinder has.
    private static final float CORNER_CONTROL = 0.62f;

    private final Bitmap   source;
    private final Listener listener;
    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint blackPaint  = new Paint();
    private final Paint chipPaint   = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint crossPaint  = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path  clip        = new Path();
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector      dragDetector;

    private float scale = 1f;
    private float cover = 1f;
    private float tx;
    private float ty;
    private float chipRadius;
    private float chipCx;
    private float chipCy;
    private boolean chipDown;

    InstantsCropView(Context context, Bitmap source, Listener listener) {
        super(context);
        this.source   = source;
        this.listener = listener;

        float density = context.getResources().getDisplayMetrics().density;
        chipRadius = 16 * density;

        blackPaint.setColor(0xFF000000);

        chipPaint.setColor(0x99000000);

        crossPaint.setColor(0xFFFFFFFF);
        crossPaint.setStyle(Paint.Style.STROKE);
        crossPaint.setStrokeWidth(2 * density);
        crossPaint.setStrokeCap(Paint.Cap.ROUND);

        setContentDescription("Photo to send. Drag to move, pinch to zoom.");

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

    Bitmap source() { return source; }

    /** The viewfinder outline for a {@code w} by {@code h} box, written into {@code out}. */
    static void squircle(Path out, float w, float h) {
        float rt = Math.min(TOP_RADIUS    * w, Math.min(w, h) / 2f);
        float rb = Math.min(BOTTOM_RADIUS * w, Math.min(w, h) / 2f);
        float kt = CORNER_CONTROL * rt;
        float kb = CORNER_CONTROL * rb;
        out.reset();
        out.moveTo(rt, 0);
        out.lineTo(w - rt, 0);
        out.cubicTo(w - rt + kt, 0,  w, rt - kt,  w, rt);
        out.lineTo(w, h - rb);
        out.cubicTo(w, h - rb + kb,  w - rb + kb, h,  w - rb, h);
        out.lineTo(rb, h);
        out.cubicTo(rb - kb, h,  0, h - rb + kb,  0, h - rb);
        out.lineTo(0, rt);
        out.cubicTo(0, rt - kt,  rt - kt, 0,  rt, 0);
        out.close();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        if (w <= 0 || h <= 0 || source.getWidth() <= 0 || source.getHeight() <= 0) return;
        cover = Math.max(w / (float) source.getWidth(), h / (float) source.getHeight());
        scale = cover;
        tx = (w - source.getWidth()  * scale) / 2f;
        ty = (h - source.getHeight() * scale) / 2f;
        squircle(clip, w, h);
        float margin = chipRadius / 2f;
        chipCx = w - chipRadius - margin;
        chipCy = chipRadius + margin;
        report();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        // 1. Black fill over the whole view — covers the live camera in the corners
        //    outside the squircle shape.
        canvas.drawRect(0, 0, getWidth(), getHeight(), blackPaint);

        // 2. Photo clipped to the squircle on top of the black.
        canvas.save();
        canvas.clipPath(clip);
        canvas.translate(tx, ty);
        canvas.scale(scale, scale);
        canvas.drawBitmap(source, 0, 0, bitmapPaint);
        canvas.restore();

        // 3. Discard chip (X button).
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
            if (action == MotionEvent.ACTION_UP)                                   listener.onDiscard();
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
        tx = Math.min(0f, Math.max(getWidth()  - source.getWidth()  * scale, tx));
        ty = Math.min(0f, Math.max(getHeight() - source.getHeight() * scale, ty));
    }

    private void report() {
        if (getWidth() <= 0 || getHeight() <= 0 || scale <= 0f) return;
        float bw = source.getWidth();
        float bh = source.getHeight();
        listener.onCrop(-tx / scale / bw, -ty / scale / bh,
                (getWidth()  - tx) / scale / bw,
                (getHeight() - ty) / scale / bh);
    }
}
