package com.feurstagram.patches.creation

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM

// The Notes Bubble Editor keeps its swatches in one class. Its static initializer builds
// 5 pages of 6 ARGB ints each (457.0.0.55.73). Page 1 is the purple row and starts with
// lavender 0xFFAD88FC. The first page is built by a filled-new-array/range of 6 Integers.
private const val FIRST_SWATCH = -5404420 // 0xFFAD88FC
private const val PAGE_SIZE = 6
private const val PAGES = 5

// New swatch: Cobalt 0xFF3D5AFE.
private const val COBALT = -12756226

private const val INTEGER_ARRAY = "[Ljava/lang/Integer;"
private const val INTEGER = "Ljava/lang/Integer;"

private fun Instruction.literal(): Int? = when (opcode) {
    Opcode.CONST_4, Opcode.CONST_16, Opcode.CONST, Opcode.CONST_HIGH16 ->
        (this as NarrowLiteralInstruction).narrowLiteral
    else -> null
}

private fun Instruction.isIntegerPage(): Boolean {
    if (opcode != Opcode.FILLED_NEW_ARRAY_RANGE) return false
    val type = ((this as ReferenceInstruction).reference as? TypeReference)?.type
    return type == INTEGER_ARRAY && (this as RegisterRangeInstruction).registerCount == PAGE_SIZE
}

/** True if the instruction reads [register] without being a plain write to it. */
private fun Instruction.readsRegister(register: Int): Boolean {
    if (this is RegisterRangeInstruction) {
        return register in startRegister until startRegister + registerCount
    }
    if (this is FiveRegisterInstruction) {
        val used = listOf(registerC, registerD, registerE, registerF, registerG).take(registerCount)
        return register in used
    }
    return false
}

@Suppress("unused")
val noteBubbleColorPatch = bytecodePatch(
    name = "Note bubble extra color",
    description = "Adds Cobalt (#3D5AFE) to the purple row of the Notes Bubble Editor. " +
        "Whether other people see it depends on the server, which this patch cannot check.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    execute {
        // 1. The swatch class: a static initializer that holds lavender and 5 Integer pages.
        val owners = mutableListOf<String>()
        classDefForEach { cls ->
            val clinit = cls.methods.firstOrNull { it.name == "<clinit>" } ?: return@classDefForEach
            val insns = clinit.implementation?.instructions?.toList() ?: return@classDefForEach
            val pages = insns.count { it.isIntegerPage() }
            val hasFirst = insns.any { it.literal() == FIRST_SWATCH }
            if (pages == PAGES && hasFirst) owners += cls.type
        }
        if (owners.size != 1) {
            throw PatchException(
                "Bubble editor swatches: expected 1 class with $PAGES Integer pages and " +
                    "0x${FIRST_SWATCH.toUInt().toString(16)}, found ${owners.size}: ${owners.take(5)}"
            )
        }

        val clinit = mutableClassDefBy(owners.single()).methods.single { it.name == "<clinit>" }
        val insns = clinit.instructions.toList()

        // 2. The first page is the first filled-new-array/range of 6 Integers.
        val at = insns.indexOfFirst { it.isIntegerPage() }
        val range = insns[at] as RegisterRangeInstruction
        val start = range.startRegister
        val extra = start + PAGE_SIZE

        // The first page is the one that opens with lavender: the first const in the
        // initializer is the first swatch.
        if (insns.firstNotNullOfOrNull { it.literal() } != FIRST_SWATCH) {
            throw PatchException("Bubble editor swatches: first page does not start with lavender")
        }

        val impl = clinit.implementation!!
        if (extra >= impl.registerCount) {
            throw PatchException("Bubble editor swatches: no free register v$extra (registers: ${impl.registerCount})")
        }
        if (extra > 255) throw PatchException("Bubble editor swatches: register v$extra out of reach")

        // v(extra) must be dead here: the next thing that touches it is a write.
        val next = insns.drop(at + 1).firstOrNull {
            (it is OneRegisterInstruction && it.registerA == extra) || it.readsRegister(extra)
        }
        val nextIsWrite = next != null && !next.readsRegister(extra) &&
            (next.opcode == Opcode.MOVE_RESULT_OBJECT || next.literal() != null)
        if (!nextIsWrite) {
            throw PatchException("Bubble editor swatches: v$extra is not free after the first page")
        }

        // The page factory call after the array must be a static call that takes the array.
        val factory = ((insns.getOrNull(at + 2) as? ReferenceInstruction)?.reference as? MethodReference)
        if (factory == null || factory.parameterTypes.map { it.toString() } != listOf("[Ljava/lang/Object;")) {
            throw PatchException("Bubble editor swatches: page factory call not found after the first page")
        }

        // 3. Edit. Later edit first so the earlier index stays valid.
        clinit.replaceInstruction(
            at,
            "filled-new-array/range { v$start .. v$extra }, $INTEGER_ARRAY",
        )
        clinit.addInstructions(
            at,
            """
                const v$extra, $COBALT
                invoke-static { v$extra }, $INTEGER->valueOf(I)$INTEGER
                move-result-object v$extra
            """,
        )
    }
}
