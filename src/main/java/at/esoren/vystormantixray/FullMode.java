package at.esoren.vystormantixray;

import Vystorm.vystorm_core.API;
import Vystorm.vystorm_core.CoreApi;
import Vystorm.vystorm_core._coreMethods.eventRegulator.EventStage;
import Vystorm.vystorm_core.commands.Arg;
import Vystorm.vystorm_core.commands.CommandSpec;
import Vystorm.vystorm_core.lang.Lang;
import Vystorm.vystorm_core.survey.ChunkSurvey;
import Vystorm.vystorm_core.survey.OpenChunk;
import at.esoren.vystormantixray.mask.MaskBuilder;
import at.esoren.vystormantixray.mask.ViewChunk;
import at.esoren.vystormantixray.mask.ViewerState;
import at.esoren.vystormantixray.platform.Filter;
import at.esoren.vystormantixray.platform.Nms;
import at.esoren.vystormantixray.platform.Platform;
import at.esoren.vystormantixray.platform.SelfTest;
import at.esoren.vystormantixray.platform.Sender;
import at.esoren.vystormantixray.platform.Tap;
import at.esoren.vystormantixray.reveal.RevealQueue;
import at.esoren.vystormantixray.reveal.RevealSearch;
import at.esoren.vystormantixray.reveal.SurveyCells;
import at.esoren.vystormantixray.reveal.WorldCells;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Anti-xray on Vystorm Core's world survey: everything below the surface goes to the client as stone (deepslate
 * below y 0); rooms, caves and interiors are revealed when the player really gets there. The world is never changed.
 * Paper, Purpur and Spigot 26.2 and newer 26.x in this version; anywhere else the plugin stays off and says why.
 */
public final class FullMode implements Listener {
    final JavaPlugin owner;

    FullMode(JavaPlugin owner) {
        this.owner = owner;
    }

    static final String ADMIN = "vystormantixray.admin", SEE = "vystormantixray.see";
    /** Nodes that exempted players in 0.1.0; read only to tell owners who still grant them that they do nothing now. */
    static final List<String> OLD_NODES = List.of("vystormantixray.bypass", "vystormantixray.spectator");
    /** Minimum Vystorm Core: the world survey with masks at chunk load and openCells().request. */
    static final String MIN_CORE = AntiXrayPlugin.MIN_CORE;

    private API core;
    private Lang lang;
    volatile Settings settings = Settings.DEFAULT;
    /** Why the plugin does nothing (null while it works). */
    private volatile String offReason;
    private String selfTest = "not run";
    private String startupDiagnosis = "startup-failure";
    private boolean bitsetBytes;
    private Nms nms;
    private Filter filter;
    private Sender sender;
    /** Core client blocks at hidden cells (null on a Core without them: such updates are dropped, as before). */
    private ClientBlocksHook clientBlocks;
    /** The seen memory's files (null before the start). */
    private SeenStore seenStore;
    private Engine engine;
    /** Vystorm Core's packet view when it runs the handlers (Core 0.73.0+); null: the own handlers of {@code platform}. */
    private PacketPath corePath;
    final Stats stats = new Stats();
    /** Main-thread time of the repeating work, for the cost line of /antixray status. */
    final Cost cost = new Cost();
    final Map<UUID, Viewer> viewers = new ConcurrentHashMap<>();
    /** /antixray see: never saved, so a restart starts with nobody. */
    final SeeToggles see = new SeeToggles();
    private ExecutorService workers;
    private AutoCloseable listening;
    private final Map<Map.Entry<UUID, Long>, Boolean> cellsAsked = new ConcurrentHashMap<>();
    private AdminMenu menu;
    private long started;
    /** The plugin's Core task group (null while Core is missing); closed in onDisable. */
    private Vystorm.vystorm_core.schedule.TaskGroup tasks;
    Vystorm.vystorm_core.schedule.TaskGroup tasks() { return tasks; }

    // ---- lifecycle ------------------------------------------------------------------------------------------------

    public void onEnable() {
        owner.saveDefaultConfig();
        java.io.File configFile = new java.io.File(owner.getDataFolder(), "config.yml");
        if (!DefaultOnMigration.readable(configFile)) {
            // a config with a YAML error loads as defaults only; saving it would overwrite the admin's text
            owner.getLogger().warning("config.yml has an error, so the one-time switch-on of 0.5.1 waits until the file loads again; the file was not changed.");
        } else if (DefaultOnMigration.apply(owner.getConfig())) {
            DefaultOnMigration.keepCopy(configFile);
            owner.saveConfig();
            owner.getLogger().info("Anti-xray 0.5.1: the protection is now on by default and was switched on once; /antixray off switches it off. The previous file is kept as config.yml.before-0.5.1.");
        }
        settings = Settings.read(owner.getConfig());
        boolean coreOk;
        try { coreOk = CoreApi.atLeast(MIN_CORE) && CoreApi.has("world-survey"); } catch (LinkageError old) { coreOk = false; }
        if (!coreOk) {
            String found;
            try { found = CoreApi.VERSION; } catch (LinkageError old) { found = "an older version"; }
            off("Vystorm Core " + MIN_CORE + " or newer is needed (it brings the world survey; installed: " + found + "); the plugin stays off until Core is updated.");
            return;
        }
        core = CoreApi.api().orElseThrow();
        tasks = core.tasks().of(owner, "antixray");
        core.admin().updates().spigot(owner, 140874);
        lang = core.lang().register(owner);
        registerSettings();
        registerCommands();
        // the view for other plugins (VystormBuild): registered while the plugin is enabled, also when it stays off
        try {
            view = new ViewService(this, core.blocks().states());
            owner.getServer().getServicesManager().register(at.esoren.vystormantixray.api.AntiXrayView.class, view, owner, org.bukkit.plugin.ServicePriority.Normal);
        } catch (RuntimeException | LinkageError failure) { owner.getLogger().warning("Anti-xray: the view for other plugins is not offered (" + failure + ")."); }
        try { menu = new AdminMenu(this, core.gui().panels()); menu.register(); }
        catch (RuntimeException | LinkageError failure) { owner.getLogger().fine("Admin menu not registered: " + failure); }
        String platform = Platform.check();
        if (platform != null) { startupDiagnosis = "unsupported-server"; off(platform); return; }
        // Folia: Vystorm Core's world survey runs on region threads from Core 0.88.1 on (0.88.0 keeps it off there)
        if (core.tasks().regionThreaded() && !CoreApi.atLeast(FOLIA_CORE)) {
            startupDiagnosis = "folia-server";
            off("this server runs Folia, where the anti-xray needs Vystorm Core " + FOLIA_CORE + " or newer (its world survey runs on Folia from that version; installed: " + CoreApi.VERSION + "); the plugin stays off until Core is updated.");
            return;
        }
        try { nms = Nms.load(); }
        catch (ReflectiveOperationException | RuntimeException | LinkageError e) { off("this server's internals differ from Paper, Purpur and Spigot 26.2 to 26.4 (" + e + "); the plugin stays off."); return; }
        // the start reads the spawn chunk: on its region's thread on Folia, the next tick of the main thread elsewhere
        World first = Bukkit.getWorlds().get(0);
        Location spawn = first.getSpawnLocation();
        tasks.region(first, spawn.getBlockX() >> 4, spawn.getBlockZ() >> 4, this::start);
    }

    /** Folia needs Vystorm Core's world survey on region threads (Core 0.88.1); Paper, Purpur and Spigot keep {@link #MIN_CORE}. */
    static final String FOLIA_CORE = "0.88.1";

    /**
     * Runs {@code work} at once when this thread owns the chunk (always on the main thread of Paper, Purpur and
     * Spigot), otherwise on the next tick of the chunk's region thread (Folia). True when it ran at once.
     */
    boolean atChunk(World w, int cx, int cz, Runnable work) {
        if (tasks == null) { work.run(); return true; } // no Core task group (unit tests): the caller's thread
        if (Vystorm.vystorm_core.schedule.TaskGroup.owns(new Location(w, (cx << 4) + 8, 0, (cz << 4) + 8))) { work.run(); return true; }
        tasks.region(w, cx, cz, work);
        return false;
    }

    /** Runs {@code work} at once on the player's own thread (always on Paper's main thread), otherwise on his next tick (Folia). */
    void forPlayer(Player p, Runnable work) {
        if (tasks == null) work.run(); // no Core task group (unit tests): the caller's thread
        else tasks.runFor(p, work);
    }

    private void off(String why) {
        if (offReason != null) return;
        offReason = why;
        owner.getLogger().warning("Anti-xray is OFF: " + why);
    }

    String diagnosis(CommandSender sender) {
        return lang.plain(sender, offReason != null && offReason.startsWith("switched itself off") ? "live-failure" : startupDiagnosis);
    }

    String offReason() { return offReason; }

    Lang lang() { return lang; }

    API core() { return core; }

    /** True while the protection can work (started, not off). */
    boolean running() { return offReason == null && engine != null; }

    Engine engine() { return engine; }

    Nms nms() { return nms; }

    /** The view other plugins get (null before onEnable got that far). */
    private ViewService view;

    AdminMenu menu() { return menu; }

