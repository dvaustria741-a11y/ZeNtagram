#!/usr/bin/env python3 -I
"""
mirror_note_expiry.py — androguard mirror for NoteExpiryPatch resolvers

Repeats every class/method resolver that NoteExpiryPatch.kt uses so you can
confirm real obfuscated names before replacing the TODO_* placeholders.

Usage:
    # Install androguard once:
    pip install androguard

    # Run against the stock APK:
    python3 mirror_note_expiry.py /path/to/instagram-457.0.0.55.73.apk

Output:
    RESOLVER 1 — request builder (anchor: "note_text")
    RESOLVER 2 — creation screen onViewCreated (anchor: "note_customization")

Replace TODO_CLASS / TODO_CLASS_SCREEN / TODO_METHOD / TODO_BUILDER_REG /
TODO_PARENT_VIEW_REG in NoteExpiryPatch.kt with the printed values.
"""

import sys
from androguard.misc import AnalyzeAPK

ANCHOR_REQUEST = "note_text"
ANCHOR_SCREEN  = "note_customization"
ON_VIEW_CREATED = "onViewCreated"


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


def resolver_request_builder(dx):
    """
    Resolver 1: find the method that contains "note_text" as a string constant.
    Maps to: NoteCreateRequestBuilderFingerprint in NoteExpiryPatch.kt
    """
    print("\n=== RESOLVER 1 — request builder (anchor: 'note_text') ===")
    hits = []
    for cls in dx.get_classes():
        for method in cls.get_methods():
            strings = string_refs_in_method(method.get_method())
            if ANCHOR_REQUEST in strings:
                hits.append((cls.name, method.name, method.descriptor))

    if not hits:
        print("  [MISS] No method found containing 'note_text'. "
              "String may be in a resource or obfuscated differently.")
    else:
        for cls_name, m_name, m_desc in hits:
            print(f"  CLASS  → {cls_name}")
            print(f"  METHOD → {m_name}")
            print(f"  DESC   → {m_desc}")
            print()
            print("  → Replace TODO_CLASS  with the class above")
            print("  → Replace TODO_METHOD with the method name above")
            print()
            print("  Then: open the smali for that method and find the register")
            print("  holding the FormBody.Builder instance just before the first")
            print("  add() call. That register replaces TODO_BUILDER_REG.")

    return hits


def resolver_creation_screen(dx):
    """
    Resolver 2: find the onViewCreated that contains "note_customization".
    Maps to: NoteCreationScreenFingerprint in NoteExpiryPatch.kt
    """
    print("\n=== RESOLVER 2 — creation screen onViewCreated "
          "(anchor: 'note_customization') ===")
    hits = []
    for cls in dx.get_classes():
        for method in cls.get_methods():
            if method.name != ON_VIEW_CREATED:
                continue
            strings = string_refs_in_method(method.get_method())
            if ANCHOR_SCREEN in strings:
                hits.append((cls.name, method.name, method.descriptor))

    if not hits:
        print("  [MISS] No onViewCreated found containing 'note_customization'.")
        print("  Try: search all methods (not just onViewCreated) for the string.")
        # Fallback: any method
        for cls in dx.get_classes():
            for method in cls.get_methods():
                strings = string_refs_in_method(method.get_method())
                if ANCHOR_SCREEN in strings:
                    hits.append((cls.name, method.name, method.descriptor))
        if hits:
            print("  Fallback (non-onViewCreated) hits:")
            for cls_name, m_name, m_desc in hits:
                print(f"    CLASS={cls_name}  METHOD={m_name}  DESC={m_desc}")
    else:
        for cls_name, m_name, m_desc in hits:
            print(f"  CLASS  → {cls_name}")
            print(f"  METHOD → {m_name}  (always onViewCreated here)")
            print(f"  DESC   → {m_desc}")
            print()
            print("  → Replace TODO_CLASS_SCREEN with the class above")
            print()
            print("  Then: open the smali for onViewCreated and find the register")
            print("  holding the ViewGroup that contains the font+color buttons.")
            print("  That register replaces TODO_PARENT_VIEW_REG in NoteExpiryPatch.kt.")

    return hits


def main():
    if len(sys.argv) != 2:
        print(f"Usage: python3 {sys.argv[0]} <instagram.apk>")
        sys.exit(1)

    apk_path = sys.argv[1]
    print(f"Loading APK: {apk_path}")
    _a, _d, dx = AnalyzeAPK(apk_path)
    print("APK loaded.\n")

    r1 = resolver_request_builder(dx)
    r2 = resolver_creation_screen(dx)

    print("\n=== SUMMARY ===")
    print(f"  Resolver 1 (request builder)   : {len(r1)} hit(s)")
    print(f"  Resolver 2 (creation screen)   : {len(r2)} hit(s)")

    if len(r1) != 1:
        print("  WARNING: Resolver 1 did not return exactly 1 hit. "
              "Adjust TODO_CLASS further.")
    if len(r2) != 1:
        print("  WARNING: Resolver 2 did not return exactly 1 hit. "
              "Adjust TODO_CLASS_SCREEN further.")

    if len(r1) == 1 and len(r2) == 1:
        print("\n  All resolvers returned exactly 1 hit.")
        print("  Patch the TODO_* constants in NoteExpiryPatch.kt and rebuild.")


if __name__ == "__main__":
    main()
