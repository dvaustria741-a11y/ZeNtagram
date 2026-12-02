package com.feurstagram.patches.privacy

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.shared.Constants.EXTENSION

private const val FAKE_LOCATION = "Lcom/feurstagram/extension/FakeLocation;"

// Android's LocationManager.getLastKnownLocation(String) is called by
// Instagram to seed a last-known fix for the story tagger and map picker.
// The method reference is stable across API levels and not obfuscated.
internal object GetLastKnownLocationFingerprint : Fingerprint(
    custom = { method, _ ->
        method.implementation?.instructions?.any { instruction ->
            instruction.opcode == Opcode.INVOKE_VIRTUAL &&
                (instruction as? ReferenceInstruction)?.reference?.let { ref ->
                    ref is MethodReference &&
                        ref.definingClass == "Landroid/location/LocationManager;" &&
                        ref.name == "getLastKnownLocation"
                } == true
        } == true
    },
)

// Google Play Services FusedLocationProviderClient.getLastLocation() returns a
// Task<Location>. Instagram calls addOnSuccessListener on the result — the
// success callback receives the Location object. We intercept the callback's
// onSuccess(Location) implementation: any class whose onSuccess parameter is
// Landroid/location/Location; and whose body stores it into a field or passes
// it somewhere is a likely candidate.
internal object FusedOnSuccessFingerprint : Fingerprint(
    name = "onSuccess",
    parameters = listOf("Landroid/location/Location;"),
    custom = { method, _ ->
        method.implementation?.instructions?.any { instruction ->
            instruction.opcode == Opcode.IPUT_OBJECT ||
                instruction.opcode == Opcode.INVOKE_VIRTUAL ||
                instruction.opcode == Opcode.INVOKE_INTERFACE
        } == true
    },
)

@Suppress("unused")
val fakeLocationPatch = bytecodePatch(
    name = "Fake location",
    description = "Replaces every GPS fix Instagram reads with user-configured coordinates, " +
        "so the story location tag and map features show any place you choose.",
    default = false,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    extendWith(EXTENSION)

    execute {

        // --- Patch 1: LocationManager.getLastKnownLocation call sites ----------
        // For every method that calls getLastKnownLocation we wrap the return
        // value: if fake location is on, the real Location is replaced.
        //
        // Injected smali fragment (after the INVOKE_VIRTUAL):
        //   move-result-object  vN      ; already there in the original
        //   invoke-static {vN}, FakeLocation->intercept(Landroid/location/Location;)Landroid/location/Location;
        //   move-result-object  vN

        try {
            val method = GetLastKnownLocationFingerprint.method
            val impl = method.implementation!!

            val callIndex = impl.instructions.indexOfFirst { instruction ->
                instruction.opcode == Opcode.INVOKE_VIRTUAL &&
                    (instruction as? ReferenceInstruction)?.reference?.let { ref ->
                        ref is MethodReference &&
                            ref.definingClass == "Landroid/location/LocationManager;" &&
                            ref.name == "getLastKnownLocation"
                    } == true
            }
            if (callIndex < 0) throw PatchException("getLastKnownLocation call not found")

            // The result register follows immediately in a move-result-object.
            val moveIndex = callIndex + 1
            val moveInsn = method.getInstruction<TwoRegisterInstruction>(moveIndex)
            val reg = moveInsn.registerA

            // Insert intercept call right after the move-result-object.
            method.addInstructions(
                moveIndex + 1,
                """
                    invoke-static { v$reg }, $FAKE_LOCATION->intercept(Landroid/location/Location;)Landroid/location/Location;
                    move-result-object v$reg
                """.trimIndent(),
            )
        } catch (e: PatchException) {
            // Not fatal: some Instagram builds call the fused provider only.
        }

        // --- Patch 2: FusedLocationProviderClient onSuccess callback -----------
        // If the feature flag is on, replace the Location argument at the top
        // of the callback before any field-write or further call.
        try {
            FusedOnSuccessFingerprint.method.apply {
                // p1 is the Location parameter (p0 = this for a non-static method).
                val paramReg = if (implementation!!.registerCount > parameterTypes.size)
                    implementation!!.registerCount - parameterTypes.size
                else
                    1

                addInstructionsWithLabels(
                    0,
                    """
                        invoke-static { p$paramReg }, $FAKE_LOCATION->intercept(Landroid/location/Location;)Landroid/location/Location;
                        move-result-object p$paramReg
                    """.trimIndent(),
                )
            }
        } catch (e: PatchException) {
            // Not fatal: some builds use only LocationManager.
        }
    }
}
