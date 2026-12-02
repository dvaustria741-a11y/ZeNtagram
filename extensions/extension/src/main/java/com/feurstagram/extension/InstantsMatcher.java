package com.feurstagram.extension;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Works out which of the kept original pictures ({@link InstantsMedia}) is the instant on
 * screen, by comparing a coarse brightness grid of the screen's viewer card with the same grid
 * of every candidate. Correlation is used rather than a difference, so the card's dimming and
 * contrast do not matter, and only the middle of the card is compared, so its tilt, rounded
 * corners and any overlaid text matter little.
 *
 * <p>The card's position is measured from a 720x1280 screen recording of the viewer, as
 * fractions of the screen: about 3 px accurate there, not calibrated on other phones. The match
 * thresholds are guesses until they have been tried on real instants.
 */
final class InstantsMatcher {

    /** A candidate with its correlation to the screen, 1 being identical and about 0 unrelated. */
    static final class Scored {
        final InstantsMedia.Item item;
        final double score;

        Scored(InstantsMedia.Item item, double score) {
            this.item = item;
            this.score = score;
        }
    }

    // Viewer card, measured from the recording: left 100 px, top 165 px, 525 px wide, 570 px tall.
    private static final float CARD_LEFT = 100f / 720f;
    private static final float CARD_TOP = 165f / 1280f;
    private static final float CARD_WIDTH = 525f / 720f;
    private static final float CARD_ASPECT = 570f / 525f;
    /** Share of the card, per side, that is compared (the middle). */
    private static final float INNER = 0.6f;
    private static final int SIDE = 16;
    private static final int CANDIDATE_TARGET_PX = 240;

    // Uncalibrated acceptance: the best score must be at least this, and ahead of the next one.
    static final double MIN_SCORE = 0.6;
    static final double MIN_LEAD = 0.08;

    private InstantsMatcher() {}

    /** Candidates by descending correlation with what is on {@code screen}. Off the main thread. */
    static List<Scored> rank(Bitmap screen, List<InstantsMedia.Item> items) {
        List<Scored> scored = new ArrayList<>();
        float[] target = signature(screen, cardRegion(screen.getWidth(), screen.getHeight()));
        for (InstantsMedia.Item item : items) {
            double score = -1;
            try {
                score = correlation(target, candidateSignature(item));
            } catch (Throwable ignored) {
                // unreadable picture: keep it last
            }
            scored.add(new Scored(item, score));
        }
        Collections.sort(scored, (a, b) -> Double.compare(b.score, a.score));
        return scored;
    }

    /** Whether the top candidate is clearly the one on screen. */
    static boolean isConfident(List<Scored> ranked) {
        if (ranked.isEmpty() || ranked.get(0).score < MIN_SCORE) return false;
        return ranked.size() == 1 || ranked.get(0).score - ranked.get(1).score >= MIN_LEAD;
    }

    private static float[] candidateSignature(InstantsMedia.Item item) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(item.file.getPath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw new IllegalStateException("unreadable");
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = InstantsSaver.sampleSize(bounds.outWidth, bounds.outHeight, CANDIDATE_TARGET_PX);
        Bitmap bitmap = BitmapFactory.decodeFile(item.file.getPath(), options);
        if (bitmap == null) throw new IllegalStateException("unreadable");
        try {
            return signature(bitmap, imageRegion(bitmap.getWidth(), bitmap.getHeight()));
        } finally {
            bitmap.recycle();
        }
    }

    private static float[] signature(Bitmap bitmap, int[] region) {
        int[] pixels = new int[region[2] * region[3]];
        bitmap.getPixels(pixels, 0, region[2], region[0], region[1], region[2], region[3]);
        return luminanceGrid(pixels, region[2], region[3], SIDE);
    }

    // -------------------------------------------------------------------------
    // Pure helpers
    // -------------------------------------------------------------------------

    /** The compared middle of the viewer card on a screen of the given size: {x, y, w, h}. */
    static int[] cardRegion(int screenW, int screenH) {
        float w = screenW * CARD_WIDTH;
        float h = w * CARD_ASPECT;
        return inner(screenW * CARD_LEFT, screenH * CARD_TOP, w, h, screenW, screenH);
    }

    /** The compared middle of a picture shown centre-cropped to the card's shape: {x, y, w, h}. */
    static int[] imageRegion(int imageW, int imageH) {
        float aspect = 1f / CARD_ASPECT;
        float w = imageW;
        float h = w / aspect;
        if (h > imageH) {
            h = imageH;
            w = h * aspect;
        }
        return inner((imageW - w) / 2f, (imageH - h) / 2f, w, h, imageW, imageH);
    }

    private static int[] inner(float x, float y, float w, float h, int limitW, int limitH) {
        float margin = (1f - INNER) / 2f;
        int left = clamp(Math.round(x + w * margin), 0, limitW - 1);
        int top = clamp(Math.round(y + h * margin), 0, limitH - 1);
        int width = clamp(Math.round(w * INNER), 1, limitW - left);
        int height = clamp(Math.round(h * INNER), 1, limitH - top);
        return new int[] {left, top, width, height};
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    /** Average brightness of each cell of a {@code side} by {@code side} grid over ARGB pixels. */
    static float[] luminanceGrid(int[] pixels, int width, int height, int side) {
        float[] sum = new float[side * side];
        int[] count = new int[side * side];
        for (int y = 0; y < height; y++) {
            int cellY = Math.min(side - 1, y * side / height);
            for (int x = 0; x < width; x++) {
                int p = pixels[y * width + x];
                float luma = 0.299f * ((p >> 16) & 0xFF) + 0.587f * ((p >> 8) & 0xFF) + 0.114f * (p & 0xFF);
                int cell = cellY * side + Math.min(side - 1, x * side / width);
                sum[cell] += luma;
                count[cell]++;
            }
        }
        for (int i = 0; i < sum.length; i++) sum[i] = count[i] == 0 ? 0f : sum[i] / count[i];
        return sum;
    }

    /** Pearson correlation of two equally long grids; 0 when either is flat. */
    static double correlation(float[] a, float[] b) {
        double meanA = 0, meanB = 0;
        for (int i = 0; i < a.length; i++) {
            meanA += a[i];
            meanB += b[i];
        }
        meanA /= a.length;
        meanB /= b.length;
        double cross = 0, varA = 0, varB = 0;
        for (int i = 0; i < a.length; i++) {
            double da = a[i] - meanA, db = b[i] - meanB;
            cross += da * db;
            varA += da * da;
            varB += db * db;
        }
        if (varA <= 1e-9 || varB <= 1e-9) return 0;
        return cross / Math.sqrt(varA * varB);
    }
}
