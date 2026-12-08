package com.feurstagram.patches.creation

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.shared.Constants.EXTENSION
import com.feurstagram.patches.shared.Constants.EXTENSION_PACKAGE

// The note post request writes note_customization with a request builder. Besides plain values
// the same builder opens a list under a key and adds strings to it (the app does this for other
// string lists). A combined color is sent as its first color in background_color_hex, as the app
// would, plus the whole list under GRADIENT_KEY.
//
// GRADIENT_KEY is the field name the response parsers (LX/08fP, LX/04TJ unsafeParseFromJson)
// read from the server. The request builder (LX/01dp) can write any key, but the server's
// GraphQL mutation schema does not list background_color_gradient_hexes as an accepted input,
// so the gradient hexes are silently dropped server-side. Recipients only ever see the solid
// first color on stock Instagram.
//
// The real non-local path is customization_id: Instagram's preset gradient themes each carry a
// stable server-side id. When a note is posted with a known id, the server resolves the full
// theme — including gradient hexes — for every client, including stock Instagram. NoteThemeProbe
// collects these ids automatically when the user browses any note whose background hex matches
// one of the COMBOS. The first time such a note is seen, injectCustomizationId becomes live on
// the next post with that combo color.
private const val REQUEST = "CreateInboxTrayItemRequest"
private const val CUSTOMIZATION = "note_customization"
private const val FONT_KEY = "font_style"
private const val GRADIENT_KEY = "background_color_gradient_hexes"

private const val NOTE_CUSTOM_THEME =
    "Lcom/instagram/direct/inbox/notes/models/domain/notecustomtheme/NoteCustomTheme;"
private const val STRING = "Ljava/lang/String;"
private const val OBJECT = "Ljava/lang/Object;"
private const val LIST = "Ljava/util/List;"
private const val COLORS = "$EXTENSION_PACKAGE/NoteBubbleColors;"
private const val PROBE = "$EXTENSION_PACKAGE/NoteThemeProbe;"

// First of the 5 NoteCustomTheme string reads in the request is background_color_hex.
private const val THEME_STRINGS = 5
private const val BACKGROUND_AT = 0

// The NoteCustomTheme constructor has 12 reference parameters. Its background hex is the 6th and
// its list of gradient hexes the 12th (p6 and p12, no locals). The tray bubble and the Compose
// viewer sheet both draw a gradient when that list has two or more colors, so a combined color
// is shown everywhere by filling the list in when the theme is built.
private const val THEME_CTOR_PARAMS = 12
private const val BACKGROUND_PARAM = 5 // zero based
private const val GRADIENT_PARAM = 11

private fun Instruction.string(): String? =
    ((this as? ReferenceInstruction)?.reference as? StringReference)?.string

private fun Instruction.isPut(): Boolean =
    opcode == Opcode.INVOKE_STATIC && (this as FiveRegisterInstruction).registerCount == 3

