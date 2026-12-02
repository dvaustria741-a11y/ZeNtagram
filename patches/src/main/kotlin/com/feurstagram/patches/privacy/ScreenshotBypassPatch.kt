package com.feurstagram.patches.privacy

import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.shared.Constants.EXTENSION

private const val SCREEN_CAPTURE = "Lcom/feurstagram/extension/ScreenCapture;"

/** A framework call to reroute: where it lives, its name, its parameters, and the static replacement. */
private class Reroute(
    val definingClass: String,
    val name: String,
    val parameterTypes: List<String>,
    val replacement: String,
)

private val REROUTES = listOf(
    Reroute(
        "Landroid/view/Window;", "setFlags", listOf("I", "I"),
        "$SCREEN_CAPTURE->setFlags(Landroid/view/Window;II)V",
    ),
    Reroute(
        "Landroid/view/Window;", "addFlags", listOf("I"),
        "$SCREEN_CAPTURE->addFlags(Landroid/view/Window;I)V",
    ),
    Reroute(
        "Landroid/view/SurfaceView;", "setSecure", listOf("Z"),
        "$SCREEN_CAPTURE->setSecure(Landroid/view/SurfaceView;Z)V",
    ),
)

private fun Instruction.reroute(): Reroute? {
    if (opcode != Opcode.INVOKE_VIRTUAL) return null
    val ref = (this as? ReferenceInstruction)?.reference as? MethodReference ?: return null
    return REROUTES.firstOrNull {
        it.definingClass == ref.definingClass &&
            it.name == ref.name &&
            it.parameterTypes == ref.parameterTypes.map(CharSequence::toString)
    }
}

/**
 * Instagram can mark a window secure (FLAG_SECURE) or a SurfaceView secure, which makes
 * Android refuse screenshots and screen recording of it. Like the colour-mode patch, this
 * matches framework method references only, so no obfuscated Instagram name is involved:
 * every `Window.setFlags(int, int)`, `Window.addFlags(int)` and `SurfaceView.setSecure(boolean)`
 * call in the app becomes a static call into `ScreenCapture`, which drops the secure bit
 * when "Allow screenshots everywhere" is on.
 *
 * Only plain `invoke-virtual` call sites are rewritten (the `/range` form is not used for
 * calls with so few arguments). A secure flag set by another route, such as a
 * `WindowManager.LayoutParams` built with the flag, is not covered.
 */
@Suppress("unused")
val screenshotBypassPatch = bytecodePatch(
    name = "Allow screenshots",
    description = "Removes Instagram's screenshot and screen-recording block (FLAG_SECURE) when " +
        "the setting is on. Off by default.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    extendWith(EXTENSION)

    execute {
        classDefForEach classes@{ classDef ->
            // Our own helper legitimately calls these methods; rewriting them would recurse.
            if (classDef.type.startsWith("Lcom/feurstagram/extension/")) return@classes

            val touches = classDef.methods.any { method ->
                method.implementation?.instructions?.any { it.reroute() != null } == true
            }
            if (!touches) return@classes

            mutableClassDefBy(classDef).methods.forEach methods@{ method ->
                method.implementation ?: return@methods
                val targets = method.instructions.withIndex()
                    .mapNotNull { (index, insn) -> insn.reroute()?.let { index to it } }
                    .toList()

                for ((index, reroute) in targets) {
                    val insn = method.instructions[index] as FiveRegisterInstruction
                    val registers = listOf(
                        insn.registerC, insn.registerD, insn.registerE,
                    ).take(insn.registerCount)
                    method.replaceInstruction(
                        index,
                        "invoke-static { ${registers.joinToString(", ") { "v$it" }} }, " +
                            reroute.replacement,
                    )
                }
            }
        }
    }
}
