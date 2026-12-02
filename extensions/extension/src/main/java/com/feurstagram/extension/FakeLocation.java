package com.feurstagram.extension;

import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * Fake location for Instagram's map, location tag and live location sharing.
 *
 * <p>The patch rewrites every {@code LocationManager} call site in the app into a call
 * to one of the static methods below, and hooks every {@code onLocationChanged(Location)}
 * and {@code onLocationResult(LocationResult)} implementation. Each method checks the
 * setting on every call, so toggling it needs no restart.
 *
 * <p>The fake fix is deliberately not flagged as a mock location: apps drop fixes whose
 * {@code isFromMockProvider()} is true.
 */
public final class FakeLocation {

    private static final String TAG = "FeurLocation";

    private static final Set<String> LOGGED = Collections.synchronizedSet(new HashSet<>());
    private static final WeakHashMap<LocationListener, WeakReference<SpoofListener>> WRAPPERS =
            new WeakHashMap<>();

    private FakeLocation() {}

    /** True only when the toggle is on and valid coordinates were picked. */
    public static boolean isActive() {
        if (!Config.isFakeLocationEnabled() || !Config.hasFakeCoordinates()) return false;
        double lat = Config.getFakeLat();
        double lng = Config.getFakeLng();
        return !Double.isNaN(lat) && !Double.isNaN(lng)
                && lat >= -90.0 && lat <= 90.0 && lng >= -180.0 && lng <= 180.0;
    }

    /** The fake fix, or null when spoofing is not active. */
    public static Location build(String provider) {
        if (!isActive()) return null;
        Location loc = new Location(provider != null ? provider : LocationManager.GPS_PROVIDER);
        loc.setLatitude(Config.getFakeLat());
        loc.setLongitude(Config.getFakeLng());
        loc.setAccuracy(5.0f);
        loc.setAltitude(0.0);
        loc.setSpeed(0.0f);
        loc.setBearing(0.0f);
        loc.setTime(System.currentTimeMillis());
        if (Build.VERSION.SDK_INT >= 17) {
            loc.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
        }
        Bundle extras = new Bundle();
        extras.putInt("satellites", 8);
        loc.setExtras(extras);
        return loc;
    }

    /** Drop-in for hooked callbacks: the fake fix when active, otherwise {@code real}. */
    public static Location intercept(Location real) {
        Location fake = build(real != null ? real.getProvider() : null);
        if (fake == null) return real;
        logOnce("callback");
        return fake;
    }

    // --- Location getter reroutes (sink level) ------------------------------------

    /** Latitude the app reads from any Location: the fake one while spoofing is active. */
    public static double getLatitude(Location location) {
        if (isActive()) {
            logOnce("getLatitude");
            return Config.getFakeLat();
        }
        return location.getLatitude();
    }

    public static double getLongitude(Location location) {
        if (isActive()) {
            logOnce("getLongitude");
            return Config.getFakeLng();
        }
        return location.getLongitude();
    }

    // --- LocationManager call-site reroutes ------------------------------------

    public static Location getLastKnownLocation(LocationManager manager, String provider) {
        Location fake = build(provider);
        if (fake != null) {
            logOnce("getLastKnownLocation");
            return fake;
        }
        return manager.getLastKnownLocation(provider);
    }

    /** Instagram shows "Device location off" when these report false, so spoofing answers true. */
    public static boolean isProviderEnabled(LocationManager manager, String provider) {
        if (isActive()) {
            logOnce("isProviderEnabled");
            return true;
        }
        return manager.isProviderEnabled(provider);
    }

    public static boolean isLocationEnabled(LocationManager manager) {
        if (isActive()) {
            logOnce("isLocationEnabled");
            return true;
        }
        return manager.isLocationEnabled();
    }

    public static void requestLocationUpdates(LocationManager manager, String provider,
                                              long minTimeMs, float minDistanceM,
                                              LocationListener listener) {
        manager.requestLocationUpdates(provider, minTimeMs, minDistanceM, wrap(listener));
    }

    public static void requestLocationUpdates(LocationManager manager, String provider,
                                              long minTimeMs, float minDistanceM,
                                              LocationListener listener, Looper looper) {
        manager.requestLocationUpdates(provider, minTimeMs, minDistanceM, wrap(listener), looper);
    }

    public static void requestSingleUpdate(LocationManager manager, String provider,
                                           LocationListener listener, Looper looper) {
        manager.requestSingleUpdate(provider, wrap(listener), looper);
    }

    public static void removeUpdates(LocationManager manager, LocationListener listener) {
        SpoofListener wrapper = existingWrapper(listener);
        if (wrapper != null) manager.removeUpdates(wrapper);
        manager.removeUpdates(listener);
    }

    /**
     * API 30 one-shot read. Spoofing answers on the caller's executor; otherwise the real
     * method is called by reflection because it is newer than the compile-time SDK may be.
     */
    public static void getCurrentLocation(LocationManager manager, String provider,
                                          CancellationSignal signal, Executor executor,
                                          Consumer<Location> consumer) {
        Location fake = build(provider);
        if (fake != null && executor != null && consumer != null) {
            logOnce("getCurrentLocation");
            executor.execute(() -> consumer.accept(fake));
            return;
        }
        try {
            Method real = LocationManager.class.getMethod("getCurrentLocation", String.class,
                    CancellationSignal.class, Executor.class, Consumer.class);
            real.invoke(manager, provider, signal, executor, consumer);
        } catch (Throwable t) {
            Log.w(TAG, "getCurrentLocation passthrough failed: " + t);
        }
    }

