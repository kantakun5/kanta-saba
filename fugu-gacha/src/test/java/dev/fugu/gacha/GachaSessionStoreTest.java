package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import org.bukkit.Material;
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

    @Test
    void ledgerBackedPutAndMarkRevealedPreservePaymentLinkage() throws Exception {
        Logger logger = Logger.getLogger("gacha-session-test");
        UUID playerId = UUID.fromString("33333333-3333-3333-3333-333333333333");
        String playerUuid = playerId.toString();
        long now = 1_700_000_100_000L;
        Path ledgerDir = tempDir.toPath().resolve("ledger-put-preserve");
        Files.createDirectories(ledgerDir);
        GachaLedgerDb db = new GachaLedgerDb(ledgerDir, logger);
        db.startupInitialize(GachaLedgerDb.defaultYamlProbe(ledgerDir), null, false);
        try {
            GachaLedgerDb.SessionRow existing =
                    new GachaLedgerDb.SessionRow(
                            playerUuid,
                            "sess-1",
                            1L,
                            "CLASSIC",
                            false,
                            0L,
                            "pay-1",
                            "rr-1",
                            "cons-1",
                            false,
                            false,
                            false,
                            false,
                            null,
                            null,
                            0L,
                            null,
                            "COMMON",
                            3,
                            false,
                            "COAL",
                            "unbreaking",
                            "unbreaking",
                            now,
                            now,
                            GachaPrizePool.POOL_VERSION);
            db.upsertSession(existing);

            GachaSessionStore store =
                    new GachaSessionStore(
                            tempDir,
                            logger,
                            session -> {
                                return new ItemStack() {
                                    @Override
                                    public Material getType() {
                                        return Material.COAL;
                                    }
                                };
                            });
            store.bindLedger(db);

            GachaSessionStore.Session session =
                    new GachaSessionStore.Session(
                            playerId,
                            "COMMON",
                            3,
                            false,
                            false,
                            "COAL",
                            "unbreaking",
                            "unbreaking",
                            null,
                            now,
                            false,
                            false,
                            false,
                            "sess-1",
                            "CLASSIC",
                            1L,
                            false);
            store.put(session);

            GachaLedgerDb.SessionRow afterPut = db.getSessionByPlayer(playerUuid).orElseThrow();
            assertEquals("pay-1", afterPut.paymentAttemptId());
            assertEquals("rr-1", afterPut.lastRerollPaymentAttemptId());
            assertEquals("cons-1", afterPut.consumptionAttemptId());
            assertFalse(afterPut.revealed());
            assertEquals(1L, afterPut.version());

            store.markRevealed(playerId);

            GachaLedgerDb.SessionRow afterReveal = db.getSessionByPlayer(playerUuid).orElseThrow();
            assertEquals("pay-1", afterReveal.paymentAttemptId());
            assertEquals("rr-1", afterReveal.lastRerollPaymentAttemptId());
            assertEquals("cons-1", afterReveal.consumptionAttemptId());
            assertTrue(afterReveal.revealed());
            assertEquals(1L, afterReveal.version());
            assertTrue(store.get(playerId).revealed());

            GachaSessionStore.Session updated =
                    new GachaSessionStore.Session(
                            playerId,
                            "COMMON",
                            4,
                            false,
                            false,
                            "COAL",
                            "unbreaking",
                            "unbreaking",
                            null,
                            now,
                            true,
                            false,
                            false,
                            "sess-1",
                            "CLASSIC",
                            2L,
                            false);
            store.put(updated);

            GachaLedgerDb.SessionRow afterVersionUpdate =
                    db.getSessionByPlayer(playerUuid).orElseThrow();
            assertEquals("pay-1", afterVersionUpdate.paymentAttemptId());
            assertEquals("rr-1", afterVersionUpdate.lastRerollPaymentAttemptId());
            assertEquals("cons-1", afterVersionUpdate.consumptionAttemptId());
            assertTrue(afterVersionUpdate.revealed());
            assertEquals(2L, afterVersionUpdate.version());
            assertEquals(4, afterVersionUpdate.level());
        } finally {
            db.close();
        }
    }

    @Test
    void finalizeGateHeldAcrossAsyncWorkBlocksSecondFinalizeUntilReleased() {
        // B-292: the chat button runs /gacha accept, which calls finalizeSession
        // (previously GachaReelGuiListener called it on click and again on close).
        // While the first finalize holds FINALIZING (async TX + main callback pending),
        // the second call must be rejected instead of queueing a duplicate TX.
        GachaPlayerGate gate = new GachaPlayerGate();
        UUID playerId = UUID.randomUUID();

        assertTrue(gate.tryBeginFinalize(playerId));
        assertEquals(GachaPlayerGate.Phase.FINALIZING, gate.phase(playerId));
        assertFalse(gate.tryBeginFinalize(playerId));
        assertFalse(gate.tryBeginPull(playerId));
        assertFalse(gate.tryBeginReroll(playerId));

        gate.endFinalize(playerId);
        assertEquals(GachaPlayerGate.Phase.IDLE, gate.phase(playerId));
        assertTrue(gate.tryBeginFinalize(playerId));
        gate.endFinalize(playerId);
    }

    private static GachaLedgerDb.SessionRow ledgerRow(
            String playerUuid, byte[] prizeBytes, int poolVersion, long now) {
        return new GachaLedgerDb.SessionRow(
                playerUuid,
                "sess-" + playerUuid,
                1L,
                "CLASSIC",
                false,
                0L,
                null,
                null,
                null,
                false,
                false,
                false,
                false,
                null,
                null,
                0L,
                prizeBytes,
                "COMMON",
                3,
                false,
                "COAL",
                "unbreaking",
                "minecraft:unbreaking",
                now,
                now,
                poolVersion);
    }

    @Test
    void corruptSessionsDetectedAndPoolVersionGatesRebuild() throws Exception {
        Logger logger = Logger.getLogger("gacha-session-test");
        UUID currentPlayer = UUID.fromString("44444444-4444-4444-4444-444444444444");
        UUID legacyPlayer = UUID.fromString("55555555-5555-5555-5555-555555555555");
        long now = 1_700_000_200_000L;
        Path ledgerDir = tempDir.toPath().resolve("ledger-corrupt");
        Files.createDirectories(ledgerDir);
        GachaLedgerDb db = new GachaLedgerDb(ledgerDir, logger);
        db.startupInitialize(GachaLedgerDb.defaultYamlProbe(ledgerDir), null, false);
        try {
            db.upsertSession(ledgerRow(currentPlayer.toString(), null, GachaPrizePool.POOL_VERSION, now));
            db.upsertSession(ledgerRow(legacyPlayer.toString(), null, 0, now));

            java.util.Set<UUID> rebuildInvokedFor = ConcurrentHashMap.newKeySet();
            GachaSessionStore store =
                    new GachaSessionStore(
                            tempDir,
                            logger,
                            session -> {
                                rebuildInvokedFor.add(session.playerId());
                                return null;
                            });
            store.bindLedger(db);

            // B-279 A-5: unrebuildable rows are recorded as corrupt instead of silently dropped.
            assertTrue(store.isCorruptSession(currentPlayer));
            assertTrue(store.isCorruptSession(legacyPlayer));
            assertEquals(2, store.refreshCorruptSessions());
            assertNull(store.get(currentPlayer));
            // B-279 D-4: current-version rows attempt a rebuild; legacy version-0 rows are gated
            // before the rebuilder (pool changed underneath them).
            assertTrue(rebuildInvokedFor.contains(currentPlayer));
            assertFalse(rebuildInvokedFor.contains(legacyPlayer));
        } finally {
            db.close();
        }
    }

    @Test
    void toRowRecordsPoolVersionAndCanonicalEnchantKey() throws Exception {
        Logger logger = Logger.getLogger("gacha-session-test");
        UUID playerId = UUID.fromString("66666666-6666-6666-6666-666666666666");
        long now = 1_700_000_300_000L;
        Path ledgerDir = tempDir.toPath().resolve("ledger-torow");
        Files.createDirectories(ledgerDir);
        GachaLedgerDb db = new GachaLedgerDb(ledgerDir, logger);
        db.startupInitialize(GachaLedgerDb.defaultYamlProbe(ledgerDir), null, false);
        try {
            GachaSessionStore store = new GachaSessionStore(tempDir, logger, session -> null);
            store.bindLedger(db);
            store.put(
                    new GachaSessionStore.Session(
                            playerId,
                            "COMMON",
                            3,
                            false,
                            false,
                            "COAL",
                            "unbreaking",
                            "unbreaking",
                            null,
                            now,
                            false,
                            false,
                            false,
                            "sess-torow",
                            "CLASSIC",
                            1L,
                            false));
            GachaLedgerDb.SessionRow row = db.getSessionByPlayer(playerId.toString()).orElseThrow();
            assertEquals(GachaPrizePool.POOL_VERSION, row.prizePoolVersion());
            assertEquals("minecraft:unbreaking", row.enchantKey());
        } finally {
            db.close();
        }
    }
}
