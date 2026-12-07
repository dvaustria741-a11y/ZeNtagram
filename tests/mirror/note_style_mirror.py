"""
Androguard mirror of every resolver in patches/.../creation/NoteStylePatch.kt, plus the lookups
the extension's NoteActivation relies on (activation enum, its wire value, the constructor), run on the real
classes*.dex of Instagram 457.0.0.55.73. Each step prints PASS/FAIL with what it found, so a
failure shows which lookup the patch would throw on. Nothing here is a source of truth: the
Kotlin is. Keep them in step.

    pip install androguard
    unzip base.apkm base.apk && unzip base.apk 'classes*.dex' -d dex
    python3 tests/mirror/note_style_mirror.py dex
"""
import glob
import os
import re
import sys

from loguru import logger

logger.remove()
from androguard.core.dex import DEX  # noqa: E402

REQUEST, CUSTOMIZATION, FONT_KEY = "CreateInboxTrayItemRequest", "note_customization", "font_style"
THEME = "Lcom/instagram/direct/inbox/notes/models/domain/notecustomtheme/NoteCustomTheme;"
STRING = "Ljava/lang/String;"
THEME_STRINGS, EMOJI_AT, TEXT_AT, SECONDARY_AT, THEME_CTOR_PARAMS = 5, 1, 3, 4, 12
USER_LED = "user_led_customization"
FIELD = re.compile(r"(L[^;\s]+;)->(\S+)\s+(\S+)$")
REGS = re.compile(r"^((?:v\d+(?:, )?)+)")

failures = []


def check(ok, what, detail=""):
    print(("PASS  " if ok else "FAIL  ") + what + (f"  [{detail}]" if detail else ""))
    if not ok:
        failures.append(what)
    return ok


def param_types(descriptor):
    inner = descriptor[1:descriptor.index(")")].replace(" ", "")
    out, i = [], 0
    while i < len(inner):
        start = i
        while inner[i] == "[":
            i += 1
        i = inner.index(";", i) + 1 if inner[i] == "L" else i + 1
        out.append(inner[start:i])
    return out


def regs(output):
    m = REGS.match(output)
    return [int(r[1:]) for r in m.group(1).rstrip(", ").split(", ")] if m else []


def const_string(output):
    m = re.search(r'["\']([^"\']*)["\']\s*$', output)
    return m.group(1) if m else None


def listing(method):
    code = method.get_code()
    return [(i.get_name(), i.get_output()) for i in code.get_bc().get_instructions()] if code else []


def load_matching(paths, *needles):
    """Parse only the dex files whose raw bytes hold every needle: all 33 at once do not fit in memory."""
    out = []
    for path in paths:
        raw = open(path, "rb").read()
        if all(n.encode() in raw for n in needles):
            out.append(DEX(raw))
        del raw
    return out


