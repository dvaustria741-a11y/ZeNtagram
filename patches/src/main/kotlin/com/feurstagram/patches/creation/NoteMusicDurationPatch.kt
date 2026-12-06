package com.feurstagram.patches.creation

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.shared.Constants.EXTENSION

// The Notes music editor sheet carries its own name as a string constant.
// Seen on 457.0.0.55.73: one class holds it together with an onViewCreated.
// A second class (event-name enum) holds the same string but has no onViewCreated.
private const val SHEET_ANCHOR = "music_notes_editor_sheet"

private val ON_VIEW_CREATED_PARAMS = listOf("Landroid/view/View;", "Landroid/os/Bundle;")

// onViewCreated seeds the clip length. Stock shape (457.0.0.55.73):
//
//   iget   len, asset, MusicAssetModel->length          track length in ms
//   const  cap, 30000
//   if-gt  cap, len, :skip                              cap above the track: keep the old value
//   const  len, 30000
//   iput   len, track, AudioOverlayTrack->duration      duration = cap
//   :skip
//
// What the duration held before :skip is not known from the bytecode (nothing in the dex
// shows where a fresh track gets it). So the patch makes the value explicit: cap becomes
// clipMs(len), which is never above len for a known track, the branch never skips, and the
// duration is always min(choice, len), or len for the full song. An unknown length (0 or less)
// makes clipMs return a value above len, so the branch still skips like stock.
private const val OLD_CAP_MS = 30_000

// The delegate's duration-button handler builds the stock picker with these two arguments.
// Only the sheets that have a real picker contain them. It returns false for Notes.
private const val PICKER_MAX = "max_duration_seconds"
private const val PICKER_CURRENT = "current_duration_seconds"

// The circle is a Compose button whose "enabled" flag comes from a ()Z query on the delegate.
// The query is read twice in the controller's show method, which carries this string. For the
// Notes case the delegate answers false, so the circle is dimmed and ignores taps and the
// duration-button handler above is never reached.
private const val CONTROLLER_SHOWING = "should not be null while controller is showing"

private const val OBJECT = "Ljava/lang/Object;"
private const val STRING = "Ljava/lang/String;"
private const val NOTE_MUSIC_DURATION = "Lcom/feurstagram/extension/NoteMusicDuration;"

private val CONST_OPCODES = setOf(
    Opcode.CONST_4, Opcode.CONST_16, Opcode.CONST, Opcode.CONST_HIGH16,
)

private class CapSite(
    val capIndex: Int,
    val capRegister: Int,
    val lengthRegister: Int,
    val lengthField: FieldReference,
    val durationField: FieldReference,
)

private fun Instruction.literal(): Int? =
    if (opcode in CONST_OPCODES) (this as NarrowLiteralInstruction).narrowLiteral else null

private fun Instruction.field(): FieldReference? =
    (this as? ReferenceInstruction)?.reference as? FieldReference

private fun Instruction.method(): MethodReference? =
    (this as? ReferenceInstruction)?.reference as? MethodReference

private fun List<Instruction>.hasString(value: String): Boolean = any {
    ((it as? ReferenceInstruction)?.reference as? StringReference)?.string == value
}

/** The one distinct name in [names], or a PatchException that says what was being looked for. */
private fun single(what: String, names: Collection<String>): String {
    val distinct = names.distinct()
    if (distinct.size != 1) {
        throw PatchException("Notes music sheet: expected 1 $what, found ${distinct.size}: ${distinct.take(5)}")
    }
    return distinct.single()
}

private fun findCapSite(insns: List<Instruction>): CapSite {
    val found = mutableListOf<CapSite>()
    for (i in 1 until insns.size - 3) {
        val cap = insns[i]
        if (cap.literal() != OLD_CAP_MS) continue
        val load = insns[i - 1]
        val compare = insns[i + 1]
        val reload = insns[i + 2]
        val store = insns[i + 3]
        if (load.opcode != Opcode.IGET || compare.opcode != Opcode.IF_GT ||
            reload.literal() != OLD_CAP_MS || store.opcode != Opcode.IPUT
        ) continue

        val capRegister = (cap as OneRegisterInstruction).registerA
        val lengthRegister = (load as TwoRegisterInstruction).registerA
        val compared = compare as TwoRegisterInstruction
        if (compared.registerA != capRegister || compared.registerB != lengthRegister) continue
        if ((reload as OneRegisterInstruction).registerA != lengthRegister) continue
        if ((store as TwoRegisterInstruction).registerA != lengthRegister) continue

        val lengthField = load.field() ?: continue
        val durationField = store.field() ?: continue
        if (lengthField.type != "I" || durationField.type != "I") continue
        found += CapSite(i, capRegister, lengthRegister, lengthField, durationField)
    }
    if (found.size != 1) {
        throw PatchException(
            "Notes music sheet: expected 1 cap block (iget, const $OLD_CAP_MS, if-gt, const $OLD_CAP_MS, iput) " +
                "in onViewCreated, found ${found.size}"
        )
    }
    return found.single()
}

