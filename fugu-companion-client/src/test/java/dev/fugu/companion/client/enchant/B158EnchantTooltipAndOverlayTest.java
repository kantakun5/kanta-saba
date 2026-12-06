package dev.fugu.companion.client.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.InventoryOverlayLayout;
import dev.fugu.companion.client.InventoryOverlayLayout.Input;
import dev.fugu.companion.client.InventoryOverlayLayout.Plan;
import dev.fugu.companion.client.InventoryOverlayLayout.RunePlacement;
import dev.fugu.companion.client.InventoryOverlayLayout.TopBarButtons;
import dev.fugu.companion.client.enchant.EnchantTooltipPlanner.LinePatch;
import dev.fugu.companion.client.shop.ShopProtocolCodec;
import dev.fugu.companion.client.shop.ShopSnapshot;
import dev.fugu.companion.client.shop.ShopSnapshot.DeliveryCard;
import dev.fugu.companion.client.shop.ShopSnapshot.SellEntry;
import dev.fugu.companion.protocol.NoticeS2C;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.function.ToIntFunction;
import org.junit.jupiter.api.Test;

final class B158EnchantTooltipAndOverlayTest {
    @Test
    void rewritesUnstampedAbove255AndSupportsPrefixedAndUnprefixedPdcKeys() {
        EnchantTooltipPlanner.Plan plan =
                EnchantTooltipPlanner.plan(
                        Map.of("minecraft:sharpness", 255, "efficiency", 255, "unbreaking", 3),
                        Map.of(
                                "fugu:enchant_true_sharpness", 2048,
                                "enchant_true_efficiency", 512,
                                "fugu:enchant_true_unbreaking", 3),
                        Map.of(),
                        false,
                        true);

        assertFalse(plan.isEmpty());
        assertEquals(2, plan.replacements().size());
        LinePatch sharp = plan.replacements().get("sharpness");
        assertNotNull(sharp);
        assertEquals(2048, sharp.trueLevel());
        assertEquals("ダメージ増加", sharp.displayNameJa());
        assertFalse(sharp.curse());

        LinePatch eff = plan.replacements().get("efficiency");
        assertNotNull(eff);
        assertEquals(512, eff.trueLevel());
        assertEquals("効率強化", eff.displayNameJa());
        assertFalse(eff.curse());
        assertTrue(plan.extras().isEmpty());
    }

    @Test
    void handlesEnchantedBookStoredEnchantsAndCurseFlag() {
        EnchantTooltipPlanner.Plan plan =
                EnchantTooltipPlanner.plan(
                        Map.of("minecraft:lunge", 255, "minecraft:binding_curse", 1),
                        Map.of(
                                "fugu:enchant_true_lunge", 1024,
                                "fugu:enchant_true_vanishing_curse", 1),
                        Map.of(),
                        false,
                        true);

        LinePatch lunge = plan.replacements().get("lunge");
        assertNotNull(lunge);
        assertEquals(1024, lunge.trueLevel());
        assertEquals("突進", lunge.displayNameJa());
        assertFalse(lunge.curse());

        assertEquals(1, plan.extras().size());
        LinePatch curseExtra = plan.extras().get(0);
        assertEquals("vanishing_curse", curseExtra.enchantKey());
        assertEquals(1, curseExtra.trueLevel());
        assertEquals("消滅の呪い", curseExtra.displayNameJa());
        assertTrue(curseExtra.curse());
    }

    @Test
    void returnsEmptyPlanWhenBridgeLorePresentOrEnchantsHiddenOrNoPdc() {
        EnchantTooltipPlanner.Plan bridgeLorePlan =
                EnchantTooltipPlanner.plan(
                        Map.of("sharpness", 255),
                        Map.of("fugu:enchant_true_sharpness", 2048),
                        Map.of(),
                        true,
                        true);
        assertTrue(bridgeLorePlan.isEmpty());

        EnchantTooltipPlanner.Plan hiddenPlan =
                EnchantTooltipPlanner.plan(
                        Map.of("sharpness", 255),
                        Map.of("fugu:enchant_true_sharpness", 2048),
                        Map.of(),
                        false,
                        false);
        assertTrue(hiddenPlan.isEmpty());

        EnchantTooltipPlanner.Plan vanillaPlan =
                EnchantTooltipPlanner.plan(
                        Map.of("sharpness", 5),
                        Map.of(),
                        Map.of(),
                        false,
                        true);
        assertTrue(vanillaPlan.isEmpty());
    }

