package com.feurstagram.extension;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.hardware.camera2.CameraManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.util.HashSet;
import java.util.Set;

/**
 * Upload a photo from the gallery to Instants.
 *
 * Instagram's Android Instants camera only takes live shots. A white gallery icon
 * next to the grid icon in the camera's top bar opens the system picker and a
 * preview screen. The accepted photo is held here and replaces the frame of the
 * next shutter press, so Instagram's own capture, preview and send path does the
 * rest. The replacement happens in {@link #takePending}, called from the
 * constructor of the camera view model's capture coroutine.
 *
 * The icon is shown only while the camera device is in use. The camera screen is
 * left composed but unbound when another Instants screen (for example the viewer
 * for other people's instants) is on top, so camera availability is the signal.
 */
public final class InstantsGallery {

    private static final int BUTTON_DP = 40;
    private static final int ICON_DP = 24;
    // Uncalibrated placement, read from the iOS recording: the icon sits left of the
    // grid icon in the top bar. Adjust these three after a screenshot from the device.
    private static final float END_FRACTION = 0.27f;
    private static final int TOP_OFFSET_DP = 8;
    private static final int FALLBACK_STATUS_DP = 24;

    private static final int MAX_SIDE = 2048;
    private static final int THUMB_PX = 96;
    private static final long PENDING_TTL_MS = 120_000L;
    private static final long REFRESH_DELAY_MS = 250L;

    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable REFRESH = InstantsGallery::refresh;

    // Guarded by LOCK
    private static Bitmap pending;
    private static long pendingAt;

    // Main thread only
    private static Bitmap thumb;
    private static boolean cameraOpen;
    private static boolean lifecycleRegistered;
    private static CameraManager.AvailabilityCallback cameraCallback;
    private static final Set<String> busyCameras = new HashSet<>();
    private static WeakReference<View> button = new WeakReference<>(null);

    private InstantsGallery() {}

    /** Called when the Instants camera view model is created. */
    public static void onCameraOpened(Object viewModel) {
        MAIN.post(() -> {
            cameraOpen = true;
            try {
                Activity activity = Activities.latest();
                if (activity != null) {
                    registerLifecycle(activity);
                    watchCamera(activity);
                }
            } catch (Throwable ignored) {
            }
            scheduleRefresh();
        });
    }

    /** Called when the Instants camera view model is cleared. */
    public static void onCameraClosed() {
        MAIN.post(() -> {
            cameraOpen = false;
            thumb = null;
            synchronized (LOCK) {
                pending = null;
            }
            detach();
        });
    }

    /**
     * Swap the captured frame for the armed gallery photo, once. The result has the
     * frame's exact size so Instagram's rotation and encoding treat it like the shot
     * it replaces. Without an armed photo the frame is returned untouched.
     */
    public static Bitmap takePending(Bitmap frame) {
        Bitmap source;
        long armedAt;
        synchronized (LOCK) {
            source = pending;
            armedAt = pendingAt;
            pending = null;
        }
        if (source == null) return frame;
        MAIN.post(() -> {
            thumb = null;
            updateButtonImage();
        });
        if (frame == null || source.isRecycled()) return frame;
        if (System.currentTimeMillis() - armedAt > PENDING_TTL_MS) return frame;
        int width = frame.getWidth();
        int height = frame.getHeight();
        if (!validSize(width, height)) return frame;
        try {
            int[] crop = centerCrop(source.getWidth(), source.getHeight(), width, height);
            if (crop == null) return frame;
            Bitmap out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
            new Canvas(out).drawBitmap(source, new Rect(crop[0], crop[1], crop[2], crop[3]),
                    new Rect(0, 0, width, height), paint);
            return out;
        } catch (Throwable t) {
            return frame;
        }
    }

    /** Arms a photo for the next shutter press. Call on the main thread. */
    static void setPending(Bitmap bitmap) {
        synchronized (LOCK) {
            pending = bitmap;
            pendingAt = System.currentTimeMillis();
        }
        thumb = circleThumb(bitmap, THUMB_PX);
        updateButtonImage();
        scheduleRefresh();
    }

    static int maxSide() {
        return MAX_SIDE;
    }

