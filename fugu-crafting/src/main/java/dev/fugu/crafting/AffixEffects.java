package dev.fugu.crafting;

import java.util.ArrayList;
import java.util.List;

/**
 * Attack uses {@code multiply_scalar_1} so the percent applies to total damage (base 1 plus the
 * weapon's flat bonus). Bows and crossbows use that same modifier. Arrow damage does not read
 * {@code attack_damage}, so {@link #scaledProjectileDamage} applies the same percent to the
 * projectile's damage when it is shot. Mining and movement use {@code add_scalar}: those
 * attributes start at 1.0 and 0.1, so the scalar is a percent of that base. Legs and feet use
 * different modifier keys so both can apply at once. There is no defensive affix.
 */
final class AffixEffects {
    private AffixEffects() {}

    record AttributeBinding(String attribute, String key, String operation, String slotGroup) {}

    static AttributeBinding binding(AffixKind kind, GearKind gear) {
        if (kind == null) {
            return null;
        }
        return switch (kind) {
            case ATTACK -> new AttributeBinding("attack_damage", "affix_attack", "multiply_scalar_1", "mainhand");
            case MINING -> new AttributeBinding("block_break_speed", "affix_mining", "add_scalar", "mainhand");
            case MOVE -> switch (gear) {
                case BOOTS -> new AttributeBinding("movement_speed", "affix_move_feet", "add_scalar", "feet");
                case LEGGINGS -> new AttributeBinding("movement_speed", "affix_move_legs", "add_scalar", "legs");
                default -> null;
            };
            default -> null;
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
