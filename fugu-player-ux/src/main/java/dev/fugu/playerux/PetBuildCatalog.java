package dev.fugu.playerux;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Pure-Java B-201 catalog and stat engine for Awakening (★1-★5, Lv21-50), fixed Personalities (6),
 * 3-Path Build Trees (24 nodes), All-7-Species Accessories (8 items, 2 slots at ★3), Petting/Happy
 * buffs, and non-destructive Archive limits.
 */
public final class PetBuildCatalog {
    public static final int BASE_MAX_LEVEL = 20;
    public static final int MAX_AWAKENING_STARS = 5;
    public static final int MAX_AWAKENED_LEVEL = 50;
    public static final int BUILD_TIER_COUNT = 4;
    public static final int MAX_EQUIPPED_ACCESSORIES = 2;
    public static final int MAX_ARCHIVED_PETS = 64;

    public static final long PATH_SWITCH_COST_COINS = 1_000L;
    public static final int PETTING_COOLDOWN_SEC = 60;
    public static final int HAPPY_BASE_DURATION_SEC = 300;
    public static final int SOFT_PET_XP = 15;
    public static final int WASHI_PET_XP = 25;
    public static final double HAPPY_ATK_PASSIVE_BONUS = 0.10d;
    public static final double HAPPY_BASE_REGEN_HP_PER_TICK_CYCLE = 1.0d;
    public static final long UNDYING_COOLDOWN_MS = 120_000L;

    private static final int[] MAX_LEVEL_BY_STARS = {20, 25, 30, 35, 40, 50};
    private static final long[] AWAKEN_COINS_BY_TARGET = {0L, 3_000L, 8_000L, 18_000L, 35_000L, 70_000L};
    private static final int[] AWAKEN_SHARDS_BY_TARGET = {0, 1, 2, 3, 5, 8};

    private PetBuildCatalog() {}

    /** Fixed at contract / initial registration (no reroll). */
    public enum Personality {
        BRAVE("勇敢", "攻撃 +10%"),
        STURDY("頑丈", "最大HP +10%"),
        NIMBLE("俊敏", "移動速度 +10% / 回避 +5%"),
        CLEVER("賢明", "獲得絆XP +15%"),
        GENTLE("癒し手", "回復・吸収・ご機嫌効果 +12%"),
        LUCKY("強運", "ドロップ運・回収範囲・会心 +8%");

        private final String japaneseLabel;
        private final String summary;

        Personality(String japaneseLabel, String summary) {
            this.japaneseLabel = japaneseLabel;
            this.summary = summary;
        }

        public String japaneseLabel() {
            return japaneseLabel;
        }

        public String summary() {
            return summary;
        }

        public static Personality fromNameOrNull(String raw) {
            if (raw == null || raw.isBlank()) {
                return null;
            }
            try {
                return Personality.valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                return null;
            }
        }

        /** Stable deterministic fallback for legacy records without persisted personality. */
        public static Personality deterministicFor(UUID petId) {
            if (petId == null) {
                return BRAVE;
            }
            long x = petId.getMostSignificantBits() ^ petId.getLeastSignificantBits();
            x ^= (x >>> 33);
            x *= 0xff51afd7ed558ccdL;
            x ^= (x >>> 33);
            x *= 0xc4ceb9fe1a85ec53L;
            x ^= (x >>> 33);
            Personality[] values = values();
            int idx = (int) Long.remainderUnsigned(x, values.length);
            return values[idx];
        }
    }

    public enum BuildPath {
        NONE("未選択", "Lv.5以降に3系統から選択（初回無料）"),
        STRIKER("猛攻", "攻撃力・会心・吸血・処刑に特化"),
        GUARDIAN("守護", "最大HP・軽減・反射・飼い主護衛に特化"),
        SUPPORT("支援", "回復・吸収・運・絆XP・範囲強化に特化");

        private final String japaneseLabel;
        private final String summary;

        BuildPath(String japaneseLabel, String summary) {
            this.japaneseLabel = japaneseLabel;
            this.summary = summary;
        }

        public String japaneseLabel() {
            return japaneseLabel;
        }

        public String summary() {
            return summary;
        }

        public static BuildPath fromName(String raw) {
            if (raw == null || raw.isBlank()) {
                return NONE;
            }
            try {
                return BuildPath.valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                return NONE;
            }
        }
    }

