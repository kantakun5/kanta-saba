package dev.fugu.api.blocks;

/** A transfer-relevant action evaluated advisorially by {@link CustomBlockService}. */
public enum TransferAction {
    LIST,
    DELIST,
    BUY,
    SELL,
    TRANSFER_OWNERSHIP,
    DELIVER,
    RECEIVE
}
