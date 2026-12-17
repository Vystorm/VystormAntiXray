package at.esoren.vystormantixray;

import Vystorm.vystorm_core.panel.FallbackContext;
import Vystorm.vystorm_core.panel.Panel;
import Vystorm.vystorm_core.panel.PanelAction;
import Vystorm.vystorm_core.panel.PanelContext;
import Vystorm.vystorm_core.panel.PanelSession;
import Vystorm.vystorm_core.panel.PanelSpec;
import Vystorm.vystorm_core.panel.Panels;
import Vystorm.vystorm_core.panel.Result;
import Vystorm.vystorm_core.panel.Ui;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;

/**
 * The admin menu's Players view ({@code players}): every online player with his state (masked or real world,
 * {@code /antixray see} on) and, for the chosen player, the buttons of {@code /antixray see|reveal-all|reset|forget
 * <player>}. Every button runs the command's own code. The chosen player lives in the panel session, so a refresh and
 * the chest fallback (a {@link FallbackContext} fallback, Core 0.71.0) show the same player.
 * <p>Names {@link FallbackContext}: only loaded after {@code CoreApi.has("panel-fallback-context")} (see
 * {@link AdminMenu#register()}).
 */
final class PlayersMenu {
    static final String PANEL = "players", PLAYER = "player", PAGE = "page", FILTER = "filter";
    /** Chest slots: heads 0 to 44, then the bottom row. */
    static final int SCREEN_ROWS = 5, HEADS = 45, SLOT_BACK = 45, SLOT_STATE = 46, SLOT_SEE = 47, SLOT_REVEAL = 48, SLOT_RESET = 49, SLOT_FORGET = 50, SLOT_HINT = 49;

    /** One online player as the view shows him. */
    record Row(UUID id, String name, boolean masked, boolean revealed, boolean seeing) {}

    /** The lang keys of a row's state, in the order they are shown ("masked · sees the real world"). */
    static List<String> stateKeys(Row r) {
        List<String> keys = new ArrayList<>();
        keys.add(r.revealed() && !r.seeing() ? "menu.players-revealed" : !r.masked() ? "menu.players-real" : "menu.players-masked");
        if (r.seeing()) keys.add("menu.players-seeing");
        return keys;
    }

    /** The row whose id the session holds, or null (nobody chosen, or he left). */
    static Row chosen(List<Row> rows, Object id) {
        if (id == null) return null;
        for (Row r : rows) if (r.id().toString().equals(id.toString())) return r;
        return null;
    }

    /** The full roster, sorted before filtering and paging. */
    static List<Row> rows(Collection<? extends Player> online, java.util.function.Function<Player, Row> row) {
        return online.stream().sorted(Comparator.comparing(Player::getName, String.CASE_INSENSITIVE_ORDER)).map(row).toList();
    }

    private final FullMode plugin;
    private final AdminMenu admin;

    PlayersMenu(FullMode plugin, AdminMenu admin) {
        this.plugin = plugin;
        this.admin = admin;
    }

    void register(Panels panels) {
        panels.register(PANEL, PanelSpec.builder(plugin.lang().ref("menu.players-title"))
                .access(p -> plugin.owner.isEnabled() && p.hasPermission(FullMode.ADMIN))
                .render(this::render)
                .dialogFallback(true).contextFallback(this::chest).build());
    }

    Row row(Player p) {
        UUID id = p.getUniqueId();
        Viewer v = plugin.viewers.get(id);
        return new Row(id, p.getName(), plugin.masked(p), v != null && v.revealAll, plugin.see.has(id));
    }

    List<Row> rows() { return rows(Bukkit.getOnlinePlayers(), this::row); }

    static MenuPage<Row> page(List<Row> rows, String filter, int index, int size) {
        String needle = filter.strip().toLowerCase(java.util.Locale.ROOT);
        return MenuPage.of(rows.stream().filter(r -> r.name().toLowerCase(java.util.Locale.ROOT).contains(needle)).toList(), size, index);
    }

    private MenuPage<Row> page(PanelSession session, int size) {
        Integer index = session.get(PAGE);
        return page(rows(), filter(session), index == null ? 0 : index, size);
    }

    private static String filter(PanelSession session) {
        String value = session.get(FILTER);
        return value == null ? "" : value;
    }

    private static void setFilter(PanelSession session, String value) {
        session.put(FILTER, value);
        session.put(PAGE, 0);
        session.remove(PLAYER);
    }

    String stateLine(Player viewer, Row r) {
        List<String> parts = new ArrayList<>();
        for (String k : stateKeys(r)) parts.add(plugin.lang().plain(viewer, k));
        return String.join(" · ", parts);
    }

    // ---- the panel -------------------------------------------------------------------------------------------------

