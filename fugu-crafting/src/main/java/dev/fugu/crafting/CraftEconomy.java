package dev.fugu.crafting;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** Abstraction over FuguCore economy so FuguCrafting loads safely when FuguCore.jar is absent. */
interface CraftEconomy {
    boolean isAvailable();

    Optional<Long> balanceMinor(UUID playerId);

    void chargeSinkAsync(
            UUID payer,
            long minor,
            String reason,
            String idemSuffix,
            Consumer<CraftEconomyClient.ChargeOutcome> onMainThread);

    CompletableFuture<Boolean> refundSinkAsync(
            UUID playerId, long minor, String reason, String idemSuffix);

    static CraftEconomy noop() {
        return Noop.INSTANCE;
    }

    final class Noop implements CraftEconomy {
        static final Noop INSTANCE = new Noop();

        private Noop() {}

        @Override
        public boolean isAvailable() {
            return false;
        }

        @Override
        public Optional<Long> balanceMinor(UUID playerId) {
            return Optional.empty();
        }

        @Override
        public void chargeSinkAsync(
                UUID payer,
                long minor,
                String reason,
                String idemSuffix,
                Consumer<CraftEconomyClient.ChargeOutcome> onMainThread) {
            if (onMainThread != null) {
                onMainThread.accept(CraftEconomyClient.ChargeOutcome.CORE_INACTIVE);
            }
        }

        @Override
        public CompletableFuture<Boolean> refundSinkAsync(
                UUID playerId, long minor, String reason, String idemSuffix) {
            return CompletableFuture.completedFuture(false);
        }
    }
}
