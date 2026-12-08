package com.feurstagram.patches

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.shared.Constants.EXTENSION
import com.feurstagram.patches.shared.Constants.EXTENSION_PACKAGE

// ── Anchors ───────────────────────────────────────────────────────────────────
//
// UNVERIFIED — class names below are placeholders.
// Run the androguard mirror script and replace every TODO_CLASS / TODO_METHOD
// with real obfuscated names before this patch will execute correctly.
//
// Three resolvers needed:
//   1. Request-builder method: assembles the POST body for /api/v1/notes/create_note/.
//      Anchored by the string "note_text" appearing as a constant in that method.
//
//   2. Creation-screen method: Activity/Fragment onViewCreated that inflates the notes
//      creation UI. Anchored by "note_customization" string in the same method.
//
//   3. (optional) If the dex already has "expire_at" near the builder, fingerprint it
//      directly — if absent, the field is injected fresh by resolver #1.

private const val ANCHOR_REQUEST  = "note_text"
private const val ANCHOR_SCREEN   = "note_customization"
private const val TODO_CLASS         = "TODO_CLASS"
private const val TODO_CLASS_SCREEN  = "TODO_CLASS_SCREEN"
private const val TODO_METHOD        = "TODO_METHOD"
private const val ON_VIEW_CREATED    = "onViewCreated"

private const val EXPIRY_OVERRIDE = "$EXTENSION_PACKAGE/NoteExpiryOverride;"

private fun com.android.tools.smali.dexlib2.iface.instruction.Instruction.string(): String? =
    ((this as? ReferenceInstruction)?.reference as? StringReference)?.string

