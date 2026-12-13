package dev.fugu.api.blocks;

import dev.fugu.contracts.blocks.BlockLifecycleState;
import dev.fugu.contracts.blocks.BlockVisibility;
import dev.fugu.contracts.blocks.BlockWireProtocol;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import java.util.List;
import java.util.Objects;

/**
 * Synchronous snapshot SPI for custom-block definitions (Wave 2 implements this on the Paper
 * side; Wave 1 defines the contract only).
 *
 * <p><b>Synchronous-snapshot principle:</b> every method reads only already-loaded immutable
 * snapshots. Implementations must not wait on the database, HTTP, or chunk/world loading, and
 * must never block the calling (main) thread on I/O.
 *
 * <p><b>Fail-closed states:</b> {@link LookupStatus#FOUND}, {@code NOT_FOUND} (vanilla /
 * unregistered), {@code UNLOADED}, {@code UNKNOWN} and {@code DELETED_TOMBSTONE} are strictly
 * separated. An identified custom block that is UNLOADED, UNKNOWN or tombstoned must be refused
 * by sale/trade/mining paths ({@link BlockLookupResult#isFailClosedRequired()}).
 *
 * <p><b>Projection separation:</b> the public catalog exposes only
 * {@link PublicCatalogBlockView}, which structurally excludes private blocks' names and hashes.
 * Management/owner data stays in {@link CustomBlockSummary}.
 *
 * <p><b>Advisory transfer inquiries:</b> {@link #evaluateTransferEligibility(TransferQuery)}
 * is advisory only. At every irreversible point (listing confirmation, auction settlement,
 * handover, receipt) the caller must re-check both parties, the order id, the revision and
 * the PUBLIC/ACTIVE state, and must honour {@link SettlementPrecedence} so that a
 * post-settlement discovery delivers to the buyer instead of stranding a charged buyer.
 */
public interface CustomBlockService {

    /** Max catalog page size, aligned with the FBS1 wire cap (24 items). */
    int MAX_CATALOG_PAGE_SIZE = BlockWireProtocol.MAX_CATALOG_PAGE_ITEMS;

    /** Lookup a definition by id in the loaded snapshot. */
    BlockLookupResult<CustomBlockSummary> lookupByBlockDefId(String blockDefId);

    /** Lookup the definition behind a placed-cell snapshot (coordinates + def id + revision). */
    BlockLookupResult<CustomBlockSummary> lookupPlacedBlock(PlacedBlockSnapshot placed);

    /**
     * One page of the public catalog (PUBLIC + ACTIVE only). {@code page} is 0-based and
     * {@code pageSize} must be in 1..{@link #MAX_CATALOG_PAGE_SIZE}.
     */
    List<PublicCatalogBlockView> listPublicCatalogPage(int page, int pageSize);

    /**
     * Advisory transfer inquiry. The result is never a commit approval;
     * {@link TransferEligibility#recheckRequiredAtCommit()} is always true.
     */
    TransferEligibility evaluateTransferEligibility(TransferQuery query);

    // ----- Defaults built on the snapshot primitives above -----

    /**
     * Public-catalog lookup contract: FOUND only for PUBLIC + ACTIVE blocks; PRIVATE and missing
     * ids are NOT_FOUND; UNLOADED / UNKNOWN / DELETED_TOMBSTONE statuses pass through as
     * fail-closed results (including a FOUND summary whose lifecycle is a tombstone).
     */
    default BlockLookupResult<PublicCatalogBlockView> lookupPublicCatalogBlock(String blockDefId) {
        BlockLookupResult<CustomBlockSummary> result = lookupByBlockDefId(blockDefId);
        if (!result.isFound()) {
            // Preserve the exact status (incl. fail-closed states) as a typed empty result.
            return new BlockLookupResult<>(result.status(), null);
        }
        if (result.value().isDeletedTombstone()) {
            return BlockLookupResult.deletedTombstone();
        }
        return PublicCatalogBlockView.tryFromSummary(result.value())
                .map(BlockLookupResult::found)
                .orElseGet(BlockLookupResult::notFound);
    }

    /** Alias for {@link #evaluateTransferEligibility(TransferQuery)}. */
    default TransferEligibility checkTransferEligibility(TransferQuery query) {
        return evaluateTransferEligibility(query);
    }

