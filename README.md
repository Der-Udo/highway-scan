# Highway Scan

A Meteor Client addon for Minecraft **1.21.4** (Meteor `1.21.4-SNAPSHOT`, Fabric Loader 0.16.14,
Yarn `1.21.4+build.8`, Loom 1.14, Gradle 9.2, Java 21). It flies nether highways, reads the chunks
that arrive for signs of earlier visitors, and follows those trails on foot.

This is the 1.21.4 build of the addon (branch `v2-1.21.4`), for servers still on that version. The
1.21.11 build is branch `v2`; the two differ only in the version catalog
(`gradle/libs.versions.toml`) and a handful of renamed Minecraft and Meteor members, and are
otherwise the same code with the same settings and data files.

# HOW TO USE =======================================================================================

1. Get yourself on a highway in the deep nether 

2. Select your direction of travel

3. Make sure you're properly supplied, I recommend shulkers 2/3 full with XP bottles, 3 pickaxes, rest gapples (or a mix of food and gapples if you can't afford those) in the ender chest - configure settings in AutoRegear accordingly; Also, thorns armor and an axe for defense (so no zombie piglins get triggered from sweeping edge accidentally)

4. Turn on HighwayScan, log off immediately to reload chunks around you (it will get stuck immediately otherwise)

5. Turn on ChunkRadar in the HUD to see what's going on

6. Check once in a while to see if it has found a trail leading of the highway or got stuck

# ===================================================================================================


## What it does

The account flies a nether highway in the addon's ElytraFly **Bounce** mode while every chunk that
arrives is read:

- **old chunk or new chunk** -- from the chunk packet's palette, the "NewChunks" technique: a chunk
  generated for the account has a palette without unused entries, a chunk somebody had loaded
  before has not;
- **terrain age** -- from marker blocks introduced by known game updates: 1.19+ (ancient debris,
  nether gold ore, blackstone, ...), 1.12 (nether quartz ore, andesite, granite, ...) or ancient
  (none of them);
- **chunk edges** -- the edge scan (`edge-scan`, on): in the nether and the overworld, every border
  between two loaded chunks is looked along for a wall face standing exactly on it -- solid on one
  side, open on the other: air, lava, water or the plants that grow in water -- and the largest
  connected piece of such face on the border is measured, positions with a structure block
  (`edge-wall-ignored-blocks`) on either side left out. The column is y 14 to 119 in the nether and
  from y 48 up to the top of the chunk's blocks in the overworld. Terrain that stops dead
  at a chunk border is a seam: the chunk on one side was generated at another time than the one on
  the other. A chunk with a piece of more than `edge-wall-size-nether` (240) or
  `edge-wall-size-overworld` (120) blocks on its east or south border is a **phase chunk** -- a piece
  of a **phase trail**, a run of chunks generated at another time than all the ground around them,
  which is the footprint of whoever had them loaded; with `filter-1-12-trail-edges` (off) only among
  1.19+ ground two chunks out on every side, a 5x5, since a seam against 1.12 or ancient ground is
  the edge of the old world, which the 1.12 and ancient trails already follow. `render-wall-faces`
  (off) draws the measured pieces in the world as panes on the border, seams in `wall-seam-color`,
  lesser pieces in `wall-piece-color`, within `wall-face-distance` (128) blocks of the account and
  from `wall-face-min-size` (1) blocks up.

Where an old chunk or old terrain reaches the edge of what has been seen a **trail goal** is
written. A goal beside or behind the road is a trail crossing it: the flight stops, the account
turns for it with baritone on foot (digging where it has to), follows the trail goal by goal up to
`HW-max-investigate-range` from the road, then clears every trail goal within 320 blocks of where it
stopped -- so the trail it may not follow further is not turned for again -- walks back to where it
turned aside and flies on. With `log-on-investigate-max-range` it logs off instead once the trail has
led that far, and clears nothing.

