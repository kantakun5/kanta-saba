package dev.fugu.life.ledger;

import java.util.Objects;

/**
 * Structured result of {@code queryByBusinessId} against the mock authority (spec 3.2.4):
 * committed entry, definitively absent, transient query failure, or corrupt/unknown state.
 * A transient failure is never converted into "not charged" proof.
 */
public sealed interface MockQueryResult {

    record FoundCommitted(LedgerEntryRecord entry) implements MockQueryResult {
        public FoundCommitted {
            Objects.requireNonNull(entry, "entry");
        }
    }

    record NotFound() implements MockQueryResult {
    }

    record TransientError(String reason) implements MockQueryResult {
        public TransientError {
            Objects.requireNonNull(reason, "reason");
        }
    }

    record CorruptOrUnknown(String reason) implements MockQueryResult {
        public CorruptOrUnknown {
            Objects.requireNonNull(reason, "reason");
        }
    }
}
