package com.feurstagram.patches.shared

import app.morphe.patcher.patch.BytecodePatchContext
import app.morphe.patcher.patch.PatchException
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction

/** Instagram's post, reel or story, and the account that made it. Both keep their names. */
const val INSTAGRAM_MEDIA = "Lcom/instagram/feed/media/Media;"
const val INSTAGRAM_USER = "Lcom/instagram/user/model/User;"

/**
 * Instagram's getter on [type] for the model field [field]: the one public instance method taking
 * nothing and answering [returns] that loads the field's key. Instagram's models read a field from
 * the tree the server sent by the Java hash of its name, so a getter holds that hash as a constant
 * however the release shortened the getter's own name. None, or two, stop the patch naming [patch].
 */
internal fun BytecodePatchContext.pandoGetter(
    patch: String,
    type: String,
    field: String,
    returns: String,
): Method {
    val key = field.hashCode()
    val owner = classDefBy(type)
    if (!AccessFlags.PUBLIC.isSet(owner.accessFlags)) {
        throw PatchException("$patch: $type isn't public, so the extension can't reach it")
    }
    val getters = owner.methods.filter { method ->
        method.parameterTypes.isEmpty() && method.returnType == returns &&
            !AccessFlags.STATIC.isSet(method.accessFlags) &&
            method.implementation?.instructions?.any { it.loadsLiteral(key) } == true
    }
    val getter = getters.singleOrNull() ?: throw PatchException(
        "$patch: expected one getter on $type answering $returns for $field, found " +
            if (getters.isEmpty()) "none" else getters.joinToString { it.name },
    )
    if (!AccessFlags.PUBLIC.isSet(getter.accessFlags)) {
        throw PatchException("$patch: $type->${getter.name} isn't public, so the extension can't reach it")
    }
    return getter
}

private fun Instruction.loadsLiteral(value: Int): Boolean =
    (opcode == Opcode.CONST || opcode == Opcode.CONST_16 ||
        opcode == Opcode.CONST_HIGH16 || opcode == Opcode.CONST_4) &&
        (this as NarrowLiteralInstruction).narrowLiteral == value
