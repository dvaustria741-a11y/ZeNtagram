package com.feurstagram.extension;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import java.util.Locale;

/**
 * "Open links in external browser". When Instagram is about to start its own in-app browser on a
 * web link, this gives the link to the phone's usual browser instead, with Instagram's click
 * tracker and Meta's click id taken off.
 *
 * <p>Idea, host list and ad test from HushGram's Open links in external browser
 * (https://github.com/SysAdminDoc/HushGram, GPL-3.0). HushGram hooks the browser activity's own
 * onCreate and onNewIntent. This version does not touch that code: it works inside the
 * {@code Context.startActivity} stand-ins {@link LinkCleaner} already installs, so it needs the
 * Sanitize sharing links patch in the build, and it only sees links Instagram starts through
 * {@code Context.startActivity} with the browser's class named in the intent. A link Instagram
 * starts any other way stays in the app, as does anything this class is not sure about.
 * Not confirmed on a device here.
 */
final class ExternalBrowser {

    /** Instagram's in-app browser activity, a name its manifest keeps, per HushGram. */
    private static final String IN_APP_BROWSER =
            "com.instagram.inappbrowser.fragments.BrowserLiteInMainProcessIGActivity";

    /**
     * Hosts that stay in the in-app browser, each with its subdomains: login, account linking,
     * checkout and Meta's own pages need the in-app browser's JavaScript bridges.
     */
    private static final String[] INTERNAL_HOSTS = {
        "instagram.com", "instagr.am", "ig.me", "facebook.com", "fb.com", "fb.me", "fb.watch",
        "messenger.com", "meta.com", "threads.net", "threads.com",
    };

    /** The extra the browser launchers put a link's context in; an ad's is an IABAdsContext, a kept name. */
    private static final String IAB_CONTEXT = "EXTRA_IAB_CONTEXT";
    private static final String ADS_CONTEXT = "com.facebook.browser.iabcontext.IABAdsContext";

    private ExternalBrowser() {}

    static boolean isEnabled() {
        try {
            return Config.getBlocked("open_links_externally", false);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Tries to give [intent], one Instagram is about to start, to the system browser.
     *
     * @return true when the link went out and the caller must not start [intent]; false when it
     *         must go on as before.
     */
    static boolean open(Context context, Intent intent) {
        try {
            if (context == null || intent == null || !isEnabled()) return false;
            ComponentName component = intent.getComponent();
            if (component == null || !IN_APP_BROWSER.equals(component.getClassName())) return false;
            Uri uri = intent.getData();
            if (!isWebLink(uri) || isAd(intent)) return false;

            Uri target = LinkCleaner.unwrapShims(uri);
            if (isInternal(target.getHost())) return false;
            // fbclid is Meta's click id, which would tell Meta the link was followed. It goes,
            // and nothing else in the link changes.
            target = Uri.parse(LinkCleaner.withoutClickId(target.toString()));
            // What leaves is checked as it is sent: a web address with a host, or the link stays.
            if (!isWebLink(target)) return false;

            Intent view = new Intent(Intent.ACTION_VIEW, target);
            // Only an app that declares it opens web links takes it, as for any link from an app.
            view.addCategory(Intent.CATEGORY_BROWSABLE);
            view.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(view);
            return true;
        } catch (Throwable t) {
            // No browser on the phone, a refused launch, or anything unexpected: the link stays in the app.
            return false;
        }
    }

    private static boolean isWebLink(Uri uri) {
        if (uri == null || uri.isOpaque()) return false;
        String scheme = uri.getScheme();
        String host = uri.getHost();
        return ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                && host != null && !host.isEmpty();
    }

    /** Whether Instagram opened the link for an ad, which stays in the app. Extras that cannot be read count as an ad. */
    @SuppressWarnings("deprecation")
    private static boolean isAd(Intent intent) {
        try {
            Object context = intent.getParcelableExtra(IAB_CONTEXT);
            for (Class<?> type = context == null ? null : context.getClass(); type != null; type = type.getSuperclass()) {
                if (ADS_CONTEXT.equals(type.getName())) return true;
            }
            return false;
        } catch (Throwable t) {
            return true;
        }
    }

    private static boolean isInternal(String host) {
        if (host == null) return false;
        String lower = host.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".")) lower = lower.substring(0, lower.length() - 1);
        for (String domain : INTERNAL_HOSTS) {
            // The dot keeps "notinstagram.com" from matching "instagram.com".
            if (lower.equals(domain) || lower.endsWith("." + domain)) return true;
        }
        return false;
    }
}
