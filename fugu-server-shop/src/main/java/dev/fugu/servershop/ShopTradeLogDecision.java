package dev.fugu.servershop;

import java.util.Optional;

/** Final /shop material trades. A refund or a failed charge/reward produces no row. */
final class ShopTradeLogDecision {
    record Row(String targetId, String direction, int quantity, long amountMinor) {}

    private ShopTradeLogDecision() {}

    static Optional<Row> buy(
            boolean chargeOk, boolean playerOnline, String targetId, int quantity, long amountMinor) {
        if (!chargeOk || !playerOnline) {
            return Optional.empty();
        }
        return row("buy", targetId, quantity, amountMinor);
    }

    static Optional<Row> sell(boolean rewardOk, String targetId, int quantity, long amountMinor) {
        if (!rewardOk) {
            return Optional.empty();
        }
        return row("sell", targetId, quantity, amountMinor);
    }

    private static Optional<Row> row(String direction, String targetId, int quantity, long amountMinor) {
        if (targetId == null || targetId.isBlank() || quantity <= 0 || amountMinor < 0) {
            return Optional.empty();
        }
        return Optional.of(new Row(targetId, direction, quantity, amountMinor));
    }
}
