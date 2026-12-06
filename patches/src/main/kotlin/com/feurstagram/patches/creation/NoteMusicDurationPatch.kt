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

// String anchors present up to Instagram ~455. From 456 these strings moved to
// shared string-table helpers (static String A00(int) switches), so a
// StringReference scan misses them. Keep the fingerprints for older builds;
// Strategy C (classDefForEach) handles 456+.
private val ANCHOR_STRINGS = setOf(
    "note_music_selection",
    "new_song",
    "note_music",
    "song_note",
)

// Strategy A: string AND 30/30_000 literal in the same method (pre-456).
private object NewSongSheetFingerprint : Fingerprint(
    custom = { method, _ ->
        val insns = method.implementation?.instructions?.toList().orEmpty()
        insns.any {
            ((it as? ReferenceInstruction)?.reference as? StringReference)
                ?.string in ANCHOR_STRINGS
        } && insns.any {
            (it as? NarrowLiteralInstruction)?.narrowLiteral
                ?.let { v -> v == 30 || v == 30_000 } == true
        }
    },
)

// Strategy B: string anchor anywhere in the class (intermediate builds).
private object NoteMusicClassFingerprint : Fingerprint(
    custom = { method, _ ->
        method.implementation?.instructions?.any {
            ((it as? ReferenceInstruction)?.reference as? StringReference)
                ?.string in ANCHOR_STRINGS
        } == true
    },
)

private val CONST_OPCODES = setOf(
    Opcode.CONST_4, Opcode.CONST_16, Opcode.CONST, Opcode.CONST_HIGH16,
)

private fun isCap(v: Int) = v == 30 || v == 30_000

private fun replacement(original: Int, register: Int): String = when (original) {
    30   -> "const/16 v$register, 0x3c"       // 60 s
    else -> "const/16 v$register, 0xea60"     // 60 000 ms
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
            // Strategy A: exact same-method string+literal match (pre-456).
            runCatching {
                val fp = NewSongSheetFingerprint
                add(Target(fp.classDef.type, fp.method.name, fp.method.params))
            }

            // Strategy B: class-level string anchor; literal in any method of that class.
            runCatching {
                val classDef = NoteMusicClassFingerprint.classDef
                classDef.methods
                    .filter { method ->
                        method.implementation?.instructions?.any { insn ->
                            (insn as? NarrowLiteralInstruction)?.narrowLiteral
                                ?.let { v -> v == 30 || v == 30_000 } == true
                        } == true
                    }
                    .forEach { add(Target(classDef.type, it.name, it.params)) }
            }

            // Strategy C (v456+): string anchors moved to shared string tables,
            // so string-reference scans return nothing. Fall back to scanning every
            // com.instagram.* class for methods that hold the 30 000 ms cap literal
            // in a moderate-sized method (not a tiny util, not a huge render loop).
            if (isEmpty()) {
                classDefForEach { cls ->
                    // Restrict to Instagram's own code; skip third-party and extension classes.
                    val type = cls.type
                    if (!type.startsWith("Lcom/instagram/") &&
                        !type.startsWith("Lcom/instagram_camera/")) return@classDefForEach

                    cls.methods.forEach methods@{ method ->
                        val insns = method.implementation?.instructions?.toList()
                            ?: return@methods
                        // 4..100 instructions: excludes trivial stubs and large unrelated methods.
                        if (insns.size < 4 || insns.size > 100) return@methods

                        // The millisecond cap (30 000) is the most distinctive literal.
                        val hasMillisCap = insns.any { insn ->
                            (insn as? NarrowLiteralInstruction)?.narrowLiteral == 30_000
                        }
                        if (!hasMillisCap) return@methods

                        add(Target(type, method.name, method.params))
                    }
                }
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
            throw PatchException(
                "No 30-second cap literal found — targets found: ${targets.size}, " +
                "types: ${targets.map { it.classType }.distinct().take(5)}"
            )
    }
}
