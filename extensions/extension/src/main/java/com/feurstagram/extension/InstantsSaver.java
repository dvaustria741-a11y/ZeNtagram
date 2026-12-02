package com.feurstagram.extension;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.ImageView;
import android.widget.Toast;

import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Save button for other people's instants.
 *
 * <p>It is shown while an Instants screen is on top of the camera screen without the camera
 * being in use, which is how {@link InstantsGallery} tells the viewer apart (see there). A tap
 * copies the pixels of the Instants window with {@link PixelCopy}, with the button hidden for
 * the copy, and writes them to Pictures/Feurstagram. It is a screen capture, so the result has
 * the screen's resolution and includes whatever else is on screen; it does not fetch the
 * original file from Instagram. A protected window may copy as black: turn on
 * "Allow screenshots everywhere" in Settings → Privacy and restart.
 */
final class InstantsSaver {

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final long HIDE_DELAY_MS = 120L;
    private static final String FOLDER = "Feurstagram";

    private static WeakReference<View> button = new WeakReference<>(null);
    private static boolean busy;

    private InstantsSaver() {}

    /** Show the button over {@code activity}, or remove it when null. Main thread. */
    static void sync(Activity activity) {
        if (activity == null) {
            detach();
            return;
        }
        View existing = button.get();
        if (existing != null && existing.getParent() != null && existing.getContext() == activity) return;
        detach();
        ViewGroup content = activity.findViewById(android.R.id.content);
        if (content == null) return;
        float density = activity.getResources().getDisplayMetrics().density;

        ImageView view = new ImageView(activity);
        view.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        view.setContentDescription("Save this instant");
        view.setImageDrawable(new SaveIcon());
        int pad = Math.round(8 * density);
        view.setPadding(pad, pad, pad, pad);
        view.setOnClickListener(v -> capture(activity, v));
        button = new WeakReference<>(view);
        content.addView(view, InstantsGallery.topBarParams(activity, content));
    }

    static void detach() {
        View view = button.get();
        button = new WeakReference<>(null);
        if (view != null && view.getParent() instanceof ViewGroup) {
            ((ViewGroup) view.getParent()).removeView(view);
        }
    }

    private static void capture(Activity activity, View trigger) {
        if (busy) return;
        if (Build.VERSION.SDK_INT < 29) {
            toast(activity, "Saving instants needs Android 10 or newer");
            return;
        }
        Window window = activity.getWindow();
        View decor = window == null ? null : window.getDecorView();
        if (decor == null || decor.getWidth() <= 0 || decor.getHeight() <= 0) {
            toast(activity, "Could not read the screen");
            return;
        }
        busy = true;
        Bitmap bitmap = Bitmap.createBitmap(decor.getWidth(), decor.getHeight(), Bitmap.Config.ARGB_8888);
        trigger.setVisibility(View.INVISIBLE);
        MAIN.postDelayed(() -> {
            try {
                PixelCopy.request(window, bitmap, result -> {
                    trigger.setVisibility(View.VISIBLE);
                    if (result == PixelCopy.SUCCESS) {
                        write(activity.getApplicationContext(), bitmap);
                    } else {
                        busy = false;
                        toast(activity, "Could not copy the screen (error " + result + ")");
                    }
                }, MAIN);
            } catch (Throwable t) {
                trigger.setVisibility(View.VISIBLE);
                busy = false;
                toast(activity, "Could not copy the screen");
            }
        }, HIDE_DELAY_MS);
    }

    private static void write(Context context, Bitmap bitmap) {
        new Thread(() -> {
            boolean saved = false;
            try {
                ContentResolver resolver = context.getContentResolver();
                ContentValues values = new ContentValues();
                values.put(MediaStore.Images.Media.DISPLAY_NAME, fileName(System.currentTimeMillis()));
                values.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
                values.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/" + FOLDER);
                values.put(MediaStore.Images.Media.IS_PENDING, 1);
                Uri uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                if (uri != null) {
                    try (OutputStream out = resolver.openOutputStream(uri)) {
                        saved = out != null && bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
                    }
                    if (saved) {
                        values.clear();
                        values.put(MediaStore.Images.Media.IS_PENDING, 0);
                        resolver.update(uri, values, null, null);
                    } else {
                        resolver.delete(uri, null, null);
                    }
                }
            } catch (Throwable ignored) {
                saved = false;
            }
            boolean ok = saved;
            MAIN.post(() -> {
                busy = false;
                bitmap.recycle();
                toast(context, ok ? "Saved to Pictures/" + FOLDER : "Could not save the instant");
            });
        }, "feurstagram-instant-save").start();
    }

    /** File name for a capture taken at {@code millis}. Pure. */
    static String fileName(long millis) {
        return "Instant_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(new Date(millis)) + ".png";
    }

    private static void toast(Context context, String message) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show();
    }

    /** White download arrow into a tray, drawn so its colour never depends on a system drawable. */
    private static final class SaveIcon extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        SaveIcon() {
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
            float cx = b.exactCenterX();
            float l = b.left + s * 0.14f;
            float r = b.right - s * 0.14f;
            float top = b.top + s * 0.12f;
            float tip = b.bottom - s * 0.36f;
            float tray = b.bottom - s * 0.14f;
            path.reset();
            path.moveTo(cx, top);
            path.lineTo(cx, tip);
            path.moveTo(cx - s * 0.2f, tip - s * 0.2f);
            path.lineTo(cx, tip);
            path.lineTo(cx + s * 0.2f, tip - s * 0.2f);
            path.moveTo(l, tray - s * 0.14f);
            path.lineTo(l, tray);
            path.lineTo(r, tray);
            path.lineTo(r, tray - s * 0.14f);
            canvas.drawPath(path, paint);
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
