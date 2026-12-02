package com.feurstagram.extension;

import android.location.Location;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Fake location spoofing for Instagram's map features (story location tag,
 * Maps sharing, the "Add location" tagger, and live location sharing).
 *
 * <p>When enabled, every location reading path Instagram uses is replaced
 * with a synthetic fix built from the coordinates stored in {@link Config}:
 * <ul>
 *   <li>{@code LocationManager.getLastKnownLocation} call sites</li>
 *   <li>{@code FusedLocationProviderClient} Task {@code onSuccess} callbacks</li>
 *   <li>{@code LocationListener.onLocationChanged} callbacks</li>
 *   <li>{@code LocationCallback.onLocationResult} callbacks</li>
 * </ul>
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
     * Drop-in for any {@code getLastKnownLocation} or {@code onLocationChanged}
     * call site the patch injects into.
     */
    public static Location intercept(Location real) {
        Location fake = build();
        return fake != null ? fake : real;
    }

    /**
     * Replace every location inside a {@code LocationResult} with the fake fix.
     * Called from the smali hook in {@code LocationCallback.onLocationResult}.
     *
     * <p>{@code LocationResult} is a Play Services class and is not in the
     * compile-time SDK jar, so we work with it entirely via reflection. If any
     * reflection step fails (class not on classpath at runtime, different Play
     * Services version) we fall through silently and leave the real result
     * intact; the other hooks still cover {@code getLastKnownLocation}.
     */
    public static Object interceptLocationResult(Object locationResult) {
        if (!isEnabled() || locationResult == null) return locationResult;
        try {
            Location fake = build();
            if (fake == null) return locationResult;

            // LocationResult.create(List<Location>) is the public factory.
            // Available since Play Services 11.0 (2017) — safe to assume present.
            List<Location> fakes = new ArrayList<>();
            fakes.add(fake);

            Class<?> cls = locationResult.getClass();
            // Walk up to find the actual LocationResult class if it is subclassed.
            while (cls != null && !cls.getName().equals("com.google.android.gms.location.LocationResult")) {
                cls = cls.getSuperclass();
            }
            if (cls == null) return locationResult;

            Method create = cls.getMethod("create", List.class);
            Object spoofed = create.invoke(null, fakes);
            return spoofed != null ? spoofed : locationResult;
        } catch (Throwable ignored) {
            return locationResult;
        }
    }

    // -------------------------------------------------------------------------

    private static Location makeLocation(double lat, double lng) {
        Location loc = new Location(LocationManager.GPS_PROVIDER);
        loc.setLatitude(lat);
        loc.setLongitude(lng);
        loc.setAccuracy(3.0f);
        loc.setAltitude(0.0);
        loc.setSpeed(0.0f);
        loc.setBearing(0.0f);
        loc.setTime(System.currentTimeMillis());
        if (Build.VERSION.SDK_INT >= 17) {
            loc.setElapsedRealtimeNanos(android.os.SystemClock.elapsedRealtimeNanos());
        }
        // setIsFromMockProvider is @hide; call via reflection.
        try {
            Method m = Location.class.getMethod("setIsFromMockProvider", boolean.class);
            m.invoke(loc, true);
        } catch (Throwable ignored) {
            // Silently skip on ROMs that don't expose this.
        }
        Bundle extras = new Bundle();
        extras.putInt("satellites", 8);
        loc.setExtras(extras);
        return loc;
    }
}
