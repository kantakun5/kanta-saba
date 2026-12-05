package dev.fugu.combat.core;

/** Six elemental types for combat skills and elemental reactions. */
public enum ElementType {
    FIRE("火"),
    ICE("氷"),
    LIGHTNING("雷"),
    NATURE("自然"),
    LIGHT("光"),
    DARK("闇");

    private final String display;

    ElementType(String display) {
        this.display = display;
    }

    public String display() {
        return display;
    }

    public static ElementType forSkill(String skillId, boolean evolved) {
        if (skillId == null || skillId.isBlank()) {
            return null;
        }
        return switch (skillId) {
            // Hunter (8)
            case HunterSkills.RAPID -> LIGHTNING;
            case HunterSkills.TRAP -> NATURE;
            case HunterSkills.MARK -> DARK;
            case HunterSkills.BACKSTEP -> LIGHTNING;
            case HunterSkills.RAIN -> evolved ? LIGHTNING : NATURE;
            case HunterSkills.NET -> evolved ? LIGHTNING : NATURE;
            case HunterSkills.BLAST -> FIRE;
            case HunterSkills.ULT -> LIGHTNING;

            // Warrior (8)
            case CombatSkills.WARRIOR_CLEAVE -> FIRE;
            case CombatSkills.WARRIOR_CHARGE -> LIGHTNING;
            case CombatSkills.WARRIOR_GUARD -> LIGHT;
            case CombatSkills.WARRIOR_SLAM -> FIRE;
            case CombatSkills.WARRIOR_WHIRLWIND -> LIGHTNING;
            case CombatSkills.WARRIOR_WARCRY -> LIGHT;
            case CombatSkills.WARRIOR_COUNTER -> FIRE;
            case CombatSkills.WARRIOR_ULT -> FIRE;

            // Mage (8)
            case CombatSkills.MAGE_FIREBALL -> FIRE;
            case CombatSkills.MAGE_FROST_NOVA -> ICE;
            case CombatSkills.MAGE_SANCTUARY -> LIGHT;
            case CombatSkills.MAGE_CHAIN_LIGHTNING -> LIGHTNING;
            case CombatSkills.MAGE_BLINK -> LIGHTNING;
            case CombatSkills.MAGE_ARCANE_ORB -> LIGHT;
            case CombatSkills.MAGE_GRAVITY -> DARK;
            case CombatSkills.MAGE_ULT -> FIRE;

            // Assassin (8)
            case CombatSkills.ASSASSIN_SHADOW_STEP -> DARK;
            case CombatSkills.ASSASSIN_VENOM -> NATURE;
            case CombatSkills.ASSASSIN_FLURRY -> LIGHTNING;
            case CombatSkills.ASSASSIN_SMOKE -> DARK;
            case CombatSkills.ASSASSIN_SHURIKEN -> evolved ? LIGHTNING : DARK;
            case CombatSkills.ASSASSIN_DETONATE -> NATURE;
            case CombatSkills.ASSASSIN_CULL -> DARK;
            case CombatSkills.ASSASSIN_ULT -> DARK;

            // Priest (8)
            case CombatSkills.PRIEST_HEAL -> LIGHT;
            case CombatSkills.PRIEST_SMITE -> LIGHT;
            case CombatSkills.PRIEST_AEGIS -> LIGHT;
            case CombatSkills.PRIEST_BLOOM -> NATURE;
            case CombatSkills.PRIEST_PURIFY -> LIGHT;
            case CombatSkills.PRIEST_BLESSING -> LIGHT;
            case CombatSkills.PRIEST_LANCE -> LIGHT;
            case CombatSkills.PRIEST_ULT -> LIGHT;

            // Necromancer (8)
            case CombatSkills.NECROMANCER_SUMMON -> DARK;
            case CombatSkills.NECROMANCER_CURSE -> DARK;
            case CombatSkills.NECROMANCER_DRAIN -> DARK;
            case CombatSkills.NECROMANCER_FROST_SCYTHE -> ICE;
            case CombatSkills.NECROMANCER_BONE_PRISON -> ICE;
            case CombatSkills.NECROMANCER_CORPSE_BURST -> DARK;
            case CombatSkills.NECROMANCER_WRAITH_ARMOR -> DARK;
            case CombatSkills.NECROMANCER_ULT -> DARK;
            default -> null;
        };
    }
}
