package com.feurstagram.extension;

/**
 * Boost-eligible unlock.
 *
 * <p>Flips the UI gate that hides the Boost button on posts and Reels that
 * Instagram's server deems ineligible. The gate is client-side only — the
 * eligibility flag arrives in the feed/media JSON response and is stored on
 * the media model. This class reads a single toggle and lets the two patch
 * sites (Reels getter, feed JSON deserializer) return {@code true} instead of
 * the server's value.
 *
 * <p><b>EXPERIMENT:</b> whether the server accepts a boost-creation request
 * for a previously ineligible post is unverified. If the boost flow opens but
 * errors out at submission, the toggle still worked for the UI part.
 */
public final class BoostEligible {

    private BoostEligible() {}

    /** {@code true} when the user has enabled "Boost button unlock". */
    public static boolean isUnlocked() {
        try {
            return Config.getBlocked("boost_eligible_unlock", false);
        } catch (Throwable t) {
            return false;
        }
    }
}
