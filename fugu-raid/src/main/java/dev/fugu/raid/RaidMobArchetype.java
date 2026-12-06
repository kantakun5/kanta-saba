package dev.fugu.raid;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;

/**
 * Pure-data definition of all 11 P5 raid mob archetypes from {@code B-130-P5-CATALOG.md} section
 * 5.1.
 */
public enum RaidMobArchetype {
    FACILITY_GUARD_ZOMBIE(
            "警備ゾンビ",
            EntityType.ZOMBIE,
            20.0,
            4.0,
            false,
            Material.CHAINMAIL_HELMET,
            Material.LEATHER_CHESTPLATE,
            null,
            Material.LEATHER_BOOTS,
            Material.IRON_SWORD,
            true,
            true,
            false,
            false),
    FACILITY_MINER_SKELETON(
            "坑道スケルトン",
            EntityType.SKELETON,
            18.0,
            3.0,
            false,
            Material.CHAINMAIL_HELMET,
            null,
            Material.LEATHER_LEGGINGS,
            null,
            Material.BOW,
            false,
            true,
            false,
            false),
    FACILITY_CAVE_SPIDER(
            "施設ケーブスパイダー",
            EntityType.CAVE_SPIDER,
            14.0,
            3.0,
            false,
            null,
            null,
            null,
            null,
            null,
            false,
            false,
            false,
            false),
    ARCHIVE_HUSK(
            "書庫ハスク",
            EntityType.HUSK,
            32.0,
            6.0,
            false,
            Material.IRON_HELMET,
            Material.CHAINMAIL_CHESTPLATE,
            null,
            null,
            Material.IRON_SWORD,
            true,
            false,
            false,
            false),
    ARCHIVE_STRAY(
            "地下墓所ストレイ",
            EntityType.STRAY,
            28.0,
            4.0,
            false,
            Material.CHAINMAIL_HELMET,
            Material.IRON_CHESTPLATE,
            null,
            null,
            Material.BOW,
            false,
            true,
            false,
            false),
    ARCHIVE_PILLAGER(
            "巡回ピリジャー",
            EntityType.PILLAGER,
            30.0,
            5.0,
            false,
            Material.IRON_HELMET,
            null,
            Material.CHAINMAIL_LEGGINGS,
            null,
            Material.CROSSBOW,
            false,
            false,
            false,
            true),
    VAULT_WITHER_SKELETON(
            "金庫ウィザースケルトン",
            EntityType.WITHER_SKELETON,
            50.0,
            9.0,
            false,
            Material.IRON_HELMET,
            Material.NETHERITE_CHESTPLATE,
            null,
            null,
            Material.NETHERITE_SWORD,
            false,
            false,
            false,
            false),
    VAULT_VINDICATOR(
            "溶岩鍛冶ヴィンディケーター",
            EntityType.VINDICATOR,
            46.0,
            10.0,
            false,
            Material.IRON_HELMET,
            Material.DIAMOND_CHESTPLATE,
            null,
            null,
            Material.IRON_AXE,
            false,
            false,
            false,
            true),
    VAULT_PIGLIN_BRUTE(
            "深層ピグリンブルート",
            EntityType.PIGLIN_BRUTE,
            60.0,
            11.0,
            false,
            Material.GOLDEN_HELMET,
            Material.NETHERITE_CHESTPLATE,
            null,
            null,
            Material.GOLDEN_AXE,
            false,
            false,
            true,
            false),
    ELITE_VAULT_KNIGHT(
            "金庫守護騎士",
            EntityType.WITHER_SKELETON,
            100.0,
            14.0,
            true,
            Material.NETHERITE_HELMET,
            Material.NETHERITE_CHESTPLATE,
            Material.NETHERITE_LEGGINGS,
            Material.NETHERITE_BOOTS,
            Material.NETHERITE_SWORD,
            false,
            false,
            false,
            false),
    ELITE_FORGE_CHAMPION(
            "炉心巨兵チャンピオン",
            EntityType.PIGLIN_BRUTE,
            120.0,
            16.0,
            true,
            Material.NETHERITE_HELMET,
            Material.NETHERITE_CHESTPLATE,
            Material.NETHERITE_LEGGINGS,
            Material.NETHERITE_BOOTS,
            Material.NETHERITE_AXE,
            false,
            false,
            true,
            false),
    ABYSS_VOID_STALKER(
            "深淵ヴォイドストーカー",
            EntityType.WITHER_SKELETON,
            54.0,
            11.0,
            false,
            Material.NETHERITE_HELMET,
            Material.NETHERITE_CHESTPLATE,
            null,
            null,
            Material.NETHERITE_SWORD,
            false,
            false,
            false,
            false),
    ABYSS_SHARD_ARCHER(
            "深淵水晶アーチャー",
            EntityType.STRAY,
            44.0,
            9.0,
            false,
            Material.NETHERITE_HELMET,
            Material.DIAMOND_CHESTPLATE,
            null,
            null,
            Material.BOW,
            false,
            true,
            false,
            false),
    ABYSS_RIFT_ZEALOT(
            "虚空裂目狂信者",
            EntityType.VINDICATOR,
            52.0,
            12.0,
            false,
            Material.NETHERITE_HELMET,
            Material.NETHERITE_CHESTPLATE,
            null,
            null,
            Material.NETHERITE_AXE,
            false,
            false,
            false,
            true),
    ELITE_ABYSS_REAPER(
            "深淵刈取騎士",
            EntityType.WITHER_SKELETON,
            115.0,
            16.0,
            true,
            Material.NETHERITE_HELMET,
            Material.NETHERITE_CHESTPLATE,
            Material.NETHERITE_LEGGINGS,
            Material.NETHERITE_BOOTS,
            Material.NETHERITE_AXE,
            false,
            false,
            false,
            false),
    ELITE_VOID_SENTINEL(
            "虚空聖域の番人",
            EntityType.PIGLIN_BRUTE,
            120.0,
            16.0,
            true,
            Material.NETHERITE_HELMET,
            Material.NETHERITE_CHESTPLATE,
            Material.NETHERITE_LEGGINGS,
            Material.NETHERITE_BOOTS,
            Material.NETHERITE_SWORD,
            false,
            false,
            true,
            false);

