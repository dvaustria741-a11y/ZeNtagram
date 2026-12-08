package com.feurstagram.patches.instants

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.shared.Constants.EXTENSION

private const val MUSIC = "Lcom/feurstagram/extension/InstantsMusic;"

// All three read from Instagram 457.0.0.55.73 only. X.03hY is the factory that turns a captured
// Instants photo or video into a pending upload (X.05eY); both of its static builders take a
// com.instagram.common.gallery.Medium. The names are obfuscated and change with every build.
private const val PENDING_FACTORY = "LX/03hY;"
private const val PENDING_FACTORY_ENQUEUE = "A04"
private const val MEDIUM = "Lcom/instagram/common/gallery/Medium;"
private const val PENDING_MEDIA = "LX/05eY;"

/**
 * Lets the Instants camera carry one of Instagram's own catalog songs. The extension owns the
 * picker and the chip. This patch only hands the pending upload to the extension, in the one
 * method that creates it, before it is queued, so the song is set on the same object that
 * Instagram then serialises into the configure request.
 */
@Suppress("unused")
val instantsMusicPatch = bytecodePatch(
    name = "Instants music",
    description = "Adds a music button to the Instants camera. Pick a song from Instagram's own catalog and it is sent with the next instant.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    dependsOn(instantsGalleryPatch)
    extendWith(EXTENSION)

    execute {
        val factory = mutableClassDefBy(PENDING_FACTORY)
        val enqueue = factory.methods.filter { method ->
            method.name == PENDING_FACTORY_ENQUEUE && method.parameterTypes.size == 1 && method.returnType == "V"
        }.singleOrNull() ?: throw PatchException("$PENDING_FACTORY has no unique $PENDING_FACTORY_ENQUEUE(one argument)V")

        // The two builders are static, take one Medium and return X.05eY. In the enqueue method each call
        // is followed by move-result-object: the song must be set on that register right after.
        val sites = ArrayList<Int>()
        val registers = ArrayList<Int>()
        val body = enqueue.implementation?.instructions?.toList()
            ?: throw PatchException("$PENDING_FACTORY.$PENDING_FACTORY_ENQUEUE has no body")
        body.forEachIndexed { index, instruction ->
            if (instruction.opcode != Opcode.INVOKE_STATIC && instruction.opcode != Opcode.INVOKE_STATIC_RANGE) return@forEachIndexed
            val ref = (instruction as ReferenceInstruction).reference as? MethodReference ?: return@forEachIndexed
            if (ref.definingClass != PENDING_FACTORY || ref.returnType != PENDING_MEDIA) return@forEachIndexed
            if (ref.parameterTypes.map { it.toString() } != listOf(MEDIUM)) return@forEachIndexed
            val next = body.getOrNull(index + 1)
            if (next == null || next.opcode != Opcode.MOVE_RESULT_OBJECT) {
                throw PatchException("Pending media builder call is not followed by move-result-object")
            }
            sites.add(index + 1)
            registers.add((next as OneRegisterInstruction).registerA)
        }
        // One site for the photo branch and one for the video branch, nothing else.
        if (sites.size != 2) throw PatchException("Expected 2 pending media builder calls, found ${sites.size}")

        // Back to front so the earlier index stays valid while the later one is written.
        for (i in sites.indices.reversed()) {
            enqueue.addInstructions(
                sites[i] + 1,
                "invoke-static/range { v${registers[i]} .. v${registers[i]} }, $MUSIC->attach(Ljava/lang/Object;)V",
            )
        }
    }
}
