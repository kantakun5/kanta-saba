package dev.fugu.playerux;

import org.bukkit.entity.EntityType;

/** Pure-Java RPG progression, stat curves, 7-species passive numbers, and shard drop math. */
public final class PetRpgMath {
    public static final int DEFAULT_MAX_LEVEL = 20;
    private static final int[] XP_TO_NEXT_LV1_TO_19 = {
        50, 65, 80, 100, 120, 140, 160, 180, 200, 225,
        250, 275, 305, 330, 355, 380, 410, 425, 450
    };

    public record BondProgress(int level, int xp, int nextXp, boolean leveledUp) {}

    private PetRpgMath() {}

    public static int xpToNextLevel(int level, int maxLevel) {
        int cap = Math.max(1, maxLevel);
        if (level < 1) {
            return XP_TO_NEXT_LV1_TO_19[0];
        }
        if (level >= cap) {
            return 0;
        }
        if (cap == DEFAULT_MAX_LEVEL && level - 1 < XP_TO_NEXT_LV1_TO_19.length) {
            return XP_TO_NEXT_LV1_TO_19[level - 1];
        }
        if (cap <= 2) {
            return 50;
        }
        double t = (level - 1) / (double) (cap - 2);
        return (int) Math.round(50.0d + t * 400.0d);
    }

    public static int totalXpToReach(int targetLevel, int maxLevel) {
        int cap = Math.max(1, maxLevel);
        int clamped = Math.max(1, Math.min(cap, targetLevel));
        int sum = 0;
        for (int lv = 1; lv < clamped; lv++) {
            sum += xpToNextLevel(lv, cap);
        }
        return sum;
    }

    public static BondProgress addBondXp(int currentLevel, int currentXp, int gainedXp, int maxLevel) {
        int cap = Math.max(1, maxLevel);
        int level = Math.max(1, Math.min(cap, currentLevel));
        int xp = Math.max(0, currentXp) + Math.max(0, gainedXp);
        int startLevel = level;
        if (level >= cap) {
            return new BondProgress(cap, 0, 0, false);
        }
        while (level < cap) {
            int req = xpToNextLevel(level, cap);
            if (req <= 0 || xp < req) {
                break;
            }
            xp -= req;
            level++;
        }
        if (level >= cap) {
            xp = 0;
        }
        return new BondProgress(level, xp, xpToNextLevel(level, cap), level > startLevel);
    }

    public static int passiveRank(int bondLevel) {
        if (bondLevel < 5) {
            return 0;
        }
        if (bondLevel < 10) {
            return 1;
        }
        if (bondLevel < 15) {
            return 2;
        }
        if (bondLevel < 20) {
            return 3;
        }
        return 4;
    }

    public static int bondHpPercent(int level, int maxLevel, double maxHpBonus) {
        int cap = Math.max(1, maxLevel);
        int lv = Math.max(1, Math.min(cap, level));
        double bonus = Double.isFinite(maxHpBonus) && maxHpBonus > 0 ? maxHpBonus : 0.0d;
        if (lv <= 1 || cap <= 1 || bonus <= 0.0d) {
            return 0;
        }
        return (int) Math.round(bonus * 100.0d * (lv - 1) / (double) (cap - 1));
    }

    public static double bondHpMultiplier(int level, int maxLevel, double maxHpBonus) {
        return bondHpPercent(level, maxLevel, maxHpBonus) / 100.0d;
    }

    public static int bondAtkPercent(int level, int maxLevel, double maxAtkBonus) {
        int cap = Math.max(1, maxLevel);
        int lv = Math.max(1, Math.min(cap, level));
        double bonus = Double.isFinite(maxAtkBonus) && maxAtkBonus > 0 ? maxAtkBonus : 0.0d;
        if (lv <= 1 || cap <= 1 || bonus <= 0.0d) {
            return 0;
        }
        return (int) Math.round(bonus * 100.0d * (lv - 1) / (double) (cap - 1));
    }

    public static double bondAtkMultiplier(int level, int maxLevel, double maxAtkBonus) {
        return bondAtkPercent(level, maxLevel, maxAtkBonus) / 100.0d;
    }

