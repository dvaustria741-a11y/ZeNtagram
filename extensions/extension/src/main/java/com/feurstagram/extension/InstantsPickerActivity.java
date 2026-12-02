package com.feurstagram.extension;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.drawable.GradientDrawable;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.io.InputStream;

/**
 * Relay for {@link InstantsGallery}: opens the system photo picker, shows the chosen
 * photo full screen with Cancel and Use, and arms it only when the user taps Use.
 * Declared by the Instants gallery patch.
 */
public final class InstantsPickerActivity extends Activity {

    private static final int REQUEST_PICK = 4711;

    private Bitmap preview;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            finish();
            return;
        }
        try {
            Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
            pick.setType("image/*");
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
        Uri uri = requestCode == REQUEST_PICK && resultCode == RESULT_OK && data != null ? data.getData() : null;
        if (uri == null) {
            finish();
            return;
        }
        final Context app = getApplicationContext();
        final ContentResolver resolver = app.getContentResolver();
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            Bitmap bitmap = null;
            try {
                bitmap = decode(resolver, uri, InstantsGallery.maxSide());
            } catch (Throwable ignored) {
            }
            final Bitmap result = bitmap;
            main.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (result == null) {
                    Toast.makeText(app, "Could not read that photo", Toast.LENGTH_SHORT).show();
                    finish();
                } else {
                    showPreview(result);
                }
            });
        }, "feurstagram-instants-decode").start();
    }

    private void showPreview(Bitmap bitmap) {
        preview = bitmap;
        float density = getResources().getDisplayMetrics().density;
        int pad = Math.round(16 * density);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        ImageView image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setImageBitmap(bitmap);
        root.addView(image, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView hint = new TextView(this);
        hint.setText("Preview. The sent photo is centre-cropped to the camera frame.");
        hint.setTextColor(0xFFCCCCCC);
        hint.setTextSize(13);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(pad, pad * 2, pad, pad);
        root.addView(hint, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(pad, pad, pad, pad * 2);
        bar.addView(actionButton("Cancel", 0xFF262626, Color.WHITE, v -> finish()), actionParams(pad));
        bar.addView(actionButton("Use photo", Color.WHITE, Color.BLACK, v -> accept()), actionParams(0));
        root.addView(bar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        setContentView(root);
    }

    private TextView actionButton(String label, int background, int textColor, View.OnClickListener listener) {
        float density = getResources().getDisplayMetrics().density;
        TextView view = new TextView(this);
        view.setText(label);
        view.setTextColor(textColor);
        view.setTextSize(16);
        view.setGravity(Gravity.CENTER);
        int vertical = Math.round(14 * density);
        view.setPadding(0, vertical, 0, vertical);
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(background);
        shape.setCornerRadius(Math.round(24 * density));
        view.setBackground(shape);
        view.setOnClickListener(listener);
        return view;
    }

    private static LinearLayout.LayoutParams actionParams(int endMargin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        params.setMarginEnd(endMargin);
        return params;
    }

    private void accept() {
        Bitmap bitmap = preview;
        if (bitmap != null) {
            InstantsGallery.setPending(bitmap);
            Toast.makeText(getApplicationContext(), "Photo ready. Tap the shutter to send it.",
                    Toast.LENGTH_LONG).show();
        }
        finish();
    }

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
        Bitmap rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.getWidth(), bitmap.getHeight(), matrix, true);
        if (rotated != bitmap) bitmap.recycle();
        return rotated;
    }
}
