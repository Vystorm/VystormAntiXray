package at.esoren.vystormantixray;

import Vystorm.vystorm_core.API;
import Vystorm.vystorm_core.CoreApi;
import Vystorm.vystorm_core._coreMethods.eventRegulator.EventStage;
import Vystorm.vystorm_core.lang.Lang;
import Vystorm.vystorm_core.survey.ChunkSurvey;
import at.esoren.vystormantixray.command.AdminCommands;
import at.esoren.vystormantixray.command.AntiXrayCommand;
import at.esoren.vystormantixray.config.internal.WorldSelection;
import at.esoren.vystormantixray.connection.Connections;
import at.esoren.vystormantixray.connection.ViewerListener;
import at.esoren.vystormantixray.hooks.ClientBlocksHook;
import at.esoren.vystormantixray.hooks.SurveyHook;
import at.esoren.vystormantixray.integration.Compat;
import at.esoren.vystormantixray.live.DigReveals;
import at.esoren.vystormantixray.live.EntityHider;
import at.esoren.vystormantixray.live.Cost;
import at.esoren.vystormantixray.live.EyeWatch;
import at.esoren.vystormantixray.live.MaskTicker;
import at.esoren.vystormantixray.mask.MaskBuilder;
import at.esoren.vystormantixray.mask.ViewerState;
import at.esoren.vystormantixray.memory.SeenService;
import at.esoren.vystormantixray.platform.Filter;
import at.esoren.vystormantixray.platform.Nms;
import at.esoren.vystormantixray.platform.Platform;
import at.esoren.vystormantixray.platform.SelfTest;
import at.esoren.vystormantixray.platform.Sender;
import at.esoren.vystormantixray.platform.Tap;
import at.esoren.vystormantixray.see.SeeService;
import at.esoren.vystormantixray.see.SeeToggles;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Anti-xray on Vystorm Core's world survey: everything below the surface goes to the client as stone (deepslate
 * below y 0); rooms, caves and interiors are revealed when the player really gets there. The world is never changed.
 * Paper, Purpur and Spigot 26.2 and newer 26.x in this version; anywhere else the plugin stays off and says why.
 *
 * <p>The runtime hub: it owns the state (Core hub, settings, viewers, engine, connections) and the start and stop, and
 * builds the feature parts ({@code connection}, {@code live}, {@code see}, {@code memory}, {@code command}), which reach
 * the state through the accessors here. Server thread unless a method says otherwise. Internal, not API.
 */
public final class FullMode {
    final JavaPlugin owner;

    FullMode(JavaPlugin owner) {
        this.owner = owner;
    }

    public static final String ADMIN = "vystormantixray.admin", SEE = "vystormantixray.see";
    /** Nodes that exempted players in 0.1.0; read only to tell owners who still grant them that they do nothing now. */
    public static final List<String> OLD_NODES = List.of("vystormantixray.bypass", "vystormantixray.spectator");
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
    private AdminMenu menu;
    private long started;
    /** The plugin's Core task group (null while Core is missing); closed in onDisable. */
    private Vystorm.vystorm_core.schedule.TaskGroup tasks;

    // the feature parts (built with the hub; they reach the state through the accessors below)
    private final SeenService memory = new SeenService(this);
    private final SeeService seeing = new SeeService(this);
    private final Connections connections = new Connections(this);
    private final DigReveals digs = new DigReveals(this);
    private final EntityHider entityHider = new EntityHider(this);
    private final EyeWatch watch = new EyeWatch(this);
    private final MaskTicker ticker = new MaskTicker(this);
    private final AdminCommands commands = new AdminCommands(this);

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
        core.command().register(owner, lang, AntiXrayCommand.spec(commands));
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
    public boolean atChunk(World w, int cx, int cz, Runnable work) {
        if (tasks == null) { work.run(); return true; } // no Core task group (unit tests): the caller's thread
        if (Vystorm.vystorm_core.schedule.TaskGroup.owns(new Location(w, (cx << 4) + 8, 0, (cz << 4) + 8))) { work.run(); return true; }
        tasks.region(w, cx, cz, work);
        return false;
    }

