package at.esoren.vystormantixray;

import Vystorm.vystorm_core.CoreApi;
import Vystorm.vystorm_core._uiMethods.admin.AdminModule;
import Vystorm.vystorm_core._uiMethods.menu.MenuCategory;
import Vystorm.vystorm_core.panel.Panel;
import Vystorm.vystorm_core.panel.PanelContext;
import Vystorm.vystorm_core.panel.PanelOpenResult;
import Vystorm.vystorm_core.panel.PanelSpec;
import Vystorm.vystorm_core.panel.Panels;
import Vystorm.vystorm_core.panel.PanelsInterface;
import Vystorm.vystorm_core.panel.Result;
import Vystorm.vystorm_core.panel.Ui;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

/**
 * The admin menu: status, the master switch, the protected worlds and the Players view. A Core panel
 * (Vystorm Screens or the client mod) with a chest menu as fallback; every button runs the same code as the commands.
 */
final class AdminMenu {
    private final FullMode plugin;
    private final Panels panels;
    /** The Players view is registered (Core with {@code panel-fallback-context}). */
    private boolean players;

    AdminMenu(FullMode plugin, PanelsInterface part) {
        this.plugin = plugin;
        this.panels = part.of(plugin.owner);
    }

    void register() {
        panels.register("admin", PanelSpec.builder(plugin.lang().ref("menu.title"))
                .access(p -> plugin.owner.isEnabled() && p.hasPermission(FullMode.ADMIN))
                .dialogFallback(true)
                .render(this::render)
                .fallback(p -> Chest.open(plugin, p)).build());
        panels.register("personal", PanelSpec.builder(plugin.lang().ref("menu.see"))
                .access(p -> plugin.owner.isEnabled() && p.hasPermission(FullMode.SEE))
                .menu(MenuCategory.WORLD, Material.SPYGLASS, plugin.lang().ref("menu.see")).dialogFallback(true)
                .render(ctx -> Panel.page(plugin.lang().ref("menu.title")).children(seeToggle(ctx.player()))
                        .footer(Ui.button("back").label(plugin.lang().ref("menu.hub")).ghost().onClick(a -> { hub(a.player(), false); return Result.ok(); })))
                .fallback(p -> Chest.personal(plugin, p)).build());
        plugin.core().admin().register(plugin.owner, new AdminModule("antixray", "Anti-Xray", plugin.owner.getName(),
                "antixray", FullMode.ADMIN, "antixray menu", List.of()));
        plugin.owner.getServer().getPluginManager().registerEvents(new Chest.Clicks(), plugin.owner);
        // the Players view names Core 0.71.0 types: its class is loaded only after the capability check
        try { if (CoreApi.has("panel-fallback-context")) { new PlayersMenu(plugin, this).register(panels); players = true; } }
        catch (RuntimeException | LinkageError failure) { plugin.owner.getLogger().fine("Players view not registered: " + failure); }
    }

    boolean players() { return players; }

    /** Opens the Players view (screen or its chest); false when it is not there. */
    boolean openPlayers(Player p) {
        if (!players) return false;
        PanelOpenResult r = panels.open(p, PlayersMenu.PANEL);
        return r != null && r != PanelOpenResult.NONE;
    }

    boolean open(Player p) {
        PanelOpenResult r = panels.open(p, p.hasPermission(FullMode.ADMIN) ? "admin" : "personal");
        return r != null && r != PanelOpenResult.NONE;
    }

    private static void hub(Player p, boolean admin) {
        p.performCommand(admin ? "vadmin" : "vmenu");
    }

    private Ui.Toggle seeToggle(Player p) {
        return Ui.toggle("see", plugin.lang().ref("menu.see")).description(seeLine(plugin, p)).value(plugin.see.has(p.getUniqueId()))
                .onChange((a, v) -> { plugin.commands().see(a.player(), v ? "on" : "off", null); a.refresh(); return Result.ok(); });
    }

    void changeWorld(Player p, String world, boolean on, Runnable back) {
        if (!p.hasPermission(FullMode.ADMIN)) { plugin.lang().send(p, "admin-denied"); return; }
        Runnable apply = () -> {
            if (p.hasPermission(FullMode.ADMIN)) plugin.commands().world(p, world, on ? "on" : "off", true);
            back.run();
        };
        if (plugin.lastWorld(world, on)) {
            plugin.core().dialogs().confirm(plugin.owner, p, plugin.lang().plain(p, "menu.worlds"),
                    plugin.lang().plain(p, "last-world", "world", world), apply, back, q -> q.hasPermission(FullMode.ADMIN));
        } else apply.run();
    }

