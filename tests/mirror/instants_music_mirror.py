"""
Androguard mirror of every resolver in patches/.../instants/InstantsMusicPatch.kt and of every
Instagram name used by extensions/.../InstantsMusic.java (its Build block), run on the real
classes*.dex of Instagram 457.0.0.55.73. Each step prints PASS/FAIL with what it found, so a failure
shows which lookup the patch or the extension would fail on. Nothing here is a source of truth: the
Kotlin and the Java are. Keep them in step.

    pip install androguard
    unzip base.apkm base.apk && unzip base.apk 'classes*.dex' -d dex
    python3 tests/mirror/instants_music_mirror.py dex
"""
import glob
import os
import sys

from loguru import logger

logger.remove()
from androguard.core.dex import DEX  # noqa: E402

STATIC = 0x8
PUBLIC = 0x1

# Patch constants
PENDING_FACTORY = "LX/03hY;"
PENDING_MEDIA = "LX/05eY;"
MEDIUM = "Lcom/instagram/common/gallery/Medium;"
# Extension Build constants, as dex descriptors
PICKER = "LX/0KLh;"
DELEGATE = "LX/0Wms;"
PRODUCT = "LX/03XM;"
ENTRY = "LX/0Le4;"
TRACK_TYPE = "Lcom/instagram/music/common/constants/AudioTrackType;"
IMMUTABLE_LIST = "Lcom/google/common/collect/ImmutableList;"
SHEET_STATICS = "LX/024Q;"
SHEET_BUILDER = "LX/0LFN;"
SHEET = "LX/0G84;"
TRACK_IFACE = "LX/0Omm;"
CONVERTER = "LX/0KVs;"
OVERLAY = "Lcom/instagram/unifieddatamodel/audio/AudioOverlayTrack;"
INFO_BUILDER = "LX/069f;"
ASSET = "Lcom/instagram/music/common/model/MusicAssetModel;"
INFO_IFACE = "Lcom/instagram/api/schemas/FlattenedMusicInfoIntf;"
INFO_IMPL = "Lcom/instagram/api/schemas/FlattenedMusicInfo;"
VIEW_MODEL = "Lcom/instagram/quicksnap/camera/domain/QuickSnapCameraViewModel;"
SESSION = "Lcom/instagram/common/session/UserSession;"

WANT = {
    PENDING_FACTORY, PENDING_MEDIA, PICKER, DELEGATE, PRODUCT, ENTRY, TRACK_TYPE, IMMUTABLE_LIST,
    SHEET_STATICS, SHEET_BUILDER, SHEET, TRACK_IFACE, CONVERTER, OVERLAY, INFO_BUILDER, ASSET,
    INFO_IFACE, INFO_IMPL, VIEW_MODEL,
}
failures = []


def d(member):
    """Descriptor without the spaces androguard puts between parameters."""
    return member.get_descriptor().replace(" ", "")


def check(name, ok, detail=""):
    print(("PASS " if ok else "FAIL ") + name + (" :: " + str(detail) if detail != "" else ""))
    if not ok:
        failures.append(name)
    return ok


def enum_names(cls):
    """Field name to the last const-string before its sput-object in <clinit>: the enum constant's name."""
    out = {}
    for m in cls.get_methods():
        if m.get_name() != "<clinit>" or m.get_code() is None:
            continue
        last = None
        for ins in m.get_instructions():
            o = ins.get_output()
            if ins.get_name().startswith("const-string"):
                last = o.split(",", 1)[-1].strip().strip('"')
            elif ins.get_name() == "sput-object" and "->" in o:
                out[o.split("->")[1].split()[0]] = last
    return out


def load(dex_dir):
    found = {}
    paths = sorted(glob.glob(os.path.join(dex_dir, "classes*.dex")), key=lambda p: (len(p), p))
    for path in paths:
        with open(path, "rb") as handle:
            dex = DEX(handle.read())
        for cls in dex.get_classes():
            if cls.get_name() in WANT:
                found[cls.get_name()] = (os.path.basename(path), cls)
    return found


def methods(cls, name):
    return [m for m in cls.get_methods() if m.get_name() == name]


def field(cls, name):
    return next((f for f in cls.get_fields() if f.get_name() == name), None)