def main(dex_dir):
    paths = sorted(glob.glob(os.path.join(dex_dir, "classes*.dex")))
    check(bool(paths), "dex files found", f"{len(paths)} in {dex_dir}")

    # 1. The one method that builds the request.
    owners = []
    for dex in load_matching(paths, REQUEST, CUSTOMIZATION, FONT_KEY):
        for cls in dex.get_classes():
            for method in cls.get_methods():
                strings = {const_string(o) for n, o in listing(method) if n.startswith("const-string")}
                if {REQUEST, CUSTOMIZATION, FONT_KEY} <= strings:
                    owners.append((cls, method))
    if not check(len(owners) == 1, "one request method", str([(c.get_name(), m.get_name()) for c, m in owners])):
        return
    cls, method = owners[0]
    insns = listing(method)

    # 2. The font put.
    key_at = [i for i, (n, o) in enumerate(insns) if n.startswith("const-string") and const_string(o) == FONT_KEY]
    check(len(key_at) == 1, "one font_style key", str(key_at))
    key_reg = regs(insns[key_at[0]][1])[0]
    put_name, put_out = insns[key_at[0] + 1]
    put_regs = regs(put_out)
    font_ok = put_name == "invoke-static" and len(put_regs) == 3 and put_regs[2] == key_reg
    check(font_ok, "font put follows the key", f"{put_out[:80]}")
    font_put, font_value = key_at[0] + 1, put_regs[1]

    # 3. The theme string reads and their puts.
    def reads(i):
        n, o = insns[i]
        m = FIELD.search(o)
        return n == "iget-object" and m and m.group(1) == THEME and m.group(3) == STRING

    strings_at = [i for i in range(len(insns)) if reads(i)]
    check(len(strings_at) == THEME_STRINGS, "five NoteCustomTheme string reads", str(strings_at))

    def put_for(read_at):
        value = regs(insns[read_at][1])[0]
        for i in range(read_at + 1, min(read_at + 11, len(insns))):
            r = regs(insns[i][1])
            if insns[i][0] == "invoke-static" and len(r) == 3 and r[1] == value:
                return i, value
        return None, value

    emoji_put, emoji_value = put_for(strings_at[EMOJI_AT])
    text_put, text_value = put_for(strings_at[TEXT_AT])
    sec_put, sec_value = put_for(strings_at[SECONDARY_AT])
    check(None not in (emoji_put, text_put, sec_put) and emoji_put < text_put < sec_put < font_put,
          "puts in emoji, text, secondary, font order", f"{emoji_put} {text_put} {sec_put} {font_put}")
    check(all(r <= 15 for r in (font_value, text_value, sec_value, emoji_value)), "value registers reachable",
          f"v{emoji_value} v{text_value} v{sec_value} v{font_value}")

    # 3b. The theme load, its null check, and the constructor.
    loads = [i for i, (n, o) in enumerate(insns)
             if n == "iget-object" and FIELD.search(o) and FIELD.search(o).group(1) == cls.get_name()
             and FIELD.search(o).group(3) == THEME]
    check(len(loads) == 1 and loads[0] < strings_at[0], "one theme load before the reads", str(loads))
    reg = regs(insns[loads[0]][1])[0]
    check(reg <= 15, "theme register reachable", f"v{reg}")
    check(any(n == "if-eqz" and regs(o)[0] == reg for n, o in insns[loads[0] + 1:strings_at[0]]),
          "null check of the theme before its fields", f"v{reg}")

    theme_cls = next(c for d in load_matching(paths, "NoteThemeAttributionInfo;", THEME)
                     for c in d.get_classes() if c.get_name() == THEME)
    ctors = [m for m in theme_cls.get_methods()
             if m.get_name() == "<init>" and len(param_types(m.get_descriptor())) == THEME_CTOR_PARAMS
             and all(t.startswith("L") for t in param_types(m.get_descriptor()))]
    check(len(ctors) == 1, "one 12-reference-parameter constructor", str([m.get_descriptor()[:60] for m in ctors]))

    # 3c. A theme without an activation type is skipped: the A00 read is null checked, and the
    # branch must leave the block, so the extension has to give its theme an activation type.
    act_at = next((i for i, (n, o) in enumerate(insns) if n == "iget-object" and FIELD.search(o)
                   and FIELD.search(o).group(1) == THEME and FIELD.search(o).group(2) == "A00"), None)
    check(act_at is not None and act_at < strings_at[0], "activation type read before the string reads", str(act_at))
    act_reg = regs(insns[act_at][1])[0]
    skips = [n for n, o in insns[act_at + 1:act_at + 3] if n == "if-eqz" and regs(o)[0] == act_reg]
    check(len(skips) == 1, "activation null check right after its read", str(insns[act_at + 1][1][:50]))
    act_type = FIELD.search(insns[act_at][1]).group(3)
    ctor_params = param_types(ctors[0].get_descriptor())
    check(ctor_params[0] == act_type, "constructor's first parameter is the activation enum",
          f"{ctor_params[0]} vs {act_type}")
    act_cls = next(c for d in load_matching(paths, "NoteActivationType_unspecified", act_type)
                   for c in d.get_classes() if c.get_name() == act_type)
    check(act_cls.get_superclassname() == "Ljava/lang/Enum;", "activation type is an enum", act_cls.get_superclassname())
    act_clinit = next(m for m in act_cls.get_methods() if m.get_name() == "<clinit>")
    act_consts = [const_string(o) for n, o in listing(act_clinit) if n.startswith("const-string")]
    check(act_consts.count(USER_LED) == 1, "one activation constant with the wire value", USER_LED)
    at = act_consts.index(USER_LED)
    check(act_consts[at + 1] == "USER_LED_CUSTOMIZATION", "its name follows the wire value", str(act_consts[at + 1]))
    wire_fields = [f for f in act_cls.get_fields() if "static" not in f.get_access_flags_string()
                   and f.get_descriptor() == STRING]
    check(len(wire_fields) == 1, "one instance String field holds the wire value",
          str([f.get_name() for f in wire_fields]))

    # 4. The font strings the extension offers are exactly the app's own enum values.
    font_load = next(o for n, o in insns if n == "iget-object" and FIELD.search(o)
                     and FIELD.search(o).group(1) == THEME and FIELD.search(o).group(2) == "A02")
    enum_type = FIELD.search(font_load).group(3)
    enum_cls = next(c for d in load_matching(paths, "NoteFontStyle_unspecified", enum_type)
                    for c in d.get_classes() if c.get_name() == enum_type)
    clinit = next(m for m in enum_cls.get_methods() if m.get_name() == "<clinit>")
    consts = [const_string(o) for n, o in listing(clinit) if n.startswith("const-string")]
    wire = [c for c in consts if c and c.islower() and c.isalpha()]
    java = open(os.path.join(os.path.dirname(__file__), "..", "..", "extensions", "extension", "src", "main",
                             "java", "com", "feurstagram", "extension", "NoteStyleOverride.java")).read()
    offered = re.search(r"FONT_VALUES = \{(.*?)\};", java, re.S).group(1)
    offered = [v for v in re.findall(r'"([^"]*)"', offered) if v]
    check(sorted(offered) == sorted(wire), "extension fonts equal the enum's wire values", f"{offered} vs {wire}")


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "dex")
    print("\nALL PASS" if not failures else f"\n{len(failures)} FAILED: {failures}")
    sys.exit(1 if failures else 0)
