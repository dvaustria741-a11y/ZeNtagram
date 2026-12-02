package com.feurstagram.patches.privacy

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.shared.Constants.EXTENSION
import java.util.logging.Logger

private const val FAKE_LOCATION = "Lcom/feurstagram/extension/FakeLocation;"
private const val LOCATION_MANAGER = "Landroid/location/LocationManager;"
private const val LOCATION_LISTENER = "Landroid/location/LocationListener;"
private const val LOCATION = "Landroid/location/Location;"
private const val LOCATION_RESULT = "Lcom/google/android/gms/location/LocationResult;"
private const val STRING = "Ljava/lang/String;"
private const val LOOPER = "Landroid/os/Looper;"
private const val CANCELLATION_SIGNAL = "Landroid/os/CancellationSignal;"
private const val EXECUTOR = "Ljava/util/concurrent/Executor;"
private const val CONSUMER = "Ljava/util/function/Consumer;"
private const val FUSED_CLIENT = "Lcom/google/android/gms/location/FusedLocationProviderClient;"
private const val FUSED_API = "Lcom/google/android/gms/location/FusedLocationProviderApi;"
private const val GMS_TASK = "Lcom/google/android/gms/tasks/Task;"

private val logger = Logger.getLogger("FakeLocationPatch")

/** A framework call to reroute: where it lives, its name, its parameters, and the static replacement. */
private class LocationReroute(
    val name: String,
    val parameterTypes: List<String>,
    val replacement: String,
    val definingClass: String = LOCATION_MANAGER,
)

// Only framework references are matched, so no obfuscated Instagram name is involved and
// every call site in the app is covered, not just the first one a fingerprint finds.
private val LOCATION_REROUTES = listOf(
    LocationReroute(
        "getLastKnownLocation", listOf(STRING),
        "$FAKE_LOCATION->getLastKnownLocation(${LOCATION_MANAGER}${STRING})${LOCATION}",
    ),
    LocationReroute(
        "isProviderEnabled", listOf(STRING),
        "$FAKE_LOCATION->isProviderEnabled(${LOCATION_MANAGER}${STRING})Z",
    ),
    LocationReroute(
        "isLocationEnabled", emptyList(),
        "$FAKE_LOCATION->isLocationEnabled(${LOCATION_MANAGER})Z",
    ),
    LocationReroute(
        "requestLocationUpdates", listOf(STRING, "J", "F", LOCATION_LISTENER),
        "$FAKE_LOCATION->requestLocationUpdates(${LOCATION_MANAGER}${STRING}JF${LOCATION_LISTENER})V",
    ),
    LocationReroute(
        "requestLocationUpdates", listOf(STRING, "J", "F", LOCATION_LISTENER, LOOPER),
        "$FAKE_LOCATION->requestLocationUpdates(${LOCATION_MANAGER}${STRING}JF${LOCATION_LISTENER}${LOOPER})V",
    ),
    LocationReroute(
        "requestSingleUpdate", listOf(STRING, LOCATION_LISTENER, LOOPER),
        "$FAKE_LOCATION->requestSingleUpdate(${LOCATION_MANAGER}${STRING}${LOCATION_LISTENER}${LOOPER})V",
    ),
    LocationReroute(
        "getCurrentLocation", listOf(STRING, CANCELLATION_SIGNAL, EXECUTOR, CONSUMER),
        "$FAKE_LOCATION->getCurrentLocation(${LOCATION_MANAGER}${STRING}${CANCELLATION_SIGNAL}${EXECUTOR}${CONSUMER})V",
    ),
    LocationReroute(
        "requestLocationUpdates", listOf(STRING, "J", "F", EXECUTOR, LOCATION_LISTENER),
        "$FAKE_LOCATION->requestLocationUpdates(${LOCATION_MANAGER}${STRING}JF${EXECUTOR}${LOCATION_LISTENER})V",
    ),
    LocationReroute(
        "removeUpdates", listOf(LOCATION_LISTENER),
        "$FAKE_LOCATION->removeUpdates(${LOCATION_MANAGER}${LOCATION_LISTENER})V",
    ),
    // Sink level: Instagram 457 obfuscates its Play Services client, so source hooks miss it.
    // Whatever path delivered the Location, the app reads coordinates through these two
    // framework getters, which cannot be renamed.
    LocationReroute(
        "getLatitude", emptyList(),
        "$FAKE_LOCATION->getLatitude(${LOCATION})D",
        LOCATION,
    ),
    LocationReroute(
        "getLongitude", emptyList(),
        "$FAKE_LOCATION->getLongitude(${LOCATION})D",
        LOCATION,
    ),
)

private fun Instruction.locationReroute(): LocationReroute? {
    if (opcode != Opcode.INVOKE_VIRTUAL && opcode != Opcode.INVOKE_VIRTUAL_RANGE) return null
    val ref = (this as? ReferenceInstruction)?.reference as? MethodReference ?: return null
    if (ref.definingClass != LOCATION_MANAGER && ref.definingClass != LOCATION) return null
    val params = ref.parameterTypes.map(CharSequence::toString)
    return LOCATION_REROUTES.firstOrNull {
        it.definingClass == ref.definingClass && it.name == ref.name && it.parameterTypes == params
    }
}

/**
 * Play Services reads that return a value instead of calling back. The original call stays;
 * the code inserted after its move-result-object swaps the returned value for the fake one.
 */
private class FusedHook(val resultSmali: (String) -> String)