    /** 3 paths x 4 tiers (Lv.5, Lv.12, Lv.20, ★3) x 2 choices = 24 gameplay-affecting nodes. */
    public enum BuildNode {
        // STRIKER
        STR_T1_A(BuildPath.STRIKER, 0, 0, "鋭爪連撃", "攻撃 +10%"),
        STR_T1_B(BuildPath.STRIKER, 0, 1, "急所狙い", "会心率 +8% / 会心倍率 +0.10"),
        STR_T2_A(BuildPath.STRIKER, 1, 0, "血気吸収", "攻撃時与ダメの 8% 自己回復"),
        STR_T2_B(BuildPath.STRIKER, 1, 1, "追撃の牙", "攻撃 +12% / 移動速度 +8%"),
        STR_T3_A(BuildPath.STRIKER, 2, 0, "処刑者の本能", "HP50%以下の敵へ与ダメ +22%"),
        STR_T3_B(BuildPath.STRIKER, 2, 1, "狂戦士の咆哮", "攻撃 +15% / 種族パッシブ効果 +20%"),
        STR_T4_A(BuildPath.STRIKER, 3, 0, "極限連撃", "攻撃 +18% / 会心率 +10%"),
        STR_T4_B(BuildPath.STRIKER, 3, 1, "覇王の牙", "会心倍率 +0.25 / 撃破時HP+3回復"),

        // GUARDIAN
        GRD_T1_A(BuildPath.GUARDIAN, 0, 0, "鋼の毛並み", "最大HP +15%"),
        GRD_T1_B(BuildPath.GUARDIAN, 0, 1, "鉄壁の構え", "被ダメージ -10%"),
        GRD_T2_A(BuildPath.GUARDIAN, 1, 0, "不動の心", "KB耐性 +35% / 最大HP +10%"),
        GRD_T2_B(BuildPath.GUARDIAN, 1, 1, "反射の棘", "被弾時ダメージの 20% を反射"),
        GRD_T3_A(BuildPath.GUARDIAN, 2, 0, "主護りの誓い", "12m内の飼い主の被ダメージ -8%"),
        GRD_T3_B(BuildPath.GUARDIAN, 2, 1, "不屈の再生", "自然再生強化 / HP30%以下被ダメ -18%"),
        GRD_T4_A(BuildPath.GUARDIAN, 3, 0, "金剛の守護者", "最大HP +25% / 被ダメージ -10%"),
        GRD_T4_B(BuildPath.GUARDIAN, 3, 1, "奇跡の踏ん張り", "致死時にHP25%で耐える(CD120s)"),

        // SUPPORT
        SUP_T1_A(BuildPath.SUPPORT, 0, 0, "慈愛の調べ", "回復・吸収効果 +18%"),
        SUP_T1_B(BuildPath.SUPPORT, 0, 1, "幸運の足取り", "撃破XP +12% / 追加ドロップ運 +5%"),
        SUP_T2_A(BuildPath.SUPPORT, 1, 0, "妖精の追い風", "飼い主微速 / 回収・回復範囲 +4m"),
        SUP_T2_B(BuildPath.SUPPORT, 1, 1, "絆の共鳴", "獲得絆XP +20% / ご機嫌効果 +5%"),
        SUP_T3_A(BuildPath.SUPPORT, 2, 0, "癒しの円舞", "10秒毎に12m内の味方をHP+2.5回復"),
        SUP_T3_B(BuildPath.SUPPORT, 2, 1, "豊穣の祝福", "追加ドロップ運 +10% / 撃破XP +18%"),
        SUP_T4_A(BuildPath.SUPPORT, 3, 0, "聖域の加護", "飼い主被ダメ -6% / 12秒毎吸収+2"),
        SUP_T4_B(BuildPath.SUPPORT, 3, 1, "永遠の相棒", "種族パッシブ +25% / ご機嫌 +3分");

        private final BuildPath path;
        private final int tierIndex;
        private final int choiceIndex;
        private final String japaneseLabel;
        private final String summary;

        BuildNode(BuildPath path, int tierIndex, int choiceIndex, String japaneseLabel, String summary) {
            this.path = path;
            this.tierIndex = tierIndex;
            this.choiceIndex = choiceIndex;
            this.japaneseLabel = japaneseLabel;
            this.summary = summary;
        }

        public BuildPath path() {
            return path;
        }

        public int tierIndex() {
            return tierIndex;
        }

