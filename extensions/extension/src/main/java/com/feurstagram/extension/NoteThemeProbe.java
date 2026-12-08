package com.feurstagram.extension;

import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Records the Notes themes the server defines, to find out what it would accept from us.
 *
 * The app builds a NoteCustomTheme for every note it shows and for the note you post. A plain
 * custom color has only a background hex. A theme the server defines can also carry a
 * customization id, an effect, a stroke color, an attribution or a list of gradient colors. This
 * probe keeps one line for each distinct such theme, newest first, and Settings shows them. Seeing
 * the real id, effect and list of a stock gradient theme is the input that is missing to test
 * whether a posted id makes other people see it. Lists this phone filled in are skipped.
 *
 * The probe only reads. It changes nothing in what is posted or drawn.
 */
public final class NoteThemeProbe {

    static final String KEY_LOG = "note_theme_probe";
    private static final int MAX_LINES = 40;
    private static final int MAX_CHARS = 16000;

    private static final AtomicLong PLAIN = new AtomicLong();
    private static String cached;

    private NoteThemeProbe() {}

    /**
     * Called at the start of the NoteCustomTheme constructor with its parameters in order:
     * activation type, effect activation type, font, attribution, number of uses, background hex,
     * custom emoji, customization id, secondary text hex, stroke hex, text hex, gradient hexes.
     * Never throws.
     */
    public static void record(Object activation, Object effect, Object font, Object attribution,
                              Object numUses, String background, String emoji, String id,
                              String secondary, String stroke, String text, List<?> list) {
        try {
            if (NoteBubbleColors.isMarked(list)) return;
            // Auto-map background hex to customization_id for combo colors.
            // Runs before the interesting() filter so plain-looking themes are caught too.
            NoteBubbleColors.recordComboId(background, id);
            String effectText = enumText(effect);
            if (!NoteThemeLine.interesting(id, effectText, stroke, attribution != null, list)) {
                PLAIN.incrementAndGet();
                return;
            }
            String line = NoteThemeLine.format(enumText(activation), effectText, enumText(font), background,
                    emoji, id, secondary, stroke, text, list, attribution != null,
                    numUses == null ? null : String.valueOf(numUses));
            synchronized (NoteThemeProbe.class) {
                String log = log();
                for (String old : log.split("\n")) {
                    if (old.equals(line)) return;
                }
                cached = NoteThemeLine.push(log, line, MAX_LINES, MAX_CHARS);
                Config.putString(KEY_LOG, cached);
            }
        } catch (Throwable ignored) {
            // The probe never gets in the way of the app.
        }
    }

    private static synchronized String log() {
        if (cached == null) {
            try {
                cached = Config.getString(KEY_LOG, "");
            } catch (Throwable t) {
                cached = "";
            }
        }
        return cached;
    }

    /** The second line of the Settings row. */
    static String label() {
        return NoteThemeLine.count(log()) + " server themes saved · plain themes seen this run: " + PLAIN.get();
    }

    /** An enum as "NAME/wire" when it holds a wire string different from its name, else "NAME". */
    private static String enumText(Object value) {
        if (!(value instanceof Enum)) return null;
        String name = ((Enum<?>) value).name();
        try {
            for (Field field : value.getClass().getDeclaredFields()) {
                if (field.getType() != String.class || Modifier.isStatic(field.getModifiers())) continue;
                field.setAccessible(true);
                Object wire = field.get(value);
                if (wire instanceof String && !wire.equals(name)) return name + "/" + wire;
            }
        } catch (Throwable ignored) {
            // The name alone is still useful.
        }
        return name;
    }

    // --- Dialog -------------------------------------------------------------------------

    static void show(Context context, Runnable changed) {
        final Dialog dialog = new Dialog(context);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        DisplayMetrics metrics = context.getResources().getDisplayMetrics();
        final String shown = log();

        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable background = new GradientDrawable();
        background.setColor(Settings.SURFACE_CONTAINER_HIGH);
        background.setCornerRadius(dp(context, 16));
        card.setBackground(background);
        card.setClipToOutline(true);

        TextView heading = new TextView(context);
        heading.setText("Note theme probe");
        heading.setTextColor(Settings.ON_SURFACE);
        heading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        heading.setGravity(Gravity.CENTER);
        heading.setPadding(dp(context, 24), dp(context, 22), dp(context, 24), dp(context, 8));
        card.addView(heading, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView body = new TextView(context);
        body.setText(shown.isEmpty()
                ? "Nothing yet. Open the Notes tray, look at notes with a themed bubble, then come back."
                : shown);
        body.setTextColor(Settings.ON_SURFACE);
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        body.setTypeface(Typeface.MONOSPACE);
        body.setTextIsSelectable(true);
        body.setPadding(dp(context, 20), dp(context, 4), dp(context, 20), dp(context, 12));

        final int maxHeight = (int) (metrics.heightPixels * 0.55f);
        ScrollView scroll = new ScrollView(context) {
            @Override
            protected void onMeasure(int widthSpec, int heightSpec) {
                super.onMeasure(widthSpec, View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST));
            }
        };
        scroll.addView(body);
        card.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View divider = new View(context);
        divider.setBackgroundColor(0x1FFFFFFF);
        card.addView(divider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        LinearLayout buttons = new LinearLayout(context);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.addView(button(context, "Copy", v -> {
            ClipboardManager clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard != null) {
                clipboard.setPrimaryClip(ClipData.newPlainText("note themes", shown));
                Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show();
            }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        buttons.addView(button(context, "Clear", v -> {
            synchronized (NoteThemeProbe.class) {
                cached = "";
                Config.putString(KEY_LOG, "");
            }
            dialog.dismiss();
            changed.run();
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        buttons.addView(button(context, "Close", v -> dialog.dismiss()),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(buttons, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        dialog.setContentView(card);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int width = Math.min(metrics.widthPixels - 2 * dp(context, 16), dp(context, 420));
            window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
            window.setDimAmount(0.6f);
        }
        dialog.show();
    }

    private static TextView button(Context context, String label, View.OnClickListener onClick) {
        TextView view = new TextView(context);
        view.setText(label);
        view.setTextColor(Settings.PRIMARY);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setGravity(Gravity.CENTER);
        view.setMinimumHeight(dp(context, 52));
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x1FFFFFFF), null, new ColorDrawable(Color.WHITE)));
        view.setOnClickListener(onClick);
        return view;
    }

    private static int dp(Context context, int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics()));
    }
}

