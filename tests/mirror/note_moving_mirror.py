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
GRADIENT_SETTER = "setGradientBackground"
THEME_SETTER = "setColorCustomTheme"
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

                    break
            if found is not None:
                break
        if not check("class " + type_name, found is not None):
            continue
        setters = [d for d, flags in found if d == "(I)V" and not (flags & STATIC)]
        check("one non-static %s(I)V" % SETTER, len(setters) == 1, found)


def find_class(dex_dir, name):
    for path in sorted(glob.glob(os.path.join(dex_dir, "classes*.dex")), key=lambda p: (len(p), p)):
        dex = DEX(open(path, "rb").read())
        for cls in dex.get_classes():
            if cls.get_name() == name:
                return cls
    return None


def gradient_hook(dex_dir):
    """Mirror of the second half of NoteMovingColorPatch: the tray bubble's gradient setter."""
    cls = find_class(dex_dir, BUBBLE_VIEWS[0])
    if not check("class " + BUBBLE_VIEWS[0], cls is not None):
        return
    setters = [m for m in cls.get_methods()
               if m.get_name() == GRADIENT_SETTER
               and m.get_descriptor().replace(" ", "") == "(Ljava/util/List;)V"
               and not (m.get_access_flags() & STATIC)]
    if not check("one non-static %s(List)V" % GRADIENT_SETTER, len(setters) == 1, len(setters)):
        return
    code = setters[0].get_code()
    check("p0 and p1 fit a non-range invoke (registers <= 16)", code.get_registers_size() <= 16,
          "registers=%d ins=%d" % (code.get_registers_size(), code.get_ins_size()))
    check("this method has exactly p0 and p1 as parameters", code.get_ins_size() == 2, code.get_ins_size())

    # Why the hook is needed: the theme setter reaches the gradient setter and, on that path,
    # does not call setBubbleBackgroundColor before it. Print the two call orders.
    theme = [m for m in cls.get_methods() if m.get_name() == THEME_SETTER]
    if not check("one %s on the tray bubble" % THEME_SETTER, len(theme) == 1, len(theme)):
        return
    calls = []
    for ins in theme[0].get_code().get_bc().get_instructions():
        out = ins.get_output()
        if ins.get_name().startswith("invoke") and "NoteBubbleView;->" in out:
            calls.append(out.split("->")[1].split("(")[0])
    check("%s calls %s" % (THEME_SETTER, GRADIENT_SETTER), GRADIENT_SETTER in calls, calls)
    check("%s calls %s too, on its solid path" % (THEME_SETTER, SETTER), SETTER in calls, calls)
    first_gradient = calls.index(GRADIENT_SETTER) if GRADIENT_SETTER in calls else -1
    first_setter = calls.index(SETTER) if SETTER in calls else -1
    print("INFO  call order in the file: gradient at %d, solid at %d (the two sit on different branches)"
          % (first_gradient, first_setter))


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "dex")
    gradient_hook(sys.argv[1] if len(sys.argv) > 1 else "dex")
    print("\n%d failure(s)" % len(failures))
    sys.exit(1 if failures else 0)
