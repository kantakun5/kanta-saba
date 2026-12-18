package dev.fugu.raid;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SplittableRandom;
import org.bukkit.Material;

/**
 * Pure-Java catalog of 25 appraised Raid Artifacts across 5 tiers and deterministic run loot
 * allocation targeting Wave 4A high-stakes extraction value ranges.
 *
 * <p>Artifact values are stored in minor units at the canonical rate {@link #MINOR_PER_COIN}
 * (100 minor per coin, scale 2); new raid transactions must use that canonical unit (B-230).
 */
public final class RaidArtifactCatalog {
    public static final long MINOR_PER_COIN = 100L;
    public static final long MAX_UNIT_MINOR = 1_000_000_000_000L;
    public static final double MIN_ECONOMY_MULTIPLIER = 0.5;
    public static final double MAX_ECONOMY_MULTIPLIER = 2.0;

    public record ArtifactSpec(
            String id,
            int tier,
            String displayName,
            Material icon,
            long minCoins,
            long maxCoins,
            String flavorText) {
        public ArtifactSpec {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(displayName, "displayName");
            Objects.requireNonNull(icon, "icon");
            Objects.requireNonNull(flavorText, "flavorText");
            if (tier < 1 || tier > 5) {
                throw new IllegalArgumentException("tier out of 1..5: " + tier);
            }
            if (minCoins < 1 || maxCoins < minCoins) {
                throw new IllegalArgumentException("invalid coin bounds: " + minCoins + ".." + maxCoins);
            }
        }
    }

    public record RolledArtifact(ArtifactSpec spec, long coins, long valueMinor) {}

    private static final List<ArtifactSpec> ALL_SPECS;
    private static final Map<Integer, List<ArtifactSpec>> BY_TIER;
    private static final Map<String, ArtifactSpec> BY_ID;

