# PzCoreTemplate

## Setup

The `com.chaoswarehq.pz-stub` Gradle plugin (from [ChaoswareHQ/PzCore](https://github.com/ChaoswareHQ/PzCore))
harvests `zombie.jar` API stubs from your local Project Zomboid install and puts them on the
compile classpath, so game classes are available in your IDE. It is installed from GitHub —
either from a sibling PzCore checkout next to this template, or from the `PzCore` git
submodule:

```powershell
git clone --recurse-submodules https://github.com/AzzoDude/PzCoreTemplate.git
```

Without submodules, clone PzCore next to this template instead, or run
`./gradlew :pz-stub:publishToMavenLocal` inside a PzCore checkout (the template also checks
`mavenLocal()`). Once the plugin is accepted on the
[Gradle Plugin Portal](https://plugins.gradle.org/plugin/com.chaoswarehq.pz-stub), it also
resolves from there with no local checkout at all.

Then build (the `generateZombieStubs` task runs before compilation):

```powershell
./gradlew generateZombieStubs   # harvests build/generated/pzcore-stubs/zombie.jar
./gradlew jar                    # build the mod
```

The game install is auto-detected (Steam/GOG); override with `-PpzGameDir=<path>` or the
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

Build the mod with `./gradlew jar`, then copy it (or run `./gradlew deployMod`) into
`%USERPROFILE%\Zomboid\PzCore\mods`.