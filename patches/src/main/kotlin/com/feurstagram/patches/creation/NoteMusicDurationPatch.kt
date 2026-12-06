package com.feurstagram.patches.creation

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.feurstagram.patches.quoicouview.addBridge
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.shared.Constants.EXTENSION

// The Notes music editor sheet carries its own name as a string constant.
// Seen on 457.0.0.55.73: one class holds it together with an onViewCreated.
// A second class (event-name enum) holds the same string but has no onViewCreated.
private const val SHEET_ANCHOR = "music_notes_editor_sheet"

private val ON_VIEW_CREATED_PARAMS = listOf("Landroid/view/View;", "Landroid/os/Bundle;")

// onViewCreated seeds the clip length: duration = min(trackLengthMs, 30000).
// The iput of the duration sits after the branch, so it runs on both paths:
// a cap above the track length leaves the track length in the duration.
// That value feeds the trim window width, the "30" label and the
// "duration" field of music_note_create_info.
private const val OLD_CAP_MS = 30_000

private const val NOTE_MUSIC_DURATION = "Lcom/feurstagram/extension/NoteMusicDuration;"
private const val HOST = "Lcom/feurstagram/extension/NoteMusicDuration\$Host;"

// Names of the unobfuscated model classes, as they appear in the dex of 457.0.0.55.73.
private const val AUDIO_OVERLAY_TRACK = "Lcom/instagram/unifieddatamodel/audio/AudioOverlayTrack;"
private const val MUSIC_ASSET_MODEL = "Lcom/instagram/music/common/model/MusicAssetModel;"
private const val TRACK_SNIPPET = "Lcom/instagram/music/common/model/TrackSnippet;"
private const val FRAGMENT = "Landroidx/fragment/app/Fragment;"
private const val VIEW_STUB = "Landroid/view/ViewStub;"

// Strings that identify methods of the music editor controller and its delegate.
private const val SCRUB_FINISHED_ANCHOR = "music_editor_scrub_finished-"
private const val CONTROLLER_SHOWING_ANCHOR = "should not be null while controller is showing"
private val PICKER_ANCHORS = listOf("max_duration_seconds", "current_duration_seconds", "duration_picker")
private const val DURATION_DONE_EVENT = "duration_dialog_done"

private val CONST_OPCODES = setOf(
    Opcode.CONST_4, Opcode.CONST_16, Opcode.CONST, Opcode.CONST_HIGH16,
)

/** Everything read from the sheet's onViewCreated. Obfuscated names are taken from the dex, not typed. */
private class SheetShape(
    val sheetType: String,
    val controllerType: String,
    val delegateInterface: String,
    val delegateType: String,
    val delegateCase: Int,
    val trackField: String,
    val controllerField: String,
    val durationField: String,
    val startField: String,
    val assetField: String,
    val lengthField: String,
)

/** Controller methods the apply step calls. */
private class ControllerShape(
    val setDuration: String,
    val rebind: String,
    val finish: String,
    val enableCheck: MethodReference,
)

private fun Method.strings(): Set<String> =
    implementation?.instructions?.mapNotNull {
        ((it as? ReferenceInstruction)?.reference as? StringReference)?.string
    }?.toSet() ?: emptySet()

private fun Method.paramList(): List<String> = parameterTypes.map { it.toString() }

private fun <T> List<T>.exactlyOne(what: String): T {
    if (size != 1) throw PatchException("Notes music sheet: expected 1 $what, found $size")
    return single()
}

private fun Iterable<Instruction>.fieldRefs(
    opcode: Opcode,
    definingClass: String? = null,
    type: String? = null,
): List<FieldReference> =
    filter { it.opcode == opcode }
        .mapNotNull { (it as? ReferenceInstruction)?.reference as? FieldReference }
        .filter { definingClass == null || it.definingClass == definingClass }
        .filter { type == null || it.type == type }

