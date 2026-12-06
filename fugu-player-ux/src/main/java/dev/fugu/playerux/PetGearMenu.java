package dev.fugu.playerux;

/** Slot map for the 27-slot (/menu-aligned) pet gear and RPG control inventory. */
public final class PetGearMenu {
    public static final int SIZE = 27;

    public static final int PET_INFO = 4;

    public static final int HEAD = 10;
    public static final int CHEST = 11;
    public static final int LEGS = 12;
    public static final int WEAPON = 13;
    public static final int SUMMARY = 15;
    public static final int SKILL_INFO = 16;

    public static final int BACK_HUB = 18;
    public static final int BEHAVIOR = 20;
    public static final int SIT = 21;
    public static final int CARRY = 22;
    public static final int BACKPACK = 23;
    public static final int TREAT = 24;
    public static final int CLOSE = 26;

    private PetGearMenu() {}

    public static int raw(PetGearSlot slot) {
        return switch (slot) {
            case HEAD -> HEAD;
            case CHEST -> CHEST;
            case LEGS -> LEGS;
            case WEAPON -> WEAPON;
        };
    }

    public static PetGearSlot gearSlot(int raw) {
        return switch (raw) {
            case HEAD -> PetGearSlot.HEAD;
            case CHEST -> PetGearSlot.CHEST;
            case LEGS -> PetGearSlot.LEGS;
            case WEAPON -> PetGearSlot.WEAPON;
            default -> null;
        };
    }

    public static boolean isGearRaw(int raw) {
        return gearSlot(raw) != null;
    }
}
