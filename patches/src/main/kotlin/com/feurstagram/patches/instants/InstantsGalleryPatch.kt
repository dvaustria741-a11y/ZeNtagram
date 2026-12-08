package com.feurstagram.patches.instants

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.resourcePatch
import app.morphe.util.asSequence
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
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
// Same kind of anchor for the hold-shutter video job. Its constructor takes the recorded java.io.File
// as the 7th declared parameter (p7, after this and six references), read from 457.0.0.55.73.
private const val VIDEO_COROUTINE = "Lcom/instagram/quicksnap/camera/domain/QuickSnapCameraViewModel\$onVideoRecorded\$2;"
private const val FILE = "Ljava/io/File;"

// The coroutine that builds the video composition. It adds the file's audio track only when the file has
// audio and MobileConfig 36323715247064465 (X.03dB.A0R) is true; on an account where it is false the
// video is composed without sound, recorded or picked. Read from 457.0.0.55.73.
private const val COMPOSE_COROUTINE = "LX/0hLz;"
private const val AUDIO_GATE_OWNER = "LX/03dB;"
private const val AUDIO_GATE_NAME = "A0R"
private const val USER_SESSION = "Lcom/instagram/common/session/UserSession;"

// The factory of the Instants video player state creates it with muted = X.000H.A1G(context, session),
// a helper that always returns true. Read from 457.0.0.55.73.
private const val PLAYER_STATE_FACTORY = "LX/0nxY;"
private const val MUTED_DEFAULT_OWNER = "LX/000H;"
private const val MUTED_DEFAULT_NAME = "A1G"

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

        // Video swap: the recorded-video job's constructor receives the recorded File. An armed gallery
        // video replaces it, so Instagram composes and uploads it like a recording.
        val video = mutableClassDefBy(VIDEO_COROUTINE)
        val videoConstructor = video.methods.filter { method ->
            method.name == "<init>" && method.parameterTypes.getOrNull(6)?.toString() == FILE &&
                method.parameterTypes.count { it.toString() == FILE } == 1
        }.singleOrNull() ?: throw PatchException("Video coroutine has no unique constructor taking a File as 7th parameter")
        if (videoConstructor.parameterTypes.getOrNull(7)?.toString() != "Ljava/lang/Float;") {
            throw PatchException("The parameter after the File is not a Float")
        }
        // p0 this, p1..p6 the six references before the File, so the File is p7.
        videoConstructor.addInstructions(
            0,
            """
                invoke-static/range { p7 .. p7 }, $GALLERY->takePendingVideo($FILE)$FILE
                move-result-object p7
                invoke-static/range { p8 .. p8 }, $GALLERY->videoCropOffset(Ljava/lang/Float;)Ljava/lang/Float;
                move-result-object p8
            """,
        )

        // Audio: force the config gate true so the composition keeps the file's audio track.
        val compose = mutableClassDefBy(COMPOSE_COROUTINE)
        var gates = 0
        compose.methods.forEach { method ->
            val body = method.implementation?.instructions?.toList() ?: return@forEach
            body.forEachIndexed { index, instruction ->
                if (instruction.opcode != Opcode.INVOKE_STATIC && instruction.opcode != Opcode.INVOKE_STATIC_RANGE) return@forEachIndexed
                val ref = (instruction as ReferenceInstruction).reference as? MethodReference ?: return@forEachIndexed
                if (ref.definingClass != AUDIO_GATE_OWNER || ref.name != AUDIO_GATE_NAME) return@forEachIndexed
                if (ref.parameterTypes.map { it.toString() } != listOf(USER_SESSION) || ref.returnType != "Z") return@forEachIndexed
                val result = body.getOrNull(index + 1)
                if (result == null || result.opcode != Opcode.MOVE_RESULT) {
                    throw PatchException("The audio gate call is not followed by move-result")
                }
                val register = (result as OneRegisterInstruction).registerA
                method.addInstructions(index + 2, "const/16 v$register, 0x1")
                gates++
            }
        }
        if (gates != 1) throw PatchException("Expected one audio gate call in $COMPOSE_COROUTINE, found $gates")

        // Viewer sound: the player starts muted; let the extension decide on this phone.
        val factoryClass = mutableClassDefBy(PLAYER_STATE_FACTORY)
        var mutedSites = 0
        factoryClass.methods.forEach { method ->
            val body = method.implementation?.instructions?.toList() ?: return@forEach
            body.forEachIndexed { index, instruction ->
                if (instruction.opcode != Opcode.INVOKE_STATIC && instruction.opcode != Opcode.INVOKE_STATIC_RANGE) return@forEachIndexed
                val ref = (instruction as ReferenceInstruction).reference as? MethodReference ?: return@forEachIndexed
                if (ref.definingClass != MUTED_DEFAULT_OWNER || ref.name != MUTED_DEFAULT_NAME) return@forEachIndexed
                if (ref.parameterTypes.map { it.toString() } != listOf("Ljava/lang/Object;", "Ljava/lang/Object;") || ref.returnType != "Z") return@forEachIndexed
                val result = body.getOrNull(index + 1)
                if (result == null || result.opcode != Opcode.MOVE_RESULT) throw PatchException("The muted default call is not followed by move-result")
                val register = (result as OneRegisterInstruction).registerA
                method.addInstructions(
                    index + 2,
                    """
                        invoke-static/range { v$register .. v$register }, $GALLERY->viewerStartsMuted(Z)Z
                        move-result v$register
                    """,
                )
                mutedSites++
            }
        }
        if (mutedSites != 1) throw PatchException("Expected one muted default call in $PLAYER_STATE_FACTORY, found $mutedSites")

        // Button lifetime: shown while the camera view model lives. R8 inlined the view
        // model's constructor into the one factory that creates it, so there is no <init>
        // to hook: the hook goes right after the factory runs the superclass constructor
        // on the new instance.
        val viewModel = mutableClassDefBy(CAMERA_VIEW_MODEL)
        val allowedInit = setOf(CAMERA_VIEW_MODEL, viewModel.superclass)
        var opened = 0
        classDefForEach classes@{ cls ->
            if (cls.methods.none { method ->
                    method.implementation?.instructions?.any {
                        it.opcode == Opcode.NEW_INSTANCE &&
                            (it as ReferenceInstruction).reference.toString() == CAMERA_VIEW_MODEL
                    } == true
                }
            ) return@classes
            mutableClassDefBy(cls.type).methods.forEach methods@{ method ->
                val body = method.implementation?.instructions?.toList() ?: return@methods
                val create = body.indexOfFirst {
                    it.opcode == Opcode.NEW_INSTANCE &&
                        (it as ReferenceInstruction).reference.toString() == CAMERA_VIEW_MODEL
                }
                if (create < 0) return@methods
                val register = (body[create] as OneRegisterInstruction).registerA
                val init = (create + 1 until body.size).firstOrNull { index ->
                    val call = body[index]
                    if (call.opcode != Opcode.INVOKE_DIRECT) return@firstOrNull false
                    val ref = (call as ReferenceInstruction).reference as? MethodReference
                    ref != null && ref.name == "<init>" && ref.definingClass in allowedInit &&
                        (call as FiveRegisterInstruction).registerC == register
                } ?: throw PatchException("Instants camera view model is created but never initialised")
                method.addInstructions(
                    init + 1,
                    "invoke-static/range { v$register .. v$register }, $GALLERY->onCameraOpened(Ljava/lang/Object;)V",
                )
                opened++
            }
        }
        if (opened != 1) throw PatchException("Expected one Instants camera view model creation site, found $opened")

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
