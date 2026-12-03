package com.feurstagram.extension;

/**
 * "Hide Instagram Plus prompts" hook. The patch asks this at the start of the two places a Plus
 * offer is decided or built, and they answer with no offer on a yes.
 */
public final class PlusUpsell {

    private PlusUpsell() {}

    public static boolean isEnabled() {
        try {
            return Config.getBlocked("hide_plus_upsell", false);
        } catch (Throwable t) {
            return false;
        }
    }

    /** True while the setting is on. Anything unexpected lets Instagram's own offer through. */
    public static boolean hide() {
        return isEnabled();
    }
}
