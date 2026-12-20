package at.esoren.vystormantixray;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import Vystorm.vystorm_core.API;
import Vystorm.vystorm_core.lang.Lang;
import Vystorm.vystorm_core.panel.FallbackContext;
import Vystorm.vystorm_core.panel.PanelSession;
import Vystorm.vystorm_core.panel.PanelTesting;
import Vystorm.vystorm_core.panel.PanelContext;
import Vystorm.vystorm_core.panel.PanelsInterface;
import at.esoren.vystormantixray.command.AdminCommands;
import at.esoren.vystormantixray.see.SeeService;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** Drive the inventory slots and the dialog callbacks with the Core and Bukkit boundaries mocked. */
class MenuActionsTest {
    private final FullMode plugin = spy(new FullMode(null));
    private final API core = mock(API.class, RETURNS_DEEP_STUBS);
    private final AdminCommands commands = spy(new AdminCommands(plugin));
    private final SeeService seeing = spy(new SeeService(plugin));
    private final Player viewer = mock(Player.class);
    private final Inventory inventory = mock(Inventory.class);
    private final Lang lang = mock(Lang.class);
    private AdminMenu menu;

    @BeforeEach void setup() throws Exception {
        var field = FullMode.class.getDeclaredField("lang");
        field.setAccessible(true);
        field.set(plugin, lang);
        doReturn(core).when(plugin).core();
        when(lang.plain(any(Player.class), anyString(), any(Object[].class))).thenAnswer(i -> i.getArgument(1));
        when(lang.component(any(Player.class), anyString(), any(Object[].class))).thenReturn(Component.empty());
        when(core.compat().platform().createInventory(any(), eq(54), any(Component.class))).thenAnswer(invocation -> {
            InventoryHolder chest = invocation.getArgument(0);
            when(inventory.getHolder()).thenReturn(chest);
            return inventory;
        });
        when(viewer.getUniqueId()).thenReturn(UUID.randomUUID());
        when(viewer.hasPermission(FullMode.ADMIN)).thenReturn(true);
        when(viewer.isOnline()).thenReturn(true);
        var view = mock(org.bukkit.inventory.InventoryView.class);
        when(view.getTopInventory()).thenReturn(inventory);
        when(viewer.getOpenInventory()).thenReturn(view);
        var tasks = mock(Vystorm.vystorm_core.schedule.TaskGroup.class);
        when(tasks.entity(any(), any())).thenAnswer(i -> { i.<Runnable>getArgument(1).run(); return null; });
        doReturn(tasks).when(plugin).tasks();
        doReturn(commands).when(plugin).commands();
        doReturn(seeing).when(plugin).seeing();
        doReturn(List.of()).when(commands).statusLines(viewer);
        menu = new AdminMenu(plugin, mock(PanelsInterface.class));
    }

    private void click(int slot) {
        InventoryClickEvent event = mock(InventoryClickEvent.class);
        when(event.getInventory()).thenReturn(inventory);
        when(event.getClickedInventory()).thenReturn(inventory);
        when(event.getWhoClicked()).thenReturn(viewer);
        when(event.getRawSlot()).thenReturn(slot);
        new AdminMenu.Chest.Clicks().click(event);
        verify(event).setCancelled(true);
    }

    @Test void personalSwitchRunsSeeAndBackReturnsToHub() {
        when(viewer.hasPermission(FullMode.SEE)).thenReturn(true);
        doNothing().when(commands).see(any(), any(), any());
        try (var items = mockConstruction(ItemStack.class)) {
            AdminMenu.Chest.personal(plugin, viewer);
            click(13);
            verify(commands).see(viewer, "on", null);
            click(45);
            verify(viewer).performCommand("vmenu");
        }
    }