def main(dex_dir):
    found = load(dex_dir)
    for name in sorted(WANT):
        check("class " + name, name in found, found[name][0] if name in found else "missing")
    if len(found) != len(WANT):
        return

    # --- Patch: the two builder call sites in X.03hY.A04 ---------------------------------
    factory = found[PENDING_FACTORY][1]
    enqueue = [m for m in methods(factory, "A04")
               if d(m).endswith(")V") and len(list(_split_params(d(m)[1:].split(")")[0]))) == 1]
    check("03hY.A04 is unique with one argument", len(enqueue) == 1, [d(m) for m in methods(factory, "A04")])
    if len(enqueue) == 1:
        body = list(enqueue[0].get_instructions())
        sites = []
        for i, ins in enumerate(body):
            if not ins.get_name().startswith("invoke-static"):
                continue
            out = ins.get_output()
            if (PENDING_FACTORY + "->") not in out or ("(" + MEDIUM + ")" + PENDING_MEDIA) not in out:
                continue
            nxt = body[i + 1] if i + 1 < len(body) else None
            ok = nxt is not None and nxt.get_name() == "move-result-object"
            sites.append((i, out.split("->")[1].split()[0], nxt.get_output() if nxt else None))
            check("builder call %d is followed by move-result-object" % i, ok, nxt.get_name() if nxt else "end")
        check("exactly 2 pending media builder calls", len(sites) == 2, sites)
        check("the two calls are the A00 and A01 builders", sorted(s[1].split("(")[0] for s in sites) == ["A00", "A01"], sites)
    check("05eY.A0Y(FlattenedMusicInfoIntf)V is public",
          any(d(m) == "(" + INFO_IFACE + ")V" and (m.get_access_flags() & PUBLIC)
              for m in methods(found[PENDING_MEDIA][1], "A0Y")))

    # --- Extension: the picker and its delegate -------------------------------------------
    picker = found[PICKER][1]
    a03 = [m for m in methods(picker, "A03") if (m.get_access_flags() & STATIC)
           and d(m).startswith("(" + ENTRY)]
    check("0KLh.A03 static, first parameter 0Le4", len(a03) == 1, [d(m) for m in a03])
    if a03:
        params = d(a03[0]).split(")")[0][1:]
        check("0KLh.A03 has 6 parameters, last boolean",
              params.endswith("Z") and sum(1 for _ in _split_params(params)) == 6, d(a03[0]))
        check("0KLh.A03 returns the picker", d(a03[0]).endswith(")" + PICKER), d(a03[0]))
        check("0KLh.A03 parameters are entry, ImmutableList, product, UserSession, String, boolean",
              list(_split_params(params)) == [ENTRY, IMMUTABLE_LIST, PRODUCT, SESSION, "Ljava/lang/String;", "Z"],
              list(_split_params(params)))
    f = field(picker, "A0B")
    check("0KLh.A0B field is the delegate", f is not None and d(f) == DELEGATE,
          d(f) if f else None)
    delegate = found[DELEGATE][1]
    check("0Wms is a public interface", "interface" in delegate.get_access_flags_string()
          and "public" in delegate.get_access_flags_string(), delegate.get_access_flags_string())
    check("0Wms.FyU exists", len(methods(delegate, "FyU")) == 1, [d(m) for m in methods(delegate, "FyU")])
    fyu = methods(delegate, "FyU")
    check("0Wms.FyU first parameter is the track interface",
          bool(fyu) and d(fyu[0]).startswith("(" + TRACK_IFACE), d(fyu[0]) if fyu else None)
    check("0Wms.FyU has no primitive-only trap: returns V", bool(fyu) and d(fyu[0]).endswith(")V"))

    # --- Notes constants ------------------------------------------------------------------
    products = enum_names(found[PRODUCT][1])
    entries = enum_names(found[ENTRY][1])
    check("03XM.A0R is MUSIC_NOTES", products.get("A0R") == "MUSIC_NOTES", products.get("A0R"))
    check("0Le4.A07 is CHOOSE_MUSIC_ON_NOTES", entries.get("A07") == "CHOOSE_MUSIC_ON_NOTES", entries.get("A07"))
    types = enum_names(found[TRACK_TYPE][1])
    check("AudioTrackType.A03 exists and is REACTIVE", types.get("A03") == "REACTIVE", types.get("A03"))
    lists = methods(found[IMMUTABLE_LIST][1], "of")
    check("ImmutableList.of(Object) exists",
          any(d(m) == "(Ljava/lang/Object;)" + IMMUTABLE_LIST and (m.get_access_flags() & STATIC)
              for m in lists), [d(m) for m in lists][:6])

    # --- Bottom sheet ---------------------------------------------------------------------
    a0u = [m for m in methods(found[SHEET_STATICS][1], "A0U") if (m.get_access_flags() & STATIC)
           and d(m).endswith("Z)" + SHEET_BUILDER)]
    check("024Q.A0U(session, Z) returns 0LFN", len(a0u) >= 1, [d(m) for m in methods(found[SHEET_STATICS][1], "A0U")])
    builder = found[SHEET_BUILDER][1]
    for fname, desc in (("A1F", "Z"), ("A02", "F"), ("A0X", "LX/0Kgz;"), ("A1s", "Z")):
        fld = field(builder, fname)
        check("0LFN." + fname + " is " + desc, fld is not None and d(fld) == desc,
              d(fld) if fld else None)
    check("0LFN.A01()0G84 exists", any(d(m) == "()" + SHEET for m in methods(builder, "A01")))
    sheet = found[SHEET][1]
    check("0G84.A05(Context, Fragment) returns 0G84 and is public",
          any(d(m) == "(Landroid/content/Context;Landroidx/fragment/app/Fragment;)" + SHEET
              and (m.get_access_flags() & PUBLIC) for m in methods(sheet, "A05")))
    check("0G84.A09()V exists and is public",
          any(d(m) == "()V" and (m.get_access_flags() & PUBLIC) for m in methods(sheet, "A09")))
    check("0Kgz is implemented by the picker (the sheet content type)",
          "LX/0Kgz;" in picker.get_interfaces() or picker.get_superclassname() == "LX/0Kgz;",
          (picker.get_superclassname(), picker.get_interfaces()))

    # --- Track conversion -----------------------------------------------------------------
    conv = [m for m in methods(found[CONVERTER][1], "A00") if (m.get_access_flags() & STATIC)
            and d(m) == "(" + TRACK_IFACE + "I)" + OVERLAY]
    check("0KVs.A00(0Omm, I) returns AudioOverlayTrack, static", len(conv) == 1,
          [d(m) for m in methods(found[CONVERTER][1], "A00")])
    overlay = found[OVERLAY][1]
    check("AudioOverlayTrack.A0A is MusicAssetModel",
          field(overlay, "A0A") is not None and field(overlay, "A0A").get_descriptor() == ASSET,
          field(overlay, "A0A").get_descriptor() if field(overlay, "A0A") else None)
    for fname in ("A03", "A04"):
        fld = field(overlay, fname)
        check("AudioOverlayTrack." + fname + " is Integer or int",
              fld is not None and d(fld) in ("I", "Ljava/lang/Integer;"),
              d(fld) if fld else None)
    build = [m for m in methods(found[INFO_BUILDER][1], "A04") if (m.get_access_flags() & STATIC)
             and d(m) == "(" + ASSET + "Ljava/lang/Integer;Ljava/lang/Integer;Ljava/lang/String;)" + INFO_IMPL]
    check("069f.A04(asset, Integer, Integer, String) returns FlattenedMusicInfo", len(build) == 1,
          [d(m) for m in methods(found[INFO_BUILDER][1], "A04")])
    check("FlattenedMusicInfo implements FlattenedMusicInfoIntf (05eY.A0Y accepts it)",
          INFO_IFACE in found[INFO_IMPL][1].get_interfaces(),
          (found[INFO_IMPL][1].get_superclassname(), found[INFO_IMPL][1].get_interfaces()))
    check("0Omm.getTitle()String exists",
          any(d(m) == "()Ljava/lang/String;" for m in methods(found[TRACK_IFACE][1], "getTitle")),
          [m.get_name() for m in found[TRACK_IFACE][1].get_methods()][:12])

    # --- Session on the camera view model ---------------------------------------------------
    holders = [f.get_name() for f in found[VIEW_MODEL][1].get_fields() if d(f) == SESSION]
    check("camera view model declares a UserSession field", len(holders) >= 1, holders)


def _split_params(params):
    i = 0
    while i < len(params):
        j = i
        while params[j] == "[":
            j += 1
        if params[j] == "L":
            j = params.index(";", j)
        yield params[i:j + 1]
        i = j + 1


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit("usage: instants_music_mirror.py <dir with classes*.dex>")
    main(sys.argv[1])
    print()
    print("FAILED: " + ", ".join(failures) if failures else "ALL PASS")
    sys.exit(1 if failures else 0)
