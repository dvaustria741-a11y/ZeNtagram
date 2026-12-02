rootProject.name = "feurstagram-patches"

pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        maven {
            name = "GitHubPackages"
            url = uri("https://maven.pkg.github.com/MorpheApp/registry")
            credentials {
                username = providers.gradleProperty("gpr.user").orNull ?: System.getenv("GITHUB_ACTOR")
                // GPR_TOKEN must be a PAT with read:packages scope for MorpheApp/registry.
                // github.token (GITHUB_TOKEN) only covers the current repo and cannot read
                // cross-org GitHub Packages; using it here causes "plugin not found".
                password = providers.gradleProperty("gpr.key").orNull
                    ?: System.getenv("GPR_TOKEN")
                    ?: System.getenv("GITHUB_TOKEN")
            }
        }
        maven { url = uri("https://jitpack.io") }
    }
}

plugins {
    id("app.morphe.patches") version "2.1.2"
}