        public int choiceIndex() {
            return choiceIndex;
        }

        public String japaneseLabel() {
            return japaneseLabel;
        }

        public String summary() {
            return summary;
        }

        public static BuildNode fromNameOrNull(String raw) {
            if (raw == null || raw.isBlank()) {
                return null;
            }
            try {
                return BuildNode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                return null;
            }
        }

        public static List<BuildNode> nodesForPathAndTier(BuildPath path, int tierIndex) {
            if (path == null || path == BuildPath.NONE || tierIndex < 0 || tierIndex >= BUILD_TIER_COUNT) {
                return List.of();
            }
            List<BuildNode> out = new ArrayList<>(2);
            for (BuildNode node : values()) {
                if (node.path == path && node.tierIndex == tierIndex) {
                    out.add(node);
                }
            }
            return out;
        }

        public static BuildNode resolve(BuildPath path, int tierIndex, int choice) {
            if (path == null || path == BuildPath.NONE || choice < 0 || choice > 1) {
                return null;
            }
            for (BuildNode node : values()) {
                if (node.path == path && node.tierIndex == tierIndex && node.choiceIndex == choice) {
                    return node;
                }
            }
            return null;
        }
    }

    /** All-7-species dedicated pet accessories (100% Coin SINK, max 2 equipped, slot 2 at ★3). */
    public enum Accessory {
        FANG_COLLAR("牙の首輪", 2_500L, "IRON_NUGGET", "攻撃+8% / 会心+5%"),
        GUARD_BROOCH("守護のブローチ", 2_500L, "SHIELD", "最大HP+10% / 被ダメ-6%"),
        HEALING_BELL("癒しの鈴", 3_500L, "BELL", "回復吸収+15% / ご機嫌再生強化"),
        LUCKY_CHARM("招福のお守り", 4_000L, "RABBIT_FOOT", "撃破XP+12% / ドロップ運+6%"),
        WIND_ANKLET("疾風のアンクレット", 4_000L, "FEATHER", "移動速度+12% / 回避+6%"),
        FAIRY_STONE("妖精の輝石", 6_000L, "AMETHYST_SHARD", "種族パッシブ+15% / 範囲+3m"),
        FLUFFY_RIBBON("もふもふリボン", 8_000L, "PINK_DYE", "絆XP+20% / ご機嫌+3分 / 撫CD-15s"),
        CROWN_EMBLEM("相棒の王冠", 15_000L, "GOLDEN_HELMET", "HP+12% / 攻+12% / 軽減8% / 速+8%");

        private final String japaneseLabel;
        private final long costCoins;
        private final String iconMaterial;
        private final String summary;

        Accessory(String japaneseLabel, long costCoins, String iconMaterial, String summary) {
            this.japaneseLabel = japaneseLabel;
            this.costCoins = costCoins;
            this.iconMaterial = iconMaterial;
            this.summary = summary;
        }

        public String japaneseLabel() {
            return japaneseLabel;
        }

        public long costCoins() {
            return costCoins;
        }

        public String iconMaterial() {
            return iconMaterial;
        }

        public String summary() {
            return summary;
        }

        public static Accessory fromNameOrNull(String raw) {
            if (raw == null || raw.isBlank()) {
                return null;
            }
            try {
                return Accessory.valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                return null;
            }
        }
    }

    /** Combined gameplay bonuses from Awakening, Personality, Build Tree, Accessories, and Happy buff. */
    public record EffectiveBonuses(
            int hpPct,
            int atkPct,
            int speedPct,
            int damageReductionPct,
            int critChancePct,
            double critMultiplierBonus,
            int dodgeChancePct,
            int knockbackPct,
            int lifestealPct,
            int executePct,
            int thornsPct,
            int ownerDamageReductionPct,
            int lowHpDamageReductionPct,
            boolean hasKillHeal,
            boolean hasUndying,
            boolean hasSelfRegenBoost,
            boolean hasSupportPulseHeal,
            boolean hasSupportSanctuary,
            boolean hasSupportTailwind,
            double passiveScaleMult,
            double healScaleMult,
            double rangeBonusBlocks,
            double bondXpMult,
            int killXpBonusPct,
            int dropLuckBonusPct,
            int happyDurationBonusSec,
            int pettingCooldownReductionSec,
            double happyRegenBonusHp) {}