    Panel render(PanelContext ctx) {
        var lang = plugin.lang();
        Player viewer = ctx.player();
        var page = page(ctx.session(), SCREEN_ROWS);
        List<Row> rows = page.items();
        Row sel = chosen(rows, ctx.session().get(PLAYER));
        Ui.ListView list = Ui.list("players").empty(lang.ref("menu.players-none")).selected(sel == null ? null : sel.id().toString())
                .items(rows, r -> Ui.listItem(r.id().toString(), r.name()).subtitle(stateLine(viewer, r)).icon(Ui.item(Material.PLAYER_HEAD)))
                .onSelect((a, key) -> { a.session().put(PLAYER, key); a.refresh(); return Result.ok(); });
        Ui.Box left = Ui.col().gap(6);
        left.grow(2);
        left.child(Ui.input("filter", lang.ref("menu.filter")).value(filter(ctx.session())).search((a, value) -> {
            setFilter(a.session(), value); a.refresh(); return Result.ok();
        }));
        var nav = Ui.row();
        if (page.index() > 0) nav.child(Ui.button("previous").label("←").onClick(a -> { a.session().put(PAGE, page.index() - 1); a.refresh(); return Result.ok(); }));
        nav.child(Ui.text(page.label()));
        if (page.index() + 1 < page.count()) nav.child(Ui.button("next").label("→").onClick(a -> { a.session().put(PAGE, page.index() + 1); a.refresh(); return Result.ok(); }));
        left.child(nav);
        left.child(Ui.section(lang.ref("menu.players")).child(list));
        left.child(Ui.button("back").label(lang.ref("menu.back")).ghost().navigate("admin", ""));
        Ui.Box right = Ui.col().gap(6);
        right.grow(3);
        if (sel == null) right.child(Ui.text(lang.ref(rows.isEmpty() ? "menu.players-none" : "menu.players-pick")).style(Ui.TextStyle.MUTED));
        else {
            String name = sel.name();
            UUID id = sel.id();
            right.child(Ui.heading(name).level(2));
            right.child(Ui.text(stateLine(viewer, sel)).style(Ui.TextStyle.MUTED));
            int[] seen = plugin.memory().seenCounts(id);
            right.child(Ui.text(seen == null ? lang.ref("menu.players-memory-off") : ctx.text("menu.players-memory", "chunks", seen[0], "cells", seen[1])).style(Ui.TextStyle.MUTED));
            var actions = Ui.section(lang.ref("menu.players-actions")).list();
            if (!id.equals(viewer.getUniqueId()) || viewer.hasPermission(FullMode.SEE)) actions.child(Ui.toggle("see", lang.ref("menu.players-see")).description(lang.ref("menu.players-see-desc")).value(sel.seeing())
                            .onChange((a, v) -> act(a, id, name, s -> plugin.commands().see(s, name, v ? "on" : "off"))));
            right.child(actions.child(Ui.button("reveal").label(lang.ref("menu.players-reveal")).tooltip(lang.ref("menu.players-reveal-desc")).danger()
                            .confirm(lang.ref("menu.players-reveal-title"), ctx.text("menu.players-reveal-question", "player", name))
                            .onClick(a -> act(a, id, name, s -> plugin.commands().revealAll(s, name))))
                    .child(Ui.button("reset").label(lang.ref("menu.players-reset")).tooltip(lang.ref("menu.players-reset-desc"))
                            .onClick(a -> act(a, id, name, s -> plugin.commands().reset(s, name))))
                    .child(Ui.button("forget").label(lang.ref("menu.players-forget")).tooltip(lang.ref("menu.players-forget-desc"))
                            .confirm(lang.ref("menu.players-forget"), ctx.text("menu.forget-question", "player", name))
                            .onClick(a -> act(a, id, name, s -> plugin.commands().forgetPlayer(s, id, name)))));
        }
        return Panel.page(lang.ref("menu.players-title")).icon(Ui.item(Material.PLAYER_HEAD)).size(Panel.Size.LARGE)
                .children(Ui.row().gap(8).children(left, right));
    }

    /** Runs a command's code for a player who is still online; the command itself answers in chat as typed. */
    private Result act(PanelAction a, UUID id, String name, Consumer<Player> run) {
        Player viewer = a.player();
        if (!plugin.owner.isEnabled() || !viewer.hasPermission(FullMode.ADMIN)) return Result.error(plugin.lang().plain(viewer, "see.others-need-admin"));
        if (Bukkit.getPlayer(id) == null) { a.refresh(); return Result.error(plugin.lang().plain(viewer, "unknown-player", "player", name)); }
        run.accept(viewer);
        a.refresh();
        return Result.ok();
    }

    // ---- the chest fallback ----------------------------------------------------------------------------------------

    void chest(Player p, FallbackContext ctx) { draw(p, ctx); }

