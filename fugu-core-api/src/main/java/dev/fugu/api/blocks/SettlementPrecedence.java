package dev.fugu.api.blocks;

/**
 * Ordering of a visibility/lifecycle change relative to settlement. A change detected before
 * settlement cancels/refunds; after settlement the buyer still receives the block. Callers must
 * never collapse a post-settlement state into a simple "reject after charging" outcome.
 */
public enum SettlementPrecedence {
    PRE_SETTLEMENT_CANCEL_OR_REFUND,
    POST_SETTLEMENT_DELIVER_TO_BUYER,
    NOT_APPLICABLE
}
