package dev.fugu.playerux;

import java.util.Collection;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import org.bukkit.entity.EntityType;

/**
 * Pure-Java B-206 catalog of all 34 friendly pettable animals & rideable mounts (adults and babies).
 *
 * <p>Contracted pets (7 species) continue to use full B-201 bond XP / happy buffs / equipment.
 * Non-pet animals & mounts (27 species) receive wholesome petting animations, sounds, particles,
 * gentle healing, and (for mounts) a 3-minute Speed I happy dash buff with zero economy inflation.
 */
public final class PettableAnimals {
    public static final long ANIMAL_PET_COOLDOWN_MS = 60_000L;
    public static final int MOUNT_HAPPY_SPEED_TICKS = 3_600; // 3 minutes
    public static final double MOUNT_HEAL_HP = 4.0d;
    public static final double ANIMAL_HEAL_HP = 2.0d;

    private static final EnumSet<EntityType> RIDEABLE_MOUNTS =
            EnumSet.of(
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
                    EntityType.NAUTILUS);

    private static final EnumSet<EntityType> WILD_AND_FARM_ANIMALS =
            EnumSet.of(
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
                    EntityType.SHEEP,
                    EntityType.COW,
                    EntityType.MOOSHROOM,
                    EntityType.PIG,
                    EntityType.CHICKEN);

    private static final Set<String> PROTECTED_NPC_TAG_PREFIXES =
            Set.of(
                    "fugu_npc",
                    "fugu_villager",
                    "fugu_boss",
                    "fugu_raid",
                    "fugu_lounge",
                    "fugu_shop",
                    "boss",
                    "fugu_elite",
                    "fugu_dummy",
                    "fugu_combat_training_dummy",
                    "fugu_combat_studio_dummy",
                    "fugu_combat_minion",
                    "fugu_hunt",
                    "fugu_casino",
                    "fugu_auction",
                    "fugu_fishing",
                    "fugu_fish_tank");

    private PettableAnimals() {}

    public static boolean isSupportedAnimal(EntityType type) {
        if (type == null) {
            return false;
        }
        return PetSpecies.isSupportedPet(type)
                || RIDEABLE_MOUNTS.contains(type)
                || WILD_AND_FARM_ANIMALS.contains(type);
    }

    public static boolean isRideableMount(EntityType type) {
        return type != null && RIDEABLE_MOUNTS.contains(type);
    }

    public static boolean isNonPetAnimal(EntityType type) {
        return type != null && (RIDEABLE_MOUNTS.contains(type) || WILD_AND_FARM_ANIMALS.contains(type));
    }

    public static boolean hasProtectedNpcTag(Collection<String> scoreboardTags) {
        if (scoreboardTags == null || scoreboardTags.isEmpty()) {
            return false;
        }
        for (String raw : scoreboardTags) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String lower = raw.trim().toLowerCase(Locale.ROOT);
            if ("fugu_pet_demo".equals(lower)) {
                continue;
            }
            for (String prefix : PROTECTED_NPC_TAG_PREFIXES) {
                if (lower.equals(prefix) || lower.startsWith(prefix + "_") || lower.startsWith(prefix + ":")) {
                    return true;
                }
            }
        }
        return false;
    }

    public static double maxPetDistanceSquared(double bbWidth, double bbHeight) {
        if (bbWidth >= 2.0d || bbHeight >= 2.4d) {
            return 64.0d; // 8m reach for large mounts like Happy Ghast, Camel, Sniffer
        }
        return 36.0d; // 6m standard reach
    }

    public static String displayName(EntityType type) {
        if (type == null) {
            return "どうぶつ";
        }
        if (PetSpecies.isSupportedPet(type)) {
            return PetSpecies.speciesDisplayName(type);
        }
        return switch (type) {
            case HORSE -> "馬";
            case DONKEY -> "ロバ";
            case MULE -> "ラバ";
            case SKELETON_HORSE -> "スケルトンホース";
            case ZOMBIE_HORSE -> "ゾンビホース";
            case CAMEL -> "ラクダ";
            case LLAMA -> "ラマ";
            case TRADER_LLAMA -> "行商人のラマ";
            case STRIDER -> "ストライダー";
            case HAPPY_GHAST -> "ハッピーガスト";
            case PANDA -> "パンダ";
            case RABBIT -> "ウサギ";
            case BEE -> "ハチ";
            case DOLPHIN -> "イルカ";
            case ARMADILLO -> "アルマジロ";
            case GOAT -> "ヤギ";
            case FROG -> "カエル";
            case SNIFFER -> "スニッファー";
            case TURTLE -> "カメ";
            case POLAR_BEAR -> "シロクマ";
            case OCELOT -> "ヤマネコ";
            case NAUTILUS -> "オウムガイ";
            case SHEEP -> "ヒツジ";
            case COW -> "ウシ";
            case MOOSHROOM -> "ムーシュルーム";
            case PIG -> "ブタ";
            case CHICKEN -> "ニワトリ";
            default -> type.name();
        };
    }
}
