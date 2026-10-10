package dev.fugu.companion.bridge;

/** Shared HUD currency contract between Paper bridge and Fabric client (D-018 / D-024). */
public final class CompanionHudContracts {
    public static final String CURRENCY_ID = "fugu_coin";
    public static final int AMOUNT_CONTRACT_VERSION = 1;
    public static final int DISPLAY_METADATA_VERSION = 1;
    public static final int CURRENCY_SCALE = 2;
    public static final long STALE_AFTER_MILLIS = 5_000L;
    public static final long DAMAGE_POP_MILLIS = 1_500L;

    private CompanionHudContracts() {}
}
