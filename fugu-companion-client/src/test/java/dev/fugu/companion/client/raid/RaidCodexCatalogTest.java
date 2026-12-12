package dev.fugu.companion.client.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.raid.RaidCodexCatalog.Category;
import dev.fugu.companion.client.raid.RaidCodexCatalog.CodexEntry;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RaidCodexCatalogTest {

    @Test
    void containsAll31UniqueEntriesAcrossArtifactsTacticalsAndKey() {
        List<CodexEntry> all = RaidCodexCatalog.all();
        assertEquals(31, all.size());
        assertEquals(25, RaidCodexCatalog.artifacts().size());
        assertEquals(6, RaidCodexCatalog.utilities().size());
        assertEquals(all, RaidCodexCatalog.byFilter(0));
        assertEquals(RaidCodexCatalog.artifacts(), RaidCodexCatalog.byFilter(1));
        assertEquals(RaidCodexCatalog.utilities(), RaidCodexCatalog.byFilter(2));

        Set<String> ids = new HashSet<>();
        Set<String> modelKeys = new HashSet<>();
        int artifacts = 0;
        int tacticals = 0;
        int keys = 0;
        int[] tierCounts = new int[6];

        for (CodexEntry entry : all) {
            assertTrue(ids.add(entry.id()), "Duplicate id: " + entry.id());
            assertFalse(entry.modelKey().isBlank(), "Blank modelKey for: " + entry.id());
            assertTrue(modelKeys.add(entry.modelKey()), "Duplicate modelKey: " + entry.modelKey());
            assertFalse(entry.displayName().isBlank());
            assertFalse(entry.vanillaMaterial().isBlank());
            assertEquals(entry.vanillaMaterial().toLowerCase(Locale.ROOT), entry.vanillaMaterial());
            assertFalse(entry.valueOrEffect().isBlank());
            assertFalse(entry.flavorText().isBlank());
            assertTrue(entry.tier() >= 1 && entry.tier() <= 5);

            switch (entry.category()) {
                case ARTIFACT -> {
                    artifacts++;
                    tierCounts[entry.tier()]++;
                }
                case TACTICAL -> tacticals++;
                case KEY -> keys++;
            }
        }

        assertEquals(25, artifacts);
        assertEquals(5, tacticals);
        assertEquals(1, keys);
        for (int t = 1; t <= 5; t++) {
            assertEquals(5, tierCounts[t], "Expected 5 artifacts for tier " + t);
        }

        assertNotNull(RaidCodexCatalog.findById("t1_brass_gyro"));
        assertNotNull(RaidCodexCatalog.findById("tactical_medkit"));
        assertNotNull(RaidCodexCatalog.findById("raid_key"));
        assertEquals(Category.KEY, RaidCodexCatalog.findById("raid_key").category());
        assertNull(RaidCodexCatalog.findById("non_existent"));
    }
}
