package com.feurstagram.extension;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.graphics.Typeface;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.io.InputStream;

/**
 * Translucent relay for {@link InstantsGallery}: opens the system photo picker,
 * decodes the chosen photo, then shows the "Position & Crop" screen. Tapping Use
 * arms the photo with the current crop rect; Cancel discards it.
 */
public final class InstantsPickerActivity extends Activity {

    private static final int REQUEST_PICK = 4711;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            finish();
            return;
        }
        try {
            Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
            pick.setType("*/*");
            pick.putExtra(Intent.EXTRA_MIME_TYPES, new String[] {"image/*", "video/*"});
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(pick, REQUEST_PICK);
        } catch (Throwable t) {
            Toast.makeText(this, "No photo picker available", Toast.LENGTH_SHORT).show();
            finish();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        Uri uri = requestCode == REQUEST_PICK && resultCode == RESULT_OK && data != null
                ? data.getData() : null;
        if (uri == null) {
            finish();
            return;
        }
        final Context       app      = getApplicationContext();
        final ContentResolver resolver = app.getContentResolver();
        final Handler       main     = new Handler(Looper.getMainLooper());
        String type = null;
        try {
            type = resolver.getType(uri);
        } catch (Throwable ignored) {
        }
        if (InstantsVideo.isVideoMime(type)) {
            final boolean mute = InstantsVideo.muteEnabled();
            Toast.makeText(app, "Preparing the video…", Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                java.io.File file = null;
                String failure = null;
                try {
                    file = InstantsVideo.prepare(app, uri, mute);
                    if (file == null) failure = "That video has no readable video track";
                } catch (Throwable t) {
                    failure = "Could not read that video: " + t.getClass().getSimpleName();
                }
                final java.io.File result = file;
                final String message = failure;
                main.post(() -> {
                    if (result != null) {
                        InstantsVideo.arm(result);
                        boolean audio = InstantsVideo.hasAudioTrack(result);
                        Toast.makeText(app, (audio ? "Video ready, with sound." : "Video ready, but it has no audio track.")
                                + " Hold the shutter to send it.", Toast.LENGTH_LONG).show();
                    } else {
                        Toast.makeText(app, message, Toast.LENGTH_LONG).show();
                    }
                    if (!isFinishing()) finish();
                });
            }, "feurstagram-instants-video").start();
            return;
        }
        new Thread(() -> {
            Bitmap bitmap = null;
            try {
                bitmap = decode(resolver, uri, InstantsGallery.maxSide());
            } catch (Throwable ignored) {
            }
            final Bitmap result = bitmap;
            main.post(() -> {
                if (result == null) {
                    Toast.makeText(app, "Could not read that photo", Toast.LENGTH_SHORT).show();
                    if (!isFinishing()) finish();
                } else {
                    showCropScreen(result);
                }
            });
        }, "feurstagram-instants-decode").start();
    }

    // ── Crop screen ──────────────────────────────────────────────────────────

    private void showCropScreen(Bitmap bitmap) {
        getWindow().setBackgroundDrawableResource(android.R.color.black);

        float density   = getResources().getDisplayMetrics().density;
        int   topInset  = topInset();
        int   titleBarH = topInset + Math.round(56 * density);
        int   bottomBarH = Math.round(72 * density);

        // ── Title bar ────────────────────────────────────────────────────────
        FrameLayout titleBar = new FrameLayout(this);
        titleBar.setBackgroundColor(0xFF000000);

        TextView title = new TextView(this);
        title.setText("Position & Crop");
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
        title.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        title.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams titleLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        titleBar.addView(title, titleLp);

        // ── Crop view ────────────────────────────────────────────────────────
        float[] lastCrop = new float[] {0f, 0f, 1f, 1f};
        InstantsCropScreen cropScreen = new InstantsCropScreen(this, bitmap,
                (l, t, r, b) -> { lastCrop[0] = l; lastCrop[1] = t; lastCrop[2] = r; lastCrop[3] = b; });

        // ── Bottom bar ───────────────────────────────────────────────────────
        FrameLayout bottomBar = new FrameLayout(this);
        bottomBar.setBackgroundColor(0xFF000000);

        int btnPadH = Math.round(32 * density);
        int btnPadV = Math.round(16 * density);

        TextView cancelBtn = new TextView(this);
        cancelBtn.setText("Cancel");
        cancelBtn.setTextColor(0xFFFFFFFF);
        cancelBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        cancelBtn.setPadding(btnPadH, btnPadV, btnPadH, btnPadV);
        cancelBtn.setOnClickListener(v -> finish());

        TextView useBtn = new TextView(this);
        useBtn.setText("Use");
        useBtn.setTextColor(0xFFFFFFFF);
        useBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        useBtn.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        useBtn.setPadding(btnPadH, btnPadV, btnPadH, btnPadV);
        useBtn.setOnClickListener(v -> {
            InstantsGallery.setPendingWithCrop(bitmap,
                    lastCrop[0], lastCrop[1], lastCrop[2], lastCrop[3]);
            if (!isFinishing()) finish();
        });

        bottomBar.addView(cancelBtn, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.START | Gravity.CENTER_VERTICAL));
        bottomBar.addView(useBtn, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.END | Gravity.CENTER_VERTICAL));

        // ── Root ─────────────────────────────────────────────────────────────
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF000000);
        root.addView(titleBar,   new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, titleBarH));
        root.addView(cropScreen, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(bottomBar,  new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, bottomBarH));

        setContentView(root);
    }

    private int topInset() {
        View decorView = getWindow().getDecorView();
        WindowInsets insets = decorView.getRootWindowInsets();
        if (insets != null) return insets.getSystemWindowInsetTop();
        return Math.round(24 * getResources().getDisplayMetrics().density);
    }

    // ── Decode ───────────────────────────────────────────────────────────────

    private static Bitmap decode(ContentResolver resolver, Uri uri, int maxSide) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) return null;
            BitmapFactory.decodeStream(in, null, bounds);
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = InstantsGallery.sampleSize(bounds.outWidth, bounds.outHeight, maxSide);
        Bitmap bitmap;
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) return null;
            bitmap = BitmapFactory.decodeStream(in, null, options);
        }
        if (bitmap == null) return null;

        int orientation = ExifInterface.ORIENTATION_NORMAL;
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in != null) {
                orientation = new ExifInterface(in).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            }
        } catch (Throwable ignored) {
        }
        int degrees = InstantsGallery.exifRotation(orientation);
        if (degrees == 0) return bitmap;
        Matrix matrix = new Matrix();
        matrix.postRotate(degrees);
        Bitmap rotated = Bitmap.createBitmap(bitmap, 0, 0,
                bitmap.getWidth(), bitmap.getHeight(), matrix, true);
        if (rotated != bitmap) bitmap.recycle();
        return rotated;
    }
}
