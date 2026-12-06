package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.ArrayList;
import org.junit.jupiter.api.Test;

final class LootingEnchantListenerTest {
    @Test
    void nullIsNotMultipliable() {
        assertFalse(LootingEnchantListener.lootingMultipliable(null));
    }

    @Test
    void rollExtrasUsesFiftyPercent() {
        assertEquals(0, LootingEnchantListener.rollExtras(0, () -> 0.0));
        assertEquals(4, LootingEnchantListener.rollExtras(4, () -> 0.0));
        assertEquals(0, LootingEnchantListener.rollExtras(8, () -> 0.50));
        assertEquals(8, LootingEnchantListener.rollExtras(8, () -> 0.49));
        assertEquals(128, LootingEnchantListener.rollExtras(128, () -> 0.0));
    }

    @Test
    void applyExtrasBeyondStackNoopsOnNull() {
        assertDoesNotThrow(
                () -> LootingEnchantListener.applyExtrasBeyondStack(null, 10, new ArrayList<>()));
    }
}
