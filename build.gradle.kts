import org.gradle.api.tasks.bundling.AbstractArchiveTask

plugins {
    java
    id("com.chaoswarehq.pz-sdk") version "0.2.0"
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

tasks.register<Exec>("runGame") {
    group = "pzcore"
    description = "Compiles, deploys and runs Project Zomboid windowed with hot reload."
    dependsOn("deployMod")
    commandLine("powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", "tools/run-game.ps1")
    val hotReload =
        providers
            .gradleProperty("pzHotReload")
            .getOrElse(
                layout.buildDirectory
                    .dir("classes/java/main")
                    .get()
                    .asFile.absolutePath,
            )
    args("-HotReload", hotReload)
}
