# Classic PT

A path tracer for two survival versions of early Minecraft: **Classic 0.30 (survival, `c0.30-s-1858`)** and
**Indev 20100223**, the last Indev. It is a sibling of the Alpha, Beta and Tekkit path tracers, cut down to what
these versions need: Classic and Indev keep the whole level in one array, so the level goes to the GPU as one
3D texture and one compute shader traces it.

On when the game starts (`enabled=false` in `classicpt.properties` starts it off). **F7** turns it on and off,
**F12** opens its settings screen (Path Tracer Settings, Effects, NVIDIA RTX, Photo and time-lapse; every change is
saved to `classicpt.properties` at once). The sky the camera sees is the game's own: its colours, clouds and fog.

What it traces: every block with the game's own terrain.png and face textures (read from the game's tile classes),
sunlight and its shadows, light from torches, fire and lava, two bounces of light ending in the sky, see-through
leaves and glass, plants, slabs, torches, water that reflects and refracts, the water and ground around the map.
Frames add up while the view stays still.

## Photo mode and time-lapse (opt-in)

As in the Alpha, Beta and Tekkit tracers, off by default and switched on in `.minecraft\classicpt.properties`:
`photo.enabled=true` makes **F6** add up a still of `photo.samples` samples per pixel (default 256) into
`screenshots/`, with depth of field when `photo.aperture` is above 0 (lens radius in blocks, focused on what the
crosshair points at). `timelapse.enabled=true`: **Page Down** sets a keyframe where you stand and look, **Page Up**
records `timelapse.frames` pictures along a smooth path through them into `screenshots/timelapse-<date>/`, and makes
`timelapse.mp4` with ffmpeg if it is on the PATH. The settings file uses the same option names as the other tracers
(`denoise`, `denoiser`, `look.realism`, `heldLights`, `sharpen`, `traceDistance`, `fx.wavingPlants`, `fx.waterWaves`...);
older files still load.

More optional settings, all off by default: `enabled=true` (the tracer on from the start), `upscaler=fsr` (AMD FSR 3.1,
any GPU, the other tracers' port), `fx.godRays=true` (sun shafts), `leaves=fast` (solid leaves), `fx.snowSparkle=true`
(snow and ice glint in the sun; neither Classic 0.30 nor Indev 20100223 has snow or ice blocks, so it only shows with
a level that has them).

## NVIDIA RTX (opt-in)

On an RTX card, as in the Alpha, Beta and Tekkit tracers, all off by default and set on the settings screen (F12,
NVIDIA RTX...) or in `.minecraft\classicpt.properties`: `upscaler=dlss` (DLSS super resolution, its mode from `renderScale`: 1 DLAA,
0.67 Quality, 0.58 Balanced, 0.5 Performance, lower Ultra Performance), `rayReconstruction=true` (with DLSS:
NVIDIA's denoiser replaces the tracer's own), `frameGeneration=true` (with DLSS), `lowLatency=2` (Reflex).
They need NVIDIA's Streamline DLLs in `.minecraft\betapt-nvidia` (the same folder and files as the other tracers;
NVIDIA's files, not in this repo). The tracer stays OpenGL: its pictures go to a small Vulkan side (`vk/`, LWJGL 3
in a class loader of its own, packed into the jar) through memory both APIs share, Streamline runs there, and the
result comes back as an OpenGL texture.

## No loader, no other mods

Both versions run through MCPHackers LaunchWrapper in MultiMC. Classic PT is a LaunchWrapper tweak
(`--tweakClass`): it hands everything to the tweak LaunchWrapper would use anyway and adds two calls to the game's
bytecode (before the HUD, and each frame). MultiMC passes it from the instance's own component, so nothing else is
installed and the instance's JVM arguments stay as they are.

```
.\build.ps1                      # build\classicpt-1.0.0.jar (javac --release 8; libraries from MultiMC's folder)
.\install.ps1 c0.30-s-1858       # adds the component to that MultiMC instance
.\install.ps1 in-20100223
.\install.ps1 <instance> -Remove
```

Needs OpenGL 4.3 (compute shaders). The instances run Java 8.