private fun readSheetShape(
    sheetType: String,
    insns: List<Instruction>,
    classDefBy: (String) -> ClassDef,
): SheetShape {
    // The editor controller is the class built with a ViewStub first.
    val controllerCtor = insns
        .filter { it.opcode == Opcode.INVOKE_DIRECT_RANGE || it.opcode == Opcode.INVOKE_DIRECT }
        .mapNotNull { (it as ReferenceInstruction).reference as? MethodReference }
        .filter { it.name == "<init>" && it.parameterTypes.firstOrNull()?.toString() == VIEW_STUB }
        .distinct()
        .exactlyOne("controller constructor taking a ViewStub")
    if (controllerCtor.parameterTypes.size < 5)
        throw PatchException("Notes music sheet: controller constructor has ${controllerCtor.parameterTypes.size} params")
    val controllerType = controllerCtor.definingClass
    val delegateInterface = controllerCtor.parameterTypes[4].toString()

    // The delegate is the class (Object, int) built just before it that implements that interface.
    val ctorIndex = insns.indexOfFirst {
        (it.opcode == Opcode.INVOKE_DIRECT_RANGE || it.opcode == Opcode.INVOKE_DIRECT) &&
            (it as ReferenceInstruction).reference == controllerCtor
    }
    val delegateInits = (0 until ctorIndex).filter { i ->
        val ref = (insns[i] as? ReferenceInstruction)?.reference as? MethodReference
        insns[i].opcode == Opcode.INVOKE_DIRECT && ref != null && ref.name == "<init>" &&
            ref.parameterTypes.map { it.toString() } == listOf("Ljava/lang/Object;", "I") &&
            classDefBy(ref.definingClass).interfaces.contains(delegateInterface)
    }
    val delegateIndex = delegateInits.exactlyOne("delegate constructor implementing $delegateInterface")
    val delegateRef = (insns[delegateIndex] as ReferenceInstruction).reference as MethodReference
    val caseRegister = (insns[delegateIndex] as FiveRegisterInstruction).registerE
    val caseConst = (delegateIndex - 1 downTo 0).firstNotNullOfOrNull { i ->
        val insn = insns[i]
        if (insn is OneRegisterInstruction && insn.registerA == caseRegister) insn else null
    }
    if (caseConst == null || caseConst.opcode !in CONST_OPCODES)
        throw PatchException("Notes music sheet: delegate case is not a constant")
    val delegateCase = (caseConst as NarrowLiteralInstruction).narrowLiteral

    fun single(refs: List<FieldReference>, what: String): String =
        refs.map { it.name }.distinct().exactlyOne(what)

    val trackField = single(
        insns.fieldRefs(Opcode.IGET_OBJECT, sheetType, AUDIO_OVERLAY_TRACK), "sheet field of the audio track",
    )
    val controllerField = single(
        insns.fieldRefs(Opcode.IPUT_OBJECT, sheetType, controllerType), "sheet field of the controller",
    )
    val durationField = single(
        insns.fieldRefs(Opcode.IPUT, AUDIO_OVERLAY_TRACK, "I"), "track duration field written in onViewCreated",
    )
    val startField = single(
        insns.fieldRefs(Opcode.IGET, AUDIO_OVERLAY_TRACK, "I"), "track start field read in onViewCreated",
    )
    val assetField = single(
        insns.fieldRefs(Opcode.IGET_OBJECT, AUDIO_OVERLAY_TRACK, MUSIC_ASSET_MODEL), "track asset field",
    )
    val lengthField = single(
        insns.fieldRefs(Opcode.IGET, MUSIC_ASSET_MODEL, "I"), "asset length field",
    )
    if (durationField == startField)
        throw PatchException("Notes music sheet: duration and start resolve to the same field")

    return SheetShape(
        sheetType, controllerType, delegateInterface, delegateRef.definingClass, delegateCase,
        trackField, controllerField, durationField, startField, assetField, lengthField,
    )
}