    public static int clampStars(int stars) {
        return Math.max(0, Math.min(MAX_AWAKENING_STARS, stars));
    }

    public static int maxLevelForStars(int stars) {
        return MAX_LEVEL_BY_STARS[clampStars(stars)];
    }

    public static int effectiveMaxLevel(int baseConfiguredCap, int awakeningStars) {
        int clampedStars = clampStars(awakeningStars);
        if (clampedStars <= 0) {
            return Math.max(1, baseConfiguredCap);
        }
        return Math.max(Math.max(1, baseConfiguredCap), maxLevelForStars(clampedStars));
    }

    public static long awakenCostCoins(int targetStars) {
        if (targetStars < 1 || targetStars > MAX_AWAKENING_STARS) {
            return 0L;
        }
        return AWAKEN_COINS_BY_TARGET[targetStars];
    }

    public static int awakenCostShards(int targetStars) {
        if (targetStars < 1 || targetStars > MAX_AWAKENING_STARS) {
            return 0;
        }
        return AWAKEN_SHARDS_BY_TARGET[targetStars];
    }

    public static int awakenStatBonusPct(int stars) {
        return clampStars(stars) * 10;
    }

    public static int accessorySlotsUnlocked(int stars) {
        return clampStars(stars) >= 3 ? MAX_EQUIPPED_ACCESSORIES : 1;
    }

    public static boolean canAwaken(int bondLevel, int currentStars) {
        int stars = clampStars(currentStars);
        if (stars >= MAX_AWAKENING_STARS) {
            return false;
        }
        return bondLevel >= maxLevelForStars(stars);
    }

    public static boolean isTierUnlocked(int tierIndex, int bondLevel, int awakeningStars) {
        return switch (tierIndex) {
            case 0 -> bondLevel >= 5;
            case 1 -> bondLevel >= 12;
            case 2 -> bondLevel >= 20;
            case 3 -> clampStars(awakeningStars) >= 3;
            default -> false;
        };
    }

    public static String tierUnlockLabel(int tierIndex) {
        return switch (tierIndex) {
            case 0 -> "Lv.5";
            case 1 -> "Lv.12";
            case 2 -> "Lv.20";
            case 3 -> "★3";
            default -> "";
        };
    }

    public static long coinsToMinor(long coins, int currencyScale) {
        if (coins <= 0L) {
            return 0L;
        }
        int scale = Math.max(0, Math.min(6, currencyScale));
        long factor = 1L;
        for (int i = 0; i < scale; i++) {
            factor *= 10L;
        }
        return Math.multiplyExact(coins, factor);
    }

    /**
     * Extended Bond XP curve supporting Lv.1-19 (identical to {@link PetRpgMath}) and Lv.20-49
     * awakened levels.
     */
    public static int xpToNextAwakenedLevel(int level, int effectiveMaxLevel) {
        int cap = Math.max(1, effectiveMaxLevel);
        if (level >= cap) {
            return 0;
        }
        if (level < BASE_MAX_LEVEL) {
            return PetRpgMath.xpToNextLevel(level, BASE_MAX_LEVEL);
        }
        return 480 + (level - BASE_MAX_LEVEL) * 35;
    }

    public static PetRpgMath.BondProgress addAwakenedBondXp(
            int currentLevel, int currentXp, int gainedXp, int effectiveMaxLevel) {
        int cap = Math.max(1, effectiveMaxLevel);
        int level = Math.max(1, Math.min(cap, currentLevel));
        int xp = Math.max(0, currentXp) + Math.max(0, gainedXp);
        int startLevel = level;
        if (level >= cap) {
            return new PetRpgMath.BondProgress(cap, 0, 0, false);
        }
        while (level < cap) {
            int req = xpToNextAwakenedLevel(level, cap);
            if (req <= 0 || xp < req) {
                break;
            }
            xp -= req;
            level++;
        }
        if (level >= cap) {
            xp = 0;
        }
        return new PetRpgMath.BondProgress(level, xp, xpToNextAwakenedLevel(level, cap), level > startLevel);
    }

    public static List<String> normalizeSelectedNodes(BuildPath path, List<String> raw) {
        List<String> out = new ArrayList<>(BUILD_TIER_COUNT);
        for (int tier = 0; tier < BUILD_TIER_COUNT; tier++) {
            String val = raw != null && tier < raw.size() ? raw.get(tier) : "";
            BuildNode node = BuildNode.fromNameOrNull(val);
            if (node != null && path != null && node.path() == path && node.tierIndex() == tier) {
                out.add(node.name());
            } else {
                out.add("");
            }
        }
        return Collections.unmodifiableList(out);
    }