    /**
     * Server thread, first tick (Folia: the spawn chunk's region thread): self-test, then the survey, the connections
     * and the timers. On Folia the timers run on the global region thread and hand every read of blocks, chunks and
     * entities to the thread that owns them ({@link #atChunk}, {@link #forPlayer}).
     */
    private void start() {
        try {
            World first = Bukkit.getWorlds().get(0);
            Location spawn = first.getSpawnLocation();
            first.getChunkAt(spawn.getBlockX() >> 4, spawn.getBlockZ() >> 4);
            var tables = nms.tables();
            if (!tables.hasTerrain())
                owner.getLogger().warning("Anti-xray: the terrain kinds of the blocks could not be read (" + nms.terrainProblem
                        + "); trees are not looked through and hidden cells above the ground are sent as the fill block.");
            SelfTest.dumpDir = owner.getDataFolder().toPath();
            SelfTest.Result st = SelfTest.run(nms, tables, first, spawn.getBlockX() >> 4, spawn.getBlockZ() >> 4, fill(first));
            selfTest = st.summary();
            bitsetBytes = st.bitsetBytes();
            owner.getLogger().info("Self-test " + selfTest);
            engine = new Engine(tables, stats, why -> {
                off("switched itself off: " + why);
                tasks.now(() -> {
                    for (Viewer v : viewers.values()) unmask(v, true);
                    for (Player p : Bukkit.getOnlinePlayers()) if (p.hasPermission(ADMIN)) lang.send(p, "live-failure");
                });
            });
            engine.holdNanos = settings.holdMillis() * 1_000_000L;
            engine.hideEntities = settings.entities();
            engine.warnings = line -> owner.getLogger().warning(line);
            seenStore = new SeenStore(core, owner.getDataFolder().toPath().resolve("seen"), owner.getLogger());
            applyMemory();
        } catch (Throwable failure) {
            startupDiagnosis = "format-failure";
            selfTest = "FAILED: " + failure;
            off("the self-test with a real chunk failed (" + failure + "); nothing is masked.");
            owner.getLogger().log(Level.WARNING, "Self-test", failure);
            return;
        }
        filter = new Filter(nms, engine, bitsetBytes);
        sender = new Sender(nms, stats, (world, x, z) -> engine.edits.lastAround(world, x, z));
        // Core 0.72.0+: fake blocks other plugins show a player (portal views, previews) pass below his ground too
        boolean cb;
        try { cb = CoreApi.has("client-blocks"); } catch (LinkageError old) { cb = false; }
        if (cb) {
            try { clientBlocks = new ClientBlocksHook(core, nms::dataId, stats, line -> owner.getLogger().warning(line)); }
            catch (RuntimeException | LinkageError e) { owner.getLogger().warning("Anti-xray: Vystorm Core's client blocks are not used (" + e + ")."); }
        }
        corePath = viaCore(clientBlocks != null) ? CoreViewHook.start(this, core, engine, nms, settings.holdMillis()) : null;
        if (corePath == null && clientBlocks != null && packetView()) owner.getLogger().info("Anti-xray keeps its own handlers: Vystorm Core's packet view cannot pass Core client blocks (portal views) below ground yet.");
        if (corePath != null) owner.getLogger().info("Anti-xray " + corePath.describe() + "; its own handlers stay out of the connections.");
        workers = Executors.newFixedThreadPool(2, r -> { Thread t = new Thread(r, "VystormAntiXray search"); t.setDaemon(true); return t; });
        for (World w : Bukkit.getWorlds()) addWorld(w);
        core.survey().require(owner);
        listen(0);
        owner.getServer().getPluginManager().registerEvents(this, owner);
        var stages = core.priority().stages();
        stages.handle(owner, org.bukkit.event.player.PlayerTeleportEvent.class, EventStage.PROTECT, this::beforeTeleport);
        stages.handle(owner, BlockBreakEvent.class, EventStage.OBSERVE, this::broken);
        stages.handle(owner, EntityExplodeEvent.class, EventStage.OBSERVE, e -> exploded(e.getLocation().getWorld(), e.blockList()));
        stages.handle(owner, BlockExplodeEvent.class, EventStage.OBSERVE, e -> exploded(e.getBlock().getWorld(), e.blockList()));
        // the seen memory's edit log: every way a block of a remembered place can change
        stages.handle(owner, org.bukkit.event.block.BlockPlaceEvent.class, EventStage.OBSERVE, e -> edited(e.getBlock()));
        stages.handle(owner, org.bukkit.event.block.BlockPistonExtendEvent.class, EventStage.OBSERVE, e -> { edited(e.getBlock()); for (Block b : e.getBlocks()) edited(b); });
        stages.handle(owner, org.bukkit.event.block.BlockPistonRetractEvent.class, EventStage.OBSERVE, e -> { edited(e.getBlock()); for (Block b : e.getBlocks()) edited(b); });
        stages.handle(owner, org.bukkit.event.entity.EntityChangeBlockEvent.class, EventStage.OBSERVE, e -> edited(e.getBlock()));
        cost.start();
        tasks.timer(1, 1, cost.timed(this::tick));
        tasks.timer(2, 2, cost.timed(this::eyes));
        tasks.timer(5, 5, cost.timed(this::entities));
        tasks.timer(10, 10, cost.timed(this::slow));
        tasks.timer(20, 20, cost.timed(this::decideAll));
        tasks.timer(40, 40, cost.timed(this::seeTick));
        tasks.timer(1200, 1200, this::reportFailures);
        tasks.timer(6000, 6000, () -> saveSeen(false));
        tasks.timer(1200, 72000, () -> {
            if (!settings.memory()) return;
            long age = settings.memoryMaxDays() * 86_400_000L;
            long cutoff = age == 0 ? 0 : System.currentTimeMillis() - age;
            seenWriter.execute(() -> seenStore.retire(cutoff));
        });
        // players already online (a plugin reload or re-enable) hold chunks sent without this filter: masked ones get them again
        for (Player p : Bukkit.getOnlinePlayers()) forPlayer(p, () -> { if (p.isOnline()) join(p, true); });
        started = System.currentTimeMillis();
        if (!settings.protection()) owner.getLogger().info("Anti-xray is installed and switched OFF. Switch it on for everyone with /antixray on.");
    }

    /**
     * Whether to mask through Vystorm Core's packet view: when this Core has it (capability {@code packet-view}), the
     * start option {@code -Dvystormantixray.ownHandlers=true} does not ask for the own handlers, and nothing the own
     * handlers do would be lost. Core's view judges single block and section updates by position only, so a Vystorm
     * Core client block (a portal view) that comes in a section update at a hidden cell cannot be told from a real
     * block there: while Core client blocks are in use ({@code clientBlocks}) the own handlers stay, unless the start
     * option {@code -Dvystormantixray.coreView=true} asks for Core's view anyway (comparisons, servers without previews).
     */
    static boolean viaCore(boolean clientBlocks) {
        if (!packetView() || Boolean.getBoolean("vystormantixray.ownHandlers")) return false;
        return !clientBlocks || Boolean.getBoolean("vystormantixray.coreView");
    }

    /** Whether this Core has the packet view (0.73.0+). */
    static boolean packetView() {
        try { return CoreApi.has("packet-view"); }
        catch (LinkageError old) { return false; }
    }

    /** Sends a viewer his chunks again (through Core's view or the own handlers, masked or real as decided now). */
    private record Refresh(Viewer viewer, UUID world, Iterator<Long> chunks) {}
    /** Viewers whose chunks go out again, oldest first; guarded by itself (commands and Folia's threads add to it). */
    private final java.util.LinkedHashMap<UUID, Refresh> refreshes = new java.util.LinkedHashMap<>();

    void refreshChunks() {
        for (int budget = 0; budget < 16; budget++) {
            Refresh work;
            long key;
            synchronized (refreshes) {
                if (refreshes.isEmpty()) break;
                work = refreshes.pollFirstEntry().getValue();
                Viewer v = work.viewer();
                Player player = v.player;
                if (viewers.get(v.id) != v || !player.isOnline() || !work.world().equals(player.getWorld().getUID())
                        || !work.chunks().hasNext()) continue;
                key = work.chunks().next();
                if (work.chunks().hasNext()) refreshes.put(v.id, work);
            }
            Viewer v = work.viewer();
            Player player = v.player;
            // the chunk goes out from the player's own thread (Folia); at once on the main thread elsewhere
            forPlayer(player, () -> {
                if (corePath != null) corePath.resend(player, key);
                else if (v.heldChunks.contains(key)) sender.resend(v, player.getWorld(), ViewerState.keyX(key), ViewerState.keyZ(key));
            });
        }
    }

    int resend(Viewer v, Player p) {
        Set<Long> held = corePath == null ? v.heldChunks : corePath.held(p);
        int x = p.getLocation().getBlockX() >> 4, z = p.getLocation().getBlockZ() >> 4;
        List<Long> nearby = new ArrayList<>(held);
        nearby.sort(java.util.Comparator.comparingDouble(k -> Math.hypot(ViewerState.keyX(k) - x, ViewerState.keyZ(k) - z)));
        synchronized (refreshes) { refreshes.put(v.id, new Refresh(v, p.getWorld().getUID(), nearby.iterator())); }
        return nearby.size();
    }

    /** Core could not reach a player's connection (three tries): a player who is to be masked is disconnected. */
    void notTappedByCore(Player p, String why) {
        Viewer v = viewers.get(p.getUniqueId());
        if (v != null) { v.tapped = false; v.masked = false; }
        if (wantMasked(p) && settings.protects(p.getWorld().getName())) {
            recordFailure(why, p.getName(), "disconnected from protected world");
            p.kickPlayer(lang.plain(p, "filter-disconnect"));
        } else recordFailure(why, p.getName(), "admitted without masking");
    }

