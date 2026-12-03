package com.feurstagram.extension;

/**
 * "Remove build expired popup" hook. Asked at the start of the method that shows the
 * screen saying this version of Instagram is too old. True makes that method return
 * before it shows anything. A patched build cannot update itself, so without this it
 * locks up a few weeks after the patch.
 */
public final class BuildExpiry {

    private BuildExpiry() {}

    /** True drops the lockout. Anything unexpected lets Instagram's own screen show. */
    public static boolean suppress() {
        try {
            return Config.getBlocked("remove_build_expired", true);
        } catch (Throwable t) {
            return false;
        }
    }
}