A phase chunk is a goal where it lies, told in chat, with a chime when `ping-phase-trails` (off)
says so. What the hunt
turns for is its `scan-mode`: `Trails` (default) the recent, 1.12 and ancient
trails as before, `PhaseTrails` the phase trails alone, `Both` phase trails first. A phase trail is
picked like any other goal -- beside or behind the heading, within the activation range, outside
`road-clearance-chunks` of the highway -- and the flight stops for it. What follows is
`phase-trail-action`: `Investigate` (default) walks it goal by goal like any trail, and the phase
goals reached are marked visited rather than cleared, so the trail stays on the map; `Stop` leaves
the account where the flight stopped, rings a bell and switches `highway-scan`
off, for a person to take over; `LogOff` disconnects. `Stop` and `LogOff` also act when an
investigation along another trail runs into a phase trail.

Everything else is upkeep: worn elytras swapped,
a regear from the ender chest when something runs out, kill aura when hit at walking pace, the game clock
slowed down when the server's chunks fall behind, and Meteor's own AutoLog, AutoTotem, AutoEat,
AutoGap and AutoReconnect switched on with the hunt. Each module the hunt switches on has its own
switch in its "Companion modules" group, all on by default but `toggle-auto-timer`.

## Modules

| Module | Purpose |
| --- | --- |
| `highway-scan` | The highway scan: flying, trail detection, investigation on foot, the way back, supplies and logoffs. Nether only. `travel-dir` is one of the eight highway headings and is what the flight and the pick of a trail to turn for go by; along a trail, the next goal is the one most in line with the way the trail has been going. The way back ends on the very block the account turned aside at, at the road's standing height. Following is the road: found on the ground, or with the flight off, more than three blocks from the nearest known road's centre line or from its standing height (ElytraFly's `yLevel` + 1) -- after a regear, a rejoin, a flight that started or ended beside the road, a walk another module took it on -- the account stops flying, turns for no trail, and takes the way back to the nearest point of the known network, its column and then the block to stand on there, under the way back's timeouts; it flies on from there. Trail goals in the return area -- the road's own ground ahead of where the account turned aside -- are never picked, nor goals within `road-clearance-chunks` (5) of the centre line of any known highway, as the crow flies, so the road itself is never taken for a trail; an investigation ends when nothing else is left to follow. Outside the nether the hunt pauses; on arriving in a world it gives the inventory four seconds to come in, and an inventory with nothing in it at all is not judged for fifteen seconds. Ancient terrain is detected, saved and drawn like the rest; `filter-ancient` (off) keeps the ancient trail out of the investigation: turn it on when processing is slow, since a chunk the analysis read before all of its blocks arrived looks ancient when it is not. The hunt hides no goal, and deletes goals in one case only: an investigation that reaches `HW-max-investigate-range` without logging off clears every trail goal within 320 blocks (the follow range) of the account before the way back, so the trail it may not follow further is not turned for again; otherwise only the analysis takes a goal out, once the chunks around it have come in, which is what following a trail does to the goals along it; a goal gone that way counts as reached once the account is within `goal-near-chunks` (8) of it. A goal the account gets no nearer to for `timeout-seconds` logs it off, on the way to the trail and along it alike, and a next goal beyond `HW-max-investigate-range` ends the investigation as reaching that range does: a logoff with `log-on-investigate-max-range`, else the sweep and the way back. With `log-debug` on, every pass says why nothing was turned for. `pass-trails-left` and `pass-trails-right` let trails on that side of the road -- left and right as seen along the travel direction -- pass without turning for them; with both ticked the account only flies the highway. `scan-mode` says what is turned for: `Trails` (the recent, 1.12 and ancient trails), `PhaseTrails` (the edge scan's phase trails) or `Both` (phase trails first); `phase-trail-action` (`Investigate`) says what follows the stop for a phase trail: the walk, a halt with the module off and a bell (`Stop`), or a logoff (`LogOff`). Phase goals within 48 blocks of the account while it investigates are marked visited, not cleared, and the 320-block sweep marks them visited too; the chat says, when the module is switched on, if the mode follows phase trails but `chunk-analysis` has `edge-scan` off. |
| `addon-elytra-fly` | Bounce mode, the highway stuck detector and the set-back recovery. The heading is its `travel-dir`, one of the eight highway headings, set when it turns on: switched on by hand, the account's yaw snapped to the nearest heading; started by HighwayScan, HighwayScan's `travel-dir`. The pitch is the fixed `pitch`; the Dynamic pitch group is obstacle evasion only (flatter `obstacle-pitch` while a block sticks out of the floor ahead). The centre of the road comes from the highway definitions (`NetherHighways`). |
| `auto-regear` | Regears from a shulker box in the ender chest. See below. |
| `chunk-analysis` | Reads chunks as they arrive: old/new chunk, terrain age, trail goals; and, with `edge-scan` (on), the borders between neighbouring chunks in the nether and the overworld: the largest connected wall face on each border (air, lava, water and water plants count as open), the phase chunks a face of more than `edge-wall-size-nether` (240) or `edge-wall-size-overworld` (120) blocks makes, `filter-1-12-trail-edges` (off) to keep seams against old ground out, `edge-wall-ignored-blocks` for the structures' walls, the chime (`ping-phase-trails`, off) and the in-world drawing of the measured pieces (`render-wall-faces` with its min size, distance, shape mode and colors). Each border is scanned once, when both of its chunks are loaded. |
| `chunk-data-manager` | Saves and loads the chunk data as JSON region files under `addon-chunk-data/<Dimension>/`, unloading regions further than `region-max-dist`. |
| `auto-timer` | Slows the game down in proportion to how near the nearest unloaded chunk is; full speed in danger and for `join-grace-seconds` (8) after a join. |
| `anchor-alert` | Warns (chat, sound, optionally a logoff) about an uncharged respawn anchor nearby. |
| HUD `chunk-radar` | Terrain age, old/new chunks, the four kinds of trail goals -- phase chunks in `phase-goal-color`, visited ones fainter -- the hunt's goal and return area, the highway network, the account and its travel direction, and (`show-investigate-range`, off) the investigate activation range as a circle round the account with the edges of the min-angle cone as lines, drawn beyond the element's square like the chunks when it is wider than that. |