    public void onDisable() {
        reportFailures();
        if (engine != null && seenStore != null) {
            for (Viewer v : viewers.values()) if (v.player != null) engine.rememberAll(v);
            seenWriter.shutdown(); // the writes asked for before go first
            try { seenWriter.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            saveSeen(true);
        }
        for (SeeToggles.On o : see.all()) seeOff(o.id(), "the plugin stops (server stop or reload)");
        // no real chunks on the way out (a server stop, a reload): the clients keep their masked chunks (a later
        // load masks again and sends them anew; without the plugin they turn real as the chunks reload); what the
        // handlers still hold goes out masked as the filter decides now, then the handlers leave
        if (corePath != null) {
            // Core's view: what it holds goes out masked, then the layer leaves; spawn packets are not judged any more
            for (Viewer v : viewers.values()) v.queue.clear();
            try { corePath.stopping(); corePath.close(); } catch (RuntimeException | LinkageError ignored) { }
        }
        for (Viewer v : viewers.values()) {
            if (v.player == null) continue;
            v.queue.clear();
            try { if (nms != null && corePath == null) Tap.detach(nms.channel(v.player)); } catch (RuntimeException ignored) { }
            // entities hidden from this viewer are shown again: a new instance (reload, re-enable) does not know them
            // and would never show them (another player stayed invisible until he joined again). After the detach: the
            // spawn packets go into the channel's event loop behind the handlers' removal, so the filter never sees them
            try { showAll(v); } catch (RuntimeException ignored) { }
        }
        try { if (listening != null) listening.close(); } catch (Exception ignored) { }
        if (workers != null) workers.shutdownNow();
        if (tasks != null) tasks.close();
    }

    /** require() switches the survey on in the next tick: listen once it runs. */
    private void listen(int attempt) {
        try {
            listening = SurveyHook.listen(core, owner, this::record);
            for (World w : Bukkit.getWorlds())
                for (Chunk c : w.getLoadedChunks()) core.survey().rooms().cached(w, c.getX(), c.getZ()).ifPresent(this::record);
        } catch (IllegalStateException notYet) {
            if (attempt > 200) { off("Vystorm Core's world survey did not start (" + notYet.getMessage() + ")."); return; }
            tasks.later(1, () -> listen(attempt + 1));
        }
    }

    private void record(ChunkSurvey s) {
        WorldMasks wm = engine.world(s.worldId());
        if (wm == null || !wm.put(s)) return;
        if (viewers.isEmpty()) return;
        engine.dirty(s.worldId(), s.chunkX(), s.chunkZ());
        for (int[] o : MaskBuilder.OFFSETS) engine.dirty(s.worldId(), s.chunkX() + o[0], s.chunkZ() + o[1]);
    }

    /** Fill blocks of a world: stone and deepslate in the Overworld, netherrack in the Nether, end stone in the End. */
    int[] fill(World w) {
        int minY = w.getMinHeight(), sections = (w.getMaxHeight() - minY) >> 4;
        return switch (w.getEnvironment()) {
            case NETHER -> MaskBuilder.fill(minY, sections, nms.defaultId("NETHERRACK"), nms.defaultId("NETHERRACK"));
            case THE_END -> MaskBuilder.fill(minY, sections, nms.defaultId("END_STONE"), nms.defaultId("END_STONE"));
            default -> MaskBuilder.fill(minY, sections, nms.defaultId("STONE"), nms.defaultId("DEEPSLATE"));
        };
    }

    private void addWorld(World w) {
        int minY = w.getMinHeight(), sections = (w.getMaxHeight() - minY) >> 4;
        engine.worlds.computeIfAbsent(w.getUID(), id -> new WorldMasks(id, minY, sections, fill(w),
                (cx, cz) -> core.survey().openCells().chunk(w, cx, cz).orElse(null)));
        if (settings.protects(w.getName())) engine.protectedWorlds.add(w.getUID()); else engine.protectedWorlds.remove(w.getUID());
        try { engine.dimensions.put(nms.dimension(w), new Engine.Dim(w.getUID(), minY, sections)); }
        catch (RuntimeException e) { owner.getLogger().warning("Anti-xray: the dimension of world " + w.getName() + " is not known (" + e + "); a player who enters it is followed by his position instead"); }
    }

    /** Applies protection.worlds; players in a world whose protection changed get their chunks again. */
    private void applyWorlds() {
        if (engine == null) return;
        for (World w : Bukkit.getWorlds()) {
            boolean now = settings.protects(w.getName()), was = engine.protectedWorlds.contains(w.getUID());
            if (now == was) continue;
            if (now) engine.protectedWorlds.add(w.getUID()); else engine.protectedWorlds.remove(w.getUID());
            for (Viewer v : viewers.values()) {
                if (v.player == null || !v.masked || !w.getUID().equals(v.player.getWorld().getUID())) continue;
                v.queue.clear();
                if (!now) showAll(v);
                v.state.clear();
                resend(v, v.player);
            }
        }
    }

    @EventHandler public void onWorldLoad(WorldLoadEvent e) { if (engine != null) addWorld(e.getWorld()); }

    @EventHandler public void onUnload(ChunkUnloadEvent e) {
        if (engine == null) return;
        WorldMasks wm = engine.world(e.getWorld().getUID());
        if (wm != null) wm.remove(e.getChunk().getX(), e.getChunk().getZ());
        cellsAsked.remove(Map.entry(e.getWorld().getUID(), ViewerState.key(e.getChunk().getX(), e.getChunk().getZ())));
    }

    // ---- viewers ---------------------------------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.LOWEST) public void onJoin(PlayerJoinEvent e) { if (engine != null) join(e.getPlayer(), false); hint(e.getPlayer()); }

    @EventHandler public void onQuit(PlayerQuitEvent e) {
        Viewer v = viewers.remove(e.getPlayer().getUniqueId());
        if (v != null && engine != null && engine.memory != null) { engine.rememberAll(v); saveOne(v.id, true, false); }
        seeOff(e.getPlayer().getUniqueId(), "left the server"); // after the removal: nothing is sent to a leaving client
        if (v != null) v.queue.clear();
        for (Viewer o : viewers.values()) { o.hiddenEntities.remove(e.getPlayer().getUniqueId()); o.hiddenPlayers.remove(e.getPlayer().getUniqueId()); }
    }

    void beforeTeleport(org.bukkit.event.player.PlayerTeleportEvent event) {
        Player player = event.getPlayer();
        Location dest = event.getTo();
        Viewer v = viewers.get(player.getUniqueId());
        if (dest == null || dest.getWorld() == player.getWorld() || v == null || (v.tapped && !v.awaitingAttach)
                || !wantMasked(player) || !settings.protects(dest.getWorld().getName())) return;
        event.setCancelled(true);
        if (corePath == null) join(player, false);
        else player.kickPlayer(lang.plain(player, "filter-disconnect"));
    }

    @EventHandler public void onWorldChange(PlayerChangedWorldEvent e) {
        Viewer v = viewers.get(e.getPlayer().getUniqueId());
        if (v == null) return;
        // the viewer's state follows the client's world on the network side (respawn packet, in the order the client
        // gets it), not here: this event can run before or after the packets of the old world went out
        v.queue.clear();
        v.masked = v.tapped && wantMasked(e.getPlayer());
        if (!v.tapped && wantMasked(e.getPlayer()) && settings.protects(e.getPlayer().getWorld().getName()))
            e.getPlayer().kickPlayer(lang.plain(e.getPlayer(), "filter-disconnect"));
    }

    /**
     * A new viewer for a player and a new handler pair in his connection (replacing one already there: a repeated join
     * of the same connection after a reconfiguration, or a reload). {@code resend}: the client already holds chunks
     * (a player online before this plugin started), a masked viewer gets them again through the new pair.
     */
    Viewer join(Player p, boolean resend) { return join(p, resend, 0); }

    private Viewer join(Player p, boolean resend, int attempt) {
        // The previous session may have quit after this connection's async pre-login.
        var memory = engine.memory;
        if (memory != null && !memory.has(p.getUniqueId())) seenStore.load(memory, p.getUniqueId());
        World w = p.getWorld();
        Viewer v = new Viewer(p, w.getUID(), w.getMinHeight(), (w.getMaxHeight() - w.getMinHeight()) >> 4, packet -> nms.send(p, packet));
        Viewer old = viewers.put(p.getUniqueId(), v);
        if (old != null) old.queue.clear();
        if (old != null) {
            v.heldChunks.addAll(old.heldChunks);
            v.awaitingAttach = old.awaitingAttach || !old.tapped;
        }
        if (resend && corePath == null) {
            try { v.heldChunks.addAll(p.getSentChunkKeys()); }
            catch (LinkageError unavailable) {
                // Older Spigot has no sent-chunk query. Bootstrap already-online clients on reload.
                int cx = p.getLocation().getBlockX() >> 4, cz = p.getLocation().getBlockZ() >> 4;
                int distance = Bukkit.getViewDistance();
                for (int x = cx - distance; x <= cx + distance; x++)
                    for (int z = cz - distance; z <= cz + distance; z++)
                        if (w.isChunkLoaded(x, z)) v.heldChunks.add(ViewerState.key(x, z));
            }
        }
        v.tapped = true;
        v.masked = wantMasked(p); // before the pair goes in: its very first packet sees the right state
        v.cells.on(clientBlocks != null);
        if (corePath != null) {
            // Core puts its handlers in (at its own join handler, after this one); a failure comes back as notTappedByCore
            corePath.joined(v, p);
            if (resend && v.masked) resend(v, p);
            return v;
        }
        Consumer<String> failed = why -> tasks.entity(p, () -> notTapped(p, v, why, attempt));
        try {
            String why = Tap.attach(filter, engine, v, nms.channel(p), failed);
            if (why != null) { v.tapped = false; v.masked = false; failed.accept(why); }
        } catch (RuntimeException e) { v.tapped = false; v.masked = false; failed.accept(e.toString()); }
        if (attempt > 0 && v.tapped) {
            // The attach and this callback are ordered on the same connection loop.
            try {
                nms.channel(p).eventLoop().execute(() -> {
                    if (!v.awaitingAttach) owner.getLogger().info("Anti-xray connection filter recovered for " + v.name);
                });
            } catch (RuntimeException gone) { /* Connection already closed after attach. */ }
        }
        if (resend && v.masked && sender != null) resend(v, p);
        return v;
    }

    /**
     * The handlers could not go into a player's connection (server thread): tried again three times a second apart;
     * then a player who is to be masked is disconnected rather than given the real world.
     */
    private record FailureGroup(String cause, String outcome) {}
    private final Map<FailureGroup, Map<String, Integer>> failures = new java.util.HashMap<>();

    private synchronized void recordFailure(String cause, String player, String outcome) {
        var group = new FailureGroup(cause, outcome);
        var counts = failures.computeIfAbsent(group, key -> new java.util.TreeMap<>());
        if (counts.isEmpty()) owner.getLogger().warning("Anti-xray: " + cause + " (" + player + ", " + outcome + ")");
        counts.merge(player, 1, Integer::sum);
    }

    private synchronized void reportFailures() {
        failures.forEach((group, players) -> owner.getLogger().warning("Anti-xray: " + group.cause()
                + " / " + group.outcome() + " / players and occurrences " + players));
        failures.clear();
    }

    private void notTapped(Player p, Viewer v, String why, int attempt) {
        v.tapped = false;
        v.masked = false;
        if (!p.isOnline() || viewers.get(p.getUniqueId()) != v) return;
        if (attempt < 3) {
            recordFailure(why, p.getName(), "retrying connection filter");
            tasks.entityLater(p, 20, () -> { if (p.isOnline() && viewers.get(p.getUniqueId()) == v) join(p, true, attempt + 1); });
            return;
        }
        if (wantMasked(p) && settings.protects(p.getWorld().getName())) {
            recordFailure(why, p.getName(), "disconnected from protected world");
            p.kickPlayer(lang.plain(p, "filter-disconnect"));
        } else recordFailure(why, p.getName(), "admitted without masking");
    }

    private final Set<UUID> hinted = ConcurrentHashMap.newKeySet();

    /** Once per start, admins hear that the plugin is installed but off; a granted 0.1.0 bypass node is named in the log. */
    void hint(Player p) {
        for (String node : OLD_NODES)
            if (p.isPermissionSet(node) && p.hasPermission(node) && hinted.add(new UUID(p.getUniqueId().getMostSignificantBits(), node.hashCode())))
                owner.getLogger().info("Anti-xray: " + p.getName() + " is granted " + node + ", which exempts nobody since 0.1.1 (" + p.getName()
                        + " is masked like every player). The real world is now switched on per player with /antixray see (permission " + SEE + ").");
        if (lang == null || !p.hasPermission(ADMIN)) return;
        var key = new org.bukkit.NamespacedKey(owner, "setup-notice");
        var data = p.getPersistentDataContainer();
        String reason = offReason != null ? offReason : settings.protection() ? null : "disabled";
        if (reason == null) { data.remove(key); return; }
        var type = org.bukkit.persistence.PersistentDataType.STRING;
        if (reason.equals(data.get(key, type))) return;
        data.set(key, type, reason);
        if (offReason != null) lang.send(p, "hint-broken", "reason", diagnosis(p));
        else if (!settings.protection()) lang.send(p, "hint-off", "world", p.getWorld().getName());
    }

    /** Whether a player gets the masked world now (no permission, op state or game mode is asked). */
    boolean wantMasked(Player p) {
        // the world is checked per chunk by the filter (Engine.protectedWorlds), so a world change needs no new decision
        return MaskRule.masked(p, offReason == null && engine != null, settings.protection(), see);
    }

    boolean wantMasked(UUID id) { return MaskRule.masked(id, offReason == null && engine != null, settings.protection(), see); }

    private void decideAll() { for (Player p : Bukkit.getOnlinePlayers()) forPlayer(p, () -> decide(p)); }

    /** Applies a change of the masked state to any viewer: a player gets his chunks again, a viewer without a player only the state. */
    void apply(Viewer v) {
        if (v.player != null) { Player p = v.player; forPlayer(p, () -> decide(p)); return; }
        boolean want = wantMasked(v.id);
        if (want == v.masked) return;
        if (want) { v.revealAll = false; v.masked = true; v.lastEyeCell = Long.MIN_VALUE; } else unmask(v, false);
    }

    /** Applies a change of the masked state: the client's chunks are sent again (masked or real). */
    void decide(Player p) {
        Viewer v = viewers.get(p.getUniqueId());
        if (v == null || !v.tapped) return;
        boolean want = wantMasked(p);
        if (want == v.masked) return;
        if (want) {
            v.state.clear(); // same world (the network side follows the client's world), nothing held yet
            v.revealAll = false;
            v.masked = true;
            v.lastEyeCell = Long.MIN_VALUE;
            resend(v, p);
        } else unmask(v, true);
    }

    /** Back to the real world for this viewer (entities shown, chunks sent again unmasked). */
    void unmask(Viewer v, boolean resend) {
        v.masked = false;
        v.queue.clear();
        try { showAll(v); }
        catch (RuntimeException failed) { // the chunks below must still go out real
            engine.warn("show entities", "Anti-xray: hidden entities could not all be shown again (" + failed + "); they appear when they move or the chunk is sent again.");
        }
        v.state.clear();
        if (resend && v.player != null && v.player.isOnline() && sender != null) resend(v, v.player);
    }

    /** Shows every entity hidden from the viewer again, on the player's own thread (Folia; at once elsewhere). */
    private void showAll(Viewer v) {
        if (v.player == null) return;
        forPlayer(v.player, () -> showAllNow(v));
    }

    /**
     * Player's thread. On Folia an entity in another region cannot be shown from here: it stays in the hidden list
     * and {@link #entities()} shows it once it is near the player (on Paper, Purpur and Spigot every entity is owned).
     */
    private void showAllNow(Viewer v) {
        if (v.player == null) return;
        boolean kept = false;
        for (UUID id : new ArrayList<>(v.hiddenEntities)) {
            Entity e = Bukkit.getEntity(id);
            if (e != null && !Vystorm.vystorm_core.schedule.TaskGroup.owns(e)) { kept = true; continue; }
            if (e != null) v.player.showEntity(owner, e);
            v.hiddenEntities.remove(id);
            v.hiddenPlayers.remove(id);
        }
        if (!kept) {
            v.hiddenEntities.clear();
            v.hiddenPlayers.clear();
        }
        Set<Integer> missing;
        synchronized (v.suppressedAdds) {
            missing = Set.copyOf(v.suppressedAdds);
            v.suppressedAdds.clear();
        }
        if (!missing.isEmpty()) {
            for (Entity entity : v.player.getWorld().getEntities()) {
                // Folia: even the entity id of another region's entity is off limits; those (far away) stay unsent
                if (Vystorm.vystorm_core.schedule.TaskGroup.owns(entity) && !v.player.equals(entity) && missing.contains(entity.getEntityId())) {
                    v.player.hideEntity(owner, entity);
                    v.player.showEntity(owner, entity);
                }
            }
        }
    }

    // ---- ticks -------------------------------------------------------------------------------------------------------

    private long lastRecheck;
    /** The plugin's own tick count (Spigot has no server tick getter). */
    private long ticks;

    private void tick() {
        refreshChunks();
        if (offReason != null) return;
        // a packet could not be read: the self-test decides whether this server's format differs (then everyone is
        // switched off) or the failure belonged to that packet (it was not sent; nothing else changes)
        if (engine.recheck.get() && System.currentTimeMillis() - lastRecheck > 60_000) {
            engine.recheck.set(false);
            lastRecheck = System.currentTimeMillis();
            recheck();
            if (offReason != null) return;
        }
        processBlastBatch();
        // Core client blocks at hidden cells: answers for the cells the filters saw updates at
        if (clientBlocks != null) clientBlocks.tick(viewers.values());
        // light that waited for the server's light engine after a block change (dig reveals, corrections)
        sender.tick(++ticks);
        // what finished bulk edits exposed
        edits();
        for (Viewer v : viewers.values()) {
            if (v.lightLater.size() == 0) continue;
            World lw = v.player != null ? (v.player.isOnline() ? v.player.getWorld() : null) : Bukkit.getWorld(v.state.world()); // a viewer without a player: its world
            if (!v.masked || v.revealAll || lw == null) { v.lightLater.clear(); continue; }
            if (v.player == null) sender.flushLight(v, lw);
            else forPlayer(v.player, () -> sender.flushLight(v, lw));
        }
        // chunks that were not sent because they could not be rewritten: asked again (at most twice per chunk)
        int r = 0;
        for (Iterator<Engine.Retry> it = engine.retries.iterator(); it.hasNext() && r < 8; r++) {
            Engine.Retry e = it.next();
            it.remove();
            Viewer v = viewers.get(e.viewer());
            World w = Bukkit.getWorld(e.world());
            if (v == null || v.player == null || !v.player.isOnline() || w == null || !w.equals(v.player.getWorld())) continue;
            forPlayer(v.player, () -> {
                Object lc = nms.chunkNow(nms.level(w), ViewerState.keyX(e.chunk()), ViewerState.keyZ(e.chunk()));
                if (lc == null) return;
                v.sink.accept(nms.chunkPacket(nms.level(w), lc));
                stats.inc("chunksAskedAgain");
            });
        }
        engine.releaseResends(System.currentTimeMillis());
        // Core path: single block updates players may see, checked for doors that opened (adds to engine.resend)
        if (corePath != null) try { corePath.tick(); } catch (RuntimeException | LinkageError failed) { engine.warn("core path tick", "Anti-xray: the Core path tick failed (" + failed + ")."); }
        // chunks to send again (a room next door or behind a door opened)
        int rs = 0;
        for (Iterator<Map.Entry<UUID, Long>> it = engine.resend.iterator(); it.hasNext() && rs < 16; rs++) {
            Map.Entry<UUID, Long> e = it.next();
            it.remove();
            World w = Bukkit.getWorld(e.getKey());
            if (w == null) continue;
            int cx = ViewerState.keyX(e.getValue()), cz = ViewerState.keyZ(e.getValue());
            // the chunk is read on its own thread (Folia: its region; at once on the main thread elsewhere)
            atChunk(w, cx, cz, () -> {
                Object lc = null;
                for (Viewer v : viewers.values()) {
                    if (!v.masked || v.revealAll || v.player == null || !e.getKey().equals(v.state.world()) || v.state.chunk(cx, cz) == null) continue;
                    if (lc == null) lc = nms.chunkNow(nms.level(w), cx, cz);
                    if (lc == null) break;
                    v.sink.accept(nms.chunkPacket(nms.level(w), lc));
                    stats.inc("roomResends");
                }
            });
        }
        // surveys for held chunks
        int n = 0;
        for (Iterator<Map.Entry<UUID, Long>> it = engine.wanted.iterator(); it.hasNext() && n < 32; n++) {
            Map.Entry<UUID, Long> e = it.next();
            it.remove();
            World w = Bukkit.getWorld(e.getKey());
            if (w == null) continue;
            core.survey().rooms().request(w, ViewerState.keyX(e.getValue()), ViewerState.keyZ(e.getValue()))
                    .thenAccept(s -> { if (s != null) tasks.now(() -> record(s)); });
        }
        // corrections: base masks that grew
        int[] corrected = {0};
        for (Iterator<Map.Entry<UUID, Long>> it = engine.dirty.iterator(); it.hasNext() && corrected[0] < 64; ) {
            Map.Entry<UUID, Long> e = it.next();
            it.remove();
            WorldMasks wm = engine.world(e.getKey());
            World w = Bukkit.getWorld(e.getKey());
            if (wm == null || w == null) continue;
            int cx = ViewerState.keyX(e.getValue()), cz = ViewerState.keyZ(e.getValue());
            // on the chunk's own thread (Folia: its region; there a chunk handed over counts as one correction)
            if (!atChunk(w, cx, cz, () -> corrected[0] += correct(wm, w, e.getKey(), cx, cz))) corrected[0]++;
        }
        // reveals within the byte budget, each from the player's own thread (Folia; at once elsewhere)
        for (Viewer v : viewers.values()) {
            if (!v.masked || v.queue.size() == 0 || v.player == null) continue;
            forPlayer(v.player, () -> {
                List<RevealQueue.Item> items = v.queue.take(settings.bytesPerTick());
                sender.send(v, v.player.getWorld(), items, "walk");
            });
        }
    }

    /** The correction of one chunk for every masked viewer holding it; returns how many viewers got cells (chunk's thread). */
    private int correct(WorldMasks wm, World w, UUID world, int cx, int cz) {
        int n = 0;
        MaskBuilder.Result base = null;
        for (Viewer v : viewers.values()) {
            if (!v.masked || v.revealAll || !world.equals(v.state.world())) continue;
            ViewChunk vc = v.state.chunk(cx, cz);
            if (vc == null) continue;
            if (base == null) base = wm.base(cx, cz);
            if (base == null) break;
            long[][] wider = base.shown();
            Vystorm.vystorm_core.survey.ChunkSurvey rec = wm.record(cx, cz);
            if (rec != null) {
                vc.survey(WorldMasks.memoryKey(rec), rec.ruleHash(), wm.neighbourHashes(cx, cz));
                // a chunk that went out before its survey gets the player's seen memory with the correction
                var memory = engine.memory;
                var seen = memory == null || v.revealAll ? null : memory.lookup(v.id, world, cx, cz, WorldMasks.memoryKey(rec), rec.ruleHash(), wm.neighbourHashes(cx, cz), engine.edits.lastAround(world, cx, cz), System.currentTimeMillis());
                if (seen != null) wider = MaskBuilder.or(wider, seen.asMask(vc.sections()));
            }
            long[][] added = vc.widenBase(wider);
            int cells = sender.correct(v, w, cx, cz, added);
            if (cells > 0) { stats.inc("corrections"); n++; }
        }
        return n;
    }

    /** Runs the self-test again on a loaded chunk next to a player (or the spawn); switches everyone off only if it fails. */
    private void recheck() {
        World w = null;
        int cx = 0, cz = 0;
        for (Viewer v : viewers.values()) {
            Player p = v.player;
            if (p == null || !p.isOnline()) continue;
            Location l = p.getLocation();
            if (!p.getWorld().isChunkLoaded(l.getBlockX() >> 4, l.getBlockZ() >> 4)) continue;
            w = p.getWorld(); cx = l.getBlockX() >> 4; cz = l.getBlockZ() >> 4;
            break;
        }
        boolean atSpawn = w == null;
        if (atSpawn) {
            w = Bukkit.getWorlds().get(0);
            Location s = w.getSpawnLocation();
            cx = s.getBlockX() >> 4; cz = s.getBlockZ() >> 4;
        }
        World tw = w;
        int tx = cx, tz = cz;
        // the test chunk is read on its own thread (Folia: its region; at once on the main thread elsewhere)
        atChunk(tw, tx, tz, () -> recheckAt(tw, tx, tz, atSpawn));
    }

    /** The self-test again on one chunk, then (when it fails) on the spawn chunk; on the test chunk's thread. */
    private void recheckAt(World w, int cx, int cz, boolean load) {
        if (load) w.getChunkAt(cx, cz);
        // with the bitset form found at start (a chunk without light reads as either form); a live chunk can change
        // while it is tested, so only a second failure on the spawn chunk counts as a format difference
        Throwable first;
        try {
            SelfTest.Result r = SelfTest.run(nms, engine.tables, w, cx, cz, fill(w), bitsetBytes);
            owner.getLogger().info("Anti-xray: a packet could not be read, so the self-test ran again and passes (" + r.summary() + "): the failure belonged to that packet, which was not sent; the protection stays on.");
            return;
        } catch (Throwable failure) { first = failure; }
        World s = Bukkit.getWorlds().get(0);
        Location sp = s.getSpawnLocation();
        Throwable once = first;
        atChunk(s, sp.getBlockX() >> 4, sp.getBlockZ() >> 4, () -> {
            try {
                s.getChunkAt(sp.getBlockX() >> 4, sp.getBlockZ() >> 4);
                SelfTest.Result r = SelfTest.run(nms, engine.tables, s, sp.getBlockX() >> 4, sp.getBlockZ() >> 4, fill(s), bitsetBytes);
                owner.getLogger().info("Anti-xray: a packet could not be read; the self-test failed once (" + once + ") but passes on the spawn chunk (" + r.summary() + "); the protection stays on.");
            } catch (Throwable failure) {
                engine.breakdown("the self-test failed twice when it ran again after a packet could not be read (" + once + "; " + failure + ")");
            }
        });
    }

    /** Eye moved (or a second passed): a search on a worker, the latest position wins. */
    private void eyes() {
        if (offReason != null) return;
        long now = System.currentTimeMillis();
        for (Viewer v : viewers.values()) {
            Player p = v.player;
            if (!v.masked || v.revealAll || p == null) continue;
            // the player is read on his own thread (Folia; at once on the main thread elsewhere)
            forPlayer(p, () -> {
                if (!p.isOnline() || p.getGameMode() == GameMode.SPECTATOR) return;
                Location eye = p.getEyeLocation();
                long cell = RevealSearch.pack(eye.getBlockX(), eye.getBlockY(), eye.getBlockZ());
                if (cell == v.lastEyeCell && now - v.lastSearchMillis < 1000) return;
                v.lastEyeCell = cell;
                v.lastSearchMillis = now;
                search(v, p.getWorld(), eye.getX(), eye.getY(), eye.getZ());
            });
        }
    }

    void search(Viewer v, World w, double x, double y, double z) {
        WorldMasks wm = engine.protectedWorld(w.getUID());
        if (wm == null) return;
        var look = v.player == null ? null : v.player.getEyeLocation().getDirection();
        v.pendingEye = look == null ? new double[] {x, y, z} : new double[] {x, y, z, look.getX(), look.getY(), look.getZ()};
        if (!v.searching.compareAndSet(false, true)) return;
        RevealSearch.Settings rs = settings.reveal();
        workers.execute(() -> {
            try {
                double[] eye;
                do {
                    eye = v.pendingEye;
                    WorldCells cells = new SurveyCells(wm.source(), wm.minY(), wm.minY() + wm.sections() * 16);
                    RevealSearch.Found f = RevealSearch.search(cells, eye[0], eye[1], eye[2], rs, eye.length == 6 ? java.util.Arrays.copyOfRange(eye, 3, 6) : null);
                    RevealSearch.Expansion e = RevealSearch.expand(cells, f, v.state, v.queue::queued);
                    stats.sample("searchMillis", f.nanos / 1e6);
                    if (!e.isEmpty()) { v.queue.add(e, false); stats.add("pairsQueued", e.pairs.size()); }
                } while (eye != v.pendingEye);
            } catch (RuntimeException e) {
                recordFailure(e.toString(), v.name, "reveal search deferred");
            } finally { v.searching.set(false); }
        });
    }

    /** A broken block next to hidden cells: reveal at once for every masked viewer who sees the broken block. */
    void broken(BlockBreakEvent e) {
        edited(e.getBlock());
        if (offReason != null || engine == null) return;
        Block b = e.getBlock();
        dig(b.getWorld(), List.of(b), true);
    }

    /** Rest of large explosions, 64 blocks a tick (filled from the explosion's thread, taken by the timer). */
    private final java.util.Queue<List<Block>> blastBatches = new java.util.concurrent.ConcurrentLinkedQueue<>();

    void processBlastBatch() {
        List<Block> blast = blastBatches.poll();
        if (blast == null) return;
        Block at = blast.get(0);
        // read where the explosion was (Folia: that region's thread; at once on the main thread elsewhere)
        atChunk(at.getWorld(), at.getX() >> 4, at.getZ() >> 4, () -> dig(at.getWorld(), blast, false));
    }

    void exploded(World w, List<Block> blocks) {
        for (Block b : blocks) edited(b);
        if (offReason != null || engine == null || blocks.isEmpty() || engine.protectedWorld(w.getUID()) == null) return;
        dig(w, blocks.subList(0, Math.min(64, blocks.size())), false);
        for (int i = 64; i < blocks.size(); i += 64)
            blastBatches.add(List.copyOf(blocks.subList(i, Math.min(i + 64, blocks.size()))));
    }

    void dig(World w, List<Block> blocks, boolean flood) {
        WorldMasks wm = engine.protectedWorld(w.getUID());
        if (wm == null) return;
        long t0 = System.nanoTime();
        for (Viewer v : viewers.values()) {
            if (!v.masked || v.revealAll || !w.getUID().equals(v.state.world())) continue;
            RevealSearch.Expansion all = new RevealSearch.Expansion();
            WorldCells cells = new SurveyCells(wm.source(), wm.minY(), wm.minY() + wm.sections() * 16);
            for (Block b : blocks) {
                int x = b.getX(), y = b.getY(), z = b.getZ();
                if (v.state.chunk(x >> 4, z >> 4) == null || v.state.hidden(x, y, z)) continue; // he does not see this block
                RevealSearch.Found f = RevealSearch.dig(cells, x, y, z, flood ? settings.reveal().lead() : 0);
                all.addAll(RevealSearch.expand(cells.withOpen(x, y, z), f, v.state, p -> false));
            }
            if (all.isEmpty()) continue;
            v.queue.add(all, true);
            if (v.player != null) sender.send(v, w, v.queue.take(0), "dig");
            stats.inc("digReveals");
        }
        stats.sample("digMillis", (System.nanoTime() - t0) / 1e6);
    }

    /** Entities in cells a viewer does not see are hidden from him (players keep their tab list entry). */
    private void entities() {
        if (offReason != null || !settings.entities()) return;
        long t0 = System.nanoTime();
        for (Viewer v : viewers.values()) {
            Player p = v.player;
            if (p == null || !p.isOnline()) continue;
            if (!v.masked || v.revealAll) { if (!v.hiddenEntities.isEmpty() || !v.suppressedAdds.isEmpty()) showAll(v); continue; }
            // entities are looked at and hidden on the player's own thread (Folia; at once on the main thread elsewhere)
            forPlayer(p, () -> entitiesOf(v, p));
        }
        if (!viewers.isEmpty()) stats.sample("entityMillis", (System.nanoTime() - t0) / 1e6);
    }

    /** One viewer's entities (his thread). */
    private void entitiesOf(Viewer v, Player p) {
        if (!p.isOnline()) return;
        List<Entity> near;
        try { near = p.getNearbyEntities(96, 96, 96); }
        catch (IllegalStateException otherRegion) {
            // Folia: the box reaches into chunks of another region; the next round looks again
            engine.warn("entities off region", "Anti-xray: the entities around " + p.getName() + " could not be read from his region this time (" + otherRegion.getMessage() + ").");
            return;
        }
        for (Entity e : near) {
                if (!Vystorm.vystorm_core.schedule.TaskGroup.owns(e)) continue; // Folia: another region's entity (next round)
                Location l = e.getLocation();
                boolean hide = v.state.hidden(l.getBlockX(), l.getBlockY(), l.getBlockZ()) && v.state.hidden(l.getBlockX(), l.getBlockY() + 1, l.getBlockZ());
                UUID id = e.getUniqueId();
                if (hide) {
                    if (v.hiddenEntities.add(id)) {
                        if (e instanceof Player) v.hiddenPlayers.add(id);
                        p.hideEntity(owner, e);
                        stats.inc("entityHides");
                    }
                } else if (v.hiddenEntities.remove(id)) {
                    p.showEntity(owner, e);
                    v.hiddenPlayers.remove(id);
                    stats.inc("entityShows");
                } else if (v.suppressedAdds.remove(e.getEntityId())) {
                    p.hideEntity(owner, e); // its spawn packet was dropped while its cell was hidden: send it now
                    p.showEntity(owner, e);
                    stats.inc("entityResends");
                }
        }
    }

    /** Every half second: open cells for chunks near masked players, and the stuck check. */
    private void slow() {
        if (offReason != null) return;
        long now = System.currentTimeMillis();
        for (Viewer v : viewers.values()) {
            Player p = v.player;
            if (!v.masked || v.revealAll || p == null || !p.isOnline() || engine.protectedWorld(p.getWorld().getUID()) == null) continue;
            // around the player on his own thread (Folia; at once on the main thread elsewhere)
            forPlayer(p, () -> {
                if (!p.isOnline()) return;
                askCells(v, p);
                if (settings.stuckCheck() && p.getGameMode() != GameMode.SPECTATOR) stuck(v, p, now);
            });
        }
    }

    /** Asks Core for the open cells of chunks around a player that have only their stored record (nearest first). */
    private void askCells(Viewer v, Player p) {
        World w = p.getWorld();
        int pcx = p.getLocation().getBlockX() >> 4, pcz = p.getLocation().getBlockZ() >> 4, asked = 0;
        for (int r = 0; r <= 3 && asked < 6; r++)
            for (int dx = -r; dx <= r && asked < 6; dx++)
                for (int dz = -r; dz <= r && asked < 6; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    int cx = pcx + dx, cz = pcz + dz;
                    if (!w.isChunkLoaded(cx, cz) || core.survey().openCells().chunk(w, cx, cz).isPresent()) continue;
                    Map.Entry<UUID, Long> key = Map.entry(w.getUID(), ViewerState.key(cx, cz));
                    if (cellsAsked.putIfAbsent(key, Boolean.TRUE) != null) continue;
                    asked++;
                    stats.inc("cellsRequested");
                    core.survey().openCells().request(w, cx, cz).whenComplete((OpenChunk c, Throwable err) -> {
                        cellsAsked.remove(key);
                        if (c != null) { stats.inc("cellsArrived"); v.lastSearchMillis = 0; }
                    });
                }
    }

    /** A player whose own cells are fake stone on his client for too long gets his surroundings revealed. */
    static void revealPassable(Viewer v, World world, RevealSearch.Expansion cells, int x, int y, int z) {
        for (int dy = 0; dy <= 1; dy++) {
            int cy = y + dy;
            if (!v.state.hidden(x, cy, z) || !world.getBlockAt(x, cy, z).isPassable()) continue;
            long key = RevealSearch.sectionKey(x >> 4, z >> 4, (cy - v.state.minY()) >> 4);
            at.esoren.vystormantixray.mask.Cells.set(cells.sections.computeIfAbsent(key, k -> new long[64]),
                    at.esoren.vystormantixray.mask.Cells.index(x, cy, z));
        }
    }

    private void stuck(Viewer v, Player p, long now) {
        Location l = p.getLocation();
        int x = l.getBlockX(), y = l.getBlockY(), z = l.getBlockZ();
        boolean inStone = (v.state.hidden(x, y, z) && p.getWorld().getBlockAt(x, y, z).isPassable())
                || (v.state.hidden(x, y + 1, z) && p.getWorld().getBlockAt(x, y + 1, z).isPassable());
        if (!inStone) { v.stuckSince = 0; return; }
        if (v.stuckSince == 0) {
            RevealSearch.Expansion occupied = new RevealSearch.Expansion();
            revealPassable(v, p.getWorld(), occupied, x, y, z);
            var look = l.getDirection();
            int nx = x, nz = z;
            if (Math.abs(look.getX()) > Math.abs(look.getZ())) nx += (int) Math.signum(look.getX());
            else nz += (int) Math.signum(look.getZ());
            if (p.getWorld().isChunkLoaded(nx >> 4, nz >> 4) && p.getWorld().getBlockAt(nx, y, nz).isPassable()
                    && p.getWorld().getBlockAt(nx, y + 1, nz).isPassable())
                revealPassable(v, p.getWorld(), occupied, nx, y, nz);
            v.queue.add(occupied, true);
            sender.send(v, p.getWorld(), v.queue.take(0), "occupied");
            v.stuckSince = now;
            return;
        }
        if (now - v.stuckSince < settings.stuckSeconds() * 1000L) return;
        v.stuckSince = 0;
        RevealSearch.Expansion e = new RevealSearch.Expansion();
        int minY = v.state.minY();
        for (int dx = -4; dx <= 4; dx++) for (int dy = -3; dy <= 4; dy++) for (int dz = -4; dz <= 4; dz++) {
            int cy = y + dy, cx = x + dx, cz = z + dz;
            ViewChunk vc = v.state.chunk(cx >> 4, cz >> 4);
            if (vc == null || cy < minY) continue;
            int sec = (cy - minY) >> 4, k = at.esoren.vystormantixray.mask.Cells.index(cx, cy, cz);
            if (sec >= vc.sections() || vc.shown(sec, k)) continue;
            e.sections.computeIfAbsent(RevealSearch.sectionKey(cx >> 4, cz >> 4, sec), key -> new long[64]);
            at.esoren.vystormantixray.mask.Cells.set(e.sections.get(RevealSearch.sectionKey(cx >> 4, cz >> 4, sec)), k);
        }
        v.queue.add(e, true);
        sender.send(v, p.getWorld(), v.queue.take(0), "stuck");
        stats.inc("stuckRescues");
        owner.getLogger().info("Anti-xray: " + p.getName() + " stood in cells his client had as stone for " + settings.stuckSeconds()
                + " s at " + p.getWorld().getName() + " " + x + " " + y + " " + z + "; revealed the blocks around him (survey "
                + (engine.world(p.getWorld().getUID()) != null && engine.world(p.getWorld().getUID()).record(x >> 4, z >> 4) != null ? "present" : "missing") + ").");
    }

    // ---- settings and commands ----------------------------------------------------------------------------------

    private void registerSettings() {
        try {
            var config = core.settings().config();
            config.register(owner, "config.yml", this::reload);
            for (Feature f : Feature.values()) config.feature(owner, f.path, lang.ref(f.label()), lang.ref(f.description()));
            config.label(owner, "see.reminder-seconds", lang.ref("reminder-label"), lang.ref("reminder-desc"));
            config.label(owner, "protection.excluded-worlds", lang.ref("exclude-label"), lang.ref("exclude-desc"));
        } catch (RuntimeException | LinkageError failure) { owner.getLogger().fine("Config editor not registered: " + failure); }
    }

    void reload() {
        boolean wasProtected = settings.protection();
        owner.reloadConfig();
        settings = Settings.read(owner.getConfig());
        settings.reportClamps(owner.getConfig(), owner.getLogger()::warning);
        if (!wasProtected && settings.protection() && offReason == null && engine != null) {
            for (Player p : Bukkit.getOnlinePlayers()) if (p.hasPermission(ADMIN))
                p.getPersistentDataContainer().remove(new org.bukkit.NamespacedKey(owner, "setup-notice"));
            String conflicts = Compat.conflicts(this);
            if (!conflicts.isEmpty()) {
                lang.send(Bukkit.getConsoleSender(), "activation-conflict", "names", conflicts);
                for (Player p : Bukkit.getOnlinePlayers()) if (p.hasPermission(ADMIN))
                    lang.send(p, "activation-conflict", "names", conflicts);
            }
        }
        if (engine != null) {
            engine.holdNanos = settings.holdMillis() * 1_000_000L;
            engine.hideEntities = settings.entities();
            if (!engine.hideEntities) viewers.values().forEach(this::showAll);
            applyMemory();
        }
        if (corePath != null) corePath.holdMillis(settings.holdMillis());
        if (offReason == null && engine != null) { applyWorlds(); decideAll(); }
    }

    void setProtection(boolean on) {
        owner.getConfig().set(Feature.PROTECTION.path, on);
        owner.saveConfig();
        reload();
    }

    void setWorld(String world, boolean on) {
        List<String> after = worldSelection(world, on);
        // no world left to protect: an empty list would mean "every world", so the master switch goes off instead
        if (after == null) owner.getConfig().set(Feature.PROTECTION.path, false);
        else if (settings.worlds().isEmpty()) {
            List<String> excluded = new ArrayList<>(owner.getConfig().getStringList("protection.excluded-worlds"));
            excluded.removeIf(world::equalsIgnoreCase);
            if (!on) excluded.add(world);
            owner.getConfig().set("protection.excluded-worlds", excluded);
        } else {
            owner.getConfig().set("protection.worlds", after);
            if (after.isEmpty()) owner.getConfig().set("protection.excluded-worlds", List.of());
        }
        owner.saveConfig();
        reload();
    }

    /**
     * The new value of {@code protection.worlds} after {@code /antixray world <world> on|off}. An empty list means every
     * world: switching one world on keeps "every world", switching one off turns it into "every loaded world but this
     * one"; a list that names every loaded world becomes empty again. Null when no world would be left protected.
     */
    static List<String> worldsAfter(List<String> current, List<String> loaded, String world, boolean on) {
        if (current.isEmpty() && on) return List.of();
        List<String> list = new ArrayList<>(current.isEmpty() ? loaded : current);
        list.removeIf(n -> n.equalsIgnoreCase(world));
        if (on) list.add(world);
        if (list.isEmpty()) return null;
        boolean all = loaded.stream().allMatch(l -> list.stream().anyMatch(l::equalsIgnoreCase));
        return all ? List.of() : list;
    }

    private List<String> worldSelection(String world, boolean on) {
        if (settings.worlds().isEmpty() && !on && Bukkit.getWorlds().stream().map(World::getName)
                .noneMatch(w -> !w.equalsIgnoreCase(world) && settings.protects(w))) return null;
        return worldsAfter(owner.getConfig().getStringList("protection.worlds"),
                Bukkit.getWorlds().stream().map(World::getName).toList(), world, on);
    }

    boolean lastWorld(String world, boolean on) {
        return settings.protection() && worldSelection(world, on) == null;
    }

    private List<String> seeSuggestions(CommandSender sender) {
        List<String> names = new ArrayList<>();
        if (sender instanceof Player && sender.hasPermission(SEE)) names.addAll(List.of("on", "off", "renew"));
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (sender instanceof Player viewer && !viewer.canSee(p)) continue;
            if (p.equals(sender) ? sender.hasPermission(SEE) : sender.hasPermission(ADMIN)) names.add(p.getName());
        }
        return names;
    }

