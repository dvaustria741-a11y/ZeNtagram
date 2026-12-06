"""
Androguard mirror of every resolver in patches/.../ui/CloseFriendsOfPatch.kt (+ the shared
helpers it calls: pandoGetter, reelGetterNames), run on the real classes*.dex of Instagram
457.0.0.55.73. Each step prints PASS/FAIL with what it found, so a failure shows which lookup
the patch would throw on. Nothing here is a source of truth: the Kotlin is. Keep them in step.

    pip install androguard
    unzip base.apkm base.apk && unzip base.apk 'classes*.dex' -d dex
    python3 tests/mirror/close_friends_of_mirror.py dex
"""
import glob
import os
import re
import sys

from loguru import logger

logger.remove()
from androguard.core.dex import DEX  # noqa: E402

NOTE_BUBBLE_VIEW = "Lcom/instagram/direct/inbox/notes/ui/NoteBubbleView;"
HEART_EMITTER = "Lcom/instagram/ui/widget/heartemitter/IconEmitterView;"
NOTE_AUDIENCE = "Lcom/instagram/direct/inbox/notes/models/domain/NoteAudience;"
INSTAGRAM_USER = "Lcom/instagram/user/model/User;"
REEL_INTF = "Lcom/instagram/model/reels/ReelResponseItemIntf;"
STRING = "Ljava/lang/String;"
BOOLEAN = "Ljava/lang/Boolean;"
PARSER = "unsafeParseFromJson"
NOTE_PARSER_KEYS = {
    "is_first_note", "update_viewer_birthday_visibility", "is_emoji_only", "has_translation",
    "note_style", "audience", "author", "expires_at", "can_reply", "is_unseen",
    "note_response_info", "reaction_info",
}
CLOSE_FRIENDS_CONSTANT = "CLOSE_FRIENDS"
PUBLIC, STATIC = 0x1, 0x8
REF = re.compile(r"(L[^;\s]+;)->([^(\s]+)\(([^)]*)\)(\S+)")
FIELD_REF = re.compile(r"(L[^;\s]+;)->(\S+)\s+(\S+)$")

failures = []


def check(ok, what, detail=""):
    print(("PASS  " if ok else "FAIL  ") + what + (f"  [{detail}]" if detail else ""))
    if not ok:
        failures.append(what)
    return ok


def param_types(descriptor):
    out, i = [], 0
    while i < len(descriptor):
        start = i
        while descriptor[i] == "[":
            i += 1
        i = descriptor.index(";", i) + 1 if descriptor[i] == "L" else i + 1
        out.append(descriptor[start:i])
    return out


def java_hash(text):
    h = 0
    for ch in text:
        h = (31 * h + ord(ch)) & 0xFFFFFFFF
    return h - (1 << 32) if h & 0x80000000 else h


class Ins:
    def __init__(self, raw):
        self.op = raw.get_name()
        self.out = raw.get_output()
        self.raw = raw

    def string(self):
        if self.op in ("const-string", "const-string/jumbo"):
            m = re.search(r"'(.*)'\s*$", self.out) or re.search(r'"(.*)"\s*$', self.out)
            return m.group(1) if m else self.out.split(",", 1)[-1].strip()
        return None

    def method(self):
        if not self.op.startswith("invoke-"):
            return None
        m = REF.search(self.out)
        return None if not m else dict(cls=m.group(1), name=m.group(2),
                                       params=param_types(m.group(3)), ret=m.group(4))

    def field(self):
        m = FIELD_REF.search(self.out)
        return None if not m else dict(cls=m.group(1), name=m.group(2), type=m.group(3))

    def literal(self):
        if self.op in ("const/4", "const/16", "const/high16", "const"):
            return self.raw.get_literals()[0]
        return None


VIEWER_KEY = "notes_immersive_viewer"
COMPOSE_VIEW = "Landroidx/compose/ui/platform/ComposeView;"
PROBE_STRINGS = NOTE_PARSER_KEYS | {"reel_type", "seen_ranked_position", "latest_reel_media", "media_count", VIEWER_KEY}


