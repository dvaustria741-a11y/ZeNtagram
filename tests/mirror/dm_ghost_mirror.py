"""
Verification script for DmGhostCache assumptions.

This feature uses no obfuscated bytecode (all logic hooks into HTTP responses via
ResponseFilter rather than into Dalvik classes), so there is no androguard fingerprint
to validate. This script instead verifies the JSON structure assumptions against a real
Instagram DM thread GET response.

Usage:
    # Option A: use a live session (needs curl and your session cookie)
    python3 tests/mirror/dm_ghost_mirror.py --cookie "sessionid=YOUR_SESSION_ID" --thread THREAD_ID

    # Option B: test against a saved response body
    python3 tests/mirror/dm_ghost_mirror.py --file path/to/thread_response.json

    # Option C: run built-in fixture tests only
    python3 tests/mirror/dm_ghost_mirror.py

Checks performed:
  1. The root key is "thread" (not "threads" or bare items).
  2. Items live at thread.items[].
  3. Each item carries item_id, user_id, item_type, timestamp (microseconds).
  4. A placeholder item has item_type == "placeholder".
  5. A text item carries the "text" key.
  6. Timestamps are in microseconds (> 1e15 for any post-2001 message).
  7. URL patterns that DmGhostCache.isThread() matches are correct.

The checks confirm the codebase comment in DmGhostCache.java. Keep this in step with
the Java whenever the JSON parsing changes.
"""
import json
import sys
import urllib.request
import urllib.parse
import argparse

failures = []


def check(ok, what, detail=""):
    tag = "PASS" if ok else "FAIL"
    suffix = f"  [{detail}]" if detail else ""
    print(f"{tag}  {what}{suffix}")
    if not ok:
        failures.append(what)
    return ok


# ---------------------------------------------------------------------------
# Fixture tests (no network required)
# ---------------------------------------------------------------------------

SAMPLE_THREAD_RESPONSE = {
    "thread": {
        "thread_id": "340282366841710300949128137443640463993",
        "items": [
            {
                "item_id": "29384756102938475610",
                "user_id": 123456789,
                "timestamp": 1734567890123456,
                "item_type": "text",
                "text": "hey what's up"
            },
            {
                "item_id": "29384756102938475611",
                "user_id": 987654321,
                "timestamp": 1734567900000000,
                "item_type": "placeholder",
                "placeholder": {
                    "is_linked": False,
                    "title": "",
                    "message": "You can't see this message"
                }
            },
            {
                "item_id": "29384756102938475612",
                "user_id": 123456789,
                "timestamp": 1734567910000000,
                "item_type": "like",
                "like": "\u2764"
            }
        ]
    }
}

SAMPLE_NO_THREAD_KEY = {
    "items": []
}

SAMPLE_INBOX_RESPONSE = {
    "inbox": {
        "threads": [
            {
                "thread_id": "123",
                "items": [{"item_id": "1", "item_type": "text", "text": "hi", "timestamp": 1734567890000000}]
            }
        ]
    }
}


def test_fixture_structure():
    """Verify the JSON structure assumptions from DmGhostCache.onThread."""
    body = SAMPLE_THREAD_RESPONSE

    check("thread" in body, "root key is 'thread'")
    thread = body.get("thread", {})

    check("thread_id" in thread, "thread.thread_id exists",
          str(thread.get("thread_id", "MISSING")))
    check("items" in thread, "thread.items exists")

    items = thread.get("items", [])
    check(len(items) == 3, "fixture has 3 items", str(len(items)))

    # Item 0: text
    t = items[0]
    check("item_id"    in t, "item[0] has item_id",   t.get("item_id", "MISSING"))
    check("user_id"    in t, "item[0] has user_id",   str(t.get("user_id")))
    check("timestamp"  in t, "item[0] has timestamp", str(t.get("timestamp")))
    check("item_type"  in t, "item[0] has item_type", t.get("item_type"))
    check("text"       in t, "text item has 'text'",  t.get("text"))
    check(t["item_type"] == "text", "item[0] is text")

    # Timestamp check: Instagram uses µs. 1734567890123456 µs → 1734567890 s → 2024.
    ts_ms = t["timestamp"] // 1000
    check(ts_ms > 1_600_000_000_000, "timestamp in milliseconds is sane (> year 2020)",
          f"{ts_ms}")

    # Item 1: placeholder
    p = items[1]
    check(p.get("item_type") == "placeholder",
          "unsent item has item_type 'placeholder'", str(p.get("item_type")))
    check("placeholder" in p, "placeholder item has 'placeholder' key")

    # Item 2: like
    lk = items[2]
    check(lk.get("item_type") == "like", "like item_type is 'like'")
    check("like" in lk, "like item has 'like' key", str(lk.get("like")))


