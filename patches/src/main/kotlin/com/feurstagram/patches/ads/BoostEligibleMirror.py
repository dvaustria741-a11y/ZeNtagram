#!/usr/bin/env python3
"""
Mirror script — BoostEligiblePatch
Instagram 457.0.0.55.73 / com.instagram.android_457.0.0.55.73-386314284

Repeats every resolver the patch uses so you can verify fingerprints still hold
on the real dex before building.  Run from any directory:

    python3 BoostEligibleMirror.py /path/to/base.apk

Dependencies:  pip install androguard
"""

import sys
import zipfile
import os
import re

try:
    from androguard.core.dex import DEX
except ImportError:
    sys.exit("Install androguard first:  pip install androguard")


# ---------------------------------------------------------------------------
# helpers
# ---------------------------------------------------------------------------

def load_dexes(apk_path: str):
    """Return list of (name, DEX) for every classes*.dex in the APK."""
    result = []
    with zipfile.ZipFile(apk_path) as z:
        for name in sorted(z.namelist()):
            if re.fullmatch(r"classes\d*\.dex", name):
                result.append((name, DEX(z.read(name))))
    return result


def strings_of(method) -> set[str]:
    code = method.get_code()
    if not code:
        return set()
    out = set()
    for ins in code.get_bc().get_instructions():
        if "string" in ins.get_name().lower():
            for op in ins.get_operands():
                if isinstance(op, tuple) and isinstance(op[1], str):
                    out.add(op[1])
    return out


def has_opcode(method, opcode_name: str) -> bool:
    code = method.get_code()
    if not code:
        return False
    return any(i.get_name() == opcode_name for i in code.get_bc().get_instructions())


# ---------------------------------------------------------------------------
# resolver 1 — Reels boost gate (ClipsSelfViewFooterNavbarItemData)
# ---------------------------------------------------------------------------

TARGET_CLASS = (
    "Linstagram/features/clips/viewer/feature/selfviewfooternavbar/"
    "domain/ClipsSelfViewFooterNavbarItemData;"
)


def resolve_reels_boost_gate(dexes):
    print("\n=== Resolver 1: Reels boost gate (ClipsSelfViewFooterNavbarItemData) ===")
    hits = []
    for dex_name, d in dexes:
        for cls in d.get_classes():
            if cls.get_name() != TARGET_CLASS:
                continue
            for m in cls.get_methods():
                if m.get_name() == "<init>":
                    continue
                desc = m.get_descriptor()
                # Z return, no parameters
                if not desc.endswith(")Z"):
                    continue
                if not has_opcode(m, "iget-boolean"):
                    continue
                hits.append((dex_name, cls.get_name(), m.get_name(), desc))

    if not hits:
        print("  FAIL — class not found or no matching Z-returning method with IGET_BOOLEAN")
        print(f"  Expected class: {TARGET_CLASS}")
        print("  → Check if the class was renamed in this build.")
    else:
        for dex_name, cname, mname, desc in hits:
            print(f"  OK  [{dex_name}] {cname} → {mname}{desc}")
        if len(hits) > 1:
            print(f"  WARNING: {len(hits)} methods matched — patch will pick the first one.")
            print("  Narrow the fingerprint if more than one method is a boolean getter.")


# ---------------------------------------------------------------------------
# resolver 2 — Feed JSON deserializer (is_boost_eligible)
# ---------------------------------------------------------------------------

TARGET_STRING = "is_boost_eligible"


def resolve_feed_boost(dexes):
    print("\n=== Resolver 2: Feed boost JSON deserializer (\"is_boost_eligible\") ===")
    hits = []
    for dex_name, d in dexes:
        for cls in d.get_classes():
            for m in cls.get_methods():
                strs = strings_of(m)
                if TARGET_STRING not in strs:
                    continue
                if not has_opcode(m, "iput-boolean"):
                    continue
                # find offset of the const-string and nearest iput-boolean
                code = m.get_code()
                insns = list(code.get_bc().get_instructions())
                str_idx = next(
                    (i for i, ins in enumerate(insns)
                     if "string" in ins.get_name().lower()
                     and any(op[1] == TARGET_STRING for op in ins.get_operands()
                             if isinstance(op, tuple) and isinstance(op[1], str))),
                    None,
                )
                if str_idx is None:
                    continue
                put_idx = next(
                    (i for i in range(str_idx, min(str_idx + 13, len(insns)))
                     if insns[i].get_name() == "iput-boolean"),
                    None,
                )
                hits.append((dex_name, cls.get_name(), m.get_name(),
                             m.get_descriptor(), str_idx, put_idx))

    if not hits:
        print(f'  FAIL — no method references "{TARGET_STRING}" AND contains iput-boolean')
        print("  → The JSON library may box through a helper; search for the string in all methods.")
    else:
        for dex_name, cname, mname, desc, str_idx, put_idx in hits:
            status = "OK " if put_idx is not None else "WARN (no iput-boolean within range)"
            print(f"  {status}  [{dex_name}] {cname} → {mname}{desc}")
            print(f"         const-string at insn #{str_idx}, iput-boolean at insn #{put_idx}")
            if put_idx is not None and put_idx - str_idx > 12:
                print(f"         WARNING: gap {put_idx - str_idx} > 12 — widen the search window in the patch")
        if len(hits) > 1:
            print(f"  WARNING: {len(hits)} methods matched — patch picks the first one that satisfies both conditions.")


# ---------------------------------------------------------------------------
# main
# ---------------------------------------------------------------------------

if __name__ == "__main__":
    if len(sys.argv) < 2:
        sys.exit("Usage: python3 BoostEligibleMirror.py <base.apk>")

    apk = sys.argv[1]
    if not os.path.exists(apk):
        sys.exit(f"File not found: {apk}")

    print(f"Loading dexes from {apk} …")
    dexes = load_dexes(apk)
    print(f"Loaded {len(dexes)} dex file(s): {[n for n, _ in dexes]}")

    resolve_reels_boost_gate(dexes)
    resolve_feed_boost(dexes)

    print("\nDone.")