    private List<String> forgetSuggestions(String prefix) {
        var names = new java.util.TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        names.add("all");
        for (Player p : Bukkit.getOnlinePlayers()) names.add(p.getName());
        for (var p : core.data().knownPlayers().search(prefix, 100)) names.add(p.name());
        return List.copyOf(names);
    }

    private static Arg<String> stateArgument() {
        return Arg.word("state").suggests(List.of("on", "off"));
    }

    private static Arg<String> confirmation() {
        return Arg.choice("confirm", "confirm").optional();
    }

    private void registerCommands() { core.command().register(owner, lang, commandSpec(this)); }

    /** The /antixray tree; static so the command test routes it to a mock of the plugin. */
    static CommandSpec commandSpec(FullMode x) {
        // the root has no permission of its own, so players with only vystormantixray.see reach /antixray see
        return CommandSpec.command("antixray").aliases("vantixray")
                .visibleWhen((CommandSender c) -> c.hasPermission(ADMIN) || c.hasPermission(SEE))
                .executes(ctx -> x.root(ctx.sender()))
                .sub("prepare", s -> s.permission(ADMIN).arg(Arg.integer("radius", 0, 1_000_000)).executes(ctx -> x.prepare(ctx.sender(), ctx.get("radius"))))
                .sub("status", s -> s.permission(ADMIN).executes(ctx -> x.status(ctx.sender())))
                .sub("on", s -> s.permission(ADMIN).executes(ctx -> x.switchOn(ctx.sender())))
                .sub("off", s -> s.permission(ADMIN).executes(ctx -> x.switchOff(ctx.sender())))
                .sub("see", s -> s.visibleWhen(c -> c.hasPermission(SEE) || c.hasPermission(ADMIN))
                        .arg(Arg.word("player").suggests((ctx, prefix) -> x.seeSuggestions(ctx.sender())).optional())
                        .arg(Arg.word("state").suggests(List.of("on", "off", "renew")).optional())
                        .executes(ctx -> x.see(ctx.sender(), ctx.input("player"), ctx.input("state"))))
                .sub("reveal-all", s -> s.permission(ADMIN).arg(Arg.playerName("player")).arg(confirmation()).executes(ctx -> {
                    String name = ctx.get("player");
                    if (!(ctx.sender() instanceof Player) || ctx.input("confirm") != null) x.revealAll(ctx.sender(), name);
                    else x.revealWarning(ctx.sender(), name);
                }))
                .sub("reset", s -> s.permission(ADMIN).arg(Arg.playerName("player")).executes(ctx -> x.reset(ctx.sender(), ctx.get("player"))))
                .sub("forget", s -> s.permission(ADMIN).arg(Arg.word("player").suggests((ctx, prefix) -> x.forgetSuggestions(prefix))).arg(confirmation()).executes(ctx -> {
                    String name = ctx.get("player");
                    if (ctx.sender() instanceof Player && name.equalsIgnoreCase("all") && ctx.input("confirm") == null) x.bulkWarning(ctx.sender());
                    else x.forget(ctx.sender(), name);
                }))
                .sub("world", s -> s.permission(ADMIN)
                        .arg(Arg.word("world").suggests((ctx, prefix) -> Bukkit.getWorlds().stream().map(World::getName).toList()))
                        .arg(stateArgument()).arg(confirmation())
                        .executes(ctx -> x.world(ctx.sender(), ctx.get("world"), ctx.get("state"), ctx.input("confirm") != null)))
                .sub("menu", s -> s.visibleWhen(c -> c.hasPermission(ADMIN) || c.hasPermission(SEE)).playerOnly().executes(ctx -> x.openMenu(ctx.player())))
                .sub("stats", s -> s.permission(ADMIN).executes(ctx -> x.statsReport(ctx.sender())))
                .build();
    }