/** The int that the register held when [index] ran, read from the nearest const before it. */
private fun constBefore(insns: List<Instruction>, index: Int, register: Int): Int {
    for (i in index - 1 downTo 0) {
        val insn = insns[i]
        if (insn is OneRegisterInstruction && insn.registerA == register) {
            return insn.literal()
                ?: throw PatchException("Notes music sheet: delegate case is not a constant ($register at $i)")
        }
    }
    throw PatchException("Notes music sheet: delegate case constant not found")
}


/**
 * The name of the delegate's "duration button enabled" query. In the controller's show method
 * the delegate's ()Z queries come in a fixed order: one whose result is dropped, then this one.
 * It must be read at least twice in that method.
 */
private fun findEnableQuery(controller: ClassDef, controllerType: String, delegateInterfaces: List<String>): String {
    val shows = controller.methods.filter { m ->
        m.parameterTypes.map { it.toString() } == listOf(controllerType, "Ljava/lang/Integer;", "I", "Z") &&
            m.implementation?.instructions?.toList()?.hasString(CONTROLLER_SHOWING) == true
    }
    if (shows.size != 1) throw PatchException("Notes music sheet: expected 1 controller show method, found ${shows.size}")
    val insns = shows.single().implementation!!.instructions.toList()
    val calls = insns.withIndex().filter { (_, insn) ->
        val ref = insn.method()
        (insn.opcode == Opcode.INVOKE_INTERFACE || insn.opcode == Opcode.INVOKE_INTERFACE_RANGE) &&
            ref != null && ref.definingClass in delegateInterfaces &&
            ref.parameterTypes.isEmpty() && ref.returnType == "Z"
    }
    if (calls.size < 3) throw PatchException("Notes music sheet: show method has ${calls.size} delegate ()Z queries, need 3")
    if (insns[calls[0].index + 1].opcode == Opcode.MOVE_RESULT)
        throw PatchException("Notes music sheet: first delegate query in the show method is not the unused one")
    val enable = calls[1].value.method()!!
    val reads = calls.count { it.value.method() == enable }
    if (reads < 2) throw PatchException("Notes music sheet: enable query ${enable.name} is read $reads time(s), need 2")
    return enable.name
}

/** Index of the `const/4 vX, 0` of the `const/4 vX, 0; return vX` that ends a case switch. */
private fun defaultReturnIndex(insns: List<Instruction>, what: String): Int {
    if (insns.firstOrNull()?.opcode != Opcode.IGET)
        throw PatchException("$what: expected a case switch that starts with an int field read")
    val ret = insns.indexOfFirst { it.opcode == Opcode.RETURN }
    if (ret < 1) throw PatchException("$what: no return found")
    val const = insns[ret - 1]
    if (const.opcode != Opcode.CONST_4 || const.literal() != 0 ||
        (const as OneRegisterInstruction).registerA != (insns[ret] as OneRegisterInstruction).registerA
    ) throw PatchException("$what: default is not 'const/4 vX, 0; return vX'")
    return ret - 1
}

