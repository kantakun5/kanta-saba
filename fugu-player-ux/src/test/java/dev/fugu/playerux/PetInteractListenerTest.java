package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PetInteractListenerTest {
    @Test
    void horseFamilyExcluded() {
        assertTrue(PetInteractListener.isHorseFamily(org.bukkit.entity.EntityType.HORSE));
        assertTrue(PetInteractListener.isHorseFamily(org.bukkit.entity.EntityType.CAMEL));
        assertFalse(PetInteractListener.isHorseFamily(org.bukkit.entity.EntityType.WOLF));
        assertFalse(PetInteractListener.isHorseFamily(org.bukkit.entity.EntityType.CAT));
    }
}
