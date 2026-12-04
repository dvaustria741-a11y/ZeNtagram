package com.feurstagram.extension;

import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;

import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * "Thicker story progress bar". The story viewer draws its segmented bar in a view of its own,
 * {@code reel_viewer_progress_bar}, a few pixels tall and centred in its own height. Stretching
 * that view vertically about its middle draws every segment thicker and leaves the header's name,
 * time and buttons where they were.
 *
 * <p>Idea and view name from HushGram's Thicker story progress bar
 * (https://github.com/SysAdminDoc/HushGram, GPL-3.0). Here the stretch is fixed at twice, with no
 * choice of three times, and it is not confirmed on a device. Nothing of Instagram's code
 * changes: a layout listener looks for the bar by name and sets its vertical scale before the
 * frame is drawn. Turning the setting off puts the scale Instagram had given each bar back.
 */
final class StoryBar {

    private static final String BAR = "reel_viewer_progress_bar";
    private static final float SCALE = 2f;
    /** The most views looked at in one search, so a strange tree cannot make a long one. */
    private static final int MAX_VIEWS = 6000;

    /** Each bar stretched, with the vertical scale Instagram had given it. */
    private static final Map<View, Float> STRETCHED = new WeakHashMap<>();
    private static final Map<View, Boolean> WATCHED = new WeakHashMap<>();
    private static boolean installed;
    private static int barId = -1; // -1 not looked up yet, 0 not found

    private StoryBar() {}

    static boolean isEnabled() {
        try {
            return Config.getBlocked("thick_story_bar", false);
        } catch (Throwable t) {
            return false;
        }
    }

    /** Start watching every window; idempotent. */
    static synchronized void install() {
        if (installed) return;
        installed = true;
        Windows.add(StoryBar::watch);
    }

    private static void watch(View root) {
        if (root == null) return;
        synchronized (WATCHED) {
            if (WATCHED.put(root, Boolean.TRUE) != null) return;
        }
        ViewTreeObserver observer = root.getViewTreeObserver();
        if (observer == null || !observer.isAlive()) return;
        // Layout comes before the draw of the same frame, so the first frame already shows it.
        observer.addOnGlobalLayoutListener(() -> sweep(root));
    }

    private static void sweep(View root) {
        try {
            if (!isEnabled()) {
                putBack();
                return;
            }
            if (barId == -1) barId = Hiders.resolveId(root.getContext(), BAR);
            if (barId == 0) return;
            // One lookup first: most windows have no story bar and cost nothing more.
            if (root.findViewById(barId) == null) return;
            walk(root, barId, new int[] {MAX_VIEWS});
        } catch (Throwable ignored) {
            // the bar stays as Instagram drew it
        }
    }

    private static void walk(View view, int id, int[] budget) {
        if (budget[0]-- <= 0) return;
        if (view.getId() == id) {
            stretch(view);
            return;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) walk(group.getChildAt(i), id, budget);
        }
    }

    private static void stretch(View bar) {
        Float original = STRETCHED.get(bar);
        if (original == null) {
            original = bar.getScaleY();
            STRETCHED.put(bar, original);
        }
        float wanted = original * SCALE;
        if (bar.getScaleY() != wanted) bar.setScaleY(wanted);
    }

    private static void putBack() {
        if (STRETCHED.isEmpty()) return;
        for (Map.Entry<View, Float> entry : new ArrayList<>(STRETCHED.entrySet())) {
            View bar = entry.getKey();
            if (bar != null) bar.setScaleY(entry.getValue());
        }
        STRETCHED.clear();
    }
}
