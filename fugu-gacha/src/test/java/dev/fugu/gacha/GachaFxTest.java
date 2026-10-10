package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class GachaFxTest {
    @Test
    void epicOrAboveThreshold() {
        assertFalse(GachaFx.isEpicOrAbove(GachaTicketItems.Rarity.RARE));
        assertTrue(GachaFx.isEpicOrAbove(GachaTicketItems.Rarity.EPIC));
        assertTrue(GachaFx.isEpicOrAbove(GachaTicketItems.Rarity.MORIMORI));
    }
}
