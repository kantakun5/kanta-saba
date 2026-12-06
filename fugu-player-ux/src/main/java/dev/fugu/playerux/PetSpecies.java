package dev.fugu.playerux;

import org.bukkit.Material;
import org.bukkit.entity.EntityType;

/** Which mobs can wear pet gear, contract-tame, ride as backpack, or hold a weapon. */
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

    /** Tameable animals other than the horse family, plus foxes, allays, axolotls, and tropical fish. */
    public static boolean canHaveGear(EntityType type, boolean tameable) {
        if (type == null || isHorseFamily(type)) {
            return false;
        }
        if (type == EntityType.FOX || isContractPet(type)) {
            return true;
        }
        return tameable;
    }

    /** Wolf, fox, cat, and axolotl may be given a weapon. Parrot and allay are refused. */
    public static boolean canHoldWeapon(EntityType type) {
        return type == EntityType.WOLF
                || type == EntityType.FOX
                || type == EntityType.CAT
                || type == EntityType.AXOLOTL;
    }

    /** Same four species. A weapon already stored on anyone else adds nothing. */
    public static boolean weaponBonusApplies(EntityType type) {
        return canHoldWeapon(type);
    }

    /** Foxes render the main-hand item in their mouth. Wolves use a separate ItemDisplay. */
    public static boolean showsWeaponInMouth(EntityType type) {
        return type == EntityType.FOX;
    }

    /** Contract pets use custom PDC ownership rather than vanilla Tameable. */
    public static boolean isContractPet(EntityType type) {
        return type == EntityType.ALLAY
                || type == EntityType.AXOLOTL
                || type == EntityType.TROPICAL_FISH;
    }

    /** All 7 supported pet species may ride in backpack/aquarium mode (mutually exclusive with Carry). */
    public static boolean isBackpackEligible(EntityType type) {
        return isSupportedPet(type);
    }

    public static boolean isSupportedPet(EntityType type) {
        return type == EntityType.WOLF
                || type == EntityType.CAT
                || type == EntityType.FOX
                || type == EntityType.PARROT
                || type == EntityType.ALLAY
                || type == EntityType.AXOLOTL
                || type == EntityType.TROPICAL_FISH;
    }

    public static String speciesDisplayName(EntityType type) {
        if (type == null) {
            return "不明";
        }
        return switch (type) {
            case WOLF -> "狼";
            case CAT -> "猫";
            case FOX -> "狐";
            case PARROT -> "オウム";
            case ALLAY -> "アレイ";
            case AXOLOTL -> "ウーパールーパー";
            case TROPICAL_FISH -> "熱帯魚";
            default -> type.name();
        };
    }

    public static Material speciesIconMaterial(EntityType type) {
        if (type == null) {
            return Material.NAME_TAG;
        }
        return switch (type) {
            case WOLF -> Material.WOLF_SPAWN_EGG;
            case CAT -> Material.CAT_SPAWN_EGG;
            case FOX -> Material.FOX_SPAWN_EGG;
            case PARROT -> Material.PARROT_SPAWN_EGG;
            case ALLAY -> Material.ALLAY_SPAWN_EGG;
            case AXOLOTL -> Material.AXOLOTL_SPAWN_EGG;
            case TROPICAL_FISH -> Material.TROPICAL_FISH_BUCKET;
            default -> Material.NAME_TAG;
        };
    }

    public static String treatHint(EntityType type) {
        if (type == null) {
            return "好物のおやつ";
        }
        return switch (type) {
            case WOLF -> "骨 / 肉類";
            case CAT -> "生鱈 / 生鮭 / 熱帯魚";
            case FOX -> "スイートベリー / ヒカリベリー";
            case PARROT -> "種類（小麦・スイカ・カボチャ等）";
            case ALLAY -> "アメジストの欠片";
            case AXOLOTL -> "熱帯魚";
            case TROPICAL_FISH -> "コンブ / シーピクルス";
            default -> "好物のおやつ";
        };
    }

    public static boolean isTreatMaterial(EntityType type, Material material) {
        if (type == null || material == null || material.name().endsWith("AIR")) {
            return false;
        }
        return switch (type) {
            case WOLF -> switch (material) {
                case BONE, BEEF, COOKED_BEEF, PORKCHOP, COOKED_PORKCHOP,
                        CHICKEN, COOKED_CHICKEN, MUTTON, COOKED_MUTTON,
                        RABBIT, COOKED_RABBIT, ROTTEN_FLESH -> true;
                default -> false;
            };
            case CAT -> material == Material.COD
                    || material == Material.SALMON
                    || material == Material.TROPICAL_FISH;
            case FOX -> material == Material.SWEET_BERRIES || material == Material.GLOW_BERRIES;
            case PARROT -> material == Material.WHEAT_SEEDS
                    || material == Material.MELON_SEEDS
                    || material == Material.PUMPKIN_SEEDS
                    || material == Material.BEETROOT_SEEDS
                    || material == Material.TORCHFLOWER_SEEDS
                    || material == Material.PITCHER_POD;
            case ALLAY -> material == Material.AMETHYST_SHARD;
            case AXOLOTL -> material == Material.TROPICAL_FISH
                    || material == Material.TROPICAL_FISH_BUCKET;
            case TROPICAL_FISH -> material == Material.KELP
                    || material == Material.DRIED_KELP
                    || material == Material.SEA_PICKLE
                    || material == Material.SEAGRASS;
            default -> false;
        };
    }

    public static boolean isContractTameMaterial(EntityType type, Material material) {
        if (type == null || material == null || material.name().endsWith("AIR")) {
            return false;
        }
        return switch (type) {
            case ALLAY -> material == Material.AMETHYST_SHARD;
            case AXOLOTL -> material == Material.TROPICAL_FISH
                    || material == Material.TROPICAL_FISH_BUCKET;
            case TROPICAL_FISH -> material == Material.SEA_PICKLE
                    || material == Material.KELP
                    || material == Material.DRIED_KELP
                    || material == Material.SEAGRASS
                    || material == Material.NAME_TAG;
            default -> false;
        };
    }
}
