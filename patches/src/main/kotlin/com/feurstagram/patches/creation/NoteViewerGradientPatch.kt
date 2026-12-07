package com.feurstagram.patches.creation

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.shared.Constants.EXTENSION
import com.feurstagram.patches.shared.Constants.EXTENSION_PACKAGE

// The Compose bubble draws a gradient from a list of Compose colors that its caller passes in.
// The new Notes row builds that list from the note theme's gradient hexes. The immersive viewer
// calls a wrapper that passes null, so it always draws one solid color (457.0.0.55.73).
//
//   wrapper(Composer, Modifier, NoteCustomTheme, Function3, int, int, boolean, boolean, boolean)
//     -> bubble(Composer, Modifier, Color, X, NoteCustomTheme, Y, Integer, Function3,
//               LIST, int, int, int, boolean x5)
//
// The patch fills the LIST slot, just before that call, from the theme.
private const val NOTE_CUSTOM_THEME =
    "Lcom/instagram/direct/inbox/notes/models/domain/notecustomtheme/NoteCustomTheme;"
private const val FUNCTION3 = "Lkotlin/jvm/functions/Function3;"
private const val GRADIENT = "$EXTENSION_PACKAGE/NoteComposeGradient;"

private const val BUBBLE_PARAMS = 17
private const val COLOR_PARAM = 2
private const val THEME_PARAM = 4
private const val CONTENT_PARAM = 7
private const val LIST_PARAM = 8

private fun List<String>.isWrapperShape(): Boolean =
    size == 9 && this[2] == NOTE_CUSTOM_THEME && this[3] == FUNCTION3 &&
        this[4] == "I" && this[5] == "I" && this[6] == "Z" && this[7] == "Z" && this[8] == "Z"

private fun List<String>.isBubbleShape(): Boolean =
    size == BUBBLE_PARAMS && this[THEME_PARAM] == NOTE_CUSTOM_THEME && this[CONTENT_PARAM] == FUNCTION3 &&
        this[9] == "I" && this[10] == "I" && this[11] == "I" && subList(12, 17).all { it == "Z" }

@Suppress("unused")
val noteViewerGradientPatch = bytecodePatch(
    name = "Note viewer gradient",
    description = "The immersive Notes viewer draws a note's gradient (combined colors) like the " +
        "Notes row does, instead of one solid color.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    extendWith(EXTENSION)

    execute {
        // 1. The wrapper the viewer calls: one static method of this shape.
        val wrappers = mutableListOf<Pair<String, String>>()
        classDefForEach { cls ->
            for (method in cls.methods) {
                if (!AccessFlags.STATIC.isSet(method.accessFlags) || method.returnType != "V") continue
                if (method.parameterTypes.map { it.toString() }.isWrapperShape()) wrappers += cls.type to method.name
            }
        }
        if (wrappers.size != 1) {
            throw PatchException("Viewer gradient: expected 1 bubble wrapper, found ${wrappers.size}: ${wrappers.take(5)}")
        }
        val (wrapperType, wrapperName) = wrappers.single()
        val wrapper = mutableClassDefBy(wrapperType).methods.single {
            it.name == wrapperName && it.parameterTypes.map { p -> p.toString() }.isWrapperShape()
        }

        // 2. In it, the one range call into the bubble.
        val insns = wrapper.instructions.toList()
        val calls = insns.indices.filter { i ->
            val ref = (insns[i] as? ReferenceInstruction)?.reference as? MethodReference
            insns[i].opcode == Opcode.INVOKE_STATIC_RANGE && ref != null &&
                ref.parameterTypes.map { it.toString() }.isBubbleShape()
        }
        if (calls.size != 1) throw PatchException("Viewer gradient: expected 1 bubble call, found ${calls.size}")
        val call = insns[calls.single()]
        val ref = (call as ReferenceInstruction).reference as MethodReference
        val start = (call as RegisterRangeInstruction).startRegister
        val theme = start + THEME_PARAM
        val slot = start + LIST_PARAM
        if (slot > 255) throw PatchException("Viewer gradient: list register v$slot is out of reach")

        val colorType = ref.parameterTypes[COLOR_PARAM].toString()
        if (!colorType.startsWith("L") || !colorType.endsWith(";")) {
            throw PatchException("Viewer gradient: the color parameter is not a class: $colorType")
        }
        // A descriptor LX/04sU; is the class X.04sU at run time.
        val colorClass = colorType.substring(1, colorType.length - 1).replace('/', '.')

        // 3. Fill the list slot just before the call. Every argument register already holds its
        // final value; the slot's own value (null) is not read again.
        wrapper.addInstructions(
            calls.single(),
            """
                const-string v$slot, "$colorClass"
                invoke-static/range { v$slot .. v$slot }, $GRADIENT->setColorClass(Ljava/lang/String;)V
                invoke-static/range { v$theme .. v$theme }, $GRADIENT->composeGradient(Ljava/lang/Object;)Ljava/util/List;
                move-result-object v$slot
            """,
        )
    }
}