class Dexes:
    """One index pass (class names and which probe strings each dex holds), then single dex
    files are parsed on demand and only the most recent one is kept, so memory stays flat."""

    def __init__(self, folder):
        self.paths = sorted(glob.glob(os.path.join(folder, "classes*.dex")))
        if not self.paths:
            sys.exit(f"no classes*.dex in {folder}")
        self.names = {}
        self.probes = {}
        self.loaded_path = None
        self.loaded = None
        for p in self.paths:
            dex = self.load(p)
            self.names[p] = set(dex.get_classes_names())
            self.probes[p] = PROBE_STRINGS & set(dex.get_strings())
        self.loaded_path = self.loaded = None
        print(f"indexed {len(self.paths)} dex files")

    def load(self, path):
        if self.loaded_path != path:
            self.loaded = None
            with open(path, "rb") as f:
                self.loaded = DEX(f.read())
            self.loaded_path = path
        return self.loaded

    def classes(self, string_filter=None):
        for p in self.paths:
            if string_filter and not string_filter <= self.probes[p]:
                continue
            for cls in self.load(p).get_classes():
                yield os.path.basename(p), cls

    def class_by(self, type_):
        holders = [p for p in self.paths if type_ in self.names[p]]
        if len(holders) != 1:
            return None
        found = [c for c in self.load(holders[0]).get_classes() if c.get_name() == type_]
        return found[0] if len(found) == 1 else None


def instructions(method):
    code = method.get_code()
    return [] if code is None else [Ins(i) for i in code.get_bc().get_instructions()]


def method_strings(method):
    return {i.string() for i in instructions(method) if i.string() is not None}


def descriptor_return(method):
    return method.get_descriptor().split(")")[-1]


def descriptor_params(method):
    return param_types(method.get_descriptor()[1:method.get_descriptor().index(")")])


def instance_fields(cls, type_):
    return [f for f in cls.get_fields()
            if not f.get_access_flags() & STATIC and f.get_descriptor() == type_]


