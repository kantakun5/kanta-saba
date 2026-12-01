package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import java.io.File;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression tests for P-010 (session put boolean + crash-atomic PDC/saveData/YAML delivery). */
final class GachaSessionAndPendingCrashTest {
    private static final UUID TREASURY = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @TempDir File tempDir;

    @Test
    void sessionPutReturnsFalseOnSaveFailureAndAbortsCoinAndTicketPullsSafely() {
        Logger logger = Logger.getLogger("p010-put-fail");
        try (GachaTestSupport.ServerHandle server = new GachaTestSupport.ServerHandle()) {
            YamlConfiguration cfg = baseConfig();
            Plugin plugin = GachaTestSupport.stubPlugin(tempDir, cfg, server.server());
            GachaTestSupport.TestCurrencyService currency = new GachaTestSupport.TestCurrencyService();
            GachaTestSupport.TestControlPlane control = new GachaTestSupport.TestControlPlane();
            server.registerService(CurrencyService.class, currency, plugin);
            server.registerService(ControlPlaneService.class, control, plugin);

            UUID playerId = UUID.randomUUID();
            GachaTestSupport.TestPlayer player = new GachaTestSupport.TestPlayer(playerId, "P1");
            server.registerPlayer(player.player);
            currency.setBalance(playerId, 50_000L);
            currency.setBalance(TREASURY, 50_000L);

            AtomicBoolean allowSessionSave = new AtomicBoolean(false);
            GachaSessionStore sessions =
                    new GachaSessionStore(
                            tempDir,
                            logger,
                            s -> GachaTestSupport.stubItem(Material.DIAMOND_SWORD, 1),
                            GachaTestSupport.stubItemCodec(),
                            allowSessionSave::get);
            GachaCompensationStore comps = new GachaCompensationStore(tempDir, logger);
            GachaPendingStore pending =
                    new GachaPendingStore(
                            tempDir, logger, GachaTestSupport.stubItemCodec(), null);
            GachaPullService service =
                    new GachaPullService(
                            plugin,
                            pending,
                            new GachaTicketShopStore(tempDir, logger),
                            sessions,
                            comps,
                            null,
                            (mat, ench, lv) ->
                                    new GachaPrizePool.Prize(
                                            GachaTestSupport.stubItem(Material.DIAMOND_SWORD, 1),
                                            "DIAMOND_SWORD",
                                            "sharpness",
                                            lv,
                                            "sharpness"),
                            GachaTestSupport::stubTicket);

            // 1) Coin pull when sessions.yml save fails -> session NOT stored, prize NOT delivered, refund enqueued & completed
            service.pullCommon(player.player);
            assertNull(sessions.get(playerId));
            assertEquals(0, player.countMaterial(Material.DIAMOND_SWORD));
            assertEquals(50_000L, currency.balance(playerId));

            // 2) Ticket pull when sessions.yml save fails -> ticket returned cleanly
            player.storage[0] = GachaTestSupport.stubTicket(GachaTicketItems.Rarity.COMMON, 1);
            player.flushDisk();
            service.pullWithTicket(player.player, EquipmentSlot.HAND, "COMMON");
            assertNull(sessions.get(playerId));
            assertEquals(0, player.countMaterial(Material.DIAMOND_SWORD));
            assertEquals(1, player.countMaterial(Material.PAPER));
        }
    }

