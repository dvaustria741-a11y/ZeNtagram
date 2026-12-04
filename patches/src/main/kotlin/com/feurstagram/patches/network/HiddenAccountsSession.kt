package com.feurstagram.patches.network

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.removeInstructions
import app.morphe.patcher.patch.BytecodePatchContext
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference

private const val PATCH = "Hidden accounts"
private const val HIDDEN_ACCOUNTS = "Lcom/feurstagram/extension/HiddenAccounts;"
private const val HOME_SESSION = "$HIDDEN_ACCOUNTS->homeSession(Ljava/lang/Object;)V"
private const val SESSION = "Lcom/instagram/common/session/UserSession;"
private const val CACHE_SOURCE = "Lcom/instagram/mainfeed/network/MainFeedCacheDataSource;"
private const val START_TRACE = "MainFeedCacheDataSource.start"
private const val START_LOAD = "feed_schedule_initial_cache_load"

/**
 * Tells Hidden accounts whose feed it is, so each signed-in account keeps its own list. Home's
 * cache source, which Instagram makes once for each signed-in session, hands its session to
 * HiddenAccounts.homeSession first thing in its constructor, and again when it starts, so a switch
 * back to an account used before is followed too. Everything is found before anything changes.
 * A failure throws a PatchException naming [PATCH]; the caller keeps the rest of the patch.
 */
internal fun BytecodePatchContext.hookHiddenAccountsSession() {
    classDefByOrNull(CACHE_SOURCE) ?: throw PatchException("$PATCH: Instagram has no $CACHE_SOURCE")
    val source = mutableClassDefBy(CACHE_SOURCE)
    val constructors = source.methods.filter {
        it.name == "<init>" && it.parameterTypes.map(Any::toString).sorted() == listOf(SESSION, "Z")
    }
    val constructor = constructors.singleOrNull() ?: throw PatchException(
        "$PATCH: expected one constructor of $CACHE_SOURCE taking a boolean and the UserSession, found ${constructors.size}",
    )
    val constructorCode = constructor.implementation
        ?: throw PatchException("$PATCH: $CACHE_SOURCE's constructor has no code")
    val session = classDefByOrNull(SESSION) ?: throw PatchException("$PATCH: Instagram has no $SESSION")
    if (!AccessFlags.PUBLIC.isSet(session.accessFlags)) throw PatchException("$PATCH: $SESSION isn't public")
    val userId = session.methods.singleOrNull {
        it.name == "getUserId" && it.parameterTypes.isEmpty() && it.returnType == "Ljava/lang/String;" &&
            AccessFlags.PUBLIC.isSet(it.accessFlags) && !AccessFlags.STATIC.isSet(it.accessFlags)
    } ?: throw PatchException("$PATCH: $SESSION has no public getUserId()")
    val stub = mutableClassDefBy(HIDDEN_ACCOUNTS).methods.singleOrNull {
        it.name == "accountOf" && AccessFlags.STATIC.isSet(it.accessFlags) && it.returnType == "Ljava/lang/String;" &&
            it.parameterTypes.map(Any::toString) == listOf("Ljava/lang/Object;")
    } ?: throw PatchException("$PATCH: $HIDDEN_ACCOUNTS has no static accountOf(Object)String")

    // The session's register: a parameter's, past the locals. The constructor is an instance
    // method, so the register after the locals is this, and the declared parameters follow.
    val sessionIndex = constructor.parameterTypes.indexOfFirst { it.toString() == SESSION }
    val words = constructor.parameterTypes.size + 1
    val sessionRegister = constructorCode.registerCount - words + 1 + sessionIndex

    val start = findStart(source.methods)

    stub.removeInstructions(stub.instructions.count())
    stub.addInstructions(
        0,
        """
            check-cast p0, $SESSION
            invoke-virtual { p0 }, $SESSION->${userId.name}()${userId.returnType}
            move-result-object p0
            return-object p0
        """,
    )
    // Put first, before the parent constructor runs, the register still holds the caller's session.
    constructor.addInstructions(0, "invoke-static/range { v$sessionRegister .. v$sessionRegister }, $HOME_SESSION")
    start?.let { (method, field) ->
        // Nothing is live at the first instruction but the parameters, so v0 is free to carry the session.
        method.addInstructions(
            0,
            """
                iget-object v0, p0, $CACHE_SOURCE->${field.name}:$SESSION
                invoke-static { v0 }, $HOME_SESSION
            """,
        )
    } ?: java.util.logging.Logger.getLogger("ZeNtagram").warning(
        "$PATCH: no start method of $CACHE_SOURCE found. A switch back to an account used before keeps the list of the one left.",
    )
}

/**
 * The cache source's start method and its session field, or null when either isn't found as
 * expected. The method is the one instance method taking one object, answering void and holding
 * both start strings, with a local free beside its first register. The field is the source's one
 * instance field of the session's type, which a constructor writes.
 */
private fun BytecodePatchContext.findStart(methods: Iterable<MutableMethod>): Pair<MutableMethod, FieldReference>? {
    val source = mutableClassDefBy(CACHE_SOURCE)
    val starts = methods.filter { method ->
        !AccessFlags.STATIC.isSet(method.accessFlags) && method.name != "<init>" && method.returnType == "V" &&
            method.parameterTypes.size == 1 && method.parameterTypes.first().startsWith("L") &&
            method.holdsStrings(START_TRACE, START_LOAD)
    }
    val start = starts.singleOrNull() ?: return null
    val code = start.implementation ?: return null
    val self = code.registerCount - 2
    if (self < 1 || self > 15) return null
    val fields = source.fields.filter { !AccessFlags.STATIC.isSet(it.accessFlags) && it.type == SESSION }
    val field = fields.singleOrNull() ?: return null
    val written = source.methods.filter { it.name == "<init>" }.any { constructor ->
        constructor.implementation?.instructions?.any {
            it.opcode == Opcode.IPUT_OBJECT && ((it as ReferenceInstruction).reference as? FieldReference)?.let { ref ->
                ref.definingClass == CACHE_SOURCE && ref.name == field.name && ref.type == SESSION
            } == true
        } == true
    }
    if (!written) return null
    return start to com.android.tools.smali.dexlib2.immutable.reference.ImmutableFieldReference(
        CACHE_SOURCE, field.name, SESSION,
    )
}

private fun Method.holdsStrings(vararg wanted: String): Boolean {
    val held = implementation?.instructions?.mapNotNull { instruction ->
        if (instruction.opcode != Opcode.CONST_STRING && instruction.opcode != Opcode.CONST_STRING_JUMBO) null
        else ((instruction as ReferenceInstruction).reference as? StringReference)?.string
    }.orEmpty().toSet()
    return wanted.all { it in held }
}
