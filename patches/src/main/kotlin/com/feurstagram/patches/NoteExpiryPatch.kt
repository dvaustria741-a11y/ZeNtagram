package com.feurstagram.patches

import app.revanced.patcher.data.BytecodeContext
import app.revanced.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.revanced.patcher.extensions.InstructionExtensions.getInstruction
import app.revanced.patcher.fingerprint.MethodFingerprint
import app.revanced.patcher.patch.BytecodePatch
import app.revanced.patcher.patch.PatchException
import app.revanced.patcher.patch.annotation.Patch
import app.revanced.patcher.util.smali.ExternalLabel
import com.feurstagram.extension.NoteExpiryOverride

// ── Fingerprints ─────────────────────────────────────────────────────────────
//
// UNVERIFIED — class names and method descriptors below are placeholders.
// Run note_expiry_mirror.py against base.apk and replace every TODO_CLASS /
// TODO_METHOD with real obfuscated names before building.
//
// Three resolvers are needed:
//   1. NoteCreateRequestBuilderFingerprint — the method that assembles the
//      POST body / FormBody for /api/v1/notes/create_note/.  Fingerprinted by
//      the string "note_text" appearing as a constant in that method.
//
//   2. NoteCreationScreenFingerprint — the Activity/Fragment that inflates
//      the note creation UI (anchored by the hint string "drop some lyrics"
//      or its resource equivalent).  Used to inject the duration picker button.
//
//   3. NoteExpiryFieldFingerprint — optional: if the dex already contains
//      "expire_at" or "ttl" near the request builder, fingerprint it directly.
//      If absent, the field is injected fresh by resolver #1.

object NoteCreateRequestBuilderFingerprint : MethodFingerprint(
    // Anchor: the method references the string "note_text" when building POST params.
    // Replace TODO_CLASS / TODO_METHOD after running the mirror script.
    strings = listOf("note_text"),
    customFingerprint = { methodDef, _ ->
        // Must also reference a string consistent with the notes endpoint.
        // Tighten this once you have real class names from androguard.
        methodDef.definingClass.contains("TODO_CLASS") &&
        methodDef.name == "TODO_METHOD"
    }
)

object NoteCreationScreenFingerprint : MethodFingerprint(
    // Anchor: onCreate / onViewCreated of the note creation screen.
    strings = listOf("note_customization"),
    customFingerprint = { methodDef, _ ->
        methodDef.definingClass.contains("TODO_CLASS_SCREEN") &&
        (methodDef.name == "onCreate" || methodDef.name == "onViewCreated")
    }
)

// ── Patch ─────────────────────────────────────────────────────────────────────

@Patch(
    name = "Note Expiry",
    description = "Adds a custom duration picker (24h / 42h / 72h / No expiry) to the note creation screen and injects expire_at into the create-note POST request.",
    dependencies = [],
    use = true
)
class NoteExpiryPatch : BytecodePatch(
    fingerprints = setOf(
        NoteCreateRequestBuilderFingerprint,
        NoteCreationScreenFingerprint,
    )
) {
    override fun execute(context: BytecodeContext) {

        // ── 1. Inject expire_at into the POST request builder ─────────────────
        val builderResult = NoteCreateRequestBuilderFingerprint.result
            ?: throw PatchException(
                "NoteCreateRequestBuilderFingerprint: no match. " +
                "Re-run note_expiry_mirror.py and update TODO_CLASS / TODO_METHOD."
            )

        val builderMethod = builderResult.mutableMethod

        // Find the index of the last instruction that adds a param to the
        // FormBody / request body — look for the iput or invoke that writes
        // "note_text". We insert our expire_at field immediately after.
        //
        // UNVERIFIED: insertIndex must be confirmed with the mirror script.
        // The value 0 below is a placeholder — replace with the real index.
        val insertIndex = builderResult.scanResult.stringsScanResult!!
            .matches
            .first()
            .index
            .let { it + 1 } // insert after the note_text param write

        builderMethod.addInstructionsWithLabels(
            insertIndex,
            """
            # Load the user-selected expiry as a unix timestamp (seconds).
            # NoteExpiryOverride.getExpireAt() returns:
            #   - 0L  → omit the field (server default = 24h)
            #   - >0L → pass as expire_at param
            invoke-static {}, Lcom/feurstagram/extension/NoteExpiryOverride;->getExpireAt()J
            move-result-wide v0

            # If 0, skip — don't send the field, let the server default apply.
            const-wide/16 v2, 0x0
            cmp-long v4, v0, v2
            if-eqz v4, :skip_expiry

            # Convert to String for FormBody.add("expire_at", value)
            invoke-static {v0, v1}, Ljava/lang/Long;->toString(J)Ljava/lang/String;
            move-result-object v5

            # TODO_BUILDER_REG: replace with the actual FormBody.Builder register
            # found at the insertIndex in the mirror output.
            # Pattern: invoke-virtual {vBUILDER, "expire_at", v5},
            #          Lokhttp3/FormBody${'$'}Builder;->add(Ljava/lang/String;Ljava/lang/String;)Lokhttp3/FormBody${'$'}Builder;
            const-string v6, "expire_at"
            invoke-virtual {TODO_BUILDER_REG, v6, v5}, Lokhttp3/FormBody${'$'}Builder;->add(Ljava/lang/String;Ljava/lang/String;)Lokhttp3/FormBody${'$'}Builder;

            :skip_expiry
            nop
            """,
            ExternalLabel("skip_expiry", builderMethod.getInstruction(insertIndex))
        )

        // ── 2. Inject the duration picker button into the creation screen ──────
        val screenResult = NoteCreationScreenFingerprint.result
            ?: throw PatchException(
                "NoteCreationScreenFingerprint: no match. " +
                "Re-run note_expiry_mirror.py and update TODO_CLASS_SCREEN."
            )

        val screenMethod = screenResult.mutableMethod

        // Find where the font (A) and palette buttons are added to their
        // parent ViewGroup, and insert our button injection call right after.
        //
        // NoteStyleButtonsPatch already located the font button container.
        // Reuse that anchor: search for the same string used there
        // ("note_font" resource reference) in this method's instructions.
        //
        // UNVERIFIED: buttonContainerIndex must be confirmed from mirror output.
        val buttonContainerIndex = screenResult.scanResult.stringsScanResult
            ?.matches
            ?.firstOrNull()
            ?.index
            ?.let { it + 2 } // after the existing button setup
            ?: throw PatchException(
                "NoteCreationScreenFingerprint: could not locate button container anchor. " +
                "Check that 'note_customization' string is referenced in onCreate/onViewCreated."
            )

        screenMethod.addInstructionsWithLabels(
            buttonContainerIndex,
            """
            # Retrieve the Activity/Fragment context (p0 = this).
            # Call NoteExpiryOverride.injectDurationButton(context, parentView)
            # which inflates and attaches the ⏱ button at runtime.
            #
            # TODO_PARENT_VIEW_REG: replace with the register holding the
            # ViewGroup that contains the font + palette buttons, confirmed
            # from mirror output at buttonContainerIndex.
            invoke-static {p0, TODO_PARENT_VIEW_REG}, Lcom/feurstagram/extension/NoteExpiryOverride;->injectDurationButton(Landroid/content/Context;Landroid/view/ViewGroup;)V
            """,
        )
    }
}
