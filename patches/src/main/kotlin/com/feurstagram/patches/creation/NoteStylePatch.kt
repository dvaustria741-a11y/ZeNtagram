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

// Right after the theme null check the request reads the theme's activation type and jumps over
// the whole block when it is null, so a theme with every field null still sends nothing. The
// extension's theme therefore carries the activation type "user_led_customization".
//
// Inside note_customization the NoteCustomTheme string fields are written in this order, each
// as: iget-object value, key lookup, invoke-static put(builder, value, key). Decoded from the
// key tables of this build and checked on the dex:
//   1 background_color_hex, 2 custom_emoji, 3 customization_id,
//   4 text_color_hex, 5 secondary_text_color_hex
// The font is written after them: const-string "font_style", then the put.
private const val THEME_STRINGS = 5

// The whole note_customization block is skipped when the note has no NoteCustomTheme, which is
// every note posted with the default bubble. The method loads that theme once from its own
// field (GraphqlOptimisticPostOperation.A0E on this build) into a register, null-checks it, then
// reads its fields. When a style is chosen and the theme is null, the extension hands back a
// NoteCustomTheme built from its only 12-reference-parameter constructor (verified on the dex)
// with just the activation type set, so the block runs and the style puts have somewhere to go.
private const val THEME_CTOR_PARAMS = 12
private const val EMOJI_AT = 1 // zero based
private const val TEXT_AT = 3
private const val SECONDARY_AT = 4

private fun Instruction.string(): String? =
    ((this as? ReferenceInstruction)?.reference as? StringReference)?.string

private fun Instruction.isPut(): Boolean =
    opcode == Opcode.INVOKE_STATIC && (this as FiveRegisterInstruction).registerCount == 3

@Suppress("unused")
val noteStylePatch = bytecodePatch(
    name = "Note font, text color and emoji",
    description = "Settings > More tweaks: pick the font, the text color and the emoji of new Notes. " +
        "Applies to every note type, songs included, with or without a custom bubble color. " +
        "The choice is sent in the post request, so it shows once the note is posted, and only " +
        "if Instagram accepts it.",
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

        val (emojiPut, emojiValue) = putFor(themeStrings[EMOJI_AT])
        val (textPut, textValue) = putFor(themeStrings[TEXT_AT])
        val (secondaryPut, secondaryValue) = putFor(themeStrings[SECONDARY_AT])
        if (!(emojiPut < textPut && textPut < secondaryPut && secondaryPut < fontPut)) {
            throw PatchException("Note style: puts are not in emoji, text, secondary, font order")
        }
        for (register in listOf(fontValue, textValue, secondaryValue, emojiValue)) {
            if (register > 15) throw PatchException("Note style: value register v$register is out of reach")
        }

        // 3b. The theme load that the null check reads, and the constructor the extension calls.
        val themeLoads = insns.indices.filter { i ->
            val field = ((insns[i] as? ReferenceInstruction)?.reference as? FieldReference)
            insns[i].opcode == Opcode.IGET_OBJECT && field != null &&
                field.definingClass == ownerType && field.type == NOTE_CUSTOM_THEME
        }
        if (themeLoads.size != 1 || themeLoads.single() >= themeStrings.first()) {
            throw PatchException(
                "Note style: expected 1 NoteCustomTheme load from $ownerType before the theme reads, " +
                    "found ${themeLoads.size}"
            )
        }
        val themeLoadAt = themeLoads.single()
        val themeRegister = (insns[themeLoadAt] as OneRegisterInstruction).registerA
        if (themeRegister > 15) throw PatchException("Note style: theme register v$themeRegister is out of reach")
        val nullChecked = insns.subList(themeLoadAt + 1, themeStrings.first()).any {
            it.opcode == Opcode.IF_EQZ && (it as OneRegisterInstruction).registerA == themeRegister
        }
        if (!nullChecked) throw PatchException("Note style: no null check of the theme before its fields are read")

        val constructors = mutableClassDefBy(NOTE_CUSTOM_THEME).methods.filter {
            it.name == "<init>" && it.parameterTypes.size == THEME_CTOR_PARAMS &&
                it.parameterTypes.all { type -> type.toString().startsWith("L") }
        }
        if (constructors.size != 1) {
            throw PatchException(
                "Note style: expected 1 NoteCustomTheme constructor with $THEME_CTOR_PARAMS reference " +
                    "parameters, found ${constructors.size}"
            )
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
        hook(emojiPut, emojiValue, "emoji")

        // The theme hook sits before every put, so it goes in last and moves nothing already done.
        method.addInstructions(
            themeLoadAt + 1,
            """
                invoke-static { v$themeRegister }, $OVERRIDE->theme(Ljava/lang/Object;)Ljava/lang/Object;
                move-result-object v$themeRegister
                check-cast v$themeRegister, $NOTE_CUSTOM_THEME
            """,
        )
    }
}
