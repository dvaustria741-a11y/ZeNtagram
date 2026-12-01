package com.feurstagram.patches.instants

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.resourcePatch
import app.morphe.util.asSequence
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.shared.Constants.EXTENSION
import org.w3c.dom.Element

private const val GALLERY = "Lcom/feurstagram/extension/InstantsGallery;"
private const val PICKER = "com.feurstagram.extension.InstantsPickerActivity"

// Kotlin keeps coroutine class names, so these two are stable anchors. Both were
// read from Instagram 457.0.0.55.73; the member names inside them are obfuscated
// and are never used here.
private const val CAMERA_VIEW_MODEL = "Lcom/instagram/quicksnap/camera/domain/QuickSnapCameraViewModel;"
private const val CAPTURE_COROUTINE = "Lcom/instagram/quicksnap/camera/domain/QuickSnapCameraViewModel\$onCaptured\$3;"
private const val BITMAP = "Landroid/graphics/Bitmap;"

/** Declares the picker relay activity that InstantsGallery starts. */
@Suppress("unused")
val instantsPickerPatch = resourcePatch(
    name = "Instants picker",
    description = "Declares the photo picker activity used by Instants gallery upload.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    execute {
        document("AndroidManifest.xml").use { document ->
            val application = document.documentElement
                .getElementsByTagName("application")
                .item(0) as? Element ?: return@use

            val alreadyDeclared = application.getElementsByTagName("activity")
                .asSequence()
                .map { it as Element }
                .any { it.getAttribute("android:name") == PICKER }
            if (alreadyDeclared) return@use

            val activity = document.createElement("activity")
            activity.setAttribute("android:name", PICKER)
            activity.setAttribute("android:exported", "false")
            activity.setAttribute("android:excludeFromRecents", "true")
            activity.setAttribute("android:theme", "@android:style/Theme.Translucent.NoTitleBar")
            application.appendChild(activity)
        }
    }
}

/**
 * Adds a gallery button to the Instants camera. The picked photo replaces the frame
 * of the next shutter press, inside Instagram's own capture coroutine, so preview,
 * send and undo behave exactly as for a live shot.
 */
@Suppress("unused")
val instantsGalleryPatch = bytecodePatch(
    name = "Instants gallery upload",
    description = "Adds a gallery button to the Instants camera. Pick a photo, then press the shutter to send it.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    dependsOn(instantsPickerPatch)
    extendWith(EXTENSION)

    execute {
        // Frame swap: the capture coroutine's constructor receives the captured Bitmap.
        val capture = mutableClassDefBy(CAPTURE_COROUTINE)
        val constructor = capture.methods.filter { method ->
            method.name == "<init>" && method.parameterTypes.getOrNull(1)?.toString() == BITMAP
        }.singleOrNull() ?: throw PatchException("Capture coroutine has no unique constructor taking a Bitmap")
        // Register p2 is the Bitmap (p0 this, p1 Context); range form reaches any register.
        constructor.addInstructions(
            0,
            """
                invoke-static/range { p2 .. p2 }, $GALLERY->takePending($BITMAP)$BITMAP
                move-result-object p2
            """,
        )

        // Button lifetime: shown while the camera view model lives.
        val viewModel = mutableClassDefBy(CAMERA_VIEW_MODEL)
        val constructors = viewModel.methods.filter { it.name == "<init>" }
        if (constructors.isEmpty()) throw PatchException("Instants camera view model has no constructor")
        constructors.forEach { method ->
            val returns = method.instructions.withIndex()
                .filter { it.value.opcode == Opcode.RETURN_VOID }
                .map { it.index }
                .reversed()
            if (returns.isEmpty()) throw PatchException("Instants camera view model constructor never returns")
            returns.forEach { index ->
                method.addInstructions(
                    index,
                    "invoke-static/range { p0 .. p0 }, $GALLERY->onCameraOpened(Ljava/lang/Object;)V",
                )
            }
        }

        // ViewModel.onCleared is the no-argument override that calls the same method on
        // its superclass. If it is not found uniquely the button is simply left to the
        // activity lifecycle in the extension.
        val superType = viewModel.superclass
        val cleared = viewModel.methods.filter { method ->
            method.name != "<init>" && method.returnType == "V" && method.parameterTypes.isEmpty() &&
                method.implementation?.instructions?.any { instruction ->
                    if (instruction.opcode != Opcode.INVOKE_SUPER) return@any false
                    val ref = (instruction as ReferenceInstruction).reference as? MethodReference
                    ref != null && ref.definingClass == superType && ref.name == method.name &&
                        ref.parameterTypes.isEmpty()
                } == true
        }
        cleared.singleOrNull()?.addInstructions(0, "invoke-static { }, $GALLERY->onCameraClosed()V")
    }
}
