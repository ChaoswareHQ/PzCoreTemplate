import org.gradle.api.tasks.bundling.AbstractArchiveTask
import org.gradle.jvm.toolchain.JavaToolchainService
import java.nio.file.FileSystems
import java.nio.file.StandardWatchEventKinds
import java.nio.file.WatchKey
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.ToolProvider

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

// --- runGame helpers (all Gradle-native; no external scripts) ---

fun resolveGameDir(): File {
    val configured = pzGameDir.getOrElse("")
    if (configured.isNotBlank()) {
        return file(configured)
    }
    try {
        val out =
            ProcessBuilder("reg", "query", "HKCU\\Software\\Valve\\Steam", "/v", "SteamPath")
                .redirectErrorStream(true)
                .start()
                .inputStream
                .bufferedReader()
                .readText()
        val steamPath =
            Regex("""SteamPath\s+REG_SZ\s+(.+)""")
                .find(out)
                ?.groupValues
                ?.get(1)
                ?.trim()
        if (!steamPath.isNullOrBlank()) {
            return File(steamPath, "steamapps/common/ProjectZomboid")
        }
    } catch (e: Exception) {
        // fall through to the error below
    }
    error("Project Zomboid not found. Pass -PpzGameDir=<path> or set PZ_GAME_DIR.")
}

fun jsonArrayBlock(
    text: String,
    key: String,
): String = Regex("\"$key\"\\s*:\\s*\\[(.*?)]", RegexOption.DOT_MATCHES_ALL).find(text)?.groupValues?.get(1) ?: ""

fun jsonStrings(block: String): List<String> {
    val out = mutableListOf<String>()
    val sb = StringBuilder()
    var inString = false
    var escaped = false
    for (ch in block) {
        if (inString) {
            when {
                escaped -> {
                    sb.append(ch)
                    escaped = false
                }

                ch == '\\' -> {
                    escaped = true
                }

                ch == '"' -> {
                    out += sb.toString()
                    sb.clear()
                    inString = false
                }

                else -> {
                    sb.append(ch)
                }
            }
        } else if (ch == '"') {
            inString = true
        }
    }
    return out
}

fun findJavac(): File? {
    val javaHome = providers.environmentVariable("JAVA_HOME").orNull
    if (!javaHome.isNullOrBlank()) {
        val candidate = File(javaHome, "bin/javac.exe")
        if (candidate.isFile) {
            return candidate
        }
    }
    try {
        val out =
            ProcessBuilder("where", "javac")
                .redirectErrorStream(true)
                .start()
                .inputStream
                .bufferedReader()
                .readText()
        val first = out.lineSequence().firstOrNull { it.isNotBlank() }?.trim()
        if (!first.isNullOrBlank() && File(first).isFile) {
            return File(first)
        }
    } catch (e: Exception) {
        // fall through to the toolchain lookup
    }
    return try {
        extensions
            .getByType(JavaToolchainService::class.java)
            .launcherFor { languageVersion.set(JavaLanguageVersion.of(25)) }
            .get()
            .metadata
            .installationPath
            .asFile
            .resolve("bin/javac.exe")
            .takeIf { it.isFile }
    } catch (e: Exception) {
        null
    }
}

