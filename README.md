# Vystorm AntiXray

Free anti-xray for **Paper, Purpur and Spigot 26.2 and newer 26.x**, Java 21 or newer. It needs [Vystorm Core](https://www.spigotmc.org/resources/139848/) **0.88.0 or newer** (free), whose world survey knows where the surface, the caves and the closed rooms of your worlds are. With an older Core the plugin loads, stays off and names the Core version it needs in one console line. It also runs on **Folia** with Vystorm Core **0.88.1 or newer**.

**This is an early version.** Run the trial on a staging server before enabling production protection.

## Supported servers

| Server | Minecraft | State |
| --- | --- | --- |
| Paper, Purpur | 26.3, 26.2 | Supported |
| Spigot | 26.3, 26.2 | Supported (since 0.1.2) |
| Paper | 26.4 | Starts and passes its start check (since 0.4.2; tested on the Paper 26.4 alpha) |
| Paper 1.20.6 and other older versions | | Loads, stays off and says in one console line which servers are supported |

On every supported server the plugin first checks with a real chunk that it reads and writes this server's chunk format exactly (`Self-test: PASS` in `/antixray status`). If anything differs, it stays off and says why; it never sends a chunk it does not understand.

## What it does

- Everything below the surface is sent to players as **stone** (deepslate below y 0, netherrack in the Nether, end stone in the End). Ores, caves, mineshafts, dungeons and strongholds are not on the player's computer at all, so x-ray texture packs, x-ray mods and freecam see only stone.
- **Above the ground nothing turns into stone.** Trees are looked through: trunks, crowns and everything under them are always real, also far away. **Rooms with a window are real.** A room above the ground that can be looked into (glass, panes, bars, fences, an open door or trapdoor) is sent as it is, with its contents, at every distance. A closed room (no see-through opening, closed doors) stays hidden and is filled with its own floor material (planks for a plank floor, each storey its own floor; never ores, valuables, blocks with contents or light sources); its chests, furnaces, beds, mobs and players are not sent until a player gets there. Underground a window opens nothing: there caves and rooms show up when a player really gets there. The ground is the highest natural block of each column (grass, dirt, sand, stone, snow, terracotta, ores ...); planks, bricks, cobblestone and other building blocks never count as ground.
- What a player can really see stays real: the ground, cliffs, the walls of cave mouths, everything under the open sky.
- Caves and rooms **appear when a player really gets there**: when he walks into a cave mouth, everything he can reach within 24 steps and everything in his line of sight (up to 96 blocks straight ahead and 48 blocks in other directions by default, also from the spots one or two steps ahead) is sent, room by room, as large section packets with the real light, not as single block changes. Big reveals are spread over a few ticks (`reveal.bytes-per-tick`).
- **Digging** into a hidden cave shows it at once.
- **What a player has seen stays seen** for him: after walking away, a relog or a restart, the caves and rooms he had revealed arrive real at once, as long as nothing changed there (a changed chunk, or a changed chunk next to it, forgets). `/antixray forget <player|all>` hides it again; `memory.enabled: false` switches it off.
- Chests, spawners and other block entities in hidden places are not sent. **Mobs, dropped items and other players** standing in places the player has not reached are hidden from him (other players keep their tab list entry).
- Sounds, particles, block changes and break animations from hidden places are not sent.
- **Preview blocks of other Vystorm plugins stay visible** (with Vystorm Core 0.72.0 or newer): the view through a Vystorm Portals portal and other blocks that exist only on one player's screen are shown below his ground too, once Core confirms them for that player and spot. When such a preview ends, a hidden spot gets its stone back, never the real block.
- **The world itself is never changed.** Turning the plugin off gives every player the real world back, refreshing nearby chunks first within a shared budget of 16 per tick.
- Chunks become smaller on the wire (in the tests about 40 % fewer bytes before compression, about 70 % fewer after).

## Before you start: pre-compute your worlds

The plugin needs Core's survey of a chunk when the chunk is sent. Chunks that were surveyed before have it ready the moment they load. Run Core's pre-compute once, for example overnight (it slows down while players are online and pauses when the TPS drop):

```
/vadmin survey start world 3000
/vadmin survey start world_nether 1500
/vadmin survey status
```

Use `/antixray prepare 3000` to survey existing terrain around each selected world’s spawn in one action. It preserves running and paused jobs. Use `/antixray status` for combined progress. The status also shows the cost on the main thread (milliseconds per second over the last minute, and per masked player).

The radius is in blocks around the world spawn (`/vadmin survey start <world> <radius> [x z] [generate=true]`). New chunks are surveyed by Core as players reach them, a few per second. A chunk whose survey is not ready is sent immediately by default with everything below the top blocks hidden and corrected as soon as its survey arrives.

## Trying it

1. On a staging server with a copy of a representative world, install the plugin next to Vystorm Core 0.88.0 or newer (0.88.1 or newer on Folia) and restart. The protection is **on** right after installing, for every world.
2. `/antixray status` must say `Self-test: PASS`. At startup the plugin proves with a real chunk that it reads and writes this server's chunk format exactly; if not, it stays off and says why.
3. Every player is masked, ops and admins included (see "Admins and spectators" below). Walk into caves, dig, fly around in spectator mode (spectators reveal nothing, so underground you see stone); `/antixray see` shows you the real world for comparison. `/antixray off` switches it off and every client gets the real world back; `/antixray on` switches it on again.
4. Every world is protected by default (`protection.worlds` is empty). To leave a world out, use `/antixray world <world> off`; `/antixray world <world> on` takes it back in. With an empty inclusion list the command writes `protection.excluded-worlds`, so future worlds stay protected, and players in that world get their nearby chunks refreshed first. Confirm with `/antixray world <world> off confirm` when switching off the last protected world. This switches the whole protection off instead, because an empty list means every world; `/antixray on` switches it on again with the world list as it was.

Something looks wrong for one player? `/antixray reveal-all <player>` explains the effect and prints the command to confirm. After confirmation, `/antixray reset <player>` restores masking for that player.

## Commands and permissions

Players open their menu with `/antixray` or `/vantixray`. Core lists the personal switch in `/vmenu` and the admin menu in `/vadmin`. The console gets status from the bare command.

| Command | What it does |
| --- | --- |
| `status` | State, self-test, masked players, chunks and reveals, survey coverage per world, other plugins that touch the same packets |
| `on`, `off` | The master switch `protection.enabled` |
| `see [on\|off]` | The real world for yourself for a while (permission `vystormantixray.see`), see below |
| `see <player> [on\|off]` | The same for another online player (console or `vystormantixray.admin`) |
| `reveal-all <player> [confirm]` | Shows a warning first. Confirm to reveal nearby blocks. The client can retain them. Use `/antixray reset <player>` to resume masking |
| `reset <player>` | Mask this player again from scratch |
| `forget <player>`, `forget all confirm` | Clear one player’s discoveries or explicitly clear everyone’s. Use the Players menu for an individual named All |
| `world <world> on\|off` | Protect a world or not (writes `protection.worlds`) |
| `menu` | Opens your personal or admin menu. Admins can search and page through online players to change a view, reveal, reset or forget discoveries |
| `stats` | Every counter, for bug reports |

- `vystormantixray.admin` (op): access to diagnostics, protection settings, repairs, the admin menu and changing another player’s real-world view.
- `vystormantixray.see` (op): `/antixray see` and the personal menu for yourself. Admins also need this node to change their own view.

## Admins and spectators

No permission gives anyone the real world on its own. Ops, admins and players in spectator mode are masked like every other player. A stolen admin account or a staff member with an x-ray client sees stone below the surface like everyone else.

Spectators reveal nothing. Flying through rock in spectator mode opens no caves, so an admin in spectator mode sees stone underground.

When you need the real world, for example to check a report of a hidden base, switch it on for yourself:

- `/antixray see` switches it on, and again off (`/antixray see on` and `/antixray see off` work too). It needs `vystormantixray.see`, which ops have by default.
- While it is on, the action bar reminds you at activation and in the final minute (set `see.reminder-seconds` for repeating reminders) and `/antixray status` lists everyone who has it on. The console log gets one line when it is switched on and one when it is switched off, with the name, who switched it and the time.
- Use `/antixray see renew` or `/antixray see PLAYER renew` to restart an active timer without reloading chunks.
- It switches itself off when you leave, when the server restarts (it is never saved) and after `see.max-minutes` minutes (30 by default, 0 means no limit). When it ends, new packets are masked immediately and held chunks refresh nearest first.
- `/antixray see <player> [on|off]` switches it for another online player. This works from the console and for players with `vystormantixray.admin`.
- The admin menu (`/antixray menu`) has the same switch and shows the minutes left.

`/antixray reveal-all <player>` stays as the repair for one player whose world looks wrong. After you confirm, it shows him the real world and writes a line to the log. It ends with `/antixray reset <player>` or when he leaves, and it does not come back on its own.

Coming from 0.1.0: `vystormantixray.bypass` and `vystormantixray.spectator` no longer do anything. If your permission plugin still grants them, the console names those players once per start.

## Settings (`config.yml`)

- `protection.enabled` (default **true** since 0.5.1; servers updating to 0.5.1 are switched on once, a later `/antixray off` stays), `protection.worlds` (empty = every world).
- `entities.enabled`: hide mobs, items and players in hidden places.
- `stuck-check.enabled`, `stuck-check.seconds`: on the first check, passable occupied cells and the next open step are corrected. If the player remains stuck for the configured delay, the blocks around them are revealed (logged once per case).
- `hold-millis` (0 by default, range 0–3000): how long a chunk without survey may wait.
- `see.max-minutes` (30): after how many minutes `/antixray see` switches itself off; 0 means no limit.
- `reveal.lead` (24), `reveal.sight-range` (48), `reveal.rays` (384), `reveal.reach` (3), `reveal.bytes-per-tick` (49152).

Accepted integer ranges are 1–48 for lead, 0–128 for sight range, 0–4096 rays, 0–6 for reach, and 4096–4194304 reveal bytes per tick. Stuck checks accept 1–30 seconds, See accepts 0–1440 minutes, and memory accepts 16–1048576 chunks and 0–3650 days. Reload reports values that were adjusted.

The switches are listed in Core's `/vadmin features`; texts are in sixteen languages.

## What it does not hide (yet)

- **Seeds.** Anyone who knows or cracks the world seed can compute where ores, caves and structures are. Hide the seed (Paper's `feature-seeds` settings) if that matters; no anti-xray can stop seed cracking.
- What a player can really see is real, including ores in cave walls he looks into and the blocks right behind a cliff face.
- **Biomes are sent as they are.** Cave biomes (lush caves, dripstone caves, deep dark) are part of the chunk data, so a modified client can still see roughly where such caves are, not their shape.
- **Light that leaks out of a hidden place** into blocks the player sees (the glow of lava or torches in a cave right behind a visible wall) stays as it is.
- **A lit room behind a closed wall or door**, for example a base with torches or lanterns, can show as a faint glow on the visible blocks next to it. Its contents, its shape and the ores around it stay hidden.
- Map items, structure locators (`/locate`, treasure maps, eyes of ender) and sounds of mobs far away are not changed.
- A cave he has seen stays visible on his client until he moves far enough away that the chunk unloads.
- Blocks changed by other plugins or tools without block events (WorldEdit fast mode, FAWE) are found by Core's survey audit later, not at once.
- Bedrock players through Geyser and old clients through ViaVersion are untested.

## Other plugins

`/antixray status` names what it finds:

- **Paper's own anti-xray** (`anticheat.anti-xray` in Paper's world config): not needed with this plugin; switch it off there.
- **Orebfuscator, RayTraceAntiXray** and other anti-xray plugins: use only one.
- **ProtocolLib**: its listeners see the real packets; this plugin rewrites the bytes after them, right before compression. Plugins that read chunk contents through ProtocolLib see the real world. A packet that another plugin writes as raw bytes into the connection (ProtocolLib's "wire packets") is still checked: a chunk, light or section packet among them is masked like any other. Bytes that another plugin writes behind this plugin's handler, straight towards compression or the socket, are out of its reach.
- **ViaVersion**: translates after this plugin; not tested yet.

The plugin does not need ProtocolLib or any other packet library. None of its tests ran with ProtocolLib or ViaVersion installed, so treat those two combinations as untested.
- **FastAsyncWorldEdit / WorldEdit**: fine; large fast edits are found by Core's audit later.

**When it switches itself off.** Only its self-test switches the plugin off for everyone: at every start, and again after a packet could not be read, at most once a minute. At start a failed self-test keeps the plugin off. After an unreadable packet it switches off only when the self-test fails twice in a row (first on a chunk near a player, then on the spawn chunk): then the server's format really differs, and everyone gets the real world, online admins receive a recovery notice, and the console records the cause. Every other failure belongs to one packet of one player: a chunk, light or section update of a protected world that cannot be rewritten is not sent at all (the chunk is asked again from the server, at most twice), a packet the filter cannot judge is dropped, and the console gets one line per kind and minute. Apart from a failed self-test, the plugin never sends the real blocks of a protected world because something went wrong.

How it hooks in: two handlers in each player's connection, one right before the server's `encoder` (decides which packets to drop or hold) and one right after it (rewrites the encoded chunk, light and section-update bytes). The second one checks the packet id of every buffer, so a handler that another plugin puts in between cannot make it rewrite the wrong packet or skip a chunk. When a player is sent back to the configuration phase and returns (for example `/debugconfig`), the server puts its bundle handler back in front of this plugin's handler; the plugin moves its handler behind it again, so bundled entity spawns stay filtered. On `/reload`, a plugin re-enable or a repeated join of the same connection the handlers are replaced, never doubled, and packets they still held go out in order. Nothing writes into server objects. On Spigot, where the server keeps the way from a player to his connection non-public, the plugin finds the connection in the server's public list of connections; it reads only public server members on every platform.

## For plugin authors: what a player is shown

Since 0.2.3 the plugin offers a small view in Bukkit's services manager, so that other plugins never see more than the player does (an edit plugin that reads the world for him, a clipboard copy, a preview):

```java
var reg = Bukkit.getServicesManager().getRegistration(at.esoren.vystormantixray.api.AntiXrayView.class);
AntiXrayView view = reg == null ? null : reg.getProvider();
int[] shown = view.shownSection(player, world, chunkX, sectionY, chunkZ); // null: he sees all of it as it is
```

- `shownSection` answers for one 16 x 16 x 16 section: null when nothing in it is hidden from the player, otherwise 4096 entries (cell index `(y & 15) << 8 | (z & 15) << 4 | (x & 15)`): -1 where he sees the real block, otherwise the id of the block he is shown there (stone or deepslate below the ground, the floor material in a closed room above it). Ids are those of Vystorm Core's shared state table (`api.blocks().states()`). For a chunk his client does not hold, the answer is what a freshly sent chunk would show him; with `player` null, what it shows any masked player (for someone who is offline).
- `hides(player, world)` says whether anything of that world is hidden from him now; players with `/antixray see` on and worlds that are not protected get false, and so does everyone while the protection is off. `active()` says whether the protection runs at all.
- `restoring(world, chunkX, chunkZ, count, x, y, z, afterIds)`: call it right before a bulk write that may restore hidden blocks (an undo). Every player who sees one of those cells gets its stone instead; what faces an open space he sees is shown for real when the edit is done.
- `edited(editId)`: the bulk edit with that id (the id of its `BlocksEditedEvent` chunks) wrote all its chunks; what it exposed is revealed now instead of a second after its last chunk.
- Call everything on the server thread, when you read the world (for example together with a chunk snapshot): what a player is shown changes while he walks and digs.
- The view is registered while the plugin is enabled, also when the protection is off or the plugin stays off on this server (then nothing is hidden). Check `apiVersion()` (1 in 0.2.3) if you need a later addition. Look the class up by name if your plugin must also run without AntiXray.

## For server owners: cost

All numbers below come from the developer's test machine. Measured on Purpur 26.2 and 26.3 test servers without players: rewriting a chunk took about 0.5 ms (median; 1 to 2 ms at the 95th percentile). On a live server this runs on the network threads, once per chunk and masked player, not on the main thread. A reveal when walking into a cave cost about 12 ms on the main thread for 1700 blocks; the searches run on two background threads. Numbers with real players are not measured yet, and the plugin has not been tested with many real players at once.

Spigot 26.3 and 26.2 (0.1.2), with a test connection that logs in like a player and receives about 1,000 chunks through the server's real network path: rewriting a chunk on the network threads took about 0.14 ms (median) and 0.6 to 0.9 ms (95th percentile); server ticks with the protection on were no slower than with it off (3 to 5 ms in both cases on the test machine). This test connection draws nothing, so the masked world has not yet been looked at in a game client on Spigot.

## Build

Set `JAVA_HOME` to JDK 25. Use Core 0.79.1 to compile the packet-view integration. The runtime minimum is 0.71.0. Supply the libraries directory of a Paper 1.20.6 installation, including its Paper API and transitive dependencies, for the compatibility compilation.

```sh
./gradlew build --no-daemon -q -PvystormCoreJar=/path/to/Vystorm_Core-0.79.1.jar -Ppaper1206Libraries=/path/to/paper-1.20.6/libraries
```

The plugin's name is set in `gradle.properties` (`pluginName`).

## License

Copyright (c) 2026 Esoren / Vystorm

Licensed under the GNU General Public License v3.0 (GPL-3.0), see [LICENSE](LICENSE).

## Support

Questions, bug reports and update news: [Vystorm Discord](https://discord.gg/U9DK6Huv7z)
