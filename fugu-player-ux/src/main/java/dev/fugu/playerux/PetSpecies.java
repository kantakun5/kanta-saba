package dev.fugu.playerux;

import org.bukkit.entity.EntityType;

/** Which mobs can wear pet gear, and which of those fight or show a weapon. */
public final class PetSpecies {
    private PetSpecies() {}

    public static boolean isHorseFamily(EntityType type) {
        if (type == null) {
            return false;
        }
        return switch (type) {
            case HORSE, DONKEY, MULE, LLAMA, TRADER_LLAMA, CAMEL, CAMEL_HUSK, SKELETON_HORSE, ZOMBIE_HORSE,
                    NAUTILUS, ZOMBIE_NAUTILUS ->
                    true;
            default -> false;
        };
    }

    /** Tameable animals other than the horse family, plus foxes (trusted, not {@code Tameable}). */
    public static boolean canHaveGear(EntityType type, boolean tameable) {
        if (type == null || isHorseFamily(type)) {
            return false;
        }
        if (type == EntityType.FOX) {
            return true;
        }
        return tameable;
    }

    /** Wolf, fox, and cat may be given a weapon. Other species are refused. */
    public static boolean canHoldWeapon(EntityType type) {
        return type == EntityType.WOLF || type == EntityType.FOX || type == EntityType.CAT;
    }

    /** Same three species. A weapon already stored on anyone else adds nothing. */
    public static boolean weaponBonusApplies(EntityType type) {
        return canHoldWeapon(type);
    }

    /** Foxes render the main-hand item in their mouth. Wolves do not. */
    public static boolean showsWeaponInMouth(EntityType type) {
        return type == EntityType.FOX;
    }
}
