package com.feurstagram.patches.creation

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.shared.Constants.EXTENSION
import com.feurstagram.patches.shared.Constants.EXTENSION_PACKAGE

// The request that posts a note (CreateInboxTrayItemRequest) writes note_customization from a
// NoteCustomTheme. The same map is written for every note type, songs included. The method that
// builds it carries these plain strings (457.0.0.55.73).
private const val REQUEST = "CreateInboxTrayItemRequest"
private const val CUSTOMIZATION = "note_customization"
private const val FONT_KEY = "font_style"

private const val NOTE_CUSTOM_THEME =
    "Lcom/instagram/direct/inbox/notes/models/domain/notecustomtheme/NoteCustomTheme;"
private const val STRING = "Ljava/lang/String;"
private const val OVERRIDE = "$EXTENSION_PACKAGE/NoteStyleOverride;"

// Inside note_customization the NoteCustomTheme string fields are written in this order, each
// as: iget-object value, key lookup, invoke-static put(builder, value, key). Decoded from the
// key tables of this build and checked on the dex:
//   1 background_color_hex, 2 custom_emoji, 3 customization_id,
//   4 text_color_hex, 5 secondary_text_color_hex
// The font is written after them: const-string "font_style", then the put.
private const val THEME_STRINGS = 5
private const val TEXT_AT = 3 // zero based
private const val SECONDARY_AT = 4

private fun Instruction.string(): String? =
    ((this as? ReferenceInstruction)?.reference as? StringReference)?.string

private fun Instruction.isPut(): Boolean =
    opcode == Opcode.INVOKE_STATIC && (this as FiveRegisterInstruction).registerCount == 3

@Suppress("unused")
val noteStylePatch = bytecodePatch(
    name = "Note font and text color",
    description = "Settings > More tweaks: pick the font and the text color of new Notes. " +
        "Applies to every note type, songs included. The choice is sent in the post request, " +
        "so it shows once the note is posted, and only if Instagram accepts it.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    extendWith(EXTENSION)

    execute {
        // 1. The one method that builds the request.
        val owners = mutableListOf<Pair<String, String>>()
        classDefForEach { cls ->
            for (method in cls.methods) {
                val strings = method.implementation?.instructions?.mapNotNull { it.string() }?.toSet()
                    ?: continue
                if (REQUEST in strings && CUSTOMIZATION in strings && FONT_KEY in strings) {
                    owners += cls.type to method.name
                }
            }
        }
        if (owners.size != 1) {
            throw PatchException(
                "Note style: expected 1 method with \"$REQUEST\", \"$CUSTOMIZATION\" and \"$FONT_KEY\", " +
                    "found ${owners.size}: ${owners.take(5)}"
            )
        }
        val (ownerType, methodName) = owners.single()
        val method = mutableClassDefBy(ownerType).methods.single {
            it.name == methodName &&
                it.implementation?.instructions?.mapNotNull { insn -> insn.string() }?.contains(REQUEST) == true
        }
        val insns = method.instructions.toList()

        // 2. The font put: const-string "font_style", then put(builder, value, key).
        val fontKeyAt = insns.indices.filter { insns[it].string() == FONT_KEY }
        if (fontKeyAt.size != 1) throw PatchException("Note style: expected 1 \"$FONT_KEY\", found ${fontKeyAt.size}")
        val fontPut = fontKeyAt.single() + 1
        val fontCall = insns.getOrNull(fontPut)
        val keyRegister = (insns[fontKeyAt.single()] as OneRegisterInstruction).registerA
        if (fontCall == null || !fontCall.isPut() ||
            (fontCall as FiveRegisterInstruction).registerE != keyRegister
        ) throw PatchException("Note style: the font put does not follow \"$FONT_KEY\"")
        val fontValue = (fontCall as FiveRegisterInstruction).registerD

        // 3. The text color puts, found from the string fields read off the NoteCustomTheme.
        val themeStrings = insns.indices.filter { i ->
            val field = ((insns[i] as? ReferenceInstruction)?.reference as? FieldReference)
            insns[i].opcode == Opcode.IGET_OBJECT && field != null &&
                field.definingClass == NOTE_CUSTOM_THEME && field.type == STRING
        }
        if (themeStrings.size != THEME_STRINGS) {
            throw PatchException(
                "Note style: expected $THEME_STRINGS NoteCustomTheme string reads, found ${themeStrings.size}"
            )
        }

        fun putFor(readAt: Int): Pair<Int, Int> {
            val value = (insns[readAt] as OneRegisterInstruction).registerA
            val at = (readAt + 1..minOf(readAt + 10, insns.size - 1)).firstOrNull { i ->
                insns[i].isPut() && (insns[i] as FiveRegisterInstruction).registerD == value
            } ?: throw PatchException("Note style: no put after the NoteCustomTheme read at $readAt")
            return at to value
        }

        val (textPut, textValue) = putFor(themeStrings[TEXT_AT])
        val (secondaryPut, secondaryValue) = putFor(themeStrings[SECONDARY_AT])
        if (!(textPut < secondaryPut && secondaryPut < fontPut)) {
            throw PatchException("Note style: puts are not in text, secondary, font order")
        }
        for (register in listOf(fontValue, textValue, secondaryValue)) {
            if (register > 15) throw PatchException("Note style: value register v$register is out of reach")
        }

        // 4. Edit, last put first so the earlier indices stay valid. Each call takes the value
        // the app was about to send and returns the value to send. No register is added.
        fun hook(at: Int, register: Int, call: String) = method.addInstructions(
            at,
            """
                invoke-static { v$register }, $OVERRIDE->$call($STRING)$STRING
                move-result-object v$register
            """,
        )
        hook(fontPut, fontValue, "font")
        hook(secondaryPut, secondaryValue, "secondaryTextColor")
        hook(textPut, textValue, "textColor")
    }
}
