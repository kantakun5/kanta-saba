package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.papermc.paper.persistence.PersistentDataContainerView;
import java.lang.reflect.Proxy;
import java.util.Set;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

class MinionStackRulesTest {
    @Test
    void skipProtectsCustomItemsAndAllowsPlainOrGachaPrizePdc() {
        assertTrue(MinionStackRules.skip(null));
        assertFalse(MinionStackRules.hasProtectedCustomPdc(null));
        assertFalse(MinionStackRules.hasProtectedCustomPdc(pdcWith()));
        assertFalse(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugu:gacha_prize")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugu:bag_instance")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugu:gacha_ticket_rarity")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugupotions:kind")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugucrafting:affix_body")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugucrafting:affix_rarity")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugucombat:skill_id")));
        assertTrue(MinionStackRules.hasProtectedCustomPdc(pdcWith("fugucombat:training_dummy_item")));
    }

    @Test
    void gachaPrizePdcDropsEnchantBonusToZero() {
        assertTrue(MinionStackRules.isGachaPrize(pdcWith("fugu:gacha_prize")));
        assertFalse(MinionStackRules.isGachaPrize(pdcWith("fugu:enchant_true_level")));
        assertFalse(MinionStackRules.isGachaPrize(null));
        assertEquals(0, MinionStackRules.enchantLevelList((ItemStack) null).length);
        assertEquals(0, MinionStackRules.enchantLevels((ItemStack) null));

        MinionPriceMath.ShopRates rates =
                MinionPriceMath.rates(2, 12_000, 8_000, 100L, 45, 2000);
        long baseOnly = MinionPriceMath.unitSellMinor(rates, 100.0d, new int[0]);
        long enchanted = MinionPriceMath.unitSellMinor(rates, 100.0d, new int[] {2048});
        assertEquals(8_000L, baseOnly);
        assertTrue(enchanted > baseOnly);
    }

    private static PersistentDataContainerView pdcWith(String... keys) {
        Set<String> keySet = Set.of(keys);
        return (PersistentDataContainerView)
                Proxy.newProxyInstance(
                        PersistentDataContainerView.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainerView.class},
                        (proxy, method, args) -> {
                            if ("has".equals(method.getName())
                                    && args != null
                                    && args.length >= 1
                                    && args[0] instanceof NamespacedKey nk) {
                                return keySet.contains(nk.asString());
                            }
                            if ("isEmpty".equals(method.getName())) {
                                return keySet.isEmpty();
                            }
                            throw new UnsupportedOperationException(method.getName());
                        });
    }
}
