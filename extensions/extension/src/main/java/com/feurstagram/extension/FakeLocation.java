package com.feurstagram.extension;

import android.location.Location;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;

import java.lang.reflect.Method;

/**
 * Fake location spoofing for Instagram's map features (story location tag,
 * Maps sharing, the "Add location" tagger).
 *
 * <p>When enabled, every {@code getLastKnownLocation} and every
 * {@code LocationListener.onLocationChanged} call that the patch layer hooks
 * returns a synthetic {@link Location} built from the coordinates stored in
 * {@link Config}. No real GPS reading ever reaches Instagram's code.
 *
 * <p>The spoofed provider is {@code "gps"} so Instagram treats it as
 * high-accuracy. The fix accuracy is set to 3 m (a believable GPS figure)
 * and the timestamp is "now" so staleness checks pass.
 */
public final class FakeLocation {

    private FakeLocation() {}

    /** Whether fake location is currently switched on. */
    public static boolean isEnabled() {
        return Config.isFakeLocationEnabled();
    }

    /**
     * Build a spoofed {@link Location} from the saved coordinates.
     * Returns {@code null} only when spoofing is disabled so callers can
     * skip the override and fall through to the real value.
     */
    public static Location build() {
        if (!isEnabled()) return null;
        double lat = Config.getFakeLat();
        double lng = Config.getFakeLng();
        return makeLocation(lat, lng);
    }

    /**
     * If spoofing is on, return the fake fix; otherwise return {@code real}.
     * Drop-in replacement for any {@code getLastKnownLocation} call site the
     * patch injects into.
     */
    public static Location intercept(Location real) {
        Location fake = build();
        return fake != null ? fake : real;
    }

    // -------------------------------------------------------------------------

    private static Location makeLocation(double lat, double lng) {
        Location loc = new Location(LocationManager.GPS_PROVIDER);
        loc.setLatitude(lat);
        loc.setLongitude(lng);
        loc.setAccuracy(3.0f);           // believable GPS accuracy
        loc.setAltitude(0.0);
        loc.setSpeed(0.0f);
        loc.setBearing(0.0f);
        loc.setTime(System.currentTimeMillis());
        if (Build.VERSION.SDK_INT >= 17) {
            loc.setElapsedRealtimeNanos(android.os.SystemClock.elapsedRealtimeNanos());
        }
        // setIsFromMockProvider is a @hide method not in the public SDK jar;
        // call it via reflection so javac does not reject the build.
        try {
            Method m = Location.class.getMethod("setIsFromMockProvider", boolean.class);
            m.invoke(loc, true);
        } catch (Throwable ignored) {
            // Not available on this device/build — omit the mock flag silently.
        }
        Bundle extras = new Bundle();
        extras.putInt("satellites", 8);
        loc.setExtras(extras);
        return loc;
    }
}