    /** Runs {@code work} at once on the player's own thread (always on Paper's main thread), otherwise on his next tick (Folia). */
    public void forPlayer(Player p, Runnable work) {
        if (tasks == null) work.run(); // no Core task group (unit tests): the caller's thread
        else tasks.runFor(p, work);
    }

    private void off(String why) {
        if (offReason != null) return;
        offReason = why;
        owner.getLogger().warning("Anti-xray is OFF: " + why);
    }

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
            memory.open(core, owner.getDataFolder().toPath().resolve("seen"), owner.getLogger());
            memory.apply();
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
        owner.getServer().getPluginManager().registerEvents(new ViewerListener(this), owner);
        var stages = core.priority().stages();
        stages.handle(owner, org.bukkit.event.player.PlayerTeleportEvent.class, EventStage.PROTECT, connections::beforeTeleport);
        stages.handle(owner, BlockBreakEvent.class, EventStage.OBSERVE, digs::broken);
        stages.handle(owner, EntityExplodeEvent.class, EventStage.OBSERVE, e -> digs.exploded(e.getLocation().getWorld(), e.blockList()));
        stages.handle(owner, BlockExplodeEvent.class, EventStage.OBSERVE, e -> digs.exploded(e.getBlock().getWorld(), e.blockList()));
        // the seen memory's edit log: every way a block of a remembered place can change
        stages.handle(owner, org.bukkit.event.block.BlockPlaceEvent.class, EventStage.OBSERVE, e -> digs.edited(e.getBlock()));
        stages.handle(owner, org.bukkit.event.block.BlockPistonExtendEvent.class, EventStage.OBSERVE, e -> { digs.edited(e.getBlock()); for (Block b : e.getBlocks()) digs.edited(b); });
        stages.handle(owner, org.bukkit.event.block.BlockPistonRetractEvent.class, EventStage.OBSERVE, e -> { digs.edited(e.getBlock()); for (Block b : e.getBlocks()) digs.edited(b); });
        stages.handle(owner, org.bukkit.event.entity.EntityChangeBlockEvent.class, EventStage.OBSERVE, e -> digs.edited(e.getBlock()));
        cost.start();
        tasks.timer(1, 1, cost.timed(ticker::tick));
        tasks.timer(2, 2, cost.timed(watch::eyes));
        tasks.timer(5, 5, cost.timed(entityHider::entities));
        tasks.timer(10, 10, cost.timed(watch::slow));
        tasks.timer(20, 20, cost.timed(this::decideAll));
        tasks.timer(40, 40, cost.timed(seeing::seeTick));
        tasks.timer(1200, 1200, connections::reportFailures);
        tasks.timer(6000, 6000, () -> memory.saveSeen(false));
        tasks.timer(1200, 72000, memory::retireOld);
        // players already online (a plugin reload or re-enable) hold chunks sent without this filter: masked ones get them again
        for (Player p : Bukkit.getOnlinePlayers()) forPlayer(p, () -> { if (p.isOnline()) connections.join(p, true); });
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

