package com.feurstagram.extension;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.Toast;

import java.lang.ref.WeakReference;

/**
 * Upload a photo from the gallery to Instants.
 *
 * Instagram's Android Instants camera only takes live shots. A button over the
 * camera opens the system picker; the chosen photo is held here and replaces the
 * frame of the next shutter press, so Instagram's own capture, preview and send
 * path does the rest. The replacement happens in {@link #takePending}, called
 * from the constructor of the camera view model's capture coroutine.
 */
public final class InstantsGallery {

    private static final int BUTTON_DP = 44;
    private static final int MARGIN_END_DP = 22;
    // Uncalibrated: sits above the Friends chip, right of the shutter. Adjust on device.
    private static final int MARGIN_BOTTOM_DP = 150;
    private static final int MAX_SIDE = 4096;
    private static final long PENDING_TTL_MS = 120_000L;

    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static Bitmap pending;
    private static long pendingAt;
    private static boolean cameraOpen;
    private static boolean registered;
    private static WeakReference<View> button = new WeakReference<>(null);

    private InstantsGallery() {}

    /** Called when the Instants camera view model is created. */
    public static void onCameraOpened(Object viewModel) {
        MAIN.post(() -> {
            cameraOpen = true;
            try {
                Activity activity = Activities.latest();
                if (activity == null) return;
                register(activity);
                attach(activity);
            } catch (Throwable ignored) {
            }
        });
    }

    /** Called when the Instants camera view model is cleared. */
    public static void onCameraClosed() {
        MAIN.post(() -> {
            cameraOpen = false;
            detach();
            synchronized (LOCK) {
                pending = null;
            }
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
        if (source == null || frame == null || source.isRecycled()) return frame;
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

    static void setPending(Bitmap bitmap) {
        synchronized (LOCK) {
            pending = bitmap;
            pendingAt = System.currentTimeMillis();
        }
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

    private static void register(Activity activity) {
        if (registered) return;
        Application app = activity.getApplication();
        if (app == null) return;
        registered = true;
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity a) {
                if (cameraOpen && !(a instanceof InstantsPickerActivity)) attach(a);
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

    private static void attach(Activity activity) {
        if (!Activities.isUsable(activity)) return;
        View existing = button.get();
        if (existing != null && existing.getParent() != null) return;
        ViewGroup content = activity.findViewById(android.R.id.content);
        if (content == null) return;
        float density = activity.getResources().getDisplayMetrics().density;
        int size = Math.round(BUTTON_DP * density);

        ImageView view = new ImageView(activity);
        view.setImageResource(android.R.drawable.ic_menu_gallery);
        view.setColorFilter(0xFFFFFFFF);
        int pad = Math.round(10 * density);
        view.setPadding(pad, pad, pad, pad);
        GradientDrawable background = new GradientDrawable();
        background.setShape(GradientDrawable.OVAL);
        background.setColor(0x99000000);
        view.setBackground(background);
        view.setContentDescription("Upload a photo to Instants");
        view.setOnClickListener(v -> openPicker(v.getContext()));

        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(size, size,
                Gravity.BOTTOM | Gravity.END);
        params.setMarginEnd(Math.round(MARGIN_END_DP * density));
        params.bottomMargin = Math.round(MARGIN_BOTTOM_DP * density);
        content.addView(view, params);
        button = new WeakReference<>(view);
    }

    private static void detach() {
        View view = button.get();
        button = new WeakReference<>(null);
        if (view == null) return;
        ViewGroup parent = view.getParent() instanceof ViewGroup ? (ViewGroup) view.getParent() : null;
        if (parent != null) parent.removeView(view);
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
}
