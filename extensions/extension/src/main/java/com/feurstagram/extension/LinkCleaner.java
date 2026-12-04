package com.feurstagram.extension;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;
import android.net.Uri;
import android.os.Bundle;
import android.util.Base64;

import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Takes Instagram's tracking keys out of its own links, offline. Ported from HushGram's
 * LinkCleaner (https://github.com/SysAdminDoc/HushGram, GPL-3.0), without its Sharing domain,
 * its status counters, its permalink parser hook and its in-app browser menu hook.
 *
 * <p>Only the query changes, and only by losing whole {@code key=value} pairs whose key is on the
 * list below, on an Instagram host. Everything else stays as it was written: the other pairs in
 * their order, how each value is encoded, the fragment, and links to any other site. A link that
 * carries no tracking key comes back as the same string.
 *
 * <p>The patch sends every clipboard copy, share sheet and share to one app through the stand-ins
 * below, which clean the Instagram links in the text on its way out. The activity-start stand-ins
 * also send a link opened from a bio straight to its page, not through Instagram's click tracker.
 * Nothing here goes online, and a failure anywhere passes the original through untouched.
 */
public final class LinkCleaner {

    private LinkCleaner() {}

    /*
     * igsh, igshid and igsi are the share-tracking keys HushGram reports Instagram 449 itself lists;
     * igsh ties a link back to the account that shared it. The utm_ keys label where a click came
     * from, fbclid is Meta's click id, and stkn is a newer per-share id the server adds. None of
     * them picks what a link opens: the path does.
     */
    private static final Set<String> TRACKING = keys("igsh", "igshid", "igsi", "stkn", "fbclid",
            "utm_source", "utm_medium", "utm_campaign", "utm_content", "utm_term", "utm_id");

    /*
     * Per HushGram, Instagram 450 adds one more per-share id under a rotating key: four random
     * lowercase letters, with a value that is base64 of a short lowercase id. No fixed list can
     * hold those keys, so isRotatingShareId matches the shape. Real four-letter keys stay.
     */
    private static final Set<String> REAL_FOUR_LETTER_KEYS = keys("next", "lang", "page", "from", "type",
            "mode", "text", "code", "name", "user", "view");

    /** The link shims a bio link opens through: they record the tap and forward to the page in "u". */
    private static final Set<String> SHIM_HOSTS = keys("l.instagram.com", "l.facebook.com", "l.alpha.facebook.com",
            "lm.alpha.facebook.com");

    private static final Set<String> MESSAGE_SCHEMES = keys("sms", "smsto", "mms", "mmsto");
    private static final String SMS_BODY = "sms_body";
    private static final int MAX_SHIMS = 4;
    private static final String[] INSTAGRAM_HOSTS = {"instagram.com", "instagr.am", "ig.me"};

    /** A web link in running text, stopping before trailing punctuation. */
    private static final Pattern WEB_LINK = Pattern.compile("(?i)https?://[^\\s<>\"']*[^\\s<>\"'.,!?;:]");

    public static boolean isEnabled() {
        try {
            return Config.getBlocked("sanitize_links", true);
        } catch (Throwable t) {
            return false;
        }
    }

    // ---- stand-ins the patch calls in place of framework methods ----

    /** Stands in for {@link ClipboardManager#setPrimaryClip}: the same clip with its Instagram links cleaned. */
    public static void setPrimaryClip(ClipboardManager manager, ClipData clip) {
        manager.setPrimaryClip(sanitizedClip(clip));
    }

    /** Stands in for {@link android.text.ClipboardManager#setText}, the older call a Copy link can make. */
    @SuppressWarnings("deprecation")
    public static void setText(android.text.ClipboardManager manager, CharSequence text) {
        manager.setText(sanitizedText(text));
    }

    /** Stands in for {@link ClipboardManager#setText}, the same way. */
    @SuppressWarnings("deprecation")
    public static void setText(ClipboardManager manager, CharSequence text) {
        manager.setText(sanitizedText(text));
    }

    /** Stands in for {@link Intent#createChooser(Intent, CharSequence)}, cleaning the shared text first. */
    public static Intent createChooser(Intent target, CharSequence title) {
        return Intent.createChooser(sanitizedShare(target), title);
    }

    /** Stands in for {@link Intent#createChooser(Intent, CharSequence, IntentSender)}. */
    public static Intent createChooser(Intent target, CharSequence title, IntentSender sender) {
        return Intent.createChooser(sanitizedShare(target), title, sender);
    }

    /**
     * Stands in for {@link Context#startActivity(Intent)}. A share sent straight to one app, and a
     * text message it opens, go with their Instagram links cleaned, and a page opened through a link
     * shim opens directly. Every other intent goes as it came.
     */
    public static void startActivity(Context context, Intent intent) {
        if (ExternalBrowser.open(context, intent)) return;
        context.startActivity(sanitizedStart(intent));
    }

    /** Stands in for {@link Context#startActivity(Intent, Bundle)}, the same way. */
    public static void startActivity(Context context, Intent intent, Bundle options) {
        if (ExternalBrowser.open(context, intent)) return;
        context.startActivity(sanitizedStart(intent), options);
    }

    // ---- intents, clips and text ----

    static Intent sanitizedStart(Intent intent) {
        if (intent == null || !isEnabled()) return intent;
        try {
            if (Intent.ACTION_SEND.equals(intent.getAction())) return sanitizedShare(intent);
            if (isMessage(intent)) return sanitizedMessage(intent);
            return unwrappedShim(intent);
        } catch (Throwable t) {
            return intent;
        }
    }

    private static boolean isMessage(Intent intent) {
        Uri data = intent.getData();
        String scheme = data == null ? null : data.getScheme();
        return scheme != null && MESSAGE_SCHEMES.contains(scheme.toLowerCase(Locale.ROOT));
    }

    static Intent sanitizedMessage(Intent intent) {
        try {
            CharSequence text = intent.getCharSequenceExtra(SMS_BODY);
            if (text == null) return intent;
            String cleaned = cleanText(text.toString());
            if (!cleaned.contentEquals(text)) intent.putExtra(SMS_BODY, cleaned);
        } catch (Throwable ignored) {
            // sent as it came
        }
        return intent;
    }

    /** [intent] with a link shim's address swapped for the page it forwards to, or as it came. */
    static Intent unwrappedShim(Intent intent) {
        try {
            Uri data = intent.getData();
            if (data == null || shimDestination(data) == null) return intent;
            intent.setDataAndType(unwrapShims(data), intent.getType());
        } catch (Throwable ignored) {
            // opened as it came
        }
        return intent;
    }

    static Uri unwrapShims(Uri uri) {
        Uri target = uri;
        for (int depth = 0; depth < MAX_SHIMS; depth++) {
            Uri inner = shimDestination(target);
            if (inner == null) break;
            target = inner;
        }
        return target;
    }

    private static Uri shimDestination(Uri uri) {
        if (uri.isOpaque() || !isWebScheme(uri.getScheme())) return null;
        String host = uri.getHost();
        if (host == null || !SHIM_HOSTS.contains(host.toLowerCase(Locale.ROOT))) return null;
        String wrapped = uri.getQueryParameter("u");
        if (wrapped == null) return null;
        Uri target = Uri.parse(wrapped);
        String targetHost = target.getHost();
        return isWebScheme(target.getScheme()) && targetHost != null && !targetHost.isEmpty() ? target : null;
    }

    private static boolean isWebScheme(String scheme) {
        return "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme);
    }

    static CharSequence sanitizedText(CharSequence text) {
        if (text == null || !isEnabled()) return text;
        try {
            String cleaned = cleanText(text.toString());
            return cleaned.contentEquals(text) ? text : cleaned;
        } catch (Throwable t) {
            return text;
        }
    }

    /** [clip] with the Instagram links in its text items and URI-only items cleaned, or [clip] itself. */
    static ClipData sanitizedClip(ClipData clip) {
        if (clip == null || !isEnabled()) return clip;
        try {
            int count = clip.getItemCount();
            List<ClipData.Item> items = new ArrayList<>(count);
            boolean changed = false;
            for (int i = 0; i < count; i++) {
                ClipData.Item item = clip.getItemAt(i);
                ClipData.Item cleaned = cleanedItem(item);
                items.add(cleaned != null ? cleaned : item);
                changed |= cleaned != null;
            }
            if (!changed || items.isEmpty()) return clip;
            ClipData copy = new ClipData(clip.getDescription(), items.get(0));
            for (int i = 1; i < items.size(); i++) copy.addItem(items.get(i));
            return copy;
        } catch (Throwable t) {
            return clip;
        }
    }

    /** A new item with [item]'s text or URI cleaned, or null when there is nothing to clean or it holds several kinds. */
    private static ClipData.Item cleanedItem(ClipData.Item item) {
        if (item.getIntent() != null || item.getHtmlText() != null) return null;
        CharSequence text = item.getText();
        Uri uri = item.getUri();
        if (text != null && uri == null) {
            String cleaned = cleanText(text.toString());
            return cleaned.contentEquals(text) ? null : new ClipData.Item(cleaned);
        }
        if (uri != null && text == null) {
            String link = uri.toString();
            String cleaned = clean(link);
            return cleaned.equals(link) ? null : new ClipData.Item(Uri.parse(cleaned));
        }
        return null;
    }

    static Intent sanitizedShare(Intent target) {
        if (target == null || !isEnabled()) return target;
        try {
            CharSequence text = target.getCharSequenceExtra(Intent.EXTRA_TEXT);
            if (text == null) return target;
            String cleaned = cleanText(text.toString());
            if (!cleaned.contentEquals(text)) target.putExtra(Intent.EXTRA_TEXT, cleaned);
        } catch (Throwable ignored) {
            // shared as it came
        }
        return target;
    }

    // ---- the cleaning itself: pure functions, checkable without the app ----

    /** [text] with every Instagram link in it cleaned. The rest of the text stays as it was. */
    static String cleanText(String text) {
        if (text.indexOf("://") < 0) return text;
        Matcher links = WEB_LINK.matcher(text);
        StringBuilder out = null;
        int last = 0;
        while (links.find()) {
            String link = links.group();
            String cleaned = clean(link);
            if (cleaned.equals(link)) continue;
            if (out == null) out = new StringBuilder(text.length());
            out.append(text, last, links.start()).append(cleaned);
            last = links.end();
        }
        if (out == null) return text;
        return out.append(text, last, text.length()).toString();
    }

    /** [url] without Meta's click id, fbclid, on any host, or itself when it has none or cannot be read. */
    static String withoutClickId(String url) {
        if (url == null) return null;
        try {
            return withoutKeys(url, pair -> keyOf(pair).equals("fbclid"), false);
        } catch (Throwable t) {
            return url;
        }
    }

    /** [url] without the tracking keys, or itself when it has none, is not an Instagram web link, or cannot be read. */
    public static String clean(String url) {
        if (url == null) return null;
        try {
            return withoutKeys(url, pair -> TRACKING.contains(keyOf(pair)) || isRotatingShareId(pair), true);
        } catch (Throwable t) {
            return url;
        }
    }

    /**
     * Whether [pair] is the rotating per-share id: a key of exactly four lowercase ASCII letters that
     * is not a real key, and a value that is base64 of 8 to 24 characters of [a-z0-9]. Both halves
     * have to fit, so anything else stays.
     */
    static boolean isRotatingShareId(String pair) {
        int equals = pair.indexOf('=');
        if (equals != 4) return false;
        for (int i = 0; i < 4; i++) {
            char c = pair.charAt(i);
            if (c < 'a' || c > 'z') return false;
        }
        if (REAL_FOUR_LETTER_KEYS.contains(pair.substring(0, 4))) return false;
        String value = percentDecoded(pair.substring(5));
        if (!value.matches("[A-Za-z0-9+/]{8,40}={0,2}")) return false;
        try {
            byte[] decoded = Base64.decode(value, Base64.DEFAULT);
            if (decoded.length < 8 || decoded.length > 24) return false;
            for (byte b : decoded) {
                if (!((b >= 'a' && b <= 'z') || (b >= '0' && b <= '9'))) return false;
            }
            return true;
        } catch (IllegalArgumentException notBase64) {
            return false;
        }
    }

    private static String percentDecoded(String value) {
        if (value.indexOf('%') < 0) return value;
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '%' && i + 2 < value.length() && Character.digit(value.charAt(i + 1), 16) >= 0
                    && Character.digit(value.charAt(i + 2), 16) >= 0) {
                out.append((char) Integer.parseInt(value.substring(i + 1, i + 3), 16));
                i += 2;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    /** [url] without the pairs [drop] picks, on an Instagram host alone when [instagramOnly]. */
    private static String withoutKeys(String url, Predicate<String> drop, boolean instagramOnly) {
        int colon = url.indexOf(':');
        if (colon <= 0) return url;
        String scheme = url.substring(0, colon).toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) return url;

        // The fragment starts at the first '#', and a '?' after it is part of the fragment.
        int fragment = url.indexOf('#');
        int end = fragment < 0 ? url.length() : fragment;
        int query = url.indexOf('?');
        if (query < 0 || query > end) return url;
        if (instagramOnly && !isInstagramHost(host(url, colon + 1, query))) return url;

        List<String> kept = new ArrayList<>();
        boolean removed = false;
        for (String pair : url.substring(query + 1, end).split("&", -1)) {
            if (drop.test(pair)) {
                removed = true;
            } else {
                kept.add(pair);
            }
        }
        if (!removed) return url;

        StringBuilder joined = new StringBuilder();
        for (int i = 0; i < kept.size(); i++) {
            if (i > 0) joined.append('&');
            joined.append(kept.get(i));
        }
        String rest = joined.toString();
        return url.substring(0, rest.isEmpty() ? query : query + 1) + rest + url.substring(end);
    }

    /** The key of a {@code key=value} pair, decoded and lower-cased, or as written when it does not decode. */
    private static String keyOf(String pair) {
        int equals = pair.indexOf('=');
        String key = equals < 0 ? pair : pair.substring(0, equals);
        if (key.indexOf('%') >= 0) {
            try {
                key = URLDecoder.decode(key.replace("+", "%2B"), "UTF-8");
            } catch (Exception malformed) {
                // kept as written
            }
        }
        return key.toLowerCase(Locale.ROOT);
    }

    /** The host between {@code //} and the path, query or port, lower-cased, or null when the link has none. */
    private static String host(String url, int from, int query) {
        if (!url.startsWith("//", from)) return null;
        int start = from + 2;
        int stop = query;
        int slash = url.indexOf('/', start);
        if (slash >= 0 && slash < stop) stop = slash;
        String authority = url.substring(start, stop);
        String host = authority.substring(authority.lastIndexOf('@') + 1);
        if (host.startsWith("[")) {
            int close = host.indexOf(']');
            host = close < 0 ? host : host.substring(0, close + 1);
        } else {
            int port = host.indexOf(':');
            if (port >= 0) host = host.substring(0, port);
        }
        if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        return host.toLowerCase(Locale.ROOT);
    }

    private static boolean isInstagramHost(String host) {
        if (host == null) return false;
        for (String domain : INSTAGRAM_HOSTS) {
            // The dot keeps "notinstagram.com" from matching "instagram.com".
            if (host.equals(domain) || host.endsWith("." + domain)) return true;
        }
        return false;
    }

    private static Set<String> keys(String... keys) {
        return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(keys)));
    }
}
