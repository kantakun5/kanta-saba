package dev.fugu.companion.client;

import dev.fugu.companion.protocol.StateS2C;
import dev.fugu.contracts.money.MoneyFormatter;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * Headless HUD model: exact minor formatting and stale-hide rules (no Fabric renderer required).
 */
public final class HudRendererModel {
    private final String expectedCurrencyId;
    private final int expectedAmountContractVersion;
    private final int expectedDisplayMetadataVersion;
    private final int currencyScale;
    private final long staleAfterMillis;

    private long lastSequence = -1L;
    private long lastReceivedAtMillis = -1L;
    private long lastBalanceMinor = Long.MIN_VALUE;
    private boolean hidden;
    private boolean performanceVisible = false;
    private String performanceText = "--";
    private String balanceText = "--";

    /** Nearby older sequences are treated as out-of-order; larger rewinds are a new server stream. */
    static final long OUT_OF_ORDER_WINDOW = 32L;

    public HudRendererModel(
            String expectedCurrencyId,
            int expectedAmountContractVersion,
            int expectedDisplayMetadataVersion,
            int currencyScale,
            long staleAfterMillis) {
        this.expectedCurrencyId = Objects.requireNonNull(expectedCurrencyId, "expectedCurrencyId");
        this.expectedAmountContractVersion = expectedAmountContractVersion;
        this.expectedDisplayMetadataVersion = expectedDisplayMetadataVersion;
        if (currencyScale < 0) {
            throw new IllegalArgumentException("currencyScale must be >= 0");
        }
        this.currencyScale = currencyScale;
        if (staleAfterMillis <= 0) {
            throw new IllegalArgumentException("staleAfterMillis must be positive");
        }
        this.staleAfterMillis = staleAfterMillis;
        this.hidden = true;
    }

    /**
     * @return true if this snapshot was applied to the visible balance
     */
    public boolean onState(StateS2C state, long nowMillis) {
        Objects.requireNonNull(state, "state");
        if (!expectedCurrencyId.equals(state.currencyId())
                || state.amountContractVersion() != expectedAmountContractVersion
                || state.displayMetadataVersion() != expectedDisplayMetadataVersion) {
            hideStale();
            return false;
        }
        if (lastSequence >= 0L
                && state.sequence() < lastSequence
                && lastSequence - state.sequence() <= OUT_OF_ORDER_WINDOW) {
            // Out-of-order older absolute snapshot: keep current unless stale timer fires.
            touchStaleCheck(nowMillis);
            return false;
        }
        lastSequence = state.sequence();
        lastReceivedAtMillis = nowMillis;
        hidden = false;
        lastBalanceMinor = state.balanceMinor();
        performanceVisible = state.tps() >= 0.0d && state.mspt() >= 0.0d;
        performanceText =
                performanceVisible
                        ? String.format(Locale.ROOT, "%.1f TPS / %.1f ms", state.tps(), state.mspt())
                        : "--";
        balanceText = MoneyFormatter.formatMajorExact(state.balanceMinor(), currencyScale);
        return true;
    }

    /**
     * Refresh the yen line from the notice channel (same path as ATK). Does not
     * move {@code lastSequence}, so a later StateS2C snapshot still applies.
     */
    public void refreshBalance(long balanceMinor, long nowMillis) {
        lastReceivedAtMillis = nowMillis;
        hidden = false;
        lastBalanceMinor = balanceMinor;
        balanceText = MoneyFormatter.formatMajorExact(balanceMinor, currencyScale);
    }

    public void reset() {
        lastSequence = -1L;
        lastReceivedAtMillis = -1L;
        lastBalanceMinor = Long.MIN_VALUE;
        hidden = true;
        performanceVisible = false;
        performanceText = "--";
        balanceText = "--";
    }

    public void tick(long nowMillis) {
        touchStaleCheck(nowMillis);
    }

    private void touchStaleCheck(long nowMillis) {
        if (lastReceivedAtMillis < 0 || nowMillis - lastReceivedAtMillis > staleAfterMillis) {
            hideStale();
        }
    }

    private void hideStale() {
        hidden = true;
        performanceVisible = false;
        performanceText = "--";
        // Keep last balanceText so the money line stays on screen if packets drop.
    }

    public boolean isHidden() {
        return hidden;
    }

    public String performanceText() {
        return performanceText;
    }

    public boolean isPerformanceVisible() {
        return performanceVisible;
    }

    public String balanceText() {
        return balanceText;
    }

    public Optional<Long> balanceMinor() {
        return lastBalanceMinor == Long.MIN_VALUE ? Optional.empty() : Optional.of(lastBalanceMinor);
    }

    public Optional<Long> lastSequence() {
        return lastSequence < 0 ? Optional.empty() : Optional.of(lastSequence);
    }
}
