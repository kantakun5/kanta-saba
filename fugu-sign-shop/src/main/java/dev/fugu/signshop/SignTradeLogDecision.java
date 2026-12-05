package dev.fugu.signshop;

import java.math.BigInteger;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * Sign-shop rows exist only after capture. Manual wash-trade outliers (< 1.00 coin or outside
 * 0.2x..5.0x of Oracle reference price) are excluded from item_trade_log (H-19).
 */
final class SignTradeLogDecision {
    static final long MIN_MANUAL_LOG_AMOUNT_MINOR = 100L;
    static final long WASH_BAND_FACTOR = 5L;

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

    static Optional<Row> afterCapture(
            boolean captureOk,
            String direction,
            String targetId,
            int quantity,
            long amountMinor,
            PricingMode pricingMode,
            OptionalLong oracleUnitMinor) {
        Optional<Row> base = afterCapture(captureOk, direction, targetId, quantity, amountMinor);
        if (base.isEmpty()) {
            return Optional.empty();
        }
        if (amountMinor <= 0L) {
            return Optional.empty();
        }
        if (pricingMode == PricingMode.MANUAL) {
            long unitMinor = amountMinor / quantity;
            if (unitMinor < MIN_MANUAL_LOG_AMOUNT_MINOR) {
                return Optional.empty();
            }
            if (oracleUnitMinor != null && oracleUnitMinor.isPresent()) {
                long ref = oracleUnitMinor.getAsLong();
                if (ref > 0L && !withinWashBand(unitMinor, ref)) {
                    return Optional.empty();
                }
            }
        }
        return base;
    }

    static boolean withinWashBand(long unitMinor, long oracleUnitMinor) {
        if (unitMinor <= 0L || oracleUnitMinor <= 0L) {
            return false;
        }
        BigInteger unit = BigInteger.valueOf(unitMinor);
        BigInteger oracle = BigInteger.valueOf(oracleUnitMinor);
        BigInteger factor = BigInteger.valueOf(WASH_BAND_FACTOR);
        // unit >= oracle / 5  <=>  unit * 5 >= oracle
        boolean aboveMin = unit.multiply(factor).compareTo(oracle) >= 0;
        // unit <= oracle * 5
        boolean belowMax = unit.compareTo(oracle.multiply(factor)) <= 0;
        return aboveMin && belowMax;
    }
}