tasks.register<JavaExec>("runGame") {
    group = "pzcore"
    description = "Compiles, deploys and runs Project Zomboid windowed with hot reload."
    dependsOn("deployMod")
    notCompatibleWithConfigurationCache("Starts the game as a long-lived external process with a compile-on-save watcher thread.")

    val stopWatcher = AtomicBoolean(false)
    var watcherThread: Thread? = null

    doFirst {
        val gameDir = resolveGameDir()
        val configFile = gameDir.resolve("ProjectZomboid64.json")
        check(configFile.isFile) { "Project Zomboid not found. Pass -PpzGameDir=<path> or set PZ_GAME_DIR." }
        val configText = configFile.readText()
        val vmArgs = jsonStrings(jsonArrayBlock(configText, "vmArgs"))
        val agentJar = vmArgs.firstOrNull { it.startsWith("-javaagent:") }?.removePrefix("-javaagent:")
        check(agentJar != null && File(agentJar).isFile) {
            "The PzCore agent is not installed. Run the PzCore setup first (tools\\setup.ps1 in the PzCore repository), then run this again."
        }
        println("agent: $agentJar")

        val hotReloadProp = providers.gradleProperty("pzHotReload")
        val hotReloadDir: File? =
            if (hotReloadProp.isPresent) {
                hotReloadProp.get().takeIf { it.isNotBlank() }?.let { file(it) }
            } else {
                layout.buildDirectory
                    .dir("classes/java/main")
                    .get()
                    .asFile
            }

        // Prepare the isolated run cache (options.ini, mods, default.txt, reset sentinel).
        val runDir =
            layout.buildDirectory
                .dir("pz-run")
                .get()
                .asFile
        runDir.mkdirs()
        val userHome = File(System.getProperty("user.home"))
        val userOptions = File(userHome, "Zomboid/options.ini")
        val optionLines =
            if (userOptions.isFile) {
                userOptions.readLines().toMutableList()
            } else {
                mutableListOf("version=8")
            }

        fun setOption(
            key: String,
            value: String,
        ) {
            val idx = optionLines.indexOfFirst { it.substringBefore('=').trim() == key }
            if (idx >= 0) {
                optionLines[idx] = "$key=$value"
            } else {
                optionLines += "$key=$value"
            }
        }
        setOption("fullScreen", "false")
        setOption("borderless", "false")
        setOption("width", providers.gradleProperty("pzWidth").getOrElse("1280"))
        setOption("height", providers.gradleProperty("pzHeight").getOrElse("720"))
        File(runDir, "options.ini").writeText(optionLines.joinToString("\n") + "\n")

        val modsDir = File(runDir, "mods")
        modsDir.mkdirs()
        val enabled = mutableListOf<String>()

        fun installMod(source: File) {
            if (!source.exists()) {
                return
            }
            val info = source.walkTopDown().firstOrNull { it.isFile && it.name == "mod.info" } ?: return
            val id =
                info
                    .readLines()
                    .firstOrNull { Regex("^\\s*id\\s*=").containsMatchIn(it) }
                    ?.substringAfter('=')
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: return
            val parent = info.parentFile
            val modRoot =
                if (parent.name == "common" || Regex("""\d+(\.\d+)+""").matches(parent.name)) {
                    parent.parentFile
                } else {
                    parent
                }
            val target = File(modsDir, id)
            target.deleteRecursively()
            target.mkdirs()
            modRoot.listFiles()?.forEach { it.copyRecursively(target.resolve(it.name), overwrite = true) }
            if (!enabled.contains(id)) {
                enabled += id
            }
            println("mod: $id")
        }
        installMod(projectDir.resolve("mod"))
        val framework = File(userHome, "Zomboid/mods/PzCore")
        installMod(if (framework.exists()) framework else projectDir.resolve("../PzCore/mod").canonicalFile)

        val listText =
            buildString {
                append("VERSION = 1,\n\nmods\n{\n")
                enabled.forEach { append("    mod = $it,\n") }
                append("}\n\nmaps\n{\n}\n")
            }
        File(modsDir, "default.txt").writeText(listText)

        // The game wipes default.txt on first launch in a fresh cache dir unless the
        // release sentinel exists; seed it so the mods above survive the first launch.
        val userModsDir = File(userHome, "Zomboid/mods")
        val sentinels =
            userModsDir.listFiles { f -> f.isFile && f.name.startsWith("reset-mods-") && f.name.endsWith(".txt") }
        if (!sentinels.isNullOrEmpty()) {
            sentinels.forEach { it.copyTo(File(modsDir, it.name), overwrite = true) }
        } else {
            File(modsDir, "reset-mods-42_00.txt")
                .writeText("If this file does not exist, default.txt will be reset to empty (no mods active).")
        }
        println("run dir: $runDir")

        // Compile-on-save watcher: IDE auto-make does not fire while the game runs,
        // and a Gradle-session build would queue behind this task, so edited sources
        // are recompiled here with the in-process javac (no JVM spawn per save).
        // A failed compile keeps the previous classes and is retried on the next poll.
        if (hotReloadDir != null) {
            val javac = findJavac()
            val inProcess = ToolProvider.getSystemJavaCompiler() != null
            val stubJar = pzSdk.outputJar.get().asFile
            val srcDir = projectDir.resolve("src/main/java")
            if ((inProcess || javac != null) && stubJar.isFile && srcDir.isDirectory) {
                fun snapshot(): Map<String, String> =
                    srcDir
                        .walkTopDown()
                        .filter { it.isFile && it.extension == "java" }
                        .associate { it.absolutePath to "${it.lastModified()}:${it.length()}" }

                fun compileChanged(files: List<String>): Boolean {
                    val options =
                        listOf(
                            "-cp",
                            "${stubJar.absolutePath};${hotReloadDir.absolutePath}",
                            "-d",
                            hotReloadDir.absolutePath,
                            "-sourcepath",
                            srcDir.absolutePath,
                            "-encoding",
                            "UTF-8",
                        )
                    val compiler = ToolProvider.getSystemJavaCompiler()
                    if (compiler != null) {
                        val diagnostics = DiagnosticCollector<JavaFileObject>()
                        val fileManager = compiler.getStandardFileManager(diagnostics, null, null)
                        return try {
                            val units = fileManager.getJavaFileObjectsFromStrings(files)
                            val task = compiler.getTask(null, fileManager, diagnostics, options, null, units)
                            val ok = task.call()
                            diagnostics.diagnostics.forEach { println(it) }
                            ok
                        } finally {
                            fileManager.close()
                        }
                    }
                    val args = options + files
                    return ProcessBuilder(listOf(javac!!.absolutePath) + args).inheritIO().start().waitFor() == 0
                }
                watcherThread =
                    Thread({
                        val watchService = FileSystems.getDefault().newWatchService()

                        fun registerAllDirs() {
                            srcDir
                                .walkTopDown()
                                .filter { it.isDirectory }
                                .forEach {
                                    it
                                        .toPath()
                                        .register(
                                            watchService,
                                            StandardWatchEventKinds.ENTRY_CREATE,
                                            StandardWatchEventKinds.ENTRY_MODIFY,
                                        )
                                }
                        }
                        registerAllDirs()
                        var applied = snapshot()
                        try {
                            while (!stopWatcher.get()) {
                                val firstKey =
                                    try {
                                        watchService.take()
                                    } catch (e: InterruptedException) {
                                        break
                                    }
                                var key: WatchKey? = firstKey
                                while (key != null) {
                                    key.pollEvents()
                                    key.reset()
                                    key =
                                        try {
                                            watchService.poll(40, TimeUnit.MILLISECONDS)
                                        } catch (e: InterruptedException) {
                                            break
                                        }
                                }
                                registerAllDirs()
                                val current = snapshot()
                                if (current == applied) {
                                    continue
                                }
                                val deleted = applied.keys.any { it !in current }
                                val targets =
                                    if (deleted) {
                                        current.keys.toList()
                                    } else {
                                        current.filter { (path, sig) -> applied[path] != sig }.keys.toList()
                                    }
                                if (targets.isEmpty()) {
                                    applied = current
                                    continue
                                }
                                println("[hot-reload watcher] compiling ${targets.size} changed source(s)...")
                                var ok = false
                                for (attempt in 1..3) {
                                    ok = compileChanged(targets)
                                    if (ok) {
                                        break
                                    }
                                    println("[hot-reload watcher] compile failed (attempt $attempt) - retrying...")
                                    try {
                                        Thread.sleep(200)
                                    } catch (e: InterruptedException) {
                                        break
                                    }
                                }
                                println("[hot-reload watcher] javac exit=${if (ok) 0 else 1}")
                                if (ok) {
                                    applied = snapshot()
                                } else {
                                    println("[hot-reload watcher] compile FAILED - keeping previous classes, fix the error and save again")
                                }
                            }
                        } finally {
                            watchService.close()
                        }
                    })
                        .apply {
                            isDaemon = true
                            name = "pzcore-hot-reload-watcher"
                            start()
                        }
                println("hot reload watcher: watching $srcDir (in-process javac: $inProcess, javac exe: $javac)")
            } else {
                println("hot reload watcher: no javac available - rebuild manually (Ctrl+F9) after edits")
            }
        }

        val classpathEntries = jsonStrings(jsonArrayBlock(configText, "classpath"))
        (this as JavaExec).apply {
            classpath = files(classpathEntries.map { File(gameDir, it) })
            mainClass.set(
                Regex(""""mainClass"\s*:\s*"([^"]+)"""")
                    .find(configText)
                    ?.groupValues
                    ?.get(1)
                    ?.replace('/', '.'),
            )
            jvmArgs = vmArgs.toMutableList().apply { if (hotReloadDir != null) add("-Dpzcore.hotReload=${hotReloadDir.absolutePath}") }
            args = listOf("-cachedir=${runDir.absolutePath}")
            workingDir = gameDir
        }
    }

    doLast {
        stopWatcher.set(true)
        watcherThread?.interrupt()
    }
}
