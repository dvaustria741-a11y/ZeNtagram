package com.feurstagram.patches.creation

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.feurstagram.patches.quoicouview.params
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM

private object NoteMusicSelectionFingerprint : Fingerprint(
    custom = { method, _ ->
        method.implementation?.instructions?.any {
            ((it as? ReferenceInstruction)?.reference as? StringReference)
                ?.string == "note_music_selection"
        } == true
    },
)

private object NewSongSheetFingerprint : Fingerprint(
    custom = { method, _ ->
        val instructions = method.implementation?.instructions?.toList() ?: return@Fingerprint false
        val hasString = instructions.any {
            ((it as? ReferenceInstruction)?.reference as? StringReference)
                ?.string == "new_song"
        }
        val hasCap = instructions.any {
            (it as? NarrowLiteralInstruction)?.narrowLiteral?.let { v ->
                v == 30L || v == 30_000L
            } == true
        }
        hasString && hasCap
    },
)

private val CONST_OPCODES = setOf(
    Opcode.CONST_4, Opcode.CONST_16, Opcode.CONST, Opcode.CONST_HIGH16,
)

private fun isCap(v: Long) = v == 30L || v == 30_000L

private fun replacement(original: Long, register: Int): String = when (original) {
    30L  -> "const/16 v$register, 0x3c"
    else -> "const/16 v$register, 0xea60"
}

@Suppress("unused")
val noteMusicDurationPatch = bytecodePatch(
    name = "Note music 60-second clip",
    description = "Extends the Notes music-clip cap from 30 s to 60 s.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    execute {
        data class Target(val classType: String, val methodName: String, val params: List<String>)

        val targets = buildList {
            runCatching {
                val fp = NoteMusicSelectionFingerprint
                add(Target(fp.classDef.type, fp.method.name, fp.method.params))
            }
            runCatching {
                val fp = NewSongSheetFingerprint
                add(Target(fp.classDef.type, fp.method.name, fp.method.params))
            }
        }.distinctBy { it.classType + it.methodName + it.params }

        if (targets.isEmpty())
            throw PatchException("No note-music duration method found")

        var replacements = 0

        for ((classType, methodName, methodParams) in targets) {
            val mutableMethod = mutableClassDefBy(classType)
                .methods
                .firstOrNull { it.name == methodName && it.params == methodParams }
                ?: continue

            mutableMethod.instructions
                .filter { it.opcode in CONST_OPCODES }
                .filter { isCap((it as NarrowLiteralInstruction).narrowLiteral) }
                .sortedByDescending { it.location.index }
                .forEach { instruction ->
                    val literal = (instruction as NarrowLiteralInstruction).narrowLiteral
                    val register = (instruction as OneRegisterInstruction).registerA
                    mutableMethod.replaceInstruction(
                        instruction.location.index,
                        replacement(literal, register),
                    )
                    replacements++
                }
        }

        if (replacements == 0)
            throw PatchException("No 30-second cap literal found")
    }
}