### Chat output

Each module that says anything in chat has a **Chat** settings group with a switch per stage it uses:

- `log-important` (on): findings, warnings, errors and why the account logs off.
- `log-debug` (off): the routine steps and what the module sees along the way.

| Module | Switches |
| --- | --- |
| `highway-scan`, `auto-regear`, `addon-elytra-fly`, `chunk-analysis` | `log-important`, `log-debug` |
| `anchor-alert`, `chunk-data-manager` | `log-important` |
| `auto-timer` | `log-debug` |

They only switch the chat; the game log is written either way.

### Bounce on a strict server

A server whose anticheat predicts movement sets the account back when the bounce does something a
vanilla player cannot. The `addon-elytra-fly` settings that shape what the server sees:

- `midair-start` (on): the elytra is opened only in the air -- the glide is asked for once a jump
  has left the ground, never while standing on it.
- `recast-on-land` (on): the glide starts again on the tick it ends, so the speed survives the
  landing. This is what an anticheat that predicts ground friction catches. Off, every landing
  ends the glide and the next jump starts it again -- slower, but a vanilla sequence.
- `landing-delay` (0): ticks spent on the ground after a landing before the next jump. Only comes
  into play once `recast-on-land` is off.
- `sprint` (on): off sprints only on the ground; sprinting through the glide is another thing
  strict anticheats set the account back for.
- `restart` (on) / `restart-delay` (12): the set-back recovery. On a set-back the bounce stops where
  it is and the glide closes; the account stands still for `restart-delay` ticks facing the travel
  direction, takes one step down the road, jumps, and opens the elytra once it is in the air. Off,
  it stays stopped.

