package com.feurstagram.extension;

import android.util.Log;
import java.net.URI;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/** Filters delivery JSON after Tigon receives it, without intercepting transport. */
public final class ResponseFilter {
    private ResponseFilter() {}

    private static final int FOLLOW_LIST_CAP = 8 * 1024 * 1024;

    // A dispatcher belongs to one request, including its ordered body callbacks.
    // Weak keys also release state if cancellation never dispatches a terminal event.
    private static final Map<Object, State> RESPONSES =
            Collections.synchronizedMap(new WeakHashMap<Object, State>());

    // Replaced with direct, version-resolved field reads by the patch.
    static URI requestUri(Object request) { return null; }
    static int responseStatus(Object response) { return 0; }

    public static void onResponse(Object dispatcher, Object response, Object request) {
        URI uri = requestUri(request);
        int status = responseStatus(response);
        boolean hide = status >= 200 && status < 300 && Block.hidesResponse(uri);
        boolean capture = DebugBridge.shouldCapture(uri == null ? null : uri.getPath());
        // An opened reel's own request is followed to its end, see Block.awaitOpenedReels.
        boolean openedReel = uri != null && Block.isOpenedReel(uri);
        boolean followList = status >= 200 && status < 300 && FollowLists.isList(uri);
        boolean probe = status >= 200 && status < 300 && InstantsProbe.wants(uri);
        boolean media = InstantsMedia.wants(uri, status);
        InstantsMedia.noteVideo(uri, status);
        boolean dmThread = status >= 200 && status < 300 && DmGhostCache.isThread(uri);
        if (hide || capture || openedReel || followList || probe || media || dmThread || DebugBridge.isNetworkTraceEnabled()) {
            State state = new State(uri, status, hide);
            state.uri = uri;
            if (followList) state.followList = new java.io.ByteArrayOutputStream();
            if (probe) state.probe = new java.io.ByteArrayOutputStream();
            if (media) state.media = new java.io.ByteArrayOutputStream();
            if (dmThread) state.dmThread = new java.io.ByteArrayOutputStream();
            state.waitForOpenedReel = hide && Block.isReelChaining(uri);
            if (capture) state.capture = new java.io.ByteArrayOutputStream();
            RESPONSES.put(dispatcher, state);
        } else {
            RESPONSES.remove(dispatcher);
        }
    }

    public static ByteBuffer onBody(Object dispatcher, Object request, ByteBuffer body) {
        State state = RESPONSES.get(dispatcher);
        if (state == null || body == null) return body;
        if (state.waitForOpenedReel) {
            state.waitForOpenedReel = false;
            Block.awaitOpenedReels();
        }
        state.received += body.remaining();
        if (state.capture != null) {
            ByteBuffer copy = body.duplicate();
            while (copy.hasRemaining()) state.capture.write(copy.get());
        }
        if (state.followList != null) {
            if (state.followList.size() + body.remaining() > FOLLOW_LIST_CAP) {
                state.followList = null;
            } else {
                ByteBuffer copy = body.duplicate();
                byte[] chunk = new byte[copy.remaining()];
                copy.get(chunk);
                state.followList.write(chunk, 0, chunk.length);
            }
        }
        if (state.probe != null) {
            if (state.probe.size() + body.remaining() > InstantsProbe.bodyLimit()) {
                state.probe = null;
            } else {
                ByteBuffer copy = body.duplicate();
                byte[] chunk = new byte[copy.remaining()];
                copy.get(chunk);
                state.probe.write(chunk, 0, chunk.length);
            }
        }
        if (state.media != null) {
            if (state.media.size() + body.remaining() > InstantsMedia.bodyLimit()) {
                state.media = null;
            } else {
                ByteBuffer copy = body.duplicate();
                byte[] chunk = new byte[copy.remaining()];
                copy.get(chunk);
                state.media.write(chunk, 0, chunk.length);
            }
        }
        if (state.dmThread != null) {
            if (state.dmThread.size() + body.remaining() > DmGhostCache.bodyLimit()) {
                state.dmThread = null;
            } else {
                ByteBuffer copy = body.duplicate();
                byte[] chunk = new byte[copy.remaining()];
                copy.get(chunk);
                state.dmThread.write(chunk, 0, chunk.length);
            }
        }
        ByteBuffer delivered = state.filter == null ? body : state.filter.filter(body);
        state.delivered += delivered.remaining();
        return delivered;
    }

    public static void onComplete(Object dispatcher) { finish(dispatcher, "complete"); }
    public static void onError(Object dispatcher) { finish(dispatcher, "error"); }

    private static void finish(Object dispatcher, String event) {
        State state = RESPONSES.remove(dispatcher);
        if (state != null && state.uri != null && Block.isOpenedReel(state.uri)) Block.openedReelDone(state.uri);
        if (state != null && state.followList != null && "complete".equals(event)) {
            try {
                FollowLists.onList(state.uri, state.followList.toByteArray());
            } catch (Throwable ignored) {
                // reading the lists must never touch the response
            }
        }
        if (state != null && state.media != null && "complete".equals(event)) {
            InstantsMedia.add(state.uri, state.media.toByteArray());
        }
        if (state != null && state.dmThread != null && "complete".equals(event)) {
            try {
                DmGhostCache.onThread(state.uri, state.dmThread.toByteArray());
            } catch (Throwable ignored) {}
        }
        if (state != null && state.probe != null && "complete".equals(event)) {
            InstantsProbe.record(state.uri, state.status, state.probe.toByteArray());
        }
        if (state != null && state.capture != null) DebugBridge.saveCapture(state.path, state.capture.toByteArray());
        if (state != null && "complete".equals(event)) {
            DebugBridge.recordResponse(state.path, state.status, state.received, state.delivered,
                    state.filter == null ? 0 : state.filter.removed);
        }
        if (state != null && DebugBridge.isNetworkTraceEnabled()) {
            Log.i("FeurResponse", event + " http=" + state.status + " received=" + state.received
                    + " delivered=" + state.delivered + " removed="
                    + (state.filter == null ? 0 : state.filter.removed) + " " + state.path
                    + (state.filter == null ? "" : " keys=" + state.filter.keySummary()));
        }
    }

    private static final class State {
        final String path;
        final int status;
        final JsonContentFilter filter;
        long received, delivered;
        java.io.ByteArrayOutputStream capture;
        java.io.ByteArrayOutputStream followList;
        java.io.ByteArrayOutputStream probe;
        java.io.ByteArrayOutputStream media;
        java.io.ByteArrayOutputStream dmThread;
        URI uri;
        boolean waitForOpenedReel;
        State(URI uri, int status, boolean hide) {
            path = uri == null ? "" : uri.getPath();
            this.status = status;
            filter = hide ? new JsonContentFilter(path.contains("/ads/graphql")) : null;
        }
    }
}