    /** Sends up to 16 chunks of the queued refreshes (every tick). */
    public void refreshChunks() {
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

    /** Queues every chunk the player holds to be sent again, nearest first; returns how many. */
    public int resend(Viewer v, Player p) {
        Set<Long> held = corePath == null ? v.heldChunks : corePath.held(p);
        int x = p.getLocation().getBlockX() >> 4, z = p.getLocation().getBlockZ() >> 4;
        List<Long> nearby = new ArrayList<>(held);
        nearby.sort(java.util.Comparator.comparingDouble(k -> Math.hypot(ViewerState.keyX(k) - x, ViewerState.keyZ(k) - z)));
        synchronized (refreshes) { refreshes.put(v.id, new Refresh(v, p.getWorld().getUID(), nearby.iterator())); }
        return nearby.size();
    }

    public void onDisable() {
        connections.reportFailures();
        memory.stop();
        for (SeeToggles.On o : see.all()) seeing.seeOff(o.id(), "the plugin stops (server stop or reload)");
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
            try { entityHider.showAll(v); } catch (RuntimeException ignored) { }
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

    /** A chunk's survey arrived: its masks are kept, and the chunk and its neighbours are corrected for the viewers. */
    public void record(ChunkSurvey s) {
        WorldMasks wm = engine.world(s.worldId());
        if (wm == null || !wm.put(s)) return;
        if (viewers.isEmpty()) return;
        engine.dirty(s.worldId(), s.chunkX(), s.chunkZ());
        for (int[] o : MaskBuilder.OFFSETS) engine.dirty(s.worldId(), s.chunkX() + o[0], s.chunkZ() + o[1]);
    }

    /** Fill blocks of a world: stone and deepslate in the Overworld, netherrack in the Nether, end stone in the End. */
    public int[] fill(World w) {
        int minY = w.getMinHeight(), sections = (w.getMaxHeight() - minY) >> 4;
        return switch (w.getEnvironment()) {
            case NETHER -> MaskBuilder.fill(minY, sections, nms.defaultId("NETHERRACK"), nms.defaultId("NETHERRACK"));
            case THE_END -> MaskBuilder.fill(minY, sections, nms.defaultId("END_STONE"), nms.defaultId("END_STONE"));
            default -> MaskBuilder.fill(minY, sections, nms.defaultId("STONE"), nms.defaultId("DEEPSLATE"));
        };
    }

    /** Adds a world's masks and dimension (start and world load). */
    public void addWorld(World w) {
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
                if (!now) entityHider.showAll(v);
                v.state.clear();
                resend(v, v.player);
            }
        }
    }

    // ---- the masked state -------------------------------------------------------------------------------------------

    /** Whether a player gets the masked world now (no permission, op state or game mode is asked). */
    public boolean wantMasked(Player p) {
        // the world is checked per chunk by the filter (Engine.protectedWorlds), so a world change needs no new decision
        return MaskRule.masked(p, offReason == null && engine != null, settings.protection(), see);
    }

    public boolean wantMasked(UUID id) { return MaskRule.masked(id, offReason == null && engine != null, settings.protection(), see); }

    private void decideAll() { for (Player p : Bukkit.getOnlinePlayers()) forPlayer(p, () -> decide(p)); }

    /** Applies a change of the masked state to any viewer: a player gets his chunks again, a viewer without a player only the state. */
    public void apply(Viewer v) {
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
        try { entityHider.showAll(v); }
        catch (RuntimeException failed) { // the chunks below must still go out real
            engine.warn("show entities", "Anti-xray: hidden entities could not all be shown again (" + failed + "); they appear when they move or the chunk is sent again.");
        }
        v.state.clear();
        if (resend && v.player != null && v.player.isOnline() && sender != null) resend(v, v.player);
    }

    /** Whether the player is masked now in his world (status, Players view). */
    public boolean masked(Player p) { Viewer v = viewers.get(p.getUniqueId()); return v != null && v.masked && !v.revealAll && settings.protects(p.getWorld().getName()); }

