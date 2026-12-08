package com.feurstagram.patches

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.feurstagram.patches.creation.noteComboColorPatch
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.shared.Constants.EXTENSION_PACKAGE

// Runs after "Note combined colors" and repeats its gradient call with a second field name.
// EXPERIMENT: in this build "background_gradient_colors" is a story text color field. That the
// note request accepts it is NOT verified.
private const val COMBO_KEY = "|background_color_gradient_hexes"
private const val KEY = "|background_gradient_colors"
private const val TARGET = "$EXTENSION_PACKAGE/NoteBubbleColors;->" +
    "gradient(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;)V"

@Suppress("unused")
val noteGradientPatch = bytecodePatch(
    name = "Note Gradient",
    description = "Also sends a combined color's list as background_gradient_colors. EXPERIMENT: " +
        "if posting a combined color fails, turn this patch off first.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    dependsOn(noteComboColorPatch)

    execute {
        // Find the stock request method first, then read the combined color hook inside the
        // mutable copy, where the other patch's instructions are.
        val anchors = setOf("CreateInboxTrayItemRequest", "note_customization", "font_style")
        val hits = mutableListOf<Pair<String, String>>()
        classDefForEach { cls ->
            for (method in cls.methods) {
                val strings = method.implementation?.instructions?.mapNotNull {
                    ((it as? ReferenceInstruction)?.reference as? StringReference)?.string
                }?.toSet() ?: continue
                if (strings.containsAll(anchors)) hits += cls.type to method.name
            }
        }
        if (hits.size != 1) throw PatchException("Note gradient: expected 1 request method, found ${hits.size}")
        val (type, name) = hits.single()
        val method = mutableClassDefBy(type).methods.single {
            it.name == name && it.implementation?.instructions?.any { i ->
                ((i as? ReferenceInstruction)?.reference as? StringReference)?.string == "note_customization"
            } == true
        }
        val insns = method.instructions.toList()
        val at = insns.indexOfFirst {
            ((it as? ReferenceInstruction)?.reference as? StringReference)?.string?.endsWith(COMBO_KEY) == true
        }
        if (at < 0) throw PatchException("Note gradient: the combined color hook is missing")
        val spec = ((insns[at] as ReferenceInstruction).reference as StringReference).string
            .removeSuffix(COMBO_KEY) + KEY
        val call = insns[at + 1] as? FiveRegisterInstruction
            ?: throw PatchException("Note gradient: no call after the combined color spec")
        method.addInstructions(
            at + 2,
            """
                const-string v${call.registerE}, "$spec"
                invoke-static { v${call.registerC}, v${call.registerD}, v${call.registerE} }, $TARGET
            """,
        )
    }
}
