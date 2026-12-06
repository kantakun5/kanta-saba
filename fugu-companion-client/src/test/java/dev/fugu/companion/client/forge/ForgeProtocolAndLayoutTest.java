package dev.fugu.companion.client.forge;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.forge.ForgeLayoutMath.Layout;
import dev.fugu.companion.client.forge.ForgeLayoutMath.Rect;
import dev.fugu.companion.client.forge.ForgeSnapshot.EnchantRow;
import dev.fugu.companion.client.forge.ForgeSnapshot.ForgePreview;
import dev.fugu.companion.client.forge.ForgeSnapshot.ForgeSequence;
import dev.fugu.companion.client.forge.ForgeSnapshot.MaterialEnchantChoice;
import dev.fugu.companion.client.forge.ForgeSnapshot.SlotEntry;
import dev.fugu.companion.client.forge.ForgeTugAnimator.HammerPose;
import dev.fugu.companion.client.forge.ForgeTugAnimator.TugFrame;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class ForgeProtocolAndLayoutTest {
    @Test
    void snapshotRoundTripsPrepAndForgingSequence() {
        ForgeSnapshot snap =
                new ForgeSnapshot(
                        ForgeSnapshot.PHASE_FORGING,
                        "world",
                        120,
                        64,
                        -88,
                        1_234_500L,
                        2,
                        42,
                        18,
                        9.5,
                        4.2,
                        2.1,
                        14.0,
                        0,
                        3,
                        List.of(
                                new SlotEntry(
                                        0,
                                        "minecraft:netherite_sword",
                                        "ネザライトの剣",
                                        1,
                                        true,
                                        true,
                                        false,
                                        false,
                                        92,
                                        2,
                                        "ダメージ増加 100"),
                                new SlotEntry(
                                        3,
                                        "minecraft:dirt",
                                        "ガチャ土",
                                        1,
                                        false,
                                        true,
                                        true,
                                        true,
                                        -1,
                                        2,
                                        "ダメージ増加 100, 束縛の呪い 1")),
                        List.of(new EnchantRow("sharpness", "ダメージ増加", 100, false)),
                        List.of(
                                new MaterialEnchantChoice(
                                        "sharpness",
                                        "ダメージ増加",
                                        100,
                                        100,
                                        150,
                                        175,
                                        420_000L,
                                        true,
                                        true,
                                        "")),
                        new ForgePreview(
                                true,
                                "",
                                1,
                                150,
                                70.0,
                                0.0,
                                9.5,
                                79.5,
                                14.2,
                                12.9,
                                true,
                                17.2,
                                34.4,
                                55.9,
                                420_000L,
                                18,
                                true,
                                true),
                        new ForgeSequence(
                                777L,
                                ForgeSnapshot.OUTCOME_GREAT_SUCCESS,
                                ForgeSnapshot.DRAMA_COMEBACK_WIN,
                                3800,
                                new int[] {420, 1020, 1620, 2240, 3250},
                                new int[] {50, 58, 41, 27, 13, 100},
                                "minecraft:netherite_sword",
                                "ネザライトの剣",
                                "minecraft:dirt",
                                "ガチャ土",
                                "★ 大成功!! ★",
                                "ダメージ増加 Lv.175 に進化！",
                                false,
                                "",
                                0,
                                0,
                                0),
                        "fp-abc123",
                        "テスト通知",
                        false);

        byte[] encoded = ForgeProtocolCodec.encodeSnapshot(snap);
        Optional<ForgeSnapshot> decodedOpt = ForgeProtocolCodec.decodeSnapshot(encoded);
        assertTrue(decodedOpt.isPresent());
        ForgeSnapshot decoded = decodedOpt.get();
        assertEquals(snap.phase(), decoded.phase());
        assertEquals(snap.anvilX(), decoded.anvilX());
        assertEquals(snap.balanceMinor(), decoded.balanceMinor());
        assertEquals(snap.smithingLevel(), decoded.smithingLevel());
        assertEquals(2, decoded.inventorySlots().size());
        assertEquals(1, decoded.materialEnchants().size());
        assertEquals(175, decoded.materialEnchants().get(0).previewGreatLevel());
        assertNotNull(decoded.sequence());
        assertEquals(777L, decoded.sequence().attemptId());
        assertEquals(ForgeSnapshot.DRAMA_COMEBACK_WIN, decoded.sequence().dramaPattern());
        assertArrayEquals(new int[] {50, 58, 41, 27, 13, 100}, decoded.sequence().tugPositionsCopy());
        assertEquals("fp-abc123", decoded.termsFingerprint());
    }

    @Test
    void actionAndMotionRoundTripAndRejectMalformed() {
        ForgeAction act = ForgeAction.startForge("fp-xyz");
        Optional<ForgeAction> decAct = ForgeProtocolCodec.decodeAction(ForgeProtocolCodec.encodeAction(act));
        assertTrue(decAct.isPresent());
        assertEquals(ForgeAction.Kind.START_FORGE, decAct.get().kind());
        assertEquals("fp-xyz", decAct.get().strParam());

        UUID actor = UUID.randomUUID();
        ForgeWorldMotionPacket mot =
                new ForgeWorldMotionPacket(
                        actor,
                        ForgeWorldMotionPacket.Op.START,
                        10,
                        64,
                        -20,
                        3800,
                        ForgeTugAnimator.DEFAULT_STRIKE_TIMES_MS,
                        ForgeSnapshot.OUTCOME_SUCCESS);
        Optional<ForgeWorldMotionPacket> decMot =
                ForgeProtocolCodec.decodeMotion(ForgeProtocolCodec.encodeMotion(mot));
        assertTrue(decMot.isPresent());
        assertEquals(actor, decMot.get().actorId());
        assertEquals(ForgeWorldMotionPacket.Op.START, decMot.get().op());
        assertArrayEquals(ForgeTugAnimator.DEFAULT_STRIKE_TIMES_MS, decMot.get().strikeTimesCopy());

        assertTrue(ForgeProtocolCodec.decodeSnapshot(new byte[] {1, 2, 3, 4, 5}).isEmpty());
        assertTrue(ForgeProtocolCodec.decodeAction(new byte[] {0, 0, 0, 0, 1, 1, 0, 0, 0, 0}).isEmpty());
        assertTrue(ForgeProtocolCodec.decodeMotion(new byte[10]).isEmpty());
    }

    @Test
    void layoutFitsWithoutOverlapAcrossViewports() {
        int[][] sizes = {{427, 240}, {480, 270}, {640, 360}, {854, 480}, {1280, 720}};
        for (int[] wh : sizes) {
            Layout l = ForgeLayoutMath.compute(wh[0], wh[1]);
            assertTrue(l.leftPanel().right() <= l.rightPanel().x(), "panels must not overlap");
            assertTrue(l.leftFooter().bottom() <= l.leftPanel().bottom(), "left footer in bounds");
            assertTrue(l.forgeCtaBtn().bottom() <= l.rightPanel().bottom(), "cta in bounds");
            assertTrue(l.baseSlotCard().right() <= l.arrowBox().x(), "base card vs arrow");
            assertTrue(l.arrowBox().right() <= l.matSlotCard().x(), "arrow vs mat card");
            assertTrue(l.enchantWell().bottom() <= l.previewCard().y(), "enchant well vs preview");
            assertTrue(l.previewCard().bottom() <= l.forgeCtaBtn().y(), "preview vs cta");
            assertTrue(l.stageBox().bottom() <= l.tugBarBox().y(), "stage vs tug bar");
            assertTrue(l.tugBarBox().bottom() <= l.resultCard().y(), "tug bar vs result card");
            assertTrue(l.resultCard().bottom() <= l.continueBtn().y(), "result card vs footer");
            Rect lastCell = l.invCellRect(ForgeLayoutMath.INV_PER_PAGE - 1);
            assertTrue(lastCell.right() <= l.invWell().right());
            assertTrue(lastCell.bottom() <= l.invWell().bottom());
        }
    }

    @Test
    void tugAnimatorAndHammerPoseAreDeterministicAndBounded() {
        ForgeSequence comeback =
                new ForgeSequence(
                        1L,
                        ForgeSnapshot.OUTCOME_GREAT_SUCCESS,
                        ForgeSnapshot.DRAMA_COMEBACK_WIN,
                        3800,
                        ForgeTugAnimator.DEFAULT_STRIKE_TIMES_MS,
                        new int[] {50, 58, 42, 26, 13, 100},
                        "minecraft:netherite_sword",
                        "剣",
                        "minecraft:dirt",
                        "土",
                        "大成功",
                        "ok",
                        false,
                        "",
                        0,
                        0,
                        0);
        TugFrame midDanger = ForgeTugAnimator.evaluateTug(comeback, 2600L, false);
        assertTrue(midDanger.inFinalCharge());
        assertTrue(midDanger.dangerIntensity() > 0.3f);
        assertFalse(midDanger.finished());

        TugFrame endWin = ForgeTugAnimator.evaluateTug(comeback, 3800L, false);
        assertTrue(endWin.finished());
        assertEquals(100f, endWin.tugValue(), 0.01f);

        HammerPose windup =
                ForgeTugAnimator.evaluateHammerPose(
                        3100L, 3800, ForgeTugAnimator.DEFAULT_STRIKE_TIMES_MS, ForgeSnapshot.OUTCOME_GREAT_SUCCESS, false);
        HammerPose impact =
                ForgeTugAnimator.evaluateHammerPose(
                        3300L, 3800, ForgeTugAnimator.DEFAULT_STRIKE_TIMES_MS, ForgeSnapshot.OUTCOME_GREAT_SUCCESS, false);
        assertTrue(windup.active() && impact.active());
        assertTrue(windup.rightArmXRot() < impact.rightArmXRot(), "hammer swings down on impact");

        HammerPose expired =
                ForgeTugAnimator.evaluateHammerPose(
                        5000L, 3800, ForgeTugAnimator.DEFAULT_STRIKE_TIMES_MS, ForgeSnapshot.OUTCOME_GREAT_SUCCESS, false);
        assertFalse(expired.active());

        // Verify 2D hammer rotates back-right (+) on windup and left-down (-) onto anvil on impact
        TugFrame windup2d = ForgeTugAnimator.evaluateTug(comeback, 3150L, false);
        TugFrame impact2d = ForgeTugAnimator.evaluateTug(comeback, 3330L, false);
        assertTrue(windup2d.hammerAngleDeg() > 30f, "2D windup should be positive (back-right)");
        assertTrue(impact2d.hammerAngleDeg() < -10f, "2D impact should be negative (left-down onto anvil)");

        // Verify >5 strikes with short tugPositions array never throws ArrayIndexOutOfBoundsException
        ForgeSequence eightStrikes =
                new ForgeSequence(
                        2L,
                        ForgeSnapshot.OUTCOME_SUCCESS,
                        ForgeSnapshot.DRAMA_STEADY,
                        5000,
                        new int[] {300, 700, 1100, 1500, 1900, 2300, 2700, 3100},
                        new int[] {50, 60},
                        "minecraft:netherite_sword",
                        "剣",
                        "minecraft:dirt",
                        "土",
                        "成功",
                        "ok",
                        false,
                        "",
                        0,
                        0,
                        0);
        TugFrame eightMid = ForgeTugAnimator.evaluateTug(eightStrikes, 2500L, false);
        TugFrame eightEnd = ForgeTugAnimator.evaluateTug(eightStrikes, 5000L, false);
        assertEquals(100f, eightEnd.tugValue(), 0.01f);
        assertTrue(eightMid.tugValue() >= 0f && eightMid.tugValue() <= 100f);
    }
}
