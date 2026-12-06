package dev.fugu.crafting;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

enum AffixKind {
    ATTACK,
    MINING,
    DURABILITY,
    MOVE,
    FALL,
    LUCK,
    HEALTH,
    DEFENSE,
    KNOCKBACK,
    HASTE,
    CRIT,
    REACH;

    String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    static AffixKind byId(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        for (AffixKind kind : values()) {
            if (kind.id().equalsIgnoreCase(id) || kind.name().equalsIgnoreCase(id)) {
                return kind;
            }
        }
        return null;
    }

    boolean appliesTo(GearKind gear) {
        if (gear == null || gear == GearKind.OTHER) {
            return false;
        }
        return switch (this) {
            case ATTACK -> gear == GearKind.SWORD
                    || gear == GearKind.AXE
                    || gear == GearKind.MACE
                    || gear == GearKind.SPEAR
                    || gear == GearKind.BOW
                    || gear == GearKind.CROSSBOW;
            case MINING -> gear == GearKind.PICKAXE
                    || gear == GearKind.SHOVEL
                    || gear == GearKind.AXE
                    || gear == GearKind.HOE;
            case DURABILITY -> true;
            case MOVE -> gear == GearKind.LEGGINGS || gear == GearKind.BOOTS;
            case FALL -> gear == GearKind.BOOTS;
            case LUCK -> gear == GearKind.PICKAXE || gear == GearKind.SHOVEL || gear == GearKind.HOE;
            case HEALTH -> gear == GearKind.HELMET || gear == GearKind.CHESTPLATE || gear == GearKind.LEGGINGS;
            case DEFENSE -> gear == GearKind.HELMET
                    || gear == GearKind.CHESTPLATE
                    || gear == GearKind.LEGGINGS
                    || gear == GearKind.BOOTS;
            case KNOCKBACK -> gear == GearKind.HELMET || gear == GearKind.CHESTPLATE || gear == GearKind.LEGGINGS;
            case HASTE -> gear == GearKind.SWORD
                    || gear == GearKind.AXE
                    || gear == GearKind.MACE
                    || gear == GearKind.SPEAR;
            case CRIT -> gear == GearKind.SWORD
                    || gear == GearKind.AXE
                    || gear == GearKind.MACE
                    || gear == GearKind.SPEAR
                    || gear == GearKind.BOW
                    || gear == GearKind.CROSSBOW;
            case REACH -> gear == GearKind.PICKAXE
                    || gear == GearKind.SHOVEL
                    || gear == GearKind.HOE
                    || gear == GearKind.AXE;
        };
    }

    static List<AffixKind> applicable(GearKind gear) {
        ArrayList<AffixKind> pool = new ArrayList<>();
        for (AffixKind kind : values()) {
            if (kind.appliesTo(gear)) {
                pool.add(kind);
            }
        }
        return pool;
    }
}
