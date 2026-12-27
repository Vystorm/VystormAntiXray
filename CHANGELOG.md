## 0.7.0 — 2026-12-27

- New languages: Dutch, Polish, Indonesian, Japanese, Korean, Turkish, Vietnamese and Greek. All texts are translated, 16 languages in total. Players get the language of their Minecraft client automatically or pick one with `/language`. Vystorm Core 0.92.0 has the same languages for its own menus and the language selection.

## 0.6.2 — 2026-12-26

- A player's anti-xray memory is loaded only after ban and whitelist plugins have decided about the login, and only when the login stays allowed. Before, a login that another plugin refused afterwards still loaded the memory, which then stayed loaded for nothing.

## 0.6.1 — 2026-12-22

- config.yml: every setting now has a short explanation in plain English, which the config editor (/vadmin config) shows as well. No setting, default or behaviour changed, and an existing config.yml is kept as it is.

## 0.6.0 — 2026-12-20

- `/antixray menu`: the switches and the protected worlds now come first, the long status lines below them. A "Return to hub" button at the bottom leads back to `/vadmin`, as in the chest menu. The section heading reads "Switches".
- The Players button has a player head icon.
- Players view: the list no longer repeats the "Players" heading under the page title, and "Back" sits at the bottom of the screen.
- The personal "I see the real world" screen has its hub button at the bottom as well.

## 0.5.2 — 2026-12-17

- Inside: the code is split into smaller parts by feature, the way Vystorm Core is. Commands, permissions, configs and saved data stay exactly the same.
- Requires Vystorm Core 0.88.0 or newer (0.88.1 or newer on Folia).

## 0.5.1 — 2026-12-16

- The anti-xray is on right after installing: `protection.enabled` is now `true` by default, so ores and caves are masked without `/antixray on`. Chunks are surveyed as they load; pre-computing your worlds with `/vadmin survey start` still takes that work off the first visits. Servers updating from an older version get the protection switched on once as well (it was off there only because of the old default; one console line says so). If you want it off, use `/antixray off` afterwards: that stays off. Your previous file is kept as `config.yml.before-0.5.1`, and a config.yml with a YAML error is never rewritten: the switch-on then waits until the file loads again.

## 0.5.0 — 2026-12-16

