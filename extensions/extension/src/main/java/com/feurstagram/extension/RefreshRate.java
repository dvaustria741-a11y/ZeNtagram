package com.feurstagram.extension;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Bundle;
import android.view.Display;
import android.view.Window;
import android.view.WindowManager;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * "Use the highest refresh rate". Asks Android to run each Instagram window at the display's
 * fastest mode at the resolution it is on now (preferredDisplayModeId, API 23). It is a request,
 * not an order: a phone's own rules can still hold the app lower.
 *
 * <p>Ported from HushGram's RefreshRate (https://github.com/SysAdminDoc/HushGram, GPL-3.0),
 * without its video frame-rate matching. The request is made as each activity resumes. Turning
 * the switch off puts back no preference, but only on windows this class asked for.
 */
public final class RefreshRate {

    /** One display mode: id, pixel size and rate. */
    static final class Mode {
        final int id;
        final int width;
        final int height;
        final float hertz;

        Mode(int id, int width, int height, float hertz) {
            this.id = id;
            this.width = width;
            this.height = height;
            this.hertz = hertz;
        }
    }

    /** Windows this class set a mode on, so turning it off only undoes its own request. */
    private static final Map<Activity, Integer> ASKED = Collections.synchronizedMap(new WeakHashMap<>());
    private static boolean registered;

    private RefreshRate() {}

    public static boolean isEnabled() {
        try {
            return Config.getBlocked("highest_refresh_rate", false);
        } catch (Throwable t) {
            return false;
        }
    }

    /** Start following activities; idempotent, a no-op while off. */
    static void install(Context context) {
        try {
            if (registered || !isEnabled()) return;
            Activity activity = Activities.unwrap(context);
            if (activity == null) return;
            Application app = activity.getApplication();
            if (app == null) return;
            registered = true;
            app.registerActivityLifecycleCallbacks(new Watcher());
            apply(activity);
        } catch (Throwable ignored) {
            // the rate stays where Android put it
        }
    }

    /**
     * The id of the fastest mode among those with the current mode's pixel size, the current id
     * when nothing runs faster, or 0 (no preference) when the current id is not in modes. The
     * first of equal rates wins, so the answer does not move between calls. Pure.
     */
    static int fastestId(int current, Mode[] modes) {
        if (modes == null) return 0;
        Mode now = null;
        for (Mode mode : modes) if (mode != null && mode.id == current) now = mode;
        if (now == null) return 0;
        Mode best = now;
        for (Mode mode : modes) {
            if (mode == null || mode.width != now.width || mode.height != now.height) continue;
            if (mode.hertz > best.hertz + 0.5f) best = mode;
        }
        return best.id;
    }

    private static Mode[] modesOf(Activity activity, int[] currentId) {
        Display display = activity.getWindowManager().getDefaultDisplay();
        if (display == null) return null;
        Display.Mode[] supported = display.getSupportedModes();
        Display.Mode now = display.getMode();
        if (supported == null || now == null) return null;
        currentId[0] = now.getModeId();
        Mode[] out = new Mode[supported.length];
        for (int i = 0; i < supported.length; i++) {
            out[i] = new Mode(supported[i].getModeId(), supported[i].getPhysicalWidth(),
                    supported[i].getPhysicalHeight(), supported[i].getRefreshRate());
        }
        return out;
    }

    /** Sets or puts back the mode for one activity's window. Never throws. */
    static void apply(Activity activity) {
        try {
            Window window = activity.getWindow();
            if (window == null) return;
            WindowManager.LayoutParams params = window.getAttributes();
            if (!isEnabled()) {
                Integer ours = ASKED.remove(activity);
                // Only a window this class set, and only while it still holds this request.
                if (ours != null && params.preferredDisplayModeId == ours) {
                    params.preferredDisplayModeId = 0;
                    window.setAttributes(params);
                }
                return;
            }
            int[] current = new int[1];
            int id = fastestId(current[0], modesOf(activity, current));
            if (id == 0 || params.preferredDisplayModeId == id) return;
            params.preferredDisplayModeId = id;
            window.setAttributes(params);
            ASKED.put(activity, id);
        } catch (Throwable ignored) {
            // the window keeps its own rate
        }
    }

    private static final class Watcher implements Application.ActivityLifecycleCallbacks {
        @Override public void onActivityResumed(Activity activity) { apply(activity); }
        @Override public void onActivityCreated(Activity activity, Bundle state) {}
        @Override public void onActivityStarted(Activity activity) {}
        @Override public void onActivityPaused(Activity activity) {}
        @Override public void onActivityStopped(Activity activity) {}
        @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
        @Override public void onActivityDestroyed(Activity activity) { ASKED.remove(activity); }
    }
}
