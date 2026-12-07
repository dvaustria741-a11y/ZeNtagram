"""
Androguard mirror of the NoteThemeProbe hook in patches/.../creation/NoteComboColorPatch.kt, run on
the real classes*.dex of Instagram 457.0.0.55.73. It checks what the probe relies on: the theme
constructor's parameter types, that every parameter lands in the field the probe names, and that
p1 to p12 are consecutive registers for a range invoke. Nothing here is a source of truth: the
Kotlin is. Keep them in step.

    pip install androguard
    unzip base.apkm base.apk && unzip base.apk 'classes*.dex' -d dex
    python3 tests/mirror/note_theme_probe_mirror.py dex
"""
import glob
import os
import re
import sys

from loguru import logger

logger.remove()
from androguard.core.dex import DEX  # noqa: E402

THEME = "Lcom/instagram/direct/inbox/notes/models/domain/notecustomtheme/NoteCustomTheme;"
STRING, LIST = "Ljava/lang/String;", "Ljava/util/List;"

# Field that holds each constructor parameter p1..p12, as the probe names them.
EXPECTED_FIELDS = [
    ("activation type", "A00"), ("effect activation type", "A01"), ("font", "A02"),
    ("attribution", "A03"), ("number of uses", "A04"), ("background hex", "A05"),
    ("custom emoji", "A06"), ("customization id", "A07"), ("secondary text hex", "A08"),
    ("stroke hex", "A09"), ("text hex", "A0A"), ("gradient hexes", "A0B"),
]
failures = []


def check(name, ok, detail=""):
    print(("PASS " if ok else "FAIL ") + name + (" :: " + str(detail) if detail != "" else ""))
    if not ok:
        failures.append(name)
    return ok


def find_class(dex_dir, name):
    for path in sorted(glob.glob(os.path.join(dex_dir, "classes*.dex")), key=lambda p: (len(p), p)):
        dex = DEX(open(path, "rb").read())
        for cls in dex.get_classes():
            if cls.get_name() == name:
                return cls
    return None


def params(descriptor):
    inner = descriptor.replace(" ", "")[1:descriptor.replace(" ", "").index(")")]
    return re.findall(r"\[*(?:L[^;]+;|[A-Z])", inner)


def main(dex_dir):
    cls = find_class(dex_dir, THEME)
    if not check("class NoteCustomTheme", cls is not None):
        return
    ctors = [m for m in cls.get_methods() if m.get_name() == "<init>" and len(params(m.get_descriptor())) == 12]
    if not check("one constructor with 12 parameters", len(ctors) == 1, len(ctors)):
        return
    ctor = ctors[0]
    types = params(ctor.get_descriptor())
    check("parameters 6 to 11 are String", all(t == STRING for t in types[5:11]), types[5:11])
    check("parameter 12 is List", types[11] == LIST, types[11])
    code = ctor.get_code()
    check("12 parameters + this, no locals (p1..p12 are v1..v12)",
          code.get_registers_size() == 13 and code.get_ins_size() == 13,
          "registers=%d ins=%d" % (code.get_registers_size(), code.get_ins_size()))

    # The constructor's stores: iput-object vN, v0, Class->FIELD. N is the parameter register.
    stores = {}
    for ins in code.get_bc().get_instructions():
        if ins.get_name() == "iput-object":
            out = ins.get_output()
            reg = int(re.match(r"v(\d+)", out).group(1))
            stores[reg] = out.split("->")[1].split(" ")[0]
    for index, (label, field) in enumerate(EXPECTED_FIELDS, start=1):
        check("p%d (%s) is stored in %s" % (index, label, field), stores.get(index) == field, stores.get(index))


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "dex")
    print("\n%d failure(s)" % len(failures))
    sys.exit(1 if failures else 0)