    /** Players enter their menu; the console gets diagnostics. */
    void root(CommandSender s) { if (s instanceof Player p && (p.hasPermission(ADMIN) || p.hasPermission(SEE))) openMenu(p); else if (s.hasPermission(ADMIN)) status(s); }

    void switchOn(CommandSender s) { if (refuse(s)) return; setProtection(true); lang.send(s, "protection-on"); }

    void switchOff(CommandSender s) { setProtection(false); lang.send(s, "protection-off"); }

    void openMenu(Player p) { if (menu == null || !menu.open(p)) { if (p.hasPermission(ADMIN)) status(p); else if (p.hasPermission(SEE)) seeState(p); } }

    void statsReport(CommandSender s) {
        s.sendMessage(stats.report());
        s.sendMessage(selfTest + (offReason == null ? "" : " / " + offReason));
        if (corePath != null) s.sendMessage(corePath.describe());
        for (World world : Bukkit.getWorlds()) s.sendMessage(world.getName() + ": " + paperAntiXray(world));
    }

    // ---- seen memory ----------------------------------------------------------------------------------------------

    /** A block changed: the seen memory of its chunk (and of the chunks next to it) is no longer trusted. */
    void edited(Block b) { if (engine != null) engine.edits.mark(b.getWorld().getUID(), b.getX() >> 4, b.getZ() >> 4, System.currentTimeMillis()); }

