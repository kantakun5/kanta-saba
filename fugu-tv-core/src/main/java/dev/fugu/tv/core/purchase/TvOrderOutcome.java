package dev.fugu.tv.core.purchase;

/** Order outcomes. Terminal outcomes ({@code DELIVERED}/{@code REFUNDED}/{@code REJECTED}) never roll back. */
public enum TvOrderOutcome {
    PENDING(false),
    DELIVERED(true),
    REFUNDED(true),
    REJECTED(true),
    INDETERMINATE(false);

    private final boolean terminal;

    TvOrderOutcome(boolean terminal) {
        this.terminal = terminal;
    }

    public boolean isTerminal() {
        return terminal;
    }

    public static boolean isTerminal(TvOrderOutcome outcome) {
        return outcome != null && outcome.terminal;
    }
}
