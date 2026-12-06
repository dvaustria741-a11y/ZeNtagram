"""
Androguard mirror of every resolver in patches/.../creation/NoteMovingColorPatch.kt, run on the
real classes*.dex of Instagram 457.0.0.55.73. Each step prints PASS/FAIL with what it found, so a
failure shows which lookup the patch would throw on. Nothing here is a source of truth: the
Kotlin is. Keep them in step.

    pip install androguard
    unzip base.apkm base.apk && unzip base.apk 'classes*.dex' -d dex
    python3 tests/mirror/note_moving_mirror.py dex
"""
import glob
import os
import sys

from loguru import logger

logger.remove()
from androguard.core.dex import DEX  # noqa: E402

BUBBLE_VIEWS = [
    "Lcom/instagram/direct/inbox/notes/ui/NoteBubbleView;",
    "Linstagram/features/direct/inbox/notes/creation/presentation/view/NotesCreationBubbleView;",
]
SETTER = "setBubbleBackgroundColor"
GRADIENT = "setGradientBackground"
STATIC = 0x8
failures = []


def check(name, ok, detail=""):
    print(("PASS " if ok else "FAIL ") + name + (" :: " + str(detail) if detail != "" else ""))
    if not ok:
        failures.append(name)
    return ok


def main(dex_dir):
    for type_name in BUBBLE_VIEWS:
        found = None
        for path in sorted(glob.glob(os.path.join(dex_dir, "classes*.dex")), key=lambda p: (len(p), p)):
            dex = DEX(open(path, "rb").read())
            for cls in dex.get_classes():
                if cls.get_name() == type_name:
                    found = [(m.get_descriptor().replace(" ", ""), m.get_access_flags())
                             for m in cls.get_methods() if m.get_name() == SETTER]
                    if type_name == BUBBLE_VIEWS[0]:
                        gradient = [m.get_descriptor().replace(" ", "")
                                    for m in cls.get_methods() if m.get_name() == GRADIENT]
                        check("one %s(List)V on the tray bubble" % GRADIENT,
                              gradient == ["(Ljava/util/List;)V"], gradient)
                    break
            if found is not None:
                break
        if not check("class " + type_name, found is not None):
            continue
        setters = [d for d, flags in found if d == "(I)V" and not (flags & STATIC)]
        check("one non-static %s(I)V" % SETTER, len(setters) == 1, found)


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "dex")
    print("\n%d failure(s)" % len(failures))
    sys.exit(1 if failures else 0)