private fun readControllerShape(controller: ClassDef, shape: SheetShape): ControllerShape {
    val methods = controller.methods.toList()

    val rebind = methods.filter {
        !isStatic(it) && it.returnType == "V" &&
            it.paramList() == listOf(MUSIC_ASSET_MODEL, "I", "Z")
    }.exactlyOne("controller method (asset, start, flag)")

    val finish = methods.filter {
        !isStatic(it) && it.returnType == "V" && it.paramList() == listOf("Ljava/lang/String;") &&
            SCRUB_FINISHED_ANCHOR in it.strings()
    }.exactlyOne("controller method finishing a scrub")

    // Sets the snippet length on the controller and tells the delegate: iput into the snippet
    // plus an interface call back into the delegate with (int)void.
    val setDuration = methods.filter { m ->
        if (isStatic(m) || m.returnType != "V" || m.paramList() != listOf("I")) return@filter false
        val insns = m.implementation?.instructions?.toList() ?: return@filter false
        insns.fieldRefs(Opcode.IPUT, TRACK_SNIPPET, "I").isNotEmpty() &&
            insns.any {
                val ref = (it as? ReferenceInstruction)?.reference as? MethodReference
                it.opcode == Opcode.INVOKE_INTERFACE && ref != null &&
                    ref.definingClass == shape.delegateInterface &&
                    ref.parameterTypes.map { p -> p.toString() } == listOf("I") && ref.returnType == "V"
            }
    }.exactlyOne("controller method setting the snippet length")

    // The show method reads the delegate's flags in a fixed order. The second boolean query is the
    // one that enables the duration button; it is used twice in the same method.
    val show = methods.filter { m ->
        m.paramList() == listOf(shape.controllerType, "Ljava/lang/Integer;", "I", "Z") &&
            CONTROLLER_SHOWING_ANCHOR in m.strings()
    }.exactlyOne("controller show method")
    val flagCalls = show.implementation!!.instructions.toList().withIndex().filter { (_, insn) ->
        val ref = (insn as? ReferenceInstruction)?.reference as? MethodReference
        (insn.opcode == Opcode.INVOKE_INTERFACE || insn.opcode == Opcode.INVOKE_INTERFACE_RANGE) &&
            ref != null && ref.definingClass == shape.delegateInterface &&
            ref.parameterTypes.isEmpty() && ref.returnType == "Z"
    }
    if (flagCalls.size < 3)
        throw PatchException("Notes music sheet: show method has ${flagCalls.size} delegate flag calls")
    val all = show.implementation!!.instructions.toList()
    val firstFlag = flagCalls[0]
    if (all[firstFlag.index + 1].opcode == Opcode.MOVE_RESULT)
        throw PatchException("Notes music sheet: first delegate flag call is not the unused one")
    val enableRef = (flagCalls[1].value as ReferenceInstruction).reference as MethodReference
    val uses = flagCalls.count { (it.value as ReferenceInstruction).reference == enableRef }
    if (uses < 2)
        throw PatchException("Notes music sheet: enable flag ${enableRef.name} is read $uses time(s), expected at least 2")

    return ControllerShape(setDuration.name, rebind.name, finish.name, enableRef)
}

private fun isStatic(method: Method) = (method.accessFlags and 0x8) != 0

/** Index of the final `const/4 vX, 0; return vX` that ends a delegate method's switch, or a PatchException. */
private fun defaultReturnIndex(method: MutableMethod, what: String): Int {
    val insns = method.instructions.toList()
    val first = insns.first()
    if (first.opcode != Opcode.IGET)
        throw PatchException("$what: expected the case switch to start with an int field read")
    val ret = insns.indexOfFirst { it.opcode == Opcode.RETURN }
    if (ret < 1) throw PatchException("$what: no return found")
    val const = insns[ret - 1]
    val value = insns[ret]
    if (const.opcode != Opcode.CONST_4 || (const as NarrowLiteralInstruction).narrowLiteral != 0 ||
        (const as OneRegisterInstruction).registerA != (value as OneRegisterInstruction).registerA
    ) throw PatchException("$what: default return is not 'const/4 vX, 0; return vX'")
    return ret - 1
}

private fun MutableMethod.locals(): Int {
    val impl = implementation ?: throw PatchException("$name has no implementation")
    val parameterRegisters = parameterTypes.sumOf { if (it.toString() == "J" || it.toString() == "D") 2 else 1 } +
        (if (isStatic(this)) 0 else 1)
    return impl.registerCount - parameterRegisters
}