    @Test void adminScreenShowsSwitchesBeforeStatusAndHubInFooter() throws Exception {
        var field = FullMode.class.getDeclaredField("offReason");
        field.setAccessible(true);
        field.set(plugin, "self-test failed");
        when(lang.ref(anyString())).thenAnswer(i -> i.getArgument(0));
        var ctx = mock(PanelContext.class, RETURNS_DEEP_STUBS);
        when(ctx.player()).thenReturn(viewer);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getWorlds).thenReturn(List.of());
            var screen = PanelTesting.render(menu.render(ctx));
            String text = screen.toString();
            assertTrue(text.indexOf("menu.switches") >= 0 && text.indexOf("menu.switches") < text.indexOf("menu.status"), text);
            assertTrue(text.indexOf("menu.worlds") < text.indexOf("menu.status"), text);
            assertNotNull(PanelTesting.find(screen, "protection"));
            assertNotNull(PanelTesting.find(screen, "hub"));
        }
    }

    @Test void revokedAdminCannotUseOpenChestAndFailedSelfTestCannotActivateProtection() throws Exception {
        var field = FullMode.class.getDeclaredField("offReason");
        field.setAccessible(true);
        field.set(plugin, "self-test failed");
        try (var bukkit = mockStatic(Bukkit.class); var items = mockConstruction(ItemStack.class)) {
            AdminMenu.Chest.open(plugin, viewer);
            click(10);
            verify(lang).send(viewer, "is-off", "reason", "startup-failure");
            verify(plugin, never()).setProtection(anyBoolean());
            when(viewer.hasPermission(FullMode.ADMIN)).thenReturn(false);
            click(10);
            verify(viewer).closeInventory();
            verify(lang).send(viewer, "admin-denied");
            verify(commands, times(1)).switchOn(viewer);
        }
    }

    @Test void lastWorldWaitsForCoreConfirmationAndRechecksAccess() {
        doReturn(true).when(plugin).lastWorld("world", false);
        doNothing().when(commands).world(any(), any(), any(), anyBoolean());
        menu.changeWorld(viewer, "world", false, () -> {});
        var accept = ArgumentCaptor.forClass(Runnable.class);
        verify(core.dialogs()).confirm(isNull(), eq(viewer), anyString(), anyString(), accept.capture(), any(), any());
        verify(commands, never()).world(any(), any(), any(), anyBoolean());
        when(viewer.hasPermission(FullMode.ADMIN)).thenReturn(false);
        accept.getValue().run();
        verify(commands, never()).world(any(), any(), any(), anyBoolean());
        when(viewer.hasPermission(FullMode.ADMIN)).thenReturn(true);
        accept.getValue().run();
        verify(commands).world(viewer, "world", "off", true);
    }

    @Test void forgetChestConfirmsOnlyTheSelectedUuidEvenWhenNamedAll() {
        UUID id = UUID.randomUUID();
        Player all = mock(Player.class);
        when(all.getUniqueId()).thenReturn(id);
        when(all.getName()).thenReturn("All");
        var ctx = mock(FallbackContext.class);
        var session = mock(PanelSession.class);
        when(ctx.session()).thenReturn(session);
        when(session.get(PlayersMenu.PLAYER)).thenReturn(id.toString());
        doNothing().when(commands).forgetPlayer(any(), any(), any());
        try (var bukkit = mockStatic(Bukkit.class); var items = mockConstruction(ItemStack.class)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of(all));
            bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(all);
            new PlayersMenu(plugin, menu).chest(viewer, ctx);
            click(PlayersMenu.SLOT_FORGET);
            var accept = ArgumentCaptor.forClass(Runnable.class);
            verify(core.dialogs()).confirm(isNull(), eq(viewer), anyString(), anyString(), accept.capture(), any(), any());
            verify(commands, never()).forgetPlayer(any(), any(), any());
            accept.getValue().run();
            verify(commands).forgetPlayer(viewer, id, "All");
            verify(commands, never()).forget(any(), any());
        }
    }

    @Test void screenShowsNamedForgetConfirmationAndChecksSelfSeePermission() {
        var ctx = mock(PanelContext.class, RETURNS_DEEP_STUBS);
        when(ctx.player()).thenReturn(viewer);
        String selected = viewer.getUniqueId().toString();
        when(ctx.session().get(PlayersMenu.PLAYER)).thenReturn(selected);
        when(viewer.getName()).thenReturn("All");
        when(lang.ref(anyString())).thenAnswer(i -> i.getArgument(0));
        when(ctx.text("menu.forget-question", "player", "All")).thenReturn("Forget discoveries for All?");
        when(ctx.text("menu.players-reveal-question", "player", "All")).thenReturn("Reveal for All?");
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of(viewer));
            var players = new PlayersMenu(plugin, menu);
            var screen = PanelTesting.render(players.render(ctx));
            assertTrue(PanelTesting.find(screen, "forget").toString().contains("Forget discoveries for All?"));
            assertFalse(PanelTesting.ids(screen).contains("see"));
            when(viewer.hasPermission(FullMode.SEE)).thenReturn(true);
            assertTrue(PanelTesting.ids(PanelTesting.render(players.render(ctx))).contains("see"));
        }
    }

    @Test void worldOnSecondChestPageRoutesToTheDisplayedWorld() {
        var worlds = new java.util.ArrayList<org.bukkit.World>();
        for (int i = 0; i < 8; i++) {
            var world = mock(org.bukkit.World.class);
            when(world.getName()).thenReturn("world" + i);
            worlds.add(world);
        }
        doReturn(menu).when(plugin).menu();
        doReturn(false).when(plugin).lastWorld(any(), anyBoolean());
        doNothing().when(commands).world(any(), any(), any(), anyBoolean());
        try (var bukkit = mockStatic(Bukkit.class); var items = mockConstruction(ItemStack.class)) {
            bukkit.when(Bukkit::getWorlds).thenReturn(worlds);
            AdminMenu.Chest.open(plugin, viewer);
            click(43);
            click(19);
            verify(commands).world(viewer, "world7", "on", true);
            click(45);
            verify(viewer).performCommand("vadmin");
            click(53);
            verify(viewer).closeInventory();
        }
    }

    @Test void worldCommandRequiresConfirmationBeforeDisablingTheLastWorld() {
        var world = mock(org.bukkit.World.class);
        when(world.getName()).thenReturn("world");
        doReturn(true).when(plugin).lastWorld("world", false);
        doNothing().when(plugin).setWorld("world", false);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getWorld("world")).thenReturn(world);
            commands.world(viewer, "world", "off", false);
            verify(lang).send(viewer, "last-world", "world", "world");
            verify(plugin, never()).setWorld(any(), anyBoolean());
            commands.world(viewer, "world", "off", true);
            verify(plugin).setWorld("world", false);
            verify(lang).send(viewer, "status.switched-off");
        }
    }

    @Test void invalidExplicitStatesShowUsageAndLeaveSettingsAlone() {
        commands.world(viewer, "world", "of", false);
        commands.see(viewer, "Alex", "of");
        verify(lang).send(viewer, "world-usage");
        verify(lang).send(viewer, "see-usage");
        verify(plugin, never()).setWorld(any(), anyBoolean());
        verify(seeing, never()).seeOn(any(), any());
    }
}