    /** Default advisory logic shared by implementations: FOUND+PUBLIC+ACTIVE+revision match. */
    default TransferEligibility evaluateTransferEligibilityDefault(TransferQuery query) {
        Objects.requireNonNull(query, "query");
        BlockLookupResult<CustomBlockSummary> result = lookupByBlockDefId(query.blockDefId());
        if (result.status() == LookupStatus.NOT_FOUND) {
            return TransferEligibility.rejected(
                    CustomBlockErrorCode.BLOCK_NOT_FOUND.name(), "custom block definition not found",
                    LookupStatus.NOT_FOUND, null, null, -1L,
                    SettlementPrecedence.NOT_APPLICABLE);
        }
        if (result.isFailClosedRequired()) {
            String code = switch (result.status()) {
                case UNLOADED -> CustomBlockErrorCode.BLOCK_UNLOADED.name();
                case UNKNOWN -> CustomBlockErrorCode.BLOCK_UNKNOWN_STATE.name();
                case DELETED_TOMBSTONE -> CustomBlockErrorCode.BLOCK_TOMBSTONE.name();
                default -> CustomBlockErrorCode.BLOCK_UNKNOWN_STATE.name();
            };
            return TransferEligibility.rejected(
                    code, "custom block state is fail-closed: " + result.status(),
                    result.status(), null, null, -1L, SettlementPrecedence.NOT_APPLICABLE);
        }
        CustomBlockSummary summary = result.requireFoundValue();
        // Defensive guard: anything not explicitly ACTIVE (today: DELETED_TOMBSTONE) fails closed.
        if (summary.lifecycleState() != BlockLifecycleState.ACTIVE) {
            return TransferEligibility.rejected(
                    CustomBlockErrorCode.BLOCK_TOMBSTONE.name(), "custom block is deleted (tombstone)",
                    LookupStatus.FOUND, summary.visibility(), summary.lifecycleState(), summary.revision(),
                    SettlementPrecedence.NOT_APPLICABLE);
        }
        // Visibility is checked BEFORE the revision: a block privatised at the same moment its
        // revision advanced must still report NOT_PUBLIC with the correct settlement precedence
        // (instead of a revision conflict masking the privatisation). DELIST is exempt, so it
        // still surfaces TRANSFER_REVISION_CONFLICT below.
        // Only DELIST may proceed against a private block; selling or transferring ownership
        // of a non-public block to a third party is forbidden.
        boolean requiresPublic = switch (query.action()) {
            case LIST, BUY, SELL, TRANSFER_OWNERSHIP, DELIVER, RECEIVE -> true;
            case DELIST -> false;
        };
        if (requiresPublic && summary.visibility() != BlockVisibility.PUBLIC) {
            return TransferEligibility.rejected(
                    CustomBlockErrorCode.NOT_PUBLIC.name(), "custom block is not public",
                    LookupStatus.FOUND, summary.visibility(), summary.lifecycleState(), summary.revision(),
                    settlementPrecedenceFor(query.action()));
        }
        if (summary.revision() != query.expectedRevision()) {
            return TransferEligibility.rejected(
                    CustomBlockErrorCode.TRANSFER_REVISION_CONFLICT.name(),
                    "expected revision does not match observed revision",
                    LookupStatus.FOUND, summary.visibility(), summary.lifecycleState(), summary.revision(),
                    settlementPrecedenceFor(query.action()));
        }
        return TransferEligibility.allowed(summary, SettlementPrecedence.NOT_APPLICABLE);
    }

    /**
     * Settlement precedence by action, shared by the NOT_PUBLIC and revision-conflict
     * rejections so both stay monotonic: pre-settlement actions cancel/refund, while a
     * post-settlement handover/receipt must still deliver to the buyer.
     */
    private static SettlementPrecedence settlementPrecedenceFor(TransferAction action) {
        return switch (action) {
            case DELIVER, RECEIVE -> SettlementPrecedence.POST_SETTLEMENT_DELIVER_TO_BUYER;
            case LIST, BUY, SELL, TRANSFER_OWNERSHIP -> SettlementPrecedence.PRE_SETTLEMENT_CANCEL_OR_REFUND;
            case DELIST -> SettlementPrecedence.NOT_APPLICABLE;
        };
    }
}
