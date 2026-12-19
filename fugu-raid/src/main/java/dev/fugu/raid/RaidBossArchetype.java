package dev.fugu.raid;

import dev.fugu.api.combat.BossElement;
import dev.fugu.api.combat.BossWeaknessCatalog;
import java.util.List;
import java.util.Objects;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;

/** Tier boss definitions for Fugu Raid Reborn (Wave 2A + B-190 BetterModel contract). */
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
            false,
            "raid_iron_warden",
            1.35f,
            "attack"),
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
            true,
            "raid_arch_lich",
            1.25f,
            "cast"),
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
            false,
            "raid_forge_titan",
            1.50f,
            "slam"),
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
            false,
            "raid_void_sovereign",
            1.45f,
            "blink_slash");

    public static final String CLIP_ATTACK = "attack";
    public static final String CLIP_SLAM = "slam";
    public static final String CLIP_CAST = "cast";
    public static final String CLIP_SUMMON = "summon";
    public static final String CLIP_OVERHEAT = "overheat";
    public static final String CLIP_BLINK_SLASH = "blink_slash";
    public static final String CLIP_VOID_PULL = "void_pull";
    public static final String CLIP_PHASE2 = "phase2";
    public static final String CLIP_STUN = "stun";
    public static final String CLIP_DEATH = "death";

    private static final List<String> ALL_ABILITY_CLIPS =
            List.of(
                    CLIP_ATTACK,
                    CLIP_SLAM,
                    CLIP_CAST,
                    CLIP_SUMMON,
                    CLIP_OVERHEAT,
                    CLIP_BLINK_SLASH,
                    CLIP_VOID_PULL,
                    CLIP_PHASE2,
                    CLIP_STUN,
                    CLIP_DEATH);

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
    private final String modelId;
    private final float modelScale;
    private final String meleeAttackClip;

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
            boolean preventSunburn,
            String modelId,
            float modelScale,
            String meleeAttackClip) {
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
        this.modelId = Objects.requireNonNull(modelId, "modelId");
        this.modelScale = modelScale;
        this.meleeAttackClip = Objects.requireNonNull(meleeAttackClip, "meleeAttackClip");
    }

    public String id() {
        return name();
    }

    /**
     * B-275 のボス ID（{@link BossWeaknessCatalog}／{@code BossResidueCatalog} と同一）。
     */
    public String bossId() {
        return switch (this) {
            case IRON_WARDEN -> "iron_warden";
            case ARCH_LICH -> "arch_lich";
            case FORGE_TITAN -> "forge_titan";
            case VOID_SOVEREIGN -> "void_sovereign";
        };
    }

    /**
     * B-275 の弱点属性（{@link BossWeaknessCatalog} から引く）。
     * レイド 4 ボスはすべてカタログに登録済みのため通常は非 null。
     */
    public BossElement weakness() {
        return BossWeaknessCatalog.elementForBossId(bossId()).orElse(null);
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

    public String modelId() {
        return modelId;
    }

    public float modelScale() {
        return modelScale;
    }

    public String meleeAttackClip() {
        return meleeAttackClip;
    }

    public static List<String> allAbilityClips() {
        return ALL_ABILITY_CLIPS;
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
