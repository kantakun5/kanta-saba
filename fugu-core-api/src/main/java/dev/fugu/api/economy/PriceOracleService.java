package dev.fugu.api.economy;

import java.util.List;
import java.util.Optional;

/** Versioned Price Oracle catalog (S10-3). No balance writes. */
public interface PriceOracleService {
    record Quote(
            String targetId,
            double price,
            long version,
            long updatedEpochSec,
            String lastProposalId) {}

    record PriceChange(String targetId, double from, double to) {}

    record ApplyRequest(
            String proposalId,
            String deploymentId,
            String actorNote,
            List<PriceChange> changes) {}

    record ApplyResult(boolean ok, String code, long catalogVersion, String detail) {
        public static ApplyResult fail(String code, String detail) {
            return new ApplyResult(false, code, 0, detail);
        }

        public static ApplyResult ok(long version, String detail) {
            return new ApplyResult(true, "APPLIED", version, detail);
        }
    }

    /** Approved base price. Shop buy/sell spreads are applied by the shop, not here. */
    record BasePrice(String targetId, double price) {}

    /**
     * Rows written by {@link #resetToTable}. {@code pausedUntilEpochSec} is 0 when nothing was
     * written (unknown id); otherwise automatic JEV is paused until that epoch.
     */
    record TableReset(int written, long pausedUntilEpochSec) {}

    List<Quote> listQuotes();

    Optional<Quote> getQuote(String targetId);

    /** Apply guardrail-checked price changes. Does not touch currency balances. */
    ApplyResult apply(ApplyRequest request);

    /** The approved table. Does not read stored rows. */
    List<BasePrice> baseTable();

    /**
     * Overwrite stored prices with the table. {@code targetId} null, blank, {@code all}, or
     * {@code --all} rewrites every table row. A single id may omit the {@code minecraft:} prefix.
     * Does not apply the ±3% guardrail. Pauses automatic JEV until the next 02:00 Asia/Tokyo when
     * at least one row is written. Existing versions and cooldowns are left as they are.
     */
    TableReset resetToTable(String targetId);

    /** Epoch seconds when automatic JEV may run again. 0 means it is not paused. */
    long jevPausedUntilEpochSec();

    /**
     * Dirty catalog ids whose per-item cooldown has elapsed. Empty while automatic JEV is paused.
     */
    List<String> readyDirtyTargets(long nowEpochSec);

    /** Drop dirty marks. Empty list is a no-op. */
    void clearDirtyTargets(List<String> targetIds);

    /** Drop every dirty mark. */
    void clearAllDirty();
}
