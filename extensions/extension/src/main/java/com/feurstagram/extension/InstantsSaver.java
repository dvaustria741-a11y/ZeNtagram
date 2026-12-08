package com.feurstagram.extension;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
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
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Save button for other people's instants.
 *
 * <p>It is shown while an Instants screen is on top of the camera screen without the camera
 * being in use, which is how {@link InstantsGallery} tells the viewer apart (see there). One tap
 * copies the window with {@link PixelCopy} (the button hidden for the copy), finds which of the
 * last full-size pictures Instagram loaded ({@link InstantsMedia}) or has on disk
 * ({@link InstantsCache}) is the one on screen ({@link InstantsMatcher}) and writes that original
 * file to Pictures/Feurstagram. Only when no picture is clearly the one on screen does it show
 * the candidates, best guess first, to pick from. With no candidate at all it saves the screen
 * copy itself. A protected window may copy as black:
 * turn on "Allow screenshots everywhere" in Settings → Privacy and restart.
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
        view.setOnClickListener(v -> onTap(activity, v));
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

    /** One tap: find the instant on screen among the kept and cached pictures and save it; ask only if unsure. */
    private static void onTap(Activity activity, View trigger) {
        Context app = activity.getApplicationContext();
        toast(app, "Finding the original…");
        copyScreen(activity, trigger, bitmap -> {
            if (bitmap == null) return;
            new Thread(() -> {
                List<InstantsMedia.Item> candidates = new ArrayList<>(InstantsMedia.recent());
                candidates.addAll(InstantsCache.scan(app));
                List<InstantsMedia.VideoSource> videos = InstantsMedia.recentVideos();
                if (candidates.isEmpty() && !videos.isEmpty()) {
                    bitmap.recycle();
                    saveVideo(app, videos);
                    return;
                }
                if (candidates.isEmpty()) {
                    MAIN.post(() -> {
                        toast(app, "No original found, saving a screen copy");
                        writeScreen(app, bitmap);
                    });
                    return;
                }
                List<InstantsMatcher.Scored> ranked = InstantsMatcher.rank(bitmap, candidates);
                bitmap.recycle();
                // A video asked for after the best matching picture was kept is the one on screen,
                // the picture then being its still frame or a neighbour.
                boolean videoIsNewer = !videos.isEmpty() && (ranked.isEmpty()
                        || videos.get(0).notedAt > ranked.get(0).item.capturedAt);
                if (videoIsNewer) {
                    saveVideo(app, videos);
                    return;
                }
                MAIN.post(() -> {
                    if (InstantsMatcher.isConfident(ranked)) {
                        saveOriginal(app, ranked.get(0).item);
                    } else {
                        List<InstantsMedia.Item> ordered = new ArrayList<>();
                        for (InstantsMatcher.Scored scored : ranked) {
                            if (ordered.size() >= 12) break;
                            ordered.add(scored.item);
                        }
                        showChooser(activity, trigger, ordered);
                    }
                });
            }, "feurstagram-instant-match").start();
        });
    }

    private static void showChooser(Activity activity, View trigger, List<InstantsMedia.Item> items) {
        float density = activity.getResources().getDisplayMetrics().density;
        int width = Math.round(110 * density);
        int height = Math.round(150 * density);
        int gap = Math.round(6 * density);

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(gap, gap, gap, gap);
        HorizontalScrollView scroll = new HorizontalScrollView(activity);
        scroll.addView(row);

        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle("Not sure which one. Pick the instant")
                .setView(scroll)
                .setNeutralButton("Screen capture", (d, which) -> copyScreen(activity, trigger, bitmap -> {
                    if (bitmap != null) writeScreen(activity.getApplicationContext(), bitmap);
                }))
                .setNegativeButton("Cancel", null)
                .create();

        ImageView[] cells = new ImageView[items.size()];
        for (int i = 0; i < items.size(); i++) {
            InstantsMedia.Item item = items.get(i);
            ImageView cell = new ImageView(activity);
            cell.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            cell.setBackgroundColor(0x33888888);
            cell.setOnClickListener(v -> {
                dialog.dismiss();
                saveOriginal(activity.getApplicationContext(), item);
            });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(width, height);
            params.setMargins(gap, 0, gap, 0);
            row.addView(cell, params);
            cells[i] = cell;
        }
        dialog.show();

        new Thread(() -> {
            for (int i = 0; i < items.size(); i++) {
                Bitmap thumbnail = decodeThumbnail(items.get(i), Math.round(160 * density));
                ImageView cell = cells[i];
                if (thumbnail != null) MAIN.post(() -> cell.setImageBitmap(thumbnail));
            }
        }, "feurstagram-instant-thumbs").start();
    }

    private static Bitmap decodeThumbnail(InstantsMedia.Item item, int target) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(item.file.getPath(), bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, target);
            return BitmapFactory.decodeFile(item.file.getPath(), options);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Downloads the newest noted video address that really is a video and saves it to Movies/Feurstagram. */
    private static void saveVideo(Context context, List<InstantsMedia.VideoSource> sources) {
        if (Build.VERSION.SDK_INT < 29) {
            MAIN.post(() -> toast(context, "Saving instants needs Android 10 or newer"));
            return;
        }
        MAIN.post(() -> toast(context, "Saving the video…"));
        String failure = "no video address was noted";
        File downloaded = null;
        for (int i = 0; i < Math.min(sources.size(), 4) && downloaded == null; i++) {
            try {
                downloaded = download(context, sources.get(i).url);
            } catch (IOException e) {
                failure = e.getMessage();
            }
        }
        if (downloaded == null) {
            String reason = failure;
            MAIN.post(() -> toast(context, "Could not download the video: " + reason));
            return;
        }
        boolean saved = false;
        try {
            ContentResolver resolver = context.getContentResolver();
            ContentValues values = new ContentValues();
            values.put(MediaStore.Video.Media.DISPLAY_NAME, fileName(System.currentTimeMillis(), "mp4"));
            values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
            values.put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/" + FOLDER);
            values.put(MediaStore.Video.Media.IS_PENDING, 1);
            Uri uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
            if (uri != null) {
                try (InputStream in = new FileInputStream(downloaded);
                     OutputStream out = resolver.openOutputStream(uri)) {
                    if (out != null) {
                        byte[] buffer = new byte[64 * 1024];
                        int n;
                        while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                        saved = true;
                    }
                }
                if (saved) {
                    values.clear();
                    values.put(MediaStore.Video.Media.IS_PENDING, 0);
                    resolver.update(uri, values, null, null);
                } else {
                    resolver.delete(uri, null, null);
                }
            }
        } catch (Throwable ignored) {
            saved = false;
        } finally {
            downloaded.delete();
        }
        boolean ok = saved;
        MAIN.post(() -> toast(context, ok ? "Saved video to Movies/" + FOLDER : "Could not save the video"));
    }

    private static final long MAX_VIDEO_BYTES = 300L * 1024 * 1024;

    /** Fetches {@code address} completely into the cache and checks that it holds a video track. */
    private static File download(Context context, String address) throws IOException {
        File directory = new File(context.getCacheDir(), InstantsMedia.DIRECTORY);
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("no cache folder");
        File file = new File(directory, "video-" + System.currentTimeMillis() + ".mp4");
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        try {
            connection.setConnectTimeout(15_000);
            connection.setReadTimeout(30_000);
            int code = connection.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code);
            long total = 0;
            try (InputStream in = connection.getInputStream(); OutputStream out = new FileOutputStream(file)) {
                byte[] buffer = new byte[64 * 1024];
                int n;
                while ((n = in.read(buffer)) > 0) {
                    total += n;
                    if (total > MAX_VIDEO_BYTES) throw new IOException("file too large");
                    out.write(buffer, 0, n);
                }
            }
            if (total == 0 || !InstantsVideo.hasVideoTrack(file)) throw new IOException("not a playable video");
            return file;
        } catch (IOException e) {
            file.delete();
            throw e;
        } finally {
            connection.disconnect();
        }
    }

    private static void saveOriginal(Context context, InstantsMedia.Item item) {
        if (Build.VERSION.SDK_INT < 29) {
            toast(context, "Saving instants needs Android 10 or newer");
            return;
        }
        new Thread(() -> {
            boolean saved = false;
            try {
                ContentResolver resolver = context.getContentResolver();
                ContentValues values = new ContentValues();
                values.put(MediaStore.Images.Media.DISPLAY_NAME, fileName(System.currentTimeMillis(), item.extension));
                values.put(MediaStore.Images.Media.MIME_TYPE, item.mime());
                values.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/" + FOLDER);
                values.put(MediaStore.Images.Media.IS_PENDING, 1);
                Uri uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                if (uri != null) {
                    try (InputStream in = new FileInputStream(item.file);
                         OutputStream out = resolver.openOutputStream(uri)) {
                        if (out != null) {
                            byte[] buffer = new byte[16 * 1024];
                            int n;
                            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                            saved = true;
                        }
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
            MAIN.post(() -> toast(context, ok ? "Saved original to Pictures/" + FOLDER : "Could not save the instant"));
        }, "feurstagram-instant-save-original").start();
    }

    private interface ScreenListener {
        /** The copied window, or null when the copy failed (the user was told). */
        void onScreen(Bitmap bitmap);
    }

    private static void copyScreen(Activity activity, View trigger, ScreenListener listener) {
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
                    busy = false;
                    if (result == PixelCopy.SUCCESS) {
                        listener.onScreen(bitmap);
                    } else {
                        toast(activity, "Could not copy the screen (error " + result + ")");
                        listener.onScreen(null);
                    }
                }, MAIN);
            } catch (Throwable t) {
                trigger.setVisibility(View.VISIBLE);
                busy = false;
                toast(activity, "Could not copy the screen");
                listener.onScreen(null);
            }
        }, HIDE_DELAY_MS);
    }

    private static void writeScreen(Context context, Bitmap bitmap) {
        new Thread(() -> {
            boolean saved = false;
            try {
                ContentResolver resolver = context.getContentResolver();
                ContentValues values = new ContentValues();
                values.put(MediaStore.Images.Media.DISPLAY_NAME, fileName(System.currentTimeMillis(), "png"));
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
                bitmap.recycle();
                toast(context, ok ? "Saved to Pictures/" + FOLDER : "Could not save the instant");
            });
        }, "feurstagram-instant-save").start();
    }

    /** File name for a picture saved at {@code millis}. Pure. */
    static String fileName(long millis, String extension) {
        return "Instant_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(new Date(millis)) + "." + extension;
    }

    /** Power-of-two decode factor that keeps both sides at or above {@code target}. Pure. */
    static int sampleSize(int width, int height, int target) {
        int sample = 1;
        while (width / (sample * 2) >= target && height / (sample * 2) >= target) sample *= 2;
        return sample;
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
