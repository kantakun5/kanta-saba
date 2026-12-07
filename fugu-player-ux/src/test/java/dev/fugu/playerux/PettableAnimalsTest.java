package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.bukkit.entity.EntityType;
import org.junit.jupiter.api.Test;

class PettableAnimalsTest {
    @Test
    void all34FriendlySpeciesSupportedAndHostilesRejected() {
        List<EntityType> expectedSupported =
                List.of(
                        EntityType.WOLF,
                        EntityType.CAT,
                        EntityType.FOX,
                        EntityType.PARROT,
                        EntityType.ALLAY,
                        EntityType.AXOLOTL,
                        EntityType.TROPICAL_FISH,
                        EntityType.HORSE,
                        EntityType.DONKEY,
                        EntityType.MULE,
                        EntityType.SKELETON_HORSE,
                        EntityType.ZOMBIE_HORSE,
                        EntityType.CAMEL,
                        EntityType.LLAMA,
                        EntityType.TRADER_LLAMA,
                        EntityType.STRIDER,
                        EntityType.HAPPY_GHAST,
                        EntityType.PANDA,
                        EntityType.RABBIT,
                        EntityType.BEE,
                        EntityType.DOLPHIN,
                        EntityType.ARMADILLO,
                        EntityType.GOAT,
                        EntityType.FROG,
                        EntityType.SNIFFER,
                        EntityType.TURTLE,
                        EntityType.POLAR_BEAR,
                        EntityType.OCELOT,
                        EntityType.NAUTILUS,
                        EntityType.SHEEP,
                        EntityType.COW,
                        EntityType.MOOSHROOM,
                        EntityType.PIG,
                        EntityType.CHICKEN);
        assertEquals(34, expectedSupported.size());
        for (EntityType type : expectedSupported) {
            assertTrue(PettableAnimals.isSupportedAnimal(type), "Expected supported: " + type);
            assertFalse(PettableAnimals.displayName(type).isBlank(), "Blank Japanese name for " + type);
        }

        for (EntityType rejected :
                List.of(
                        EntityType.ZOMBIE,
                        EntityType.SKELETON,
                        EntityType.CREEPER,
                        EntityType.VILLAGER,
                        EntityType.WANDERING_TRADER,
                        EntityType.ARMOR_STAND,
                        EntityType.WARDEN,
                        EntityType.ENDER_DRAGON,
                        EntityType.PIGLIN,
                        EntityType.CAMEL_HUSK,
                        EntityType.IRON_GOLEM)) {
            assertFalse(PettableAnimals.isSupportedAnimal(rejected), "Should reject: " + rejected);
        }
        assertFalse(PettableAnimals.isSupportedAnimal(null));
    }

    @Test
    void rideableMountsAndNonPetClassification() {
        assertTrue(PettableAnimals.isRideableMount(EntityType.HORSE));
        assertTrue(PettableAnimals.isRideableMount(EntityType.DONKEY));
        assertTrue(PettableAnimals.isRideableMount(EntityType.MULE));
        assertTrue(PettableAnimals.isRideableMount(EntityType.CAMEL));
        assertTrue(PettableAnimals.isRideableMount(EntityType.LLAMA));
        assertTrue(PettableAnimals.isRideableMount(EntityType.STRIDER));
        assertTrue(PettableAnimals.isRideableMount(EntityType.HAPPY_GHAST));
        assertTrue(PettableAnimals.isRideableMount(EntityType.NAUTILUS));
        assertFalse(PettableAnimals.isRideableMount(EntityType.WOLF));
        assertFalse(PettableAnimals.isRideableMount(EntityType.PANDA));
        assertFalse(PettableAnimals.isRideableMount(EntityType.RABBIT));

        assertTrue(PettableAnimals.isNonPetAnimal(EntityType.HORSE));
        assertTrue(PettableAnimals.isNonPetAnimal(EntityType.PANDA));
        assertFalse(PettableAnimals.isNonPetAnimal(EntityType.WOLF));
    }

    @Test
    void protectedNpcTagsBlockedWhileDemoTagAllowed() {
        assertTrue(PettableAnimals.hasProtectedNpcTag(List.of("fugu_npc")));
        assertTrue(PettableAnimals.hasProtectedNpcTag(List.of("fugu_villager_trader")));
        assertTrue(PettableAnimals.hasProtectedNpcTag(List.of("fugu_boss:ignis")));
        assertTrue(PettableAnimals.hasProtectedNpcTag(List.of("fugu_combat_training_dummy")));
        assertTrue(PettableAnimals.hasProtectedNpcTag(List.of("fugu_lounge_table")));
        assertTrue(PettableAnimals.hasProtectedNpcTag(List.of("boss")));
        assertTrue(PettableAnimals.hasProtectedNpcTag(List.of("fugu_elite")));
        assertTrue(PettableAnimals.hasProtectedNpcTag(List.of("fugu_fishing_display")));
        assertTrue(PettableAnimals.hasProtectedNpcTag(List.of("fugu_combat_studio_dummy")));
        assertTrue(PettableAnimals.hasProtectedNpcTag(List.of("fugu_combat_minion")));
        assertFalse(PettableAnimals.hasProtectedNpcTag(List.of("fugu_pet_demo")));
        assertFalse(PettableAnimals.hasProtectedNpcTag(List.of("custom_farm_animal")));
        assertFalse(PettableAnimals.hasProtectedNpcTag(List.of()));
    }

    @Test
    void largeMountReachScalesCleanly() {
        assertEquals(36.0d, PettableAnimals.maxPetDistanceSquared(0.6d, 0.85d));
        assertEquals(36.0d, PettableAnimals.maxPetDistanceSquared(1.39d, 1.6d));
        assertEquals(64.0d, PettableAnimals.maxPetDistanceSquared(4.0d, 4.0d));
        assertEquals(64.0d, PettableAnimals.maxPetDistanceSquared(1.7d, 2.5d));
    }
}
