package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.enchant.EnchantTooltipPlanner.LinePatch;
import dev.fugu.companion.client.enchant.EnchantTooltipPlanner.Plan;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class EnchantTooltipHandlerTest {
    @Test
    void rejectsSyntheticLevelTranslationKey() {
        assertNull(EnchantTooltipHandler.extractKeyFromTranslationKey("enchantment.level.255"));
        assertNull(EnchantTooltipHandler.extractKeyFromTranslationKey("enchantment.level.2048"));
        assertNull(EnchantTooltipHandler.extractKeyFromTranslationKey("enchantment.level"));
        assertNull(EnchantTooltipHandler.extractKeyFromTranslationKey("item.minecraft.diamond_sword"));
        assertNull(EnchantTooltipHandler.extractKeyFromTranslationKey(null));

        assertEquals(
                "sharpness",
                EnchantTooltipHandler.extractKeyFromTranslationKey(
                        "enchantment.minecraft.sharpness"));
        assertEquals(
                "custom:frost_bite",
                EnchantTooltipHandler.extractKeyFromTranslationKey(
                        "enchantment.custom.frost_bite"));
    }

    @Test
    void filtersHiddenComponentKeysOutOfPdcAndLegacyBeforePlanning() {
        Plan storedHidden =
                EnchantTooltipHandler.planForTooltip(
                        Map.of("sharpness", 255),
                        Map.of("unbreaking", 255, "fortune", 255),
                        true,
                        false,
                        false,
                        Map.of(
                                "fugu:enchant_true_sharpness", 2048,
                                "fugu:enchant_true_unbreaking", 512,
                                "fugu:enchant_true_level", 1000),
                        Map.of("fugu:enchant_true_key", "minecraft:fortune"),
                        false);
        assertFalse(storedHidden.isEmpty());
        LinePatch sharp = storedHidden.replacements().get("sharpness");
        assertNotNull(sharp);
        assertEquals(2048, sharp.trueLevel());
        assertTrue(storedHidden.extras().isEmpty());

        Plan appliedHidden =
                EnchantTooltipHandler.planForTooltip(
                        Map.of("sharpness", 255),
                        Map.of("unbreaking", 255),
                        false,
                        true,
                        true,
                        Map.of(
                                "fugu:enchant_true_sharpness", 2048,
                                "fugu:enchant_true_unbreaking", 512),
                        Map.of(),
                        false);
        assertFalse(appliedHidden.isEmpty());
        LinePatch unbreaking = appliedHidden.replacements().get("unbreaking");
        assertNotNull(unbreaking);
        assertEquals(512, unbreaking.trueLevel());
        assertTrue(appliedHidden.extras().isEmpty());
    }

    @Test
    void keepsKeysPresentInVisibleComponentEvenWhenAlsoInHiddenComponent() {
        Plan overlap =
                EnchantTooltipHandler.planForTooltip(
                        Map.of("minecraft:sharpness", 5),
                        Map.of("minecraft:sharpness", 255, "minecraft:unbreaking", 255),
                        true,
                        false,
                        false,
                        Map.of(
                                "fugu:enchant_true_sharpness", 2048,
                                "fugu:enchant_true_unbreaking", 512),
                        Map.of(),
                        false);
        assertEquals(Set.of("sharpness"), overlap.replacements().keySet());
        assertEquals(2048, overlap.replacements().get("sharpness").trueLevel());
        assertTrue(overlap.extras().isEmpty());
    }
}