@Suppress("unused")
val noteComboColorPatch = bytecodePatch(
    name = "Note combined colors",
    description = "Bubble Editor page 7: six combined colors (Sunset, Aurora, Rainbow, Berry, " +
        "Ocean, Candy), drawn as a gradient in the tray and the viewer sheet. Sends the color " +
        "list under background_color_gradient_hexes (server ignores it as input) AND injects " +
        "customization_id when NoteThemeProbe has auto-mapped this combo to a server preset — " +
        "the id path makes the gradient visible on stock Instagram.",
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
            throw PatchException("Note colors: expected 1 request method, found ${owners.size}: ${owners.take(5)}")
        }
        val (ownerType, methodName) = owners.single()
        val method = mutableClassDefBy(ownerType).methods.single {
            it.name == methodName &&
                it.implementation?.instructions?.mapNotNull { insn -> insn.string() }?.contains(REQUEST) == true
        }
        val insns = method.instructions.toList()

        // 2. The background_color_hex put: the first NoteCustomTheme string read, then its put.
        val themeStrings = insns.indices.filter { i ->
            val field = ((insns[i] as? ReferenceInstruction)?.reference as? FieldReference)
            insns[i].opcode == Opcode.IGET_OBJECT && field != null &&
                field.definingClass == NOTE_CUSTOM_THEME && field.type == STRING
        }
        if (themeStrings.size != THEME_STRINGS) {
            throw PatchException("Note colors: expected $THEME_STRINGS NoteCustomTheme string reads, found ${themeStrings.size}")
        }
        val readAt = themeStrings[BACKGROUND_AT]
        val value = (insns[readAt] as OneRegisterInstruction).registerA
        val putAt = (readAt + 1..minOf(readAt + 10, insns.size - 1)).firstOrNull { i ->
            insns[i].isPut() && (insns[i] as FiveRegisterInstruction).registerD == value
        } ?: throw PatchException("Note colors: no put after the background color read")
        val put = insns[putAt] as FiveRegisterInstruction
        val putRef = (insns[putAt] as ReferenceInstruction).reference as MethodReference
        val builderType = putRef.definingClass
        val putParams = putRef.parameterTypes.map { it.toString() }
        if (putParams != listOf(builderType, OBJECT, STRING)) {
            throw PatchException("Note colors: the put is not (builder, Object, String): $putParams")
        }
        val builder = put.registerC
        val key = put.registerE
        if (builder > 15 || value > 15 || key > 15) {
            throw PatchException("Note colors: registers v$builder, v$value, v$key are out of reach")
        }

        // The key register must be dead after the put: the next touch of it is a write.
        val next = insns.drop(putAt + 1).firstOrNull { (it as? OneRegisterInstruction)?.registerA == key }
        val keyFree = next != null && (
            next.opcode in listOf(Opcode.CONST, Opcode.CONST_16, Opcode.CONST_4, Opcode.CONST_STRING,
                Opcode.CONST_STRING_JUMBO, Opcode.MOVE_RESULT_OBJECT, Opcode.MOVE_RESULT)
            )
        if (!keyFree) throw PatchException("Note colors: key register v$key is not free after the put")

        // 3. The builder's list method and the list's add method, by shape: the only method of the
        // builder that takes a String and returns another class, and the only method of that class
        // that takes a String and returns void.
        val builderClass = classDefBy(builderType)
        val openers = builderClass.methods.filter {
            !AccessFlags.STATIC.isSet(it.accessFlags) &&
                it.parameterTypes.map { p -> p.toString() } == listOf(STRING) &&
                it.returnType != "V" && it.returnType != builderType && !it.returnType.startsWith("Ljava/")
        }
        if (openers.size != 1) {
            throw PatchException("Note colors: expected 1 list-opening method on $builderType, found ${openers.size}")
        }
        val listType = openers.single().returnType
        val adders = classDefBy(listType).methods.filter {
            !AccessFlags.STATIC.isSet(it.accessFlags) &&
                it.parameterTypes.map { p -> p.toString() } == listOf(STRING) && it.returnType == "V"
        }
        if (adders.size != 1) {
            throw PatchException("Note colors: expected 1 string add method on $listType, found ${adders.size}")
        }
        val spec = "${openers.single().name}|${adders.single().name}|$GRADIENT_KEY"

        // 4a. Right after the put: inject the gradient hex list.
        //     spec goes into the dead key register; gradient() opens the list and fills it.
        //     The server ignores background_color_gradient_hexes as a mutation input field,
        //     but the injection is kept as a fallback in case server behavior changes.
        method.addInstructions(
            putAt + 1,
            """
                const-string v$key, "$spec"
                invoke-static { v$builder, v$value, v$key }, $COLORS->gradient($OBJECT$STRING$STRING)V
            """,
        )

        // 4b. Right after 4a: inject customization_id using the probe-collected mapping.
        //     putRef.name is the obfuscated static put method on the builder (e.g. "A00").
        //     injectCustomizationId() looks up the stored id for this combo color and writes
        //     it into the builder via reflection. The server uses the id to resolve and return
        //     the full gradient theme — including background_color_gradient_hexes — to every
        //     client, making the gradient visible on stock Instagram.
        //     Does nothing when no mapping has been collected yet for this combo color.
        method.addInstructions(
            putAt + 3,
            """
                const-string v$key, "${putRef.name}"
                invoke-static { v$builder, v$value, v$key }, $COLORS->injectCustomizationId($OBJECT$STRING$STRING)V
            """,
        )

        // 5. The theme constructor: fill the gradient list for a combined color so this phone's
        //    own bubble also shows the gradient immediately after posting (before the server's
        //    response arrives with the resolved theme).
        val constructors = mutableClassDefBy(NOTE_CUSTOM_THEME).methods.filter {
            it.name == "<init>" && it.parameterTypes.size == THEME_CTOR_PARAMS &&
                it.parameterTypes.all { type -> type.toString().startsWith("L") }
        }
        if (constructors.size != 1) {
            throw PatchException("Note colors: expected 1 NoteCustomTheme constructor with $THEME_CTOR_PARAMS reference parameters, found ${constructors.size}")
        }
        val constructor = constructors.single()
        val types = constructor.parameterTypes.map { it.toString() }
        if (types[BACKGROUND_PARAM] != STRING || types[GRADIENT_PARAM] != LIST) {
            throw PatchException("Note colors: constructor parameters are not (… String at ${BACKGROUND_PARAM + 1} … List at ${GRADIENT_PARAM + 1}): $types")
        }
        if (constructor.implementation?.registerCount != THEME_CTOR_PARAMS + 1) {
            throw PatchException("Note colors: the constructor has locals, p6 and p12 are not v6 and v12")
        }

        // p6 is the background hex and p12 the list; the call returns the list to store.
        constructor.addInstructions(
            0,
            """
                invoke-static { p6, p12 }, $COLORS->themeGradient($STRING$LIST)$LIST
                move-result-object p12
            """,
        )

        // The probe sees every parameter as the app passed it, before the line above can change
        // the list. Order: activation type, effect type, font, attribution, number of uses,
        // background hex, custom emoji, customization id, secondary text hex, stroke hex,
        // text hex, gradient hexes.
        if ((5..10).any { types[it] != STRING }) {
            throw PatchException("Note colors: constructor parameters 6 to 11 are not all String: $types")
        }
        val probeParams = OBJECT.repeat(5) + STRING.repeat(6) + LIST
        constructor.addInstructions(
            0,
            "invoke-static/range { p1 .. p12 }, $PROBE->record($probeParams)V",
        )
    }
}
