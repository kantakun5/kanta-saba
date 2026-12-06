package dev.fugu.enchant.forge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.skill.SmithingSkillService;
import dev.fugu.enchant.forge.ForgeMath.Outcome;
import dev.fugu.enchant.forge.ForgeMath.TugTimeline;
import dev.fugu.enchant.forge.ForgeWireCodec.ActionKind;
import dev.fugu.enchant.forge.ForgeWireCodec.DecodedAction;
import dev.fugu.enchant.forge.ForgeWireCodec.PreviewPayload;
import dev.fugu.enchant.forge.ForgeWireCodec.SnapshotPayload;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class ForgeMathAndCodecTest {
    @Test
    void mergeLevelFollowsLooseDiminishingAndCapsAt2048() {
        // Same enchant: normal +50% of min, great +75% of min
        assertEquals(150, ForgeMath.computeMergeLevel(100, 100, false));
        assertEquals(175, ForgeMath.computeMergeLevel(100, 100, true));
        assertEquals(1250, ForgeMath.computeMergeLevel(1000, 500, false));
        assertEquals(1375, ForgeMath.computeMergeLevel(1000, 500, true));
        // Minimum gain +1 when both exist
        assertEquals(2, ForgeMath.computeMergeLevel(1, 1, false));
        // Cap at 2048
        assertEquals(2048, ForgeMath.computeMergeLevel(1800, 1000, false));
        assertEquals(2048, ForgeMath.computeMergeLevel(2048, 2048, true));
        // Pure transfer (base = 0)
        assertEquals(500, ForgeMath.computeMergeLevel(0, 500, false));
        assertEquals(550, ForgeMath.computeMergeLevel(0, 500, true));
        assertEquals(2, ForgeMath.computeMergeLevel(0, 1, true));
    }

    @Test
    void successRateMultiPenaltyAndSmithingBonusClampCorrectly() {
        assertEquals(95.0, ForgeMath.baseSuccessRatePct(10));
        assertEquals(85.0, ForgeMath.baseSuccessRatePct(50));
        assertEquals(70.0, ForgeMath.baseSuccessRatePct(255));
        assertEquals(55.0, ForgeMath.baseSuccessRatePct(512));
        assertEquals(40.0, ForgeMath.baseSuccessRatePct(1024));
        assertEquals(25.0, ForgeMath.baseSuccessRatePct(2048));

        // Multi-enchant -8% per extra
        assertEquals(70.0, ForgeMath.finalSuccessRatePct(200, 1, 0.0));
        assertEquals(62.0, ForgeMath.finalSuccessRatePct(200, 2, 0.0));
        assertEquals(54.0, ForgeMath.finalSuccessRatePct(200, 3, 0.0));
        // Smithing bonus max +30%, clamped at 98%
        assertEquals(98.0, ForgeMath.finalSuccessRatePct(50, 1, 30.0));
        assertEquals(55.0, ForgeMath.finalSuccessRatePct(2048, 1, 30.0));
        assertEquals(55.0, ForgeMath.finalSuccessRatePct(2048, 1, 999.0));
        // Lower clamp 5%
        assertEquals(5.0, ForgeMath.finalSuccessRatePct(2048, 10, 0.0));
    }

    @Test
    void progressiveCostCurveAndXpAreMonotonicAndHighLvRare() {
        long c10 = ForgeMath.singleEnchantCostMajor(10);
        long c50 = ForgeMath.singleEnchantCostMajor(50);
        long c255 = ForgeMath.singleEnchantCostMajor(255);
        long c500 = ForgeMath.singleEnchantCostMajor(500);
        long c1000 = ForgeMath.singleEnchantCostMajor(1000);
        long c2048 = ForgeMath.singleEnchantCostMajor(2048);
        assertTrue(c10 >= 650 && c10 <= 800, "Lv10=" + c10);
        assertTrue(c50 > c10 && c255 > c50 && c500 > c255 && c1000 > c500 && c2048 > c1000);
        assertTrue(c2048 >= 70_000 && c2048 <= 85_000, "Lv2048=" + c2048);
        assertEquals(c100 * 100L, ForgeMath.singleEnchantCostMinor(100, 2));
        assertEquals(5, ForgeMath.requiredXpLevels(5));
        assertEquals(35, ForgeMath.requiredXpLevels(2048));
    }

    private static final long c100 = ForgeMath.singleEnchantCostMajor(100);

    @Test
    void exclusionCurseDegradeAndDurabilityRulesHold() {
        assertTrue(ForgeMath.isExclusiveConflict("fortune", "silk_touch"));
        assertTrue(ForgeMath.isExclusiveConflict("minecraft:silk_touch", "minecraft:fortune"));
        assertFalse(ForgeMath.isExclusiveConflict("sharpness", "smite"));
        assertFalse(ForgeMath.isExclusiveConflict("infinity", "mending"));

        // Curse transfer risk
        assertEquals(0.0, ForgeMath.curseRiskPct(Outcome.GREAT_SUCCESS, 0.0));
        assertEquals(20.0, ForgeMath.curseRiskPct(Outcome.SUCCESS, 0.0));
        assertEquals(40.0, ForgeMath.curseRiskPct(Outcome.FAIL, 0.0));
        assertEquals(65.0, ForgeMath.curseRiskPct(Outcome.CRIT_FAIL, 0.0));
        assertEquals(32.5, ForgeMath.curseRiskPct(Outcome.CRIT_FAIL, 0.50), 0.001);

        // Crit fail -10% (min -1, floor Lv1)
        assertEquals(90, ForgeMath.computeCritFailDegradedLevel(100));
        assertEquals(230, ForgeMath.computeCritFailDegradedLevel(255));
        assertEquals(1, ForgeMath.computeCritFailDegradedLevel(2));
        assertEquals(1, ForgeMath.computeCritFailDegradedLevel(1));

        // Fail durability -25%, never breaks item (leaves >= 1 durability)
        assertEquals(25, ForgeMath.computeFailDurabilityDamage(100, 0));
        assertEquals(99, ForgeMath.computeFailDurabilityDamage(100, 90));
        assertEquals(99, ForgeMath.computeFailDurabilityDamage(100, 99));
    }

    @Test
    void outcomeRollAndTugTimelinesMatchFinalWinOrLoss() {
        assertEquals(Outcome.GREAT_SUCCESS, ForgeMath.rollOutcome(70.0, 15.0, 15.0, 10.0, 5.0));
        assertEquals(Outcome.SUCCESS, ForgeMath.rollOutcome(70.0, 15.0, 15.0, 69.9, 50.0));
        assertEquals(Outcome.CRIT_FAIL, ForgeMath.rollOutcome(70.0, 15.0, 15.0, 80.0, 10.0));
        assertEquals(Outcome.FAIL, ForgeMath.rollOutcome(70.0, 15.0, 15.0, 80.0, 50.0));

        boolean sawComeback = false;
        boolean sawHeartbreak = false;
        for (long seed = 1; seed <= 60; seed++) {
            TugTimeline win = ForgeMath.buildTugTimeline(Outcome.GREAT_SUCCESS, seed);
            assertEquals(5, win.strikeTimesCopy().length);
            assertEquals(6, win.tugPositionsCopy().length);
            assertEquals(50, win.tugPositionsCopy()[0]);
            assertEquals(100, win.tugPositionsCopy()[5]);
            if ("COMEBACK_WIN".equals(win.dramaPattern())) {
                assertTrue(win.tugPositionsCopy()[4] <= 20);
                sawComeback = true;
            }
            TugTimeline loss = ForgeMath.buildTugTimeline(Outcome.CRIT_FAIL, seed);
            assertEquals(0, loss.tugPositionsCopy()[5]);
            if ("HEARTBREAK_FAIL".equals(loss.dramaPattern())) {
                assertTrue(loss.tugPositionsCopy()[4] >= 75);
                sawHeartbreak = true;
            }
        }
        assertTrue(sawComeback, "Should produce comeback win drama");
        assertTrue(sawHeartbreak, "Should produce heartbreak fail drama");
    }

    @Test
    void noopSmithingServiceAndWireCodecWork() throws Exception {
        UUID pid = UUID.randomUUID();
        assertEquals(1, SmithingSkillService.NOOP.getSmithingLevel(pid));
        assertEquals(0.0, SmithingSkillService.NOOP.getSuccessBonusPct(pid));

        // Encode C2S action and decode via ForgeWireCodec
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);
        out.writeInt(ForgeWireCodec.C2S_MAGIC);
        out.writeByte(ForgeWireCodec.VERSION);
        out.writeByte(8); // START_FORGE
        out.writeInt(0);
        byte[] fp = "fp-999".getBytes(StandardCharsets.UTF_8);
        out.writeShort(fp.length);
        out.write(fp);
        Optional<DecodedAction> act = ForgeWireCodec.decodeAction(baos.toByteArray());
        assertTrue(act.isPresent());
        assertEquals(ActionKind.START_FORGE, act.get().kind());
        assertEquals("fp-999", act.get().strParam());

        // Snapshot & motion encode cleanly
        byte[] snapBytes =
                ForgeWireCodec.encodeSnapshot(
                        new SnapshotPayload(
                                "PREP",
                                "world",
                                1,
                                64,
                                2,
                                50_000L,
                                2,
                                30,
                                1,
                                0.0,
                                0.0,
                                0.0,
                                0.0,
                                -1,
                                -1,
                                List.of(),
                                List.of(),
                                List.of(),
                                new PreviewPayload(
                                        false, "選択なし", 0, 0, 0, 0, 0, 0, 10, 15, false, 0, 0, 0, 0L, 0, true, true),
                                null,
                                "fp",
                                "",
                                false));
        assertTrue(snapBytes.length > 32 && snapBytes.length < ForgeWireCodec.MAX_S2C_BYTES);
        byte[] motBytes =
                ForgeWireCodec.encodeMotion(
                        pid, 1, 1, 64, 2, 3800, ForgeMath.STRIKE_TIMES_MS, "SUCCESS");
        assertTrue(motBytes.length >= 35 && motBytes.length < ForgeWireCodec.MAX_MOTION_BYTES);

        // Verify durability wear never overflows int even near Integer.MAX_VALUE
        int nearMax = ForgeMath.computeFailDurabilityDamage(Integer.MAX_VALUE, Integer.MAX_VALUE - 500);
        assertEquals(Integer.MAX_VALUE - 1, nearMax);
    }
}
