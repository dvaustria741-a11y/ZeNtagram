package com.feurstagram.patches.ui

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.removeInstructions
import app.morphe.patcher.patch.BytecodePatchContext
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.shared.Constants.EXTENSION
import com.feurstagram.patches.shared.Constants.EXTENSION_PACKAGE
import com.feurstagram.patches.shared.INSTAGRAM_USER
import com.feurstagram.patches.shared.REEL_INTF
import com.feurstagram.patches.shared.hookReelParser
import com.feurstagram.patches.shared.pandoGetter
import com.feurstagram.patches.shared.reelGetterNames

// Who has you on their Close Friends list, from what the server already delivered to you (457.0.0.55.73).
//
// Notes. The Note JSON parser reads the note's "audience" int through NoteAudience's value map and
// builds the Note model; NoteAudience.CLOSE_FRIENDS (value 1) is what the note UI compares with to
// show the green star. The parser is found by its JSON key strings, the Note class by the
// constructor the parser calls, its audience and author fields by their types.
//
// Stories. The story tray entry parser (shared ReelModel) hands each entry to the extension; the
// has_besties_media and user getters of its interface come from the model's serializer.
//
// The extension class has six stand-ins that answer null as built. Their bodies are written here.
//
// The list is shown on the note viewer sheet, not in Settings. That sheet is a Compose screen: the
// NotesImmersiveViewerFragment's onCreateView returns a ComposeView built with the key
// "notes_immersive_viewer", so it holds no NoteBubbleView and no Android text views. The hook hands
// that ComposeView to CloseFriendsButton.onViewer, which adds a View button beside it. The older
// NoteBubbleView.onAttachedToWindow hook stays for any sheet that is built from views.
private const val PATCH = "Has you in Close Friends"
private const val CLOSE_FRIENDS_OF = "$EXTENSION_PACKAGE/CloseFriendsOf;"
private const val CLOSE_FRIENDS_BUTTON = "$EXTENSION_PACKAGE/CloseFriendsButton;"
private const val NOTE_BUBBLE_VIEW = "Lcom/instagram/direct/inbox/notes/ui/NoteBubbleView;"
private const val VIEWER_KEY = "notes_immersive_viewer"
private const val COMPOSE_VIEW = "Landroidx/compose/ui/platform/ComposeView;"

private const val NOTE_AUDIENCE = "Lcom/instagram/direct/inbox/notes/models/domain/NoteAudience;"
private const val STRING = "Ljava/lang/String;"
private const val BOOLEAN = "Ljava/lang/Boolean;"
private const val PARSER = "unsafeParseFromJson"

// Keys the Note parser compares the JSON field name with, as literal strings in this build.
private val NOTE_PARSER_KEYS = setOf(
    "is_first_note", "update_viewer_birthday_visibility", "is_emoji_only", "has_translation",
    "note_style", "audience", "author", "expires_at", "can_reply", "is_unseen",
    "note_response_info", "reaction_info",
)

private const val BESTIES_FIELD = "has_besties_media"
private const val REEL_USER_FIELD = "user"

private fun Instruction.string(): String? =
    ((this as? ReferenceInstruction)?.reference as? StringReference)?.string

private fun Instruction.methodRef(): MethodReference? =
    (this as? ReferenceInstruction)?.reference as? MethodReference

