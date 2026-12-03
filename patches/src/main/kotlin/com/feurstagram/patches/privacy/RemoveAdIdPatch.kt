package com.feurstagram.patches.privacy

import app.morphe.patcher.patch.resourcePatch
import app.morphe.util.asSequence
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import org.w3c.dom.Element

// What Instagram asks for to read the phone's advertising ID and to report which ads were seen or
// tapped. List and approach from HushGram's Remove the advertising ID
// (https://github.com/SysAdminDoc/HushGram, GPL-3.0), checked there on Instagram 449.
private val AD_PERMISSIONS = setOf(
    "com.google.android.gms.permission.AD_ID",
    "android.permission.ACCESS_ADSERVICES_AD_ID",
    "android.permission.ACCESS_ADSERVICES_ATTRIBUTION",
)

private val REQUEST_TAGS = listOf("uses-permission", "uses-permission-sdk-23")

/**
 * Google Play services hands an app that targets Android 13 or later a string of zeros in place
 * of the advertising ID unless its manifest asks for AD_ID, and Android's ad services refuse an
 * app without their permissions. Only the manifest changes. A permission that is not in this
 * build's manifest is skipped, so a build that dropped one still patches.
 */
@Suppress("unused")
val removeAdIdPatch = resourcePatch(
    name = "Remove the advertising ID",
    description = "Stops Instagram from reading your phone's advertising ID and from reporting ad " +
        "attribution, by taking their permissions out of the manifest. Instagram gets a string of " +
        "zeros instead. No switch: it applies when you patch.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    execute {
        document("AndroidManifest.xml").use { document ->
            val manifest = document.documentElement
            val requests = REQUEST_TAGS.flatMap { tag ->
                manifest.getElementsByTagName(tag).asSequence().map { it as Element }.toList()
            }
            requests
                .filter { it.getAttribute("android:name") in AD_PERMISSIONS }
                .forEach { it.parentNode.removeChild(it) }
        }
    }
}
