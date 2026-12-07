package com.feurstagram.extension;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.Toast;

import java.io.InputStream;
import java.util.ArrayDeque;

/**
 * Three round buttons on the Notes creation screen: font list and text color list on the
 * avatar's left edge, emoji entry on its right edge above the palette button. The lists and the
 * stored choice are in
 * {@link NoteStyleOverride}; the choice goes out in the post request.
 *
 * The patch calls {@link #attach} at the start of the creation fragment's onViewCreated. The
 * buttons are added to the pog view's nearest FrameLayout, RelativeLayout or ConstraintLayout
 * ancestor, so they sit in the screen's own z-order and leave with it.
 */
public final class NoteStyleButtons {

    private static final String POG_CLASS = "NotesCreationPogView";
    private static final String TAG_FONT = "feurstagram_note_font";
    private static final String TAG_COLOR = "feurstagram_note_text_color";
    private static final String TAG_EMOJI = "feurstagram_note_emoji";

    private static final int KIND_FONT = 0;
    private static final int KIND_COLOR = 1;
    private static final int KIND_EMOJI = 2;

    /** Optional artwork copied into the APK by the icons patch. Drawn glyphs are used without it. */
    private static final String FONT_ICON = "feurstagram/note_font.png";
    private static final String COLOR_ICON = "feurstagram/note_text_color.png";

    private static final int BUTTON_DP = 28;
    private static final int GAP_DP = 8;
    private static final int FILL = 0xFF1E1F24;
    private static final int RING = 0xFF34353B;
    private static final int GRADIENT_FROM = 0xFFFF2E93;
    private static final int GRADIENT_TO = 0xFFFF8A00;

    private NoteStyleButtons() {}