    /** An edit of Core's block writer (VystormBuild and others). */
    @EventHandler(priority = EventPriority.MONITOR) public void onEdited(Vystorm.vystorm_core.blocks.BlocksEditedEvent e) {
        if (engine == null) return;
        var c = e.chunk();
        engine.edits.mark(c.world().getUID(), c.chunkX(), c.chunkZ(), System.currentTimeMillis());
        if (offReason != null || engine.protectedWorld(c.world().getUID()) == null || c.size() == 0) return;
        // what the edit exposed is revealed when it is done (its last chunk plus a second, or at once when the
        // writer says so through the view): a restore covered its cells first, and a reveal half way through could
        // show cells that a later chunk of the same edit closes in again
        synchronized (editBatches) { // Folia: edits arrive on region threads, the timer takes them on the global one
            EditBatch b = editBatches.computeIfAbsent(c.editId(), id -> new EditBatch(c.world().getUID()));
            b.lastTick = ticks;
            for (int i = 0; i < c.size() && b.size < EditBatch.MAX_CELLS; i++) b.add(at.esoren.vystormantixray.reveal.RevealSearch.pack(c.x(i), c.y(i), c.z(i)));
        }
    }

    /** The cells of one bulk edit waiting for the reveal of what it exposed (server thread). */
    static final class EditBatch {
        static final int MAX_CELLS = 1 << 20;
        final UUID world;
        long[] cells = new long[256];
        int size;
        long lastTick;
        boolean done;

