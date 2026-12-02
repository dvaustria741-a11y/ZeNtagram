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
 * <p>The card's position is measured from screenshots and recordings of the viewer (see {@code CARDS}),
 * not calibrated on other phones. The match thresholds are guesses until they have been tried on
 * real instants.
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

    // Where the viewer's front card sits: {left, top, width} as fractions of the screen, then
    // height as a multiple of width. Two layouts are tried and the better score counts, because
    // two measurements disagree: a 1080x2400 screenshot (front card 971 px wide at 55, 410, nearly
    // square) and an earlier 720x1280 screen recording (525 px wide at 100, 165, taller). Both are
    // about 3 px accurate where measured and not calibrated elsewhere.
    private static final float[][] CARDS = {
            {55f / 1080f, 410f / 2400f, 971f / 1080f, 965f / 971f},
            {100f / 720f, 165f / 1280f, 525f / 720f, 570f / 525f},
    };
    /** Share of the card, per side, that is compared (the middle). */
    private static final float INNER = 0.6f;
    private static final int SIDE = 16;
    private static final int CANDIDATE_TARGET_PX = 240;

    // Uncalibrated acceptance: the best score must be at least this, and ahead of the next one.
    static final double MIN_SCORE = 0.6;
    static final double MIN_LEAD = 0.08;
    /** Scores closer than this to the best are taken to be the same picture. */
    static final double DUPLICATE_EPS = 0.01;

    private InstantsMatcher() {}

    /** Candidates by descending correlation with what is on {@code screen}. Off the main thread. */
    static List<Scored> rank(Bitmap screen, List<InstantsMedia.Item> items) {
        List<Scored> scored = new ArrayList<>();
        float[][] targets = new float[CARDS.length][];
        for (int c = 0; c < CARDS.length; c++) {
            targets[c] = signature(screen, cardRegion(screen.getWidth(), screen.getHeight(), CARDS[c]));
        }
        for (InstantsMedia.Item item : items) {
            double score = -1;
            try {
                float[][] candidate = candidateSignatures(item);
                for (int c = 0; c < CARDS.length; c++) {
                    score = Math.max(score, correlation(targets[c], candidate[c]));
                }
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
        double best = ranked.get(0).score;
        for (int i = 1; i < ranked.size(); i++) {
            double other = ranked.get(i).score;
            // The same picture can be kept twice (network copy and cache copy): not a rival.
            if (best - other >= DUPLICATE_EPS) return best - other >= MIN_LEAD;
        }
        return true;
    }

    private static float[][] candidateSignatures(InstantsMedia.Item item) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(item.file.getPath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw new IllegalStateException("unreadable");
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = InstantsSaver.sampleSize(bounds.outWidth, bounds.outHeight, CANDIDATE_TARGET_PX);
        Bitmap bitmap = BitmapFactory.decodeFile(item.file.getPath(), options);
        if (bitmap == null) throw new IllegalStateException("unreadable");
        try {
            float[][] signatures = new float[CARDS.length][];
            for (int c = 0; c < CARDS.length; c++) {
                signatures[c] = signature(bitmap, imageRegion(bitmap.getWidth(), bitmap.getHeight(), CARDS[c]));
            }
            return signatures;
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
    static int[] cardRegion(int screenW, int screenH, float[] card) {
        float w = screenW * card[2];
        float h = w * card[3];
        return inner(screenW * card[0], screenH * card[1], w, h, screenW, screenH);
    }

    /** The compared middle of a picture shown centre-cropped to the card's shape: {x, y, w, h}. */
    static int[] imageRegion(int imageW, int imageH, float[] card) {
        float aspect = 1f / card[3];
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
