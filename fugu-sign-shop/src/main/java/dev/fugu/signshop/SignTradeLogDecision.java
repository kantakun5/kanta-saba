package dev.fugu.signshop;

import java.util.Optional;

/** Sign-shop rows exist only after capture. Release and failed capture produce no row. */
final class SignTradeLogDecision {
    record Row(String targetId, String direction, int quantity, long amountMinor) {}

    private SignTradeLogDecision() {}

    static Optional<Row> afterCapture(
            boolean captureOk, String direction, String targetId, int quantity, long amountMinor) {
        if (!captureOk || (!"buy".equals(direction) && !"sell".equals(direction))) {
            return Optional.empty();
        }
        if (targetId == null || targetId.isBlank() || quantity <= 0 || amountMinor < 0) {
            return Optional.empty();
        }
        return Optional.of(new Row(targetId, direction, quantity, amountMinor));
    }
}
