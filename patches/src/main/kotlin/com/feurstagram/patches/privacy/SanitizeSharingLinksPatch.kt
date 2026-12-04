package com.feurstagram.patches.privacy

import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.shared.Constants.EXTENSION

private const val CLEANER = "Lcom/feurstagram/extension/LinkCleaner;"
private const val EXTENSION_PREFIX = "Lcom/feurstagram/extension/"

/**
 * A framework call a link leaves Instagram through, and whether it is an instance call, whose
 * stand-in takes the receiver first.
 */
private data class LinkExit(
    val definingClass: String,
    val name: String,
    val shape: String,
    val virtual: Boolean,
) {
    /** The LinkCleaner method of the same name that stands in for this call. */
    val standIn: String
        get() {
            val parameters = shape.substringAfter('(').substringBefore(')')
            val receiver = if (virtual) definingClass else ""
            return "$CLEANER->$name($receiver$parameters)${shape.substringAfter(')')}"
        }

    fun matches(instruction: Instruction): Boolean {
        val expected = if (virtual) {
            instruction.opcode == Opcode.INVOKE_VIRTUAL || instruction.opcode == Opcode.INVOKE_VIRTUAL_RANGE
        } else {
            instruction.opcode == Opcode.INVOKE_STATIC || instruction.opcode == Opcode.INVOKE_STATIC_RANGE
        }
        if (!expected) return false
        val call = (instruction as? ReferenceInstruction)?.reference as? MethodReference ?: return false
        return call.definingClass == definingClass && call.name == name &&
            call.parameterTypes.joinToString("", "(", ")") + call.returnType == shape
    }
}

// The exits and their shapes are HushGram's Sanitize sharing links list
// (https://github.com/SysAdminDoc/HushGram, GPL-3.0), where they are checked on Instagram 450 to 457.
// All of them are Android framework calls, so no obfuscated Instagram name is involved.
private val LINK_EXITS = listOf(
    // Every copy to the clipboard, and the older text call a share sheet's Copy link makes.
    LinkExit("Landroid/content/ClipboardManager;", "setPrimaryClip", "(Landroid/content/ClipData;)V", true),
    LinkExit("Landroid/text/ClipboardManager;", "setText", "(Ljava/lang/CharSequence;)V", true),
    LinkExit("Landroid/content/ClipboardManager;", "setText", "(Ljava/lang/CharSequence;)V", true),
    // Every system share sheet: the shared text rides in the target intent's EXTRA_TEXT.
    LinkExit(
        "Landroid/content/Intent;", "createChooser",
        "(Landroid/content/Intent;Ljava/lang/CharSequence;)Landroid/content/Intent;", false,
    ),
    LinkExit(
        "Landroid/content/Intent;", "createChooser",
        "(Landroid/content/Intent;Ljava/lang/CharSequence;Landroid/content/IntentSender;)Landroid/content/Intent;",
        false,
    ),
    // Every activity Instagram starts: a share straight to one app, and a bio link through a click tracker.
    LinkExit("Landroid/content/Context;", "startActivity", "(Landroid/content/Intent;)V", true),
    LinkExit("Landroid/content/Context;", "startActivity", "(Landroid/content/Intent;Landroid/os/Bundle;)V", true),
)

private fun exitFor(instruction: Instruction): LinkExit? = LINK_EXITS.firstOrNull { it.matches(instruction) }

/** The static call that takes the place of [instruction], over the same registers, or null for another shape. */
private fun replacement(instruction: Instruction, exit: LinkExit): String? = when (instruction) {
    is FiveRegisterInstruction -> {
        val registers = listOf(
            instruction.registerC, instruction.registerD, instruction.registerE,
            instruction.registerF, instruction.registerG,
        ).take(instruction.registerCount).joinToString(", ") { "v$it" }
        "invoke-static { $registers }, ${exit.standIn}"
    }
    is RegisterRangeInstruction -> {
        val first = instruction.startRegister
        val last = first + instruction.registerCount - 1
        "invoke-static/range { v$first .. v$last }, ${exit.standIn}"
    }
    else -> null
}

/**
 * Instagram's share links carry ids that tie a link back to the account that shared it. Every
 * place a link leaves the app goes through an Android framework call: a clipboard copy, a share
 * sheet, or an activity start. This patch rewrites every such call in the app to a
 * LinkCleaner stand-in with the same arguments, which cleans the Instagram links in the text and
 * makes the real call. A switch (Privacy, on by default) turns the cleaning off at runtime.
 *
 * Not ported from HushGram: the cleaning of the link a post's copy-link answer carries as it is
 * read from the server, and of the in-app browser's Share and Copy link. Both are matched by
 * obfuscated names and strings that change with the build; every copy and share still leaves
 * through the framework calls above, so the links are cleaned there instead.
 */
@Suppress("unused")
val sanitizeSharingLinksPatch = bytecodePatch(
    name = "Sanitize sharing links",
    description = "Removes tracking tags from the links you copy or share, and opens bio links " +
        "without Instagram's click tracker. The link still opens the same post, reel, story or " +
        "profile. Gated on the Sanitize sharing links toggle, on by default.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    extendWith(EXTENSION)

    execute {
        var rewritten = 0
        classDefForEach classes@{ classDef ->
            // Never rewrite our own helpers: LinkCleaner makes the real calls, and rewriting
            // those would make it call itself forever.
            if (classDef.type.startsWith(EXTENSION_PREFIX)) return@classes

            // Cheap immutable pre-scan, so a mutable proxy is made only where there is work.
            val touches = classDef.methods.any { method ->
                method.implementation?.instructions?.any { exitFor(it) != null } == true
            }
            if (!touches) return@classes

            mutableClassDefBy(classDef).methods.forEach methods@{ method ->
                method.implementation ?: return@methods
                // Collect first, rewrite after. replaceInstruction swaps one for one, so the
                // indices stay valid.
                val sites = method.instructions.withIndex().mapNotNull { (index, instruction) ->
                    exitFor(instruction)?.let { index to it }
                }
                for ((index, exit) in sites) {
                    val text = replacement(method.instructions[index], exit) ?: continue
                    method.replaceInstruction(index, text)
                    rewritten++
                }
            }
        }
        if (rewritten == 0) {
            throw PatchException(
                "Sanitize sharing links: no clipboard, share sheet or activity-start call was found to reroute",
            )
        }
    }
}
