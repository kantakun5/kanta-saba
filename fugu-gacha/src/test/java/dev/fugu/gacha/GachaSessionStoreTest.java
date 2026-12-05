package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Avoids constructing ItemStack (needs full Bukkit registry). Tests YAML scalars + rebuild
 * callback wiring.
 */
final class GachaSessionStoreTest {
    @TempDir File tempDir;

    @Test
    void putGetMarkTakePersistsScalarsToYaml() throws IOException {
        Logger logger = Logger.getLogger("gacha-session-test");
        UUID playerId = UUID.fromString("11111111-1111-1111-1111-111111111111");

        GachaSessionStore store =
                new GachaSessionStore(tempDir, logger, session -> null);

        GachaSessionStore.Session session =
                new GachaSessionStore.Session(
                        playerId,
                        "RARE",
                        42,
                        true,
                        true,
                        "DIAMOND",
                        "sharpness",
                        "sharpness",
                        null,
                        1_700_000_000_000L,
                        false,
                        false,
                        false);
        store.put(session);

        GachaSessionStore.Session got = store.get(playerId);
        assertNotNull(got);
        assertEquals("RARE", got.ticketRarity());
        assertEquals(42, got.level());
        assertTrue(got.upside());
        assertTrue(got.pityForced());
        assertEquals("DIAMOND", got.materialName());
        assertEquals("sharpness", got.enchantKey());
        assertFalse(got.revealed());

        store.markRevealed(playerId);
        assertTrue(store.get(playerId).revealed());

        YamlConfiguration yaml =
                YamlConfiguration.loadConfiguration(new File(tempDir, "sessions.yml"));
        String path = playerId.toString();
        assertEquals("RARE", yaml.getString(path + ".ticketRarity"));
        assertEquals(42, yaml.getInt(path + ".level"));
        assertTrue(yaml.getBoolean(path + ".upside"));
        assertTrue(yaml.getBoolean(path + ".pityForced"));
        assertEquals("DIAMOND", yaml.getString(path + ".materialName"));
        assertEquals("sharpness", yaml.getString(path + ".enchantKey"));
        assertTrue(yaml.getBoolean(path + ".revealed"));
        assertEquals(1_700_000_000_000L, yaml.getLong(path + ".createdAtMs"));

        assertNotNull(store.take(playerId));
        assertNull(store.get(playerId));

        YamlConfiguration afterTake =
                YamlConfiguration.loadConfiguration(new File(tempDir, "sessions.yml"));
        assertNull(afterTake.get(path));
    }

    @Test
    void reloadInvokesPrizeRebuilderWhenStackMissing() throws IOException {
        Logger logger = Logger.getLogger("gacha-session-test");
        UUID playerId = UUID.fromString("22222222-2222-2222-2222-222222222222");

        File sessionsFile = new File(tempDir, "sessions.yml");
        YamlConfiguration yaml = new YamlConfiguration();
        String path = playerId.toString();
        yaml.set(path + ".ticketRarity", "COMMON");
        yaml.set(path + ".level", 7);
        yaml.set(path + ".upside", false);
        yaml.set(path + ".pityForced", false);
        yaml.set(path + ".materialName", "COAL");
        yaml.set(path + ".enchantLabel", "unbreaking");
        yaml.set(path + ".enchantKey", "unbreaking");
        yaml.set(path + ".createdAtMs", 99L);
        yaml.set(path + ".revealed", false);
        yaml.save(sessionsFile);

        AtomicReference<GachaSessionStore.Session> seen = new AtomicReference<>();
        GachaSessionStore store =
                new GachaSessionStore(
                        tempDir,
                        logger,
                        session -> {
                            seen.set(session);
                            return null; // unit test cannot build ItemStack without Bukkit
                        });

        assertNull(store.get(playerId));
        assertNotNull(seen.get());
        assertEquals("COMMON", seen.get().ticketRarity());
        assertEquals(7, seen.get().level());
        assertEquals("COAL", seen.get().materialName());
        assertEquals("unbreaking", seen.get().enchantKey());
        assertEquals(99L, seen.get().createdAtMs());
    }

    @Test
    void ensureGachaPrizeTagAddsMissingTagIdempotently() {
        assertFalse(GachaSessionStore.ensureGachaPrizeTag((ItemStack) null));
        assertFalse(GachaSessionStore.ensureGachaPrizeTag((PersistentDataContainer) null));

        Map<String, Object> stored = new HashMap<>();
        PersistentDataContainer pdc =
                (PersistentDataContainer)
                        Proxy.newProxyInstance(
                                PersistentDataContainer.class.getClassLoader(),
                                new Class<?>[] {PersistentDataContainer.class},
                                (proxy, method, args) -> {
                                    if ("has".equals(method.getName())
                                            && args != null
                                            && args.length >= 1
                                            && args[0] instanceof NamespacedKey nk) {
                                        return stored.containsKey(nk.asString());
                                    }
                                    if ("set".equals(method.getName())
                                            && args != null
                                            && args.length == 3
                                            && args[0] instanceof NamespacedKey nk) {
                                        stored.put(nk.asString(), args[2]);
                                        return null;
                                    }
                                    throw new UnsupportedOperationException(method.getName());
                                });

        assertTrue(GachaSessionStore.ensureGachaPrizeTag(pdc));
        assertEquals((byte) 1, stored.get("fugu:gacha_prize"));
        assertFalse(GachaSessionStore.ensureGachaPrizeTag(pdc));
    }
}
