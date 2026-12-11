# Runs Project Zomboid windowed with the template mod enabled.
#
# The PzCore agent must already be installed in the game launcher config
# (ProjectZomboid64.json). Use -PrepareOnly to set up the run folder without
# starting the game.
[CmdletBinding()]
param(
    [string]$GameDir,
    [string]$HotReload,
    [int]$Width = 1280,
    [int]$Height = 720,
    [switch]$PrepareOnly
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot

function Find-GameDir {
    if ($GameDir) { return $GameDir }
    if ($env:PZ_GAME_DIR) { return $env:PZ_GAME_DIR }
    $steam = (Get-ItemProperty 'HKCU:\Software\Valve\Steam' -ErrorAction SilentlyContinue).SteamPath
    if ($steam) { return (Join-Path $steam 'steamapps\common\ProjectZomboid') }
    return $null
}

$GameDir = Find-GameDir
$configPath = if ($GameDir) { Join-Path $GameDir 'ProjectZomboid64.json' } else { $null }
if (-not $configPath -or -not (Test-Path -LiteralPath $configPath)) {
    throw 'Project Zomboid not found. Pass -GameDir or set PZ_GAME_DIR.'
}
$GameDir = (Resolve-Path -LiteralPath $GameDir).Path

$config = Get-Content -LiteralPath $configPath -Raw | ConvertFrom-Json
$vmArgs = @($config.vmArgs)
$agentFlag = $vmArgs | Where-Object { $_ -like '-javaagent:*' } | Select-Object -First 1
$agentJar = if ($agentFlag) { $agentFlag -replace '^-javaagent:', '' } else { $null }
if (-not $agentJar -or -not (Test-Path -LiteralPath $agentJar)) {
    throw 'The PzCore agent is not installed. Run the PzCore setup first (tools\setup.ps1 in the PzCore repository), then run this again.'
}
Write-Host "agent: $agentJar" -ForegroundColor DarkGray

$run = Join-Path $root 'build\pz-run'
New-Item -ItemType Directory -Force -Path $run | Out-Null

$optionsPath = Join-Path $run 'options.ini'
$lines = [System.Collections.Generic.List[string]]::new()
$userOptions = Join-Path $env:USERPROFILE 'Zomboid\options.ini'
if (Test-Path -LiteralPath $userOptions) {
    foreach ($line in Get-Content -LiteralPath $userOptions) { $lines.Add($line) }
} else {
    $lines.Add('version=8')
}
function Set-Option([string]$key, [string]$value) {
    for ($i = 0; $i -lt $lines.Count; $i++) {
        if ($lines[$i].Split('=')[0].Trim() -eq $key) {
            $lines[$i] = "$key=$value"
            return
        }
    }
    $lines.Add("$key=$value")
}
Set-Option 'fullScreen' 'false'
Set-Option 'borderless' 'false'
Set-Option 'width' $Width
Set-Option 'height' $Height
[System.IO.File]::WriteAllLines($optionsPath, $lines)

$modsDir = Join-Path $run 'mods'
New-Item -ItemType Directory -Force -Path $modsDir | Out-Null
$enabled = [System.Collections.Generic.List[string]]::new()

function Install-Mod([string]$source) {
    if (-not (Test-Path -LiteralPath $source)) { return }
    $info = Get-ChildItem -LiteralPath $source -Recurse -Filter 'mod.info' -File -ErrorAction SilentlyContinue | Select-Object -First 1
    if (-not $info) { return }
    $idLine = Get-Content -LiteralPath $info.FullName | Where-Object { $_ -match '^\s*id\s*=' } | Select-Object -First 1
    $id = ($idLine -replace '^\s*id\s*=\s*', '').Trim()
    if (-not $id) { return }
    # mod.info sits in a version folder (common/, 42.23/, ...) inside the mod
    # root, or directly in the root in flat layouts. Copy the root's contents
    # so nested sources (e.g. PzCore\mod\PzCore\common\mod.info) do not end up
    # double-nested at mods\<id>\<id>\..., where the loader finds no mod.info.
    $modRoot = $info.Directory.FullName
    if ($info.Directory.Name -eq 'common' -or $info.Directory.Name -match '^\d+(\.\d+)+$') {
        $modRoot = $info.Directory.Parent.FullName
    }
    $target = Join-Path $modsDir $id
    Remove-Item -Recurse -Force $target -ErrorAction SilentlyContinue
    New-Item -ItemType Directory -Force -Path $target | Out-Null
    Get-ChildItem -LiteralPath $modRoot -Force | Copy-Item -Recurse -Force -Destination $target
    if (-not $enabled.Contains($id)) { $enabled.Add($id) }
    Write-Host "mod: $id" -ForegroundColor DarkGray
}

Install-Mod (Join-Path $root 'mod')
$framework = Join-Path $env:USERPROFILE 'Zomboid\mods\PzCore'
if (-not (Test-Path -LiteralPath $framework)) {
    $framework = Join-Path $root '..\PzCore\mod'
}
Install-Mod $framework

$list = "VERSION = 1,`n`nmods`n{`n"
foreach ($id in $enabled) { $list += "    mod = $id,`n" }
$list += "}`n`nmaps`n{`n}`n"
[System.IO.File]::WriteAllText((Join-Path $modsDir 'default.txt'), $list)

# The game wipes default.txt on first launch in a fresh cache dir unless the
# release sentinel exists (resetDefaultModsForNewRelease runs at "Loading
# Mods", before loadMods). Seed it -- copying the name from the real profile
# when present -- so the mods above survive the first launch.
$sentinelSeeded = $false
$userModsDir = Join-Path $env:USERPROFILE 'Zomboid\mods'
if (Test-Path -LiteralPath $userModsDir) {
    foreach ($sentinel in Get-ChildItem -LiteralPath $userModsDir -Filter 'reset-mods-*.txt' -File -ErrorAction SilentlyContinue) {
        Copy-Item -LiteralPath $sentinel.FullName -Destination (Join-Path $modsDir $sentinel.Name) -Force
        $sentinelSeeded = $true
    }
}
if (-not $sentinelSeeded) {
    [System.IO.File]::WriteAllText((Join-Path $modsDir 'reset-mods-42_00.txt'), 'If this file does not exist, default.txt will be reset to empty (no mods active).')
}

Write-Host "run dir: $run" -ForegroundColor DarkGray
if ($PrepareOnly) { return }

$java = Join-Path $GameDir 'jre64\bin\java.exe'
if (-not (Test-Path -LiteralPath $java)) { $java = 'java' }
$extra = @()
if ($HotReload) { $extra += "-Dpzcore.hotReload=$HotReload" }
$arguments = @($vmArgs) + $extra + @(
    '-cp', (@($config.classpath) -join ';'),
    ($config.mainClass -replace '/', '.'),
    "-cachedir=$run"
)

Push-Location $GameDir
try {
    & $java @arguments
    exit $LASTEXITCODE
} finally {
    Pop-Location
}
