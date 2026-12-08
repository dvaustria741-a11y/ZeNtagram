package com.feurstagram.extension;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * Music for Instants, from Instagram's own catalog.
 *
 * A music-note button next to the gallery button opens Instagram's music browser (the same
 * fragment Notes shows: For you, Trending, Saved, Original audio) in its bottom sheet. The picked
 * song shows as a chip on the camera. When the shutter is pressed, the patch calls
 * {@link #attach} on the pending upload before it is queued, which sets the song on it with the
 * app's own setter, so the app writes {@code music_params} into the configure request itself.
 *
 * <p>Everything here that names an Instagram class or member lives in {@link Build} and is valid
 * for 457.0.0.55.73 only. Each name is read from that build's dex; the mirror script
 * {@code tests/mirror/instants_music_mirror.py} checks every one against a dex. Whether the server
 * accepts music on an Instant, and whether the Instants viewer shows it, was not verified.
 */
public final class InstantsMusic {

    static final String KEY = "instants_music";

    /** Instagram 457.0.0.55.73. Runtime class names: dex {@code LX/0KLh;} is {@code X.0KLh}. */
    static final class Build {
        // Picker fragment and its factory: static A03(entry point, excluded types, product, session, String, boolean).
        static final String PICKER = "X.0KLh";
        static final String PICKER_FACTORY = "A03";
        static final int PICKER_FACTORY_PARAMS = 6;
        // The picker reports to this interface; X.0KLh.A0B holds it. FyU(track, category, ...) is "a track was chosen".
        static final String PICKER_DELEGATE = "X.0Wms";
        static final String PICKER_DELEGATE_FIELD = "A0B";
        static final String ON_TRACK_CHOSEN = "FyU";
        // Music product and entry point Notes uses: 03XM.A0R is MUSIC_NOTES, 0Le4.A07 is CHOOSE_MUSIC_ON_NOTES.
        static final String PRODUCT = "X.03XM";
        static final String PRODUCT_NOTES = "A0R";
        static final String ENTRY_POINT = "X.0Le4";
        static final String ENTRY_POINT_NOTES = "A07";
        // Notes excludes AudioTrackType.A03 (REACTIVE). It also excludes A02 while MobileConfig 36324677316004430 is off; not evaluated here.
        static final String TRACK_TYPE = "com.instagram.music.common.constants.AudioTrackType";
        static final String TRACK_TYPE_EXCLUDED = "A03";
        static final String IMMUTABLE_LIST = "com.google.common.collect.ImmutableList";
        // Bottom sheet: X.024Q.A0U(session, true) builds X.0LFN; fields below; A01() gives X.0G84; A05(context, fragment) shows; A09() dismisses.
        static final String SHEET_STATICS = "X.024Q";
        static final String SHEET_BUILDER_FACTORY = "A0U";
        static final String SHEET_BUILDER_FULL_HEIGHT = "A1F";
        static final String SHEET_BUILDER_HEIGHT_FRACTION = "A02";
        static final String SHEET_BUILDER_CONTENT = "A0X";
        static final String SHEET_BUILDER_FLAG = "A1s";
        static final String SHEET_BUILDER_BUILD = "A01";
        static final String SHEET_SHOW = "A05";
        static final String SHEET_DISMISS = "A09";
        // Track to overlay track: X.0KVs.A00(X.0Omm, int maxDurationMs); duration cap copied from the Notes-adjacent callers.
        static final String TRACK_INTERFACE = "X.0Omm";
        static final String TRACK_CONVERTER = "X.0KVs";
        static final String TRACK_CONVERTER_METHOD = "A00";
        static final int TRACK_MAX_MS = 30000;
        static final String TRACK_TITLE = "getTitle";
        static final String OVERLAY_ASSET = "A0A";
        static final String OVERLAY_DURATION = "A03";
        static final String OVERLAY_START = "A04";
        // FlattenedMusicInfo builder, called as X.0Ob8.GbY calls it: (asset, overlay.A03, overlay.A04, String).
        static final String INFO_BUILDER = "X.069f";
        static final String INFO_BUILDER_METHOD = "A04";
        static final String ASSET_MODEL = "com.instagram.music.common.model.MusicAssetModel";
        static final String INFO_INTERFACE = "com.instagram.api.schemas.FlattenedMusicInfoIntf";
        // The setter on the pending upload X.05eY.
        static final String PENDING_SET_MUSIC = "A0Y";
        static final String SESSION_TYPE = "com.instagram.common.session.UserSession";

        private Build() {}
    }

    private static final int BUTTON_DP = 40;
    private static final int ICON_DP = 24;
    private static final int CHIP_TOP_DP = 56;
    private static final int CHIP_MAX_CHARS = 28;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    // Main thread, except chosen which attach() reads on the capture thread.
    private static volatile Object chosen;
    private static volatile String chosenTitle;
    // The hook runs before the view model's constructor body has filled its fields, so the session is
    // read from the view model when the button is tapped, never at creation time.
    private static WeakReference<Object> cameraViewModel = new WeakReference<>(null);
    private static Object sheet;
    private static WeakReference<View> button = new WeakReference<>(null);
    private static WeakReference<TextView> chip = new WeakReference<>(null);

    private InstantsMusic() {}

    static boolean isEnabled() {
        try {
            return Config.getBlocked(KEY, true);
        } catch (Throwable t) {
            return true;
        }
    }

    // --- Called by InstantsGallery's hooks and by the patch ------------------------------

    /** The Instants camera view model was created. Only remembers it; its fields are not filled yet. */
    static void onCameraOpened(Object viewModel) {
        cameraViewModel = new WeakReference<>(viewModel);
    }

    /** The UserSession held by the camera view model, or null if it has none yet. */
    private static Object findSession() {
        try {
            Object viewModel = cameraViewModel.get();
            if (viewModel == null) return null;
            for (Field f : viewModel.getClass().getDeclaredFields()) {
                if (!f.getType().getName().equals(Build.SESSION_TYPE)) continue;
                f.setAccessible(true);
                Object value = f.get(viewModel);
                if (value != null) return value;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    static void onCameraClosed() {
        chosen = null;
        chosenTitle = null;
        cameraViewModel = new WeakReference<>(null);
        MAIN.post(() -> {
            dismissSheet();
            detach();
        });
    }

    /**
     * Injected by the patch right after the pending upload object is created, before it is queued.
     * Sets the chosen song on it, then forgets the choice so the next instant starts clean.
     * Never throws: a failure leaves the instant without music.
     */
    public static void attach(Object pending) {
        try {
            Object info = chosen;
            if (info == null || pending == null || !isEnabled()) return;
            Method set = pending.getClass().getMethod(Build.PENDING_SET_MUSIC, Class.forName(Build.INFO_INTERFACE));
            open(set).invoke(pending, info);
            chosen = null;
            chosenTitle = null;
            MAIN.post(() -> sync(Activities.latest()));
        } catch (Throwable t) {
            MAIN.post(() -> toast("Could not add the song to this instant"));
        }
    }

    // --- Controls ----------------------------------------------------------------------

    /** Shows the controls on {@code activity}, or removes them when it is null. Idempotent, main thread. */
    static void sync(Activity activity) {
        if (activity == null || !isEnabled() || !Activities.isUsable(activity)) {
            detach();
            return;
        }
        ViewGroup content = activity.findViewById(android.R.id.content);
        if (content == null) return;
        attachButton(activity, content);
        attachChip(activity, content);
    }

    static void detach() {
        removeFromParent(button.get());
        removeFromParent(chip.get());
        button = new WeakReference<>(null);
        chip = new WeakReference<>(null);
    }

    private static void attachButton(Activity activity, ViewGroup content) {
        View existing = button.get();
        if (existing != null && existing.getParent() != null && existing.getContext() == activity) return;
        removeFromParent(existing);
        float density = activity.getResources().getDisplayMetrics().density;
        ImageView view = new ImageView(activity);
        view.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        view.setContentDescription("Add music to this instant");
        int pad = Math.round((BUTTON_DP - ICON_DP) / 2f * density);
        view.setPadding(pad, pad, pad, pad);
        view.setImageDrawable(new NoteIcon());
        view.setOnClickListener(v -> openPicker(activity));
        // The top bar is full (close, title, gallery, grid, avatar), so the button sits on its own row
        // under it, at the start edge. The offsets are uncalibrated.
        FrameLayout.LayoutParams bar = InstantsGallery.topBarParams(activity, content);
        int size = Math.round(BUTTON_DP * density);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.START);
        params.topMargin = bar.topMargin + Math.round(CHIP_TOP_DP * density);
        params.setMarginStart(Math.round(12 * density));
        content.addView(view, params);
        button = new WeakReference<>(view);
    }

    private static void attachChip(Activity activity, ViewGroup content) {
        String title = chosenTitle;
        TextView existing = chip.get();
        if (title == null || chosen == null) {
            removeFromParent(existing);
            chip = new WeakReference<>(null);
            return;
        }
        String label = chipLabel(title, CHIP_MAX_CHARS);
        if (existing != null && existing.getParent() != null && existing.getContext() == activity) {
            if (!label.contentEquals(existing.getText())) existing.setText(label);
            return;
        }
        removeFromParent(existing);
        float density = activity.getResources().getDisplayMetrics().density;
        TextView view = new TextView(activity);
        view.setText(label);
        view.setTextColor(0xFFFFFFFF);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setGravity(Gravity.CENTER);
        int h = Math.round(14 * density);
        int v = Math.round(8 * density);
        view.setPadding(h, v, h, v);
        GradientDrawable background = new GradientDrawable();
        background.setColor(0xB3000000);
        background.setCornerRadius(100 * density);
        view.setBackground(background);
        view.setContentDescription("Song for this instant. Tap to remove.");
        view.setOnClickListener(x -> {
            chosen = null;
            chosenTitle = null;
            sync(Activities.latest());
        });
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        FrameLayout.LayoutParams bar = InstantsGallery.topBarParams(activity, content);
        params.topMargin = bar.topMargin + Math.round((CHIP_TOP_DP + 4) * density);
        content.addView(view, params);
        chip = new WeakReference<>(view);
    }

    private static void removeFromParent(View view) {
        if (view != null && view.getParent() instanceof ViewGroup) ((ViewGroup) view.getParent()).removeView(view);
    }

    // --- Picker --------------------------------------------------------------------------

    private static void openPicker(Activity activity) {
        try {
            Object currentSession = findSession();
            if (currentSession == null) {
                toast("Music: the Instagram session was not found on this camera");
                return;
            }
            dismissSheet();
            ClassLoader loader = activity.getClassLoader();
            Object productValue = staticField(loader, Build.PRODUCT, Build.PRODUCT_NOTES);
            Object entryValue = staticField(loader, Build.ENTRY_POINT, Build.ENTRY_POINT_NOTES);
            Object excludedType = staticField(loader, Build.TRACK_TYPE, Build.TRACK_TYPE_EXCLUDED);
            Class<?> listClass = Class.forName(Build.IMMUTABLE_LIST, false, loader);
            Object excluded = open(listClass.getMethod("of", Object.class)).invoke(null, excludedType);

            Class<?> pickerClass = Class.forName(Build.PICKER, false, loader);
            Method factory = null;
            for (Method m : pickerClass.getDeclaredMethods()) {
                if (m.getName().equals(Build.PICKER_FACTORY)
                        && java.lang.reflect.Modifier.isStatic(m.getModifiers())
                        && m.getParameterTypes().length == Build.PICKER_FACTORY_PARAMS
                        && m.getParameterTypes()[0].getName().equals(Build.ENTRY_POINT)) {
                    factory = m;
                }
            }
            if (factory == null) throw new NoSuchMethodException(Build.PICKER + "." + Build.PICKER_FACTORY);
            // The String is checked for null by the factory (the first run threw on null). Its bundle key is
            // obfuscated; the fragment's argument list names it browseSessionId, so a fresh id is passed.
            // Last argument: the light-mode flag, false (dark) because the camera is dark.
            Object fragment = open(factory).invoke(null, entryValue, excluded, productValue, currentSession,
                    java.util.UUID.randomUUID().toString(), Boolean.FALSE);

            Class<?> delegateClass = Class.forName(Build.PICKER_DELEGATE, false, loader);
            Object delegate = Proxy.newProxyInstance(loader, new Class<?>[] {delegateClass}, new TrackListener());
            Field delegateField = pickerClass.getDeclaredField(Build.PICKER_DELEGATE_FIELD);
            delegateField.setAccessible(true);
            delegateField.set(fragment, delegate);

            Class<?> statics = Class.forName(Build.SHEET_STATICS, false, loader);
            Method builderFactory = null;
            for (Method m : statics.getDeclaredMethods()) {
                if (m.getName().equals(Build.SHEET_BUILDER_FACTORY) && m.getParameterTypes().length == 2
                        && m.getParameterTypes()[1] == boolean.class
                        && m.getParameterTypes()[0].isInstance(currentSession)) {
                    builderFactory = m;
                }
            }
            if (builderFactory == null) throw new NoSuchMethodException(Build.SHEET_STATICS + "." + Build.SHEET_BUILDER_FACTORY);
            Object builder = open(builderFactory).invoke(null, currentSession, Boolean.TRUE);
            setField(builder, Build.SHEET_BUILDER_FULL_HEIGHT, Boolean.TRUE);
            setField(builder, Build.SHEET_BUILDER_HEIGHT_FRACTION, Float.valueOf(1.0f));
            setField(builder, Build.SHEET_BUILDER_CONTENT, fragment);
            setField(builder, Build.SHEET_BUILDER_FLAG, Boolean.TRUE);
            Object built = open(builder.getClass().getMethod(Build.SHEET_BUILDER_BUILD)).invoke(builder);
            Method show = null;
            for (Method m : built.getClass().getMethods()) {
                if (m.getName().equals(Build.SHEET_SHOW) && m.getParameterTypes().length == 2
                        && m.getParameterTypes()[0] == Context.class) {
                    show = m;
                }
            }
            if (show == null) throw new NoSuchMethodException(built.getClass().getName() + "." + Build.SHEET_SHOW);
            sheet = open(show).invoke(built, activity, fragment);
        } catch (Throwable t) {
            Throwable cause = rootCause(t);
            android.util.Log.e("InstantsMusic", "open picker failed", cause);
            toast("Could not open the music picker: " + describe(cause));
        }
    }

    private static void dismissSheet() {
        Object current = sheet;
        sheet = null;
        if (current == null) return;
        try {
            open(current.getClass().getMethod(Build.SHEET_DISMISS)).invoke(current);
        } catch (Throwable ignored) {
        }
    }

    /** The picker's delegate: ignores everything except "a track was chosen". */
    private static final class TrackListener implements InvocationHandler {
        @Override public Object invoke(Object proxy, Method method, Object[] args) {
            if (method.getDeclaringClass() == Object.class) {
                switch (method.getName()) {
                    case "hashCode": return System.identityHashCode(proxy);
                    case "equals": return args != null && args.length == 1 && proxy == args[0];
                    default: return "InstantsMusic.TrackListener";
                }
            }
            if (method.getName().equals(Build.ON_TRACK_CHOSEN) && args != null && args.length > 0 && args[0] != null) {
                Object track = args[0];
                MAIN.post(() -> onTrackChosen(track));
            }
            return defaultValue(method.getReturnType());
        }
    }

    private static void onTrackChosen(Object track) {
        try {
            ClassLoader loader = track.getClass().getClassLoader();
            Class<?> trackInterface = Class.forName(Build.TRACK_INTERFACE, false, loader);
            Class<?> converter = Class.forName(Build.TRACK_CONVERTER, false, loader);
            Object overlay = open(converter.getMethod(Build.TRACK_CONVERTER_METHOD, trackInterface, int.class))
                    .invoke(null, track, Build.TRACK_MAX_MS);
            if (overlay == null) throw new IllegalStateException("no overlay track");
            Object asset = readField(overlay, Build.OVERLAY_ASSET);
            Integer duration = (Integer) readField(overlay, Build.OVERLAY_DURATION);
            Integer start = (Integer) readField(overlay, Build.OVERLAY_START);
            if (asset == null || duration == null || start == null) throw new IllegalStateException("incomplete overlay track");
            Method builder = Class.forName(Build.INFO_BUILDER, false, loader)
                    .getMethod(Build.INFO_BUILDER_METHOD, Class.forName(Build.ASSET_MODEL, false, loader),
                            Integer.class, Integer.class, String.class);
            Object info = open(builder).invoke(null, asset, duration, start, null);
            if (info == null) throw new IllegalStateException("no music info");
            String title = null;
            try {
                Object value = open(trackInterface.getMethod(Build.TRACK_TITLE)).invoke(track);
                if (value instanceof String) title = (String) value;
            } catch (Throwable ignored) {
            }
            chosen = info;
            chosenTitle = title == null || title.trim().isEmpty() ? "Selected song" : title.trim();
            dismissSheet();
            sync(Activities.latest());
        } catch (Throwable t) {
            Throwable cause = rootCause(t);
            android.util.Log.e("InstantsMusic", "use song failed", cause);
            toast("Could not use that song: " + describe(cause));
        }
    }

    // --- Pure helpers -------------------------------------------------------------------

    /** The exception behind reflection wrappers. */
    static Throwable rootCause(Throwable t) {
        Throwable current = t;
        for (int i = 0; i < 8 && current.getCause() != null
                && (current instanceof java.lang.reflect.InvocationTargetException
                || current instanceof java.lang.reflect.UndeclaredThrowableException
                || current instanceof ExceptionInInitializerError); i++) {
            current = current.getCause();
        }
        return current;
    }

    /** Short text for a toast: the class name and the first part of the message. */
    static String describe(Throwable t) {
        String message = t.getMessage();
        String name = t.getClass().getSimpleName();
        if (message == null || message.isEmpty()) return name;
        return name + ": " + (message.length() > 90 ? message.substring(0, 90) + "\u2026" : message);
    }

    /** The chip text: a note, the title, cut to {@code maxChars} with an ellipsis. */
    static String chipLabel(String title, int maxChars) {
        String clean = title == null ? "" : title.trim().replace('\n', ' ');
        if (clean.isEmpty()) clean = "Selected song";
        if (maxChars > 1 && clean.length() > maxChars) clean = clean.substring(0, maxChars - 1) + "…";
        return "♪ " + clean;
    }

    /** What a no-op delegate method returns: null, false, or zero for primitives. */
    static Object defaultValue(Class<?> type) {
        if (type == boolean.class) return Boolean.FALSE;
        if (type == byte.class) return Byte.valueOf((byte) 0);
        if (type == short.class) return Short.valueOf((short) 0);
        if (type == char.class) return Character.valueOf('\0');
        if (type == int.class) return Integer.valueOf(0);
        if (type == long.class) return Long.valueOf(0L);
        if (type == float.class) return Float.valueOf(0f);
        if (type == double.class) return Double.valueOf(0d);
        return null;
    }

    /** Obfuscated classes may be package-private; opening the method makes the call independent of that. */
    private static Method open(Method method) {
        method.setAccessible(true);
        return method;
    }

    private static Object staticField(ClassLoader loader, String className, String field) throws Exception {
        Field f = Class.forName(className, false, loader).getDeclaredField(field);
        f.setAccessible(true);
        Object value = f.get(null);
        if (value == null) throw new IllegalStateException(className + "." + field + " is null");
        return value;
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static Object readField(Object target, String name) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    private static void toast(String message) {
        try {
            Activity activity = Activities.latest();
            if (activity != null) Toast.makeText(activity, message, Toast.LENGTH_LONG).show();
        } catch (Throwable ignored) {
        }
    }

    /** White music note, drawn so its colour never depends on a system drawable. */
    private static final class NoteIcon extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        NoteIcon() {
            paint.setColor(0xFFFFFFFF);
        }

        @Override public void draw(Canvas canvas) {
            Rect b = getBounds();
            float s = Math.min(b.width(), b.height());
            if (s <= 0) return;
            float x = b.left + (b.width() - s) / 2f;
            float y = b.top + (b.height() - s) / 2f;
            paint.setStyle(Paint.Style.FILL);
            canvas.drawOval(x + s * 0.14f, y + s * 0.62f, x + s * 0.50f, y + s * 0.88f, paint);
            canvas.drawOval(x + s * 0.54f, y + s * 0.52f, x + s * 0.90f, y + s * 0.78f, paint);
            paint.setStrokeWidth(s * 0.085f);
            canvas.drawRect(x + s * 0.42f, y + s * 0.14f, x + s * 0.50f, y + s * 0.74f, paint);
            canvas.drawRect(x + s * 0.82f, y + s * 0.04f, x + s * 0.90f, y + s * 0.65f, paint);
            canvas.drawRect(x + s * 0.42f, y + s * 0.04f, x + s * 0.90f, y + s * 0.18f, paint);
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
