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
 * A "View" button on the note viewer sheet that opens the local list from {@link CloseFriendsOf}.
 * It sits next to the account's name when that name is found, else above the bubble. It is green
 * when the account named in the sheet is in the list and grey when it is not (or not found), so a
 * grey button on a note with the green star means that account was never recorded.
 *
 * <p>The note viewer sheet on this build is a Compose screen, so it has no bubble view and no text
 * views to read: the patch calls {@link #onViewer} with its ComposeView, and the button is added to
 * the ComposeView's parent at the top right of it (no account name is available there, so it is
 * always green and only opens the list). The position is a guess from one screenshot, not read from
 * the layout.
 *
 * <p>The patch also calls {@link #onBubble} from NoteBubbleView.onAttachedToWindow. A bubble is the
 * viewer sheet's when its nearest ancestor holding a heart emitter or a "Reply to" field holds
 * exactly one bubble: the Notes tray has many bubbles and neither. These are guesses about the
 * layout, not facts read from it: if no button shows on the sheet, this detection failed. Main
 * thread only.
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
    private static final int GREY = 0xFF8E8E93;

    private static final String VIEWER_TAG = "feurstagram_close_friends_view_sheet";
    private static final int VIEWER_SHEET_MAX_PERCENT = 85;
    private static final int VIEWER_SHEET_TOP_DP = 8;
    private static final int VIEWER_FULL_TOP_DP = 56;

    private static final Map<View, State> STATES = new WeakHashMap<>();
    private static final Map<View, ViewerState> VIEWERS = new WeakHashMap<>();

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

    private static final class ViewerState {
        final View viewer;
        ViewGroup host;
        TextView button;
        ViewTreeObserver.OnGlobalLayoutListener listener;

        ViewerState(View viewer) {
            this.viewer = viewer;
        }
    }

    /** Called with the ComposeView of the note viewer sheet when it is created. Never throws. */
    public static void onViewer(View viewer) {
        try {
            if (viewer == null) return;
            viewer.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(View v) {
                    v.post(() -> installViewer(v));
                }

                @Override
                public void onViewDetachedFromWindow(View v) {
                    releaseViewer(v);
                }
            });
            if (viewer.isAttachedToWindow()) viewer.post(() -> installViewer(viewer));
        } catch (Throwable ignored) {
            // The sheet works the same without the button.
        }
    }

    private static void installViewer(View viewer) {
        try {
            if (!viewer.isAttachedToWindow() || VIEWERS.containsKey(viewer)) return;
            ViewGroup host = hostFor(viewer);
            if (host == null) return;
            ViewerState state = new ViewerState(viewer);
            state.host = host;
            for (int i = 0; i < host.getChildCount(); i++) {
                View child = host.getChildAt(i);
                if (VIEWER_TAG.equals(child.getTag()) && child instanceof TextView) {
                    state.button = (TextView) child;
                }
            }
            VIEWERS.put(viewer, state);
            state.listener = () -> refreshViewer(state);
            host.getViewTreeObserver().addOnGlobalLayoutListener(state.listener);
            refreshViewer(state);
        } catch (Throwable ignored) {
            // Leave the sheet alone.
        }
    }

    private static void releaseViewer(View viewer) {
        try {
            ViewerState state = VIEWERS.remove(viewer);
            if (state == null) return;
            ViewTreeObserver observer = state.host.getViewTreeObserver();
            if (state.listener != null && observer.isAlive()) {
                observer.removeOnGlobalLayoutListener(state.listener);
            }
            // Hidden, not removed: this runs inside the host's own detach loop.
            if (state.button != null) state.button.setVisibility(View.GONE);
        } catch (Throwable ignored) {
            // The sheet is going away.
        }
    }

    private static void refreshViewer(ViewerState state) {
        try {
            View viewer = state.viewer;
            if (!viewer.isShown() || viewer.getWidth() == 0 || viewer.getHeight() == 0) {
                if (state.button != null) state.button.setVisibility(View.GONE);
                return;
            }
            Context context = viewer.getContext();
            if (state.button == null || state.button.getParent() != state.host) {
                state.button = makeButton(context);
                state.button.setTag(VIEWER_TAG);
                state.button.setId(View.generateViewId());
                state.host.addView(state.button, new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, dp(context, HEIGHT_DP)));
            }
            state.button.setVisibility(View.VISIBLE);
            paint(state.button, context, true);
            placeViewer(state.host, viewer, state.button, context);
        } catch (Throwable ignored) {
            // Keep the last state.
        }
    }

    /**
     * Top right of the ComposeView. When it is about the size of the sheet its top is the sheet's
     * top, so the button sits in the handle row; when it fills the host the sheet's top is unknown,
     * so the button sits below the status bar instead. Both offsets are untuned.
     */
    private static void placeViewer(ViewGroup host, View viewer, TextView button, Context context) {
        int[] v = new int[2];
        int[] o = new int[2];
        viewer.getLocationInWindow(v);
        host.getLocationInWindow(o);
        boolean sheetSized = viewer.getHeight() * 100 <= host.getHeight() * VIEWER_SHEET_MAX_PERCENT;
        int width = button.getWidth() > 0 ? button.getWidth() : dp(context, 52);
        int left = CloseFriendsNames.alignRight(v[0] - o[0] + viewer.getWidth(), width, host.getWidth(),
                dp(context, MARGIN_DP));
        int top = v[1] - o[1] + dp(context, sheetSized ? VIEWER_SHEET_TOP_DP : VIEWER_FULL_TOP_DP);
        button.setTranslationX(left - button.getLeft());
        button.setTranslationY(top - button.getTop());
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
            ViewTreeObserver observer = state.root.getViewTreeObserver();
            if (state.listener != null && observer.isAlive()) {
                observer.removeOnGlobalLayoutListener(state.listener);
            }
            // The button is not removed here: this runs inside the host's own detach loop.
            state.button = null;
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

    /** The nearest ancestor with a heart emitter or a "Reply to" field that holds only this bubble, else null. */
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

    /** {bubbles, markers} below {@code root}, within the node limit; a marker is an emitter or a reply field. */
    private static int[] count(ViewGroup root) {
        int[] counts = new int[2];
        ArrayDeque<View> queue = new ArrayDeque<>();
        queue.add(root);
        int seen = 0;
        while (!queue.isEmpty() && seen++ < NODE_LIMIT) {
            View view = queue.poll();
            String name = view.getClass().getSimpleName();
            if (name.equals(BUBBLE_CLASS)) counts[0]++;
            else if (name.equals(EMITTER_CLASS) || isReplyField(view)) counts[1]++;
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) queue.add(group.getChildAt(i));
            }
        }
        return counts;
    }

    private static boolean isReplyField(View view) {
        if (!(view instanceof TextView)) return false;
        CharSequence hint = ((TextView) view).getHint();
        return hint != null && hint.toString().toLowerCase(java.util.Locale.ROOT).contains("reply to");
    }

    /**
     * The visible text just above the bubble, outside it: the header row when its name was not
     * matched. Null when nothing sits above the bubble.
     */
    private static TextView headerAbove(View root, View bubble) {
        int[] b = new int[2];
        bubble.getLocationInWindow(b);
        TextView best = null;
        int bestBottom = Integer.MIN_VALUE;
        ArrayDeque<View> queue = new ArrayDeque<>();
        queue.add(root);
        int seen = 0;
        int[] t = new int[2];
        while (!queue.isEmpty() && seen++ < NODE_LIMIT) {
            View view = queue.poll();
            if (view == bubble) continue;
            if (view instanceof TextView && !(view instanceof android.widget.EditText) && view.isShown()
                    && view.getWidth() > 0 && ((TextView) view).getText().length() > 0) {
                view.getLocationInWindow(t);
                int bottom = t[1] + view.getHeight();
                if (bottom <= b[1] && bottom > bestBottom) {
                    bestBottom = bottom;
                    best = (TextView) view;
                }
            }
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) queue.add(group.getChildAt(i));
            }
        }
        return best;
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
            if (!state.bubble.isShown() || state.bubble.getWidth() == 0) {
                if (state.button != null) state.button.setVisibility(View.GONE);
                return;
            }
            TextView named = state.names.isEmpty() ? null : findHeader(state.root, state.bubble, state.names);
            TextView header = named != null ? named : headerAbove(state.root, state.bubble);
            View anchor = header != null ? header : state.bubble;
            ViewGroup host = hostFor(anchor);
            if (host == null) return;
            Context context = anchor.getContext();
            if (state.button == null || state.button.getParent() != host) {
                removeButton(state);
                state.button = makeButton(context);
                state.button.setId(View.generateViewId());
                host.addView(state.button, new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, dp(context, HEIGHT_DP)));
            }
            state.button.setVisibility(View.VISIBLE);
            paint(state.button, context, named != null);
            if (header != null) place(host, header, state.button, context);
            else placeAbove(host, state.bubble, state.button, context);
        } catch (Throwable ignored) {
            // Keep the last state.
        }
    }

    private static void paint(TextView button, Context context, boolean inList) {
        int color = inList ? GREEN : GREY;
        button.setTextColor(color);
        if (button.getBackground() instanceof GradientDrawable) {
            ((GradientDrawable) button.getBackground()).setStroke(dp(context, 1), color);
        }
    }

    /** No name was found: the button sits over the bubble's top right corner, inside the host. */
    private static void placeAbove(ViewGroup host, View bubble, TextView button, Context context) {
        int[] b = new int[2];
        int[] o = new int[2];
        bubble.getLocationInWindow(b);
        host.getLocationInWindow(o);
        int width = button.getWidth() > 0 ? button.getWidth() : dp(context, 52);
        int left = CloseFriendsNames.alignRight(b[0] - o[0] + bubble.getWidth(), width, host.getWidth(),
                dp(context, MARGIN_DP));
        int top = Math.max(0, b[1] - o[1] - dp(context, HEIGHT_DP) - dp(context, 4));
        button.setTranslationX(left - button.getLeft());
        button.setTranslationY(top - button.getTop());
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