    // ---- settings ---------------------------------------------------------------------------------------------------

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
            if (!engine.hideEntities) viewers.values().forEach(entityHider::showAll);
            memory.apply();
        }
        if (corePath != null) corePath.holdMillis(settings.holdMillis());
        if (offReason == null && engine != null) { applyWorlds(); decideAll(); }
    }

    public void setProtection(boolean on) {
        owner.getConfig().set(Feature.PROTECTION.path, on);
        owner.saveConfig();
        reload();
    }

    public void setWorld(String world, boolean on) {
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

    private List<String> worldSelection(String world, boolean on) {
        if (settings.worlds().isEmpty() && !on && Bukkit.getWorlds().stream().map(World::getName)
                .noneMatch(w -> !w.equalsIgnoreCase(world) && settings.protects(w))) return null;
        return WorldSelection.worldsAfter(owner.getConfig().getStringList("protection.worlds"),
                Bukkit.getWorlds().stream().map(World::getName).toList(), world, on);
    }

    /** Whether switching this world would leave no world protected. */
    public boolean lastWorld(String world, boolean on) {
        return settings.protection() && worldSelection(world, on) == null;
    }

    // ---- menus and replies -------------------------------------------------------------------------------------------

    /** The menu of the player (admin or personal); without a menu, the status or his see state. */
    public void openMenu(Player p) { if (menu == null || !menu.open(p)) { if (p.hasPermission(ADMIN)) commands.status(p); else if (p.hasPermission(SEE)) seeing.seeState(p); } }

    /** True (and tells the sender why) while the plugin is off. */
    public boolean refuse(CommandSender s) {
        if (offReason == null) return false;
        lang.send(s, "is-off", "reason", diagnosis(s));
        return true;
    }

    public String diagnosis(CommandSender sender) {
        return lang.plain(sender, offReason != null && offReason.startsWith("switched itself off") ? "live-failure" : startupDiagnosis);
    }

    /** The class name of Paper's anti-xray controller of a world, null when unknown. */
    public String paperAntiXray(World w) { return nms == null ? null : nms.paperAntiXray(w); }

    /** The conflicts with other anti-xray (Paper's own) for the status and the switch-on. */
    public String conflicts() { return Compat.conflicts(this); }

    /** Notes about other plugins for /antixray status. */
    public String integrations(CommandSender s) { return Compat.integrations(this, s); }

    /** The state of Paper's own anti-xray in a world as a language key (status). */
    public String paperState(World w) { return Compat.paperState(nms.paperAntiXray(w)); }

    // ---- accessors for the feature parts (Internal, not API.) --------------------------------------------------------

    public JavaPlugin owner() { return owner; }

    public String offReason() { return offReason; }

    public Lang lang() { return lang; }

    public API core() { return core; }

    public Settings settings() { return settings; }

    /** True while the protection can work (started, not off). */
    public boolean running() { return offReason == null && engine != null; }

    public Engine engine() { return engine; }

    public Nms nms() { return nms; }

    public Filter filter() { return filter; }

    public Sender sender() { return sender; }

    /** Core's packet view while it runs the handlers, null with the own handlers. */
    public PacketPath corePath() { return corePath; }

    /** Whether Core client blocks at hidden cells are in use. */
    public boolean clientBlocksInUse() { return clientBlocks != null; }

    /** Core client blocks: answers for the cells the filters saw updates at (every tick). */
    public void tickClientBlocks() { if (clientBlocks != null) clientBlocks.tick(viewers.values()); }

    public Stats stats() { return stats; }

    public Cost cost() { return cost; }

    public Map<UUID, Viewer> viewers() { return viewers; }

    public SeeToggles seeToggles() { return see; }

    public Vystorm.vystorm_core.schedule.TaskGroup tasks() { return tasks; }

    public ExecutorService workers() { return workers; }

    public boolean bitsetBytes() { return bitsetBytes; }

    public String selfTest() { return selfTest; }

    /** The view other plugins get (null before onEnable got that far). */
    private ViewService view;

    AdminMenu menu() { return menu; }

    public SeenService memory() { return memory; }

    public SeeService seeing() { return seeing; }

    public Connections connections() { return connections; }

    public DigReveals digs() { return digs; }

    public EntityHider entityHider() { return entityHider; }

    public EyeWatch watch() { return watch; }

    public MaskTicker ticker() { return ticker; }

    public AdminCommands commands() { return commands; }
}