@Suppress("unused")
val noteMusicDurationPatch = bytecodePatch(
    name = "Note music 60-second clip",
    description = "Notes music clip length: 60 s by default; 15, 30, 45, 60, 90 s or the full song " +
        "in Settings, and by tapping the length circle in the Notes music sheet.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    extendWith(EXTENSION)

    execute {
        // 1. The sheet.
        val sheetTypes = mutableListOf<String>()

        classDefForEach { cls ->
            val hasAnchor = cls.methods.any { method ->
                method.implementation?.instructions?.any { insn ->
                    ((insn as? ReferenceInstruction)?.reference as? StringReference)
                        ?.string == SHEET_ANCHOR
                } == true
            }
            if (!hasAnchor) return@classDefForEach

            val hasOnViewCreated = cls.methods.any { method ->
                method.name == "onViewCreated" &&
                    method.parameterTypes.map { it.toString() } == ON_VIEW_CREATED_PARAMS
            }
            if (hasOnViewCreated) sheetTypes.add(cls.type)
        }

        if (sheetTypes.size != 1)
            throw PatchException(
                "Notes music sheet: expected 1 class with \"$SHEET_ANCHOR\" and onViewCreated, " +
                    "found ${sheetTypes.size}: ${sheetTypes.take(5)}"
            )
        val sheetType = sheetTypes.single()

        val method = mutableClassDefBy(sheetType)
            .methods
            .firstOrNull {
                it.name == "onViewCreated" &&
                    it.parameterTypes.map { p -> p.toString() } == ON_VIEW_CREATED_PARAMS
            } ?: throw PatchException("Notes music sheet: onViewCreated not found")

        // 2. Read every name out of onViewCreated before anything is edited.
        val insns = method.instructions.toList()
        val site = findCapSite(insns)
        val trackType = site.durationField.definingClass
        val assetType = site.lengthField.definingClass

        // The trim window layout call that the sheet makes for an existing track:
        // B3Z.relayout(MusicAssetModel, startMs, false).
        val relayout = single(
            "relayout call (asset, int, boolean)V",
            insns.mapNotNull { it.method() }
                .filter { it.returnType == "V" && it.parameterTypes.map { p -> p.toString() } == listOf(assetType, "I", "Z") }
                .map { "${it.definingClass}->${it.name}" },
        )
        val editorType = relayout.substringBefore("->")
        val relayoutName = relayout.substringAfter("->")

        val trackAssetName = single(
            "track asset field",
            insns.mapNotNull { it.field() }
                .filter { it.definingClass == trackType && it.type == assetType }.map { it.name },
        )
        val trackStartName = single(
            "track start field",
            insns.filter { it.opcode == Opcode.IGET }.mapNotNull { it.field() }
                .filter { it.definingClass == trackType && it.type == "I" && it.name != site.durationField.name }
                .map { it.name },
        )
        val sheetTrackName = single(
            "sheet track field",
            insns.filter { it.opcode == Opcode.IGET_OBJECT }.mapNotNull { it.field() }
                .filter { it.definingClass == sheetType && it.type == trackType }.map { it.name },
        )
        val sheetEditorName = single(
            "sheet editor field",
            insns.filter { it.opcode == Opcode.IPUT_OBJECT }.mapNotNull { it.field() }
                .filter { it.definingClass == sheetType && it.type == editorType }.map { it.name },
        )

        // 3. The delegate: built in onViewCreated as new D(sheet, case). Its duration-button
        // handler is the only ()Z method that builds the stock picker.
        data class Delegate(val type: String, val callIndex: Int, val registerCase: Int)

        val delegates = insns.withIndex().mapNotNull { (index, insn) ->
            val ref = insn.method() ?: return@mapNotNull null
            if (insn.opcode != Opcode.INVOKE_DIRECT || ref.name != "<init>" ||
                ref.definingClass == sheetType ||
                ref.parameterTypes.map { it.toString() } != listOf(OBJECT, "I")
            ) return@mapNotNull null
            Delegate(ref.definingClass, index, (insn as FiveRegisterInstruction).registerE)
        }.filter { call ->
            val cls = runCatching { mutableClassDefBy(call.type) }.getOrNull() ?: return@filter false
            cls.methods.any { m ->
                m.parameterTypes.isEmpty() && m.returnType == "Z" && m.instructions.toList().let {
                    it.hasString(PICKER_MAX) && it.hasString(PICKER_CURRENT)
                }
            }
        }
        if (delegates.size != 1) {
            throw PatchException(
                "Notes music sheet: expected 1 delegate that builds the duration picker, found ${delegates.size}: " +
                    delegates.map { it.type }.take(5)
            )
        }
        val delegate = delegates.single()
        val delegateCase = constBefore(insns, delegate.callIndex, delegate.registerCase)

        val delegateClass = mutableClassDefBy(delegate.type)
        val durationClick = delegateClass.methods.single { m ->
            m.parameterTypes.isEmpty() && m.returnType == "Z" && m.instructions.toList().let {
                it.hasString(PICKER_MAX) && it.hasString(PICKER_CURRENT)
            }
        }
        val caseField = delegateClass.fields
            .filter { !AccessFlags.STATIC.isSet(it.accessFlags) && it.type == "I" }
            .let { single("delegate case field", it.map { f -> f.name }) }
        val ownerField = delegateClass.fields
            .filter { !AccessFlags.STATIC.isSet(it.accessFlags) && it.type == OBJECT }
            .let { single("delegate owner field", it.map { f -> f.name }) }

        // The stock picker stops playback before it opens; the same call is reused.
        val pauseName = single(
            "editor call ()V in the duration handler",
            durationClick.instructions.toList().mapNotNull { it.method() }
                .filter { it.definingClass == editorType && it.parameterTypes.isEmpty() && it.returnType == "V" }
                .map { it.name },
        )

        val impl = durationClick.implementation
            ?: throw PatchException("Notes music sheet: duration handler has no body")
        if (impl.registerCount < 3) throw PatchException("Notes music sheet: duration handler has no free register")
        if (site.lengthRegister > 15) throw PatchException("Notes music sheet: length register v${site.lengthRegister} is out of reach")

        // The enable query: resolved and shape-checked now, edited in 4c.
        val enableName = findEnableQuery(
            classDefBy(editorType), editorType, delegateClass.interfaces.map { it.toString() },
        )
        val enableQueries = delegateClass.methods.filter {
            it.name == enableName && it.returnType == "Z" && it.parameterTypes.isEmpty()
        }
        if (enableQueries.size != 1)
            throw PatchException("Notes music sheet: expected 1 delegate method $enableName()Z, found ${enableQueries.size}")
        val enableQuery = enableQueries.single()
        val enableInsns = enableQuery.instructions.toList()
        val enableAt = defaultReturnIndex(enableInsns, "Notes music sheet: enable query")
        if (enableInsns.first().field()?.name != caseField)
            throw PatchException("Notes music sheet: enable query does not switch on $caseField")
        val enableSwitch = (enableInsns.first() as OneRegisterInstruction).registerA
        val enableScratch = (enableInsns[enableAt] as OneRegisterInstruction).registerA
        if (enableSwitch == enableScratch || maxOf(enableSwitch, enableScratch) > 15)
            throw PatchException("Notes music sheet: enable query registers v$enableSwitch/v$enableScratch unusable")

        // 4. Edit. Later index first so the earlier one stays valid.
        // 4a. Always write min(choice, length) into the duration.
        method.replaceInstruction(
            site.capIndex + 2,
            "move/from16 v${site.lengthRegister}, v${site.capRegister}",
        )
        method.replaceInstruction(
            site.capIndex,
            "invoke-static { v${site.lengthRegister} }, $NOTE_MUSIC_DURATION->clipMs(I)I",
        )
        method.addInstructions(site.capIndex + 1, "move-result v${site.capRegister}")

        // 4b. A tap on the length circle opens the list in Notes. Other sheets run on unchanged.
        val layout = listOf(
            sheetTrackName, sheetEditorName, site.durationField.name, trackStartName,
            trackAssetName, site.lengthField.name, relayoutName, pauseName,
        ).joinToString("|")

        durationClick.addInstructionsWithLabels(
            0,
            """
                iget v0, p0, ${delegate.type}->$caseField:I
                const/16 v1, $delegateCase
                if-ne v0, v1, :stock
                iget-object v0, p0, ${delegate.type}->$ownerField:$OBJECT
                const-string v1, "$layout"
                invoke-static { v0, v1 }, $NOTE_MUSIC_DURATION->onDurationClick($OBJECT$STRING)Z
                move-result v0
                return v0
            """,
            ExternalLabel("stock", durationClick.getInstruction(0)),
        )

        // 4c. Enable the circle for Notes. Other sheets keep their own answer.
        enableQuery.addInstructionsWithLabels(
            enableAt,
            """
                const/16 v$enableScratch, $delegateCase
                if-ne v$enableSwitch, v$enableScratch, :other
                const/4 v$enableScratch, 1
                return v$enableScratch
            """,
            ExternalLabel("other", enableQuery.getInstruction(enableAt)),
        )
    }
}
