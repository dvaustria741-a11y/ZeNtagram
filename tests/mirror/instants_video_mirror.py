"""
Androguard mirror of the video resolver in patches/.../instants/InstantsGalleryPatch.kt (the
onVideoRecorded$2 constructor that takes the recorded java.io.File), run on the real classes*.dex of
Instagram 457.0.0.55.73. Each step prints PASS/FAIL with what it found, so a failure shows which
lookup the patch would throw on. Nothing here is a source of truth: the Kotlin is. Keep them in step.

    pip install androguard
    unzip base.apkm base.apk && unzip base.apk 'classes*.dex' -d dex
    python3 tests/mirror/instants_video_mirror.py dex
"""
import glob
import os
import sys

from loguru import logger

logger.remove()
from androguard.core.dex import DEX  # noqa: E402

VIDEO_COROUTINE = "Lcom/instagram/quicksnap/camera/domain/QuickSnapCameraViewModel$onVideoRecorded$2;"
FILE = "Ljava/io/File;"
failures = []


def check(name, ok, detail=""):
    print(("PASS " if ok else "FAIL ") + name + (" :: " + str(detail) if detail != "" else ""))
    if not ok:
        failures.append(name)
    return ok


def check_audio_gate(compose):
    """The audio gate: exactly one call to 03dB.A0R(UserSession)Z in 0hLz, directly followed by move-result."""
    if not check("class " + COMPOSE, compose is not None, compose[0] if compose else "missing"):
        return
    calls = []
    for m in compose[1].get_methods():
        if m.get_code() is None:
            continue
        body = list(m.get_instructions())
        for i, ins in enumerate(body):
            if ins.get_name().startswith("invoke-static") and GATE in ins.get_output().replace(" ", ""):
                nxt = body[i + 1] if i + 1 < len(body) else None
                calls.append((m.get_name(), i, nxt.get_name() if nxt else None, nxt.get_output() if nxt else None))
    check("exactly one audio gate call in " + COMPOSE, len(calls) == 1, calls)
    check("the gate call is followed by move-result (boolean, not move-result-object)",
          len(calls) == 1 and calls[0][2] == "move-result", calls)


def check_muted_default(dex_dir):
    """The viewer player state factory: exactly one call to 000H.A1G(Object,Object)Z in 0nxY, then move-result."""
    calls = []
    present = False
    for path in sorted(glob.glob(os.path.join(dex_dir, "classes*.dex")), key=lambda p: (len(p), p)):
        with open(path, "rb") as handle:
            dex = DEX(handle.read())
        for cls in dex.get_classes():
            if cls.get_name() != "LX/0nxY;":
                continue
            present = True
            for m in cls.get_methods():
                if m.get_code() is None:
                    continue
                body = list(m.get_instructions())
                for i, ins in enumerate(body):
                    if ins.get_name().startswith("invoke-static") and \
                            "LX/000H;->A1G(Ljava/lang/Object;Ljava/lang/Object;)Z" in ins.get_output().replace(" ", ""):
                        nxt = body[i + 1] if i + 1 < len(body) else None
                        calls.append((m.get_name(), i, nxt.get_name() if nxt else None, nxt.get_output() if nxt else None))
    check("class LX/0nxY;", present)
    check("exactly one muted default call in LX/0nxY;", len(calls) == 1, calls)
    check("the muted default call is followed by move-result", len(calls) == 1 and calls[0][2] == "move-result", calls)


def split_params(descriptor):
    params = descriptor[1:].split(")")[0]
    i = 0
    out = []
    while i < len(params):
        j = i
        while params[j] == "[":
            j += 1
        if params[j] == "L":
            j = params.index(";", j)
        out.append(params[i:j + 1])
        i = j + 1
    return out


COMPOSE = "LX/0hLz;"
GATE = "LX/03dB;->A0R(Lcom/instagram/common/session/UserSession;)Z"


def main(dex_dir):
    found = None
    compose = None
    for path in sorted(glob.glob(os.path.join(dex_dir, "classes*.dex")), key=lambda p: (len(p), p)):
        with open(path, "rb") as handle:
            dex = DEX(handle.read())
        for cls in dex.get_classes():
            if cls.get_name() == VIDEO_COROUTINE:
                found = (os.path.basename(path), cls)
            if cls.get_name() == COMPOSE:
                compose = (os.path.basename(path), cls)
    check_audio_gate(compose)
    check_muted_default(dex_dir)
    if not check("class " + VIDEO_COROUTINE, found is not None, found[0] if found else "missing"):
        return
    ctors = [m for m in found[1].get_methods() if m.get_name() == "<init>"]
    matching = []
    for m in ctors:
        params = split_params(m.get_descriptor().replace(" ", ""))
        if len(params) > 6 and params[6] == FILE and params.count(FILE) == 1:
            matching.append((m, params))
    check("exactly one constructor takes a File as 7th parameter", len(matching) == 1,
          [m.get_descriptor().replace(" ", "") for m in ctors])
    if len(matching) == 1:
        params = matching[0][1]
        check("the six parameters before the File are references (so the File is p7)",
              all(p.startswith("L") for p in params[:6]), params[:7])
        check("the parameter after the File is a java.lang.Float (p8, an object)", len(params) > 7 and params[7] == "Ljava/lang/Float;", params[:9])
    check("the hook register p7 is a single-width register (File is an object)", params[6] == FILE)


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit("usage: instants_video_mirror.py <dir with classes*.dex>")
    main(sys.argv[1])
    print()
    print("FAILED: " + ", ".join(failures) if failures else "ALL PASS")
    sys.exit(1 if failures else 0)
