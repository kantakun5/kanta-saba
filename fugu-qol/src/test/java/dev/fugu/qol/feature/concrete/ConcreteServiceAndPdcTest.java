package dev.fugu.qol.feature.concrete;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.qol.PlayerDatVerifier;
import dev.fugu.qol.QolConfig;
import dev.fugu.qol.QolDatabase;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.NamespacedKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConcreteServiceAndPdcTest {

    @TempDir Path tempDir;

    @Test
    void holdAndTrackKeysAreSeparated() {
        assertEquals("fuguqol:concrete_hold_op_id", ConcreteHoldPdc.HOLD_OP_ID_KEY);
        assertEquals("fuguqol:concrete_track_op_id", ConcreteHoldPdc.TRACK_OP_ID_KEY);
        var hold = NamespacedKey.fromString(ConcreteHoldPdc.HOLD_OP_ID_KEY);
        var track = NamespacedKey.fromString(ConcreteHoldPdc.TRACK_OP_ID_KEY);
        assertTrue(ConcreteHoldPdc.isHoldKey(hold));
        assertFalse(ConcreteHoldPdc.isHoldKey(track));
        assertTrue(ConcreteHoldPdc.isTrackKey(track));
        assertFalse(ConcreteHoldPdc.isTrackKey(hold));
        assertEquals(32767, ConcreteHoldPdc.HOLD_PICKUP_DELAY);
    }

    @Test
    void failClosedPortsRejectPlans() throws Exception {
        QolDatabase db = new QolDatabase(tempDir.resolve("svc.db"));
        db.open();
        try {
            var store = new ConcreteMixerStore(db);
            var service =
                    new ConcreteMixerService(
                            store, ConcreteMixerPorts.Ports.failClosed(), QolConfig.defaults(), () -> true, () -> 1L);
            var plan =
                    service.planRightClick(
                            UUID.randomUUID(), "world", 1, 64, 2, UUID.randomUUID(),
                            "WHITE_CONCRETE_POWDER", 10, "minecraft:water_cauldron[level=2]", 64, "op-1", 1);
            assertTrue(plan.isEmpty(), "UNKNOWN protection must fail closed");
        } finally {
            db.onDisable(false);
        }
    }

    @Test
    void allowingPortsAcceptPlans() throws Exception {
        QolDatabase db = new QolDatabase(tempDir.resolve("svc2.db"));
        db.open();
        try {
            var store = new ConcreteMixerStore(db);
            var ports =
                    new ConcreteMixerPorts.Ports(
                            (w, x, y, z) -> ConcreteMixerPorts.ProtectionVerdict.PROVEN_UNOWNED,
                            p -> ConcreteMixerPorts.GuardDecision.ALLOWED,
                            ConcreteMixerPorts.InputClaimPort.NOOP,
                            ConcreteMixerPorts.BagContentsPort.unavailable());
            var service = new ConcreteMixerService(store, ports, QolConfig.defaults(), () -> true, () -> 1L);
            var rc =
                    service.planRightClick(
                            UUID.randomUUID(), "world", 1, 64, 2, UUID.randomUUID(),
                            "WHITE_CONCRETE_POWDER", 64, "minecraft:water_cauldron[level=2]", 10, "op-1", 1);
            assertTrue(rc.isPresent());
            assertEquals(54, rc.get().dropPlan().dropped());
            assertEquals(1, rc.get().afterWaterLevel());
            var th =
                    service.planThrowIn(
                            UUID.randomUUID(), "world", 1, 64, 2, UUID.randomUUID(),
                            "RED_CONCRETE_POWDER", 100, "minecraft:water_cauldron[level=3]", "op-2", 2);
            assertTrue(th.isPresent());
            assertEquals(36, th.get().plan().remainingOnSourceEntity());
        } finally {
            db.onDisable(false);
        }
    }

    @Test
    void datCountIncludesOffhandWithoutDoubleCount() {
        var inventory =
                Map.of(
                        0, new PlayerDatVerifier.ItemEntry(0, "minecraft:white_concrete_powder", 20, 0, "a"),
                        -106, new PlayerDatVerifier.ItemEntry(-106, "minecraft:white_concrete_powder", 7, 0, "b"));
        var verification =
                new PlayerDatVerifier.Verification(
                        true,
                        "ok",
                        1,
                        0,
                        0f,
                        inventory,
                        Optional.of(new PlayerDatVerifier.ItemEntry(-106, "minecraft:white_concrete_powder", 7, 0, "b")),
                        Map.of(),
                        java.util.Set.of());
        // 20 (slot0) + 7 (offhand single-count; the -106 mirror is not double counted beyond its own entry)
        assertEquals(27, ConcreteMixerService.datCountIncludingOffhand(verification, "WHITE_CONCRETE_POWDER"));
        assertEquals(27, ConcreteMixerService.datCountIncludingOffhand(verification, "minecraft:white_concrete_powder"));
    }
}