def main(folder):
    dexes = Dexes(folder)

    # 1. Note parser: one class with unsafeParseFromJson holding every Note JSON key.
    owners = []
    for dex_name, cls in dexes.classes(NOTE_PARSER_KEYS):
        for m in cls.get_methods():
            if m.get_name() == PARSER and NOTE_PARSER_KEYS <= method_strings(m):
                owners.append((dex_name, cls, m))
    if not check(len(owners) == 1, "Note parser: exactly 1 class with the Note JSON keys",
                 ", ".join(f"{o[1].get_name()} in {o[0]}" for o in owners[:5]) or "none"):
        return finish()
    _, parser_cls, parser = owners[0]
    insns = instructions(parser)

    # 2. The one Note constructor call, followed by return-object of the same register.
    calls = []
    for i, ins in enumerate(insns):
        ref = ins.method()
        if ref and ins.op in ("invoke-direct", "invoke-direct/range") and ref["name"] == "<init>" \
                and NOTE_AUDIENCE in ref["params"] and INSTAGRAM_USER in ref["params"]:
            calls.append(i)
    if not check(len(calls) == 1, "Note constructor call: exactly 1 in the parser", f"{len(calls)} found"):
        return finish()
    at = calls[0]
    note_type = insns[at].method()["cls"]
    first_reg = re.match(r"v(\d+)", insns[at].out)
    nxt = insns[at + 1] if at + 1 < len(insns) else None
    check(bool(first_reg) and nxt is not None and nxt.op == "return-object"
          and nxt.out.strip() == f"v{first_reg.group(1)}",
          "Parser returns the Note right after building it",
          f"ctor on {note_type}, v{first_reg.group(1) if first_reg else '?'}, next: {nxt.op if nxt else None}")

    # 3. Note class and its two instance fields.
    note_cls = dexes.class_by(note_type)
    if not check(note_cls is not None, "Note class is defined exactly once", note_type):
        return finish()
    check(bool(note_cls.get_access_flags() & PUBLIC), "Note class is public")
    for type_, what in ((NOTE_AUDIENCE, "audience"), (INSTAGRAM_USER, "author")):
        found = instance_fields(note_cls, type_)
        ok = check(len(found) == 1, f"Note has exactly one {what} field",
                   ", ".join(f.get_name() for f in found) or "none")
        if ok:
            check(bool(found[0].get_access_flags() & PUBLIC), f"Note.{found[0].get_name()} ({what}) is public")

    # 3b. The one constant the Java compares with must be a real NoteAudience constant name.
    audience = dexes.class_by(NOTE_AUDIENCE)
    if check(audience is not None, "NoteAudience class is defined exactly once"):
        clinit = [m for m in audience.get_methods() if m.get_name() == "<clinit>"]
        strings = method_strings(clinit[0]) if clinit else set()
        check(CLOSE_FRIENDS_CONSTANT in strings,
              f"NoteAudience <clinit> names a constant \"{CLOSE_FRIENDS_CONSTANT}\" (Enum.name() path)",
              "constants: " + ", ".join(sorted(s for s in strings if s.isupper())[:12]))

    # 4. User: username getter through pandoGetter, id getter through toString shape.
    user = dexes.class_by(INSTAGRAM_USER)
    if not check(user is not None, "User class is defined exactly once"):
        return finish()
    check(bool(user.get_access_flags() & PUBLIC), "User class is public")

    key = java_hash("username")
    getters = []
    for m in user.get_methods():
        if descriptor_params(m) or descriptor_return(m) != STRING or m.get_access_flags() & STATIC:
            continue
        if any(i.literal() == key for i in instructions(m)):
            getters.append(m)
    ok = check(len(getters) == 1, "pandoGetter(User, username, String): exactly one getter",
               ", ".join(g.get_name() for g in getters) or "none")
    if ok:
        check(bool(getters[0].get_access_flags() & PUBLIC), f"User.{getters[0].get_name()} (username) is public")

    to_string = [m for m in user.get_methods()
                 if m.get_name() == "toString" and not descriptor_params(m) and descriptor_return(m) == STRING]
    if check(len(to_string) == 1, "User has a single toString()"):
        refs = [i.method() for i in instructions(to_string[0])]
        refs = [r for r in refs if r and r["cls"] == INSTAGRAM_USER and not r["params"] and r["ret"] == STRING]
        if check(len(refs) == 1, "toString() calls exactly one String getter of User",
                 ", ".join(r["name"] for r in refs) or "none"):
            same = [m for m in user.get_methods() if m.get_name() == refs[0]["name"]
                    and not descriptor_params(m) and descriptor_return(m) == STRING]
            if check(len(same) == 1, f"User has a single {refs[0]['name']}() answering a String"):
                getter = same[0]
                check(bool(getter.get_access_flags() & PUBLIC), f"User.{getter.get_name()} (id) is public")
                body = instructions(getter)
                reads = [i.field() for i in body if i.op == "iget-object"]
                shape = (len(body) == 5 and body[-1].op == "return-object"
                         and any(i.op == "if-nez" for i in body) and len(reads) == 3
                         and reads[0]["cls"] == INSTAGRAM_USER
                         and all(r["type"] == STRING for r in reads[1:])
                         and reads[1]["cls"] == reads[2]["cls"])
                check(shape, f"{getter.get_name()}() has the id-getter shape",
                      f"{len(body)} instructions: " + " ".join(i.op for i in body))

    # 5. Story tray serializer and the two interface getters.
    serializers = []
    for _, cls in dexes.classes({"reel_type"}):
        for m in cls.get_methods():
            if (m.get_access_flags() & STATIC and descriptor_return(m) == "Ljava/util/Map;"
                    and "reel_type" in method_strings(m) and REEL_INTF in descriptor_params(m)):
                serializers.append((cls, m))
    if not check(len(serializers) == 1, "Story tray serializer: exactly 1 static Map builder with reel_type",
                 ", ".join(f"{c.get_name()}->{m.get_name()}" for c, m in serializers) or "none"):
        return finish()
    s_insns = instructions(serializers[0][1])

    def is_static_call(i):
        return s_insns[i].op in ("invoke-static", "invoke-static/range")

    def getter_for(field):
        at = next((i for i, x in enumerate(s_insns) if x.string() == field), -1)
        if at < 0:
            return None
        start = at - 1
        while start >= 0 and not is_static_call(start):
            start -= 1
        end = at + 1
        while end < len(s_insns) and not is_static_call(end):
            end += 1
        for i in range(start + 1, end):
            ref = s_insns[i].method()
            if ref and s_insns[i].op in ("invoke-interface", "invoke-interface/range") \
                    and ref["cls"] == REEL_INTF and not ref["params"]:
                return ref
        return None

    intf = dexes.class_by(REEL_INTF)
    check(intf is not None, "ReelResponseItemIntf is defined exactly once")
    for field, returns in (("has_besties_media", BOOLEAN), ("user", INSTAGRAM_USER)):
        ref = getter_for(field)
        if not check(ref is not None, f"Serializer yields an interface getter for \"{field}\"",
                     ref["name"] if ref else "none"):
            continue
        check(ref["ret"] == returns, f"{REEL_INTF.split('/')[-1]}->{ref['name']}() answers {returns}", ref["ret"])
        if intf is not None:
            single = [m for m in intf.get_methods() if m.get_name() == ref["name"] and not descriptor_params(m)]
            check(len(single) == 1, f"Interface has a single {ref['name']}()")

    # 6. The reel parser the shared hook uses.
    parsers = []
    for _, cls in dexes.classes({"seen_ranked_position", "latest_reel_media", "media_count"}):
        for m in cls.get_methods():
            if m.get_name() == PARSER and {"seen_ranked_position", "latest_reel_media",
                                           "media_count"} <= method_strings(m):
                parsers.append((cls, m))
    check(len(parsers) == 1, "Reel parser (ReelParserFingerprint): exactly 1 match",
          ", ".join(c.get_name() for c, _ in parsers) or "none")

    # 7. The note viewer sheet hook: one NoteBubbleView.onAttachedToWindow()V, and the two class
    # names CloseFriendsButton looks for at runtime by simple name.
    bubble = dexes.class_by(NOTE_BUBBLE_VIEW)
    if check(bubble is not None, "NoteBubbleView is defined exactly once"):
        attach = [m for m in bubble.get_methods()
                  if m.get_name() == "onAttachedToWindow" and not descriptor_params(m)
                  and descriptor_return(m) == "V"]
        check(len(attach) == 1, "NoteBubbleView has exactly one onAttachedToWindow()V",
              f"{len(attach)} found, {len(instructions(attach[0])) if attach else 0} instructions")
        check(bubble.get_name().rsplit("/", 1)[-1] == "NoteBubbleView;",
              "NoteBubbleView simple name is intact (CloseFriendsButton matches it at runtime)")
    check(dexes.class_by(HEART_EMITTER) is not None,
          "IconEmitterView is defined exactly once (CloseFriendsButton matches its simple name)")

    # 8. The Compose note viewer sheet: the one onCreateView that builds a ComposeView from VIEWER_KEY,
    # stores it right after, and returns that register once, unmodified (CloseFriendsOfPatch step 4b).
    viewers = []
    for _, cls in dexes.classes({VIEWER_KEY}):
        for m in cls.get_methods():
            if m.get_name() == "onCreateView" and VIEWER_KEY in method_strings(m):
                viewers.append((cls, m))
    if check(len(viewers) == 1, "viewer onCreateView with the key: exactly 1 match",
             ", ".join(c.get_name() for c, _ in viewers) or "none"):
        insns = instructions(viewers[0][1])
        key_at = [i for i, x in enumerate(insns) if x.string() == VIEWER_KEY]
        check(len(key_at) == 1, "viewer key appears once", str(key_at))
        built = next((i for i in range(key_at[0] + 1, len(insns))
                      if insns[i].method() and insns[i].method()["ret"] == COMPOSE_VIEW), None) if key_at else None
        if check(built is not None, "a ComposeView is built after the key"):
            stored = insns[built + 1]
            check(stored.op == "move-result-object", "the ComposeView is stored right after", stored.op)
            reg = re.match(r"v(\d+)", stored.out)
            reg = int(reg.group(1)) if reg else -1
            check(0 <= reg <= 15, "viewer register is reachable", f"v{reg}")
            returns = [i for i in range(built + 2, len(insns))
                       if insns[i].op == "return-object" and re.match(rf"v{reg}$", insns[i].out.strip())]
            check(len(returns) == 1, "exactly one return of the ComposeView", str(returns))
            between = insns[built + 2:returns[0]] if returns else []
            clobbered = [x.op + " " + x.out for x in between if re.match(rf"v{reg}[,\s]", x.out + " ")
                         and not x.op.startswith("invoke-")]
            check(not clobbered, "the register is not overwritten before the return", str(clobbered))

    finish()


def finish():
    print()
    if failures:
        print(f"{len(failures)} FAILED: the patch would throw PatchException on this build")
        sys.exit(1)
    print("every resolver matches on this dex")


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "dex")