    @Test
    void sessionDeliverAndTakeHandlesCrashBeforeAndAfterSaveDataWithoutLossOrDuplication() {
        Logger logger = Logger.getLogger("p010-session-crash");
        UUID playerId = UUID.randomUUID();
        AtomicBoolean allowYamlSave = new AtomicBoolean(true);
        GachaSessionStore sessions =
                new GachaSessionStore(
                        tempDir,
                        logger,
                        s -> GachaTestSupport.stubItem(Material.DIAMOND_SWORD, 1),
                        GachaTestSupport.stubItemCodec(),
                        allowYamlSave::get);
        GachaPendingStore pending =
                new GachaPendingStore(tempDir, logger, GachaTestSupport.stubItemCodec(), null);

        GachaSessionStore.Session session =
                new GachaSessionStore.Session(
                        playerId,
                        "RARE",
                        15,
                        false,
                        false,
                        "DIAMOND_SWORD",
                        "sharpness",
                        "sharpness",
                        GachaTestSupport.stubItem(Material.DIAMOND_SWORD, 1),
                        12345L,
                        true,
                        false,
                        false,
                        "tok-session-1");
        assertTrue(sessions.put(session));

        // A) saveData() fails -> inventory & PDC rolled back, session retained in YAML
        GachaTestSupport.TestPlayer player = new GachaTestSupport.TestPlayer(playerId, "Tester");
        player.saveDataFail = true;
        GachaSessionStore.ClaimResult failRes = sessions.deliverAndTake(player.player, pending);
        assertEquals(GachaSessionStore.ClaimStatus.SAVE_FAILED, failRes.status());
        assertEquals(0, player.countMaterial(Material.DIAMOND_SWORD));
        assertFalse(GachaDeliveryMarker.hasToken(player.player, "tok-session-1"));
        assertNotNull(sessions.get(playerId));

        // Simulate crash restart after saveData() failure -> session is still on disk
        GachaTestSupport.TestPlayer restarted1 = player.simulateCrashRestart();
        GachaSessionStore reloaded1 =
                new GachaSessionStore(
                        tempDir,
                        logger,
                        s -> GachaTestSupport.stubItem(Material.DIAMOND_SWORD, 1),
                        GachaTestSupport.stubItemCodec(),
                        allowYamlSave::get);
        assertNotNull(reloaded1.get(playerId));

        // B) Crash after saveData() succeeds, before sessions.yml delete (YAML save returns false)
        allowYamlSave.set(false);
        GachaSessionStore.ClaimResult yamlFailRes = reloaded1.deliverAndTake(restarted1.player, pending);
        assertEquals(GachaSessionStore.ClaimStatus.SAVE_FAILED, yamlFailRes.status());
        assertEquals(1, restarted1.countMaterial(Material.DIAMOND_SWORD));
        assertTrue(GachaDeliveryMarker.hasToken(restarted1.player, "tok-session-1"));

        // Restart: playerdata has 1 sword + tok-session-1, sessions.yml STILL has session
        allowYamlSave.set(true);
        GachaTestSupport.TestPlayer restarted2 = restarted1.simulateCrashRestart();
        GachaSessionStore reloaded2 =
                new GachaSessionStore(
                        tempDir,
                        logger,
                        s -> GachaTestSupport.stubItem(Material.DIAMOND_SWORD, 1),
                        GachaTestSupport.stubItemCodec(),
                        allowYamlSave::get);
        assertNotNull(reloaded2.get(playerId));

        // Re-running deliverAndTake sees tok-session-1 in PDC -> cleans YAML WITHOUT adding a 2nd sword!
        GachaSessionStore.ClaimResult cleanupRes = reloaded2.deliverAndTake(restarted2.player, pending);
        assertEquals(GachaSessionStore.ClaimStatus.ALREADY_DELIVERED_CLEANED, cleanupRes.status());
        assertEquals(1, restarted2.countMaterial(Material.DIAMOND_SWORD));
        assertNull(reloaded2.get(playerId));
        assertNull(new GachaSessionStore(tempDir, logger, s -> null, GachaTestSupport.stubItemCodec(), null).get(playerId));
    }