    Panel render(PanelContext ctx) {
        Player p = ctx.player();
        var lang = plugin.lang();
        var status = Ui.section(lang.ref("menu.status"));
        for (String line : plugin.commands().statusLines(p)) status.child(Ui.text(line));
        var main = Ui.section(lang.ref("menu.switches")).list().child(Ui.toggle("protection", lang.ref("switch-names.protection"))
                .description(plugin.offReason() == null ? lang.ref("switches.protection") : plugin.diagnosis(p)).value(plugin.offReason() == null && plugin.settings.protection()).onChange((a, v) -> {
                    if (v && plugin.offReason() != null) return Result.error(plugin.diagnosis(p));
                    plugin.setProtection(v);
                    a.refresh();
                    return Result.ok();
                }));
        if (p.hasPermission(FullMode.SEE))
            main.child(seeToggle(p));
        var worlds = Ui.section(lang.ref("menu.worlds")).list();
        for (World w : Bukkit.getWorlds())
            worlds.child(Ui.toggle("w-" + w.getName(), w.getName()).value(plugin.offReason() == null && plugin.settings.protection() && plugin.settings.protects(w.getName())).onChange((a, v) -> {
                changeWorld(a.player(), w.getName(), v, () -> open(a.player()));
                return Result.ok();
            }));
        if (players)
            main.child(Ui.button("players").label(lang.ref("menu.players")).icon(Ui.item(Material.PLAYER_HEAD)).tooltip(lang.ref("menu.players-desc")).navigate(PlayersMenu.PANEL, ""));
        // 0.6.0: switches and worlds first, the long status lines below them; back to the hub in the footer
        return Panel.page(lang.ref("menu.title")).icon(Ui.item(Material.DEEPSLATE)).size(Panel.Size.LARGE).children(main, worlds, status)
                .footer(Ui.button("hub").label(lang.ref("menu.hub")).ghost().onClick(a -> { hub(a.player(), true); return Result.ok(); }));
    }

    /** "On, 12 minutes left" or "Off: you are masked like every player", in the viewer's language. */
    static String seeLine(FullMode plugin, Player p) {
        var lang = plugin.lang();
        if (!plugin.see.has(p.getUniqueId())) return lang.plain(p, "menu.see-off");
        int left = plugin.see.minutesLeft(p.getUniqueId(), System.currentTimeMillis(), plugin.settings.seeMaxMinutes());
        return left < 0 ? lang.plain(p, "menu.see-on-no-limit") : lang.plain(p, "menu.see-on", "minutes", left);
    }

    /** The chest fallback. */
    static final class Chest implements InventoryHolder {
        static final class Clicks implements Listener {
            @EventHandler public void click(InventoryClickEvent e) {
                if (!(e.getInventory().getHolder() instanceof Chest c)) return;
                e.setCancelled(true);
                if (!(e.getWhoClicked() instanceof Player p) || e.getClickedInventory() != e.getInventory()) return;
                Consumer<Player> action = c.actions.get(e.getRawSlot());
                if (action == null) return;
                // Opening a different inventory inside InventoryClickEvent can overwrite the new view.
                c.plugin.tasks().entity(p, () -> {
                    if (p.isOnline() && p.getOpenInventory().getTopInventory().getHolder() == c) c.run(p, action);
                });
            }

            @EventHandler public void drag(InventoryDragEvent e) { if (e.getInventory().getHolder() instanceof Chest) e.setCancelled(true); }
        }

        private void run(Player p, Consumer<Player> action) {
            if (!p.hasPermission(permission)) {
                p.closeInventory();
                plugin.lang().send(p, permission.equals(FullMode.ADMIN) ? "admin-denied" : "self-denied");
                return;
            }
            action.accept(p);
        }

        private final Map<Integer, Consumer<Player>> actions = new HashMap<>();
        private Inventory inventory;
        private String permission = FullMode.ADMIN;
        private FullMode plugin;

        @Override public Inventory getInventory() { return inventory; }

        static void personal(FullMode plugin, Player p) {
            var lang = plugin.lang();
            Chest c = create(plugin, p, lang.component(p, "menu.title"));
            c.permission = FullMode.SEE;
            c.put(plugin, 13, Material.SPYGLASS, lang.component(p, "menu.see"), List.of(seeLine(plugin, p)), q -> {
                plugin.commands().see(q, plugin.see.has(q.getUniqueId()) ? "off" : "on", null);
                personal(plugin, q);
            });
            navigation(plugin, c, p, false);
            c.show(p);
        }