@Suppress("unused")
val closeFriendsOfPatch = bytecodePatch(
    name = PATCH,
    description = "Adds a View button to the note viewer sheet. It opens the " +
        "accounts whose Close Friends Notes or Stories reached you, which only happens when they have " +
        "you on their list. Local only: it reads what Instagram sends you and changes nothing other " +
        "people see. It is incomplete by nature, and it has no source for Instants or Posts on this build.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    extendWith(EXTENSION)

    execute {
        // 1. Notes: the parser, the Note class and the two fields read from it.
        val parserOwners = mutableListOf<String>()
        classDefForEach { cls ->
            for (method in cls.methods) {
                if (method.name != PARSER) continue
                val strings = method.implementation?.instructions?.mapNotNull { it.string() }?.toSet()
                    ?: continue
                if (strings.containsAll(NOTE_PARSER_KEYS)) parserOwners += cls.type
            }
        }
        if (parserOwners.size != 1) {
            throw PatchException("$PATCH: expected 1 Note parser with the Note JSON keys, found ${parserOwners.size}: ${parserOwners.take(5)}")
        }
        val parser = mutableClassDefBy(parserOwners.single()).methods.singleOrNull { method ->
            method.name == PARSER &&
                method.implementation?.instructions?.mapNotNull { it.string() }?.toSet()
                    ?.containsAll(NOTE_PARSER_KEYS) == true
        } ?: throw PatchException("$PATCH: the Note parser class has no single $PARSER with the Note JSON keys")
        val insns = parser.instructions.toList()

        val constructorCalls = insns.indices.filter { i ->
            val ref = insns[i].methodRef()
            val opcode = insns[i].opcode
            ref != null && (opcode == Opcode.INVOKE_DIRECT || opcode == Opcode.INVOKE_DIRECT_RANGE) &&
                ref.name == "<init>" &&
                ref.parameterTypes.any { it.toString() == NOTE_AUDIENCE } &&
                ref.parameterTypes.any { it.toString() == INSTAGRAM_USER }
        }
        if (constructorCalls.size != 1) {
            throw PatchException("$PATCH: expected 1 Note constructor call in the parser, found ${constructorCalls.size}")
        }
        val constructorAt = constructorCalls.single()
        val noteType = insns[constructorAt].methodRef()!!.definingClass
        val noteRegister = when (val call = insns[constructorAt]) {
            is RegisterRangeInstruction -> call.startRegister
            is FiveRegisterInstruction -> call.registerC
            else -> throw PatchException("$PATCH: the Note constructor call has an unexpected form")
        }
        val returned = insns.getOrNull(constructorAt + 1)
        if (returned == null || returned.opcode != Opcode.RETURN_OBJECT ||
            (returned as OneRegisterInstruction).registerA != noteRegister
        ) {
            throw PatchException("$PATCH: the Note parser does not return the Note right after building it")
        }

        val noteClass = classDefBy(noteType)
        if (!AccessFlags.PUBLIC.isSet(noteClass.accessFlags)) {
            throw PatchException("$PATCH: $noteType isn't public, so the extension can't reach it")
        }
        fun noteField(type: String, what: String): String {
            val found = noteClass.fields.filter { !AccessFlags.STATIC.isSet(it.accessFlags) && it.type == type }
            val field = found.singleOrNull()
                ?: throw PatchException("$PATCH: expected one $what field on $noteType, found ${found.size}")
            if (!AccessFlags.PUBLIC.isSet(field.accessFlags)) {
                throw PatchException("$PATCH: $noteType->${field.name} isn't public, so the extension can't reach it")
            }
            return field.name
        }
        val audienceField = noteField(NOTE_AUDIENCE, "audience")
        val authorField = noteField(INSTAGRAM_USER, "author")

        // 2. The account id and username getters of Instagram's User.
        val username = pandoGetter(PATCH, INSTAGRAM_USER, "username", STRING)
        val userId = userIdGetter()

        // 3. Stories: the two getters of the tray entry interface.
        val reelGetters = reelGetterNames(listOf(BESTIES_FIELD, REEL_USER_FIELD))
            .split(',')
            .associate { it.substringBefore('=') to it.substringAfter('=') }
        val besties = reelGetter(reelGetters, BESTIES_FIELD, BOOLEAN)
        val reelUser = reelGetter(reelGetters, REEL_USER_FIELD, INSTAGRAM_USER)

        // 4. The note viewer sheet's hook: the one onAttachedToWindow() of NoteBubbleView.
        val bubbleAttach = Fingerprint(
            definingClass = NOTE_BUBBLE_VIEW,
            name = "onAttachedToWindow",
            returnType = "V",
            parameters = emptyList(),
        ).method

        // 4b. The immersive viewer fragment: the one onCreateView that builds the ComposeView from
        // VIEWER_KEY, and the one return of that view.
        val viewerOwners = mutableListOf<String>()
        classDefForEach { cls ->
            for (method in cls.methods) {
                if (method.name != "onCreateView") continue
                val strings = method.implementation?.instructions?.mapNotNull { it.string() }?.toSet()
                    ?: continue
                if (VIEWER_KEY in strings) viewerOwners += cls.type
            }
        }
        if (viewerOwners.size != 1) {
            throw PatchException("$PATCH: expected 1 onCreateView with \"$VIEWER_KEY\", found ${viewerOwners.size}: ${viewerOwners.take(5)}")
        }
        val viewerMethod = mutableClassDefBy(viewerOwners.single()).methods.singleOrNull { method ->
            method.name == "onCreateView" &&
                method.implementation?.instructions?.mapNotNull { it.string() }?.contains(VIEWER_KEY) == true
        } ?: throw PatchException("$PATCH: the viewer class has no single onCreateView with \"$VIEWER_KEY\"")
        val viewerInsns = viewerMethod.instructions.toList()
        val keyAt = viewerInsns.indices.filter { viewerInsns[it].string() == VIEWER_KEY }
        if (keyAt.size != 1) throw PatchException("$PATCH: expected 1 \"$VIEWER_KEY\" in onCreateView, found ${keyAt.size}")
        val builtAt = (keyAt.single() + 1 until viewerInsns.size).firstOrNull {
            viewerInsns[it].methodRef()?.returnType == COMPOSE_VIEW
        } ?: throw PatchException("$PATCH: onCreateView does not build a ComposeView after \"$VIEWER_KEY\"")
        val stored = viewerInsns.getOrNull(builtAt + 1)
        if (stored == null || stored.opcode != Opcode.MOVE_RESULT_OBJECT) {
            throw PatchException("$PATCH: the ComposeView is not stored right after it is built")
        }
        val viewerRegister = (stored as OneRegisterInstruction).registerA
        if (viewerRegister > 15) throw PatchException("$PATCH: viewer register v$viewerRegister is out of reach")
        val viewerReturns = (builtAt + 2 until viewerInsns.size).filter {
            viewerInsns[it].opcode == Opcode.RETURN_OBJECT &&
                (viewerInsns[it] as OneRegisterInstruction).registerA == viewerRegister
        }
        if (viewerReturns.size != 1) {
            throw PatchException("$PATCH: expected 1 return of the ComposeView, found ${viewerReturns.size}")
        }
        val viewerReturnAt = viewerReturns.single()
        val overwritten = viewerInsns.subList(builtAt + 2, viewerReturnAt).any {
            it is OneRegisterInstruction && it.registerA == viewerRegister
        }
        if (overwritten) throw PatchException("$PATCH: v$viewerRegister is overwritten before the viewer returns it")

        // 5. Edits, only after every lookup above succeeded.
        rewriteStub(
            "noteAudience",
            """
                check-cast p0, $noteType
                iget-object p0, p0, $noteType->$audienceField:$NOTE_AUDIENCE
                if-nez p0, :named
                const/4 p0, 0x0
                return-object p0
                :named
                invoke-virtual { p0 }, Ljava/lang/Enum;->name()$STRING
                move-result-object p0
                return-object p0
            """,
        )
        rewriteStub(
            "noteAuthor",
            """
                check-cast p0, $noteType
                iget-object p0, p0, $noteType->$authorField:$INSTAGRAM_USER
                return-object p0
            """,
        )
        rewriteStub(
            "reelHasBestiesMedia",
            """
                check-cast p0, $REEL_INTF
                invoke-interface { p0 }, $REEL_INTF->$besties()$BOOLEAN
                move-result-object p0
                return-object p0
            """,
        )
        rewriteStub(
            "reelUser",
            """
                check-cast p0, $REEL_INTF
                invoke-interface { p0 }, $REEL_INTF->$reelUser()$INSTAGRAM_USER
                move-result-object p0
                return-object p0
            """,
        )
        rewriteStub(
            "userId",
            """
                check-cast p0, $INSTAGRAM_USER
                invoke-virtual { p0 }, $INSTAGRAM_USER->${userId.name}()$STRING
                move-result-object p0
                return-object p0
            """,
        )
        rewriteStub(
            "username",
            """
                check-cast p0, $INSTAGRAM_USER
                invoke-virtual { p0 }, $INSTAGRAM_USER->${username.name}()$STRING
                move-result-object p0
                return-object p0
            """,
        )

        parser.addInstructions(
            constructorAt + 1,
            "invoke-static/range { v$noteRegister .. v$noteRegister }, $CLOSE_FRIENDS_OF->onNote(Ljava/lang/Object;)V",
        )
        hookReelParser("$CLOSE_FRIENDS_OF->onReel(Ljava/lang/Object;)V")

        // p0 is the bubble. The call never throws.
        bubbleAttach.addInstructions(0, "invoke-static { p0 }, $CLOSE_FRIENDS_BUTTON->onBubble(Landroid/view/View;)V")

        // The ComposeView of the note viewer sheet. The call never throws.
        viewerMethod.addInstructions(
            viewerReturnAt,
            "invoke-static { v$viewerRegister }, $CLOSE_FRIENDS_BUTTON->onViewer(Landroid/view/View;)V",
        )
    }
}

