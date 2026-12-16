package dev.fugu.life.skill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.life.core.LifeJobId;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LifeForgeAndRepairModelTest {

    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000007");

    @Test
    void forgeInterpolationAtLv1Lv50Lv100() {
        LifeForgeModel.ForgePreview lv1 = LifeForgeModel.preview(1, true, false);
        assertEquals(0, lv1.bonusBps().successBps());
        assertEquals(0, lv1.bonusBps().greatSuccessBps());
        assertEquals(0, lv1.bonusBps().critFailReductionBps());
        assertEquals(0, lv1.bonusBps().curseResistBps());

        LifeForgeModel.ForgePreview lv50Main = LifeForgeModel.preview(50, true, false);
        assertEquals(1237, lv50Main.bonusBps().successBps());
        assertEquals(742, lv50Main.bonusBps().greatSuccessBps());
        assertEquals(395, lv50Main.bonusBps().critFailReductionBps());
        assertEquals(2474, lv50Main.bonusBps().curseResistBps());

        LifeForgeModel.ForgePreview lv50NonMain = LifeForgeModel.preview(50, false, false);
        assertEquals(890, lv50NonMain.bonusBps().successBps());
        assertEquals(494, lv50NonMain.bonusBps().greatSuccessBps());
        assertEquals(247, lv50NonMain.bonusBps().critFailReductionBps());
        assertEquals(1484, lv50NonMain.bonusBps().curseResistBps());

        LifeForgeModel.ForgePreview lv100Main = LifeForgeModel.preview(100, true, false);
        assertEquals(2500, lv100Main.bonusBps().successBps());
        assertEquals(1500, lv100Main.bonusBps().greatSuccessBps());
        assertEquals(800, lv100Main.bonusBps().critFailReductionBps());
        assertEquals(5000, lv100Main.bonusBps().curseResistBps());
        assertEquals(25.0d, lv100Main.successBonusPct());
        assertEquals(0.5d, lv100Main.curseResistFactor());
    }

    @Test
    void soulTemperingAddsFivePointsCappedAtMax() {
        assertEquals(500, LifeForgeModel.preview(1, false, true).bonusBps().successBps());
        assertEquals(3000, LifeForgeModel.preview(100, true, true).bonusBps().successBps());
        assertEquals(2300, LifeForgeModel.preview(100, false, true).bonusBps().successBps());
        assertEquals(1500, LifeForgeModel.preview(100, true, true).bonusBps().greatSuccessBps());
    }

    @Test
    void reservationSnapshotNeverChangesAfterReserve() {
        LifeForgeModel.ForgeReservation reservation = LifeForgeModel.reserve(
            "trial-1", PLAYER, LifeJobId.BLACKSMITH, "equip-fp", "buff-1", 3L,
            50, true, false, 1_000L, 61_000L);
        assertEquals(1237, reservation.preview().bonusBps().successBps());
        // Confirmation reads only the frozen snapshot, even "later" at another level.
        assertEquals(reservation.preview().bonusBps(),
            LifeForgeModel.confirmSnapshot(reservation, 60_000L));
        assertNull(LifeForgeModel.confirmSnapshot(reservation, 61_000L));
        assertNull(LifeForgeModel.confirmSnapshot(reservation, 999L));
    }

    @Test
    void repairAmountUsesFloorAndMinimumOne() {
        LifeRepairModel.RepairDecision normal = LifeRepairModel.evaluate(
            101L, 80L, false, false, false, false, false);
        assertTrue(normal.allowed());
        assertEquals(30L, normal.repairAmount());
        assertEquals(50L, normal.resultingDamage());

        LifeRepairModel.RepairDecision evolved = LifeRepairModel.evaluate(
            101L, 80L, true, false, false, false, false);
        assertEquals(50L, evolved.repairAmount());
        assertEquals(30L, evolved.resultingDamage());

        LifeRepairModel.RepairDecision tiny = LifeRepairModel.evaluate(
            3L, 3L, false, false, false, false, false);
        assertEquals(1L, tiny.repairAmount());
        assertEquals(2L, tiny.resultingDamage());
    }

    @Test
    void repairRejectsInvalidTargetsWithoutEffect() {
        assertEquals("DENIED_UNBREAKABLE", LifeRepairModel.evaluate(
            100L, 50L, false, true, false, false, false).reasonCode());
        assertEquals("DENIED_NO_DAMAGE", LifeRepairModel.evaluate(
            100L, 0L, false, false, false, false, false).reasonCode());
        assertEquals("DENIED_COMBAT_OR_RESERVED", LifeRepairModel.evaluate(
            100L, 50L, false, false, true, false, false).reasonCode());
        assertEquals("DENIED_CONSENT_INVALID", LifeRepairModel.evaluate(
            100L, 50L, false, false, false, true, false).reasonCode());
        assertFalse(LifeRepairModel.evaluate(0L, 0L, false, false, false, false, false).allowed());
        assertFalse(LifeRepairModel.evaluate(100L, 101L, false, false, false, false, false).allowed());
        assertTrue(LifeRepairModel.evaluate(100L, 50L, false, false, false, true, true).allowed());
    }
}
