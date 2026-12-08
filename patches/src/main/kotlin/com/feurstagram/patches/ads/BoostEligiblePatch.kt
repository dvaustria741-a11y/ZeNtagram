package com.feurstagram.patches.ads

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.shared.Constants.EXTENSION

private const val BOOST_ELIGIBLE = "Lcom/feurstagram/extension/BoostEligible;"

// ----- Reels (Clips) boost gate ------------------------------------------------
//
// ClipsSelfViewFooterNavbarItemData carries the `canLaunchBoost` boolean that
// gates the Boost button in the Reels self-view footer. The class name is fully
// preserved in this build (not obfuscated). Its getter returns Z and reads one
// IGET_BOOLEAN from the data object. We prepend a check: if the toggle is on,
// return true before Instagram's own value is read.
//
// Fingerprint anchors (Instagram 457.0.0.55.73):
//   class = Linstagram/features/clips/viewer/feature/selfviewfooternavbar/domain/ClipsSelfViewFooterNavbarItemData;
//   returnType = Z, parameters = []
//   body contains IGET_BOOLEAN (the field read)
//
// If PatchException fires here, run the mirror script and check whether the
// class was renamed or the boolean was inlined.

internal object ReelsBoostGateFingerprint : Fingerprint(
    returnType = "Z",
    parameters = emptyList(),
    custom = { method, classDef ->
        classDef.type ==
            "Linstagram/features/clips/viewer/feature/selfviewfooternavbar/domain/ClipsSelfViewFooterNavbarItemData;" &&
            method.implementation?.instructions?.any { it.opcode == Opcode.IGET_BOOLEAN } == true
    },
)

// ----- Feed / Post JSON deserializer -------------------------------------------
//
// The feed media response carries `"is_boost_eligible": true/false`. A single
// method in an obfuscated class reads this string key and stores the parsed
// boolean onto the media model via IPUT_BOOLEAN. We inject before that store:
// if the toggle is on, write 1 instead of the server's value.
//
// Fingerprint anchors (classes7.dex / classes22.dex — obfuscated class name):
//   strings = ["is_boost_eligible"]
//   body contains IPUT_BOOLEAN
//
// If PatchException fires ("no IPUT_BOOLEAN after …"), the JSON library may
// be boxing the value differently — run the mirror script to find the actual
// opcode sequence around the string ref.

internal object FeedBoostEligibleFingerprint : Fingerprint(
    strings = listOf("is_boost_eligible"),
    custom = { method, _ ->
        method.implementation?.instructions?.any { it.opcode == Opcode.IPUT_BOOLEAN } == true
    },
)

// -------------------------------------------------------------------------------

@Suppress("unused")
val boostEligiblePatch = bytecodePatch(
    name = "Boost eligible unlock",
    description = "Shows the Boost button on posts and Reels regardless of server eligibility. " +
        "Whether the server accepts the boost-creation request is NOT verified — " +
        "this only removes the client UI gate. Off by default; toggle in More tweaks.",
    default = false,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    extendWith(EXTENSION)

    execute {

        // --- 1. Reels boost gate ---
        ReelsBoostGateFingerprint.method.apply {
            val regs = implementation?.registerCount ?: 0
            if (regs < 1) throw PatchException("Reels boost gate: no registers in method")
            addInstructionsWithLabels(
                0,
                """
                    invoke-static {}, $BOOST_ELIGIBLE->isUnlocked()Z
                    move-result v0
                    if-eqz v0, :instagram
                    const/4 v0, 0x1
                    return v0
                """,
                ExternalLabel("instagram", getInstruction(0)),
            )
        }

        // --- 2. Feed JSON deserializer ---
        FeedBoostEligibleFingerprint.method.apply {
            val insns = instructions.toList()

            // Find the const-string "is_boost_eligible" instruction index.
            val strIdx = insns.indexOfFirst { ins ->
                ins.opcode == Opcode.CONST_STRING &&
                    ((ins as? ReferenceInstruction)?.reference as? StringReference)
                        ?.string == "is_boost_eligible"
            }
            if (strIdx == -1)
                throw PatchException(
                    "Feed boost: const-string \"is_boost_eligible\" not found in method body — " +
                        "run the mirror script to verify the string is still used as a literal here",
                )

            // The IPUT_BOOLEAN that stores the parsed value lands within ~12 instructions.
            val putIdx = (strIdx..minOf(strIdx + 12, insns.size - 1)).firstOrNull {
                insns[it].opcode == Opcode.IPUT_BOOLEAN
            } ?: throw PatchException(
                "Feed boost: no IPUT_BOOLEAN within 12 instructions after \"is_boost_eligible\" " +
                    "(strIdx=$strIdx) — the JSON parser may box through a wrapper; " +
                    "run the mirror script and inspect the opcode sequence",
            )

            val reg = (insns[putIdx] as OneRegisterInstruction).registerA
            if (reg > 15)
                throw PatchException("Feed boost: register v$reg is out of 4-bit range")

            addInstructionsWithLabels(
                putIdx,
                """
                    invoke-static {}, $BOOST_ELIGIBLE->isUnlocked()Z
                    move-result v$reg
                    if-eqz v$reg, :instagram
                    const/4 v$reg, 0x1
                    :instagram
                    nop
                """,
                ExternalLabel("instagram", insns[putIdx]),
            )
        }
    }
}
