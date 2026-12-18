package dev.fugu.blocks.compat;

import dev.fugu.contracts.blocks.CustomBlockContract;

/**
 * Currency-configuration gate (B-233b design 1.1, APR-15): the economy path opens only
 * when the runtime-supplied {@code FuguCorePlugin} class is the expected one AND its
 * configured currency is exactly {@code fugu_coin} with {@code scale = 2}. Every other
 * combination (class missing/wrong loader, unknown id, wrong scale) closes all economy
 * paths fail-closed.
 *
 * <p>{@code sameClassSupplied} is a plain boolean fact from the plugin lane so this
 * classifier stays free of core-plugin types and unit-testable without a server.
 */
public final class CoreCurrencyConfigGate {
    private CoreCurrencyConfigGate() {}

    public enum Decision {
        ECONOMY_OPEN,
        ECONOMY_CLOSED_FAIL_CLOSED
    }

    public static Decision classify(boolean sameClassSupplied, String currencyIdValue, int currencyScale) {
        if (!sameClassSupplied) {
            return Decision.ECONOMY_CLOSED_FAIL_CLOSED;
        }
        if (!CustomBlockContract.CURRENCY_ID.value().equals(currencyIdValue)) {
            return Decision.ECONOMY_CLOSED_FAIL_CLOSED;
        }
        if (currencyScale != CustomBlockContract.CURRENCY_SCALE) {
            return Decision.ECONOMY_CLOSED_FAIL_CLOSED;
        }
        return Decision.ECONOMY_OPEN;
    }

    public static boolean isEconomyOpen(Decision decision) {
        return decision == Decision.ECONOMY_OPEN;
    }
}
