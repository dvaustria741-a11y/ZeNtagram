package com.feurstagram.patches

import app.revanced.patcher.data.BytecodeContext
import app.revanced.patcher.extensions.InstructionExtensions.addInstructions
import app.revanced.patcher.extensions.InstructionExtensions.getInstruction
import app.revanced.patcher.fingerprint.MethodFingerprint
import app.revanced.patcher.patch.BytecodePatch
import app.revanced.patcher.patch.PatchException
import app.revanced.patcher.patch.annotation.Patch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction

// ── Fingerprints ─────────────────────────────────────────────────────────────
//
// UNVERIFIED — run note_gradient_mirror.py against base.apk and replace every
// TODO_CLASS / TODO_METHOD / TODO_DESCRIPTOR below with real values before building.
//
// What the mirror looks for:
//   - The method that returns the note_customization JSON string.
//     Anchored by string "background_color_hex" appearing inside it.
//     Its return type is Ljava/lang/String;
//     The patch hooks its return value.
//
// If the mirror finds a chain:
//   builder method (writes fields) → wrapper method (returns JSON string)
// use the WRAPPER as the hook target — it's the one that returns the final string.

object NoteCustomizationJsonFingerprint : MethodFingerprint(
    // Anchor: "background_color_hex" is a constant in this method (or a method
    // it calls). The return type must be String — the full note_customization JSON.
    //
    // Replace TODO_CLASS / TODO_METHOD / TODO_DESCRIPTOR from mirror output.
    // If the mirror reports a "RETURNS STRING" hit, that's this target.
    strings = listOf("background_color_hex"),
    returnType = "Ljava/lang/String;",
    customFingerprint = { methodDef, _ ->
        methodDef.definingClass.contains("TODO_CLASS") &&
        methodDef.name == "TODO_METHOD"
        // If multiple candidates exist, also match on TODO_DESCRIPTOR:
        // && methodDef.descriptor == "TODO_DESCRIPTOR"
    }
)

// ── Patch ─────────────────────────────────────────────────────────────────────

@Patch(
    name = "Note Gradient — Server Side",
    description = "Injects background_gradient_colors into the note_customization POST JSON " +
                  "so gradient combo colors are stored server-side and visible to recipients, " +
                  "not just painted locally on this phone.",
    dependencies = [],
    use = true
)
class NoteGradientPatch : BytecodePatch(
    fingerprints = setOf(NoteCustomizationJsonFingerprint)
) {
    override fun execute(context: BytecodeContext) {

        val result = NoteCustomizationJsonFingerprint.result
            ?: throw PatchException(
                "NoteCustomizationJsonFingerprint: no match.\n" +
                "Run note_gradient_mirror.py and replace TODO_CLASS / TODO_METHOD."
            )

        val method = result.mutableMethod

        // Find every return-object instruction in this method.
        // Before each one, intercept the return value and pass it through
        // NoteBubbleColors.injectGradientIntoJson() to inject the gradient array.
        //
        // Pattern (at each return-object site):
        //   … (existing instructions that produce the JSON string in some register vN)
        //   [INSERT] invoke-static {vN}, NoteBubbleColors.injectGradientIntoJson
        //   [INSERT] move-result-object vN
        //   return-object vN          ← original return instruction

        val returnIndices = method.implementation!!.instructions
            .withIndex()
            .filter { (_, ins) -> ins.opcode == Opcode.RETURN_OBJECT }
            .map { (idx, _) -> idx }
            .reversed() // reverse so inserting before each doesn't shift earlier indices

        if (returnIndices.isEmpty()) throw PatchException(
            "NoteCustomizationJsonFingerprint: method has no return-object instructions. " +
            "Confirm TODO_CLASS / TODO_METHOD is the right target."
        )

        for (returnIdx in returnIndices) {
            val returnInsn = method.getInstruction<OneRegisterInstruction>(returnIdx)
            val returnReg = returnInsn.registerA

            // Insert before the return: call injectGradientIntoJson, replace the return value.
            method.addInstructions(
                returnIdx,
                """
                invoke-static {v$returnReg}, Lcom/feurstagram/extension/NoteBubbleColors;->injectGradientIntoJson(Ljava/lang/String;)Ljava/lang/String;
                move-result-object v$returnReg
                """
            )
        }
    }
}
