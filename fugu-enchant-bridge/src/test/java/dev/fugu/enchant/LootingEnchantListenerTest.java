package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * Killer pre-gate arithmetic retained from the legacy listener. Drop/XP generation itself now
 * lives in {@code LootingNativeLootPolicyTest} (B-248 / B222-D014): the listener appends only
 * policy-generated native items and never clones {@code event.getDrops()}.
 */
final class LootingEnchantListenerTest {
    @Test
    void bridgePowerSubtractsOnlyVanillaWeapon() {
        assertEquals(2048, LootingEnchantListener.bridgeLootingPower(2048, 255, false));
        assertEquals(1793, LootingEnchantListener.bridgeLootingPower(2048, 255, true));
        assertEquals(0, LootingEnchantListener.bridgeLootingPower(5, 5, true));
        assertEquals(0, LootingEnchantListener.bridgeLootingPower(-3, 255, true));
        assertEquals(100, LootingEnchantListener.bridgeLootingPower(100, 0, true));
    }
}
