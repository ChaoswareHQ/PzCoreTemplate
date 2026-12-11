# PzCoreTemplate

## Setup
```powershell
git clone https://github.com/ChaoswareHQ/PzCoreTemplate.git
```

The `com.chaoswarehq.pzcore-sdk` plugin resolves from the
[Gradle Plugin Portal](https://plugins.gradle.org/plugin/com.chaoswarehq.pzcore-sdk).

Then build (the `generateZombieStubs` task runs before compilation):

```powershell
./gradlew generateZombieStubs   # harvests build/generated/pzcore-stubs/zombie.jar
./gradlew jar                    # build the mod
```

The game install is auto-detected (Steam/GOG); override with `-Ppzcore.gameDir=<path>` (legacy `-PpzGameDir` also works) or the
`PZ_GAME_DIR` environment variable. This template only needs the stub jar to compile — the
PzCore agent runs in the game separately and is not part of the mod build.

Before publishing your mod, rename the placeholder `com.example` group and the
`com.example.pz` package to your own mod id.

## Writing a hook

Add a `public static void` method to your mod. The agent discovers it by name and patches the game
for you - no annotations, manifest entries, or target strings.

```java
public static void onExitRenderBackground(MainScreenState self) {
    TextManager.instance.DrawString(UIFont.Medium, 0.0, 0.0, "Hello from PzCore!", 1.0, 1.0, 1.0, 1.0);
}
```

The agent reads the method name and its first parameter:

- `onEnter` runs at method entry; `onExit` runs before every return and on an uncaught exception.
- `RenderBackground` names the target method `renderBackground` (the suffix is decapitalized, with
  the literal suffix as a fallback).
- The first parameter must be the game class (`MainScreenState`); the remaining parameters mirror
  the target method 1:1.
- `onExit(MainScreenState self)` with no suffix hooks `MainScreenState.exit()`.
- Static game methods use the same shape without the instance parameter, for example
  `onEnterUpdate(int tick)`; the agent resolves the owning class from the game API index when
  exactly one static `update(int)` exists.

Build the mod with `./gradlew jar`, then run `./gradlew deployMod` to copy the mod metadata
(`mod\`) and the built jar into `%USERPROFILE%\Zomboid\mods\<mod id>\`.

## Running

`./gradlew runGame` (or `.run\Run Game` in IntelliJ, `runGame` in VS Code) compiles the mod
and starts the game windowed at 1280x720 with an isolated, project-local cache under
`Zomboid\` — dev runs never touch the real game install or your `~/Zomboid` saves.
It requires the **PzCore SDK** agent (the GitHub/dev build with hot reload, shipped
inside the PzCore SDK package together with `tools\setup.ps1`) to be installed in the
game launcher config first; the `runGame` task refuses to start otherwise. The
end-user **PzCore** agent published on Workshop intentionally has no
hot reload. Workshop mods are declared in a nested block in `pzCore { … }`
(`workshop { mod("Some Mod", "111222333") }`, or one-off with `-PpzWorkshopIds=111,222`) and
installed by Gradle into the dev cache (`Zomboid\mods\<mod id>\`, listed readably in
`Zomboid\mods\pzcore-modlist.txt`). Missing workshop content is downloaded first — via
SteamCMD using its cached login for an account that owns Project Zomboid (no subscription
needed; log SteamCMD in once interactively), falling back to the Steam client. Run
`./gradlew prepareRunDir` to install mods (downloads included) without launching the game.

Ignore `AngelCodeFont failed to load page 0 texture` errors for `mainfont_0.png`,
`mainfont2_0.png`, and `zomboidDialogue.bmfc_0.png` in the output: they come from the
vanilla 42.x install (those BMFont page textures are absent or misnamed in the game
files — e.g. `zomboidDialogue.fnt` points at `zomboidDialogue.bmfc_0.png` while the
shipped file is `zomboidDialogue_0.png`), they also appear on an unmodded Steam
launch, and the game boots past them.

After the first launch the loop is: edit, then save (Ctrl+S) — `runGame` starts a
plain-`javac` watcher thread (no Gradle/IDE build involved, so it also works while the
game runs from `.run`) that recompiles edited sources into the classes dir
(`build\classes\java\main` by default, `-PpzHotReload=<dir>` to change it, empty to
disable), and with an agent build containing hot reload installed the agent swaps hook
bodies live when those class files change. New or removed hooks and signature changes
still need a restart (`runGame` rebuilds and redeploys the jar first). If the startup
output has no `hot reload: watching ...` line, the installed agent predates hot reload:
rebuild it in the PzCore repo and re-run its `tools\setup.ps1`, then relaunch. A hook
that throws, or a reload that fails, is logged by the agent and swallowed — the game
keeps running the previous code instead of crashing or half-updating.

Hook methods are patches: the agent calls them through injected bytecode, and no Java
code references them. Discovery requires **both** conditions: the name must be
`onEnter*`/`onExit*` (prefix = phase, suffix = target method), and the method must be
`public` — either `static`, or an instance method on a class with a public no-arg
constructor (the agent creates one instance per hook class; instance patches only run
in hot-reload mode and are skipped with a log line in direct mode). The template ships
`.idea/misc.xml` registering those name patterns as IntelliJ entry points, so patches
need no `@SuppressWarnings` annotation to avoid "never used" warnings. In other IDEs,
mark `onEnter*`/`onExit*` methods as entry points (or suppress the unused warning) once
per project.