        EditBatch(UUID world) { this.world = world; }

        void add(long c) { if (size == cells.length) cells = java.util.Arrays.copyOf(cells, size * 2); cells[size++] = c; }
    }

    private final Map<UUID, EditBatch> editBatches = new java.util.LinkedHashMap<>();

    /** The chunks of an edit's cells: covers of a restore there are left to the ordinary reveals again. */
    private static boolean unguard(Viewer v, long[] cells) {
        long last = Long.MIN_VALUE;
        boolean any = false;
        for (long c : cells) {
            int cx = RevealSearch.unpackX(c) >> 4, cz = RevealSearch.unpackZ(c) >> 4;
            long key = ViewerState.key(cx, cz);
            if (key == last) continue;
            last = key;
            var vc = v.state.chunk(cx, cz);
            if (vc != null && vc.unguard()) any = true;
        }
        return any;
    }

    /** The writer of an edit says it is done (the view's edited call). */
    void editDone(UUID editId) { synchronized (editBatches) { EditBatch b = editBatches.get(editId); if (b != null) b.done = true; } }

    /** One finished edit per tick: what it exposed, for every masked viewer of its world. */
    private void edits() {
        EditBatch b = null;
        synchronized (editBatches) {
            if (editBatches.isEmpty()) return;
            java.util.Iterator<Map.Entry<UUID, EditBatch>> it = editBatches.entrySet().iterator();
            while (it.hasNext()) {
                EditBatch next = it.next().getValue();
                if (!next.done && ticks - next.lastTick < 20) continue;
                it.remove();
                b = next;
                break;
            }
        }
        if (b == null) return;
        WorldMasks wm = engine.protectedWorld(b.world);
        World w = Bukkit.getWorld(b.world);
        if (wm == null || w == null) return;
        long t0 = System.nanoTime();
        long[] cells = java.util.Arrays.copyOf(b.cells, b.size);
        UUID world = b.world;
        for (Viewer v : viewers.values()) {
            if (!v.masked || v.revealAll || v.player == null || !world.equals(v.state.world())) continue;
            // each viewer from his own thread (Folia; at once on the main thread elsewhere)
            forPlayer(v.player, () -> {
                WorldCells wc = new SurveyCells(wm.source(), wm.minY(), wm.minY() + wm.sections() * 16);
                RevealSearch.Found f = RevealSearch.edited(wc, cells, v.state, settings.reveal().lead(), 8);
                RevealSearch.Expansion e = f.cells.isEmpty() && f.pairs.isEmpty() ? null : RevealSearch.expand(wc, f, v.state, p -> false, true);
                // reveals queued before the restore may name covered cells (the old open space): searched again instead
                if (unguard(v, cells)) { v.queue.clear(); v.lastEyeCell = Long.MIN_VALUE; }
                if (e == null || e.isEmpty()) return;
                v.queue.add(e, true);
                sender.send(v, w, v.queue.take(0), "edit");
                stats.inc("editReveals");
            });
        }
        stats.sample("editMillis", (System.nanoTime() - t0) / 1e6);
        // one edit per tick
    }

    private java.nio.file.Path editsFile() { return owner.getDataFolder().toPath().resolve("seen").resolve("edits.bin"); }

    /** Switches the seen memory on or off and applies its limits (start and reload). */
    private void applyMemory() {
        if (seenWriter.isShutdown()) seenWriter = newSeenWriter(); // a re-enable of the same plugin instance
        long age = settings.memoryMaxDays() * 86_400_000L;
        if (settings.memory()) {
            if (engine.memory == null) {
                var m = new at.esoren.vystormantixray.reveal.SeenMemory(settings.memoryMaxChunks(), age);
                for (Player p : Bukkit.getOnlinePlayers()) seenStore.load(m, p.getUniqueId()); // a reload: players already online
                try { var f = editsFile(); if (java.nio.file.Files.isRegularFile(f)) engine.edits.decode(java.nio.file.Files.readAllBytes(f)); }
                catch (java.io.IOException | RuntimeException bad) { owner.getLogger().warning("Anti-xray: the edit log of the seen memory could not be read (" + bad + "); everything kept before now is forgotten."); engine.edits.floor(System.currentTimeMillis()); }
                engine.memory = m;
            } else engine.memory.limits(settings.memoryMaxChunks(), age);
        } else if (engine.memory != null) {
            saveSeen(false);
            engine.memory = null;
        }
    }

    /** Loads a joining player's memory before his first chunks go out (async pre-login thread). */
    @EventHandler public void onPreLogin(org.bukkit.event.player.AsyncPlayerPreLoginEvent e) {
        var m = engine == null ? null : engine.memory;
        if (m != null && seenStore != null && e.getLoginResult() == org.bukkit.event.player.AsyncPlayerPreLoginEvent.Result.ALLOWED) seenStore.load(m, e.getUniqueId());
    }

    /** Writes the memory of every loaded player that changed (all of them when {@code now}, on the server thread). */
    private void saveSeen(boolean now) {
        var m = engine == null ? null : engine.memory;
        if (seenStore == null) return;
        for (UUID id : seenStore.pendingIds()) {
            if (now) seenStore.flush(id);
            else seenWriter.execute(() -> seenStore.flush(id));
        }
        if (m == null) return;
        for (UUID id : m.loaded()) if (now || m.dirty(id)) saveOne(id, false, now);
        if (now || engine.edits.dirty()) {
            if (settings.memoryMaxDays() > 0) engine.edits.prune(System.currentTimeMillis() - settings.memoryMaxDays() * 86_400_000L);
            Runnable job = () -> { try { java.nio.file.Files.createDirectories(editsFile().getParent()); core.data().files().write(editsFile(), engine.edits.encode()); } catch (java.io.IOException | RuntimeException e) { owner.getLogger().warning("Anti-xray: the edit log could not be written (" + e + ")."); } };
            if (now) job.run(); else seenWriter.execute(job);
        }
    }

    /** One writer thread: files are written in the order they were asked for, and the stop waits for it. */
    private volatile ExecutorService seenWriter = newSeenWriter();

