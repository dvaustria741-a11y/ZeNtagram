package com.feurstagram.extension;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;

import com.google.android.material.bottomsheet.BottomSheetDialog;

/**
 * NoteExpiryOverride
 *
 * Two responsibilities:
 *   1. injectDurationButton() — called by NoteExpiryPatch at screen-inflate
 *      time; adds the ⏱ button next to the existing font + color buttons.
 *   2. getExpireAt()          — called by NoteExpiryPatch at POST-build time;
 *      returns the unix timestamp (seconds) the user selected, or 0 to omit
 *      the field and let the server default to 24h.
 *
 * Duration options:
 *   DURATION_DEFAULT   =      0  → omit expire_at (server default, 24h)
 *   DURATION_42H       = 151200  → 42 hours in seconds
 *   DURATION_72H       = 259200  → 72 hours in seconds
 *   DURATION_NO_EXPIRE =     -1  → send expire_at = FAR_FUTURE_UNIX (year 2286)
 *
 * Unknown / to verify on-device:
 *   - Whether the server accepts expire_at at all; if it 400s, the field is
 *     server-enforced and this feature needs a client-side re-post scheduler.
 *   - Whether expire_at is in seconds or milliseconds (probe both).
 *   - Whether "no expiry" (FAR_FUTURE_UNIX) is clamped server-side.
 *   Document the raw server response body in both failure cases.
 */
public final class NoteExpiryOverride {

    // ── Constants ─────────────────────────────────────────────────────────────

    private static final String PREFS_NAME       = "zentagram_note_expiry";
    private static final String KEY_DURATION     = "note_duration_seconds";

    private static final long DURATION_DEFAULT   = 0L;        // omit field
    private static final long DURATION_42H       = 151_200L;  // 42 h
    private static final long DURATION_72H       = 259_200L;  // 72 h
    private static final long FAR_FUTURE_UNIX    = 9_999_999_999L; // ~year 2286

    // ── State ─────────────────────────────────────────────────────────────────

    private static SharedPreferences prefs = null;

    private static SharedPreferences getPrefs(@NonNull Context ctx) {
        if (prefs == null) {
            prefs = ctx.getApplicationContext()
                       .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        }
        return prefs;
    }

    // ── Public API ────────────────────────────────────────────────────────────

    /**
     * Returns the expire_at unix timestamp to send in the POST body.
     *   0  → caller should omit the field entirely
     *  >0  → caller sends as expire_at = <value>
     *
     * Called from Smali injected by NoteExpiryPatch into the request builder.
     * Context is unavailable here — reads from cached prefs.
     */
    public static long getExpireAt() {
        if (prefs == null) return DURATION_DEFAULT;

        long stored = prefs.getLong(KEY_DURATION, DURATION_DEFAULT);

        if (stored == DURATION_DEFAULT) {
            return 0L; // omit — server handles 24h default
        }
        if (stored == -1L) {
            return FAR_FUTURE_UNIX;
        }
        // Compute absolute unix timestamp = now + stored offset
        return (System.currentTimeMillis() / 1000L) + stored;
    }

    /**
     * Inflates and attaches the ⏱ duration button into the ViewGroup that
     * already holds the font (A) and color (palette) buttons.
     *
     * Called from Smali injected by NoteExpiryPatch into onCreate/onViewCreated.
     *
     * @param ctx        Activity or Fragment context
     * @param parent     The ViewGroup holding the existing style buttons
     */
    public static void injectDurationButton(
            @NonNull Context ctx,
            @NonNull ViewGroup parent
    ) {
        // ⏱ button — matches the visual weight of the existing icon buttons
        ImageButton btn = new ImageButton(ctx);
        btn.setContentDescription("Note duration");

        // Size: match siblings — 40dp x 40dp
        int dp40 = dpToPx(ctx, 40);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp40, dp40);
        lp.setMarginStart(dpToPx(ctx, 8));
        btn.setLayoutParams(lp);
        btn.setBackgroundResource(android.R.color.transparent);

        // Icon: system clock drawable — replace with a custom asset once
        // NoteStyleIconsPatch approach is applied for note_expiry.png
        btn.setImageResource(android.R.drawable.ic_menu_recent_history);

        btn.setOnClickListener(v -> showDurationSheet(ctx));

        parent.addView(btn);
    }

    // ── Bottom sheet ──────────────────────────────────────────────────────────

    private static void showDurationSheet(@NonNull Context ctx) {
        BottomSheetDialog sheet = new BottomSheetDialog(ctx);

        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        int p16 = dpToPx(ctx, 16);
        root.setPadding(p16, p16, p16, p16);

        TextView title = new TextView(ctx);
        title.setText("Note duration");
        title.setTextSize(16f);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, 0, 0, dpToPx(ctx, 12));
        root.addView(title);

        RadioGroup group = new RadioGroup(ctx);
        group.setOrientation(RadioGroup.VERTICAL);

        long currentDuration = prefs != null
                ? prefs.getLong(KEY_DURATION, DURATION_DEFAULT)
                : DURATION_DEFAULT;

        // Options: label → stored value
        long[] values = {
                DURATION_DEFAULT,
                DURATION_42H,
                DURATION_72H,
                -1L   // no expiry sentinel
        };
        String[] labels = {
                "24 hours (default)",
                "42 hours",
                "72 hours",
                "No expiry ★"
        };

        for (int i = 0; i < labels.length; i++) {
            RadioButton rb = new RadioButton(ctx);
            rb.setText(labels[i]);
            rb.setId(i);
            rb.setTag(values[i]);
            if (values[i] == currentDuration) rb.setChecked(true);
            group.addView(rb);
        }

        group.setOnCheckedChangeListener((g, checkedId) -> {
            RadioButton selected = g.findViewById(checkedId);
            if (selected == null) return;
            long val = (long) selected.getTag();
            getPrefs(ctx).edit().putLong(KEY_DURATION, val).apply();
            sheet.dismiss();
        });

        root.addView(group);
        sheet.setContentView(root);
        sheet.show();
    }

    // ── Utility ───────────────────────────────────────────────────────────────

    private static int dpToPx(@NonNull Context ctx, int dp) {
        float density = ctx.getResources().getDisplayMetrics().density;
        return Math.round(dp * density);
    }

    private NoteExpiryOverride() {}
}
