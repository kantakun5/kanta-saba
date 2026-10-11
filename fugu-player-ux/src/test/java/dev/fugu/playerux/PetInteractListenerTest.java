package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.entity.EntityType;
import org.junit.jupiter.api.Test;

class PetInteractListenerTest {
    @Test
    void horseFamilyExcluded() {
        assertTrue(PetSpecies.isHorseFamily(EntityType.HORSE));
        assertTrue(PetSpecies.isHorseFamily(EntityType.CAMEL));
        assertFalse(PetSpecies.isHorseFamily(EntityType.WOLF));
        assertFalse(PetSpecies.isHorseFamily(EntityType.CAT));
    }
}