/** Replaces the body of the extension stand-in [name] with [body], which may use only p0. */
private fun BytecodePatchContext.rewriteStub(name: String, body: String) {
    Fingerprint(definingClass = CLOSE_FRIENDS_OF, name = name).method.apply {
        removeInstructions(instructions.count())
        addInstructionsWithLabels(0, body)
    }
}

/**
 * The getter of Instagram's User that answers the account id: the one User's own toString()
 * delegates to. It must read two String fields behind the same intermediate object and return the
 * second when the first is null, which is the shape the Note model's author id has.
 */
private fun BytecodePatchContext.userIdGetter(): Method {
    val user = classDefBy(INSTAGRAM_USER)
    val toString = user.methods.singleOrNull {
        it.name == "toString" && it.parameterTypes.isEmpty() && it.returnType == STRING
    } ?: throw PatchException("$PATCH: $INSTAGRAM_USER has no single toString()")
    val calls = toString.implementation?.instructions?.toList().orEmpty()
        .mapNotNull { it.methodRef() }
        .filter { it.definingClass == INSTAGRAM_USER && it.parameterTypes.isEmpty() && it.returnType == STRING }
    val target = calls.singleOrNull()
        ?: throw PatchException("$PATCH: expected toString() to call one String getter of User, found ${calls.size}")
    val getter = user.methods.singleOrNull {
        it.name == target.name && it.parameterTypes.isEmpty() && it.returnType == STRING
    } ?: throw PatchException("$PATCH: User has no single ${target.name}() answering a String")
    if (!AccessFlags.PUBLIC.isSet(getter.accessFlags)) {
        throw PatchException("$PATCH: $INSTAGRAM_USER->${getter.name} isn't public, so the extension can't reach it")
    }
    val body = getter.implementation?.instructions?.toList().orEmpty()
    val reads = body.filter { it.opcode == Opcode.IGET_OBJECT }
        .mapNotNull { (it as? ReferenceInstruction)?.reference as? FieldReference }
    val shapeOk = body.size == 5 && body.last().opcode == Opcode.RETURN_OBJECT &&
        body.any { it.opcode == Opcode.IF_NEZ } && reads.size == 3 &&
        reads.first().definingClass == INSTAGRAM_USER && reads.drop(1).all { it.type == STRING } &&
        reads[1].definingClass == reads[2].definingClass
    if (!shapeOk) throw PatchException("$PATCH: ${getter.name}() no longer has the shape of the id getter")
    return getter
}

/** The name of the story tray interface getter for [field], checked to answer [returns]. */
private fun BytecodePatchContext.reelGetter(getters: Map<String, String>, field: String, returns: String): String {
    val name = getters[field] ?: throw PatchException("$PATCH: no getter found for \"$field\" on $REEL_INTF")
    val method = classDefBy(REEL_INTF).methods.singleOrNull { it.name == name && it.parameterTypes.isEmpty() }
        ?: throw PatchException("$PATCH: $REEL_INTF has no single $name()")
    if (method.returnType != returns) {
        throw PatchException("$PATCH: $REEL_INTF->$name() answers ${method.returnType}, expected $returns for \"$field\"")
    }
    return name
}