    static {
        List<ArtifactSpec> specs = List.of(
                // Tier 1 (TIER_1_FACILITY: 500 - 2,000 coins)
                new ArtifactSpec("t1_brass_gyro", 1, "旧式ジャイロ機構", Material.CLOCK, 550, 950, "施設初期型の安定制御器"),
                new ArtifactSpec("t1_facility_ledger", 1, "暗号化配給台帳", Material.PAPER, 750, 1_150, "搬入記録が記された羊皮紙"),
                new ArtifactSpec("t1_capacitor_tube", 1, "劣化した蓄電管", Material.LIGHTNING_ROD, 950, 1_450, "微弱な電力を帯びた銅管"),
                new ArtifactSpec("t1_warden_badge", 1, "監督官の真鍮紋章", Material.GOLD_NUGGET, 1_200, 1_750, "警備長が携帯していた識別章"),
                new ArtifactSpec("t1_sealed_amber", 1, "封入された施設琥珀", Material.RAW_GOLD, 1_500, 2_000, "結晶化したエネルギー樹脂"),

                // Tier 2 (TIER_2_ARCHIVE: 1,500 - 4,500 coins)
                new ArtifactSpec("t2_cipher_codex", 2, "古書庫の暗号写本", Material.BOOK, 1_500, 2_200, "失われた構文が並ぶ写本"),
                new ArtifactSpec("t2_silver_astrolabe", 2, "銀細工の天体儀", Material.COMPASS, 2_000, 2_900, "地下座標を示す精密羅針盤"),
                new ArtifactSpec("t2_ritual_chalice", 2, "忘却の儀式杯", Material.BELL, 2_500, 3_400, "微かな共鳴音を放つ儀式器"),
                new ArtifactSpec("t2_lich_phylactery", 2, "欠けた司書長の魂匣", Material.ENDER_EYE, 3_000, 4_000, "魔力が凝縮された遺物匣"),
                new ArtifactSpec("t2_chrono_prism", 2, "時の屈折プリズム", Material.PRISMARINE_CRYSTALS, 3_500, 4_500, "光を七色に曲げる古水晶"),

                // Tier 3 (TIER_3_VAULT: 4,000 - 10,000 coins)
                new ArtifactSpec("t3_vault_bullion", 3, "刻印入り金庫インゴット", Material.GOLD_INGOT, 4_000, 5_500, "深層金庫の純金延べ棒"),
                new ArtifactSpec("t3_resonant_shard", 3, "深層共鳴の欠片", Material.ECHO_SHARD, 5_200, 7_000, "反響エネルギーの結晶片"),
                new ArtifactSpec("t3_abyssal_pearl", 3, "深淵の真珠コア", Material.HEART_OF_THE_SEA, 6_500, 8_200, "深海由来の古代動力核"),
                new ArtifactSpec("t3_obsidian_tablet", 3, "黒曜石の封印板", Material.AMETHYST_SHARD, 7_500, 9_200, "ルーンが刻まれた黒石板"),
                new ArtifactSpec("t3_vault_crown", 3, "金庫守護者の宝冠", Material.RAW_GOLD_BLOCK, 8_200, 10_000, "金庫守護者に捧げられた黄金冠"),

                // Tier 4 (TIER_4_ELITE_VAULT: 8,000 - 20,000 coins)
                new ArtifactSpec("t4_titan_slag", 4, "炉心王の精錬スラグ", Material.NETHERITE_SCRAP, 8_000, 11_500, "極熱炉心で精製された重金属"),
                new ArtifactSpec("t4_forge_igniter", 4, "永遠燃焼の種火", Material.BLAZE_POWDER, 10_000, 13_500, "消えることのない炉の火種"),
                new ArtifactSpec("t4_astral_star", 4, "星砕きの残光", Material.NETHER_STAR, 12_000, 16_000, "炉心最深部に封印された星片"),
                new ArtifactSpec("t4_dragon_reliquary", 4, "古竜の聖遺瓶", Material.DRAGON_BREATH, 14_500, 18_000, "古竜の息吹を封じた聖遺物"),
                new ArtifactSpec("t4_core_heart", 4, "鍛冶炉心の結晶心臓", Material.NETHERITE_INGOT, 16_500, 20_000, "炉心最深部の至宝"),

                // Tier 5 (TIER_5_ABYSS: 22,000 - 38,000 coins)
                new ArtifactSpec("t5_abyssal_lens", 5, "深淵の観測レンズ", Material.ENDER_EYE, 22_000, 26_000, "虚空の向こう側を覗き込む深淵器"),
                new ArtifactSpec("t5_void_prism", 5, "虚空の結晶プリズム", Material.AMETHYST_CLUSTER, 25_000, 29_000, "紫光を歪める深淵聖域の結晶"),
                new ArtifactSpec("t5_sculk_chronicle", 5, "スカルクの終焉碑文", Material.DISC_FRAGMENT_5, 28_000, 32_000, "古の監視者が刻んだ終末記録"),
                new ArtifactSpec("t5_sovereign_signet", 5, "監視者の虚空印璽", Material.NETHER_STAR, 31_000, 35_000, "ヴォイド・ソヴリンの権威を示す印璽"),
                new ArtifactSpec("t5_singularity_core", 5, "深淵特異点の核", Material.CONDUIT, 34_000, 38_000, "深淵最奥で脈動する至高の遺物")
        );
        ALL_SPECS = specs;
        Map<Integer, List<ArtifactSpec>> byTier = new java.util.LinkedHashMap<>();
        Map<String, ArtifactSpec> byId = new java.util.LinkedHashMap<>();
        for (int t = 1; t <= 5; t++) {
            byTier.put(t, new ArrayList<>());
        }
        for (ArtifactSpec spec : specs) {
            byTier.get(spec.tier()).add(spec);
            byId.put(spec.id(), spec);
        }
        byTier.replaceAll((t, list) -> List.copyOf(list));
        BY_TIER = Map.copyOf(byTier);
        BY_ID = Map.copyOf(byId);
    }

    private RaidArtifactCatalog() {}

    public static List<ArtifactSpec> allSpecs() {
        return ALL_SPECS;
    }

    public static List<ArtifactSpec> specsForTier(int tier) {
        return BY_TIER.getOrDefault(tier, List.of());
    }

    public static ArtifactSpec findById(String id) {
        return id == null ? null : BY_ID.get(id);
    }

