package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.function.Function;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-279 Fix-1 (Patrol-A A-03/A-04/A-06/A-08/A-09) regression tests. Pure-logic coverage only: no
 * Bukkit server bootstrap and no registry enchantment lookups — decision rules are exercised
 * through resolver functions, enum material names, and a real (SQLite) ledger for the
 * corrupt-marker lifecycle. Event-level A-1 behavior (real {@code PlayerInteractEvent}s) still
 * needs live verification; see the Fix-1 completion report.
 */
final class B279S1FixTest {

    @TempDir File tempDir;

    // ---- A-08: level-band weight sum overflow ----

    @Test
    void levelBandWeightSumOverflowRejected() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new GachaLevelBands(Integer.MAX_VALUE, 1, 2048));
        assertThrows(
                IllegalArgumentException.class,
                () -> new GachaLevelBands(1, Integer.MAX_VALUE, 2048));
        assertThrows(
                IllegalArgumentException.class,
                () -> new GachaLevelBands(Integer.MAX_VALUE, Integer.MAX_VALUE, 2048));
        // Boundary: a sum of exactly Integer.MAX_VALUE is still accepted.
        GachaLevelBands edge = new GachaLevelBands(Integer.MAX_VALUE - 1, 1, 2048);
        assertEquals(Integer.MAX_VALUE - 1, edge.mainWeight());
        assertEquals(1, edge.upsideWeight());
    }

    // ---- A-04: enchant label fallback only for blank keys ----

    @Test
    void enchantLabelFallbackOnlyForBlankKey() {
        // Resolver that knows only minecraft:sharpness (stands in for the real registry, which
        // unit tests must not touch).
        Function<String, String> resolver = key -> "minecraft:sharpness".equals(key) ? "ENCHANT" : null;

        // Non-blank unresolvable key: the label must NOT be reinterpreted (A-04 core rule) —
        // neither as minecraft:<label> nor by exact label match.
        assertNull(
                GachaSessionStore.resolveEnchantByKeyOrLabel(
                        "custom:sharpness", "sharpness", resolver));
        assertNull(
                GachaSessionStore.resolveEnchantByKeyOrLabel(
                        "custom:sharpness", "minecraft:sharpness", resolver));
        // Blank/absent keys (legacy rows) may fall back to the label.
        assertEquals(
                "ENCHANT",
                GachaSessionStore.resolveEnchantByKeyOrLabel("", "minecraft:sharpness", resolver));
        assertEquals(
                "ENCHANT",
                GachaSessionStore.resolveEnchantByKeyOrLabel(null, "minecraft:sharpness", resolver));
        assertEquals(
                "ENCHANT",
                GachaSessionStore.resolveEnchantByKeyOrLabel("   ", "minecraft:sharpness", resolver));
        // A resolvable key wins over the label.
        assertEquals(
                "ENCHANT",
                GachaSessionStore.resolveEnchantByKeyOrLabel(
                        "minecraft:sharpness", "custom:sharpness", resolver));
        // Nothing resolves -> null.
        assertNull(
                GachaSessionStore.resolveEnchantByKeyOrLabel(
                        "custom:missing", "also_missing", resolver));
        assertNull(GachaSessionStore.resolveEnchantByKeyOrLabel(null, null, resolver));
    }

    // ---- A-09: material name resolution ----

    @Test
    void materialNameResolutionIsNullTrimCaseAirSafe() {
        assertNull(GachaSessionStore.resolveMaterialName(null));
        assertNull(GachaSessionStore.resolveMaterialName(""));
        assertNull(GachaSessionStore.resolveMaterialName("   "));
        assertNull(GachaSessionStore.resolveMaterialName("NOT_A_MATERIAL"));
        assertNull(GachaSessionStore.resolveMaterialName("AIR"));
        assertNull(GachaSessionStore.resolveMaterialName("CAVE_AIR"));
        assertNull(GachaSessionStore.resolveMaterialName("VOID_AIR"));
        assertEquals(Material.COAL, GachaSessionStore.resolveMaterialName("COAL"));
        assertEquals(Material.COAL, GachaSessionStore.resolveMaterialName("coal"));
        assertEquals(Material.COAL, GachaSessionStore.resolveMaterialName("  Coal  "));
    }

    @Test
    void resolveSessionMaterialMatchesSharedResolver() {
        assertEquals(Material.COAL, GachaPullService.resolveSessionMaterial(sessionWith("coal")));
        assertEquals(
                Material.COAL, GachaPullService.resolveSessionMaterial(sessionWith("  coal ")));
        assertNull(GachaPullService.resolveSessionMaterial(sessionWith("AIR")));
        assertNull(GachaPullService.resolveSessionMaterial(sessionWith(null)));
        assertNull(GachaPullService.resolveSessionMaterial(null));
    }

    // ---- A-06: free-spin chance validation boundaries ----

    @Test
    void freeSpinChanceValidationBoundaries() {
        assertEquals(3.0, GachaPullService.validateFreeSpinChancePercent(null), 0.0);
        assertEquals(0.0, GachaPullService.validateFreeSpinChancePercent(0), 0.0);
        assertEquals(0.0, GachaPullService.validateFreeSpinChancePercent(0.0), 0.0);
        assertEquals(100.0, GachaPullService.validateFreeSpinChancePercent(100.0), 0.0);
        assertEquals(3.0, GachaPullService.validateFreeSpinChancePercent(3), 0.0);
        assertEquals(50.5, GachaPullService.validateFreeSpinChancePercent(50.5), 0.0);
        assertThrows(
                IllegalArgumentException.class,
                () -> GachaPullService.validateFreeSpinChancePercent(-1));
        assertThrows(
                IllegalArgumentException.class,
                () -> GachaPullService.validateFreeSpinChancePercent(101));
        assertThrows(
                IllegalArgumentException.class,
                () -> GachaPullService.validateFreeSpinChancePercent(100.0001));
        assertThrows(
                IllegalArgumentException.class,
                () -> GachaPullService.validateFreeSpinChancePercent(Double.NaN));
        assertThrows(
                IllegalArgumentException.class,
                () -> GachaPullService.validateFreeSpinChancePercent(Double.POSITIVE_INFINITY));
        assertThrows(
                IllegalArgumentException.class,
                () -> GachaPullService.validateFreeSpinChancePercent(Double.NEGATIVE_INFINITY));
        assertThrows(
                IllegalArgumentException.class,
                () -> GachaPullService.validateFreeSpinChancePercent("3.0"));
    }

    // ---- A-06/B-11: pity label rule ----

    @Test
    void pityLabelOnlyForOpenedBestOutcome() {
        assertEquals(" [天井]", GachaPullService.pityLabelSuffix(outcome(true, false)));
        assertEquals("", GachaPullService.pityLabelSuffix(outcome(true, true)));
        assertEquals("", GachaPullService.pityLabelSuffix(outcome(false, false)));
        assertEquals("", GachaPullService.pityLabelSuffix(outcome(false, true)));
        assertEquals("", GachaPullService.pityLabelSuffix(null));
    }

    private static GachaWireCodec.PullOutcome outcome(boolean pity, boolean freeSpin) {
        return new GachaWireCodec.PullOutcome(
                "COAL", "石炭", "損傷", 1, "COMMON", "COMMON", pity, freeSpin, false, "");
    }

    // ---- A-05: A-1 probe injection defaults/setters ----

    @Test
    void ticketListenerProbeDefaultsAndSetter() {
        GachaTicketListener listener = new GachaTicketListener(null);
        UUID playerId = UUID.randomUUID();
        // Unwired default never blocks (S2 wiring injects the real probe at startup).
        assertFalse(listener.slotBusyProbe().isSlotBusy(playerId));
        listener.setSlotBusyProbe(id -> true);
        assertTrue(listener.slotBusyProbe().isSlotBusy(playerId));
        // Null resets to never-busy instead of NPE-ing the click path.
        listener.setSlotBusyProbe(null);
        assertFalse(listener.slotBusyProbe().isSlotBusy(playerId));
    }

    @Test
    void slotListenerProbeDefaultsAndSetter() {
        SlotMachineListener listener = new SlotMachineListener(null);
        UUID playerId = UUID.randomUUID();
        assertFalse(listener.isSlotBusy(null));
        assertFalse(listener.gachaBusyProbe().isGachaBusy(playerId));
        listener.setGachaBusyProbe(id -> true);
        assertTrue(listener.gachaBusyProbe().isGachaBusy(playerId));
        listener.setGachaBusyProbe(null);
        assertFalse(listener.gachaBusyProbe().isGachaBusy(playerId));
    }

    // ---- A-03: corrupt marker released only via refreshCorruptSessions() ----

    @Test
    void putAndTakeDoNotAutoClearCorruptMarker() throws Exception {
        Logger logger = Logger.getLogger("gacha-s1fix-test");
        UUID playerId = UUID.fromString("77777777-7777-7777-7777-777777777777");
        long now = 1_700_000_400_000L;
        Path ledgerDir = tempDir.toPath().resolve("ledger-marker");
        Files.createDirectories(ledgerDir);
        GachaLedgerDb db = new GachaLedgerDb(ledgerDir, logger);
        db.startupInitialize(GachaLedgerDb.defaultYamlProbe(ledgerDir), null, false);
        try {
            // Pool-version mismatch with no prize bytes -> unrebuildable (corrupt) row.
            db.upsertSession(corruptRow(playerId.toString(), now));
            GachaSessionStore store = new GachaSessionStore(tempDir, logger, session -> null);
            store.bindLedger(db);
            assertTrue(store.isCorruptSession(playerId));

            // Fix-5 (A-5): put() on a corrupt player is a no-op — the healthy session must not
            // overwrite the corrupt original, populate memory, or release the marker.
            store.put(healthySession(playerId, now));
            assertTrue(store.isCorruptSession(playerId));
            assertNull(store.get(playerId));
            var preserved = db.getSessionByPlayer(playerId.toString()).orElseThrow();
            assertEquals("sess-" + playerId, preserved.sessionId());
            assertEquals(0, preserved.prizePoolVersion());

            // Fix-5 (A-5): take() on a corrupt player returns null and deletes nothing.
            assertNull(store.take(playerId));
            assertTrue(store.isCorruptSession(playerId));
            assertTrue(db.getSessionByPlayer(playerId.toString()).isPresent());

            // Refresh re-reads the ledger: the corrupt original is still there, so exactly one
            // corrupt session remains and the marker stays.
            assertEquals(1, store.refreshCorruptSessions());
            assertTrue(store.isCorruptSession(playerId));
        } finally {
            db.close();
        }
    }

    private static GachaLedgerDb.SessionRow corruptRow(String playerUuid, long now) {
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
                null,
                "COMMON",
                3,
                false,
                "COAL",
                "unbreaking",
                "minecraft:unbreaking",
                now,
                now,
                0);
    }

    private static GachaSessionStore.Session healthySession(UUID playerId, long now) {
        return new GachaSessionStore.Session(
                playerId,
                "COMMON",
                3,
                false,
                false,
                "COAL",
                "unbreaking",
                "minecraft:unbreaking",
                null,
                now,
                false,
                false,
                false,
                "sess-fix1",
                "CLASSIC",
                1L,
                false);
    }

    private static GachaSessionStore.Session sessionWith(String materialName) {
        return new GachaSessionStore.Session(
                UUID.randomUUID(),
                "COMMON",
                3,
                false,
                false,
                materialName,
                "unbreaking",
                "minecraft:unbreaking",
                null,
                1L,
                false,
                false,
                false);
    }
}