    /** Called by the patch with the fragment's root view. Never throws. */
    public static void attach(View root) {
        try {
            View pog = findByClassName(root, POG_CLASS);
            if (pog == null) return;
            ViewGroup host = hostFor(pog);
            if (host == null) return;
            if (host.findViewWithTag(TAG_FONT) != null) return;

            Context context = pog.getContext();
            int size = dp(context, BUTTON_DP);

            GlyphButton font = new GlyphButton(context, KIND_FONT, loadIcon(context, FONT_ICON));
            font.setTag(TAG_FONT);
            font.setContentDescription("Notes font");
            GlyphButton color = new GlyphButton(context, KIND_COLOR, loadIcon(context, COLOR_ICON));
            color.setTag(TAG_COLOR);
            color.setContentDescription("Notes text color");
            GlyphButton emoji = new GlyphButton(context, KIND_EMOJI, null);
            emoji.setTag(TAG_EMOJI);
            emoji.setContentDescription("Notes emoji");

            font.setOnClickListener(v -> NoteStyleOverride.pickFont(context, () -> {
                font.invalidate();
                toast(context, "Font: " + NoteStyleOverride.fontLabel() + ". Shows once you post.");
            }));
            color.setOnClickListener(v -> NoteStyleOverride.pickTextColor(context, () -> {
                color.invalidate();
                toast(context, "Text color: " + NoteStyleOverride.colorLabel() + ". Shows once you post.");
            }));

            emoji.setOnClickListener(v -> NoteStyleOverride.pickEmoji(context, () -> {
                emoji.invalidate();
                toast(context, "Emoji: " + NoteStyleOverride.emojiLabel() + ". Shows once you post.");
            }));

            // A ConstraintLayout host throws when Instagram clones its ConstraintSet and a child has no id.
            font.setId(View.generateViewId());
            color.setId(View.generateViewId());
            emoji.setId(View.generateViewId());
            host.addView(font, new ViewGroup.LayoutParams(size, size));
            host.addView(color, new ViewGroup.LayoutParams(size, size));
            host.addView(emoji, new ViewGroup.LayoutParams(size, size));

            View anchor = avatarOf(pog);
            Runnable place = () -> place(host, anchor, font, color, emoji, size, context);
            ViewTreeObserver.OnGlobalLayoutListener layout = place::run;
            pog.getViewTreeObserver().addOnGlobalLayoutListener(layout);
            pog.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(View v) {}

                @Override
                public void onViewDetachedFromWindow(View v) {
                    // The buttons must not be removed here: this runs inside the host's own
                    // detach loop, and removing its children there corrupts that loop.
                    try {
                        ViewTreeObserver observer = v.getViewTreeObserver();
                        if (observer.isAlive()) observer.removeOnGlobalLayoutListener(layout);
                    } catch (Throwable ignored) {
                        // The screen is going away.
                    }
                }
            });
            place.run();
        } catch (Throwable ignored) {
            // The creation screen works the same without the buttons.
        }
    }

    // --- Placement ----------------------------------------------------------------------

    /**
     * Left edge of the avatar, mirroring the palette button on the right edge. The font button
     * is at the bottom, the text color button above it. The emoji button sits on the right edge,
     * in the text color button's row, above the palette button. Pure arithmetic is in
     * {@link #leftX} and {@link #rightX}.
     */
    private static void place(ViewGroup host, View anchor, View font, View color, View emoji, int size,
            Context context) {
        try {
            boolean visible = anchor.isShown() && anchor.getWidth() > 0 && anchor.getHeight() > 0;
            int state = visible ? View.VISIBLE : View.GONE;
            font.setVisibility(state);
            color.setVisibility(state);
            emoji.setVisibility(state);
            if (!visible) return;

            int[] a = new int[2];
            int[] h = new int[2];
            anchor.getLocationInWindow(a);
            host.getLocationInWindow(h);
            int inset = Math.round(anchor.getWidth() * 0.13f);
            float left = leftX(a[0] - h[0], inset, size);
            float fontTop = a[1] - h[1] + anchor.getHeight() - inset - size / 2f;
            float colorTop = fontTop - size - dp(context, GAP_DP);
            float emojiLeft = rightX(a[0] - h[0], anchor.getWidth(), inset, size);

            font.setTranslationX(left - font.getLeft());
            font.setTranslationY(fontTop - font.getTop());
            color.setTranslationX(left - color.getLeft());
            color.setTranslationY(colorTop - color.getTop());
            emoji.setTranslationX(emojiLeft - emoji.getLeft());
            emoji.setTranslationY(colorTop - emoji.getTop());
        } catch (Throwable ignored) {
            // Keep the last position.
        }
    }

    /** Left edge of a button whose center is [inset] inside the anchor's left edge. */
    static float leftX(int anchorLeft, int inset, int size) {
        return anchorLeft + inset - size / 2f;
    }

    /** Left edge of a button whose center is [inset] inside the anchor's right edge. */
    static float rightX(int anchorLeft, int anchorWidth, int inset, int size) {
        return anchorLeft + anchorWidth - inset - size / 2f;
    }

    private static View avatarOf(View pog) {
        try {
            Object avatar = pog.getClass().getMethod("getAvatarView").invoke(pog);
            if (avatar instanceof View && ((View) avatar).getWidth() > 0) return (View) avatar;
        } catch (Throwable ignored) {
            // Fall back to the pog view itself.
        }
        return pog;
    }

    /** The nearest ancestor that lets a child without constraints sit at its top left. */
    private static ViewGroup hostFor(View pog) {
        ViewParent parent = pog.getParent();
        while (parent instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) parent;
            boolean constraint = group.getClass().getSimpleName().contains("ConstraintLayout");
            if (!(group instanceof LinearLayout)
                    && (group instanceof FrameLayout || group instanceof RelativeLayout || constraint)) {
                return group;
            }
            parent = group.getParent();
        }
        return null;
    }

    private static View findByClassName(View root, String simpleName) {
        ArrayDeque<View> queue = new ArrayDeque<>();
        queue.add(root);
        while (!queue.isEmpty()) {
            View view = queue.poll();
            if (view.getClass().getSimpleName().equals(simpleName)) return view;
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) queue.add(group.getChildAt(i));
            }
        }
        return null;
    }

    // --- Drawing ------------------------------------------------------------------------

    private static Bitmap loadIcon(Context context, String path) {
        try (InputStream in = context.getAssets().open(path)) {
            return BitmapFactory.decodeStream(in);
        } catch (Throwable t) {
            return null;
        }
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    private static void toast(Context context, String text) {
        try {
            Toast.makeText(context, text, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
            // Nothing else to tell the user with.
        }
    }

    /** A dark circle with a glyph. Uses the bundled artwork when there is some. */
    private static final class GlyphButton extends View {
        private final int kind;
        private final Bitmap icon;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glyph = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();

        GlyphButton(Context context, int kind, Bitmap icon) {
            super(context);
            this.kind = kind;
            this.icon = icon;
            fill.setColor(FILL);
            ring.setStyle(Paint.Style.STROKE);
            ring.setColor(RING);
            ring.setStrokeWidth(dp(context, 1));
            glyph.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            glyph.setTextAlign(Paint.Align.CENTER);
            setClickable(true);
        }

        @Override
        protected void drawableStateChanged() {
            super.drawableStateChanged();
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float alpha = isPressed() ? 0.65f : 1f;
            fill.setAlpha(Math.round(255 * alpha));
            canvas.drawCircle(w / 2f, h / 2f, w / 2f - ring.getStrokeWidth(), fill);
            canvas.drawCircle(w / 2f, h / 2f, w / 2f - ring.getStrokeWidth(), ring);

            if (icon != null) {
                float pad = w * 0.2f;
                box.set(pad, pad, w - pad, h - pad);
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
                p.setAlpha(Math.round(255 * alpha));
                canvas.drawBitmap(icon, null, box, p);
                if (kind == KIND_COLOR) drawBar(canvas, w, h, alpha);
                return;
            }

            if (kind == KIND_EMOJI) {
                String chosen = NoteStyleOverride.chosenEmoji();
                glyph.setShader(null);
                glyph.setColor(0xFFFFFFFF);
                glyph.setAlpha(Math.round(255 * alpha));
                glyph.setTextSize(w * 0.5f);
                float emojiBaseline = h / 2f - (glyph.descent() + glyph.ascent()) / 2f;
                canvas.drawText(chosen.isEmpty() ? "\uD83D\uDE42" : chosen, w / 2f, emojiBaseline, glyph);
                return;
            }

            Shader shader = new LinearGradient(0, 0, w, h, GRADIENT_FROM, GRADIENT_TO, Shader.TileMode.CLAMP);
            glyph.setShader(shader);
            glyph.setAlpha(Math.round(255 * alpha));
            boolean colorButton = kind == KIND_COLOR;
            glyph.setTextSize(w * (colorButton ? 0.5f : 0.42f));
            float baseline = h / 2f - (glyph.descent() + glyph.ascent()) / 2f;
            canvas.drawText(colorButton ? "A" : "Aa", w / 2f, baseline - (colorButton ? h * 0.05f : 0f), glyph);
            if (colorButton) drawBar(canvas, w, h, alpha);
        }

        /** The chosen text color under the glyph, or the gradient when nothing is chosen. */
        private void drawBar(Canvas canvas, float w, float h, float alpha) {
            long chosen = NoteStyleOverride.chosenColor();
            if (chosen == 0L) {
                bar.setShader(new LinearGradient(0, 0, w, 0, GRADIENT_FROM, GRADIENT_TO, Shader.TileMode.CLAMP));
            } else {
                bar.setShader(null);
                bar.setColor((int) chosen);
            }
            bar.setAlpha(Math.round(255 * alpha));
            float barW = w * 0.46f;
            float top = h * 0.72f;
            box.set((w - barW) / 2f, top, (w + barW) / 2f, top + h * 0.08f);
            canvas.drawRoundRect(box, h * 0.04f, h * 0.04f, bar);
        }
    }
}
