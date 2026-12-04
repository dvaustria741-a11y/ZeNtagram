package com.feurstagram.extension;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * "Glass in chats". In a conversation, puts a round glass disc behind the buttons of the header
 * (back, call, video and the rest) and gives the message bar a glass pill that blurs the messages
 * scrolling under it (Android 12 and newer).
 *
 * <p>Idea and view names from HushGram's Glass in chats
 * (https://github.com/SysAdminDoc/HushGram, GPL-3.0), which looks the views up by name the same
 * way and is far larger. What is not here: glass on the header itself (HushGram lets the messages
 * run on under the header and adjusts the list's padding with a hook, and with nothing under the
 * header there is nothing to blur), the shadow behind the chat's name, the reply box on stories,
 * and the message bars that hide their pill picture and draw the pill on the next row. A chat
 * whose views do not match those names is left alone.
 *
 * <p>Written blind and unrun. Nothing in Instagram's code changes: the views are found by name
 * on layout, and each gets a drawable that remembers and gives back what it had. If the blur
 * throws three times it stays off until the app restarts and the pill is the plain tint.
 */
final class GlassChat {

    // Names of the chat's views, from HushGram. Looked up by name because resource numbers change per build.
    private static final String CHAT = "thread_view_root";
    private static final String BACK = "header_left_button";
    private static final String BUTTONS = "header_right_buttons";
    private static final String MESSAGES = "direct_thread_content_below_action_bar";
    private static final String BOX = "blurred_text_area_background";

    /** How many parents up from the chat's root the header's buttons are looked for. */
    private static final int REACH = 4;
    /** How deep into the messages the message bar's pill is looked for. */
    private static final int DEPTH = 14;
    private static final int DISC_DP = 44;
    private static final int EDGE_DP = 1;
    private static final int BLUR_DP = 18;
    private static final int MAX_BUTTONS = 6;
    private static final long CHECK_MS = 250L;
    private static final int MAX_BLUR_FAILURES = 3;

    private static final int NIGHT_DISC = 0x1FFFFFFF;
    private static final int NIGHT_RIM = 0x59FFFFFF;
    private static final int DAY_DISC = 0x8CFFFFFF;
    private static final int DAY_RIM = 0x29000000;
    private static final int NIGHT_BOX_BLUR = 0x661B1B1F;
    private static final int NIGHT_BOX_PLAIN = 0xCC1B1B1F;
    private static final int DAY_BOX_BLUR = 0x66F4F4F7;
    private static final int DAY_BOX_PLAIN = 0xCCF4F4F7;

    /** A view we gave a drawable, with what it had before so it can be given back. */
    private static final class Dressed {
        final Drawable ours;
        final Drawable original;
        final boolean foreground;

        Dressed(Drawable ours, Drawable original, boolean foreground) {
            this.ours = ours;
            this.original = original;
            this.foreground = foreground;
        }
    }

    private static final Map<View, Dressed> DRESSED = new WeakHashMap<>();
    private static final Map<String, Integer> IDS = new HashMap<>();
    private static final Map<View, Boolean> WATCHED = new WeakHashMap<>();
    private static WeakReference<View> box = new WeakReference<>(null);
    private static boolean installed;
    private static boolean pending;
    private static long checkedAt;
    private static int blurFailures;

    private GlassChat() {}

    static boolean isEnabled() {
        try {
            return Config.getBlocked("glass_chat", false);
        } catch (Throwable t) {
            return false;
        }
    }

    /** Start watching every window; idempotent. */
    static synchronized void install() {
        if (installed) return;
        installed = true;
        Windows.add(GlassChat::watch);
    }

    private static void watch(View root) {
        if (root == null) return;
        synchronized (WATCHED) {
            if (WATCHED.put(root, Boolean.TRUE) != null) return;
        }
        ViewTreeObserver observer = root.getViewTreeObserver();
        if (observer == null || !observer.isAlive()) return;
        observer.addOnGlobalLayoutListener(() -> check(root));
        // Scrolling moves what is under the message bar; marking it dirty costs one redraw a frame.
        observer.addOnScrollChangedListener(() -> {
            View known = box.get();
            if (known != null && DRESSED.containsKey(known)) known.invalidate();
        });
    }

    private static int id(Context context, String name) {
        Integer cached = IDS.get(name);
        if (cached != null) return cached;
        int id = Hiders.resolveId(context, name);
        IDS.put(name, id);
        return id;
    }

    /** Looks for a chat in the window and dresses it. Throttled, never throws. */
    private static void check(View root) {
        try {
            long now = SystemClock.uptimeMillis();
            if (now - checkedAt < CHECK_MS) {
                // A layout can be the last for a while; look once more when the throttle is over.
                if (!pending) {
                    pending = true;
                    root.postDelayed(() -> {
                        pending = false;
                        check(root);
                    }, CHECK_MS);
                }
                return;
            }
            checkedAt = now;
            if (!isEnabled()) {
                restore();
                return;
            }
            Context context = root.getContext();
            int chat = id(context, CHAT);
            if (chat == 0) return;
            View chatRoot = root.findViewById(chat);
            if (chatRoot == null || !chatRoot.isShown()) return;

            boolean night = (context.getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
            float density = context.getResources().getDisplayMetrics().density;

            int back = id(context, BACK);
            int buttons = id(context, BUTTONS);
            View left = back == 0 ? null : nearest(chatRoot, back);
            View right = buttons == 0 ? null : nearest(chatRoot, buttons);
            if (left != null) disc(left, night, density);
            if (right instanceof ViewGroup) {
                ViewGroup row = (ViewGroup) right;
                for (int i = 0; i < row.getChildCount() && i < MAX_BUTTONS; i++) {
                    disc(row.getChildAt(i), night, density);
                }
            }
            int messages = id(context, MESSAGES);
            int boxId = id(context, BOX);
            if (messages != 0 && boxId != 0) dressBox(root, messages, boxId, night, density);
        } catch (Throwable failure) {
            try {
                restore();
            } catch (Throwable ignored) {
                // the chat keeps Instagram's own look
            }
        }
    }

    /** The view with [id] in [root] or in the nearest of its parents, at most {@link #REACH} up. */
    private static View nearest(View root, int id) {
        View at = root;
        for (int up = 0; up <= REACH && at != null; up++) {
            View found = at.findViewById(id);
            if (found != null) return found;
            ViewParent parent = at.getParent();
            at = parent instanceof View ? (View) parent : null;
        }
        return null;
    }

    // ---- discs ----

    private static void disc(View button, boolean night, float density) {
        if (button == null || button.getWidth() <= 0 || button.getHeight() <= 0
                || button.getVisibility() != View.VISIBLE) return;
        Dressed known = DRESSED.get(button);
        if (known != null && button.getBackground() == known.ours) return;
        Drawable current = button.getBackground();
        Drawable original = current != null && (known == null || current != known.ours) ? current : null;
        Drawable disc = new Disc(night, density);
        Drawable ours = original == null ? disc : new LayerDrawable(new Drawable[] {disc, original});
        DRESSED.put(button, new Dressed(ours, original, false));
        button.setBackground(ours);
    }

    /** A round glass disc centred in its bounds, at most {@link #DISC_DP} across. */
    private static final class Disc extends Drawable {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float maxDiameter;

        Disc(boolean night, float density) {
            maxDiameter = DISC_DP * density;
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(night ? NIGHT_DISC : DAY_DISC);
            rim.setStyle(Paint.Style.STROKE);
            rim.setColor(night ? NIGHT_RIM : DAY_RIM);
            rim.setStrokeWidth(Math.max(1f, EDGE_DP * density));
        }

        @Override
        public void draw(Canvas canvas) {
            Rect bounds = getBounds();
            float diameter = Math.min(Math.min(bounds.width(), bounds.height()), maxDiameter);
            float radius = diameter / 2f - rim.getStrokeWidth() / 2f;
            if (radius <= 0f) return;
            canvas.drawCircle(bounds.exactCenterX(), bounds.exactCenterY(), radius, fill);
            canvas.drawCircle(bounds.exactCenterX(), bounds.exactCenterY(), radius, rim);
        }

        @Override public void setAlpha(int alpha) {}

        @Override public void setColorFilter(ColorFilter filter) {
            fill.setColorFilter(filter);
            rim.setColorFilter(filter);
            invalidateSelf();
        }

        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    // ---- message bar ----

    private static void dressBox(View root, int messages, int boxId, boolean night, float density) {
        View known = box.get();
        Dressed dressed = known == null ? null : DRESSED.get(known);
        if (known != null && known.isShown() && dressed != null && isCurrent(known, dressed)) return;

        View messagesView = shownView(root, messages);
        if (!(messagesView instanceof ViewGroup)) return;
        List<View> pills = new ArrayList<>();
        collect(messagesView, boxId, pills, 0);
        View pill = null;
        for (View candidate : pills) {
            if (candidate.isShown() && candidate.getWidth() > 0 && candidate.getHeight() > 0) {
                pill = candidate;
                break;
            }
        }
        if (pill == null) return;
        box = new WeakReference<>(pill);
        Dressed before = DRESSED.get(pill);
        if (before != null && isCurrent(pill, before)) return;

        // A bar that holds views gets the glass behind them; a bare picture gets it over the picture.
        boolean holdsViews = pill instanceof ViewGroup && ((ViewGroup) pill).getChildCount() > 0;
        Drawable glass = new GlassBox(pill, (ViewGroup) messagesView, night, density);
        if (holdsViews) {
            Drawable current = pill.getBackground();
            Drawable original = current != null && (before == null || current != before.ours) ? current : null;
            Drawable ours = original == null ? glass : new LayerDrawable(new Drawable[] {glass, original});
            DRESSED.put(pill, new Dressed(ours, original, false));
            pill.setBackground(ours);
        } else {
            Drawable current = pill.getForeground();
            Drawable original = current != null && (before == null || current != before.ours) ? current : null;
            DRESSED.put(pill, new Dressed(glass, original, true));
            pill.setForeground(glass);
        }
    }

    private static boolean isCurrent(View view, Dressed dressed) {
        return (dressed.foreground ? view.getForeground() : view.getBackground()) == dressed.ours;
    }

    /** The first view with [id] in [at] that shows, passing over the views that don't. */
    private static View shownView(View at, int id) {
        if (at.getVisibility() != View.VISIBLE) return null;
        if (at.getId() == id) return at;
        if (!(at instanceof ViewGroup)) return null;
        ViewGroup group = (ViewGroup) at;
        for (int i = 0, n = group.getChildCount(); i < n; i++) {
            View found = shownView(group.getChildAt(i), id);
            if (found != null) return found;
        }
        return null;
    }

    private static void collect(View at, int id, List<View> into, int depth) {
        if (at.getId() == id) into.add(at);
        if (depth >= DEPTH || !(at instanceof ViewGroup)) return;
        ViewGroup group = (ViewGroup) at;
        for (int i = 0, n = group.getChildCount(); i < n; i++) collect(group.getChildAt(i), id, into, depth + 1);
    }

    /** The message bar's glass: a pill filling its view, blurring the messages painted before it. */
    private static final class GlassBox extends Drawable {
        private final WeakReference<View> view;
        private final WeakReference<ViewGroup> messages;
        private final boolean night;
        private final float density;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF area = new RectF();
        private final Path clip = new Path();
        private GlassBackdrop backdrop;

        GlassBox(View view, ViewGroup messages, boolean night, float density) {
            this.view = new WeakReference<>(view);
            this.messages = new WeakReference<>(messages);
            this.night = night;
            this.density = density;
            fill.setStyle(Paint.Style.FILL);
            edge.setStyle(Paint.Style.STROKE);
            edge.setColor(night ? 0x33FFFFFF : 0x1F000000);
            edge.setStrokeWidth(Math.max(1f, EDGE_DP * density));
        }

        @Override
        public void draw(Canvas canvas) {
            View owner = view.get();
            ViewGroup source = messages.get();
            Rect bounds = getBounds();
            float half = edge.getStrokeWidth() / 2f;
            area.set(bounds.left + half, bounds.top + half, bounds.right - half, bounds.bottom - half);
            if (owner == null || area.width() <= 0f || area.height() <= 0f) return;
            float radius = area.height() / 2f;
            boolean blurred = source != null && canvas.isHardwareAccelerated() && drawBlur(canvas, owner, source, radius);
            fill.setColor(night ? (blurred ? NIGHT_BOX_BLUR : NIGHT_BOX_PLAIN) : (blurred ? DAY_BOX_BLUR : DAY_BOX_PLAIN));
            canvas.drawRoundRect(area, radius, radius, fill);
            canvas.drawRoundRect(area, radius, radius, edge);
        }

        private boolean drawBlur(Canvas canvas, View owner, ViewGroup source, float radius) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || blurFailures >= MAX_BLUR_FAILURES) return false;
            try {
                if (backdrop == null) backdrop = new GlassBackdrop();
                float pad = BLUR_DP * density;
                if (!backdrop.record(owner, source, area, pad, BLUR_DP * density)) return false;
                clip.reset();
                clip.addRoundRect(area, radius, radius, Path.Direction.CW);
                int saved = canvas.save();
                try {
                    canvas.clipPath(clip);
                    backdrop.draw(canvas, area.left - pad, area.top - pad);
                } finally {
                    canvas.restoreToCount(saved);
                }
                blurFailures = 0;
                return true;
            } catch (Throwable t) {
                blurFailures++;
                return false;
            }
        }

        @Override public void setAlpha(int alpha) {}

        @Override public void setColorFilter(ColorFilter filter) {
            fill.setColorFilter(filter);
            edge.setColorFilter(filter);
            invalidateSelf();
        }

        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** Gives every view we dressed back what it had. Only a drawable that is still ours is replaced. */
    private static void restore() {
        if (DRESSED.isEmpty()) return;
        List<Map.Entry<View, Dressed>> entries = new ArrayList<>(DRESSED.entrySet());
        for (Map.Entry<View, Dressed> entry : entries) {
            View view = entry.getKey();
            Dressed dressed = entry.getValue();
            if (view == null || dressed == null) continue;
            if (dressed.foreground) {
                if (view.getForeground() == dressed.ours) view.setForeground(dressed.original);
            } else if (view.getBackground() == dressed.ours) {
                view.setBackground(dressed.original);
            }
        }
        DRESSED.clear();
        box = new WeakReference<>(null);
    }
}
