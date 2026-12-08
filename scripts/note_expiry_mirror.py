"""
ZeNtagram — NoteExpiryPatch androguard mirror script
Target: Instagram 457.0.0.55.73 base.apk
Run: python3 note_expiry_mirror.py <path/to/base.apk>
"""

import sys
from androguard.misc import AnalyzeAPK

def run(apk_path):
    print(f"[*] Loading {apk_path} ...")
    a, d, dx = AnalyzeAPK(apk_path)
    print("[*] APK loaded.\n")

    results = {}

    # ── 1. Note creation screen anchor ──────────────────────────────────────
    # The placeholder hint text visible in the creation UI
    HINT_CANDIDATES = [
        "drop some lyrics",
        "drop_some_lyrics",
        "note_hint",
        "write a note",
    ]
    print("=== [1] Note creation screen anchor (hint string) ===")
    for sv in dx.get_strings():
        s = str(sv.get_value()).lower()
        for c in HINT_CANDIDATES:
            if c in s:
                xrefs = [m.get_method().get_class_name() + "->" + m.get_method().get_name()
                         for m in sv.get_xref_from()]
                print(f"  STRING: {sv.get_value()!r}")
                print(f"  XREF FROM: {xrefs}")
                results["hint_string"] = {"value": sv.get_value(), "xrefs": xrefs}
                break
    print()

    # ── 2. Note create endpoint ──────────────────────────────────────────────
    ENDPOINT_CANDIDATES = [
        "create_note",
        "/notes/",
        "note_text",
        "notes/create",
    ]
    print("=== [2] Note create endpoint / request builder ===")
    for sv in dx.get_strings():
        s = str(sv.get_value()).lower()
        for c in ENDPOINT_CANDIDATES:
            if c in s:
                xrefs = [m.get_method().get_class_name() + "->" + m.get_method().get_name()
                         for m in sv.get_xref_from()]
                print(f"  STRING: {sv.get_value()!r}")
                print(f"  XREF FROM: {xrefs}")
                if "endpoint" not in results:
                    results["endpoint"] = []
                results["endpoint"].append({"value": sv.get_value(), "xrefs": xrefs})
                break
    print()

    # ── 3. Expiry / TTL / duration field ────────────────────────────────────
    EXPIRY_CANDIDATES = [
        "expire_at",
        "expiry",
        "ttl",
        "duration",
        "expire",
        "note_duration",
        "valid_for",
    ]
    print("=== [3] Expiry / TTL field in note request ===")
    for sv in dx.get_strings():
        s = str(sv.get_value()).lower()
        for c in EXPIRY_CANDIDATES:
            if c in s:
                xrefs = [m.get_method().get_class_name() + "->" + m.get_method().get_name()
                         for m in sv.get_xref_from()]
                print(f"  STRING: {sv.get_value()!r}")
                print(f"  XREF FROM: {xrefs}")
                if "expiry" not in results:
                    results["expiry"] = []
                results["expiry"].append({"value": sv.get_value(), "xrefs": xrefs})
                break
    print()

    # ── 4. note_customization (already used by NoteStylePatch) ──────────────
    print("=== [4] note_customization anchor ===")
    for sv in dx.get_strings():
        s = str(sv.get_value()).lower()
        if "note_customization" in s:
            xrefs = [m.get_method().get_class_name() + "->" + m.get_method().get_name()
                     for m in sv.get_xref_from()]
            print(f"  STRING: {sv.get_value()!r}")
            print(f"  XREF FROM: {xrefs}")
            results["note_customization"] = {"value": sv.get_value(), "xrefs": xrefs}
    print()

    # ── 5. Existing font/color button ViewGroup (sibling of our new button) ──
    # NoteStyleButtonsPatch already found these; look for the same resource names
    BUTTON_CANDIDATES = [
        "note_font",
        "note_text_color",
        "note_style",
        "btn_note",
    ]
    print("=== [5] Button container / font+color button anchors ===")
    for sv in dx.get_strings():
        s = str(sv.get_value()).lower()
        for c in BUTTON_CANDIDATES:
            if c in s:
                xrefs = [m.get_method().get_class_name() + "->" + m.get_method().get_name()
                         for m in sv.get_xref_from()]
                print(f"  STRING: {sv.get_value()!r}")
                print(f"  XREF FROM: {xrefs}")
                if "buttons" not in results:
                    results["buttons"] = []
                results["buttons"].append({"value": sv.get_value(), "xrefs": xrefs})
                break
    print()

    # ── 6. OkHttp POST builder (note create call site) ───────────────────────
    print("=== [6] OkHttp FormBody / RequestBody near note creation ===")
    POST_INDICATORS = ["FormBody", "RequestBody", "MultipartBody"]
    note_classes = set()
    if "endpoint" in results:
        for e in results["endpoint"]:
            for xref in e["xrefs"]:
                cls = xref.split("->")[0]
                note_classes.add(cls)
    if "hint_string" in results:
        for xref in results["hint_string"]["xrefs"]:
            cls = xref.split("->")[0]
            note_classes.add(cls)

    for cls_name in note_classes:
        try:
            cls = dx.get_class_analysis(cls_name)
            if cls is None:
                continue
            for method in cls.get_methods():
                m = method.get_method()
                bytecode = m.get_code()
                if bytecode is None:
                    continue
                for ins in bytecode.get_instructions():
                    if any(ind in str(ins) for ind in POST_INDICATORS):
                        print(f"  CLASS: {cls_name}")
                        print(f"  METHOD: {m.get_name()}{m.get_descriptor()}")
                        break
        except Exception:
            pass
    print()

    print("=== SUMMARY ===")
    for k, v in results.items():
        print(f"  {k}: found")
    print("\n[*] Done. Feed the class names above into NoteExpiryPatch.kt resolvers.")

if __name__ == "__main__":
    if len(sys.argv) < 2:
        print("Usage: python3 note_expiry_mirror.py <base.apk>")
        sys.exit(1)
    run(sys.argv[1])
