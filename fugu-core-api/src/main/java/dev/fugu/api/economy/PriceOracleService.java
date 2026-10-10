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

    List<Quote> listQuotes();

    Optional<Quote> getQuote(String targetId);

    /** Apply guardrail-checked price changes. Does not touch currency balances. */
    ApplyResult apply(ApplyRequest request);
}
