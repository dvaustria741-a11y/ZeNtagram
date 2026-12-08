#!/usr/bin/env python3 -I
"""
mirror_note_gradient.py — androguard mirror for NoteGradientPatch resolver

Repeats the class/method resolver that NoteGradientPatch.kt uses so you can
confirm real obfuscated names before replacing the TODO_* placeholders.

Usage:
    # Install androguard once:
    pip install androguard

    # Run against the stock APK:
    python3 mirror_note_gradient.py /path/to/instagram-457.0.0.55.73.apk

Output:
    RESOLVER — JSON builder (anchor: "background_color_hex", return: String)

Replace TODO_CLASS / TODO_RETURN_REG in NoteGradientPatch.kt with the printed
values, then rebuild.
"""

import sys
from androguard.misc import AnalyzeAPK

ANCHOR_COLOR   = "background_color_hex"
RETURN_TYPE    = "Ljava/lang/String;"
RETURN_OPCODES = {"return-object"}


def string_refs_in_method(method):
    """Return the set of string literals referenced in method bytecode."""
    strings = set()
    impl = method.get_code()
    if impl is None:
        return strings
    for insn in impl.get_instructions():
        if insn.get_name() in ("const-string", "const-string/jumbo"):
            strings.add(insn.get_string())
    return strings


def return_object_registers(method):
    """
    Return the set of register indices used in every return-object instruction
    in this method. Used to confirm TODO_RETURN_REG.
    """
    regs = []
    impl = method.get_code()
    if impl is None:
        return regs
    for insn in impl.get_instructions():
        if insn.get_name() == "return-object":
            regs.append(insn.get_operands())
    return regs


def resolver_json_builder(dx):
    """
    Resolver: find the method that:
      • contains "background_color_hex" as a string constant
      • has return type Ljava/lang/String;
    Maps to: NoteCustomizationJsonFingerprint in NoteGradientPatch.kt
    """
    print("\n=== RESOLVER — JSON builder "
          "(anchor: 'background_color_hex', return: String) ===")
    hits = []
    for cls in dx.get_classes():
        for method in cls.get_methods():
            # Check return type
            if not method.descriptor.endswith(f"){RETURN_TYPE}"):
                continue
            strings = string_refs_in_method(method.get_method())
            if ANCHOR_COLOR in strings:
                hits.append((cls.name, method.name, method.descriptor,
                             method.get_method()))

    if not hits:
        print(f"  [MISS] No String-returning method found containing "
              f"'{ANCHOR_COLOR}'.")
        print("  Try: drop the return-type filter and search all methods.")
        # Fallback: any method
        for cls in dx.get_classes():
            for method in cls.get_methods():
                strings = string_refs_in_method(method.get_method())
                if ANCHOR_COLOR in strings:
                    hits.append((cls.name, method.name, method.descriptor,
                                 method.get_method()))
        if hits:
            print("  Fallback (any return type) hits:")
            for cls_name, m_name, m_desc, _ in hits:
                print(f"    CLASS={cls_name}  METHOD={m_name}  DESC={m_desc}")
    else:
        for cls_name, m_name, m_desc, raw_method in hits:
            print(f"  CLASS  → {cls_name}")
            print(f"  METHOD → {m_name}")
            print(f"  DESC   → {m_desc}")
            print()
            print("  → Replace TODO_CLASS with the class above")
            print()

            # Print return-object register details
            regs = return_object_registers(raw_method)
            if regs:
                print("  return-object instructions and their operands:")
                for i, operand in enumerate(regs):
                    print(f"    [{i}] operands: {operand}")
                print()
                # Operand format: list of (type, value, ...) tuples
                # type 0 = register; extract register number from first operand
                reg_values = set()
                for operand in regs:
                    for op in operand:
                        if op[0] == 0:   # OPERAND_REGISTER
                            reg_values.add(op[1])
                if len(reg_values) == 1:
                    print(f"  All return-object use the same register: "
                          f"v{list(reg_values)[0]}")
                    print(f"  → Replace TODO_RETURN_REG with v{list(reg_values)[0]}")
                else:
                    print(f"  WARNING: return-object uses multiple registers: "
                          f"{sorted(reg_values)}")
                    print("  Each addInstructions call must reference the correct "
                          "register for that return site.")
                    print("  Inspect the smali for each site individually.")
            else:
                print("  [WARN] No return-object found in this method — "
                      "check the return type or method match.")

    return hits


def main():
    if len(sys.argv) != 2:
        print(f"Usage: python3 {sys.argv[0]} <instagram.apk>")
        sys.exit(1)

    apk_path = sys.argv[1]
    print(f"Loading APK: {apk_path}")
    _a, _d, dx = AnalyzeAPK(apk_path)
    print("APK loaded.\n")

    hits = resolver_json_builder(dx)

    print("\n=== SUMMARY ===")
    print(f"  Resolver (JSON builder): {len(hits)} hit(s)")

    if len(hits) != 1:
        print("  WARNING: Resolver did not return exactly 1 hit. "
              "Adjust TODO_CLASS further or widen the return-type filter.")
    else:
        print("\n  Resolver returned exactly 1 hit.")
        print("  Patch TODO_CLASS and TODO_RETURN_REG in NoteGradientPatch.kt and rebuild.")


if __name__ == "__main__":
    main()
