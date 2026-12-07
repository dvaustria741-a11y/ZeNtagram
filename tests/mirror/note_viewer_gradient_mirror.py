"""
Androguard mirror of every resolver in patches/.../creation/NoteViewerGradientPatch.kt, run on the
real classes*.dex of Instagram 457.0.0.55.73. Each step prints PASS/FAIL with what it found, so a
failure shows which lookup the patch would throw on. Nothing here is a source of truth: the
Kotlin is. Keep them in step.

    pip install androguard
    unzip base.apkm base.apk && unzip base.apk 'classes*.dex' -d dex
    python3 tests/mirror/note_viewer_gradient_mirror.py dex
"""
import glob
import os
import re
import sys

from loguru import logger

logger.remove()
from androguard.core.dex import DEX  # noqa: E402

THEME = "Lcom/instagram/direct/inbox/notes/models/domain/notecustomtheme/NoteCustomTheme;"
FUNCTION3 = "Lkotlin/jvm/functions/Function3;"
STATIC = 0x8
failures = []


def check(name, ok, detail=""):
    print(("PASS " if ok else "FAIL ") + name + (" :: " + str(detail) if detail != "" else ""))
    if not ok:
        failures.append(name)
    return ok


def sig(descriptor):
    return descriptor.replace(" ", "")


def params(descriptor):
    inner = sig(descriptor)[1:sig(descriptor).index(")")]
    return re.findall(r"\[*(?:L[^;]+;|[A-Z])", inner)


def wrapper_shape(p):
    return (len(p) == 9 and p[2] == THEME and p[3] == FUNCTION3 and p[4:6] == ["I", "I"] and p[6:] == ["Z", "Z", "Z"])


def bubble_shape(p):
    return (len(p) == 17 and p[4] == THEME and p[7] == FUNCTION3 and p[9:12] == ["I", "I", "I"]
            and all(x == "Z" for x in p[12:17]))


def main(dex_dir):
    wrappers = []
    theme_lists = None
    color_ctor = None
    for path in sorted(glob.glob(os.path.join(dex_dir, "classes*.dex")), key=lambda p: (len(p), p)):
        dex = DEX(open(path, "rb").read())
        for cls in dex.get_classes():
            for method in cls.get_methods():
                d = sig(method.get_descriptor())
                if (method.get_access_flags() & STATIC) and d.endswith(")V") and wrapper_shape(params(d)):
                    code = method.get_code()
                    calls = []
                    off = 0
                    for ins in code.get_bc().get_instructions():
                        if ins.get_name() == "invoke-static/range":
                            out = ins.get_output()
                            m = re.search(r"v(\d+) \.\.\. v(\d+), (\S+)->(\S+)\((.*)\)", out)
                            if m:
                                p = re.findall(r"\[*(?:L[^;]+;|[A-Z])", m.group(5).replace(" ", ""))
                                if bubble_shape(p):
                                    calls.append((off, int(m.group(1)), p))
                        off += ins.get_length() // 2
                    wrappers.append((cls.get_name(), method.get_name(), calls))
            if cls.get_name() == THEME:
                theme_lists = [f.get_name() for f in cls.get_fields() if f.get_descriptor() == "Ljava/util/List;"]
            if cls.get_name() == "LX/04sU;":
                color_ctor = [sig(m.get_descriptor()) for m in cls.get_methods() if m.get_name() == "<init>"]

    if not check("one bubble wrapper", len(wrappers) == 1, [(c, m) for c, m, _ in wrappers]):
        return
    _, _, calls = wrappers[0]
    if not check("one range call into the bubble", len(calls) == 1, calls):
        return
    offset, start, p = calls[0]
    print("call at 0x%04x, start v%d: theme v%d, list slot v%d, color param %s" % (offset, start, start + 4, start + 8, p[2]))
    check("list slot reachable", start + 8 <= 255)
    check("theme has exactly one List field", theme_lists is not None and len(theme_lists) == 1, theme_lists)
    check("color class has a (J)V constructor", color_ctor is not None and "(J)V" in color_ctor, color_ctor)
    print("color class at run time: X.%s" % p[2][1:-1].split("/")[-1][0:])


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "dex")
    print("\n%d failure(s)" % len(failures))
    sys.exit(1 if failures else 0)
