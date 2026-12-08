package com.feurstagram.patches

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.shared.Constants.EXTENSION
import com.feurstagram.patches.shared.Constants.EXTENSION_PACKAGE

// ── Anchors ───────────────────────────────────────────────────────────────────
//
// UNVERIFIED — class name below is a placeholder.
// Run the androguard mirror script and replace TODO_CLASS with the real
// obfuscated class name before this patch executes correctly.
//
// Resolver: find the method that:
//   • is in TODO_CLASS (replace with real type)
//   • contains the constant string "background_color_hex"
//   • has return type Ljava/lang/String;
// Then intercept every return-object instruction and route it through
// NoteBubbleColors.injectGradientIntoJson() so the JSON payload picks up
// gradient data before it leaves the method.

private const val ANCHOR_COLOR = "background_color_hex"
private const val TODO_CLASS   = "TODO_CLASS"

private const val NOTE_BUBBLE_COLORS = "$EXTENSION_PACKAGE/NoteBubbleColors;"

private fun com.android.tools.smali.dexlib2.iface.instruction.Instruction.string(): String? =
    ((this as? ReferenceInstruction)?.reference as? StringReference)?.string

@Suppress("unused")
val noteGradientPatch = bytecodePatch(
    name = "Note Gradient",
    description = "Intercepts the note customization JSON builder and injects gradient data " +
        "before each return so NoteBubbleColors.injectGradientIntoJson() can append " +
        "gradient fields. UNVERIFIED: replace TODO_CLASS with the real obfuscated " +
        "class found by the androguard mirror script.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    extendWith(EXTENSION)

    execute {

        // ── Find the JSON builder method ──────────────────────────────────────
        val candidates = mutableListOf<Pair<String, String>>()
        classDefForEach { cls ->
            if (!cls.type.contains(TODO_CLASS)) return@classDefForEach
            for (method in cls.methods) {
                if (method.returnType != "Ljava/lang/String;") continue
                val strings = method.implementation?.instructions
                    ?.mapNotNull { it.string() }?.toSet() ?: continue
                if (ANCHOR_COLOR in strings) {
                    candidates += cls.type to method.name
                }
            }
        }

        if (candidates.isEmpty()) {
            throw PatchException(
                "NoteGradientPatch: no match for TODO_CLASS + \"$ANCHOR_COLOR\" " +
                "with return type Ljava/lang/String;.\n" +
                "Run the androguard mirror script and replace TODO_CLASS."
            )
        }
        if (candidates.size != 1) {
            throw PatchException(
                "NoteGradientPatch: expected 1 candidate, found ${candidates.size}: " +
                candidates.take(5)
            )
        }

        val (ownerType, methodName) = candidates.single()

        val targetMethod = mutableClassDefBy(ownerType).methods.single {
            it.name == methodName &&
                it.returnType == "Ljava/lang/String;" &&
                it.implementation?.instructions?.mapNotNull { i -> i.string() }
                    ?.contains(ANCHOR_COLOR) == true
        }

        // ── Intercept every return-object, reversed to preserve indices ───────
        //
        // For each return-object instruction at index i, inject:
        //   invoke-static {vReturn}, NoteBubbleColors->injectGradientIntoJson(String)String
        //   move-result-object vReturn
        // before the return. Reversed so earlier indices remain valid.
        //
        // vReturn is in the return-object operand — the register used in each
        // return-object is extracted from the instruction bytes.
        // UNVERIFIED: register number; mirror script confirms the actual vN.

        val insns = targetMethod.instructions.toList()
        val returnIndices = insns
            .mapIndexedNotNull { idx, insn ->
                if (insn.opcode == Opcode.RETURN_OBJECT) idx else null
            }
            .reversed()

        if (returnIndices.isEmpty()) {
            throw PatchException(
                "NoteGradientPatch: no return-object instructions found in $ownerType.$methodName"
            )
        }

        for (index in returnIndices) {
            // The return-object operand register must be confirmed with the mirror
            // script. Using v0 here as a placeholder — replace after verification.
            // TODO_RETURN_REG: replace with the actual register from mirror output.
            targetMethod.addInstructions(
                index,
                """
                invoke-static {TODO_RETURN_REG}, $NOTE_BUBBLE_COLORS->injectGradientIntoJson(Ljava/lang/String;)Ljava/lang/String;
                move-result-object TODO_RETURN_REG
                """
            )
        }
    }
}