def test_ghost_detection_logic():
    """Simulate the two-pass detection: first pass caches, second pass ghosts."""
    cache = {}  # itemId -> dict

    def process(items):
        changed = False
        for item in items:
            item_id   = item.get("item_id")
            item_type = item.get("item_type", "")
            if item_type == "placeholder":
                if item_id in cache and not cache[item_id]["ghosted"]:
                    cache[item_id]["ghosted"] = True
                    changed = True
            else:
                if item_id not in cache:
                    cache[item_id] = {
                        "text":    item.get("text", ""),
                        "type":    item_type,
                        "ghosted": False,
                    }
                    changed = True
        return changed

    # Pass 1: initial thread GET — message arrives
    items_pass1 = [
        {"item_id": "AAA", "item_type": "text", "text": "hello",  "timestamp": 1734567890000000, "user_id": 1},
        {"item_id": "BBB", "item_type": "text", "text": "world",  "timestamp": 1734567891000000, "user_id": 1},
    ]
    changed1 = process(items_pass1)
    check(changed1, "pass 1 caches two new items")
    check(len(cache) == 2, "cache has 2 items after pass 1", str(len(cache)))
    check(not cache["AAA"]["ghosted"], "AAA not yet ghosted")

    # Pass 2: later thread GET — BBB was unsent (now a placeholder)
    items_pass2 = [
        {"item_id": "AAA", "item_type": "text", "text": "hello",       "timestamp": 1734567890000000, "user_id": 1},
        {"item_id": "BBB", "item_type": "placeholder", "placeholder": {}, "timestamp": 1734567891000000, "user_id": 1},
    ]
    changed2 = process(items_pass2)
    check(changed2, "pass 2 detects one ghost")
    check(not cache["AAA"]["ghosted"], "AAA still not ghosted")
    check(cache["BBB"]["ghosted"], "BBB is now ghosted")
    check(cache["BBB"]["text"] == "world", "BBB's original text is preserved",
          cache["BBB"]["text"])

    # Pass 3: same data again — no changes (idempotent)
    changed3 = process(items_pass2)
    check(not changed3, "pass 3 is idempotent (no new changes)")


def test_no_root_thread_key():
    """A response without 'thread' at the root is silently skipped."""
    body = SAMPLE_NO_THREAD_KEY
    check("thread" not in body, "inbox-style response has no 'thread' root key — correctly skipped")


def test_url_matching():
    """Verify the URL patterns that DmGhostCache.isThread() checks."""
    patterns = [
        # (url, should_match)
        ("/api/v1/direct_v2/threads/340282366841710300949128137443640463993/", True),
        ("/api/v1/direct_v2/threads/340282366841710300949128137443640463993/?visual_message_return_type=unseen", True),
        ("/direct_v2/thread/340282366841710300949128137443640463993/",  True),
        ("/api/v1/direct_v2/inbox/",           False),
        ("/api/v1/direct_v2/pending_inbox/",   False),
        ("/api/v1/media/seen/",                False),
        ("/api/v1/friendships/12345/following/", False),
    ]
    for url, expected in patterns:
        matched = "/direct_v2/threads/" in url or "/direct_v2/thread/" in url
        check(matched == expected, f"isThread({url!r}) == {expected}", "matched" if matched else "not matched")