    public static int bondSpeedPercent(int level, int maxLevel, double maxSpeedBonus) {
        int cap = Math.max(1, maxLevel);
        int lv = Math.max(1, Math.min(cap, level));
        double bonus = Double.isFinite(maxSpeedBonus) && maxSpeedBonus > 0 ? maxSpeedBonus : 0.0d;
        int rank = passiveRank(lv);
        if (rank <= 0 || bonus <= 0.0d) {
            return 0;
        }
        int maxPct = (int) Math.round(bonus * 100.0d);
        return Math.min(maxPct, (int) Math.round(bonus * 100.0d * rank / 4.0d));
    }

    public static double bondSpeedMultiplier(int level, int maxLevel, double maxSpeedBonus) {
        return bondSpeedPercent(level, maxLevel, maxSpeedBonus) / 100.0d;
    }

    // --- Wolf ---
    public static double wolfBleedChance(int rank) {
        return switch (rank) {
            case 1 -> 0.30d;
            case 2 -> 0.40d;
            case 3 -> 0.50d;
            case 4 -> 0.60d;
            default -> 0.0d;
        };
    }

    public static double wolfBleedDamagePerSec(int rank) {
        return switch (rank) {
            case 1 -> 2.0d;
            case 2 -> 3.0d;
            case 3 -> 4.0d;
            case 4 -> 5.5d;
            default -> 0.0d;
        };
    }

    public static int wolfBleedDurationSeconds() {
        return 3;
    }

    public static double wolfPackMultiplier(int rank, int nearbyAlliedWolves) {
        if (rank <= 0 || nearbyAlliedWolves <= 0) {
            return 0.0d;
        }
        return Math.min(0.24d, nearbyAlliedWolves * 0.06d);
    }

    // --- Cat ---
    public static double catXpBonus(int rank) {
        return switch (rank) {
            case 1 -> 0.15d;
            case 2 -> 0.25d;
            case 3 -> 0.35d;
            case 4 -> 0.50d;
            default -> 0.0d;
        };
    }

    public static double catDropLuckChance(int rank) {
        return switch (rank) {
            case 1 -> 0.08d;
            case 2 -> 0.14d;
            case 3 -> 0.20d;
            case 4 -> 0.28d;
            default -> 0.0d;
        };
    }

    public static int catAlertSpeedTicks() {
        return 60;
    }

    public static long catAlertCooldownMs() {
        return 15_000L;
    }

    // --- Fox ---
    public static double foxCritChance(int rank) {
        return switch (rank) {
            case 1 -> 0.30d;
            case 2 -> 0.40d;
            case 3 -> 0.50d;
            case 4 -> 0.60d;
            default -> 0.0d;
        };
    }

    public static double foxCritMultiplier() {
        return 1.5d;
    }

    public static double foxDodgeChance(int rank) {
        return switch (rank) {
            case 1 -> 0.15d;
            case 2 -> 0.20d;
            case 3 -> 0.25d;
            case 4 -> 0.30d;
            default -> 0.0d;
        };
    }

    // --- Parrot ---
    public static double parrotHealAmount(int rank) {
        return switch (rank) {
            case 1 -> 1.5d;
            case 2 -> 2.5d;
            case 3 -> 3.5d;
            case 4 -> 5.0d;
            default -> 0.0d;
        };
    }

    public static double parrotHealRadius() {
        return 12.0d;
    }

    public static long parrotHealIntervalMs() {
        return 8_000L;
    }

    // --- Allay ---
    public static double allayMagnetRadius(int rank) {
        return switch (rank) {
            case 1 -> 12.0d;
            case 2 -> 14.0d;
            case 3 -> 16.0d;
            case 4 -> 20.0d;
            default -> 0.0d;
        };
    }

    public static double allayAbsorptionHp(int rank) {
        return switch (rank) {
            case 1 -> 2.0d;
            case 2 -> 4.0d;
            case 3 -> 6.0d;
            case 4 -> 8.0d;
            default -> 0.0d;
        };
    }

    public static long allayAbsorptionIntervalMs() {
        return 12_000L;
    }

    // --- Axolotl ---
    public static double axolotlWaterAtkBonus(int rank) {
        return switch (rank) {
            case 1 -> 0.20d;
            case 2 -> 0.30d;
            case 3 -> 0.40d;
            case 4 -> 0.50d;
            default -> 0.0d;
        };
    }

    public static double axolotlWaterDamageReduction(int rank) {
        return switch (rank) {
            case 1 -> 0.15d;
            case 2 -> 0.20d;
            case 3 -> 0.25d;
            case 4 -> 0.30d;
            default -> 0.0d;
        };
    }

    public static int axolotlCombatRegenTicks() {
        return 80;
    }

