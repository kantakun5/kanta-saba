package dev.fugu.fishing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.NamespacedKey;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;

class StoredFishCodecTest {
    @Test
    void storedFishJsonRoundTripsSpecialCharactersAndMultipleEntries() {
        UUID u1 = UUID.fromString("77777777-7777-7777-7777-777777777777");
        UUID u2 = UUID.fromString("88888888-8888-8888-8888-888888888888");
        List<StoredFish> input =
                List.of(
                        new StoredFish(
                                "golden_fugu_king",
                                FishRarity.LEGENDARY,
                                312.5,
                                71.34,
                                u1,
                                "太郎\"\\\nテスト",
                                1_765_000_000_123L,
                                true),
                        new StoredFish(
                                "funa",
                                FishRarity.COMMON,
                                22.0,
                                0.17,
                                u2,
                                "Hanako",
                                1_765_000_000_999L,
                                false));

        String json = StoredFish.encodeList(input);
        List<StoredFish> decoded = StoredFish.decodeList(json);
        assertEquals(input, decoded);
        assertEquals(List.of(), StoredFish.decodeList("[]"));
        assertEquals(List.of(), StoredFish.decodeList(""));
        assertEquals(List.of(), StoredFish.decodeList(null));
    }

    @Test
    void storedFishJsonRejectsMalformedInput() {
        assertThrows(IllegalArgumentException.class, () -> StoredFish.decodeList("{"));
        assertThrows(IllegalArgumentException.class, () -> StoredFish.decodeList("[{\"fish_id\":\"funa\"}]"));
        assertThrows(
                IllegalArgumentException.class,
                () -> StoredFish.decodeList("[{\"fish_id\":\"funa\",\"rarity\":\"MYTHIC\",\"size_cm\":10,\"weight_kg\":1,\"catcher_uuid\":\"77777777-7777-7777-7777-777777777777\",\"caught_at\":1}]"));
    }

    @Test
    void pdcContractKeysMatchB184B185SpecAndRoundTrip() {
        assertEquals("fugu_fishing:fish_id", FishItems.KEY_FISH_ID.asString());
        assertEquals("fugu_fishing:rarity", FishItems.KEY_RARITY.asString());
        assertEquals("fugu_fishing:size_cm", FishItems.KEY_SIZE_CM.asString());
        assertEquals("fugu_fishing:weight_kg", FishItems.KEY_WEIGHT_KG.asString());
        assertEquals("fugu_fishing:catcher_uuid", FishItems.KEY_CATCHER_UUID.asString());
        assertEquals("fugu_fishing:caught_at", FishItems.KEY_CAUGHT_AT.asString());
        assertEquals("fugu_fishing:catcher_name", FishItems.KEY_CATCHER_NAME.asString());
        assertEquals("fugu_fishing:minigame_bonus", FishItems.KEY_MINIGAME_BONUS.asString());
        assertEquals("fugu_fishing:bait_id", FishItems.KEY_BAIT_ID.asString());
        assertEquals("fugu_fishing:kit_kind", FishItems.KEY_KIT_KIND.asString());

        Map<NamespacedKey, Object> store = new HashMap<>();
        PersistentDataContainer pdc = fakePdc(store);
        StoredFish fish =
                new StoredFish(
                        "starlight_whale",
                        FishRarity.LEGENDARY,
                        410.2,
                        173.81,
                        UUID.fromString("99999999-9999-9999-9999-999999999999"),
                        "Fisher",
                        1_765_000_123_456L,
                        true);
        FishItems.writeFishPdc(pdc, fish);
        assertTrue(FishItems.hasFishPdc(pdc));
        assertEquals(fish, FishItems.readFishPdc(pdc).orElseThrow());

        FishItems.writeBaitPdc(pdc, BaitType.MAGMA_BAIT);
        assertEquals(BaitType.MAGMA_BAIT, FishItems.readBaitPdc(pdc).orElseThrow());

        FishItems.writeKitPdc(pdc, DisplayKitKind.AQUARIUM);
        assertEquals(DisplayKitKind.AQUARIUM, FishItems.readKitPdc(pdc).orElseThrow());
    }

    private static PersistentDataContainer fakePdc(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainer)
                Proxy.newProxyInstance(
                        PersistentDataContainer.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("set".equals(name) && args != null && args.length >= 3) {
                                store.put((NamespacedKey) args[0], args[2]);
                                return null;
                            }
                            if ("get".equals(name) && args != null && args.length >= 2) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val == null) {
                                    return null;
                                }
                                if (args[1] instanceof PersistentDataType<?, ?> type
                                        && !type.getComplexType().isInstance(val)) {
                                    throw new IllegalArgumentException("type mismatch");
                                }
                                return val;
                            }
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val == null) {
                                    return false;
                                }
                                if (args.length >= 2 && args[1] instanceof PersistentDataType<?, ?> type) {
                                    return type.getComplexType().isInstance(val);
                                }
                                return true;
                            }
                            return null;
                        });
    }
}