    @Test
    void addsPdcOnlyExtraLineAndSupportsLegacyTruePair() {
        EnchantTooltipPlanner.Plan plan =
                EnchantTooltipPlanner.plan(
                        Map.of(),
                        Map.of(
                                "fugu:enchant_true_level", 1500,
                                "fugu:enchant_true_binding_curse", 1),
                        Map.of("fugu:enchant_true_key", "minecraft:fortune"),
                        false,
                        true);

        assertTrue(plan.replacements().isEmpty());
        assertEquals(2, plan.extras().size());
        assertTrue(plan.extras().stream().anyMatch(p -> "fortune".equals(p.enchantKey()) && p.trueLevel() == 1500 && !p.curse()));
        assertTrue(plan.extras().stream().anyMatch(p -> "binding_curse".equals(p.enchantKey()) && p.trueLevel() == 1 && p.curse()));
    }

    @Test
    void sellEntry10ArgAnd12ArgRoundTripAndBackwardsCompatDecode() {
        SellEntry legacy =
                new SellEntry(0, "鉄の剣", "IRON_SWORD", 1, 100L, 100L, 0L, false, true, "");
        assertEquals(List.of(), legacy.enchantSummary());
        assertFalse(legacy.cursed());

        SellEntry cursedGear =
                new SellEntry(
                        4,
                        "ネザライトの剣",
                        "NETHERITE_SWORD",
                        1,
                        25_000L,
                        10_000L,
                        15_000L,
                        false,
                        true,
                        "",
                        List.of("ダメージ増加 Lv2048", "束縛の呪い Lv1"),
                        true);

        ShopSnapshot snap =
                new ShopSnapshot(
                        true,
                        "SELL",
                        "weapons",
                        "鍛冶屋",
                        "武器",
                        "weapons",
                        1,
                        "常連",
                        10,
                        50,
                        0,
                        0,
                        50,
                        0,
                        4,
                        false,
                        false,
                        "NEUTRAL",
                        "",
                        1000L,
                        2,
                        "",
                        0,
                        1,
                        "",
                        List.of(),
                        List.of(),
                        List.of(legacy, cursedGear),
                        DeliveryCard.EMPTY,
                        List.of());

        byte[] wire = ShopProtocolCodec.encodeSnapshotS2C(snap);
        ShopSnapshot decoded = ShopProtocolCodec.decodeSnapshotS2C(wire);
        assertEquals(snap, decoded);
        assertEquals(List.of(), decoded.sellItems().get(0).enchantSummary());
        assertFalse(decoded.sellItems().get(0).cursed());
        assertEquals(List.of("ダメージ増加 Lv2048", "束縛の呪い Lv1"), decoded.sellItems().get(1).enchantSummary());
        assertTrue(decoded.sellItems().get(1).cursed());

        // Old wire payload missing enchantSummary and cursed fields
        String oldJson =
                "{\"open\":true,\"view\":\"SELL\",\"sellItems\":[{\"playerSlot\":2,\"displayName\":\"革\",\"material\":\"LEATHER\",\"count\":1,\"unitSellMinor\":10,\"baseMinor\":10,\"enchantBonusMinor\":0,\"gachaPrize\":false,\"sellable\":true,\"rejectReason\":\"\"}]}";
        byte[] oldJsonBytes = oldJson.getBytes(StandardCharsets.UTF_8);
        byte[] oldWire = new byte[5 + oldJsonBytes.length];
        oldWire[0] = 'F';
        oldWire[1] = 'S';
        oldWire[2] = 'H';
        oldWire[3] = '1';
        oldWire[4] = 1;
        System.arraycopy(oldJsonBytes, 0, oldWire, 5, oldJsonBytes.length);
        ShopSnapshot oldDecoded = ShopProtocolCodec.decodeSnapshotS2C(oldWire);
        assertEquals(1, oldDecoded.sellItems().size());
        assertEquals(List.of(), oldDecoded.sellItems().get(0).enchantSummary());
        assertFalse(oldDecoded.sellItems().get(0).cursed());
    }

