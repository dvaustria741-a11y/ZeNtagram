package com.feurstagram.patches.creation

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
import com.feurstagram.patches.shared.Constants.EXTENSION
import com.feurstagram.patches.shared.Constants.EXTENSION_PACKAGE

// The Notes Bubble Editor keeps its swatches in one class (457.0.0.55.73). Its static
// initializer builds 5 pages of 6 ARGB Integers, then one list of the 5 pages. The editor
// flattens that list and cuts it into pages of 6 (page count = ceil(size / 6.0), a page is
// size-bounded with min). A 7th swatch inside a page would shift every later swatch, so
// the extra colors go after the last stock swatch and fill a 6th page, nothing else moves.
private const val FIRST_SWATCH = -5404420 // 0xFFAD88FC, first swatch of the first page
private const val PAGE_SIZE = 6
private const val PAGES = 5

private const val INTEGER = "Ljava/lang/Integer;"
private const val INTEGER_ARRAY = "[Ljava/lang/Integer;"
private const val BUBBLE_COLORS = "$EXTENSION_PACKAGE/NoteBubbleColors;"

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

@Suppress("unused")
val noteBubbleColorPatch = bytecodePatch(
    name = "Note bubble extra color",
    description = "Adds a 6th page of 6 cool colors (Cobalt, Deep Sky, Cyan, Ocean Teal, Emerald, " +
        "Midnight) to the Notes Bubble Editor. Cobalt was seen on a second account.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    extendWith(EXTENSION)

    execute {
        // 1. The swatch class: a static initializer with lavender and 5 Integer pages.
        val owners = mutableListOf<String>()
        classDefForEach { cls ->
            val clinit = cls.methods.firstOrNull { it.name == "<clinit>" } ?: return@classDefForEach
            val insns = clinit.implementation?.instructions?.toList() ?: return@classDefForEach
            if (insns.count { it.isIntegerPage() } == PAGES && insns.any { it.literal() == FIRST_SWATCH }) {
                owners += cls.type
            }
        }
        if (owners.size != 1) {
            throw PatchException(
                "Bubble editor swatches: expected 1 class with $PAGES Integer pages and " +
                    "0x${FIRST_SWATCH.toUInt().toString(16)}, found ${owners.size}: ${owners.take(5)}"
            )
        }

        val clinit = mutableClassDefBy(owners.single()).methods.single { it.name == "<clinit>" }
        val insns = clinit.instructions.toList()

        if (insns.firstNotNullOfOrNull { it.literal() } != FIRST_SWATCH) {
            throw PatchException("Bubble editor swatches: first page does not start with lavender")
        }

        // 2. Each page: filled-new-array/range, move-result-object arr, invoke-static
        // factory([Object), move-result-object list. Collect the list register of each page.
        val pageAt = insns.indices.filter { insns[it].isIntegerPage() }
        val listRegisters = pageAt.map { at ->
            val array = insns.getOrNull(at + 1)
            val call = (insns.getOrNull(at + 2) as? ReferenceInstruction)?.reference as? MethodReference
            val list = insns.getOrNull(at + 3)
            if (array?.opcode != Opcode.MOVE_RESULT_OBJECT || call == null ||
                call.parameterTypes.map { it.toString() } != listOf("[Ljava/lang/Object;") ||
                list?.opcode != Opcode.MOVE_RESULT_OBJECT
            ) {
                throw PatchException("Bubble editor swatches: page at $at is not array, factory call, list")
            }
            (list as OneRegisterInstruction).registerA
        }

        // 3. The list of pages is the last 5-register filled-new-array. Its registers must be
        // the page lists in build order, so the last page built is the last page shown.
        val outer = insns.lastOrNull { it.opcode == Opcode.FILLED_NEW_ARRAY && (it as FiveRegisterInstruction).registerCount == PAGES }
            as? FiveRegisterInstruction
            ?: throw PatchException("Bubble editor swatches: list of pages not found")
        val outerRegisters = listOf(outer.registerC, outer.registerD, outer.registerE, outer.registerF, outer.registerG)
        if (outerRegisters != listRegisters) {
            throw PatchException(
                "Bubble editor swatches: page order differs from build order: $outerRegisters vs $listRegisters"
            )
        }

        // 4. Build the last page through the extension, which adds Cobalt. The call takes the
        // same 6 registers and returns the same Integer array, so the move-result-object that
        // follows stays as it is and no register is added.
        val last = pageAt.last()
        val range = insns[last] as RegisterRangeInstruction
        val end = range.startRegister + PAGE_SIZE - 1
        val params = INTEGER.repeat(PAGE_SIZE)
        clinit.replaceInstruction(
            last,
            "invoke-static/range { v${range.startRegister} .. v$end }, $BUBBLE_COLORS->withExtraColors($params)$INTEGER_ARRAY",
        )
    }
}
