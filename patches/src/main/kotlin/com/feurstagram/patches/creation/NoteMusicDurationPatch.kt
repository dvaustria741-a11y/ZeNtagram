package com.feurstagram.patches.creation

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM

// The Notes music editor sheet carries its own name as a string constant.
// Seen on 457.0.0.55.73: one class holds it together with an onViewCreated.
// A second class (event-name enum) holds the same string but has no onViewCreated.
private const val SHEET_ANCHOR = "music_notes_editor_sheet"

private val ON_VIEW_CREATED_PARAMS = listOf("Landroid/view/View;", "Landroid/os/Bundle;")

// onViewCreated seeds the clip length: duration = min(trackLengthMs, 30000).
// That value feeds the trim window width, the "30" label and the
// "duration" field of music_note_create_info.
private const val OLD_CAP_MS = 30_000

// Reads the length chosen in Settings (default 60 s).
private const val NOTE_MUSIC_DURATION = "Lcom/feurstagram/extension/NoteMusicDuration;"

private val CONST_OPCODES = setOf(
    Opcode.CONST_4, Opcode.CONST_16, Opcode.CONST, Opcode.CONST_HIGH16,
)

@Suppress("unused")
val noteMusicDurationPatch = bytecodePatch(
    name = "Note music 60-second clip",
    description = "Notes music clip length: 60 s by default, 15 to 90 s in Settings.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    execute {
        val sheetTypes = mutableListOf<String>()

        classDefForEach { cls ->
            val hasAnchor = cls.methods.any { method ->
                method.implementation?.instructions?.any { insn ->
                    ((insn as? ReferenceInstruction)?.reference as? StringReference)
                        ?.string == SHEET_ANCHOR
                } == true
            }
            if (!hasAnchor) return@classDefForEach

            val hasOnViewCreated = cls.methods.any { method ->
                method.name == "onViewCreated" &&
                    method.parameterTypes.map { it.toString() } == ON_VIEW_CREATED_PARAMS
            }
            if (hasOnViewCreated) sheetTypes.add(cls.type)
        }

        if (sheetTypes.size != 1)
            throw PatchException(
                "Notes music sheet: expected 1 class with \"$SHEET_ANCHOR\" and onViewCreated, " +
                    "found ${sheetTypes.size}: ${sheetTypes.take(5)}"
            )

        val method = mutableClassDefBy(sheetTypes.single())
            .methods
            .firstOrNull {
                it.name == "onViewCreated" &&
                    it.parameterTypes.map { p -> p.toString() } == ON_VIEW_CREATED_PARAMS
            } ?: throw PatchException("Notes music sheet: onViewCreated not found")

        val sites = method.instructions
            .filter { it.opcode in CONST_OPCODES }
            .filter { (it as NarrowLiteralInstruction).narrowLiteral == OLD_CAP_MS }
            .sortedByDescending { it.location.index }

        if (sites.isEmpty())
            throw PatchException("Notes music sheet: no $OLD_CAP_MS literal in onViewCreated")

        sites.forEach { instruction ->
            val index = instruction.location.index
            val register = (instruction as OneRegisterInstruction).registerA
            method.replaceInstruction(
                index,
                "invoke-static { }, $NOTE_MUSIC_DURATION->capMs()I",
            )
            method.addInstructions(index + 1, "move-result v$register")
        }
    }
}