@Suppress("unused")
val noteExpiryPatch = bytecodePatch(
    name = "Note Expiry",
    description = "Adds a custom duration picker (24h / 42h / 72h / No expiry) to the note " +
        "creation screen and injects expire_at into the create-note POST request. " +
        "UNVERIFIED: whether the server accepts expire_at at all; if it 400s, the field is " +
        "server-enforced. Document the raw response body when it fails.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    extendWith(EXTENSION)

    execute {

        // ── 1. Inject expire_at into the POST request builder ─────────────────
        //
        // Find the method that references "note_text" AND whose containing class
        // matches TODO_CLASS. Replace TODO_CLASS with the real obfuscated name from
        // the mirror script output.
        val builderOwners = mutableListOf<Pair<String, String>>()
        classDefForEach { cls ->
            if (!cls.type.contains(TODO_CLASS)) return@classDefForEach
            for (method in cls.methods) {
                val strings = method.implementation?.instructions
                    ?.mapNotNull { it.string() }?.toSet() ?: continue
                if (ANCHOR_REQUEST in strings) {
                    builderOwners += cls.type to method.name
                }
            }
        }

        // Guard: if TODO_CLASS was not replaced the filter returns nothing.
        // Replace TODO_CLASS in the constant above, then rebuild.
        if (builderOwners.isEmpty()) {
            throw PatchException(
                "NoteExpiryPatch request-builder: no match for TODO_CLASS + \"$ANCHOR_REQUEST\".\n" +
                "Run the androguard mirror script and replace TODO_CLASS / TODO_METHOD."
            )
        }
        if (builderOwners.size != 1) {
            throw PatchException(
                "NoteExpiryPatch request-builder: expected 1 method, found ${builderOwners.size}: " +
                builderOwners.take(5)
            )
        }

        val (builderType, builderMethodName) = builderOwners.single()
        if (builderMethodName != TODO_METHOD) {
            throw PatchException(
                "NoteExpiryPatch: found class $builderType but method is '$builderMethodName', " +
                "expected '$TODO_METHOD'. Update TODO_METHOD."
            )
        }

        val builderMethod = mutableClassDefBy(builderType).methods.single {
            it.name == builderMethodName &&
                it.implementation?.instructions?.mapNotNull { i -> i.string() }
                    ?.contains(ANCHOR_REQUEST) == true
        }
        val builderInsns = builderMethod.instructions.toList()

        // Find the instruction index of the "note_text" string constant, then
        // insert the expire_at injection immediately after it.
        // UNVERIFIED: insertIndex must be confirmed with the mirror script —
        // the offset +1 below assumes the FormBody.add call follows immediately.
        val noteTextIdx = builderInsns.indexOfFirst { it.string() == ANCHOR_REQUEST }
        if (noteTextIdx < 0) throw PatchException(
            "NoteExpiryPatch: \"$ANCHOR_REQUEST\" string not found in method instructions after class match."
        )
        // Insert after the invoke that uses "note_text" (skip 1 instruction for the add call itself).
        // TODO_BUILDER_REG: replace with the actual FormBody.Builder register from the mirror output.
        val insertIndex = noteTextIdx + 2 // conservative: after const-string + add call pair

        builderMethod.addInstructions(
            insertIndex,
            """
            # NoteExpiryOverride.getExpireAt() — 0 means omit the field.
            invoke-static {}, $EXPIRY_OVERRIDE->getExpireAt()J
            move-result-wide v0

            # if (expireAt == 0) skip
            const-wide/16 v2, 0x0
            cmp-long v4, v0, v2
            if-eqz v4, :skip_expiry

            invoke-static {v0, v1}, Ljava/lang/Long;->toString(J)Ljava/lang/String;
            move-result-object v5

            # TODO_BUILDER_REG: replace with the register holding FormBody.Builder
            # confirmed from mirror output at insertIndex.
            const-string v6, "expire_at"
            invoke-virtual {TODO_BUILDER_REG, v6, v5}, Lokhttp3/FormBody${'$'}Builder;->add(Ljava/lang/String;Ljava/lang/String;)Lokhttp3/FormBody${'$'}Builder;

            :skip_expiry
            nop
            """
        )

        // ── 2. Inject the duration picker button into the creation screen ──────
        //
        // Find the onViewCreated of the note creation screen (anchored by "note_customization").
        // Replace TODO_CLASS_SCREEN with the real obfuscated class from the mirror output.
        val screenOwners = mutableListOf<String>()
        classDefForEach { cls ->
            if (!cls.type.contains(TODO_CLASS_SCREEN)) return@classDefForEach
            for (method in cls.methods) {
                if (method.name != ON_VIEW_CREATED) continue
                val strings = method.implementation?.instructions
                    ?.mapNotNull { it.string() }?.toSet() ?: continue
                if (ANCHOR_SCREEN in strings) screenOwners += cls.type
            }
        }

        if (screenOwners.isEmpty()) {
            throw PatchException(
                "NoteExpiryPatch creation-screen: no match for TODO_CLASS_SCREEN + \"$ANCHOR_SCREEN\".\n" +
                "Run the androguard mirror script and replace TODO_CLASS_SCREEN."
            )
        }
        if (screenOwners.size != 1) {
            throw PatchException(
                "NoteExpiryPatch creation-screen: expected 1 class, found ${screenOwners.size}: " +
                screenOwners.take(5)
            )
        }

        val screenMethod = mutableClassDefBy(screenOwners.single()).methods.single {
            it.name == ON_VIEW_CREATED &&
                it.implementation?.instructions?.mapNotNull { i -> i.string() }
                    ?.contains(ANCHOR_SCREEN) == true
        }

        // p1 is the fragment's root view (same pattern as NoteStyleButtonsPatch).
        // NoteExpiryOverride.injectDurationButton receives the Activity context (p0)
        // and the button container view.
        // TODO_PARENT_VIEW_REG: replace with the register holding the button container
        // ViewGroup from the mirror output.
        screenMethod.addInstructions(
            0,
            """
            # injectDurationButton(context, parentView)
            # TODO_PARENT_VIEW_REG: replace with the register of the ViewGroup
            # that holds the font + palette buttons, from mirror output.
            invoke-static {p0, TODO_PARENT_VIEW_REG}, $EXPIRY_OVERRIDE->injectDurationButton(Landroid/content/Context;Landroid/view/ViewGroup;)V
            """
        )
    }
}