The stuck detector ends the same way: when the road is not getting any nearer, the account walks
(with baritone) to the exact block at the centre of the road `walk-distance` blocks ahead -- baritone
is given the column, so it stops neither a block short nor beside the centre, and the floor's height
is its to find -- turns to the travel direction, jumps, and opens the elytra in the air.

With `log-debug` on, every set-back is reported with how many ticks it came after the last glide
request and the last landing, whether the account was on the ground, gliding and sprinting at that
moment, and the speed it had. Every ten seconds the speed is reported as well -- blocks per second
over the last second and over the last twenty -- with the count of set-backs so far, so two settings
can be compared flight for flight.

### AutoRegear

- `excluded-shulkers`: shulker box colours that are never taken; every other colour is a
  candidate.
- `regear-items`: what the account has to carry; HighwayScan's shortage checks go by this list and
  nothing else. A regear starts when one of them is missing from the inventory, armour and offhand,
  or when every copy the account has is worn down to `min-item-durability`; the first allowed shulker
  box holding what is missing is taken, else the one holding the most of it. The list starts as
  elytra, diamond pickaxe, enchanted golden apple, ender chest and totem of undying; firework rockets
  are not on it, so running out of them alone starts no regear.
- `regear-food` (on): food is something to carry too -- no food at all in the inventory starts a
  regear, and any food item in a box counts towards it. `gapples-are-food` (on) says whether
  enchanted golden apples count as food here.
- After a regear the hotbar is put back the way the account had it: each regear item, and food
  (enchanted golden apples among it only with `gapples-are-food`), goes to the hotbar slot it lived in
  before it ran out, one move per
  `tick-delay`, and what was in that slot takes its place. An item kept off the hotbar on purpose
  stays off, unless `replenish-hotbar` keeps it there.
- `replenish-hotbar` (on): every regear item but the totem of undying and the elytra is kept in the
  hotbar, and with `replenish-food` (on) food as well, considered before the list. One missing from the hotbar
  that the account carries elsewhere in the inventory is moved into it, at
  most one move a second and never while a container is open -- to the slot it lived in, else an
  empty slot, else one holding nothing the account has to carry, which takes its place. This is
  upkeep, done before anything counts as a shortage; a shortage is still only an item the account has
  nowhere at all.
- `force-replenish` (on): when every hotbar slot holds something the account has to carry, food or a
  regear item still gets one -- a slot held by anything not entitled to one is taken over, the item's
  own old slot first, and what was there goes where the item came from. Entitled are food (with
  `replenish-food`) and then the list's first regear items (the totem and the elytra aside), as many as
  the hotbar holds; the rest are moved in only when a slot is free.
- `swap-elytra`: a worn elytra (at or below `min-item-durability`) is swapped for a fresh one from
  the inventory, held and used. Nothing else: which box is taken is the regear-items list's business.
- `junk-items` (nether terrain: netherrack, soul sand and soil, basalt, blackstone, magma, gravel,
  nether bricks, the nether's ores, nylium, wart blocks, shroomlight, bone blocks, glowstone, stems,
  roots, fungi, vines, sprouts, quartz, gold nuggets, rotten flesh, cobblestone, stone, dirt): what
  may be thrown out when the mined box finds the inventory full. Once the account stands where the
  box would be picked up, one stack of these goes -- from the main inventory before the hotbar, never
  a regear item or food, listed or not -- and the box takes its slot. With nothing to throw, or a box
  that has not come in after fifteen seconds for any reason, the account logs off: a box is never
  left lying.
- `pause-for-mobs` / `mob-pause-radius` (3): monsters nearby pause the regear and switch kill aura
  on -- a zombified piglin or an enderman only once it has turned on something, since both are passive
  until provoked; once they are gone it goes off and the regear continues where it left off -- the chest or the
  box is walked to and reopened, and the inventory exchange carries on from the slot it had reached.
- Before the ender chest is opened, the first time and again after the box, whatever block sits on
  it -- one the projectile shield placed, say -- is mined off first: a chest does not open with one
  on top.