private fun Instruction.fusedHook(): FusedHook? {
    val interfaceCall = opcode == Opcode.INVOKE_INTERFACE || opcode == Opcode.INVOKE_INTERFACE_RANGE
    val virtualCall = opcode == Opcode.INVOKE_VIRTUAL || opcode == Opcode.INVOKE_VIRTUAL_RANGE
    if (!interfaceCall && !virtualCall) return null
    val ref = (this as? ReferenceInstruction)?.reference as? MethodReference ?: return null
    return when {
        ref.definingClass == FUSED_CLIENT && ref.returnType == GMS_TASK &&
            (ref.name == "getLastLocation" || ref.name == "getCurrentLocation") ->
            FusedHook { reg ->
                "invoke-static/range { $reg .. $reg }, " +
                    "$FAKE_LOCATION->interceptTask(Ljava/lang/Object;)Ljava/lang/Object;\n" +
                    "move-result-object $reg\n" +
                    "check-cast $reg, $GMS_TASK"
            }
        ref.definingClass == FUSED_API && ref.name == "getLastLocation" && ref.returnType == LOCATION ->
            FusedHook { reg ->
                "invoke-static/range { $reg .. $reg }, $FAKE_LOCATION->intercept(${LOCATION})${LOCATION}\n" +
                    "move-result-object $reg"
            }
        else -> null
    }
}

/**
 * The replacement keeps the original registers and argument order. Calls with six or more
 * argument registers (the long and float overloads) are encoded as invoke-virtual/range,
 * so both encodings are handled.
 */
private fun Instruction.staticCall(replacement: String): String = when (this) {
    is FiveRegisterInstruction -> {
        val regs = listOf(registerC, registerD, registerE, registerF, registerG).take(registerCount)
        "invoke-static { ${regs.joinToString(", ") { "v$it" }} }, $replacement"
    }
    is RegisterRangeInstruction ->
        "invoke-static/range { v$startRegister .. v${startRegister + registerCount - 1} }, $replacement"
    else -> throw PatchException("Unexpected invoke encoding: $opcode")
}

private fun Method.isLocationChangedCallback() =
    implementation != null &&
        name == "onLocationChanged" &&
        returnType == "V" &&
        parameterTypes.map(CharSequence::toString) == listOf(LOCATION) &&
        accessFlags and AccessFlags.STATIC.value == 0

private fun Method.isLocationResultCallback() =
    implementation != null &&
        name == "onLocationResult" &&
        returnType == "V" &&
        parameterTypes.map(CharSequence::toString) == listOf(LOCATION_RESULT) &&
        accessFlags and AccessFlags.STATIC.value == 0

@Suppress("unused")
val fakeLocationPatch = bytecodePatch(
    name = "Fake location",
    description = "Replaces every GPS fix Instagram reads with user-configured coordinates, " +
        "so the story location tag, map features and live location sharing show any place you choose.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    extendWith(EXTENSION)

    execute {
        var rerouted = 0
        var changedCallbacks = 0
        var resultCallbacks = 0
        var fusedHooked = 0

        classDefForEach classes@{ classDef ->
            // Our own helper legitimately calls these methods; rewriting them would recurse.
            if (classDef.type.startsWith("Lcom/feurstagram/extension/")) return@classes

            val touches = classDef.methods.any { method ->
                val impl = method.implementation ?: return@any false
                method.isLocationChangedCallback() ||
                    method.isLocationResultCallback() ||
                    impl.instructions.any { it.locationReroute() != null || it.fusedHook() != null }
            }
            if (!touches) return@classes

            mutableClassDefBy(classDef).methods.forEach methods@{ method ->
                method.implementation ?: return@methods

                // 1. Framework call sites. Replacement is 1-for-1, so indices stay valid and the
                //    move-result that follows each call keeps working.
                val targets = method.instructions.withIndex()
                    .mapNotNull { (index, insn) -> insn.locationReroute()?.let { index to it } }
                    .toList()
                for ((index, reroute) in targets) {
                    val insn = method.instructions[index]
                    method.replaceInstruction(index, insn.staticCall(reroute.replacement))
                    rerouted++
                }

                // 1b. Play Services return values. Inserts shift later indices, so go last to first.
                val fusedTargets = method.instructions.withIndex()
                    .mapNotNull { (index, insn) -> insn.fusedHook()?.let { index to it } }
                    .toList()
                    .asReversed()
                for ((index, hook) in fusedTargets) {
                    val next = method.instructions.getOrNull(index + 1) ?: continue
                    if (next.opcode != Opcode.MOVE_RESULT_OBJECT) continue
                    val reg = "v${(next as OneRegisterInstruction).registerA}"
                    method.addInstructions(index + 2, hook.resultSmali(reg))
                    fusedHooked++
                }

                // 2. Callbacks, hooked after the call sites because they insert at index 0.
                //    Instance method: p0 is this, p1 is the single parameter.
                if (method.isLocationChangedCallback()) {
                    method.addInstructions(
                        0,
                        "invoke-static { p1 }, $FAKE_LOCATION->intercept(${LOCATION})${LOCATION}\n" +
                            "move-result-object p1",
                    )
                    changedCallbacks++
                } else if (method.isLocationResultCallback()) {
                    method.addInstructions(
                        0,
                        "invoke-static { p1 }, $FAKE_LOCATION->interceptLocationResult(Ljava/lang/Object;)Ljava/lang/Object;\n" +
                            "move-result-object p1\n" +
                            "check-cast p1, $LOCATION_RESULT",
                    )
                    resultCallbacks++
                }
            }
        }

        logger.info(
            "Fake location: $rerouted LocationManager call sites rerouted, " +
                "$changedCallbacks onLocationChanged and $resultCallbacks onLocationResult callbacks hooked, " +
                "$fusedHooked Play Services return values hooked",
        )

        // Fail visibly: a patch that found nothing would otherwise ship a toggle that does nothing.
        if (rerouted + changedCallbacks + resultCallbacks + fusedHooked == 0) {
            throw PatchException("Fake location: no location call sites or callbacks found in this build")
        }
    }
}
