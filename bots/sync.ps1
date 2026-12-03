# Copies the Classic Bots shared with Alpha PT (and through it Beta PT and the modpack) into bots\src, package renamed.
# Run after the bots change in alphapt; then .\build.ps1. Per-game files (Bots, BotsClient, Names, BotRenderer, BotTest,
# Compat, chat) live in bots\indev and bots\classic and are not touched. The few lines that reach Fabric are rewritten.
param([string]$From = 'C:\MinecraftBetaRaytracing\alphapt\src\main\java\com\mrmcclean\betapt\bots')
$ErrorActionPreference = 'Stop'
$to = "$PSScriptRoot\src\com\mrmcclean\classicpt\bots"
$shared = 'Blueprint', 'BotConfig', 'BotEntity', 'BotRoster', 'BotState', 'Brain', 'MachineDoctor', 'MachineRunner', 'Model', 'ModelPlanner', 'Nav', 'Orders', 'Personality', 'TestQuiet', 'Town', 'Voice', 'VoiceChat', 'Guide', 'Want'
New-Item -ItemType Directory -Force $to | Out-Null
foreach ($n in $shared) {
  $t = [IO.File]::ReadAllText("$From\$n.java")
  $t = $t.Replace('com.mrmcclean.betapt.bots', 'com.mrmcclean.classicpt.bots')
  # Fabric's game folder: the game runs in .minecraft here
  $t = $t.Replace('net.fabricmc.loader.api.FabricLoader.getInstance().getGameDir().resolve("classicbots-test").resolve("debug").toFile().isFile()',
                  'new java.io.File("classicbots-test", "debug").isFile()')
  # a stub can't stand in for a constructor: Alpha's ItemEntity(World, double x3, ItemStack) is made by Compat
  $t = $t.Replace('new ItemEntity(', 'Compat.newItemEntity(')
  # Classic has no crafting: each game's Names says whether a bot may craft
  $t = $t.Replace('    boolean craft(int out, int outCount, int[] needs) {', "    boolean craft(int out, int outCount, int[] needs) {`n        if (!Names.CRAFTING) return false;")
  [IO.File]::WriteAllText("$to\$n.java", $t)
}
# the modern inventory controls (Indev only: Classic has no inventory screens), beside Indev's own IndevInv
$t = [IO.File]::ReadAllText((Join-Path (Split-Path $From) 'inv\InvControls.java')).Replace('package com.mrmcclean.betapt.inv;', 'package com.mrmcclean.classicpt.bots;')
[IO.File]::WriteAllText("$PSScriptRoot\indev\InvControls.java", $t)
"synced $($shared.Count) files from $From"
