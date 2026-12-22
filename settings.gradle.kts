pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
        maven("https://maven.fabricmc.net/")
        maven("https://maven.kikugie.dev/releases") { name = "KikuGie Releases" }
        maven("https://maven.kikugie.dev/snapshots") { name = "KikuGie Snapshots" }
    }
}

plugins {
    id("dev.kikugie.stonecutter") version "0.10.1"
    // Picks the loom variant per Minecraft version (remap loom for obfuscated versions, no-remap loom for 26.1+)
    id("dev.kikugie.loom-back-compat") version "0.4.4"
}

stonecutter {
    create(rootProject) {
        versions("1.21.11", "26.4.1")
        vcsVersion = "1.21.11"
    }
}

rootProject.name = "RenderingPortalMod"
