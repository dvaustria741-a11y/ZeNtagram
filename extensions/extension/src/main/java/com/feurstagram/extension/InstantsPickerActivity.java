package com.feurstagram.extension;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.io.IOException;
import java.io.InputStream;

/**
 * Translucent relay for {@link InstantsGallery}: opens the system photo picker,
 * decodes the chosen photo and arms it. The photo is then shown over the Instants
 * viewfinder by InstantsGallery. Declared by the Instants gallery patch.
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
                if (result == null) {
                    Toast.makeText(app, "Could not read that photo", Toast.LENGTH_SHORT).show();
                } else {
                    InstantsGallery.setPending(result);
                    Toast.makeText(app, "Photo ready. Drag or pinch it, then tap the shutter to send.",
                            Toast.LENGTH_LONG).show();
                }
                if (!isFinishing()) finish();
            });
        }, "feurstagram-instants-decode").start();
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
