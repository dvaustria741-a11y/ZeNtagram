package com.feurstagram.extension;

import android.app.Dialog;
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
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Single-choice list in the look of Instagram's dark dialogs: rounded card, centered bold title,
 * label on the left and a white radio on the right of each row, a Cancel row at the bottom.
 * Colors come from the palette Settings already uses.
 */
final class NoteMusicDialog {

    interface OnPick {
        void onPick(int index);
    }

    private static final int RIPPLE = 0x1FFFFFFF;
    private static final int DIVIDER = 0x1FFFFFFF;

    private NoteMusicDialog() {}

    static void show(Context context, String title, String[] labels, int checked, OnPick listener) {
        show(context, title, labels, null, checked, listener);
    }

    /** [faces], when not null, gives each row's label its own typeface; entries may be null. */
    static void show(Context context, String title, String[] labels, Typeface[] faces, int checked,
            OnPick listener) {
        final Dialog dialog = new Dialog(context);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        DisplayMetrics metrics = context.getResources().getDisplayMetrics();

        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable background = new GradientDrawable();
        background.setColor(Settings.SURFACE_CONTAINER_HIGH);
        background.setCornerRadius(dp(context, 16));
        card.setBackground(background);
        card.setClipToOutline(true);

        TextView heading = new TextView(context);
        heading.setText(title);
        heading.setTextColor(Settings.ON_SURFACE);
        heading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        heading.setGravity(Gravity.CENTER);
        heading.setPadding(dp(context, 24), dp(context, 22), dp(context, 24), dp(context, 10));
        card.addView(heading, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout list = new LinearLayout(context);
        list.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            Typeface face = faces != null && i < faces.length ? faces[i] : null;
            list.addView(row(context, labels[i], face, i == checked, v -> {
                dialog.dismiss();
                listener.onPick(index);
            }), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        final int maxListHeight = (int) (metrics.heightPixels * 0.6f);
        ScrollView scroll = new ScrollView(context) {
            @Override
            protected void onMeasure(int widthSpec, int heightSpec) {
                super.onMeasure(widthSpec, View.MeasureSpec.makeMeasureSpec(maxListHeight, View.MeasureSpec.AT_MOST));
            }
        };
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(list);
        card.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View divider = new View(context);
        divider.setBackgroundColor(DIVIDER);
        card.addView(divider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        TextView cancel = new TextView(context);
        cancel.setText("Cancel");
        cancel.setTextColor(Settings.ON_SURFACE);
        cancel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        cancel.setTypeface(Typeface.DEFAULT_BOLD);
        cancel.setGravity(Gravity.CENTER);
        cancel.setMinimumHeight(dp(context, 54));
        cancel.setBackground(ripple());
        cancel.setOnClickListener(v -> dialog.dismiss());
        card.addView(cancel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        dialog.setContentView(card);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int width = Math.min(metrics.widthPixels - 2 * dp(context, 24), dp(context, 340));
            window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
            window.setDimAmount(0.6f);
        }
        dialog.show();
    }

    private static View row(Context context, String label, Typeface face, boolean checked,
            View.OnClickListener onClick) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(context, 56));
        row.setPadding(dp(context, 24), 0, dp(context, 16), 0);
        row.setBackground(ripple());
        row.setClickable(true);
        row.setOnClickListener(onClick);

        TextView text = new TextView(context);
        text.setText(label);
        text.setTextColor(Settings.ON_SURFACE);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        if (face != null) text.setTypeface(face);
        row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        RadioButton mark = new RadioButton(context);
        mark.setClickable(false);
        mark.setFocusable(false);
        mark.setChecked(checked);
        mark.setButtonTintList(new ColorStateList(
                new int[][] {{android.R.attr.state_checked}, {}},
                new int[] {Settings.PRIMARY, Settings.OUTLINE}));
        row.addView(mark, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private static RippleDrawable ripple() {
        return new RippleDrawable(ColorStateList.valueOf(RIPPLE), null, new ColorDrawable(Color.WHITE));
    }

    private static int dp(Context context, int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics()));
    }
}
