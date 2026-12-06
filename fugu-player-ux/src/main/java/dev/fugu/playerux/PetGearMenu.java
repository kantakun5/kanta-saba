package dev.fugu.playerux;

/** Slot map for the 9-wide pet gear inventory. */
public final class PetGearMenu {
    public static final int SIZE = 9;
    public static final int HEAD = 0;
    public static final int CHEST = 1;
    public static final int LEGS = 2;
    public static final int WEAPON = 3;
    public static final int SUMMARY = 4;
    public static final int CARRY = 5;
    public static final int UPGRADE = 6;
    public static final int PICKUP_TOGGLE = 7;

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
