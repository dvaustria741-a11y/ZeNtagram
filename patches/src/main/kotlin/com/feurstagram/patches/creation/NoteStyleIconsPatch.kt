package com.feurstagram.patches.creation

import app.morphe.patcher.patch.resourcePatch
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM

// Optional artwork for the text color button. Files that are present in the patch jar
// are copied to the same path under the APK's assets. Without them the buttons draw their glyphs.
private val ICONS = listOf("feurstagram/note_text_color.png")

@Suppress("unused")
val noteStyleIconsPatch = resourcePatch(
    name = "Note text color icon",
    description = "Copies the optional icon file of the Notes text color button.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    execute {
        for (path in ICONS) {
            val bytes = object {}.javaClass.classLoader.getResourceAsStream(path)?.use { it.readBytes() } ?: continue
            val target = get("assets/$path")
            target.parentFile.mkdirs()
            target.writeBytes(bytes)
        }
    }
}