    public static double clampEconomyMultiplier(double raw) {
        if (!Double.isFinite(raw)) {
            return 1.0;
        }
        return Math.max(MIN_ECONOMY_MULTIPLIER, Math.min(MAX_ECONOMY_MULTIPLIER, raw));
    }

    public static RolledArtifact rollArtifact(int artifactTier, SplittableRandom rng) {
        int clampedTier = Math.max(1, Math.min(5, artifactTier));
        List<ArtifactSpec> pool = specsForTier(clampedTier);
        ArtifactSpec spec = pool.get(rng.nextInt(pool.size()));
        long coins = spec.minCoins() == spec.maxCoins()
                ? spec.minCoins()
                : spec.minCoins() + rng.nextLong(spec.maxCoins() - spec.minCoins() + 1L);
        // Round to neat 10-coin increments for readable appraisal tags within bounds.
        coins = Math.max(spec.minCoins(), Math.min(spec.maxCoins(), (coins / 10L) * 10L));
        long minor = Math.min(MAX_UNIT_MINOR, Math.multiplyExact(coins, MINOR_PER_COIN));
        return new RolledArtifact(spec, coins, minor);
    }

    public static int artifactTierFor(RaidTier runTier, RaidLootTier chestTier, SplittableRandom rng) {
        if (runTier == RaidTier.TIER_1) {
            return switch (chestTier) {
                case TIER_4_ELITE_VAULT -> rng.nextInt(100) < 35 ? 3 : 2;
                case TIER_3_VAULT -> rng.nextInt(100) < 15 ? 3 : 2;
                case TIER_2_ARCHIVE -> rng.nextInt(100) < 40 ? 2 : 1;
                default -> rng.nextInt(100) < 15 ? 2 : 1;
            };
        }
        if (runTier == RaidTier.TIER_2) {
            return switch (chestTier) {
                case TIER_4_ELITE_VAULT -> rng.nextInt(100) < 25 ? 4 : 3;
                case TIER_3_VAULT -> rng.nextInt(100) < 60 ? 3 : 2;
                case TIER_2_ARCHIVE -> rng.nextInt(100) < 20 ? 3 : 2;
                default -> rng.nextInt(100) < 55 ? 2 : 1;
            };
        }
        if (runTier == RaidTier.TIER_3) {
            return switch (chestTier) {
                case TIER_4_ELITE_VAULT -> rng.nextInt(100) < 85 ? 4 : 3;
                case TIER_3_VAULT -> rng.nextInt(100) < 35 ? 4 : 3;
                case TIER_2_ARCHIVE -> rng.nextInt(100) < 65 ? 3 : 2;
                default -> rng.nextInt(100) < 50 ? 3 : 2;
            };
        }
        return switch (chestTier) {
            case TIER_4_ELITE_VAULT -> rng.nextInt(100) < 65 ? 5 : 4;
            case TIER_3_VAULT -> rng.nextInt(100) < 25 ? 5 : 4;
            case TIER_2_ARCHIVE -> rng.nextInt(100) < 55 ? 4 : 3;
            default -> rng.nextInt(100) < 40 ? 4 : 3;
        };
    }

