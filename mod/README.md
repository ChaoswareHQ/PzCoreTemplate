# Mod package

Metadata and artwork for your mod, kept in the repository instead of only in
the game folder.

```text
mod/
  common/
    mod.info      name, id, description, poster, icon, require
    poster.png    mod manager image   256x256
    icon.png      mod list icon       32x32
  preview.png     Workshop thumbnail  256x256, 8-bit
```

Build 42 only reads `mod.info` from a version folder (`42/`) or `common/`, never
from the mod root, so the metadata sits in `common/`.

`require=PzCore` declares the PzCore framework as a dependency: the game loads
PzCore first and refuses this mod when PzCore is not active.

Rename `id`, `name`, `author`, `description` and the `com.example` Java package
to your own mod before publishing.

## Installing locally

```text
%USERPROFILE%\Zomboid\mods\<YourModID>\
```

`./gradlew deployMod` copies the mod there when the task is configured.

## Publishing to the Workshop

1. Copy the mod to `%USERPROFILE%\Zomboid\Workshop\<Folder>\Contents\mods\<YourModID>\`
   and `preview.png` next to `Contents\`.
2. Open the game, go to Workshop, then "Create and update items".
3. The uploader writes `workshop.txt` and uploads `Contents\` to Steam.