@Suppress("unused")
val noteMusicDurationPatch = bytecodePatch(
    name = "Note music 60-second clip",
    description = "Notes music clip length: 60 s by default, 15 to 90 s or the full song in Settings, " +
        "and a length picker on the \"30\" circle of the Notes music sheet.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    extendWith(EXTENSION)

    execute {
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

        // --- Read everything first, change nothing until all matches hold -------------------

        val shape = readSheetShape(sheetType, method.instructions.toList()) { classDefBy(it) }
        val controller = readControllerShape(classDefBy(shape.controllerType), shape)

        val delegate = mutableClassDefBy(shape.delegateType)

        val enableMethod = delegate.methods.filter {
            it.name == controller.enableCheck.name && it.returnType == "Z" && it.parameterTypes.isEmpty()
        }.exactlyOne("delegate method ${controller.enableCheck.name}()Z")

        val clickMethod = delegate.methods.filter {
            it.returnType == "Z" && it.parameterTypes.isEmpty() &&
                it.strings().containsAll(PICKER_ANCHORS)
        }.exactlyOne("delegate duration-click method (strings $PICKER_ANCHORS)")

        val caseFieldRef = (enableMethod.instructions.first() as? ReferenceInstruction)?.reference as? FieldReference
            ?: throw PatchException("Delegate enable method does not start with a field read")
        if (caseFieldRef.definingClass != shape.delegateType || caseFieldRef.type != "I")
            throw PatchException("Delegate enable method reads $caseFieldRef, expected an int of ${shape.delegateType}")

        val enableAt = defaultReturnIndex(enableMethod, "Delegate enable method")
        val clickAt = defaultReturnIndex(clickMethod, "Delegate click method")
        val enableSwitch = (enableMethod.instructions.first() as OneRegisterInstruction).registerA
        val clickSwitch = (clickMethod.instructions.first() as OneRegisterInstruction).registerA
        val enableScratch = (enableMethod.getInstruction(enableAt) as OneRegisterInstruction).registerA
        val clickScratch = (clickMethod.getInstruction(clickAt) as OneRegisterInstruction).registerA
        if (enableSwitch == enableScratch || clickSwitch == clickScratch)
            throw PatchException("Delegate methods reuse the switch register as scratch")

        val clickFree = (0 until clickMethod.locals())
            .filter { it != clickSwitch && it != clickScratch }
        if (clickFree.size < 3)
            throw PatchException("Delegate click method has ${clickFree.size} free registers, need 3")
        val (rTrack, rLen, rCtx) = clickFree

        // --- 1. The cap: both 30 000 literals become the stored choice ----------------------

        val sites = method.instructions
            .filter { it.opcode in CONST_OPCODES }
            .filter { (it as NarrowLiteralInstruction).narrowLiteral == OLD_CAP_MS }
            .sortedByDescending { it.location.index }

        if (sites.isEmpty())
            throw PatchException("Notes music sheet: no $OLD_CAP_MS literal in onViewCreated")

        sites.forEach { instruction ->
            val index = instruction.location.index
            val register = (instruction as OneRegisterInstruction).registerA
            method.replaceInstruction(
                index,
                "invoke-static { }, $NOTE_MUSIC_DURATION->capMs()I",
            )
            method.addInstructions(index + 1, "move-result v$register")
        }

        // --- 2. The circle: enabled for the Notes sheet ---------------------------------------
        // The delegate answers "is the duration button enabled" per sheet; for the Notes sheet
        // the default answer is false, which dims the circle and ignores taps.

        enableMethod.addInstructionsWithLabels(
            enableAt,
            """
                const/16 v$enableScratch, ${shape.delegateCase}
                if-ne v$enableSwitch, v$enableScratch, :other
                const/4 v$enableScratch, 1
                return v$enableScratch
            """,
            ExternalLabel("other", enableMethod.getInstruction(enableAt)),
        )

        // --- 3. The tap: open the extension picker for the Notes sheet ------------------------

        val sheetField = "${shape.sheetType}->"
        clickMethod.addInstructionsWithLabels(
            clickAt,
            """
                const/16 v$clickScratch, ${shape.delegateCase}
                if-ne v$clickSwitch, v$clickScratch, :other
                iget-object v$clickScratch, p0, ${shape.delegateType}->${delegateHolder(delegate, shape)}:Ljava/lang/Object;
                check-cast v$clickScratch, ${shape.sheetType}
                iget-object v$rTrack, v$clickScratch, $sheetField${shape.trackField}:$AUDIO_OVERLAY_TRACK
                if-eqz v$rTrack, :handled
                iget-object v$rLen, v$rTrack, $AUDIO_OVERLAY_TRACK->${shape.assetField}:$MUSIC_ASSET_MODEL
                if-eqz v$rLen, :handled
                iget v$rLen, v$rLen, $MUSIC_ASSET_MODEL->${shape.lengthField}:I
                iget v$rTrack, v$rTrack, $AUDIO_OVERLAY_TRACK->${shape.durationField}:I
                invoke-virtual { v$clickScratch }, $FRAGMENT->requireContext()Landroid/content/Context;
                move-result-object v$rCtx
                invoke-static { v$rCtx, v$clickScratch, v$rTrack, v$rLen }, $NOTE_MUSIC_DURATION->showPicker(Landroid/content/Context;Ljava/lang/Object;II)V
                :handled
                const/4 v$clickScratch, 1
                return v$clickScratch
            """,
            ExternalLabel("other", clickMethod.getInstruction(clickAt)),
        )

        // --- 4. The apply step: the sheet takes the picked choice ----------------------------
        // Same steps as the stock picker's Done handler for the other sheets, minus the player
        // call (the Notes delegate logs "does not support modifying the duration" for it).

        mutableClassDefBy(shape.sheetType).apply {
            interfaces.add(HOST)
            addBridge(
                name = "notePick",
                parameters = listOf("I"),
                returnType = "V",
                registers = 7,
                smali = """
                    iget-object v0, p0, $sheetField${shape.trackField}:$AUDIO_OVERLAY_TRACK
                    if-eqz v0, :done
                    iget-object v1, v0, $AUDIO_OVERLAY_TRACK->${shape.assetField}:$MUSIC_ASSET_MODEL
                    if-eqz v1, :done
                    iget v1, v1, $MUSIC_ASSET_MODEL->${shape.lengthField}:I
                    invoke-static { p1, v1 }, $NOTE_MUSIC_DURATION->resolveMs(II)I
                    move-result v2
                    if-ltz v2, :done
                    iget v3, v0, $AUDIO_OVERLAY_TRACK->${shape.startField}:I
                    invoke-static { v3, v2, v1 }, $NOTE_MUSIC_DURATION->clampStartMs(III)I
                    move-result v3
                    iput v2, v0, $AUDIO_OVERLAY_TRACK->${shape.durationField}:I
                    iput v3, v0, $AUDIO_OVERLAY_TRACK->${shape.startField}:I
                    iget-object v4, p0, $sheetField${shape.controllerField}:${shape.controllerType}
                    if-eqz v4, :done
                    invoke-virtual { v4, v2 }, ${shape.controllerType}->${controller.setDuration}(I)V
                    iget-object v1, v0, $AUDIO_OVERLAY_TRACK->${shape.assetField}:$MUSIC_ASSET_MODEL
                    const/4 v2, 0
                    invoke-virtual { v4, v1, v3, v2 }, ${shape.controllerType}->${controller.rebind}(${MUSIC_ASSET_MODEL}IZ)V
                    const-string v1, "$DURATION_DONE_EVENT"
                    invoke-virtual { v4, v1 }, ${shape.controllerType}->${controller.finish}(Ljava/lang/String;)V
                    :done
                    return-void
                """,
            )
        }
    }
}

/** The delegate's field that holds the sheet: the Object field read right after the case switch. */
private fun delegateHolder(delegate: com.android.tools.smali.dexlib2.iface.ClassDef, shape: SheetShape): String {
    val holders = delegate.fields.filter { it.type == "Ljava/lang/Object;" }.map { it.name }
    return holders.exactlyOne("Object field holding the sheet in ${shape.delegateType}")
}
