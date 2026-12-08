package com.feurstagram.extension;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.hardware.camera2.CameraManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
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
 * next to the grid icon in the camera's top bar opens the system picker. The picked
 * photo is shown over the viewfinder, where it can be dragged and zoomed, and it
 * replaces the frame of the next shutter press, so Instagram's own capture, preview
 * and send path does the rest. The replacement happens in {@link #takePending},
 * called from the constructor of the camera view model's capture coroutine.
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

    // Viewfinder frame measured by eye (about 10 px accurate) from 1080x2400 screenshots of the
    // Android Instants camera with the "New instant" header shown: left edge at 45 px, 990 px
    // wide and square. The top (514 px) is derived from the bottom edge seen at about 1505 px.
    // Stored as fractions of the screen. Not calibrated on other screen sizes.
    private static final float FRAME_LEFT = 45f / 1080f;
    private static final float FRAME_TOP = 514f / 2400f;
    static final float FRAME_WIDTH = 990f / 1080f;
    static final float FRAME_ASPECT = 1f;
    // Grown on every side so no edge of the live preview shows past the photo.
    private static final int FRAME_BLEED_DP = 2;

    private static final int MAX_SIDE = 2048;
    private static final long REFRESH_DELAY_MS = 250L;

    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable REFRESH = InstantsGallery::refresh;

    // Guarded by LOCK
    private static Bitmap pending;
    private static float[] pendingCrop;

    // Main thread only
    private static volatile boolean cameraOpen;
    private static boolean lifecycleRegistered;
    private static CameraManager.AvailabilityCallback cameraCallback;
    private static final Set<String> busyCameras = new HashSet<>();
    private static WeakReference<View> button = new WeakReference<>(null);
    private static WeakReference<View> overlay = new WeakReference<>(null);

    private InstantsGallery() {}

    /** Called when the Instants camera view model is created. */
    public static void onCameraOpened(Object viewModel) {
        InstantsMusic.onCameraOpened(viewModel);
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

    /**
     * Injected at the start of the recorded-video job's constructor. Returns the armed gallery video
     * once, else the file the camera just recorded.
     */
    public static java.io.File takePendingVideo(java.io.File recorded) {
        return InstantsVideo.takePending(recorded);
    }

    /** Injected right after takePendingVideo, on the Float parameter that follows the File. */
    public static Float videoCropOffset(Float stock) {
        return InstantsVideo.cropOffset(stock);
    }

    /** Injected where the Instants video player's muted state is created; stock is always true. */
    public static boolean viewerStartsMuted(boolean stock) {
        return InstantsVideo.viewerStartsMuted(stock);
    }

    /** Called when the Instants camera view model is cleared. */
    public static void onCameraClosed() {
        InstantsMusic.onCameraClosed();
        InstantsVideo.discard();
        MAIN.post(() -> {
            cameraOpen = false;
            synchronized (LOCK) {
                pending = null;
                pendingCrop = null;
            }
            detachAll();
        });
    }

    /**
     * Swap the captured frame for the armed gallery photo, once. The result has the
     * frame's exact size so Instagram's rotation and encoding treat it like the shot
     * it replaces. The part of the photo sent is the part shown over the viewfinder.
     * Without an armed photo the frame is returned untouched.
     */
    public static Bitmap takePending(Bitmap frame) {
        Bitmap source;
        float[] crop;
        synchronized (LOCK) {
            source = pending;
            crop = pendingCrop;
            pending = null;
            pendingCrop = null;
        }
        if (source == null) return frame;
        MAIN.post(InstantsGallery::detachOverlay);
        if (frame == null || source.isRecycled()) return frame;
        int width = frame.getWidth();
        int height = frame.getHeight();
        if (!validSize(width, height)) return frame;
        try {
            int[] r = cropWithin(source.getWidth(), source.getHeight(), crop, width, height);
            if (r == null) return frame;
            Bitmap out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
            new Canvas(out).drawBitmap(source, new Rect(r[0], r[1], r[2], r[3]),
                    new Rect(0, 0, width, height), paint);
            return out;
        } catch (Throwable t) {
            return frame;
        }
    }

    /** Arms a photo for the next shutter press. Call on the main thread. */
    static void setPending(Bitmap bitmap) {
        InstantsVideo.discard();
        synchronized (LOCK) {
            pending = bitmap;
            pendingCrop = null;
        }
        detachOverlay();
        scheduleRefresh();
    }

    /**
     * Arms a photo with a pre-confirmed crop rect from the Position & Crop screen.
     * The crop fractions are the same format as {@link #setCrop}: fractions of the
     * source bitmap's width/height. Call on the main thread.
     */
    static void setPendingWithCrop(Bitmap bitmap,
            float left, float top, float right, float bottom) {
        InstantsVideo.discard();
        synchronized (LOCK) {
            pending = bitmap;
            pendingCrop = new float[] {left, top, right, bottom};
        }
        detachOverlay();
        scheduleRefresh();
    }

    private static void setCrop(float left, float top, float right, float bottom) {
        synchronized (LOCK) {
            if (pending != null) pendingCrop = new float[] {left, top, right, bottom};
        }
    }

    /** A gallery video was armed, so a gallery photo must not also be. Main thread. */
    static void clearPhoto() {
        discard();
    }

    private static void discard() {
        synchronized (LOCK) {
            pending = null;
            pendingCrop = null;
        }
        detachOverlay();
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

    /**
     * Source rectangle for a frame. {@code region} is the wanted part of the source as
     * fractions {left, top, right, bottom}, or null for all of it; the result is the
     * largest rectangle inside it with the frame's aspect, centred. Null if a size is invalid.
     */
    static int[] cropWithin(int srcW, int srcH, float[] region, int dstW, int dstH) {
        if (!validSize(srcW, srcH)) return null;
        int left = 0;
        int top = 0;
        int width = srcW;
        int height = srcH;
        if (region != null && region.length == 4) {
            float l = clamp01(region[0]);
            float t = clamp01(region[1]);
            float r = clamp01(region[2]);
            float b = clamp01(region[3]);
            if (r > l && b > t) {
                left = Math.min(srcW - 1, Math.round(l * srcW));
                top = Math.min(srcH - 1, Math.round(t * srcH));
                width = Math.min(srcW - left, Math.max(1, Math.round((r - l) * srcW)));
                height = Math.min(srcH - top, Math.max(1, Math.round((b - t) * srcH)));
            }
        }
        int[] inner = centerCrop(width, height, dstW, dstH);
        if (inner == null) return null;
        return new int[] {left + inner[0], top + inner[1], left + inner[2], top + inner[3]};
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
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
                if (!(a instanceof InstantsPickerActivity)) detachAll();
            }
            @Override public void onActivityDestroyed(Activity a) {
                if (!(a instanceof InstantsPickerActivity)) detachAll();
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

    /** Whether the Instants camera screen is composed, which includes the viewer on top of it. Any thread. */
    static boolean isInstantsOpen() {
        return cameraOpen;
    }

    private static void refresh() {
        Activity activity = Activities.latest();
        boolean usable = cameraOpen && activity != null
                && !(activity instanceof InstantsPickerActivity) && Activities.isUsable(activity);
        // Another Instants screen (the viewer) on top: composed camera screen, camera unbound.
        boolean viewing = usable && cameraCallback != null && busyCameras.isEmpty();
        InstantsSaver.sync(viewing ? activity : null);
        boolean show = usable && cameraInUse();
        if (!show) {
            // Not detachAll(): that would also remove the saver button synced just above.
            detach();
            detachOverlay();
            InstantsMusic.sync(null);
            return;
        }
        attach(activity);
        syncOverlay(activity);
        InstantsMusic.sync(activity);
    }

    private static void attach(Activity activity) {
        if (!Activities.isUsable(activity)) return;
        View existing = button.get();
        if (existing != null && existing.getParent() != null) {
            if (existing.getContext() == activity) return;
            detach();
        }
        ViewGroup content = activity.findViewById(android.R.id.content);
        if (content == null) return;
        float density = activity.getResources().getDisplayMetrics().density;

        ImageView view = new ImageView(activity);
        view.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        view.setContentDescription("Upload a photo to Instants");
        view.setOnClickListener(v -> openPicker(v.getContext()));
        view.setImageDrawable(new GalleryIcon());
        int iconPad = Math.round((BUTTON_DP - ICON_DP) / 2f * density);
        view.setPadding(iconPad, iconPad, iconPad, iconPad);
        button = new WeakReference<>(view);

        content.addView(view, topBarParams(activity, content));
    }

    /** Placement of a top-bar button: left of the grid icon, below the status bar. */
    static FrameLayout.LayoutParams topBarParams(Activity activity, ViewGroup content) {
        float density = activity.getResources().getDisplayMetrics().density;
        int size = Math.round(BUTTON_DP * density);
        int contentWidth = content.getWidth() > 0 ? content.getWidth()
                : activity.getResources().getDisplayMetrics().widthPixels;
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(size, size,
                Gravity.TOP | Gravity.END);
        params.setMarginEnd(Math.round(contentWidth * END_FRACTION));
        params.topMargin = topInset(content, density) + Math.round(TOP_OFFSET_DP * density);
        return params;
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

    private static void syncOverlay(Activity activity) {
        Bitmap source;
        float[] region;
        synchronized (LOCK) {
            source = pending;
            region = pendingCrop == null ? null : pendingCrop.clone();
        }
        View existing = overlay.get();
        if (source == null) {
            detachOverlay();
            return;
        }
        if (existing instanceof InstantsCropView && existing.getParent() != null
                && existing.getContext() == activity && ((InstantsCropView) existing).source() == source) {
            return;
        }
        detachOverlay();
        ViewGroup content = activity.findViewById(android.R.id.content);
        if (content == null) return;
        float density = activity.getResources().getDisplayMetrics().density;
        DisplayMetrics screen = new DisplayMetrics();
        activity.getWindowManager().getDefaultDisplay().getRealMetrics(screen);
        int[] origin = new int[2];
        content.getLocationOnScreen(origin);
        int[] rect = frameRect(screen.widthPixels, screen.heightPixels, origin[0], origin[1],
                Math.round(FRAME_BLEED_DP * density));

        // The overlay is sized to the viewfinder rect and clips the photo to the viewfinder
        // shape, so the photo sits inside the frame the way the live preview does.
        InstantsCropView view = new InstantsCropView(activity, source, region,
                new InstantsCropView.Listener() {
                    @Override public void onCrop(float left, float top, float right, float bottom) {
                        setCrop(left, top, right, bottom);
                    }
                    @Override public void onDiscard() {
                        discard();
                    }
                });
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(rect[2], rect[3],
                Gravity.TOP | Gravity.START);
        params.setMarginStart(rect[0]);
        params.topMargin = rect[1];
        content.addView(view, params);
        overlay = new WeakReference<>(view);
    }

    /**
     * The viewfinder as {left, top, width, height} in the content view's coordinates, grown
     * by {@code bleed} on every side. Pure: screen size and the content view's screen origin in.
     */
    static int[] frameRect(int screenW, int screenH, int contentX, int contentY, int bleed) {
        int width = Math.round(screenW * FRAME_WIDTH);
        int height = Math.round(width * FRAME_ASPECT);
        int left = Math.round(screenW * FRAME_LEFT) - contentX - bleed;
        int top = Math.round(screenH * FRAME_TOP) - contentY - bleed;
        return new int[] {left, top, width + 2 * bleed, height + 2 * bleed};
    }

    private static void detachOverlay() {
        View view = overlay.get();
        overlay = new WeakReference<>(null);
        if (view == null) return;
        if (view.getParent() instanceof ViewGroup) ((ViewGroup) view.getParent()).removeView(view);
    }

    private static void detachAll() {
        InstantsSaver.detach();
        InstantsMusic.detach();
        detach();
        detachOverlay();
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
