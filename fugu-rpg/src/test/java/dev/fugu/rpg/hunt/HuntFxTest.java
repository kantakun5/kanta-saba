package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.bukkit.Color;
import org.bukkit.Particle;
import org.junit.jupiter.api.Test;

class HuntFxTest {
    @Test
    void paper26FlashNeedsColor() {
        assertEquals(Color.class, Particle.FLASH.getDataType());
    }

    @Test
    void dustNeedsDustOptions() {
        assertEquals(Particle.DustOptions.class, Particle.DUST.getDataType());
    }
}
