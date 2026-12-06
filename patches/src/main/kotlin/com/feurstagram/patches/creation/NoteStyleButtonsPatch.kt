package com.feurstagram.patches.creation

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.shared.Constants.EXTENSION
import com.feurstagram.patches.shared.Constants.EXTENSION_PACKAGE

// The Notes creation fragment is the class that holds both of these views as instance fields
// (457.0.0.55.73). Their names are not obfuscated.
private const val POG_VIEW =
    "Linstagram/features/direct/inbox/notes/creation/presentation/view/NotesCreationPogView;"
private const val BUBBLE_VIEW =
    "Linstagram/features/direct/inbox/notes/creation/presentation/view/NotesCreationBubbleView;"

private val ON_VIEW_CREATED_PARAMS = listOf("Landroid/view/View;", "Landroid/os/Bundle;")
private const val BUTTONS = "$EXTENSION_PACKAGE/NoteStyleButtons;"

@Suppress("unused")
val noteStyleButtonsPatch = bytecodePatch(
    name = "Note font and text color buttons",
    description = "Adds a font button and a text color button next to the palette button on the " +
        "Notes creation screen. They open the same lists as Settings > More tweaks.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    extendWith(EXTENSION)

    execute {
        val fragments = mutableListOf<String>()
        classDefForEach { cls ->
            val types = cls.fields
                .filter { !com.android.tools.smali.dexlib2.AccessFlags.STATIC.isSet(it.accessFlags) }
                .map { it.type }
            if (POG_VIEW in types && BUBBLE_VIEW in types) fragments += cls.type
        }
        if (fragments.size != 1) {
            throw PatchException(
                "Notes creation: expected 1 class with a pog view and a bubble view, " +
                    "found ${fragments.size}: ${fragments.take(5)}"
            )
        }

        val onViewCreated = mutableClassDefBy(fragments.single()).methods.filter {
            it.name == "onViewCreated" && it.parameterTypes.map { p -> p.toString() } == ON_VIEW_CREATED_PARAMS
        }
        if (onViewCreated.size != 1) {
            throw PatchException("Notes creation: expected 1 onViewCreated(View, Bundle), found ${onViewCreated.size}")
        }

        // p1 is the fragment's root view. The call never throws.
        onViewCreated.single().addInstructions(
            0,
            "invoke-static { p1 }, $BUTTONS->attach(Landroid/view/View;)V",
        )
    }
}
