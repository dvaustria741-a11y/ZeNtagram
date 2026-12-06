"""
Androguard mirror of every resolver in patches/.../creation/NoteComboColorPatch.kt, run on the
real classes*.dex of Instagram 457.0.0.55.73. Each step prints PASS/FAIL with what it found, so a
failure shows which lookup the patch would throw on. Nothing here is a source of truth: the
Kotlin is. Keep them in step.

    pip install androguard
    unzip base.apkm base.apk && unzip base.apk 'classes*.dex' -d dex
    python3 tests/mirror/note_combo_mirror.py dex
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
STRING, OBJECT = "Ljava/lang/String;", "Ljava/lang/Object;"
THEME_STRINGS, BACKGROUND_AT = 5, 0
WRITES = {"const", "const/16", "const/4", "const-string", "const-string/jumbo", "move-result-object", "move-result"}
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


def returns(descriptor):
    return sig(descriptor)[sig(descriptor).index(")") + 1:]


def reg(text, index):
    return int(re.findall(r"\bv(\d+)\b", text.split(", L")[0])[index])


def find_class(dex_dir, name):
    """One class by type name. Parses one dex at a time so memory stays flat."""
    for path in sorted(glob.glob(os.path.join(dex_dir, "classes*.dex")), key=lambda p: (len(p), p)):
        dex = DEX(open(path, "rb").read())
        for cls in dex.get_classes():
            if cls.get_name() == name:
                return dex, cls
    return None, None


def main(dex_dir):
    request = []
    for path in sorted(glob.glob(os.path.join(dex_dir, "classes*.dex")), key=lambda p: (len(p), p)):
        dex = DEX(open(path, "rb").read())
        for cls in dex.get_classes():
            for method in cls.get_methods():
                code = method.get_code()
                if not code:
                    continue
                strings = set()
                for ins in code.get_bc().get_instructions():
                    if ins.get_name().startswith("const-string"):
                        strings.add(ins.get_output().split(", ", 1)[1].strip().strip('"'))
                if {REQUEST, CUSTOMIZATION, FONT_KEY} <= strings:
                    request.append((cls.get_name(), method.get_name(),
                                    [(i.get_name(), i.get_output()) for i in code.get_bc().get_instructions()],
                                    [i.get_length() // 2 for i in code.get_bc().get_instructions()]))

    if not check("one request method", len(request) == 1, [(c, m) for c, m, _, _ in request]):
        return
    owner, _, raw, lengths = request[0]

    class Ins:
        def __init__(self, name, output, length):
            self._n, self._o, self._l = name, output, length

        def get_name(self):
            return self._n

        def get_output(self):
            return self._o

        def get_length(self):
            return self._l * 2

    insns = [Ins(n, o, l) for (n, o), l in zip(raw, lengths)]

    reads = [k for k, i in enumerate(insns)
             if i.get_name() == "iget-object" and THEME in i.get_output() and i.get_output().strip().endswith(STRING)]
    if not check("5 NoteCustomTheme string reads", len(reads) == THEME_STRINGS, len(reads)):
        return
    read = reads[BACKGROUND_AT]
    value = int(insns[read].get_output().split(",")[0][1:])

    def is_put(ins):
        return ins.get_name() == "invoke-static" and len(re.findall(r"\bv\d+\b", ins.get_output().split(", L")[0])) == 3

    put_at = next((k for k in range(read + 1, min(read + 11, len(insns)))
                   if is_put(insns[k]) and reg(insns[k].get_output(), 1) == value), None)
    if not check("background put follows the first read", put_at is not None):
        return
    put = insns[put_at]
    builder_reg, value_reg, key_reg = (reg(put.get_output(), i) for i in range(3))
    target = put.get_output().split(", ")[-1]
    builder_type = re.match(r"(L[^;]+;)", target).group(1)
    check("put takes (builder, Object, String)", True, put.get_output()[-90:])
    check("registers reachable", max(builder_reg, value_reg, key_reg) <= 15, (builder_reg, value_reg, key_reg))

    nxt = next((insns[k] for k in range(put_at + 1, len(insns))
                if re.search(r"\bv%d\b" % key_reg, insns[k].get_output().split(", L")[0])), None)
    check("key register free after the put", nxt is not None and nxt.get_name() in WRITES,
          None if nxt is None else nxt.get_name() + " " + nxt.get_output()[:50])

    _, builder = find_class(dex_dir, builder_type)
    if not check("builder class found", builder is not None, builder_type):
        return
    openers = [m for m in builder.get_methods()
               if not (m.get_access_flags() & STATIC) and params(m.get_descriptor()) == [STRING]
               and returns(m.get_descriptor()) not in ("V", builder_type)
               and not returns(m.get_descriptor()).startswith("Ljava/")]
    if not check("one list-opening method", len(openers) == 1, [m.get_name() for m in openers]):
        return
    list_type = returns(openers[0].get_descriptor())
    _, list_cls = find_class(dex_dir, list_type)
    if not check("list class found", list_cls is not None, list_type):
        return
    adders = [m for m in list_cls.get_methods()
              if not (m.get_access_flags() & STATIC) and params(m.get_descriptor()) == [STRING]
              and returns(m.get_descriptor()) == "V"]
    if not check("one string add method", len(adders) == 1, [m.get_name() for m in adders]):
        return
    _, theme = find_class(dex_dir, THEME)
    if not check("NoteCustomTheme found", theme is not None):
        return
    ctors = [m for m in theme.get_methods() if m.get_name() == "<init>"
             and len(params(m.get_descriptor())) == 12 and all(p.startswith("L") for p in params(m.get_descriptor()))]
    if check("one 12-reference constructor", len(ctors) == 1, len(ctors)):
        ptypes = params(ctors[0].get_descriptor())
        code = ctors[0].get_code()
        check("p6 is the background String and p12 the List", ptypes[5] == STRING and ptypes[11] == "Ljava/util/List;",
              (ptypes[5], ptypes[11]))
        check("no locals (p6 = v6, p12 = v12)", code.get_registers_size() == 13, code.get_registers_size())
    print("spec: %s|%s|background_color_gradient_hexes (builder %s, list %s)"
          % (openers[0].get_name(), adders[0].get_name(), builder_type, list_type))
    print("insert after 0x%04x: const-string v%d, spec; invoke-static {v%d, v%d, v%d}"
          % (sum(i.get_length() // 2 for i in insns[:put_at + 1]), key_reg, builder_reg, value_reg, key_reg))


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "dex")
    print("\n%d failure(s)" % len(failures))
    sys.exit(1 if failures else 0)
