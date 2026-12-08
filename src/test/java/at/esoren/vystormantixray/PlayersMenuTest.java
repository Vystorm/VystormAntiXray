package at.esoren.vystormantixray;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class PlayersMenuTest {
    static final UUID A = UUID.fromString("00000000-0000-0000-0000-00000000000a"), B = UUID.fromString("00000000-0000-0000-0000-00000000000b");

    static PlayersMenu.Row row(UUID id, String name, boolean masked, boolean revealed, boolean seeing) {
        return new PlayersMenu.Row(id, name, masked, revealed, seeing);
    }

    @Test
    void stateNamesMaskedRevealedOrRealThenSee() {
        assertEquals(List.of("menu.players-masked"), PlayersMenu.stateKeys(row(A, "a", true, false, false)));
        assertEquals(List.of("menu.players-revealed"), PlayersMenu.stateKeys(row(A, "a", true, true, false)));
        assertEquals(List.of("menu.players-real", "menu.players-seeing"), PlayersMenu.stateKeys(row(A, "a", false, true, true)));
    }

    @Test
    void theChosenPlayerComesFromTheSessionAndIsGoneWhenHeLeft() {
        List<PlayersMenu.Row> rows = List.of(row(A, "a", true, false, false), row(B, "b", false, false, true));
        assertSame(rows.get(1), PlayersMenu.chosen(rows, B.toString()));
        assertNull(PlayersMenu.chosen(rows, null));
        assertNull(PlayersMenu.chosen(rows, UUID.randomUUID().toString()));
        assertNull(PlayersMenu.chosen(List.of(rows.get(0)), B.toString()));
    }

    @Test
    void rosterIsSortedBeforeFilteringAndPaging() {
        List<Player> online = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            Player p = mock(Player.class);
            when(p.getName()).thenReturn(i == 0 ? "zed" : i == 1 ? "Alex" : "p" + (100 + i));
            when(p.getUniqueId()).thenReturn(new UUID(0, i));
            online.add(p);
        }
        List<PlayersMenu.Row> rows = PlayersMenu.rows(online, p -> row(p.getUniqueId(), p.getName(), true, false, false));
        assertEquals(50, rows.size());
        assertEquals("Alex", rows.getFirst().name());
        assertEquals("zed", rows.getLast().name());
        assertEquals(45, PlayersMenu.page(rows, "", 0, PlayersMenu.HEADS).items().size());
        var last = PlayersMenu.page(rows, "", 99, PlayersMenu.HEADS);
        assertEquals(2, last.count());
        assertEquals("zed", last.items().getLast().name());
        assertEquals(List.of(rows.getLast()), PlayersMenu.page(rows, "ZE", 99, PlayersMenu.HEADS).items());
        assertEquals(List.of(), PlayersMenu.page(rows, "missing", 99, PlayersMenu.HEADS).items());
        assertEquals(List.of(7, 8), MenuPage.of(List.of(0,1,2,3,4,5,6,7,8), 7, 1).items());
        assertTrue(PlayersMenu.HEADS <= PlayersMenu.SLOT_BACK, "heads end before the bottom row");
        java.util.Set<Integer> bottom = new java.util.HashSet<>(List.of(PlayersMenu.SLOT_BACK, PlayersMenu.SLOT_STATE, PlayersMenu.SLOT_SEE, PlayersMenu.SLOT_REVEAL, PlayersMenu.SLOT_RESET, PlayersMenu.SLOT_FORGET));
        assertEquals(6, bottom.size(), "every button of a chosen player has its own slot");
        assertTrue(bottom.stream().allMatch(s -> s >= PlayersMenu.HEADS && s < 54), "all in the bottom row");
    }

    @Test
    void everyPlayersViewKeyIsInEveryLanguageAndButtonLabelsFitAScreenTile() throws Exception {
        String[] labels = {"menu.players", "menu.players-see", "menu.players-forget", "menu.players-reveal", "menu.players-reset", "menu.back"};
        String[] used = {"menu.players-desc", "menu.players-title", "menu.players-none", "menu.players-pick", "menu.players-actions", "menu.players-masked",
                "menu.players-revealed", "menu.players-real", "menu.players-seeing", "menu.players-see-desc", "menu.players-forget-desc",
                "menu.players-chest-see-on", "menu.players-chest-see-off", "menu.players-reveal-desc", "menu.players-reveal-title",
                "menu.players-reveal-question", "menu.players-reveal-again", "menu.players-reset-desc", "menu.players-selected", "menu.players-click"};
        for (String code : LangTest.LANGS) {
            YamlConfiguration c = LangTest.load(code);
            for (String k : labels) {
                String v = c.getString(k);
                assertNotNull(v, code + " " + k);
                assertTrue(v.codePointCount(0, v.length()) <= 14, code + " " + k + " is longer than 14: " + v);
            }
            for (String k : used) assertNotNull(c.getString(k), code + " " + k);
            assertTrue(c.getString("menu.players-reveal-question").contains("{player}"), code);
            assertTrue(c.getString("menu.players-chest-see-on").contains("{player}"), code);
        }
    }
}