        static void navigation(FullMode plugin, Chest c, Player p, boolean admin) {
            c.put(plugin, 45, Material.ARROW, plugin.lang().component(p, "menu.hub"), List.of(), q -> hub(q, admin));
            c.put(plugin, 53, Material.BARRIER, plugin.lang().component(p, "menu.close"), List.of(), Player::closeInventory);
        }

        static void open(FullMode plugin, Player p) { open(plugin, p, 0); }

        static void open(FullMode plugin, Player p, int requestedPage) {
            var lang = plugin.lang();
            Chest c = create(plugin, p, lang.component(p, "menu.title"));
            List<String> lines = plugin.commands().statusLines(p);
            c.put(plugin, 4, Material.BOOK, Component.text(lines.isEmpty() ? "" : lines.get(0)), lines.subList(Math.min(1, lines.size()), lines.size()), null);
            boolean on = plugin.offReason() == null && plugin.settings.protection();
            c.put(plugin, 10, on ? Material.LIME_DYE : Material.GRAY_DYE, lang.component(p, on ? "menu.chest-on" : "menu.chest-off"),
                    List.of(plugin.offReason() == null ? lang.plain(p, "switches.protection") : plugin.diagnosis(p)), q -> {
                        if (on) plugin.commands().switchOff(q); else plugin.commands().switchOn(q);
                        open(plugin, q, requestedPage);
                    });
            if (plugin.menu() != null && plugin.menu().players())
                c.put(plugin, 14, Material.PLAYER_HEAD, lang.component(p, "menu.players"), List.of(lang.plain(p, "menu.players-desc")),
                        q -> plugin.menu().openPlayers(q));
            if (p.hasPermission(FullMode.SEE)) {
                boolean seeing = plugin.see.has(p.getUniqueId());
                c.put(plugin, 12, seeing ? Material.SPYGLASS : Material.STONE, lang.component(p, seeing ? "menu.chest-see-on" : "menu.chest-see-off"),
                        List.of(seeLine(plugin, p)), q -> { plugin.commands().see(q, plugin.see.has(q.getUniqueId()) ? "off" : "on", null); open(plugin, q, requestedPage); });
            }
            int slot = 19;
            var page = MenuPage.of(Bukkit.getWorlds(), 7, requestedPage);
            for (World w : page.items()) {
                boolean prot = plugin.offReason() == null && plugin.settings.protection() && plugin.settings.protects(w.getName());
                c.put(plugin, slot++, prot ? Material.DEEPSLATE : Material.GLASS, Component.text(w.getName()),
                        List.of(lang.plain(p, prot ? "status.protected" : "status.unprotected")), q -> plugin.menu().changeWorld(q, w.getName(), !prot, () -> open(plugin, q, page.index())));
            }
            navigation(plugin, c, p, true);
            String label = page.label();
            if (page.index() > 0) c.put(plugin, 37, Material.ARROW, Component.text("← " + label), List.of(), q -> open(plugin, q, page.index() - 1));
            c.put(plugin, 40, Material.MAP, Component.text(label), List.of(), null);
            if (page.index() + 1 < page.count()) c.put(plugin, 43, Material.ARROW, Component.text(label + " →"), List.of(), q -> open(plugin, q, page.index() + 1));
            c.show(p);
        }

        /** An empty 54-slot chest of this menu (its clicks run the actions put into it). */
        static Chest create(FullMode plugin, Player p, Component title) {
            Chest c = new Chest();
            c.plugin = plugin;
            c.inventory = plugin.core().compat().platform().createInventory(c, 54, title);
            return c;
        }

        void show(Player p) { p.openInventory(inventory); }

        void put(FullMode plugin, int slot, Material m, Component name, List<String> lore, Consumer<Player> action) {
            var platform = plugin.core().compat().platform();
            ItemStack item = new ItemStack(m);
            List<Component> l = new ArrayList<>();
            for (String s : lore) l.add(Component.text(s).decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE));
            platform.editMeta(item, meta -> {
                platform.displayName(meta, name.decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE));
                platform.lore(meta, l);
            });
            inventory.setItem(slot, item);
            if (action != null) actions.put(slot, action);
        }
    }
}