    /** Source rectangle {left, top, right, bottom} that fills the destination aspect. Null if a size is invalid. */
    static int[] centerCrop(int srcW, int srcH, int dstW, int dstH) {
        if (!validSize(srcW, srcH) || !validSize(dstW, dstH)) return null;
        long lhs = (long) srcW * dstH;
        long rhs = (long) srcH * dstW;
        if (lhs == rhs) return new int[] {0, 0, srcW, srcH};
        if (lhs > rhs) {
            int w = (int) Math.max(1, Math.min(srcW, (long) srcH * dstW / dstH));
            int left = (srcW - w) / 2;
            return new int[] {left, 0, left + w, srcH};
        }
        int h = (int) Math.max(1, Math.min(srcH, (long) srcW * dstH / dstW));
        int top = (srcH - h) / 2;
        return new int[] {0, top, srcW, top + h};
    }

    /** Power-of-two sample size that brings the longest side to at most maxSide. */
    static int sampleSize(int width, int height, int maxSide) {
        if (width <= 0 || height <= 0 || maxSide <= 0) return 1;
        int size = 1;
        int longest = Math.max(width, height);
        while (longest / size > maxSide) size *= 2;
        return size;
    }

    /** Clockwise degrees for an EXIF orientation tag value; mirrored tags are not handled. */
    static int exifRotation(int orientation) {
        switch (orientation) {
            case 3: return 180;
            case 6: return 90;
            case 8: return 270;
            default: return 0;
        }
    }

    private static boolean validSize(int w, int h) {
        return w > 0 && h > 0 && w <= 8192 && h <= 8192;
    }

