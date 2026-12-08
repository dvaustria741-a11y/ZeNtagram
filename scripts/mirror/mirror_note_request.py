#!/usr/bin/env python3
"""Mirror of the note request resolvers (Instagram 457.0.0.55.73).

Repeats NoteStylePatch, NoteStyleButtonsPatch and NoteComboColorPatch on the stock dex.
Usage: mirror_note_request.py <dir with classes*.dex>
"""
import glob
import re
import sys

from loguru import logger

logger.remove()
from androguard.core.dex import DEX  # noqa: E402

THEME = "Lcom/instagram/direct/inbox/notes/models/domain/notecustomtheme/NoteCustomTheme;"
VIEWS = "Linstagram/features/direct/inbox/notes/creation/presentation/view/NotesCreation%sView;"
STRING = "Ljava/lang/String;"
ANCHORS = {"CreateInboxTrayItemRequest", "note_customization", "font_style"}
STATIC = 0x8

PATHS = sorted(glob.glob(sys.argv[1] + "/classes*.dex"))
found = {}


def dex_classes(needle):
    """Classes of every dex whose bytes contain needle, one dex in memory at a time."""
    for path in PATHS:
        with open(path, "rb") as handle:
            raw = handle.read()
        if needle.encode() in raw:
            yield from DEX(raw).get_classes()


def lookup(name):
    if name not in found:
        found[name] = next(c for c in dex_classes(name) if c.get_name() == name)
    return found[name]


failed = []


def check(ok, label, detail=""):
    print("OK  " if ok else "FAIL", label, detail)
    if not ok:
        failed.append(label)


def code(method):
    return list(method.get_code().get_bc().get_instructions()) if method.get_code() else []


def strings(insns):
    return {i.get_output().split(", ", 1)[1].strip("\"'")
            for i in insns if i.get_name().startswith("const-string")}


def params(method):
    inner = method.get_descriptor().split(")")[0][1:]
    return re.findall(r"\[*(?:L[^;]+;|[ZBSCIJFD])", inner.replace(" ", ""))


def returns(method):
    return method.get_descriptor().split(")")[1]


def regs(insn):
    return [int(r) for r in re.findall(r"\bv(\d+)\b", insn.get_output())]


def is_put(insn):
    return insn.get_name() == "invoke-static" and len(regs(insn)) == 3


owners = []
for cls in dex_classes("CreateInboxTrayItemRequest"):
    for method in cls.get_methods():
        insns = code(method)
        if insns and ANCHORS <= strings(insns):
            owners.append((cls.get_name(), method))
check(len(owners) == 1, "one request method", [(n, m.get_name()) for n, m in owners])
if len(owners) != 1:
    sys.exit(1)

owner, request = owners[0]
insns = code(request)
reads = [i for i, x in enumerate(insns)
         if x.get_name() == "iget-object" and f"{THEME}->" in x.get_output()
         and x.get_output().endswith(STRING)]
check(len(reads) == 5, "five theme string reads", len(reads))
if len(reads) != 5:
    sys.exit(1)

puts = {}
for slot in (0, 3, 4):
    value = regs(insns[reads[slot]])[0]
    puts[slot] = next((i for i in range(reads[slot] + 1, min(reads[slot] + 11, len(insns)))
                       if is_put(insns[i]) and regs(insns[i])[1] == value), None)
    check(puts[slot] is not None and value <= 15, f"put after theme read {slot}", f"v{value}")
if None in puts.values():
    sys.exit(1)
check(puts[3] < puts[4], "text put precedes secondary put")

loads = [i for i, x in enumerate(insns)
         if x.get_name() == "iget-object" and f"{owner}->" in x.get_output()
         and x.get_output().endswith(THEME)]
check(len(loads) == 1 and loads[0] < reads[0], "one theme load", loads)
if len(loads) == 1:
    theme_reg = regs(insns[loads[0]])[0]
    check(any(x.get_name() == "if-eqz" and regs(x)[0] == theme_reg
              for x in insns[loads[0] + 1:reads[0]]), "theme null check", f"v{theme_reg}")

ctors = [m for m in lookup(THEME).get_methods()
         if m.get_name() == "<init>" and len(params(m)) == 12
         and all(p.startswith("L") for p in params(m))]
check(len(ctors) == 1, "one 12 reference parameter theme constructor", len(ctors))
if len(ctors) == 1:
    types = params(ctors[0])
    check(types[5:11] == [STRING] * 6 and types[11] == "Ljava/util/List;",
          "constructor parameter types")
    check(ctors[0].get_code().get_registers_size() == 13, "constructor has no locals")

background = insns[puts[0]]
target = background.get_output().split(", ", 3)[3]
builder = target.split("->")[0]
check(target.split("->")[1].split("(")[1].replace(" ", "").startswith(
    f"{builder}Ljava/lang/Object;{STRING})"), "put signature", target)
builder_reg, value_reg, key_reg = regs(background)
check(max(builder_reg, value_reg, key_reg) <= 15, "put registers in reach")
following = next((x for x in insns[puts[0] + 1:] if regs(x) and regs(x)[0] == key_reg), None)
check(following is not None and following.get_name() in {
    "const", "const/16", "const/4", "const-string", "const-string/jumbo",
    "move-result-object", "move-result"}, "key register free after put",
    following.get_name() if following else None)

openers = [m for m in lookup(builder).get_methods()
           if not m.get_access_flags() & STATIC and params(m) == [STRING]
           and returns(m) not in ("V", builder) and not returns(m).startswith("Ljava/")]
check(len(openers) == 1, "one list opener", [m.get_name() for m in openers])
if len(openers) == 1:
    adders = [m for m in lookup(returns(openers[0])).get_methods()
              if not m.get_access_flags() & STATIC and params(m) == [STRING] and returns(m) == "V"]
    check(len(adders) == 1, "one string adder", [m.get_name() for m in adders])

texts = [i for i, x in enumerate(insns)
         if x.get_name() == "const-string" and x.get_output().endswith(', "text"')]
check(len(texts) == 1, "expiry: one text key", texts)
if len(texts) == 1:
    key = regs(insns[texts[0]])[0]
    at = next((i for i in range(texts[0] + 1, texts[0] + 6)
               if is_put(insns[i]) and regs(insns[i])[2] == key), None)
    check(at is not None, "expiry: put after text", at)
    if at is not None:
        first, second = insns[at + 1], insns[at + 2]
        check(first.get_name() == "const-string" and second.get_name() == "move-object/from16",
              "expiry: two registers freed after put", (first.get_output(), second.get_output()))
        free = {regs(first)[0], regs(second)[0]}
        check(len(free) == 2 and regs(insns[at])[0] not in free
              and max(free | {regs(insns[at])[0]}) <= 15, "expiry: registers usable", free)

fragments = []
for cls in dex_classes(VIEWS % "Pog"):
    held = {f.get_descriptor() for f in cls.get_fields() if not f.get_access_flags() & STATIC}
    if VIEWS % "Pog" in held and VIEWS % "Bubble" in held:
        fragments.append(cls.get_name())
        found[cls.get_name()] = cls
check(len(fragments) == 1, "one creation fragment", fragments)
if len(fragments) == 1:
    created = [m for m in lookup(fragments[0]).get_methods()
               if m.get_name() == "onViewCreated"
               and params(m) == ["Landroid/view/View;", "Landroid/os/Bundle;"]]
    check(len(created) == 1, "one onViewCreated", len(created))

print("FAILED: " + ", ".join(failed) if failed else "all resolvers match")
sys.exit(1 if failed else 0)