## Test

An empty file `.minecraft\classicpt-test\run` arms one launch. The test needs no input and never takes the mouse
(it runs behind other windows): Indev makes a small level from its title screen; then it takes the game's own
picture, turns the tracer on, lets it add up and takes the traced one, places a block and checks it reaches the
GPU, and checks the toggle. With the word `rtx` in the run file it then runs DLSS (Performance) and Ray
Reconstruction and checks each against the native traced picture (`dlss.png`, `rr.png`). Report and pictures in
`classicpt-test\<date>\`, then the game closes. With the word `water` it instead looks over a lake (or the sea
around the map) with the game's picture and the traced one at each quality preset and style (`water-*.png`, with the
frame time of each), checks your shadow (`shadow-on.png`, `shadow-off.png`) and that Auto render scale lowers the
scale under a heavy load.

**Styles.** Beta (Classic/Indev) and Faithful keep a Vanilla+ look: water as the game draws it (its texture's blue
over the bed at the texture's own 54%, the bed darker and a little bluer under it, as the game shades it), caves
dark but readable; in Classic 0.30 their shadows are lifted toward the game's flat shading (Classic style most,
Faithful less) and lamps stay faint (Classic has no light from blocks); Realistic and Cinematic have deeper blue water and caves as
dark as they are. **Light underground**: skylight, haze and mist only where the sky is open above (a check traced a
hair off straight up: exactly vertical, the block walk never moved on); a ray leaving the level through its bottom, or
a side below the ground around it, meets rock, not sky; torches, fire and lava fade out by 15 blocks and at most six
add up (a lava lake lit whole caves orange); lava seen directly shows its texture's colour; a water surface or what
it mirrors gets skylight only under open sky. Test word `cave`: the same pictures in a cave (`cave-*.png`).

**Water** is drawn as in Beta PT: its own colour on the surface, lit by the sky and the sun, laid over what's under
it, and the reflection blended in by the angle every sample (it used to be picked at random, which gave grain and
lost the blue). **Haze and fog** go on after the denoiser (they were divided by each pixel's texture colour and then
blurred across textures, which turned leaves pink and dirt grey in Realistic and Cinematic). **Shadows of mobs,
bots and you**: the nearest 16 mobs' boxes (within 24 blocks) block the sun, your own box from your eyes. **Auto
render scale** (on by default, `renderScale.auto=false` turns it off; the settings screen's first rows): the render
scale is the most it uses, and it goes lower to hold 60 fps.

## Modern inventory controls (Indev)

On by default in Indev's inventory screens, the same as Alpha PT's (`InvControls`, copied in by `bots\sync.ps1`;
Indev's side is `bots\indev\IndevInv.java`, called from hooks `tweak/Hook.hookInventory` writes into the screen's
click, frame and key methods):

| Control | What it does |
|---|---|
| Shift-click a crafting result | Crafts everything the grid can make, into your inventory |
| Ctrl-click a crafting result | Crafts one stack into your inventory |
| Shift-click a stack | Moves it to the other side: chest and you, hotbar and the rest of your inventory, armour onto you, ore and fuel into the right furnace slot |
| Left-click + drag a stack | Spreads it evenly over the slots you drag across |
| Right-click + drag a stack | Puts one item in each slot you drag across |
| Double-click an item | Gathers that item from the screen into a full stack in your hand |
| Number key over an item | Swaps it with that hotbar slot |

Each can be switched off in `.minecraft\config\inventorycontrols.properties` (`enabled=false`: all). Classic 0.30
has no item inventory screen, so nothing changes there. Test: an empty file `.minecraft\inventorycontrols-test\run`
arms one launch (`IndevInvTest`, report in `inventorycontrols-test\report.txt`).

## Classic Bots (Indev and Classic 0.30)

The same bots as Alpha PT, Beta PT and the Beta modpack, in Indev 20100223 and Classic 0.30 survival: `/bot on`,
`/bot spawn [name]`, then talk to them ("Tess follow me", "Tess bring me 16 wood", "Tess set up a base here"...).
Neither game has a chat box in single player, so **T** (or **/**) opens the bots' own; their lines are drawn over the
game in Indev and go to the HUD's chat in Classic. Hold **Tab** for the bot list: each bot, how far, what it is doing
and what it carries. Classic fired arrows with Tab; with Classic PT that is **Fire arrow** in Controls (Q to start
with, rebindable there and saved in `options.txt` like the other keys). Bots are saved in the level and come back when it loads (Indev:
`.mclevel`, entity id `ClassicBot`; Classic: its `.mine` file, which is Java serialization, as the bot's own record).
Settings in `.minecraft\config\classicbots.properties`.

Classic has no crafting, items, chests or furnaces, so a Classic bot gathers, builds, follows and fights: it breaks
blocks by hand (everything but bedrock, as a Classic player does), carries blocks, and hands them over into the
player's inventory. Classic's monsters (zombies, skeletons, creepers, spiders) are what it fights.

How the sources stay one set: the bots are Alpha PT's files (`bots\sync.ps1` copies them into `bots\src`, package
renamed), compiled against the game jar renamed to Alpha's Feather names (`tools\Remap.java named` with
`bots\indev.mappings`, hand-made from javap), then turned back to the game's own names (`Remap back`). What Indev lacks
or keeps differently (float positions, no block metadata setter with the id, squared `distanceTo`, a block-entity
getter that casts any block) is a `STUB` in the mappings, answered by `bots\indev\Compat.java`. The per-game files
(`Bots`, `Names`, `BotsClient`, `IndevBot`, `Entry`, chat, `BotTest`) live in `bots\indev`. Classic is the same with
`bots\classic.mappings` and `bots\classic`, plus two more kinds of line: `SHIM` for an Alpha class Classic has nothing
like (item stacks, NBT, materials, containers: the bots' own small classes in `bots\classic\shim`, moved next to
`Compat` at build time) and `TEST` for a kind without a class (`instanceof Monster` asks `Compat.isMonster`). There
a bot walks by Classic's own mob AI object (`BotAI`, whose `BasicAI` jumps and walks by the speeds the bot sets),
since Classic's `Mob.tick` is final. The build fails if any game reference doesn't resolve. Classic PT reaches the
bots by reflection (`Bots.java`); `tweak\Hook` also lets Indev's level loader ask for unknown entity ids.

Test (either game): an empty file `.minecraft\classicbots-test\run` arms one launch (in the background, muted, the
mouse never taken, the player can't be hurt): makes a level (Indev; Classic starts in one), spawns a bot, takes a
picture of it from above (`bot.png`) and of the Tab list over it (`bot-list.png`), types "Tess what do you have" into
the chat box (`chat-box.png`) and checks the answer, orders it to follow and moves the player 12 blocks (the bot has
to walk there, a teleport fails), then the jobs by chat: 4 wood, 3 cobblestone, a base, guard (a zombie by it dies),
a hut (Indev also: a chest chore and smelting iron). Then it saves the level with the game's own writer, reads it
back (bot, owner, things), opens it and checks the bot runs. Report in `classicbots-test\<date>\report.txt`; an empty
`classicbots-test\debug` adds the bots' debug log (`log.txt` while a test runs).

## Where things are in the games (javap)

| | Classic 0.30 survival | Indev 20100223 |
|---|---|---|
| Minecraft | `com.mojang.minecraft.l` | `net.minecraft.client.d` |
| hooked method | `l.run()`, HUD call `e.m.a(FZII)V` | renderer `net.minecraft.client.a.e.a(F)V`, HUD `c.l.a(F)V` |
| level | field `d`: `Level` (`width`, `depth` = y, `height` = z, `blocks`, `waterLevel`) | field `d`: `net.minecraft.a.a.g` (`a` x, `c` y, `b` z, `d` blocks) |
| player | field `f`; `x y z`, `xo yo zo`, `yRot xRot` | field `f`; `h i j`, `e f g`, `n o` (and `p q` old) |
| tiles | `level.tile.a.b[]`, face texture `b(int)` | `net.minecraft.a.a.b.x.c[]`, face texture `a(int)` |

Block index in both: `(y * zSize + z) * xSize + x`.

MIT licence.
