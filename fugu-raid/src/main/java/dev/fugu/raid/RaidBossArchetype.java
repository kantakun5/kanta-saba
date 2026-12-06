package dev.fugu.raid;

import java.util.Objects;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;

/** Tier boss definitions for Fugu Raid Reborn (Wave 2A). */
public enum RaidBossArchetype {
    IRON_WARDEN(
            RaidTier.TIER_1,
            EntityType.PIGLIN_BRUTE,
            RaidTier.TIER_1.bossName(),
            Material.NETHERITE_HELMET,
            Material.DIAMOND_CHESTPLATE,
            Material.DIAMOND_LEGGINGS,
            Material.DIAMOND_BOOTS,
            Material.NETHERITE_AXE,
            true,
            false),
    ARCH_LICH(
            RaidTier.TIER_2,
            EntityType.STRAY,
            RaidTier.TIER_2.bossName(),
            Material.DIAMOND_HELMET,
            Material.GOLDEN_CHESTPLATE,
            Material.GOLDEN_LEGGINGS,
            Material.DIAMOND_BOOTS,
            Material.BLAZE_ROD,
            false,
            true),
    FORGE_TITAN(
            RaidTier.TIER_3,
            EntityType.WITHER_SKELETON,
            RaidTier.TIER_3.bossName(),
            Material.NETHERITE_HELMET,
            Material.NETHERITE_CHESTPLATE,
            Material.NETHERITE_LEGGINGS,
            Material.NETHERITE_BOOTS,
            Material.NETHERITE_AXE,
            false,
            false),
    VOID_SOVEREIGN(
            RaidTier.TIER_4,
            EntityType.WITHER_SKELETON,
            RaidTier.TIER_4.bossName(),
            Material.NETHERITE_HELMET,
            Material.NETHERITE_CHESTPLATE,
            Material.NETHERITE_LEGGINGS,
            Material.NETHERITE_BOOTS,
            Material.NETHERITE_SWORD,
            false,
            false);

    private final RaidTier tier;
    private final EntityType entityType;
    private final String displayName;
    private final Material helmet;
    private final Material chestplate;
    private final Material leggings;
    private final Material boots;
    private final Material mainHand;
    private final boolean immuneToZombification;
    private final boolean preventSunburn;

    RaidBossArchetype(
            RaidTier tier,
            EntityType entityType,
            String displayName,
            Material helmet,
            Material chestplate,
            Material leggings,
            Material boots,
            Material mainHand,
            boolean immuneToZombification,
            boolean preventSunburn) {
        this.tier = Objects.requireNonNull(tier, "tier");
        this.entityType = Objects.requireNonNull(entityType, "entityType");
        this.displayName = Objects.requireNonNull(displayName, "displayName");
        this.helmet = helmet;
        this.chestplate = chestplate;
        this.leggings = leggings;
        this.boots = boots;
        this.mainHand = mainHand;
        this.immuneToZombification = immuneToZombification;
        this.preventSunburn = preventSunburn;
    }

    public String id() {
        return name();
    }

    public RaidTier tier() {
        return tier;
    }

    public EntityType entityType() {
        return entityType;
    }

    public String displayName() {
        return displayName;
    }

    public Material helmet() {
        return helmet;
    }

    public Material chestplate() {
        return chestplate;
    }

    public Material leggings() {
        return leggings;
    }

    public Material boots() {
        return boots;
    }

    public Material mainHand() {
        return mainHand;
    }

    public boolean immuneToZombification() {
        return immuneToZombification;
    }

    public boolean preventSunburn() {
        return preventSunburn;
    }

    public static RaidBossArchetype forTier(RaidTier tier) {
        if (tier == null) {
            return IRON_WARDEN;
        }
        return switch (tier) {
            case TIER_1 -> IRON_WARDEN;
            case TIER_2 -> ARCH_LICH;
            case TIER_3 -> FORGE_TITAN;
            case TIER_4 -> VOID_SOVEREIGN;
        };
    }

    public static RaidBossArchetype fromId(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        for (RaidBossArchetype archetype : values()) {
            if (archetype.name().equals(id)) {
                return archetype;
            }
        }
        return null;
    }
}
