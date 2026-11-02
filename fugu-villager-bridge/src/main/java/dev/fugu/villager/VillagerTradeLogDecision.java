package dev.fugu.villager;

import java.util.Optional;

/** Villager rows are buys of the result item. Failed capture and failed exchange produce no row. */
final class VillagerTradeLogDecision {
    record Row(String targetId, String direction, int quantity, long amountMinor) {}

    private VillagerTradeLogDecision() {}

    static Optional<Row> afterCapture(boolean captureOk, String targetId, int quantity, long amountMinor) {
        if (!captureOk || targetId == null || targetId.isBlank() || quantity <= 0 || amountMinor < 0) {
            return Optional.empty();
        }
        return Optional.of(new Row(targetId, "buy", quantity, amountMinor));
    }

    static Optional<Row> afterItemOnly(boolean exchanged, String targetId, int quantity) {
        if (!exchanged) {
            return Optional.empty();
        }
        return afterCapture(true, targetId, quantity, 0L);
    }

    /** A player sold an item to a fixed trader. The coin amount is the gross sale value. */
    static Optional<Row> afterSale(String targetId, int quantity, long amountMinor) {
        if (targetId == null || targetId.isBlank() || quantity <= 0 || amountMinor < 0) {
            return Optional.empty();
        }
        return Optional.of(new Row(targetId, "sell", quantity, amountMinor));
    }
}