    /**
     * Plans deterministic artifact allocations across chests of a run so total run expected
     * artifact coin value aligns cleanly with tier targets (T1 10k-15k / T2 25k-40k / T3 50k-80k).
     */
    public static Map<RaidChestSpec, List<RolledArtifact>> planRunChestArtifacts(
            RaidTier runTier,
            List<RaidChestSpec> chests,
            long seed,
            double economyMultiplier) {
        if (chests == null || chests.isEmpty()) {
            return Map.of();
        }
        RaidTier effectiveRunTier = runTier != null ? runTier : RaidTier.TIER_1;
        double mult = clampEconomyMultiplier(economyMultiplier);
        SplittableRandom rng = new SplittableRandom(RaidTreasureGenerator.mix64(seed ^ 0x4A1D4A704A1D4A70L));

        List<RaidChestSpec> lootChests = new ArrayList<>();
        for (RaidChestSpec chest : chests) {
            if (chest != null && chest.lootTier() != null && chest.lootTier().hasLoot()) {
                lootChests.add(chest);
            }
        }
        if (lootChests.isEmpty()) {
            return Map.of();
        }

        // Target chest coin budget (boss artifacts contribute ~20-25% of run total)
        long targetCoins = switch (effectiveRunTier) {
            case TIER_1 -> 8_500L + rng.nextLong(2_501L);   // ~9.7k chest + ~2.5k boss => ~12.2k
            case TIER_2 -> 21_000L + rng.nextLong(6_501L);  // ~24.2k chest + ~7.5k boss => ~31.7k
            case TIER_3 -> 34_000L + rng.nextLong(8_001L);  // ~38k * mut(~1.25) = ~47.5k chest + ~16k boss => ~63.5k
            case TIER_4 -> 48_000L + rng.nextLong(14_001L); // ~55k * mut(~1.58) = ~87k chest + ~56k boss => ~143k (band 110k..180k)
        };
        long scaledTarget = Math.round(targetCoins * mult);

        // Prioritize higher-tier chests first, shuffling within equal loot tiers for variety.
        java.util.Collections.shuffle(lootChests, new java.util.Random(seed ^ 0x5EEDL));
        lootChests.sort((a, b) -> Integer.compare(b.lootTier().ordinal(), a.lootTier().ordinal()));

        Map<RaidChestSpec, List<RolledArtifact>> allocated = new java.util.IdentityHashMap<>();
        long accumulated = 0L;
        for (RaidChestSpec chest : lootChests) {
            if (!allocated.isEmpty() && accumulated >= scaledTarget) {
                break;
            }
            int aTier = artifactTierFor(effectiveRunTier, chest.lootTier(), rng);
            RolledArtifact art = rollArtifact(aTier, rng);
            List<RolledArtifact> list = new ArrayList<>();
            list.add(art);
            accumulated += art.coins();
            allocated.put(chest, list);
        }

        int pass = 0;
        int maxArtifactsPerChest = 4;
        while (accumulated < scaledTarget && pass < maxArtifactsPerChest * lootChests.size()) {
            RaidChestSpec chest = lootChests.get(pass % lootChests.size());
            List<RolledArtifact> list = allocated.computeIfAbsent(chest, k -> new ArrayList<>());
            if (list.size() < maxArtifactsPerChest) {
                int aTier = artifactTierFor(effectiveRunTier, chest.lootTier(), rng);
                RolledArtifact art = rollArtifact(aTier, rng);
                list.add(art);
                accumulated += art.coins();
            }
            pass++;
        }

        Map<RaidChestSpec, List<RolledArtifact>> out = new java.util.LinkedHashMap<>();
        for (Map.Entry<RaidChestSpec, List<RolledArtifact>> e : allocated.entrySet()) {
            out.put(e.getKey(), Collections.unmodifiableList(e.getValue()));
        }
        return out;
    }

    public static List<RolledArtifact> rollBossArtifacts(
            RaidTier runTier, long seed, double economyMultiplier) {
        RaidTier effective = runTier != null ? runTier : RaidTier.TIER_1;
        double mult = clampEconomyMultiplier(economyMultiplier);
        SplittableRandom rng = new SplittableRandom(RaidTreasureGenerator.mix64(seed ^ 0xB0554A70B055L));
        List<RolledArtifact> out = new ArrayList<>();
        switch (effective) {
            case TIER_1 -> {
                out.add(rollArtifact(2, rng));
                if (mult >= 1.25 || rng.nextInt(100) < 35) {
                    out.add(rollArtifact(1, rng));
                }
            }
            case TIER_2 -> {
                out.add(rollArtifact(3, rng));
                if (mult >= 1.25 || rng.nextInt(100) < 50) {
                    out.add(rollArtifact(2, rng));
                }
            }
            case TIER_3 -> {
                out.add(rollArtifact(4, rng));
                if (mult >= 1.15 || rng.nextInt(100) < 60) {
                    out.add(rollArtifact(3, rng));
                }
            }
            case TIER_4 -> {
                out.add(rollArtifact(5, rng));
                out.add(rollArtifact(mult >= 1.40 || rng.nextInt(100) < 40 ? 5 : 4, rng));
            }
        }
        return List.copyOf(out);
    }
}
