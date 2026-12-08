package com.feurstagram.patches

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.shared.Constants.EXTENSION
import com.feurstagram.patches.shared.Constants.EXTENSION_PACKAGE

// Instagram 457.0.0.55.73. The note post method writes "text" into its request builder with a
// static put(builder, Object, String). The expiry goes into the same builder right after it.
// EXPERIMENT: the stock request sends no expiry. "expires_at" is the name note responses use;
// that the server accepts it as input, and its unit (seconds assumed), are NOT verified.
private const val KEY = "expires_at"
private val ANCHORS = setOf("CreateInboxTrayItemRequest", "note_customization", "font_style")
private const val EXPIRY = "$EXTENSION_PACKAGE/NoteExpiryOverride;"
private const val VIEWS = "Linstagram/features/direct/inbox/notes/creation/presentation/view/NotesCreation"

private fun Instruction.string(): String? =
    ((this as? ReferenceInstruction)?.reference as? StringReference)?.string

@Suppress("unused")
val noteExpiryPatch = bytecodePatch(
    name = "Note Expiry",
    description = "Pick 24h, 42h, 72h or no expiry for new Notes. EXPERIMENT: the server may ignore " +
        "or reject the field. If posting fails, pick 24h, which sends nothing.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    extendWith(EXTENSION)

    execute {
        val owners = mutableListOf<Pair<String, String>>()
        val fragments = mutableListOf<String>()
        classDefForEach { cls ->
            for (method in cls.methods) {
                val strings = method.implementation?.instructions?.mapNotNull { it.string() }?.toSet() ?: continue
                if (strings.containsAll(ANCHORS)) owners += cls.type to method.name
            }
            val fields = cls.fields.filter { !AccessFlags.STATIC.isSet(it.accessFlags) }.map { it.type }
            if ("${VIEWS}PogView;" in fields && "${VIEWS}BubbleView;" in fields) fragments += cls.type
        }
        if (owners.size != 1) throw PatchException("Note expiry: expected 1 request method, found ${owners.size}")
        if (fragments.size != 1) throw PatchException("Note expiry: expected 1 creation fragment, found ${fragments.size}")

        val (ownerType, methodName) = owners.single()
        val method = mutableClassDefBy(ownerType).methods.single {
            it.name == methodName &&
                it.implementation?.instructions?.mapNotNull { i -> i.string() }?.toSet()?.containsAll(ANCHORS) == true
        }
        val insns = method.instructions.toList()
        val texts = insns.indices.filter { insns[it].string() == "text" }
        if (texts.size != 1) throw PatchException("Note expiry: expected 1 \"text\" key, found ${texts.size}")
        val textAt = texts.single()
        val keyRegister = (insns[textAt] as OneRegisterInstruction).registerA
        val putAt = (textAt + 1..minOf(textAt + 5, insns.size - 3)).firstOrNull {
            val i = insns[it]
            i.opcode == Opcode.INVOKE_STATIC && (i as FiveRegisterInstruction).registerCount == 3 &&
                i.registerE == keyRegister
        } ?: throw PatchException("Note expiry: no put after \"text\"")
        val put = insns[putAt] as FiveRegisterInstruction
        val ref = (insns[putAt] as ReferenceInstruction).reference as MethodReference
        val types = ref.parameterTypes.map { it.toString() }
        if (types != listOf(ref.definingClass, "Ljava/lang/Object;", "Ljava/lang/String;")) {
            throw PatchException("Note expiry: unexpected put signature $types")
        }

        // The two instructions after the put overwrite their registers, so both are free here.
        val first = insns[putAt + 1]
        val second = insns[putAt + 2]
        if (first.opcode != Opcode.CONST_STRING || second.opcode != Opcode.MOVE_OBJECT_FROM16) {
            throw PatchException("Note expiry: unexpected code after the \"text\" put")
        }
        val a = (first as OneRegisterInstruction).registerA
        val b = (second as OneRegisterInstruction).registerA
        val builder = put.registerC
        if (a == b || builder == a || builder == b || maxOf(a, b, builder) > 15) {
            throw PatchException("Note expiry: no two free registers")
        }

        val onViewCreated = mutableClassDefBy(fragments.single()).methods.filter {
            it.name == "onViewCreated" &&
                it.parameterTypes.map { p -> p.toString() } == listOf("Landroid/view/View;", "Landroid/os/Bundle;")
        }
        if (onViewCreated.size != 1) throw PatchException("Note expiry: expected 1 onViewCreated")

        method.addInstructionsWithLabels(
            putAt + 1,
            """
                invoke-static {}, $EXPIRY->expiresAt()Ljava/lang/Long;
                move-result-object v$a
                if-eqz v$a, :skip
                const-string v$b, "$KEY"
                invoke-static { v$builder, v$a, v$b }, ${ref.definingClass}->${ref.name}(${types.joinToString("")})V
                :skip
                nop
            """,
        )
        onViewCreated.single().addInstructions(0, "invoke-static { p1 }, $EXPIRY->attach(Landroid/view/View;)V")
    }
}