    private void draw(Player p, FallbackContext ctx) {
        if (!p.isOnline() || !p.hasPermission(FullMode.ADMIN)) return;
        var lang = plugin.lang();
        PanelSession session = ctx.session();
        var page = page(session, HEADS);
        List<Row> rows = page.items();
        Row sel = chosen(rows, session.get(PLAYER));
        AdminMenu.Chest c = AdminMenu.Chest.create(plugin, p, lang.component(p, "menu.players-title"));
        int slot = 0;
        for (Row r : rows) {
            boolean on = sel != null && sel.id().equals(r.id());
            List<String> lore = new ArrayList<>();
            lore.add(stateLine(p, r));
            lore.add(lang.plain(p, on ? "menu.players-selected" : "menu.players-click"));
            c.put(plugin, slot++, on ? Material.NAME_TAG : Material.PLAYER_HEAD, Component.text(r.name()), lore, q -> {
                session.put(PLAYER, r.id().toString());
                draw(q, ctx);
            });
        }
        c.put(plugin, SLOT_BACK, Material.ARROW, lang.component(p, "menu.back"), List.of(), admin::open);
        if (page.index() > 0) c.put(plugin, 51, Material.ARROW, Component.text("← " + page.label()), List.of(), q -> { session.put(PAGE, page.index() - 1); draw(q, ctx); });
        c.put(plugin, 52, Material.NAME_TAG, lang.component(p, "menu.filter"), List.of(page.label(), filter(session)), q ->
                plugin.core().dialogs().prompt(plugin.owner, q, lang.plain(q, "menu.filter"), lang.plain(q, "menu.filter"), filter(session),
                        value -> { setFilter(session, value); draw(q, ctx); }, () -> draw(q, ctx), viewer -> viewer.hasPermission(FullMode.ADMIN)));
        if (page.index() + 1 < page.count()) c.put(plugin, 53, Material.ARROW, Component.text(page.label() + " →"), List.of(), q -> { session.put(PAGE, page.index() + 1); draw(q, ctx); });
        if (sel == null) {
            c.put(plugin, SLOT_HINT, Material.PAPER, lang.component(p, rows.isEmpty() ? "menu.players-none" : "menu.players-pick"), List.of(), null);
            c.show(p);
            return;
        }
        String name = sel.name();
        UUID id = sel.id();
        c.put(plugin, SLOT_STATE, Material.BOOK, Component.text(name), List.of(stateLine(p, sel)), null);
        if (!id.equals(p.getUniqueId()) || p.hasPermission(FullMode.SEE)) c.put(plugin, SLOT_SEE, sel.seeing() ? Material.SPYGLASS : Material.STONE, lang.component(p, sel.seeing() ? "menu.players-chest-see-on" : "menu.players-chest-see-off", "player", name),
                List.of(lang.plain(p, "menu.players-see-desc")), q -> chestAct(q, ctx, id, name, s -> plugin.commands().see(s, name, sel.seeing() ? "off" : "on")));
        c.put(plugin, SLOT_REVEAL, Material.TNT, lang.component(p, "menu.players-reveal"),
                List.of(lang.plain(p, "menu.players-reveal-question", "player", name)), q ->
                        confirm(q, ctx, id, name, "menu.players-reveal", "menu.players-reveal-question", s -> plugin.commands().revealAll(s, name)));
        c.put(plugin, SLOT_RESET, Material.CLOCK, lang.component(p, "menu.players-reset"), List.of(lang.plain(p, "menu.players-reset-desc")),
                q -> chestAct(q, ctx, id, name, s -> plugin.commands().reset(s, name)));
        c.put(plugin, SLOT_FORGET, Material.BUCKET, lang.component(p, "menu.players-forget"), List.of(lang.plain(p, "menu.players-forget-desc")),
                q -> confirm(q, ctx, id, name, "menu.players-forget", "menu.forget-question", s -> plugin.commands().forgetPlayer(s, id, name)));
        c.show(p);
    }

    private void confirm(Player p, FallbackContext ctx, UUID id, String name, String title, String question, Consumer<Player> run) {
        plugin.core().dialogs().confirm(plugin.owner, p, plugin.lang().plain(p, title), plugin.lang().plain(p, question, "player", name),
                () -> chestAct(p, ctx, id, name, run), () -> draw(p, ctx), q -> q.hasPermission(FullMode.ADMIN));
    }

    private void chestAct(Player q, FallbackContext ctx, UUID id, String name, Consumer<Player> run) {
        if (!q.hasPermission(FullMode.ADMIN)) return;
        if (Bukkit.getPlayer(id) == null) plugin.lang().send(q, "unknown-player", "player", name);
        else run.accept(q);
        draw(q, ctx);
    }
}
