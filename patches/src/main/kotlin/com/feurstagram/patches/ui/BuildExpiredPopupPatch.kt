package com.feurstagram.patches.ui

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.shared.Constants.EXTENSION

private const val BUILD_EXPIRY_CLASS = "Lcom/feurstagram/extension/BuildExpiry;"

// Method that puts the "this version of Instagram has expired" lockout over the main
// activity. Idea and anchor string come from HushGram's Remove build expired popup
// (https://github.com/SysAdminDoc/HushGram, GPL-3.0), checked there against 457.0.0.55.73.
// Another method of the same class carries the same string with a boolean parameter, so the
// FragmentActivity first parameter is what tells them apart. Not compiled or run here.
internal object BuildExpiredLockoutFingerprint : Fingerprint(
    returnType = "V",
    custom = { method, _ ->
        val params = method.parameterTypes.map(CharSequence::toString)
        params.size == 2 &&
            params[0] == "Landroidx/fragment/app/FragmentActivity;" &&
            params[1].startsWith("L") &&
            method.implementation?.instructions?.any {
                (it.opcode == Opcode.CONST_STRING || it.opcode == Opcode.CONST_STRING_JUMBO) &&
                    ((it as ReferenceInstruction).reference as StringReference).string == "lockout_active"
            } == true
    },
)

@Suppress("unused")
val buildExpiredPopupPatch = bytecodePatch(
    name = "Remove build expired popup",
    description = "Stops Instagram from locking you out with a screen that says this version " +
        "is too old. A patched build cannot update itself, so it would stop working after a few " +
        "weeks. Gated on the Build expired screen toggle, on by default.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    extendWith(EXTENSION)

    execute {
        BuildExpiredLockoutFingerprint.method.apply {
            val impl = implementation
                ?: throw PatchException("Build expired lockout has no implementation")
            val isStatic = (accessFlags and 0x8) != 0
            val parameterRegisters = parameterTypes.sumOf { if (it.toString() == "J" || it.toString() == "D") 2 else 1 } +
                (if (isStatic) 0 else 1)
            // v0 must be free at entry: registers above the locals are the parameters.
            if (impl.registerCount - parameterRegisters < 1) {
                throw PatchException("Build expired lockout has no free register")
            }

            addInstructionsWithLabels(
                0,
                """
                    invoke-static { }, $BUILD_EXPIRY_CLASS->suppress()Z
                    move-result v0
                    if-eqz v0, :lockout
                    return-void
                """,
                ExternalLabel("lockout", getInstruction(0)),
            )
        }
    }
}