- The box, and anything else the regear has to hold to place, is carried in a hotbar slot holding
  nothing the account has to carry (an empty one first). The box goes back into the very ender chest
  slot it was taken from, whatever is there now -- what that hotbar slot held when the box came out,
  as a rule -- coming back out in its stead; nothing in the chest is picked over for it.
- Placement: the ender chest goes on the floor beside the account; the shulker box goes above the
  account's head wherever a block can be placed against something within two blocks and its lid
  would have room to open. With no such spot, the block right over the head is mined when it can be
  (not with lava about it); when it is bedrock, the floor under the feet is dug out instead -- given
  solid ground below to land on, no lava beside, and the feet not over an edge -- so the account
  drops a block and the box goes into what was its head space. Only after that does it walk up to
  eight blocks to a place it can stand under one; failing that the box goes on the floor beside it.
- Projectiles (`block-projectiles`, `projectile-range`, `projectile-miss`): a shot on its way to the
  account is blocked with a block from the hotbar put in its path, and the regear holds its step
  while the shot is in the air. The block is placed the air-place way -- swapped into the offhand by
  packet, placed from the offhand against the spot itself, swapped back -- so the spot may hang in
  the air between the account and the shot.

### Chunk data files

One JSON file per 32x32-chunk region, `addon-chunk-data/<Dimension>/<regX>.<regZ>.json`, holding
`regX`, `regZ`, `dimension` and a `maps` object with one object per populated map (`terrainAge`,
`oldChunks`, `goalsRecent`, `goals1d12`, `goalsAncient`, `wallEast`, `wallSouth`, `goalsPhase`),
each keyed `"x,z"` by chunk. `wallEast` under `x,z` is the size of the largest connected wall face
the edge scan found on the border between chunks (x, z) and (x+1, z), `wallSouth` the one to
(x, z+1); `goalsPhase` is 2 for a phase chunk the scan found and -2 once the account has been
there. Maps under other names are skipped when a file is read -- which drops an earlier version's
mismatch counts (`edgeEast`, `edgeSouth`, `edgeValues`) -- and the phase goals it predicted (1, -1)
are dropped too. Files are written when a region leaves memory, when
the world is left and when the game closes; an unchanged region is not rewritten.

## Building

```
./gradlew build
```

The jar lands in `build/libs/`.

## Installing

Mods folder, Fabric Loader 0.16.14 or newer on Minecraft 1.21.4, Java 21:

- `meteor-client-1.21.4-*.jar` -- Meteor itself (its `1.21.4` branch). It bundles everything else
  it needs (the Fabric API modules it uses, orbit, starscript and so on); a separate Fabric API is
  not required.
- Baritone for 1.21.4, either of:
  - `baritone-api-fabric-1.13.1-*.jar` from a local build of Baritone's `1.21.4` branch
    (`./gradlew :fabric:build -Pavailable_loaders=fabric`, output in `dist/`). The `api` or the
    `unoptimized` jar; not the `standalone` jar, whose API classes are renamed, which this addon
    cannot call.
  - `baritone-1.21.4-SNAPSHOT.jar`, Meteor's Baritone build, from
    https://maven.meteordev.org/snapshots/meteordevelopment/baritone/1.21.4-SNAPSHOT/.

  Both ship the same `baritone.api` package, which is all the addon uses; the mod id does not
  matter. The addon keeps its Baritone calls in one class (`pathing.BaritoneBridge`) that is only
  loaded once a Baritone is found, so without one the addon still loads: `highway-scan`,
  `auto-regear` and `addon-elytra-fly` then switch themselves off again the moment they are turned
  on and say in chat that Baritone is missing. The other modules and the HUD work without it.
- `highway-scan-1.0.0+1.21.4.jar` -- this addon.

Optional and compatible: Sodium 0.8.7+, Lithium 0.21.3+, Iris, ModMenu, ViaFabricPlus. Meteor
refuses to load beside OptiFabric, Feather, Origins and MoreChatHistory.
