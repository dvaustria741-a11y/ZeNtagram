"""
ZeNtagram — NoteGradientPatch androguard mirror script
Target: Instagram 457.0.0.55.73 base.apk
Run: python3 note_gradient_mirror.py <path/to/base.apk>

Finds:
  1. The method that returns the note_customization JSON string
     → patch hooks its return value with NoteBubbleColors.injectGradientIntoJson()
  2. Whether background_gradient_colors already exists in dex
     → if yes, server likely already knows the field
  3. The NoteCustomTheme constructor anchor (already used by NoteThemeProbe)
  4. All note_customization POST callsites
"""

import sys
from androguard.misc import AnalyzeAPK


def run(apk_path):
    print(f"[*] Loading {apk_path} ...")
    a, d, dx = AnalyzeAPK(apk_path)
    print("[*] Loaded.\n")

    results = {}

    # ── 1. background_gradient_colors — does the server field exist in dex? ──
    print("=== [1] background_gradient_colors (server field existence check) ===")
    GRADIENT_FIELD = "background_gradient_colors"
    found_gradient = False
    for sv in dx.get_strings():
        if GRADIENT_FIELD in str(sv.get_value()):
            found_gradient = True
            xrefs = [m.get_method().get_class_name() + "->" + m.get_method().get_name()
                     for m in sv.get_xref_from()]
            print(f"  FOUND: {sv.get_value()!r}")
            print(f"  XREF FROM: {xrefs}")
            results["gradient_field_exists"] = True
    if not found_gradient:
        print("  NOT FOUND in dex — field is unknown to the stock client.")
        print("  Strategy: inject it anyway; server may accept unknown fields.")
        results["gradient_field_exists"] = False
    print()

    # ── 2. background_color_hex — find the note_customization builder ─────────
    print("=== [2] background_color_hex — note_customization builder ===")
    BG_HEX = "background_color_hex"
    for sv in dx.get_strings():
        if BG_HEX in str(sv.get_value()):
            xrefs = [m.get_method() for m in sv.get_xref_from()]
            for m in xrefs:
                cls = m.get_class_name()
                name = m.get_name()
                desc = m.get_descriptor()
                print(f"  CLASS:  {cls}")
                print(f"  METHOD: {name}{desc}")
                # Does this method return a String? → candidate for JSON interception
                if desc.endswith(")Ljava/lang/String;"):
                    print(f"  *** RETURNS STRING — primary hook candidate ***")
                    if "json_builder" not in results:
                        results["json_builder"] = []
                    results["json_builder"].append({
                        "class": cls, "method": name, "descriptor": desc
                    })
                # Find callers to trace upward to the string-returning wrapper
                for caller in m.get_xref_from():
                    caller_m = caller[1]
                    caller_desc = caller_m.get_descriptor()
                    if caller_desc.endswith(")Ljava/lang/String;"):
                        print(f"  CALLER RETURNS STRING: {caller_m.get_class_name()}->{caller_m.get_name()}{caller_desc}")
                        if "string_wrapper" not in results:
                            results["string_wrapper"] = []
                        results["string_wrapper"].append({
                            "class": caller_m.get_class_name(),
                            "method": caller_m.get_name(),
                            "descriptor": caller_desc
                        })
            print()
    print()

    # ── 3. note_customization POST key — find where JSON is added to body ─────
    print("=== [3] note_customization as FormBody/POST key ===")
    for sv in dx.get_strings():
        if "note_customization" in str(sv.get_value()).lower():
            xrefs = [m.get_method() for m in sv.get_xref_from()]
            for m in xrefs:
                print(f"  CLASS:  {m.get_class_name()}")
                print(f"  METHOD: {m.get_name()}{m.get_descriptor()}")
            results["note_customization_key"] = str(sv.get_value())
    print()

    # ── 4. JSONObject usage near note_customization builder ───────────────────
    print("=== [4] JSONObject.put / org.json near background_color_hex method ===")
    JSON_SIGNALS = ["JSONObject", "org/json", "put(Ljava/lang/String;"]
    if "json_builder" in results:
        for entry in results["json_builder"]:
            try:
                cls_analysis = dx.get_class_analysis(entry["class"])
                if cls_analysis is None:
                    continue
                for method_analysis in cls_analysis.get_methods():
                    m = method_analysis.get_method()
                    if m.get_name() != entry["method"]:
                        continue
                    bytecode = m.get_code()
                    if bytecode is None:
                        continue
                    for ins in bytecode.get_instructions():
                        ins_str = str(ins)
                        if any(sig in ins_str for sig in JSON_SIGNALS):
                            print(f"  JSON op in {entry['class']}->{entry['method']}: {ins_str[:120]}")
            except Exception:
                pass
    print()

    # ── 5. text_color_hex — confirm NoteStyleOverride hook anchor ─────────────
    print("=== [5] text_color_hex anchor (confirms NoteStyleOverride hook site) ===")
    for sv in dx.get_strings():
        if "text_color_hex" in str(sv.get_value()) and "secondary" not in str(sv.get_value()):
            xrefs = [m.get_method() for m in sv.get_xref_from()]
            for m in xrefs:
                print(f"  CLASS:  {m.get_class_name()}")
                print(f"  METHOD: {m.get_name()}{m.get_descriptor()}")
                results["text_color_method"] = {
                    "class": m.get_class_name(),
                    "method": m.get_name(),
                    "descriptor": m.get_descriptor()
                }
    print()

    # ── SUMMARY ───────────────────────────────────────────────────────────────
    print("=== SUMMARY ===")
    print(f"  background_gradient_colors in dex: {results.get('gradient_field_exists', 'unknown')}")
    if "json_builder" in results:
        print("  JSON builder candidates (hook return value):")
        for e in results["json_builder"]:
            print(f"    {e['class']}->{e['method']}{e['descriptor']}")
    if "string_wrapper" in results:
        print("  String-returning callers:")
        for e in results["string_wrapper"]:
            print(f"    {e['class']}->{e['method']}{e['descriptor']}")
    print()
    print("  Paste class + method into NoteGradientPatch.kt TODO fields.")
    print("  Hook its return: NoteBubbleColors.injectGradientIntoJson(retVal) -> newJson.")

if __name__ == "__main__":
    if len(sys.argv) < 2:
        print("Usage: python3 note_gradient_mirror.py <base.apk>")
        sys.exit(1)
    run(sys.argv[1])
