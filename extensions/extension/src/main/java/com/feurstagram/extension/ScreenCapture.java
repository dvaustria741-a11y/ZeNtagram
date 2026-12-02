package com.feurstagram.extension;

import android.view.SurfaceView;
import android.view.Window;
import android.view.WindowManager;

/**
 * Screenshot block remover.
 *
 * <p>Android refuses screenshots and screen recording of a window that carries
 * {@link WindowManager.LayoutParams#FLAG_SECURE}, and of a {@link SurfaceView} marked
 * secure. {@code ScreenshotBypassPatch} reroutes every {@code Window.setFlags(int, int)},
 * {@code Window.addFlags(int)} and {@code SurfaceView.setSecure(boolean)} call in
 * Instagram to the methods below. While "Allow screenshots everywhere" is on, the secure
 * bit is dropped before the call reaches the framework; while it is off, Instagram's
 * original arguments pass through untouched.
 *
 * <p>This only removes the local block. It does not touch any server-side signal
 * Instagram may send when it detects a capture by other means.
 */
public final class ScreenCapture {

    private static final int FLAG_SECURE = WindowManager.LayoutParams.FLAG_SECURE;

    private ScreenCapture() {}

    static boolean isEnabled() {
        try {
            return Config.getBlocked("allow_screenshots", false);
        } catch (Throwable t) {
            return false;
        }
    }

    /** The flags without the secure bit. Pure. */
    static int strip(int flags) {
        return flags & ~FLAG_SECURE;
    }

    public static void setFlags(Window window, int flags, int mask) {
        if (window == null) return;
        // Dropping the bit from the value while keeping it in the mask turns a "set"
        // into a "clear", so an already-secure window is cleared as well.
        window.setFlags(isEnabled() ? strip(flags) : flags, mask);
    }

    public static void addFlags(Window window, int flags) {
        if (window == null) return;
        if (!isEnabled()) {
            window.addFlags(flags);
            return;
        }
        int rest = strip(flags);
        if (rest != 0) window.addFlags(rest);
        if (rest != flags) window.clearFlags(FLAG_SECURE);
    }

    public static void setSecure(SurfaceView view, boolean secure) {
        if (view == null) return;
        view.setSecure(secure && !isEnabled());
    }
}
