package dev.fugu.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class HubCatalogTest {
    @Test
    void slotsAreUniqueAndInChest() {
        Set<Integer> slots = new HashSet<>();
        for (HubCatalog.Entry entry : HubCatalog.entries()) {
            assertTrue(entry.slot() >= 0 && entry.slot() < 54, "slot " + entry.slot());
            assertTrue(slots.add(entry.slot()), "duplicate slot " + entry.slot());
        }
    }

    @Test
    void coversEssentialPlayerCommands() {
        Set<String> commands =
                HubCatalog.entries().stream()
                        .map(HubCatalog.Entry::command)
                        .collect(Collectors.toSet());
        for (String need :
                new String[] {
                    "fugu balance",
                    "fugu claim",
                    "loginreward",
                    "daily",
                    "shop",
                    "gacha",
                    "jobs browse",
                    "jobskill",
                    "runes",
                    "hunt",
                    "coords gui",
                    "fugushop list",
                    "difficulty",
                    "rtp",
                    "blackjack",
                    "trade",
                    "auction",
                    "tax"
                }) {
            assertTrue(commands.contains(need), "missing " + need);
        }
        assertEquals(34, HubCatalog.entries().size());
        HubCatalog.Entry tax =
                HubCatalog.entries().stream()
                        .filter(e -> "tax".equals(e.command()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(32, tax.slot());
        assertEquals("FuguJobsBridge", tax.plugin());
        assertEquals("fugu.tax.use", tax.permission());
    }

    @Test
    void mailboxButtonsUsePaperForResourcePack() {
        HubCatalog.Entry claim =
                HubCatalog.entries().stream()
                        .filter(e -> "fugu claim".equals(e.command()))
                        .findFirst()
                        .orElseThrow();
        HubCatalog.Entry list =
                HubCatalog.entries().stream()
                        .filter(e -> "fugu mailbox".equals(e.command()))
                        .findFirst()
                        .orElseThrow();
        assertEquals("PAPER", claim.material());
        assertEquals("PAPER", list.material());
        assertEquals(2, claim.slot());
        assertEquals(3, list.slot());
    }
}
