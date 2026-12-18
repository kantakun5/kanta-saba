package dev.fugu.playerux.onboarding;

import dev.fugu.api.operation.OperationService;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Dependency ports for {@link OnboardingService}. Production implementations live in
 * {@code OnboardingSpiBindings} / the Bukkit bridge; unit tests substitute fakes so the whole
 * onboarding state machine runs without a Minecraft server.
 */
public final class OnboardingPorts {

    private OnboardingPorts() {}

    /** Main-thread-only combat facts (Lane S {@code CombatOnboardingQuerySpi}, fail-closed). */
    public interface CombatProbe {
        /** Provider registered, providerId non-blank and providerGeneration &gt; 0. */
        boolean available();

        boolean hasSelectedClass(UUID playerId);

        boolean isCombatMode(UUID playerId);

        boolean isInCombat(UUID playerId);
    }

    /** Asynchronous trader-unlock facts (Core {@code TraderStateService}). */
    public interface TraderProbe {
        /** FuguVillagerBridge enabled and TraderStateService obtainable. */
        boolean available();

        /** True when any of the nine known traders is unlocked; never blocks the caller. */
        CompletableFuture<Boolean> anyUnlocked(UUID playerId);
    }

    /**
     * Core reward grant. Returns {@code null} when Core is not ACTIVE (temporary failure);
     * may throw, which the service also treats as temporary. Production implementation obtains
     * the {@code ControlContext} exactly like {@code EconomyClient.activeEconomy()} and calls
     * {@link OperationService#executeReward} off the main thread.
     */
    @FunctionalInterface
    public interface RewardGateway {
        OperationService.OperationResult grant(
                UUID playerId, String idempotencyKey, String payloadJson, String currencyId);
    }

    /**
     * Side effects with Bukkit objects (plugin messages / chat). Implemented by the bridge.
     * {@link #sendCelebrate} and {@link #say} report whether the message actually reached an
     * online player, so lifetime announcement flags are only consumed after confirmed delivery
     * (an offline resume at startup must not lose the celebration/completion chat). The chat
     * and the CELEBRATE S2C have separate flags: right after join the channel may not be
     * registered yet, so the chat can be delivered while the S2C still has to wait.
     */
    public interface Effects {
        void sendSnapshot(UUID playerId);

        void sendWelcomeOffer(UUID playerId, int reason);

        /** True when the player is online and listening on the onboarding S2C channel. */
        boolean canSendCelebrate(UUID playerId);

        boolean sendCelebrate(UUID playerId, boolean rewardGranted);

        void sendToastOffer(UUID playerId, int toastId);

        boolean say(UUID playerId, String message);
    }

    /** Scheduling port: Bukkit tasks in production, inline/manual in tests. */
    public interface TaskPort {
        void async(Runnable task);

        void sync(Runnable task);

        void laterAsync(Runnable task, long delayMs);
    }
}