def test_text_extraction():
    """Verify extractText() result shapes for every item_type we handle."""
    cases = [
        ({"item_type": "text", "text": "hello"}, "hello"),
        ({"item_type": "like", "like": "\u2764"}, "\u2665 \u2764"),
        ({"item_type": "link", "link": {"link_url": "https://example.com", "text": ""}},
         "https://example.com"),
        ({"item_type": "link", "link": {"link_url": "https://example.com", "text": "Example"}},
         "Example \u2014 https://example.com"),
        ({"item_type": "reel_share", "reel_share": {"type": "reaction", "text": ""}},
         "[story reaction]"),
        ({"item_type": "reel_share", "reel_share": {"type": "mention", "text": "nice!"}},
         "[story reply] nice!"),
        ({"item_type": "media"}, "[photo/video]"),
        ({"item_type": "clip"},  "[reel]"),
        ({"item_type": "voice_media"}, "[voice message]"),
        ({"item_type": "animated_media"}, "[GIF]"),
        ({"item_type": "action_log"}, "[action]"),
        ({"item_type": "unknown_future_type"}, "[unknown_future_type]"),
    ]

    def extract_text(item):
        t = item.get("item_type", "")
        if t == "text":        return item.get("text")
        if t == "like":        return "\u2665 " + item.get("like", "\u2764")
        if t == "link":
            link = item.get("link", {})
            url, title = link.get("link_url", ""), link.get("text", "")
            return url if not title else f"{title} \u2014 {url}"
        if t == "reel_share":
            rs = item.get("reel_share", {})
            reply = rs.get("text", "")
            if reply: return "[story reply] " + reply
            if rs.get("type") == "reaction": return "[story reaction]"
            return "[story share]"
        labels = {
            "media": "[photo/video]", "clip": "[reel]", "voice_media": "[voice message]",
            "animated_media": "[GIF]", "media_share": "[post share]",
            "xma_link": "[shared content]", "xma_media_share": "[shared content]",
            "action_log": "[action]",
        }
        return labels.get(t, f"[{t}]")

    for item, expected in cases:
        result = extract_text(item)
        check(result == expected,
              f"extract_text({item.get('item_type')!r})",
              f"got {result!r}, expected {expected!r}")


# ---------------------------------------------------------------------------
# Optional live fetch
# ---------------------------------------------------------------------------

def test_live(session_cookie, thread_id):
    """Fetch a real thread and verify its structure."""
    url = f"https://i.instagram.com/api/v1/direct_v2/threads/{thread_id}/?visual_message_return_type=unseen"
    req = urllib.request.Request(url, headers={
        "Cookie":     f"sessionid={session_cookie}",
        "User-Agent": "Instagram 457.0.0.55.73 Android",
    })
    try:
        with urllib.request.urlopen(req, timeout=10) as resp:
            body = json.loads(resp.read().decode("utf-8"))
    except Exception as e:
        check(False, "live fetch succeeded", str(e))
        return

    check("thread" in body, "live response root key is 'thread'")
    thread = body.get("thread", {})
    check("thread_id" in thread, "live thread has thread_id", thread.get("thread_id", "MISSING"))
    items = thread.get("items", [])
    check(len(items) > 0, "live thread has at least one item", str(len(items)))
    if items:
        t = items[0]
        check("item_id"   in t, "live item[0] has item_id")
        check("item_type" in t, "live item[0] has item_type", t.get("item_type"))
        check("timestamp" in t, "live item[0] has timestamp", str(t.get("timestamp")))
        if "timestamp" in t:
            ts_ms = t["timestamp"] // 1000
            check(ts_ms > 1_600_000_000_000,
                  "live timestamp is in µs (sane ms after division)", str(ts_ms))


def test_live_file(path):
    """Verify a saved thread GET response body from disk."""
    with open(path, "rb") as f:
        body = json.load(f)
    check("thread" in body, "saved response root key is 'thread'")
    thread = body.get("thread", {})
    items = thread.get("items", [])
    check(len(items) > 0, "saved response has at least one item", str(len(items)))
    placeholders = [i for i in items if i.get("item_type") == "placeholder"]
    real_items   = [i for i in items if i.get("item_type") != "placeholder"]
    print(f"      items={len(items)} real={len(real_items)} placeholders={len(placeholders)}")


# ---------------------------------------------------------------------------
# Main
# ---------------------------------------------------------------------------

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--cookie", help="sessionid value for live fetch")
    parser.add_argument("--thread", help="thread ID for live fetch")
    parser.add_argument("--file",   help="path to a saved thread GET response JSON")
    args = parser.parse_args()

    print("=== fixture tests ===")
    test_fixture_structure()
    test_ghost_detection_logic()
    test_no_root_thread_key()
    test_url_matching()
    test_text_extraction()

    if args.file:
        print(f"\n=== saved file: {args.file} ===")
        test_live_file(args.file)

    if args.cookie and args.thread:
        print(f"\n=== live fetch: thread {args.thread} ===")
        test_live(args.cookie, args.thread)

    print()
    if failures:
        print(f"{len(failures)} FAILED: {failures}")
        sys.exit(1)
    else:
        print("ALL PASS")


if __name__ == "__main__":
    main()
