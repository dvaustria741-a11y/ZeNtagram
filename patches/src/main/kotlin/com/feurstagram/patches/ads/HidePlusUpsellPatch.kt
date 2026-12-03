package com.feurstagram.patches.ads

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.shared.Constants.EXTENSION

private const val PLUS_UPSELL_CLASS = "Lcom/feurstagram/extension/PlusUpsell;"
private const val PATCH = "Hide Instagram Plus prompts"

// Anchors and approach from HushGram's Hide Instagram Plus prompts
// (https://github.com/SysAdminDoc/HushGram, GPL-3.0), checked there on 457.0.0.55.73.
private const val PLUS_DECISION = "eligibility_decision"
private const val PLUS_SERVER_UNAVAILABLE = "server_unavailable"
private const val USER_SESSION = "Lcom/instagram/common/session/UserSession;"
private const val PLUS_FETCH = "MetaSubsEntrypointExperienceBatchQuery"
private const val PLUS_SNAPSHOT =
    "Lcom/meta/foa/subs/entrypointexperience/MetaSubsEntrypointExperienceSnapshot;"

private const val STATIC = 0x8

private fun Method.loads(value: String): Boolean =
    implementation?.instructions?.any {
        (it.opcode == Opcode.CONST_STRING || it.opcode == Opcode.CONST_STRING_JUMBO) &&
            ((it as ReferenceInstruction).reference as StringReference).string == value
    } == true

/**
 * The one static method that loads both strings, takes the session first and answers a boolean.
 * Each Plus offer (the card on a held chat, the story menu row, the viewer list's diamond) asks it
 * whether to show, and shows nothing of Plus on a no.
 */
internal object PlusOfferCheckFingerprint : Fingerprint(
    returnType = "Z",
    custom = { method, _ ->
        (method.accessFlags and STATIC) != 0 &&
            method.parameterTypes.firstOrNull()?.toString() == USER_SESSION &&
            method.loads(PLUS_DECISION) && method.loads(PLUS_SERVER_UNAVAILABLE)
    },
)

/**
 * Where Meta's newer Plus offer is built: the one static method, in a class that also loads
 * [PLUS_FETCH], that takes a cached snapshot and returns the offer. Every spot treats no offer
 * as nothing to show.
 */
internal object PlusOfferBuilderFingerprint : Fingerprint(
    custom = { method, classDef ->
        (method.accessFlags and STATIC) != 0 &&
            method.returnType.startsWith("L") && method.returnType != "Ljava/lang/Object;" &&
            method.parameterTypes.any { it.toString() == PLUS_SNAPSHOT } &&
            classDef.methods.any { it.loads(PLUS_FETCH) }
    },
)

private fun MutableMethod.parameterRegisters(): Int =
    parameterTypes.sumOf { if (it.toString() == "J" || it.toString() == "D") 2 else 1 } +
        (if ((accessFlags and STATIC) != 0) 0 else 1)

/** Returns false or null from the first instruction while the extension says hide. */
private fun MutableMethod.holdWhileHidden(returnInstruction: String) {
    val impl = implementation ?: throw PatchException("$PATCH: $definingClass->$name has no body")
    // v0 must be free at entry: the parameters sit in the highest registers.
    if (impl.registerCount - parameterRegisters() < 1) {
        throw PatchException("$PATCH: $definingClass->$name has no free register")
    }
    addInstructionsWithLabels(
        0,
        """
            invoke-static { }, $PLUS_UPSELL_CLASS->hide()Z
            move-result v0
            if-eqz v0, :run
            const/4 v0, 0x0
            $returnInstruction
        """,
        ExternalLabel("run", getInstruction(0)),
    )
}

@Suppress("unused")
val hidePlusUpsellPatch = bytecodePatch(
    name = "Hide Instagram Plus prompts",
    description = "Takes Instagram's offers to try Plus out of chats, stories and menus. Nothing " +
        "that comes with Plus is turned on. Gated on the Plus prompts toggle, off by default. Not " +
        "selected by default: if Instagram's code differs, patching stops with a message naming " +
        "what was not found.",
    default = false,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    extendWith(EXTENSION)

    execute {
        PlusOfferCheckFingerprint.method.holdWhileHidden("return v0")
        PlusOfferBuilderFingerprint.method.holdWhileHidden("return-object v0")
    }
}
