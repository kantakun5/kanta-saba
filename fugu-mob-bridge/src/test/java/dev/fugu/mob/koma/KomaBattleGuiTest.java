package dev.fugu.mob.koma;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class KomaBattleGuiTest {
    @Test
    void tenPlusEntriesPaginateAndPrioritizeUnconfirmedSlots() {
        List<KomaEntry> entries = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            entries.add(
                    new KomaEntry(
                            "slot_" + i,
                            i < 2 ? KomaTier.GRAND : KomaTier.SMALL,
                            "Prize " + i,
                            null,
                            null,
                            50,
                            0,
                            null,
                            0,
                            0,
                            false,
                            null));
        }

        assertEquals(2, KomaBattleGui.totalPages(entries.size()));
        List<KomaEntry> ordered =
                KomaBattleGui.orderedEntriesForDisplay(entries, Set.of("slot_0", "slot_1"));
        assertEquals("slot_2", ordered.get(0).id());
        assertEquals("slot_1", ordered.get(11).id());

        List<KomaEntry> page0 = KomaBattleGui.pageSlice(ordered, 0);
        List<KomaEntry> page1 = KomaBattleGui.pageSlice(ordered, 1);
        assertEquals(9, page0.size());
        assertEquals(3, page1.size());
        assertEquals("slot_2", page0.get(0).id());
        assertEquals("slot_11", page1.get(0).id());
        assertEquals("slot_0", page1.get(1).id());
        assertEquals("slot_1", page1.get(2).id());

        Map<Integer, String> map0 = KomaBattleGui.selectionSlotMap(page0);
        Map<Integer, String> map1 = KomaBattleGui.selectionSlotMap(page1);
        assertEquals(9, map0.size());
        assertEquals(3, map1.size());
        assertTrue(map1.containsValue("slot_11"));
    }
}
