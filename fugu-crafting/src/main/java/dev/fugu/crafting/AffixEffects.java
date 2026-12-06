package dev.fugu.crafting;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Attack uses {@code multiply_scalar_1} so the percent applies to total damage (base 1 plus the
 * weapon's flat bonus). Bows and crossbows use that same modifier. Arrow damage does not read
 * {@code attack_damage}, so {@link #scaledProjectileDamage} applies the same percent to the
 * projectile's damage when it is shot. Defense is handled in damage events (no armor attribute).
 */
final class AffixEffects {
    private static final Set<String> DEFENSE_EXCLUDED_CAUSES =
            Set.of("FALL", "VOID", "SUICIDE", "KILL", "STARVATION", "CUSTOM", "WORLD_BORDER");

    private AffixEffects() {}

    record AttributeBinding(String attribute, String key, String operation, String slotGroup) {}

    static AttributeBinding binding(AffixKind kind, GearKind gear) {
        if (kind == null) {
            return null;
        }
        return switch (kind) {
            case ATTACK -> new AttributeBinding("attack_damage", CraftKeys.ATTACK_NAME, "multiply_scalar_1", "mainhand");
            case MINING -> new AttributeBinding("block_break_speed", CraftKeys.MINING_NAME, "add_scalar", "mainhand");
            case MOVE -> switch (gear) {
                case BOOTS -> new AttributeBinding("movement_speed", CraftKeys.MOVE_FEET_NAME, "add_scalar", "feet");
                case LEGGINGS -> new AttributeBinding("movement_speed", CraftKeys.MOVE_LEGS_NAME, "add_scalar", "legs");
                case null, default -> null;
            };
            case HEALTH -> switch (gear) {
                case HELMET -> new AttributeBinding("max_health", CraftKeys.HEALTH_HEAD_NAME, "add_scalar", "head");
                case CHESTPLATE -> new AttributeBinding("max_health", CraftKeys.HEALTH_CHEST_NAME, "add_scalar", "chest");
                case LEGGINGS -> new AttributeBinding("max_health", CraftKeys.HEALTH_LEGS_NAME, "add_scalar", "legs");
                case null, default -> null;
            };
            case KNOCKBACK -> switch (gear) {
                case HELMET -> new AttributeBinding("knockback_resistance", CraftKeys.KB_HEAD_NAME, "add_number", "head");
                case CHESTPLATE -> new AttributeBinding("knockback_resistance", CraftKeys.KB_CHEST_NAME, "add_number", "chest");
                case LEGGINGS -> new AttributeBinding("knockback_resistance", CraftKeys.KB_LEGS_NAME, "add_number", "legs");
                case null, default -> null;
            };
            case HASTE -> switch (gear) {
                case SWORD, AXE, MACE, SPEAR ->
                        new AttributeBinding("attack_speed", CraftKeys.HASTE_NAME, "add_scalar", "mainhand");
                case null, default -> null;
            };
            case REACH -> switch (gear) {
                case PICKAXE, SHOVEL, HOE, AXE ->
                        new AttributeBinding("block_interaction_range", CraftKeys.REACH_NAME, "add_scalar", "mainhand");
                case null, default -> null;
            };
            case DURABILITY, FALL, LUCK, DEFENSE, CRIT -> null;
        };
    }

    static double scalar(int percent) {
        return percent / 100.0;
    }

    static int percent(AffixRecord record, AffixKind kind) {
        if (record == null || kind == null) {
            return 0;
        }
        for (RolledAffix affix : record.affixes()) {
            if (affix.kind() == kind) {
                return affix.percent();
            }
        }
        return 0;
    }

    static int totalDefensePercent(List<AffixRecord> armorRecords, int maxPercent) {
        if (armorRecords == null || armorRecords.isEmpty() || maxPercent <= 0) {
            return 0;
        }
        int sum = 0;
        for (AffixRecord record : armorRecords) {
            int p = percent(record, AffixKind.DEFENSE);
            if (p > 0) {
                sum += p;
            }
        }
        return Math.min(sum, maxPercent);
    }

    static double reducedDefenseDamage(double damage, int totalDefensePercent) {
        if (damage <= 0.0 || totalDefensePercent <= 0) {
            return damage;
        }
        double factor = Math.max(0.0, 1.0 - (totalDefensePercent / 100.0));
        return damage * factor;
    }

    static boolean isDefenseExcludedCause(String causeName) {
        if (causeName == null || causeName.isBlank()) {
            return false;
        }
        return DEFENSE_EXCLUDED_CAUSES.contains(causeName.trim().toUpperCase(Locale.ROOT));
    }

    static boolean isMeleeCritCause(String causeName) {
        if (causeName == null || causeName.isBlank()) {
            return false;
        }
        String normalized = causeName.trim().toUpperCase(Locale.ROOT);
        return "ENTITY_ATTACK".equals(normalized) || "ENTITY_SWEEP_ATTACK".equals(normalized);
    }

    static boolean isMeleeCritGear(GearKind gear) {
        return gear == GearKind.SWORD
                || gear == GearKind.AXE
                || gear == GearKind.MACE
                || gear == GearKind.SPEAR;
    }

    static boolean critProcs(int percent, double roll01) {
        return percent > 0 && roll01 < percent / 100.0;
    }

    static double scaledCritDamage(double damage, double multiplier) {
        if (damage <= 0.0 || !Double.isFinite(multiplier) || multiplier <= 1.0) {
            return damage;
        }
        return damage * multiplier;
    }

    static boolean cancelDurabilityLoss(int percent, double roll01) {
        return percent > 0 && roll01 < percent / 100.0;
    }

    /** Same ratio as attack's {@code multiply_scalar_1}: the shot's damage grows by the percent. */ 
    static double scaledProjectileDamage(double damage, int percent) {
        if (damage <= 0.0 || percent <= 0) {
            return damage;
        }
        return damage * (1.0 + percent / 100.0);
    }

    static double reducedFallDamage(double damage, int percent) {
        if (damage <= 0.0 || percent <= 0) {
            return damage;
        }
        double factor = Math.max(0.0, 1.0 - (percent / 100.0));
        return damage * factor;
    }

    static boolean luckProcs(int percent, double roll01) {
        return percent > 0 && roll01 < percent / 100.0;
    }

    /**
     * Indexes into {@code dropNames}. Self-drops (silk-touch ores and single-block crops) are
     * skipped unless the block is an ageable crop whose harvest shares the block name.
     */
    static List<Integer> luckCandidates(String block, List<String> dropNames) {
        if (!OreCrops.luckTarget(block) || dropNames == null || dropNames.isEmpty()) {
            return List.of();
        }
        boolean allowSame = OreCrops.allowsSameDrop(block);
        ArrayList<Integer> candidates = new ArrayList<>();
        for (int i = 0; i < dropNames.size(); i++) {
            String drop = dropNames.get(i);
            if (drop == null || drop.isBlank()) {
                continue;
            }
            if (!allowSame && OreCrops.same(block, drop)) {
                continue;
            }
            candidates.add(i);
        }
        return candidates;
    }
}
