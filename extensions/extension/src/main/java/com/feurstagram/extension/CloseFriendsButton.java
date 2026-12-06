package com.feurstagram.extension;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayDeque;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * A "View" button on the note viewer sheet, next to the account's name, that opens the local list
 * from {@link CloseFriendsOf}. It appears only when the account named in the sheet is in that list.
 *
 * <p>The patch calls {@link #onBubble} from NoteBubbleView.onAttachedToWindow. A bubble is the
 * viewer sheet's when its nearest ancestor holding a heart emitter holds exactly one bubble: the
 * Notes tray has many bubbles and no emitter. The account name is the first word of any text in
 * that sheet, outside the bubble, that is a username in the list. Both are guesses about the
 * layout, not facts read from it: check them on the phone. Main thread only.
 */
public final class CloseFriendsButton {

    private static final String BUBBLE_CLASS = "NoteBubbleView";
    private static final String EMITTER_CLASS = "IconEmitterView";
    private static final String TAG = "feurstagram_close_friends_view";
    private static final int CLIMB_LIMIT = 14;
    private static final int EXTRA_LEVELS = 3;
    private static final int NODE_LIMIT = 800;
    private static final int HEIGHT_DP = 26;
    private static final int GAP_DP = 8;
    private static final int MARGIN_DP = 8;
    private static final int GREEN = 0xFF2ECC71;

    private static final Map<View, State> STATES = new WeakHashMap<>();

    private CloseFriendsButton() {}

    private static final class State {
        final View bubble;
        View root;
        TextView button;
        ViewTreeObserver.OnGlobalLayoutListener listener;
        int revision = -1;
        Set<String> names;

        State(View bubble) {
            this.bubble = bubble;
        }
    }

    /** Called with every NoteBubbleView that attaches to a window. Never throws. */
    public static void onBubble(View bubble) {
        try {
            if (bubble == null) return;
            bubble.post(() -> install(bubble));
        } catch (Throwable ignored) {
            // The Notes screens work the same without the button.
        }
    }

    private static void install(View bubble) {
        try {
            if (!bubble.isAttachedToWindow() || STATES.containsKey(bubble)) return;
            View root = sheetRootOf(bubble);
            if (root == null) return;
            State state = new State(bubble);
            state.root = root;
            STATES.put(bubble, state);
            state.listener = () -> refresh(state);
            root.getViewTreeObserver().addOnGlobalLayoutListener(state.listener);
            bubble.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(View v) {}

                @Override
                public void onViewDetachedFromWindow(View v) {
                    release(state);
                }
            });
            refresh(state);
        } catch (Throwable ignored) {
            // Leave the sheet alone.
        }
    }

    private static void release(State state) {
        try {
            STATES.remove(state.bubble);
            if (state.listener != null) {
                state.root.getViewTreeObserver().removeOnGlobalLayoutListener(state.listener);
            }
            removeButton(state);
        } catch (Throwable ignored) {
            // The sheet is going away.
        }
    }

    private static void removeButton(State state) {
        if (state.button != null && state.button.getParent() instanceof ViewGroup) {
            ((ViewGroup) state.button.getParent()).removeView(state.button);
        }
        state.button = null;
    }

    // --- Finding the sheet --------------------------------------------------------------

    /** The nearest ancestor with a heart emitter that holds only this bubble, else null. */
    private static View sheetRootOf(View bubble) {
        ViewParent parent = bubble.getParent();
        for (int level = 0; level < CLIMB_LIMIT && parent instanceof ViewGroup; level++) {
            ViewGroup group = (ViewGroup) parent;
            int[] counts = count(group);
            if (counts[1] > 0) return counts[0] == 1 ? group : null;
            parent = group.getParent();
        }
        return null;
    }

    /** {bubbles, emitters} below {@code root}, within the node limit. */
    private static int[] count(ViewGroup root) {
        int[] counts = new int[2];
        ArrayDeque<View> queue = new ArrayDeque<>();
        queue.add(root);
        int seen = 0;
        while (!queue.isEmpty() && seen++ < NODE_LIMIT) {
            View view = queue.poll();
            String name = view.getClass().getSimpleName();
            if (name.equals(BUBBLE_CLASS)) counts[0]++;
            else if (name.equals(EMITTER_CLASS)) counts[1]++;
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) queue.add(group.getChildAt(i));
            }
        }
        return counts;
    }

    /** The first text in the sheet, outside the bubble, whose words include a name from the list. */
    private static TextView findHeader(View root, View bubble, Set<String> names) {
        ArrayDeque<View> queue = new ArrayDeque<>();
        queue.add(root);
        int seen = 0;
        while (!queue.isEmpty() && seen++ < NODE_LIMIT) {
            View view = queue.poll();
            if (view == bubble) continue;
            if (view instanceof TextView && view.isShown()
                    && CloseFriendsNames.match(((TextView) view).getText(), names) != null) {
                return (TextView) view;
            }
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) queue.add(group.getChildAt(i));
            }
        }
        return null;
    }

    // --- Showing and placing the button ---------------------------------------------------

    private static void refresh(State state) {
        try {
            int revision = CloseFriendsOf.revision();
            if (state.names == null || state.revision != revision) {
                state.names = CloseFriendsOf.currentNames();
                state.revision = revision;
            }
            TextView header = state.names.isEmpty() ? null : findHeader(state.root, state.bubble, state.names);
            if (header == null || header.getWidth() == 0) {
                if (state.button != null) state.button.setVisibility(View.GONE);
                return;
            }
            ViewGroup host = hostFor(header);
            if (host == null) return;
            Context context = header.getContext();
            if (state.button == null || state.button.getParent() != host) {
                removeButton(state);
                state.button = makeButton(context);
                host.addView(state.button, new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, dp(context, HEIGHT_DP)));
            }
            state.button.setVisibility(View.VISIBLE);
            place(host, header, state.button, context);
        } catch (Throwable ignored) {
            // Keep the last state.
        }
    }

    private static void place(ViewGroup host, TextView header, TextView button, Context context) {
        int[] h = new int[2];
        int[] o = new int[2];
        header.getLocationInWindow(h);
        host.getLocationInWindow(o);
        int centerY = h[1] - o[1] + header.getHeight() / 2;
        int rowRight = h[0] - o[0] + header.getWidth();

        // Anything shown on the same row to the right of the name (the green star) stays clear.
        if (header.getParent() instanceof ViewGroup) {
            ViewGroup row = (ViewGroup) header.getParent();
            int[] c = new int[2];
            for (int i = 0; i < row.getChildCount(); i++) {
                View child = row.getChildAt(i);
                if (child == header || child == button || !child.isShown() || child.getWidth() == 0) continue;
                child.getLocationInWindow(c);
                int top = c[1] - o[1];
                int left = c[0] - o[0];
                boolean sameRow = top <= centerY && centerY <= top + child.getHeight();
                if (sameRow && left >= h[0] - o[0]) rowRight = Math.max(rowRight, left + child.getWidth());
            }
        }

        int width = button.getWidth() > 0 ? button.getWidth() : dp(context, 52);
        int left = CloseFriendsNames.buttonLeft(rowRight, dp(context, GAP_DP), width, host.getWidth(),
                dp(context, MARGIN_DP));
        int top = centerY - dp(context, HEIGHT_DP) / 2;
        button.setTranslationX(left - button.getLeft());
        button.setTranslationY(top - button.getTop());
    }

    /** The nearest ancestor that lets a child without constraints sit at its top left. */
    private static ViewGroup hostFor(View view) {
        ViewParent parent = view.getParent();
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

    private static TextView makeButton(Context context) {
        TextView button = new TextView(context);
        button.setTag(TAG);
        button.setText("View");
        button.setTextColor(GREEN);
        button.setTextSize(12f);
        button.setGravity(Gravity.CENTER);
        button.setSingleLine(true);
        button.setPadding(dp(context, 12), 0, dp(context, 12), 0);
        button.setContentDescription("View who has you in Close Friends");
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(Settings.SURFACE_CONTAINER_HIGH);
        pill.setCornerRadius(dp(context, HEIGHT_DP));
        pill.setStroke(dp(context, 1), GREEN);
        button.setBackground(pill);
        button.setClickable(true);
        button.setOnClickListener(v -> showList(v.getContext()));
        return button;
    }

    // --- The list ---------------------------------------------------------------------------

    private static void showList(Context context) {
        try {
            LinearLayout column = new LinearLayout(context);
            column.setOrientation(LinearLayout.VERTICAL);
            column.setPadding(dp(context, 16), dp(context, 8), dp(context, 16), dp(context, 16));
            CloseFriendsOf.build(context, column);
            ScrollView scroll = new ScrollView(context);
            scroll.setBackgroundColor(Settings.SURFACE);
            scroll.addView(column);
            new AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setView(scroll)
                    .setPositiveButton("Close", null)
                    .show();
        } catch (Throwable t) {
            try {
                Toast.makeText(context, "Could not open the list", Toast.LENGTH_SHORT).show();
            } catch (Throwable ignored) {
                // Nothing else to tell the user with.
            }
        }
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
