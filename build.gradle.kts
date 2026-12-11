import org.gradle.api.tasks.bundling.AbstractArchiveTask

plugins {
    java
    id("com.chaoswarehq.pzcore-sdk") version "0.5.1"
    id("com.diffplug.spotless") version "8.12.0"
}

spotless {
    java {
        target("src/main/java/**/*.java", "src/test/java/**/*.java")
        palantirJavaFormat("2.103.0")
        removeUnusedImports()
        trimTrailingWhitespace()
        endWithNewline()
    }
    kotlinGradle {
        ktlint("1.8.0")
        trimTrailingWhitespace()
        endWithNewline()
    }
}

group = "com.example"
version = "0.1.0"

repositories {
    mavenCentral()
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

// Harvest zombie.jar stubs from the local game install (auto-detected, or point
// -PpzGameDir / PZ_GAME_DIR at it). The plugin compiles against the generated jar.
val pzGameDir =
    providers
        .gradleProperty("pzGameDir")
        .orElse(providers.environmentVariable("PZ_GAME_DIR"))

pzSdk {
    gameDir.set(pzGameDir)
}

// Game launch configuration lives in the pzcore-sdk plugin (prepareRunDir and
// runGame tasks); this project only declares which mods to install into the
// isolated dev cache. Defaults: agentJar=~/Zomboid/PzCore/pz-agent.jar,
// hotReload on with classes dir build/classes/java/main,
// cacheDir=<project>/Zomboid, 1280x720. Override here or via -PpzAgentJar,
// -PpzHotReload (empty disables), -PpzWidth, -PpzHeight, -PpzWorkshopIds=111,222.
pzGame {
    mods.set(listOf(file("mod"), file("../PzCore/mod")))
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 25
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all"))
}

tasks.withType<AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

val modsRoot =
    providers
        .gradleProperty("pzModsDir")
        .map { file(it) }
        .orElse(providers.provider { File(System.getProperty("user.home"), "Zomboid/mods") })

val modId =
    providers
        .fileContents(layout.projectDirectory.file("mod/common/mod.info"))
        .asText
        .map { text ->
            text
                .lineSequence()
                .firstOrNull { it.trim().startsWith("id=") }
                ?.substringAfter('=')
                ?.trim() ?: error("mod/common/mod.info has no id=")
        }

tasks.register<Sync>("deployMod") {
    group = "pzcore"
    description = "Copies the mod metadata and the built jar to the game mod store."
    from("mod")
    from(tasks.jar) { into("common/media/java") }
    into(modsRoot.zip(modId) { root, id -> root.resolve(id) })
}
