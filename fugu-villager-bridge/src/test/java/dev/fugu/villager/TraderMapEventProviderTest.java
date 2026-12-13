package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.map.MapEventProvider.MapEventCategory;
import dev.fugu.api.map.MapEventProvider.MapEventMarker;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TraderMapEventProviderTest {
    @TempDir Path temp;

    @Test
    void emitsAllNineTradersSortedWithCatalogTitlesAndDescriptions() {
        TraderLocationStore store = new TraderLocationStore(temp.resolve("trader-locations.yml"));
        List<String> nineIds =
                List.of(
                        "weapons",
                        "armor",
                        "food",
                        "potion",
                        "ores",
                        "books",
                        "blocks",
                        "misc",
                        "explorer");
        Map<String, TraderDefinition> catalog = new HashMap<>();
        for (int i = 0; i < nineIds.size(); i++) {
            String id = nineIds.get(i);
            store.upsert(id, "world", i * 10.0, 64.0, -i * 5.0, UUID.randomUUID(), 1_000L + i);
            catalog.put(
                    id,
                    new TraderDefinition(
                            id,
                            "商人" + i,
                            "専門" + i,
                            "VILLAGER",
                            "PLAINS",
                            id,
                            1.2,
                            i % 2 == 0,
                            List.of(),
                            List.of(),
                            List.of()));
        }

        TraderMapEventProvider provider =
                new TraderMapEventProvider(store, id -> Optional.ofNullable(catalog.get(id)));
        assertEquals("fugu-villager-traders", provider.providerId());
        assertEquals(MapEventCategory.LANDMARK_ADMIN, provider.category());

        List<MapEventMarker> markers = provider.snapshotEvents(5_000L);
        assertEquals(9, markers.size());
        assertThrows(UnsupportedOperationException.class, () -> markers.add(markers.get(0)));

        // Verify alphabetical sort by traderId
        assertEquals("trader:armor", markers.get(0).eventId());
        assertEquals("trader:weapons", markers.get(8).eventId());

        MapEventMarker weapons = markers.get(8);
        assertEquals(MapEventCategory.LANDMARK_ADMIN, weapons.category());
        assertEquals("専門0 商人0", weapons.title());
        assertTrue(weapons.description().contains("専門0"));
        assertTrue(weapons.description().contains("買取"));
        assertEquals("world", weapons.worldName());
        assertEquals(0.0, weapons.x());
        assertEquals(64.0, weapons.y());
        assertEquals(0.0, weapons.z());
        assertEquals(0.0, weapons.radius());
        assertEquals(0L, weapons.startsAtMs());
        assertEquals(0L, weapons.expiresAtMs());
        assertTrue(weapons.locationVisible());
    }

    @Test
    void handlesUnknownTraderIdsAndLookupExceptionsSafely() {
        TraderLocationStore store = new TraderLocationStore(temp.resolve("trader-locations.yml"));
        store.upsert("mystery", "world", 1.5, 65.0, 2.5, UUID.randomUUID(), 100L);
        store.upsert("broken_lookup", "world", 3.5, 66.0, 4.5, UUID.randomUUID(), 200L);

        TraderMapEventProvider provider =
                new TraderMapEventProvider(
                        store,
                        id -> {
                            if ("broken_lookup".equals(id)) {
                                throw new IllegalStateException("boom");
                            }
                            return Optional.empty();
                        });

        List<MapEventMarker> markers = provider.snapshotEvents(500L);
        assertEquals(2, markers.size());
        assertEquals("trader:broken_lookup", markers.get(0).eventId());
        assertEquals("broken_lookup", markers.get(0).title());
        assertEquals("trader:mystery", markers.get(1).eventId());
        assertEquals("mystery", markers.get(1).title());
        assertTrue(markers.get(1).description().contains("mystery"));
    }

    @Test
    void pluginEntrypointDoesNotDirectlyExposeMapEventProviderTypes() {
        for (var field : FuguVillagerBridgePlugin.class.getDeclaredFields()) {
            assertNotEquals(dev.fugu.api.map.MapEventProvider.class, field.getType());
            assertNotEquals(TraderMapEventProvider.class, field.getType());
        }
        for (var method : FuguVillagerBridgePlugin.class.getDeclaredMethods()) {
            assertNotEquals(dev.fugu.api.map.MapEventProvider.class, method.getReturnType());
            assertNotEquals(TraderMapEventProvider.class, method.getReturnType());
        }
    }
}
