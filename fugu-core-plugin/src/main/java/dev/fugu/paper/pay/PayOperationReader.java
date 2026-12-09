package dev.fugu.paper.pay;

import dev.fugu.core.currency.CurrencyCore;
import java.util.Optional;

/**
 * Read-only Core operation lookup used to settle an UNKNOWN result. Implemented by
 * {@code CurrencyCore#lookupOperation}; it never writes, never creates an account and never sends.
 */
@FunctionalInterface
public interface PayOperationReader {
    Optional<CurrencyCore.OperationSnapshot> lookup(String idempotencyKey);

    /**
     * False only for a placeholder reader that cannot reach Core. Startup recovery must not declare
     * an intent failed when the lookup itself is unavailable.
     */
    default boolean available() {
        return true;
    }

    PayOperationReader NONE =
            new PayOperationReader() {
                @Override
                public Optional<CurrencyCore.OperationSnapshot> lookup(String idempotencyKey) {
                    return Optional.empty();
                }

                @Override
                public boolean available() {
                    return false;
                }
            };
}
