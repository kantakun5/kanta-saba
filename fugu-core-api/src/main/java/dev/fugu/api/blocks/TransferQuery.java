package dev.fugu.api.blocks;

import dev.fugu.contracts.blocks.CustomBlockContract;
import java.util.Objects;

/**
 * Advisory transfer inquiry. Every field is explicit so the irreversible-point recheck in
 * Wave 2/4 can bind the same parties, order and revision again at commit time.
 *
 * @param counterpartyUuid receiving/other party; may be null for single-party inquiries
 *                         (e.g. mining a drop) but must be canonical when present
 * @param orderId marketplace/order identifier; may be null before an order exists but must
 *                be non-blank and <=64 chars when present
 */
public record TransferQuery(
        String blockDefId,
        long expectedRevision,
        String actorUuid,
        String counterpartyUuid,
        String orderId,
        TransferAction action) {

    public TransferQuery {
        if (!CustomBlockContract.isValidBlockDefId(blockDefId)) {
            throw new IllegalArgumentException("invalid blockDefId: " + blockDefId);
        }
        if (expectedRevision < 0) {
            throw new IllegalArgumentException("expectedRevision must be >= 0");
        }
        if (!CustomBlockContract.isValidCanonicalUuid(actorUuid)) {
            throw new IllegalArgumentException("invalid actorUuid: " + actorUuid);
        }
        if (counterpartyUuid != null) {
            if (!CustomBlockContract.isValidCanonicalUuid(counterpartyUuid)) {
                throw new IllegalArgumentException("invalid counterpartyUuid: " + counterpartyUuid);
            }
            if (counterpartyUuid.equals(actorUuid)) {
                throw new IllegalArgumentException("counterpartyUuid must differ from actorUuid");
            }
        }
        if (orderId != null && (orderId.isBlank() || orderId.length() > 64)) {
            throw new IllegalArgumentException("orderId must be non-blank and <=64 chars when present");
        }
        Objects.requireNonNull(action, "action");
    }
}