    @Test
    void pendingStoreDeliverHandlesCrashBeforeSaveDataAndCrashAfterSaveData() {
        Logger logger = Logger.getLogger("p010-pending-crash");
        UUID playerId = UUID.randomUUID();
        AtomicBoolean allowPendingSave = new AtomicBoolean(true);
        GachaPendingStore store =
                new GachaPendingStore(
                        tempDir, logger, GachaTestSupport.stubItemCodec(), allowPendingSave::get);

        assertTrue(store.enqueue(playerId, "tok-p1", GachaTestSupport.stubItem(Material.DIAMOND, 1)));
        assertTrue(store.enqueue(playerId, "tok-p2", GachaTestSupport.stubItem(Material.EMERALD, 1)));
        // Duplicate token enqueue is idempotent
        assertTrue(store.enqueue(playerId, "tok-p1", GachaTestSupport.stubItem(Material.DIAMOND, 1)));
        assertEquals(2, store.size(playerId));

        // 1) Crash after add / saveData failure on first attempt
        GachaTestSupport.TestPlayer p1 = new GachaTestSupport.TestPlayer(playerId, "Claimer");
        p1.saveDataFail = true;
        assertEquals(0, store.deliver(p1.player));
        assertEquals(0, p1.countMaterial(Material.DIAMOND));
        assertEquals(0, p1.countMaterial(Material.EMERALD));
        assertFalse(GachaDeliveryMarker.hasToken(p1.player, "tok-p1"));
        assertEquals(2, store.size(playerId));

        // 2) Crash after saveData() succeeds for tok-p1, YAML cleanup fails
        p1.saveDataFail = false;
        allowPendingSave.set(false);
        assertEquals(0, store.deliver(p1.player));
        assertEquals(1, p1.countMaterial(Material.DIAMOND));
        assertEquals(0, p1.countMaterial(Material.EMERALD));
        assertTrue(GachaDeliveryMarker.hasToken(p1.player, "tok-p1"));

        // Restart: reload pending store & player from flushed .dat
        allowPendingSave.set(true);
        GachaTestSupport.TestPlayer p2 = p1.simulateCrashRestart();
        GachaPendingStore reloaded =
                new GachaPendingStore(
                        tempDir, logger, GachaTestSupport.stubItemCodec(), allowPendingSave::get);
        assertEquals(2, reloaded.size(playerId));

        // Re-deliver: tok-p1 is cleaned without re-adding DIAMOND; tok-p2 is delivered (EMERALD)
        int delivered = reloaded.deliver(p2.player);
        assertEquals(1, delivered); // only tok-p2 newly delivered
        assertEquals(1, p2.countMaterial(Material.DIAMOND));
        assertEquals(1, p2.countMaterial(Material.EMERALD));
        assertEquals(0, reloaded.size(playerId));
        assertEquals(
                0,
                new GachaPendingStore(tempDir, logger, GachaTestSupport.stubItemCodec(), null)
                        .size(playerId));
    }

    @Test
    void deliveryMarkerRingBufferCapsAtMaxEntries() {
        String raw = null;
        for (int i = 0; i < GachaDeliveryMarker.MAX_ENTRIES + 50; i++) {
            raw = GachaDeliveryMarker.addToken(raw, "tok-" + i);
        }
        assertEquals(GachaDeliveryMarker.MAX_ENTRIES, GachaDeliveryMarker.parseList(raw).size());
        assertFalse(GachaDeliveryMarker.containsToken(raw, "tok-0"));
        assertFalse(GachaDeliveryMarker.containsToken(raw, "tok-49"));
        assertTrue(GachaDeliveryMarker.containsToken(raw, "tok-50"));
        assertTrue(
                GachaDeliveryMarker.containsToken(
                        raw, "tok-" + (GachaDeliveryMarker.MAX_ENTRIES + 49)));
    }

    private static YamlConfiguration baseConfig() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("currency-id", "fugu_coin");
        cfg.set("treasury-player-uuid", TREASURY.toString());
        cfg.set("currency-scale", 2);
        cfg.set("free-spin-chance-percent", 0.0);
        cfg.set("reel-gui-enabled", false);
        return cfg;
    }
}
