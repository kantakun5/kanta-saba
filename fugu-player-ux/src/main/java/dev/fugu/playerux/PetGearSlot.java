package dev.fugu.playerux;

/** Gear slots on a tamed pet. Boots are intentionally absent. */
public enum PetGearSlot {
    HEAD("head"),
    CHEST("chest"),
    LEGS("legs"),
    WEAPON("weapon");

    private final String configKey;

    PetGearSlot(String configKey) {
        this.configKey = configKey;
    }

    public String configKey() {
        return configKey;
    }
}