- Runs on Folia: ores and caves below the ground are masked and revealed there as on Paper. On Folia it needs Vystorm Core 0.88.1 or newer (Core's world survey runs on Folia from that version); with an older Core the masking stays off there, with one console line and the reason in `/antixray status`. Paper, Purpur and Spigot work as before and keep Vystorm Core 0.88.0 as the minimum; all of the plugin's scheduling now goes through Vystorm Core.
- Requires Vystorm Core 0.88.0 or newer.
- `/antixray status` shows what the anti-xray costs the server: the main-thread milliseconds per second of its repeating work over the last minute, the share of the server's time and the milliseconds per masked player.

## 0.4.2 — 2026-12-09

- Minecraft 26.4 (Paper 26.4): the plugin no longer switches itself off there. 26.4 stores one biome per block in the chunk data; the plugin reads that layout from the server, and its start check with a real chunk still decides whether the protection runs. Later 26.x versions are tried the same way and stay off with a console line when that check fails. With a Vystorm Core older than 0.84.0 it uses its own packet handlers there (Core's packet view runs on 26.4 from Core 0.84.0).

## 0.4.1 — 2026-12-07

Menus, confirmations and a list of smaller fixes. Requires Vystorm Core 0.71.0 or newer (free).

### Menus and commands

- Open your menu with `/antixray` or `/vantixray`. Staff find their own timed real-world switch in Core's player menu (`/vmenu`), administrators open Anti-Xray from Core's admin menu (`/vadmin`).
- The Players chest lists every online player with search and pages; the protected worlds are paged too. The chest says why switching on failed and checks permissions again on every click.
- Confirmation before revealing nearby blocks to a player (`/antixray reveal-all <player> confirm`), clearing everybody's discoveries (`/antixray forget all confirm`) or switching off the last protected world. Forgetting a player who is named "All" clears only that player. Commands suggest players and states and reject mistyped switches.
- `/antixray prepare <radius>` starts Core's survey around the spawn of every protected world in one go (running and paused survey jobs are kept); `/antixray status` shows the combined progress, and conflicts are named when you switch protection on.
- Staff can extend a running timed inspection (`/antixray see`). New setting `see.reminder-seconds` (default 0: the action bar reminder shows only when the view starts and in its last minute).
- Administrators get a notice in game when the live packet check switches protection off.

### Protection

- New setting `protection.excluded-worlds`: while `protection.worlds` is empty (= every world), the worlds listed here are left out and worlds loaded later stay protected. `/antixray world <world> off` now writes this list.
- New installs send a chunk whose survey is not ready yet at once, with everything below the top blocks hidden, and correct it when the survey arrives (`hold-millis` default 0, was 1000). Existing configs keep their value.
- Hidden mobs, items and players come back when entity hiding is switched off. Reveals handle the cells around the player and the view ahead first, doors are refreshed after their cooldown, and the rest of a large explosion is revealed too.
- Discoveries that are not saved yet survive a reconnect or a failed write, and a staff inspection no longer loses them. Empty and expired files are removed.
- After a protection change the chunks around each player are refreshed nearest first, within a shared budget per tick. A failing packet filter in a world that is left out no longer disconnects players there.
- The Players list takes the world scope and repair overrides into account.

## 0.3.0 — 2026-12-02

- **Ready for Vystorm Core's shared packet handlers.** With Vystorm Core 0.73.0 or newer the plugin can mask through Core's packet view: Core's one pair of handlers in each player's connection, which later plugins that change what players see (for example a snow cover sent only to the client) share with anti-xray, so each chunk is read and written once instead of once per plugin. Players get the same blocks, light and hidden objects either way, including what 0.2.1 to 0.2.3 added (undoing a large edit, what an edit opens up, the view for other plugins). `/antixray status` names which handlers are in use.
- **For now the plugin keeps its own handlers** whenever Vystorm Core can show preview blocks that exist only on one player's screen (portal views; every Core with the packet view can): Core's packet view cannot yet let such a preview pass below ground, and 0.2.2 promised that it does. So on your server nothing changes until a later Core allows it. The start option `-Dvystormantixray.coreView=true` uses Core's packet view anyway (previews below ground then show only when they arrive one block at a time); `-Dvystormantixray.ownHandlers=true` always keeps the own handlers.
- Nothing else changes: same settings, same permissions, same masking. Still needs Vystorm Core 0.71.0 or newer.

## 0.2.3 — 2026-11-29

- **Undoing a large edit no longer shows what was hidden.** When a plugin that edits large areas through Vystorm Core undid an edit and put back a cave wall, a filled-in room or a block of stone with ores in it, the ores and other hidden blocks it restored arrived on the screens of players who had seen that space open, and they stayed there although the place was closed again. Such a restore now hides the cells it writes from every player who saw them first: they get stone (deepslate deep down) at once, and only the cells that face an open space the player can see are shown for real when the edit is done. Measured on a test server: after undoing a 576-block room cut into stone with ore in it, 114 restored ores were visible inside the closed stone before, 0 now.
- **What a large edit opens up is shown at once.** A room or tunnel cut out with a bulk edit (any plugin that edits through Vystorm Core) is revealed for every player who sees where it starts, with its walls, as soon as the edit is done, like digging by hand; the blocks behind the walls stay hidden. Before, it came with the next look-around (up to a second) and only near the player.
- **For other plugins: a view of what a player is shown.** Plugins can ask, for a player and a 16 x 16 x 16 section, which blocks are hidden from him and which block he is shown there instead (`at.esoren.vystormantixray.api.AntiXrayView` in Bukkit's services manager, see the README). An edit plugin can use it so that a player's edits only see what he sees (replacing stone with air also removes the ores that looked like stone to him, a copy contains stone where he saw stone). Players with `/antixray see` on get the real world there too.
- Nothing else changes: same settings, same permissions, same masking. Still needs Vystorm Core 0.71.0 or newer; the previews of other plugins pass below ground with Core 0.72.0 or newer, as in 0.2.2.

## 0.2.2 — 2026-11-28

- **Portal views and other Vystorm preview blocks are no longer hidden below ground.** Plugins such as Vystorm Portals show a player blocks that exist only on his screen (the view through a portal into its destination, its dark frame). Below the player's ground the anti-xray took them for real block changes in hidden places and threw most of them away, so a portal view showed stone where the other side has a cave or lower ground. Now such a block passes when Vystorm Core confirms it is one of its preview blocks for that player at that spot. Needs Vystorm Core 0.72.0 or newer; with Core 0.71.x everything works as before.
- When a preview ends (you walk away from the portal), a hidden spot gets its stone back, never the real block, so a portal view cannot be used to look at hidden ores or caves.
- Nothing else changes: same settings, same permissions, same masking.

## 0.2.1 — 2026-11-28

- **Test mode removed.** It was there to try the plugin on one player before switching it on; the plugin is tested now. Gone: `/antixray test <player> [on|off]`, the Test mode section of `/antixray menu`, the Test mode button and state in its Players view and in the chest menu, and "test mode" in `/antixray status`. `/antixray test` now answers "Unknown subcommand". While the master switch is off, nobody is masked; `/antixray on` switches it on for everyone and `/antixray see` still shows you the real world for comparison.
- The Players view keeps See real world, Reveal all, Reset view and Forget seen; in the chest menu they close up in the bottom row. The Forget seen button has a shorter name in German, Italian, Portuguese and Russian, so it fits its screen tile.
- Nothing else changes: same settings, same permissions, same startup self-test. Your old `config.yml` loads as it is (test mode never had a setting or a file).

## 0.2.0 — 2026-11-27

- **Players view in the admin menu.** `/antixray menu` has a new **Players** button: it lists every online player with his state (masked, everything revealed, real world, test mode, real world switched on) and, for the player you choose, the buttons **Test mode**, **See real world**, **Reveal all** (asks before it runs) and **Reset view**. Until now these needed `/antixray test|see|reveal-all|reset <player>`. The buttons run the same code as the commands, answer with the same chat lines and write the same log lines; the commands stay as they are. It works as a screen menu and as the chest menu (chest: click a head to choose the player, the buttons are in the bottom row, Reveal all needs a second click).
- The plugin tells Vystorm Core its Spigot page, so Core's update check can name a newer version of the plugin.
- **Nothing above the ground is sent as stone any more.** A large tree (for example a CustomTrees giant with a wide crown) was wrapped in stone for players further away, and a player standing under it could be invisible to them: the survey counts logs as a roof, so the air under a wide crown was taken for a closed room. Trees are now looked through: logs, leaves, huge mushrooms and mangrove roots under a crown never cover anything, so the trunk, the crown and everything under it are always real. (Only where leaves lie above and the spot is not far below the land around it: a log cabin without leaves on its roof, or a pit capped with logs and leaves, stays hidden as before.) The same holds for chunks at the edge of the view that go out before their survey (they used to hide everything below the topmost leaf). A room above the ground that a player can look into (a window, glass, panes, bars, fences, an open door or trapdoor) is now real at once for everyone, with its contents, at any distance; opening a door shows the room behind it within a moment. A closed room (no see-through opening, closed doors) stays hidden and is filled with its own floor material instead of stone: a plank floor fills it with planks, every storey with its own floor (never with ores, valuable blocks, blocks with contents or light sources); walls, roof and doors are real. Seen from outside through a gap, such a room looks solid. Underground nothing changes: caves, ores and buried rooms are still stone; a space dug into the ground and covered with planks or cobblestone counts as underground too.
- **What a player has seen stays seen.** Caves, rooms and tunnels a player has had revealed stay revealed for him when he comes back: after walking away, a relog or a restart the chunk arrives with them real at once instead of stone that is uncovered again step by step. Kept per player id in `plugins/VystormAntiXray/seen/` (`memory.max-chunks` 4096 chunks per player, oldest first out; `memory.max-days` 30 days without a visit, 0 = forever). Safe direction: when a block in the chunk or in a chunk next to it is placed, broken, blown up, pushed or edited after the player left (a room sealed, a wall broken, a chest placed), the memory of that chunk is forgotten; the plugin keeps the time of the last such change per chunk in `seen/edits.bin`. The real world (`/antixray see`) and Reveal all are never remembered. New: `/antixray forget <player|all>`, a Forget seen button in the Players view, the switch `memory.enabled` (on), a line in `/antixray status`.
- **No more dark blocks when digging.** Breaking a block next to hidden ones sent the light of the uncovered spot from before the break (the block was not even removed yet), and since the server sends no light after a block change to a player inside his view, the dug spot and the blocks around it stayed dark on his screen until the chunk was loaded again (near the surface, in torch-lit tunnels, toward lit caves; deep underground everything is dark anyway). The light of a reveal next to a block change now goes out two ticks later, when the server has lit the change, and once more half a second after that; reveals far from any change keep sending their light at once. Hidden blocks still get no light.
- When the plugin stops (server stop, reload, re-enable), mobs and players it had hidden from someone are shown again; before, a reload could leave a player invisible to another until one of them joined again.
- Same defaults, same permissions (the view needs `vystormantixray.admin`, like the admin menu).

## 0.1.2 — 2026-11-24

First public release. It contains everything listed under 0.1.0 and 0.1.1, which were never released on their own.

- **Needs Vystorm Core 0.71.0 or newer**, the first public Core with the world survey. With an older Core the plugin loads, stays off and names the Core version it needs in one console line.
- `/antixray world <world> on` while every world is protected (an empty `protection.worlds`) no longer narrows the protection to that one world; it stays on for every world. Switching off the last protected world switches the protection off, because an empty list means every world.
- **Runs on Spigot 26.3 and 26.2** as well as on Paper and Purpur 26.2 and 26.3. Spigot gets the same protection, the same commands and the same startup self-test: the plugin checks with a real chunk that it reads and writes this server's chunk format exactly and stays off with one console line if anything differs.
- On older servers (for example Paper 1.20.6) it still loads, stays off and says in one console line which servers it supports.
- Nothing changes on Paper and Purpur in normal operation: the same masking, reveals and budgets.
- **Safer error paths on every server.** A chunk, light or section update of a protected world that cannot be rewritten is no longer sent unchanged and no longer switches the protection off for everyone: that one packet is not sent (a chunk is asked again from the server), and the console gets one line per kind and minute. Only the self-test switches the plugin off: at start, and when it runs again after such a packet and fails too.
- A player who changes worlds while chunks of the old world still wait for their survey: those chunks are masked for the old world (they used to be read with the new world's height, which switched the protection off).
- After a player was sent back to the configuration phase and returned (`/debugconfig`), mobs and players in hidden places were sent to him again, because the server puts its bundle handler back in front of the plugin's handler; the plugin now moves its handler back behind it.
- `/reload`, a plugin re-enable or a repeated join of the same connection now replaces the plugin's handlers with fresh ones bound to the current player state; players who were online before the plugin started get their chunks again masked. Packets the handlers still held go out in order when the plugin stops, instead of being dropped.
- A server stop or reload no longer sends every masked player his chunks unmasked on the way out; the clients keep the masked chunks, and the plugin sends them again masked when it starts.
- A player whose connection cannot get the plugin's handlers is tried again three times and then disconnected if he is to be masked, instead of getting the real world.
- The byte side checks the packet id of every buffer: a handler that another plugin adds in between can no longer make it rewrite the wrong packet (which switched the protection off) or let a chunk through unmasked, and chunk packets written as raw bytes past the encoder are masked too.
- Tested without a game client on Spigot 26.3 and 26.2: the startup self-test passes, the server-side test area passes all 26 checks, and a test connection that logs in like a player got about 1,000 chunks through the real network path. Every chunk decoded exactly; with the protection on every hidden block arrived as stone, deepslate or the fill block, and with `/antixray see` every block arrived as in the world.

## 0.1.1 — not released (part of 0.1.2)

- **The rule for admins changed.** Nobody is exempt from the masking any more: ops, admins and players in spectator mode get the masked world like every player, and spectators reveal nothing. `vystormantixray.bypass` and `vystormantixray.spectator` are gone and exempt nobody; players who are still granted them are named once per start in the console.
- New: `/antixray see` (permission `vystormantixray.see`, op by default) switches the real world on for yourself. While it is on, the action bar reminds you, `/antixray status` lists everyone who has it on and the log gets one line when it goes on and one when it goes off. It ends when you leave, on a restart (it is never saved) and after `see.max-minutes` (default 30, 0 = no limit); then you are masked again at once. `/antixray see <player> [on|off]` switches it for another player from the console or with `vystormantixray.admin`. The admin menu has the same switch with the minutes left.
- `/antixray reveal-all <player>` stays the one-time repair for one player (logged); it gives nothing lasting.
- README: a lit room behind a closed wall or door can show as a faint glow on the visible blocks next to it (contents, shape and ores stay hidden).

## 0.1.0 — not released (part of 0.1.2)

- First version, for Paper and Purpur 26.2 and 26.3 with Vystorm Core 0.68.0 or newer. On Spigot and Paper 1.20.6 the plugin loads, stays off and says why in one console line.
- Everything below the surface is sent as stone (deepslate below y 0, netherrack in the Nether, end stone in the End); caves and rooms appear when a player reaches them or can see them, digging shows a cave at once, and chests, mobs and other players in hidden places are not sent. The world is never changed.
- Ships **switched off**. Try it on one player with `/antixray test <player>`, then `/antixray on`. `/antixray status` shows what it does, `/antixray reveal-all <player>` is the repair for one player, `/antixray off` gives everyone the real world back at once.
- At every start the plugin checks with a real chunk that it reads and writes this server's chunk format exactly; on any difference it stays off and says why.
- Admin menu (`/antixray menu`), switches in `/vadmin features`, texts in seven languages.
- Tested on Purpur 26.2 and 26.3 test servers without a game client: a test area with a sealed cave, a cave with a mouth, a room across a section border and a room behind one wall: every hidden block arrived as stone or deepslate with light 0, no chest of a hidden room was sent, walking to the cave mouth revealed the whole room (1001 of 1001 blocks) and nothing of the sealed caves, digging through the wall revealed all of the room behind it at once.
