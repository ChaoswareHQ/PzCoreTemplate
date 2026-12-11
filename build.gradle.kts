import org.gradle.api.tasks.bundling.AbstractArchiveTask

plugins {
    java
    id("com.chaoswarehq.pz-stub") version "0.1.1"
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

pzStub {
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

val deployMod =
    tasks.register<Copy>("deployMod") {
        group = "pzcore"
        description = "Copies the mod jar to the PzCore mods directory."

        from(tasks.jar)
        into(
            providers
                .gradleProperty("pzModsDir")
                .map { file(it) }
                .getOrElse(File(System.getProperty("user.home"), "Zomboid/PzCore/mods")),
        )
    }