    private static final Map<String, RaidMobArchetype> BY_ID;

    static {
        Map<String, RaidMobArchetype> map = new HashMap<>();
        for (RaidMobArchetype archetype : values()) {
            map.put(archetype.id(), archetype);
        }
        BY_ID = Map.copyOf(map);
    }

    private final String jaName;
    private final EntityType entityType;
    private final double maxHp;
    private final double attackDamage;
    private final boolean elite;
    private final Material helmet;
    private final Material chestplate;
    private final Material leggings;
    private final Material boots;
    private final Material mainHand;
    private final boolean nonBaby;
    private final boolean preventSunburn;
    private final boolean immuneToZombification;
    private final boolean raiderNonPatrol;

    RaidMobArchetype(
            String jaName,
            EntityType entityType,
            double maxHp,
            double attackDamage,
            boolean elite,
            Material helmet,
            Material chestplate,
            Material leggings,
            Material boots,
            Material mainHand,
            boolean nonBaby,
            boolean preventSunburn,
            boolean immuneToZombification,
            boolean raiderNonPatrol) {
        this.jaName = Objects.requireNonNull(jaName, "jaName");
        this.entityType = Objects.requireNonNull(entityType, "entityType");
        this.maxHp = maxHp;
        this.attackDamage = attackDamage;
        this.elite = elite;
        this.helmet = helmet;
        this.chestplate = chestplate;
        this.leggings = leggings;
        this.boots = boots;
        this.mainHand = mainHand;
        this.nonBaby = nonBaby;
        this.preventSunburn = preventSunburn;
        this.immuneToZombification = immuneToZombification;
        this.raiderNonPatrol = raiderNonPatrol;
    }

    /** Tactical combat role of this archetype. */
    public RaidMobRole role() {
        return switch (this) {
            case FACILITY_GUARD_ZOMBIE, ARCHIVE_HUSK, VAULT_PIGLIN_BRUTE -> RaidMobRole.VANGUARD;
            case FACILITY_MINER_SKELETON, ARCHIVE_PILLAGER, ABYSS_SHARD_ARCHER -> RaidMobRole.SNIPER;
            case ARCHIVE_STRAY, VAULT_WITHER_SKELETON, ABYSS_VOID_STALKER -> RaidMobRole.CASTER;
            case FACILITY_CAVE_SPIDER, VAULT_VINDICATOR, ABYSS_RIFT_ZEALOT -> RaidMobRole.ALARM_SCOUT;
            case ELITE_VAULT_KNIGHT, ELITE_FORGE_CHAMPION, ELITE_ABYSS_REAPER, ELITE_VOID_SENTINEL -> RaidMobRole.ELITE;
        };
    }

    /** Exact catalog identifier matching {@link #name()}. */
    public String id() {
        return name();
    }

    public String jaName() {
        return jaName;
    }

    public EntityType entityType() {
        return entityType;
    }

    public double maxHp() {
        return maxHp;
    }

    public double attackDamage() {
        return attackDamage;
    }

    public boolean elite() {
        return elite;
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

    public boolean nonBaby() {
        return nonBaby;
    }

    public boolean preventSunburn() {
        return preventSunburn;
    }

    public boolean immuneToZombification() {
        return immuneToZombification;
    }

    public boolean raiderNonPatrol() {
        return raiderNonPatrol;
    }

    /** Looks up an archetype by exact catalog ID, or returns {@code null} if unknown. */
    public static RaidMobArchetype fromId(String id) {
        if (id == null) {
            return null;
        }
        return BY_ID.get(id);
    }
}