    private static Bitmap circleThumb(Bitmap source, int px) {
        try {
            int[] crop = centerCrop(source.getWidth(), source.getHeight(), 1, 1);
            if (crop == null) return null;
            Bitmap square = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
            new Canvas(square).drawBitmap(source, new Rect(crop[0], crop[1], crop[2], crop[3]),
                    new Rect(0, 0, px, px), new Paint(Paint.FILTER_BITMAP_FLAG));
            Bitmap out = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(out);
            float stroke = px * 0.06f;
            Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
            fill.setShader(new BitmapShader(square, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
            canvas.drawCircle(px / 2f, px / 2f, px / 2f - stroke, fill);
            Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(stroke);
            ring.setColor(0xFFFFFFFF);
            canvas.drawCircle(px / 2f, px / 2f, px / 2f - stroke / 2f, ring);
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void registerLifecycle(Activity activity) {
        if (lifecycleRegistered) return;
        Application app = activity.getApplication();
        if (app == null) return;
        lifecycleRegistered = true;
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity a) {
                scheduleRefresh();
            }
            @Override public void onActivityPaused(Activity a) {
                if (!(a instanceof InstantsPickerActivity)) detach();
            }
            @Override public void onActivityDestroyed(Activity a) {
                if (!(a instanceof InstantsPickerActivity)) detach();
            }
            @Override public void onActivityCreated(Activity a, Bundle state) {}
            @Override public void onActivityStarted(Activity a) {}
            @Override public void onActivityStopped(Activity a) {}
            @Override public void onActivitySaveInstanceState(Activity a, Bundle state) {}
        });
    }

    private static void watchCamera(Context context) {
        if (cameraCallback != null) return;
        try {
            CameraManager manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
            if (manager == null) return;
            CameraManager.AvailabilityCallback callback = new CameraManager.AvailabilityCallback() {
                @Override public void onCameraAvailable(String id) {
                    busyCameras.remove(id);
                    scheduleRefresh();
                }
                @Override public void onCameraUnavailable(String id) {
                    busyCameras.add(id);
                    scheduleRefresh();
                }
            };
            manager.registerAvailabilityCallback(callback, MAIN);
            cameraCallback = callback;
        } catch (Throwable ignored) {
        }
    }

    // Without a working camera callback there is no signal, so the icon stays visible.
    private static boolean cameraInUse() {
        return cameraCallback == null || !busyCameras.isEmpty();
    }

    private static void scheduleRefresh() {
        MAIN.removeCallbacks(REFRESH);
        MAIN.postDelayed(REFRESH, REFRESH_DELAY_MS);
    }

    private static void refresh() {
        Activity activity = Activities.latest();
        boolean show = cameraOpen && cameraInUse() && activity != null
                && !(activity instanceof InstantsPickerActivity);
        if (show) attach(activity); else detach();
    }

    private static void attach(Activity activity) {
        if (!Activities.isUsable(activity)) return;
        View existing = button.get();
        if (existing != null && existing.getParent() != null) {
            if (existing.getContext() == activity) {
                updateButtonImage();
                return;
            }
            detach();
        }
        ViewGroup content = activity.findViewById(android.R.id.content);
        if (content == null) return;
        float density = activity.getResources().getDisplayMetrics().density;

        ImageView view = new ImageView(activity);
        view.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        view.setContentDescription("Upload a photo to Instants");
        view.setOnClickListener(v -> openPicker(v.getContext()));
        button = new WeakReference<>(view);
        updateButtonImage();

        int size = Math.round(BUTTON_DP * density);
        int contentWidth = content.getWidth() > 0 ? content.getWidth()
                : activity.getResources().getDisplayMetrics().widthPixels;
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(size, size,
                Gravity.TOP | Gravity.END);
        params.setMarginEnd(Math.round(contentWidth * END_FRACTION));
        params.topMargin = topInset(content, density) + Math.round(TOP_OFFSET_DP * density);
        content.addView(view, params);
    }

    // Distance from the top of the content view down to below the status bar.
    private static int topInset(ViewGroup content, float density) {
        int inset = Math.round(FALLBACK_STATUS_DP * density);
        WindowInsets insets = content.getRootWindowInsets();
        if (insets != null) inset = insets.getSystemWindowInsetTop();
        int[] location = new int[2];
        content.getLocationOnScreen(location);
        return Math.max(0, inset - location[1]);
    }

    private static void updateButtonImage() {
        View view = button.get();
        if (!(view instanceof ImageView)) return;
        ImageView image = (ImageView) view;
        float density = image.getResources().getDisplayMetrics().density;
        int padding;
        if (thumb != null) {
            image.setImageBitmap(thumb);
            padding = Math.round(2 * density);
        } else {
            image.setImageDrawable(new GalleryIcon());
            padding = Math.round((BUTTON_DP - ICON_DP) / 2f * density);
        }
        image.setPadding(padding, padding, padding, padding);
    }

    private static void detach() {
        View view = button.get();
        button = new WeakReference<>(null);
        if (view == null) return;
        if (view.getParent() instanceof ViewGroup) ((ViewGroup) view.getParent()).removeView(view);
    }

    private static void openPicker(Context context) {
        try {
            Intent intent = new Intent(context, InstantsPickerActivity.class);
            if (!(context instanceof Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
        } catch (Throwable t) {
            Toast.makeText(context, "Could not open the photo picker", Toast.LENGTH_SHORT).show();
        }
    }

    /** White outline picture icon, drawn so its colour never depends on a system drawable. */
    private static final class GalleryIcon extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mountains = new Path();
        private final RectF frame = new RectF();

        GalleryIcon() {
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(0xFFFFFFFF);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override public void draw(Canvas canvas) {
            Rect b = getBounds();
            float s = Math.min(b.width(), b.height());
            if (s <= 0) return;
            paint.setStrokeWidth(s * 0.085f);
            float inset = s * 0.12f;
            float l = b.left + inset;
            float t = b.top + inset;
            float r = b.right - inset;
            float bt = b.bottom - inset;
            float w = r - l;
            float h = bt - t;
            frame.set(l, t, r, bt);
            canvas.drawRoundRect(frame, s * 0.16f, s * 0.16f, paint);
            canvas.drawCircle(l + w * 0.32f, t + h * 0.34f, s * 0.07f, paint);
            mountains.reset();
            mountains.moveTo(l + w * 0.08f, bt - h * 0.14f);
            mountains.lineTo(l + w * 0.42f, t + h * 0.52f);
            mountains.lineTo(l + w * 0.62f, t + h * 0.74f);
            mountains.lineTo(l + w * 0.76f, t + h * 0.60f);
            mountains.lineTo(r - w * 0.06f, bt - h * 0.14f);
            canvas.drawPath(mountains, paint);
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
