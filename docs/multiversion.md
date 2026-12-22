# Multiversion build (Stonecutter)

- Versions: 1.21.11 (remap loom, Mojang mappings, Java 21) and 26.4.1 (no-remap fabric-loom, Java 25).
- Run Gradle with JDK 25 (Stonecutter 0.10 requires it): `./gradlew :1.21.11:build :26.4.1:build`, then `./gradlew --stop`.
- Per-version values: `stonecutter.properties.toml`. Renames: `stonecutter.gradle.kts`. Small API differences: `compat/Compat.java` and `//? if` conditions.
- Neither version compiles the old OpenGL-direct renderer, and each leaves out the view code of the other one (see the exclude lists in `build.gradle.kts`).
- Optional copy of the jar: `./gradlew :1.21.11:deployMod -PdeployDir=<mods folder>`.