    /** API 31 overload with an executor. Wraps the listener and calls the real method by reflection. */
    public static void requestLocationUpdates(LocationManager manager, String provider,
                                              long minTimeMs, float minDistanceM,
                                              Executor executor, LocationListener listener) {
        try {
            Method real = LocationManager.class.getMethod("requestLocationUpdates", String.class,
                    long.class, float.class, Executor.class, LocationListener.class);
            real.invoke(manager, provider, minTimeMs, minDistanceM, executor, wrap(listener));
        } catch (Throwable t) {
            Log.w(TAG, "requestLocationUpdates(executor) passthrough failed: " + t);
        }
    }

    // --- Play Services -----------------------------------------------------------

    /**
     * Replace a {@code LocationResult} with one holding the fake fix. LocationResult is a
     * Play Services class that is not in the compile-time SDK, so this is reflective. If a
     * reflection step fails the real result is returned untouched.
     */
    public static Object interceptLocationResult(Object locationResult) {
        if (locationResult == null) return null;
        Location fake = build(LocationManager.GPS_PROVIDER);
        if (fake == null) return locationResult;
        try {
            Class<?> cls = locationResult.getClass();
            while (cls != null
                    && !cls.getName().equals("com.google.android.gms.location.LocationResult")) {
                cls = cls.getSuperclass();
            }
            if (cls == null) return locationResult;
            List<Location> fakes = new ArrayList<>();
            fakes.add(fake);
            Method create = cls.getMethod("create", List.class);
            Object spoofed = create.invoke(null, fakes);
            if (spoofed == null) return locationResult;
            logOnce("locationResult");
            return spoofed;
        } catch (Throwable t) {
            logOnce("locationResult-failed");
            Log.w(TAG, "LocationResult.create failed: " + t);
            return locationResult;
        }
    }

    /**
     * Call right after a Play Services {@code Task<Location>} is returned (getLastLocation,
     * getCurrentLocation). When spoofing, returns an already-completed task holding the fake
     * fix; otherwise the original task. Tasks is not in the compile-time SDK, so this is reflective.
     */
    public static Object interceptTask(Object task) {
        Location fake = build(LocationManager.GPS_PROVIDER);
        if (fake == null) return task;
        try {
            ClassLoader loader = task != null
                    ? task.getClass().getClassLoader() : FakeLocation.class.getClassLoader();
            Class<?> tasks = Class.forName("com.google.android.gms.tasks.Tasks", true, loader);
            Object spoofed = tasks.getMethod("forResult", Object.class).invoke(null, fake);
            if (spoofed == null) return task;
            logOnce("fusedTask");
            return spoofed;
        } catch (Throwable t) {
            logOnce("fusedTask-failed");
            Log.w(TAG, "Tasks.forResult failed: " + t);
            return task;
        }
    }

    // --- Internals -----------------------------------------------------------------

    private static void logOnce(String source) {
        if (LOGGED.add(source)) Log.i(TAG, "serving fake location via " + source);
    }

    private static SpoofListener existingWrapper(LocationListener listener) {
        if (listener == null) return null;
        synchronized (WRAPPERS) {
            WeakReference<SpoofListener> ref = WRAPPERS.get(listener);
            return ref == null ? null : ref.get();
        }
    }

    private static LocationListener wrap(LocationListener listener) {
        if (listener == null || listener instanceof SpoofListener) return listener;
        synchronized (WRAPPERS) {
            WeakReference<SpoofListener> ref = WRAPPERS.get(listener);
            SpoofListener wrapper = ref == null ? null : ref.get();
            if (wrapper == null) {
                wrapper = new SpoofListener(listener);
                WRAPPERS.put(listener, new WeakReference<>(wrapper));
            }
            return wrapper;
        }
    }

    /** Forwards every callback to the app's listener, swapping in the fake fix when active. */
    private static final class SpoofListener implements LocationListener {
        private final LocationListener delegate;

        SpoofListener(LocationListener delegate) {
            this.delegate = delegate;
        }

        @Override
        public void onLocationChanged(Location location) {
            delegate.onLocationChanged(intercept(location));
        }

        // API 31 batch callback; no @Override so it still compiles against older SDKs.
        public void onLocationChanged(List<Location> locations) {
            for (Location location : locations) delegate.onLocationChanged(intercept(location));
        }

        @Override
        public void onProviderEnabled(String provider) {
            delegate.onProviderEnabled(provider);
        }

        @Override
        public void onProviderDisabled(String provider) {
            delegate.onProviderDisabled(provider);
        }

        @Override
        @SuppressWarnings("deprecation")
        public void onStatusChanged(String provider, int status, Bundle extras) {
            delegate.onStatusChanged(provider, status, extras);
        }
    }
}