    @Test
    void pinsCurseLinesBeforeClippingAndFormatsNarrowOverflowNotice() {
        List<String> lines =
                List.of(
                        "— 防御 —",
                        "防護  合計Lv2048  軽減80%*",
                        "— 攻撃 —",
                        "ダメージ増加  合計Lv2048  +10240",
                        "突進  合計Lv2048  突進5.00*",
                        "— 呪い —",
                        "束縛の呪い  Lv1  外れない",
                        "消滅の呪い  Lv1  死亡時消滅");

        // Room for 6 rows (10px pad + 6 * 9 = 64px) -> 5 kept + 1 overflow notice
        ToIntFunction<String> px6 = s -> s.length() * 6;
        List<String> fitted =
                InventoryOverlayLayout.fitEnchantLines(
                        lines, 64, 9, 1.0f, InventoryOverlayLayout.ENCHANT_PAD_Y, 48, px6);
        assertEquals(6, fitted.size());
        assertTrue(fitted.contains("— 呪い —"));
        assertTrue(fitted.contains("束縛の呪い  Lv1  外れない"));
        assertTrue(fitted.contains("消滅の呪い  Lv1  死亡時消滅"));
        // "...他 3 行" = 8 chars * 6 = 48 (fits); test tighter maxWidth=30 where full > 30
        String narrowNotice = InventoryOverlayLayout.formatOverflowNotice(12, 30, px6);
        assertEquals("…+12", narrowNotice);
        assertTrue(px6.applyAsInt(narrowNotice) <= 30);

        String tightNotice = InventoryOverlayLayout.formatOverflowNotice(123, 18, px6);
        assertTrue(px6.applyAsInt(tightNotice) <= 18);

        List<String> prioritized = InventoryOverlayLayout.prioritizeCurseLines(lines);
        assertEquals("— 呪い —", prioritized.get(0));
        assertEquals("束縛の呪い  Lv1  外れない", prioritized.get(1));
        assertEquals("消滅の呪い  Lv1  死亡時消滅", prioritized.get(2));
    }

    @Test
    void leftStackReservesRuneHeightAndCreativeFallbackAvoidsEnchantTop() {
        int sw = 640;
        int sh = 360;
        int invLeft = (sw - 176) / 2;
        Plan plan =
                InventoryOverlayLayout.solve(
                        new Input(
                                sw,
                                sh,
                                invLeft,
                                invLeft + 176,
                                (sh - 166) / 2,
                                166,
                                false,
                                4,
                                true,
                                310,
                                true,
                                127,
                                127,
                                InventoryOverlayLayout.RUNE_PAD_Y,
                                9));
        assertEquals(RunePlacement.LEFT_STACK, plan.runePlacement());
        assertTrue(
                InventoryOverlayLayout.maxLinesForHeight(
                                plan.runeAvailHeightPx(), InventoryOverlayLayout.RUNE_PAD_Y, 9)
                        >= 3);
        assertTrue(
                plan.enchantY() + plan.enchantMaxHeightPx() + InventoryOverlayLayout.STACK_GAP
                        <= plan.runeY());

        // Creative fallback when right side has no room and left side does:
        TopBarButtons creativeLeftFallback =
                InventoryOverlayLayout.solveTopBarButtons(340, 220, 120, 40, 195, true);
        assertTrue(creativeLeftFallback.toggleX() + creativeLeftFallback.toggleW() <= 120);
        assertTrue(creativeLeftFallback.toggleY() >= 220 - 36);
    }

    @Test
    void companionHudClearEquipPanelResetsStaleLines() {
        CompanionHudState state = CompanionHudState.get();
        state.reset();
        state.onNoticeBytes(NoticeS2C.plain("equip_enchants", "— 攻撃 —\nダメージ増加  Lv2048").encode());
        assertFalse(state.equipPanelLines().isEmpty());
        state.clearEquipPanel();
        assertTrue(state.equipPanelLines().isEmpty());
    }
}
