package com.feurstagram.patches.creation

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.AccessFlags
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.shared.Constants.EXTENSION
import com.feurstagram.patches.shared.Constants.EXTENSION_PACKAGE

// Both bubble views have a public setBubbleBackgroundColor(int) with that exact, unobfuscated
// name (457.0.0.55.73): the tray bubble and the creation screen's preview bubble. The app calls
// it with the parsed bubble color. The hook watches the color: the moving swatch starts a loop
// that hands the same method a new color every few frames, any other color stops the loop.
private val BUBBLE_VIEWS = listOf(
    "Lcom/instagram/direct/inbox/notes/ui/NoteBubbleView;",
    "Linstagram/features/direct/inbox/notes/creation/presentation/view/NotesCreationBubbleView;",
)
private const val SETTER = "setBubbleBackgroundColor"

// A posted note comes back with a color list and the tray bubble draws it with this method of
// NoteBubbleView (public, unobfuscated, 457.0.0.55.73). setColorCustomTheme calls it and never
// calls setBubbleBackgroundColor on that path, so the moving color needs a hook here too.
private const val GRADIENT_SETTER = "setGradientBackground"
private const val LIST = "Ljava/util/List;"
private const val HOOK = "$EXTENSION_PACKAGE/NoteBubbleColorHook;"


@Suppress("unused")
val noteMovingColorPatch = bytecodePatch(
    name = "Note moving color",
    description = "Bubble Editor page 8: one color that moves through cyan, blue, violet and pink. " +
        "Also paints the page 7 combined colors on the editor preview, and keeps the " +
        "moving color moving on the tray bubble after the note is posted. Drawn by this " +
        "app only: the post carries the first color, so people without this patch see a solid color " +
        "unless the server keeps the color list.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    extendWith(EXTENSION)

    execute {
        for (type in BUBBLE_VIEWS) {
            val setters = mutableClassDefBy(type).methods.filter {
                it.name == SETTER && it.parameterTypes.map { p -> p.toString() } == listOf("I") &&
                    it.returnType == "V" && !AccessFlags.STATIC.isSet(it.accessFlags)
            }
            if (setters.size != 1) {
                throw PatchException("Moving color: expected 1 $SETTER(I)V on $type, found ${setters.size}")
            }
            // p0 is the bubble view, p1 the color. The call never throws. It starts the moving
            // color or paints a combined color, and stops them again for any other color.
            setters.single().addInstructions(
                0,
                "invoke-static { p0, p1 }, $HOOK->onBubbleColor(Landroid/view/View;I)V",
            )
        }

        // The tray bubble's gradient setter: p0 is the bubble view, p1 the list of ARGB ints. The
        // hook starts the moving color when the list is the loop's stops, and stops it otherwise.
        val trayType = BUBBLE_VIEWS.first()
        val gradientSetters = mutableClassDefBy(trayType).methods.filter {
            it.name == GRADIENT_SETTER && it.parameterTypes.map { p -> p.toString() } == listOf(LIST) &&
                it.returnType == "V" && !AccessFlags.STATIC.isSet(it.accessFlags)
        }
        if (gradientSetters.size != 1) {
            throw PatchException("Moving color: expected 1 $GRADIENT_SETTER(List)V on $trayType, found ${gradientSetters.size}")
        }
        gradientSetters.single().addInstructions(
            0,
            "invoke-static { p0, p1 }, $HOOK->onBubbleGradient(Landroid/view/View;Ljava/util/List;)V",
        )
    }
}
