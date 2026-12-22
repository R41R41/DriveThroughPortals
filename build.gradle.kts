plugins {
    // Applies the correct loom variant based on the Minecraft version
    id("dev.kikugie.loom-back-compat")
    id("maven-publish")
}

// DO NOT set group = ...!
version = "${sc.properties["mod.version"]}+${sc.current.version}"
base.archivesName = sc.properties["mod.id"]

val requiredJava: JavaVersion = when {
    sc.current.parsed >= "26.1" -> JavaVersion.VERSION_25
    else -> JavaVersion.VERSION_21
}

dependencies {
    minecraft("com.mojang:minecraft:${sc.current.version}")
    // Applies Mojang mappings on obfuscated versions; nothing on 26.1+
    loomx.applyMojangMappings()

    // `mod*` configurations are converted by loom-back-compat on 26.1+
    modImplementation("net.fabricmc:fabric-loader:${sc.properties["deps.fabric_loader"]}")
    modImplementation("net.fabricmc.fabric-api:fabric-api:${sc.properties["deps.fabric_api"]}")
    // Evidence runs with another mod loaded together: -PextraRuntimeJar=<path of a mod jar for this Minecraft version>
    providers.gradleProperty("extraRuntimeJar").orNull?.let { modLocalRuntime(files(it)) }
}

loom {
    splitEnvironmentSourceSets()

    mods {
        register("renderingportalmod") {
            sourceSet(sourceSets["main"])
            sourceSet(sourceSets["client"])
        }
    }

    runConfigs.all {
        runDirectory = rootProject.file("run")
        vmArg("-Xmx2G")
        // Development helpers (see docs/portal-api.md): -Pdev=true, -Pautotest=<script>, -Pquickplay=<world folder name>
        if (providers.gradleProperty("dev").isPresent) {
            vmArg("-Drenderingportal.dev=true")
            vmArg("-Drenderingportal.hidehud=true")
            // the server of 26.x rejects --width/--height (and --quickPlay), so these go to the client runs only
            if (environment == "client") programArgs("--width", "1280", "--height", "720")
        }
        providers.gradleProperty("autotest").orNull?.let { vmArg("-Drenderingportal.autotest=$it") }
        if (environment == "client") providers.gradleProperty("quickplay").orNull?.let { programArgs("--quickPlaySingleplayer", it) }
    }
}

java {
    withSourcesJar()
    targetCompatibility = requiredJava
    sourceCompatibility = requiredJava

    toolchain {
        languageVersion = JavaLanguageVersion.of(requiredJava.majorVersion)
    }
}

tasks {
    processResources {
        val props = mapOf(
            "id" to sc.properties["mod.id"],
            "name" to sc.properties["mod.name"],
            "version" to sc.properties["mod.version"],
            "minecraft" to sc.properties["mod.mc_compat"],
            "loader" to sc.properties["deps.fabric_loader"],
            "java" to requiredJava.majorVersion,
            "mixinJava" to "JAVA_${requiredJava.majorVersion}",
            "clientMixins" to sc.properties["mod.client_mixins"],
            "clientEntrypoint" to sc.properties["mod.client_entrypoint"],
        )
        props.forEach { (k, v) -> inputs.property(k, v) }

        filesMatching("fabric.mod.json") { expand(props) }
        filesMatching(listOf("*.mixin.json", "*.mixins.json")) { expand(props) }
    }

    withType<Jar> {
        val name = sc.properties["mod.id"]
        inputs.property("mod_id", name)
        from("../../LICENSE") { rename { "${it}_$name" } }
    }

    register<Copy>("buildAndCollect") {
        group = "build"
        description = "Builds mod jars and copies results to `build/libs/{mod version}/`"

        inputs.property("version", sc.properties["mod.version"])
        from(loomx.modJar.flatMap { it.archiveFile }, loomx.modSourcesJar.flatMap { it.archiveFile })
        into(rootProject.layout.buildDirectory.file("libs/${sc.properties["mod.version"]}"))
    }

    // Opt-in only: ./gradlew deployMod -PdeployDir=<mods folder>   (no machine-specific path is baked in)
    register<Copy>("deployMod") {
        group = "build"
        description = "Copies the built jar into -PdeployDir=<dir>"
        from(loomx.modJar.flatMap { it.archiveFile })
        into(providers.gradleProperty("deployDir").map { file(it) }.orElse(layout.buildDirectory.get().asFile.resolve("deploy-disabled")))
        onlyIf { providers.gradleProperty("deployDir").isPresent }
    }
}


// Unit tests for the portal math (no game needed): ./gradlew :1.21.11:test
dependencies {
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.4")
}

tasks.test {
    useJUnitPlatform()
}

// The portal view renderer (docs/portal-view-rendering.md) replaces the OpenGL-direct renderer.
// Per version, the sources that belong to the other version are left out of the client source set.
sourceSets.named("client") {
    if (sc.current.parsed >= "26.1") {
        java.exclude(
            "com/renderingportal/stub/**",
            "com/renderingportal/client/view/v121/**",
            "com/renderingportal/mixin/client/view121/**",
            // old OpenGL-direct renderer and its helpers
            "com/renderingportal/RenderingPortalModClient.java",
            "com/renderingportal/client/PortalClientCommands.java",
            "com/renderingportal/client/PortalDebugOverlay.java",
            "com/renderingportal/client/PortalRenderContext.java",
            "com/renderingportal/client/PortalWorldRenderer.java",
            "com/renderingportal/client/render/**",
            "com/renderingportal/client/compat/**",
            "com/renderingportal/mixin/client/CameraInvoker.java",
            "com/renderingportal/mixin/client/GlCommandEncoderScissorMixin.java",
            "com/renderingportal/mixin/client/WorldRendererAccessor.java",
            "com/renderingportal/mixin/client/WorldRendererArgsMixin.java",
        )
    } else {
        java.exclude(
            "com/renderingportal/stub/**",
            "com/renderingportal/client/view/v26/**",
            "com/renderingportal/mixin/client/view26/**",
            // old OpenGL-direct renderer and its helpers (replaced by the portal views)
            "com/renderingportal/RenderingPortalModClient.java",
            "com/renderingportal/client/PortalClientCommands.java",
            "com/renderingportal/client/PortalDebugOverlay.java",
            "com/renderingportal/client/PortalRenderContext.java",
            "com/renderingportal/client/PortalWorldRenderer.java",
            "com/renderingportal/client/render/**",
            "com/renderingportal/client/compat/**",
            "com/renderingportal/mixin/client/CameraInvoker.java",
            "com/renderingportal/mixin/client/GlCommandEncoderScissorMixin.java",
            "com/renderingportal/mixin/client/WorldRendererAccessor.java",
            "com/renderingportal/mixin/client/WorldRendererArgsMixin.java",
        )
    }
}

tasks.withType<JavaCompile>().configureEach { options.compilerArgs.addAll(listOf("-Xmaxerrs", "100000")) }