    private static ExecutorService newSeenWriter() {
        return Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "VystormAntiXray seen memory"); t.setDaemon(true); return t; });
    }

    private void saveOne(UUID id, boolean unload, boolean now) {
        var m = engine.memory;
        if (m == null) return;
        synchronized (seenStore) {
            Object token = m.token(id);
            seenStore.stage(id, m.snapshot(id));
            if (unload) m.unloadIf(id, token);
        }
        if (now) seenStore.flush(id);
        else seenWriter.execute(() -> seenStore.flush(id));
    }

    /** /antixray forget <player|all>: what the player (everybody) had revealed is hidden again from the next chunk on. */
    void bulkWarning(CommandSender s) { lang.send(s, "bulk-confirm"); }

    void revealWarning(CommandSender s, String name) {
        lang.send(s, "menu.players-reveal-question", "player", name);
        lang.send(s, "reveal-confirm", "player", name);
    }

    void forget(CommandSender s, String name) {
        if (refuse(s)) return;
        var m = engine.memory;
        if (name.equalsIgnoreCase("all")) {
            java.util.Set<UUID> ids = new java.util.HashSet<>(seenStore.stored());
            ids.addAll(seenStore.pendingIds());
            if (m != null) ids.addAll(m.loaded());
            int n = m == null ? 0 : m.forgetAll();
            for (Viewer v : viewers.values()) if (v.player != null && v.masked) { v.queue.clear(); v.lightLater.clear(); v.state.clear(); v.lastEyeCell = Long.MIN_VALUE; resend(v, v.player); }
            for (UUID id : ids) forgetFile(id);
            lang.send(s, "forget-all", "players", Math.max(n, ids.size()));
            return;
        }
        UUID id = null;
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) id = online.getUniqueId();
        else id = core.data().knownPlayers().byName(name).map(k -> k.id()).orElse(null);
        if (id == null) { lang.send(s, "unknown-player", "player", name); return; }
        forgetPlayer(s, id, name);
    }

    private void forgetFile(UUID id) {
        seenStore.stage(id, at.esoren.vystormantixray.reveal.SeenMemory.Snapshot.EMPTY);
        seenWriter.execute(() -> seenStore.flush(id));
    }

    void forgetPlayer(CommandSender s, UUID target, String name) {
        if (refuse(s)) return;
        Player online = Bukkit.getPlayer(target);
        var m = engine.memory;
        if (m != null) m.forget(target);
        forgetFile(target);
        // an online player also starts his view from scratch, so this session's reveals are not kept again
        Viewer v = online == null ? null : viewers.get(target);
        if (v != null && v.masked) { v.queue.clear(); v.lightLater.clear(); v.state.clear(); v.lastEyeCell = Long.MIN_VALUE; resend(v, online); }
        lang.send(s, "forget-done", "player", online != null ? online.getName() : name);
    }

    /** Chunks and cells the memory keeps for a player (status, Players view). */
    int[] seenCounts(UUID id) { var m = engine == null ? null : engine.memory; return m == null ? null : new int[] {m.chunks(id), m.cells(id)}; }

    // ---- /antixray see ---------------------------------------------------------------------------------------------

    /** /antixray see [player] [on|off]: the real world for one player, until off, quit, restart or the time limit. */
    void see(CommandSender s, String first, String second) {
        if (refuse(s)) return;
        boolean renew = "renew".equalsIgnoreCase(second) || (second == null && "renew".equalsIgnoreCase(first));
        if (renew) {
            if (second == null) { first = "on"; }
            else second = "on";
        }
        if (second != null && !SeeToggles.isState(second)) { lang.send(s, "see-usage"); return; }
        boolean console = !(s instanceof Player);
        SeeToggles.Target t = SeeToggles.target(first, second, console ? null : s.getName());
        if (t == null) { lang.send(s, "see.needs-player"); return; }
        if (!t.other() && !s.hasPermission(SEE)) { lang.send(s, "self-denied"); return; }
        if (!SeeToggles.allowed(t, console, s.hasPermission(ADMIN))) { lang.send(s, "see.others-need-admin"); return; }
        Viewer v = viewerNamed(t.name());
        if (v == null) { lang.send(s, "unknown-player", "player", t.name()); return; }
        boolean on = t.state() == null ? !see.has(v.id) : t.state();
        if (renew) {
            if (!see.has(v.id)) { lang.send(s, "see.already-off", "player", v.name); return; }
            if (settings.seeMaxMinutes() == 0) { lang.send(s, "see.already-on", "player", v.name); return; }
            see.renew(v.id, s.getName(), System.currentTimeMillis());
            owner.getLogger().info("Anti-xray: " + s.getName() + " renewed See for " + v.name + " at " + when(System.currentTimeMillis()));
            reminders.remove(v.id);
        } else if (on) {
            if (!seeOn(v, s.getName())) { lang.send(s, "see.already-on", "player", v.name); return; }
        } else if (!seeOff(v.id, "switched off by " + s.getName())) { lang.send(s, "see.already-off", "player", v.name); return; }
        int max = settings.seeMaxMinutes();
        if (on) {
            if (t.other()) lang.send(s, max > 0 ? "see.on-other" : "see.on-other-no-limit", "player", v.name, "minutes", max);
            if (v.player != null) {
                lang.send(v.player, max > 0 ? "see.on" : "see.on-no-limit", "minutes", max);
                long now = System.currentTimeMillis();
                reminders.put(v.id, now);
                lang.actionBar(v.player, max > 0 ? "see.reminder" : "see.reminder-no-limit", "minutes", max);
            }
        } else {
            if (t.other()) lang.send(s, "see.off-other", "player", v.name);
            if (v.player != null) lang.send(v.player, "see.off");
        }
    }

    /** /antixray for a player with only the see permission: his own state. */
    private void seeState(CommandSender s) {
        if (s instanceof Player p && see.has(p.getUniqueId())) {
            int left = see.minutesLeft(p.getUniqueId(), System.currentTimeMillis(), settings.seeMaxMinutes());
            lang.send(s, left < 0 ? "see.state-on-no-limit" : "see.state-on", "minutes", left);
        } else lang.send(s, "see.state-off");
    }

    /** The viewer of an online player by exact name, or null. */
    private Viewer viewerNamed(String name) {
        Player p = Bukkit.getPlayerExact(name);
        return p == null ? null : viewers.get(p.getUniqueId());
    }

    /** False when it was on already. Logs who switched it, when, and for how long. */
    boolean seeOn(Viewer v, String by) {
        long now = System.currentTimeMillis();
        if (!see.switchOn(v.id, v.name, by, now)) return false;
        if (engine != null) engine.rememberAll(v);
        int max = settings.seeMaxMinutes();
        owner.getLogger().info("Anti-xray: real world ON for " + v.name + " (/antixray see by " + by + " at " + when(now) + "; ends "
                + (max > 0 ? "after " + max + " minutes, " : "") + "when switched off, on quit or on restart).");
        apply(v);
        return true;
    }

    /** False when it was off. Masks the viewer again at once (his chunks are sent again). */
    boolean seeOff(UUID id, String why) {
        SeeToggles.On o = see.switchOff(id);
        if (o == null) return false;
        ended(o, why);
        return true;
    }

    /** Logs the end of a see switch and masks the viewer again. */
    private void ended(SeeToggles.On o, String why) {
        UUID id = o.id();
        reminders.remove(id);
        long now = System.currentTimeMillis();
        owner.getLogger().info("Anti-xray: real world OFF for " + o.name() + " (" + why + " at " + when(now) + ", was on for "
                + Math.max(0, (now - o.since()) / 60_000) + " min).");
        Viewer v = viewers.get(id);
        if (v != null && owner.isEnabled()) apply(v);
    }

    static String when(long millis) {
        return java.time.ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(millis), java.time.ZoneId.systemDefault())
                .truncatedTo(java.time.temporal.ChronoUnit.SECONDS).format(java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    /** Every two seconds: the time limit, and the action bar reminder for everyone who has see on. */
    private final Map<UUID, Long> reminders = new ConcurrentHashMap<>();
    void seeTick() {
        long now = System.currentTimeMillis();
        int max = settings.seeMaxMinutes();
        for (SeeToggles.On o : see.expire(now, max)) {
            ended(o, "time limit of " + max + " minutes");
            Player p = Bukkit.getPlayer(o.id());
            if (p != null) lang.send(p, "see.expired", "minutes", max);
        }
        for (SeeToggles.On o : see.all()) {
            Player p = Bukkit.getPlayer(o.id());
            if (p == null) continue;
            int left = see.minutesLeft(o.id(), now, max);
            Long last = reminders.get(o.id());
            long interval = settings.reminderSeconds() * 1000L;
            long warning = o.since() + max * 60_000L - 60_000L;
            if (last != null && !(left == 1 && last < warning) && (interval == 0 || now - last < interval)) continue;
            reminders.put(o.id(), now);
            lang.actionBar(p, left < 0 ? "see.reminder-no-limit" : "see.reminder", "minutes", left);
        }
    }

    private boolean refuse(CommandSender s) {
        if (offReason == null) return false;
        lang.send(s, "is-off", "reason", diagnosis(s));
        return true;
    }

    void revealAll(CommandSender s, String name) {
        Player p = Bukkit.getPlayerExact(name);
        Viewer v = p == null ? null : viewers.get(p.getUniqueId());
        if (v == null) { lang.send(s, "unknown-player", "player", name); return; }
        v.revealAll = true;
        v.queue.clear();
        showAll(v);
        v.state.clear();
        int n = resend(v, p);
        owner.getLogger().info("Anti-xray: everything revealed for " + p.getName() + " by " + s.getName() + " (" + n + " chunks sent again).");
        lang.send(s, "revealed-all", "player", p.getName(), "chunks", n);
    }

    void reset(CommandSender s, String name) {
        if (refuse(s)) return;
        Player p = Bukkit.getPlayerExact(name);
        Viewer v = p == null ? null : viewers.get(p.getUniqueId());
        if (v == null) { lang.send(s, "unknown-player", "player", name); return; }
        v.revealAll = false;
        v.queue.clear();
        v.state.clear();
        v.lastEyeCell = Long.MIN_VALUE;
        v.masked = wantMasked(p);
        int n = resend(v, p);
        lang.send(s, "reset-done", "player", p.getName(), "chunks", n);
    }

    void world(CommandSender s, String world, String state, boolean confirmed) {
        if (!SeeToggles.isState(state)) { lang.send(s, "world-usage"); return; }
        if (Bukkit.getWorld(world) == null) { lang.send(s, "unknown-world", "world", world); return; }
        boolean on = !state.equalsIgnoreCase("off");
        world = Bukkit.getWorld(world).getName();
        if (s instanceof Player && lastWorld(world, on) && !confirmed) { lang.send(s, "last-world", "world", world); return; }
        setWorld(world, on);
        if (refuse(s)) return;
        if (!settings.protection()) { lang.send(s, "status.switched-off"); return; }
        lang.send(s, on ? "world-on" : "world-off", "world", world);
    }

    void prepare(CommandSender sender, int radius) {
        if (refuse(sender)) return;
        var prep = core.survey().precompute();
        for (World world : Bukkit.getWorlds()) {
            if (!settings.protects(world.getName())) continue;
            var current = prep.job(world).map(job -> job.progress().state()).orElse(null);
            if (current != Vystorm.vystorm_core.survey.SurveyJob.State.RUNNING
                    && current != Vystorm.vystorm_core.survey.SurveyJob.State.PAUSED) {
                Location spawn = world.getSpawnLocation();
                prep.start(world, spawn.getBlockX(), spawn.getBlockZ(), radius,
                        Vystorm.vystorm_core.survey.JobOptions.defaults().withGenerate(false));
                lang.send(sender, "survey-start", "world", world.getName(), "x", spawn.getBlockX(),
                        "z", spawn.getBlockZ(), "radius", radius);
            }
            prep.job(world).ifPresent(job -> {
                var progress = job.progress();
                lang.send(sender, "survey-progress", "world", world.getName(), "done", progress.done(), "total", progress.total());
            });
        }
    }

    /** /antixray status. */
    void status(CommandSender s) {
        for (String line : statusLines(s)) s.sendMessage(line);
    }

    List<String> statusLines(CommandSender s) {
        List<String> out = new ArrayList<>();
        String state = offReason != null ? lang.plain(s, "status.off", "reason", diagnosis(s))
                : settings.protection() ? lang.plain(s, "status.on") : lang.plain(s, "status.switched-off");
        out.add(lang.plain(s, "status.title", "state", state));
        out.add(lang.plain(s, "status.selftest", "result", offReason != null ? diagnosis(s) : engine == null ? lang.plain(s, "selftest-pending") : "PASS", "platform", Platform.describe()));
        if (engine == null) return out;
        int masked = 0;
        for (Viewer v : viewers.values()) if (v.player != null && masked(v.player)) masked++;
        out.add(lang.plain(s, "status.players", "masked", masked, "online", viewers.size()));
        out.add(lang.plain(s, "status.see", "players", see.names(System.currentTimeMillis(), settings.seeMaxMinutes())));
        List<String> repairs = viewers.values().stream().filter(v -> v.revealAll).map(v -> v.name)
                .sorted(String.CASE_INSENSITIVE_ORDER).toList();
        if (!repairs.isEmpty()) out.add(lang.plain(s, "repair-overrides", "players", String.join(", ", repairs)));
        var mem = engine.memory;
        if (mem == null) out.add(lang.plain(s, "status.memory-off"));
        else { int ch = 0; for (UUID id : mem.loaded()) ch += mem.chunks(id); out.add(lang.plain(s, "status.memory", "players", mem.players(), "chunks", ch, "hits", stats.get("chunksFromMemory"))); }
        long before = corePath != null ? corePath.bytesBefore() : stats.get("bytesBefore"), after = corePath != null ? corePath.bytesAfter() : stats.get("bytesAfter");
        Stats.Samples ns = stats.samples("chunkNanosNetty");
        String micros = corePath != null ? corePath.micros() : ns == null ? "-" : String.format(Locale.ROOT, "%.0f/%.0f", ns.percentile(.5) / 1e3, ns.percentile(.95) / 1e3);
        out.add(lang.plain(s, "status.chunks", "chunks", stats.get("chunksMasked"), "failClosed", stats.get("chunksFailClosed"),
                "held", stats.get("chunksHeld"), "timeouts", stats.get("holdTimeouts"),
                "saved", before == 0 ? "0 %" : String.format(Locale.ROOT, "%.0f %%", 100.0 * (before - after) / before),
                "micros", micros));
        double ms = cost.millisPerSecond();
        out.add(lang.plain(s, "status.cost", "ms", String.format(Locale.ROOT, "%.1f", ms),
                "share", String.format(Locale.ROOT, "%.2f %%", ms / 10.0),
                "perPlayer", masked == 0 ? "-" : String.format(Locale.ROOT, "%.2f", ms / masked)));
        out.add(lang.plain(s, "status.reveals", "pairs", stats.get("pairsQueued"), "cells", stats.get("revealCells"),
                "kb", stats.get("revealBytes") / 1024, "digs", stats.get("digReveals"), "rescues", stats.get("stuckRescues"),
                "corrections", stats.get("corrections")));
        for (World w : Bukkit.getWorlds()) {
            core.survey().precompute().job(w).ifPresent(job -> {
                var progress = job.progress();
                out.add(lang.plain(s, "survey-progress", "world", w.getName(), "done", progress.done(), "total", progress.total()));
            });
            WorldMasks wm = engine.world(w.getUID());
            int loaded = w.getLoadedChunks().length;
            out.add(lang.plain(s, "status.world", "world", w.getName(), "state", lang.plain(s, offReason == null && settings.protection() && settings.protects(w.getName()) ? "status.protected" : "status.unprotected"),
                    "surveyed", wm == null ? 0 : wm.size(), "loaded", loaded, "cells", core.survey().openCells().tracked(w),
                    "paper", lang.plain(s, Compat.paperState(nms.paperAntiXray(w)))));
        }
        String conflict = Compat.conflicts(this);
        if (!conflict.isEmpty()) out.add(lang.plain(s, "activation-conflict", "names", conflict));
        String compat = Compat.integrations(this, s);
        if (!compat.isEmpty()) out.add(lang.plain(s, "status.compat", "notes", compat));
        return out;
    }

    /** The class name of Paper's anti-xray controller of a world, null when unknown. */
    String paperAntiXray(World w) { return nms == null ? null : nms.paperAntiXray(w); }

    boolean masked(Player p) { Viewer v = viewers.get(p.getUniqueId()); return v != null && v.masked && !v.revealAll && settings.protects(p.getWorld().getName()); }
}
