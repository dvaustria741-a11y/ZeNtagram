package com.feurstagram.extension;

import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Hides Instagram views by resource name while a setting is on, in every window the app opens.
 * Unlike the older hiders this never sets a view back to visible: Instagram hides some of these
 * views itself, so only GONE is ever written. Turning a setting off takes effect when the screen
 * is built again.
 *
 * <p>The resource names come from HushGram (https://github.com/SysAdminDoc/HushGram, GPL-3.0),
 * which lists them for Instagram 457.0.0.55.73. They are not confirmed here on a device. A name
 * that does not resolve in the running build is skipped and its setting does nothing.
 */
final class ViewHiding {

    /** A setting key and the resource names it hides. */
    static final class Rule {
        final String key;
        final String[] names;

        Rule(String key, String... names) {
            this.key = key;
            this.names = names;
        }
    }

    static final Rule[] RULES = {
        // The Followers and Following buttons on a profile, number over label.
        new Rule("hide_profile_follow_buttons",
                "profile_header_followers_stacked_familiar", "profile_header_following_stacked_familiar"),
        // Just the numbers, for people who keep the buttons.
        new Rule("hide_profile_follow_counts",
                "profile_header_familiar_followers_value", "profile_header_familiar_following_value"),
        new Rule("hide_comment_gifs", "layout_comment_thread_animated_image_picker_button"),
        new Rule("hide_comment_emoji_row",
                "comment_emoji_picker_v1_parent", "comment_emoji_picker_v1_emoji_container"),
        new Rule("hide_comment_search_prompt", "layout_meta_ai_scrollable_component"),
        new Rule("hide_comment_gift", "comment_composer_appreciation_gift_button"),
        new Rule("hide_post_captions", "media_caption_component"),
        new Rule("hide_reel_captions", "clips_caption_component"),
    };

    private static final Map<String, Integer> IDS = new HashMap<>();
    private static boolean installed;

    private ViewHiding() {}

    /** Start watching every window; idempotent. */
    static synchronized void install() {
        if (installed) return;
        installed = true;
        Windows.add(ViewHiding::watch);
    }

    private static void watch(View root) {
        if (root == null) return;
        ViewTreeObserver observer = root.getViewTreeObserver();
        if (observer == null || !observer.isAlive()) return;
        observer.addOnGlobalLayoutListener(() -> {
            try {
                sweep(root);
            } catch (Throwable ignored) {
                // a failed sweep leaves the screen as Instagram built it
            }
        });
    }

    /** Resource ids of the names whose setting is on right now. Empty when nothing is on. */
    private static Map<Integer, Boolean> activeIds(View root) {
        Map<Integer, Boolean> active = null;
        for (Rule rule : RULES) {
            if (!Config.getBlocked(rule.key, false)) continue;
            for (String name : rule.names) {
                int id = idOf(root, name);
                if (id == View.NO_ID) continue;
                if (active == null) active = new HashMap<>();
                active.put(id, Boolean.TRUE);
            }
        }
        return active;
    }

    private static int idOf(View root, String name) {
        Integer cached = IDS.get(name);
        if (cached != null) return cached;
        int id = Hiders.resolveId(root.getContext(), name);
        int stored = id == 0 ? View.NO_ID : id;
        IDS.put(name, stored);
        return stored;
    }

    /** Walks the window's views and hides every one whose id is wanted gone. */
    private static void sweep(View root) {
        Map<Integer, Boolean> active = activeIds(root);
        if (active == null) return;
        ArrayDeque<View> pending = new ArrayDeque<>();
        pending.add(root);
        while (!pending.isEmpty()) {
            View view = pending.poll();
            if (active.containsKey(view.getId())) {
                if (view.getVisibility() != View.GONE) view.setVisibility(View.GONE);
                continue;
            }
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) pending.add(group.getChildAt(i));
            }
        }
    }

    /** Rules for the settings screen: key, label, description. */
    static List<String[]> rows() {
        List<String[]> rows = new ArrayList<>();
        rows.add(new String[] {"hide_profile_follow_buttons", "Followers and Following buttons",
                "Take the Followers and Following buttons off the top of profiles."});
        rows.add(new String[] {"hide_profile_follow_counts", "Followers and Following numbers",
                "Hide only the numbers on those buttons."});
        rows.add(new String[] {"hide_comment_gifs", "GIF button in comments",
                "Hide the GIF button next to the comment box."});
        rows.add(new String[] {"hide_comment_emoji_row", "Emoji row in comments",
                "Hide the row of quick emoji above the comment box."});
        rows.add(new String[] {"hide_comment_search_prompt", "Search prompt in comments",
                "Hide the Meta AI search prompt at the top of comments."});
        rows.add(new String[] {"hide_comment_gift", "Gift button in comments",
                "Hide the gift button in the comment box."});
        rows.add(new String[] {"hide_post_captions", "Captions on posts",
                "Hide the caption under feed posts."});
        rows.add(new String[] {"hide_reel_captions", "Captions on Reels",
                "Hide the caption on Reels."});
        return rows;
    }
}