    public static Set<String> normalizeOwnedAccessories(Collection<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Set.of();
        }
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String item : raw) {
            Accessory acc = Accessory.fromNameOrNull(item);
            if (acc != null) {
                out.add(acc.name());
            }
        }
        return Collections.unmodifiableSet(out);
    }

    public static List<String> normalizeEquippedAccessories(
            Collection<String> raw, Set<String> owned, int awakeningStars) {
        int slots = accessorySlotsUnlocked(awakeningStars);
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String item : raw) {
            if (out.size() >= slots) {
                break;
            }
            Accessory acc = Accessory.fromNameOrNull(item);
            if (acc != null && (owned == null || owned.contains(acc.name()))) {
                out.add(acc.name());
            }
        }
        return List.copyOf(out);
    }

    public static EffectiveBonuses computeBonuses(
            int bondLevel,
            int awakeningStars,
            Personality personality,
            BuildPath buildPath,
            List<String> selectedNodes,
            List<String> equippedAccessories,
            boolean happy) {
        int stars = clampStars(awakeningStars);
        int over20 = Math.max(0, Math.min(MAX_AWAKENED_LEVEL, bondLevel) - BASE_MAX_LEVEL);
        int hpPct = awakenStatBonusPct(stars) + over20;
        int atkPct = awakenStatBonusPct(stars) + over20;
        int speedPct = awakenStatBonusPct(stars);
        int drPct = 0;
        int critPct = 0;
        double critMultBonus = 0.0d;
        int dodgePct = 0;
        int kbPct = 0;
        int lifestealPct = 0;
        int executePct = 0;
        int thornsPct = 0;
        int ownerDrPct = 0;
        int lowHpDrPct = 0;
        boolean hasKillHeal = false;
        boolean hasUndying = false;
        boolean hasSelfRegenBoost = false;
        boolean hasSupportPulseHeal = false;
        boolean hasSupportSanctuary = false;
        boolean hasSupportTailwind = false;
        double passiveScale = 1.0d;
        double healScale = 1.0d;
        double rangeBonus = 0.0d;
        double bondXpMult = 1.0d;
        int killXpPct = 0;
        int dropLuckPct = 0;
        int happyDurBonusSec = 0;
        int petCdReductionSec = 0;
        double happyRegenBonusHp = 0.0d;
        double happyExtraEffect = 0.0d;

        // 1. Personality
        if (personality != null) {
            switch (personality) {
                case BRAVE -> atkPct += 10;
                case STURDY -> hpPct += 10;
                case NIMBLE -> {
                    speedPct += 10;
                    dodgePct += 5;
                }
                case CLEVER -> bondXpMult += 0.15d;
                case GENTLE -> {
                    healScale += 0.12d;
                    happyExtraEffect += 0.02d;
                }
                case LUCKY -> {
                    dropLuckPct += 8;
                    rangeBonus += 2.0d;
                    critPct += 8;
                }
            }
        }

        // 2. Active Build Nodes (only tiers unlocked by level / ★3 apply)
        if (buildPath != null && buildPath != BuildPath.NONE && selectedNodes != null) {
            for (int tier = 0; tier < BUILD_TIER_COUNT && tier < selectedNodes.size(); tier++) {
                if (!isTierUnlocked(tier, bondLevel, stars)) {
                    continue;
                }
                BuildNode node = BuildNode.fromNameOrNull(selectedNodes.get(tier));
                if (node == null || node.path() != buildPath || node.tierIndex() != tier) {
                    continue;
                }
                switch (node) {
                    case STR_T1_A -> atkPct += 10;
                    case STR_T1_B -> {
                        critPct += 8;
                        critMultBonus += 0.10d;
                    }
                    case STR_T2_A -> lifestealPct += 8;
                    case STR_T2_B -> {
                        atkPct += 12;
                        speedPct += 8;
                    }
                    case STR_T3_A -> executePct += 22;
                    case STR_T3_B -> {
                        atkPct += 15;
                        passiveScale += 0.20d;
                    }
                    case STR_T4_A -> {
                        atkPct += 18;
                        critPct += 10;
                    }
                    case STR_T4_B -> {
                        critMultBonus += 0.25d;
                        hasKillHeal = true;
                    }
                    case GRD_T1_A -> hpPct += 15;
                    case GRD_T1_B -> drPct += 10;
                    case GRD_T2_A -> {
                        kbPct += 35;
                        hpPct += 10;
                    }
                    case GRD_T2_B -> thornsPct += 20;
                    case GRD_T3_A -> ownerDrPct += 8;
                    case GRD_T3_B -> {
                        hasSelfRegenBoost = true;
                        lowHpDrPct += 18;
                    }
                    case GRD_T4_A -> {
                        hpPct += 25;
                        drPct += 10;
                    }
                    case GRD_T4_B -> hasUndying = true;
                    case SUP_T1_A -> healScale += 0.18d;
                    case SUP_T1_B -> {
                        killXpPct += 12;
                        dropLuckPct += 5;
                    }
                    case SUP_T2_A -> {
                        hasSupportTailwind = true;
                        rangeBonus += 4.0d;
                    }
                    case SUP_T2_B -> {
                        bondXpMult += 0.20d;
                        happyExtraEffect += 0.05d;
                    }
                    case SUP_T3_A -> hasSupportPulseHeal = true;
                    case SUP_T3_B -> {
                        dropLuckPct += 10;
                        killXpPct += 18;
                    }
                    case SUP_T4_A -> {
                        hasSupportSanctuary = true;
                        ownerDrPct += 6;
                    }
                    case SUP_T4_B -> {
                        passiveScale += 0.25d;
                        happyDurBonusSec += 180;
                    }
                }
            }
        }

        // 3. Equipped Accessories (deduplicated and capped to unlocked slot count)
        if (equippedAccessories != null && !equippedAccessories.isEmpty()) {
            int slots = accessorySlotsUnlocked(stars);
            Set<Accessory> seen = new LinkedHashSet<>();
            for (String raw : equippedAccessories) {
                if (seen.size() >= slots) {
                    break;
                }
                Accessory acc = Accessory.fromNameOrNull(raw);
                if (acc == null || !seen.add(acc)) {
                    continue;
                }
                switch (acc) {
                    case FANG_COLLAR -> {
                        atkPct += 8;
                        critPct += 5;
                    }
                    case GUARD_BROOCH -> {
                        hpPct += 10;
                        drPct += 6;
                    }
                    case HEALING_BELL -> {
                        healScale += 0.15d;
                        happyRegenBonusHp += 0.8d;
                    }
                    case LUCKY_CHARM -> {
                        killXpPct += 12;
                        dropLuckPct += 6;
                    }
                    case WIND_ANKLET -> {
                        speedPct += 12;
                        dodgePct += 6;
                    }
                    case FAIRY_STONE -> {
                        passiveScale += 0.15d;
                        rangeBonus += 3.0d;
                    }
                    case FLUFFY_RIBBON -> {
                        bondXpMult += 0.20d;
                        happyDurBonusSec += 180;
                        petCdReductionSec += 15;
                    }
                    case CROWN_EMBLEM -> {
                        hpPct += 12;
                        atkPct += 12;
                        drPct += 8;
                        speedPct += 8;
                    }
                }
            }
        }

        // 4. Happy (ご機嫌) buff (+10% ATK & species passive, boosted by GENTLE / SUP_T2_B)
        if (happy) {
            double happyPct = HAPPY_ATK_PASSIVE_BONUS + happyExtraEffect;
            atkPct += (int) Math.round(happyPct * 100.0d);
            passiveScale += happyPct;
        }

        return new EffectiveBonuses(
                hpPct,
                atkPct,
                speedPct,
                Math.min(50, drPct),
                Math.min(85, critPct),
                critMultBonus,
                Math.min(60, dodgePct),
                Math.min(100, kbPct),
                lifestealPct,
                executePct,
                thornsPct,
                Math.min(25, ownerDrPct),
                Math.min(40, lowHpDrPct),
                hasKillHeal,
                hasUndying,
                hasSelfRegenBoost,
                hasSupportPulseHeal,
                hasSupportSanctuary,
                hasSupportTailwind,
                passiveScale,
                healScale,
                rangeBonus,
                bondXpMult,
                killXpPct,
                dropLuckPct,
                happyDurBonusSec,
                Math.min(45, petCdReductionSec),
                happyRegenBonusHp);
    }
}