    public static long axolotlCombatRegenCooldownMs() {
        return 12_000L;
    }

    // --- Tropical Fish ---
    public static double tropicalFishHealAmount(int rank) {
        return switch (rank) {
            case 1 -> 1.0d;
            case 2 -> 1.5d;
            case 3 -> 2.0d;
            case 4 -> 3.0d;
            default -> 0.0d;
        };
    }

    public static double tropicalFishHealRadius() {
        return 12.0d;
    }

    public static long tropicalFishHealIntervalMs() {
        return 10_000L;
    }

    public static int tropicalFishWaterBreathingTicks() {
        return 80;
    }

    public static String passiveName(EntityType species) {
        if (species == null) {
            return "種族スキル";
        }
        return switch (species) {
            case WOLF -> "牙の出血＆群れ結束";
            case CAT -> "招き猫の幸運＆警戒オーラ";
            case FOX -> "疾風ステップ";
            case PARROT -> "癒しのさえずり";
            case ALLAY -> "妖精の収集＆守護";
            case AXOLOTL -> "清流の加護";
            case TROPICAL_FISH -> "アクアの癒し";
            default -> "種族スキル";
        };
    }

    public static String passiveDesc(EntityType species, int rank) {
        if (species == null) {
            return "なし";
        }
        if (rank <= 0) {
            return "Lv5 で解放: " + passiveDesc(species, 1);
        }
        int r = Math.min(4, rank);
        return switch (species) {
            case WOLF -> "攻撃時 "
                    + Math.round(wolfBleedChance(r) * 100)
                    + "% で "
                    + PetNumbers.format(wolfBleedDamagePerSec(r))
                    + "×3秒出血 / 半径10m味方狼ごと+6%(最大24%)";
            case CAT -> "同行時 撃破XP +"
                    + Math.round(catXpBonus(r) * 100)
                    + "% / 追加ドロップ運 "
                    + Math.round(catDropLuckChance(r) * 100)
                    + "% / 被弾時スピードI";
            case FOX -> "1.5倍強会心 "
                    + Math.round(foxCritChance(r) * 100)
                    + "% / 回避 "
                    + Math.round(foxDodgeChance(r) * 100)
                    + "% / 同行中飼い主微加速";
            case PARROT -> "8秒ごとに半径12mの飼い主と味方を "
                    + PetNumbers.format(parrotHealAmount(r))
                    + " HP回復";
            case ALLAY -> "半径 "
                    + PetNumbers.format(allayMagnetRadius(r))
                    + "m自動回収＆12秒ごとに吸収ハート +"
                    + PetNumbers.format(allayAbsorptionHp(r))
                    + " HP";
            case AXOLOTL -> "乾燥保護＆水中/雨天 攻撃+"
                    + Math.round(axolotlWaterAtkBonus(r) * 100)
                    + "% 被ダメ-"
                    + Math.round(axolotlWaterDamageReduction(r) * 100)
                    + "% / 水中呼吸＆再生";
            case TROPICAL_FISH -> "水中呼吸付与＆"
                    + (tropicalFishHealIntervalMs() / 1000L)
                    + "秒ごとに飼い主を "
                    + PetNumbers.format(tropicalFishHealAmount(r))
                    + " HP回復";
            default -> "効果なし";
        };
    }

    public static String passiveNextUnlock(EntityType species, int bondLevel) {
        if (bondLevel < 5) {
            return "Lv5 で Rank 1 解放";
        }
        if (bondLevel < 10) {
            return "Lv10 で Rank 2 強化";
        }
        if (bondLevel < 15) {
            return "Lv15 で Rank 3 強化";
        }
        if (bondLevel < 20) {
            return "Lv20 で Rank 4 最大強化";
        }
        return "最大ランク到達";
    }

    public static double shardDropChance(
            boolean guaranteed,
            int lootingLevel,
            double baseChance,
            double lootingBonusPerLevel,
            double maxChance) {
        if (guaranteed) {
            return 1.0d;
        }
        double base = Double.isFinite(baseChance) ? Math.max(0.0d, baseChance) : 0.0d;
        double perLv = Double.isFinite(lootingBonusPerLevel) ? Math.max(0.0d, lootingBonusPerLevel) : 0.0d;
        double cap = Double.isFinite(maxChance) ? Math.max(base, Math.min(1.0d, maxChance)) : base;
        double total = base + Math.max(0, lootingLevel) * perLv;
        return Math.min(cap, Math.max(0.0d, total));
    }
}
