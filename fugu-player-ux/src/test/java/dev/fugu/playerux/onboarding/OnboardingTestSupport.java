package dev.fugu.playerux.onboarding;

import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.state.OperationStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/** Shared fakes for the B-239 onboarding unit tests (no Minecraft server required). */
final class OnboardingTestSupport {

    private OnboardingTestSupport() {}

    static OperationService.OperationResult ok(boolean replay) {
        return OperationService.OperationResult.ok(
                new OperationId("op-onboarding-1"), OperationStatus.COMMITTED, "ent-1", replay);
    }

    static OperationService.OperationResult error(FuguErrorCode code) {
        return OperationService.OperationResult.error(code);
    }

    static final class FakeEffects implements OnboardingPorts.Effects {
        final List<UUID> snapshots = new ArrayList<>();
        final List<String> welcomeOffers = new ArrayList<>();
        final List<Boolean> celebrates = new ArrayList<>();
        final List<Integer> toastOffers = new ArrayList<>();
        final Map<UUID, List<String>> chats = new ConcurrentHashMap<>();
        /** Players treated as offline: deliveries to them fail and record nothing. */
        final java.util.Set<UUID> offline = ConcurrentHashMap.newKeySet();
        /** Online players who have not registered the onboarding S2C channel yet. */
        final java.util.Set<UUID> unregistered = ConcurrentHashMap.newKeySet();

        @Override
        public void sendSnapshot(UUID playerId) {
            snapshots.add(playerId);
        }

        @Override
        public void sendWelcomeOffer(UUID playerId, int reason) {
            welcomeOffers.add(playerId + ":" + reason);
        }

        @Override
        public boolean canSendCelebrate(UUID playerId) {
            return !offline.contains(playerId) && !unregistered.contains(playerId);
        }

        @Override
        public boolean sendCelebrate(UUID playerId, boolean rewardGranted) {
            if (!canSendCelebrate(playerId)) {
                return false;
            }
            celebrates.add(rewardGranted);
            return true;
        }

        @Override
        public void sendToastOffer(UUID playerId, int toastId) {
            toastOffers.add(toastId);
        }

        @Override
        public boolean say(UUID playerId, String message) {
            if (offline.contains(playerId)) {
                return false;
            }
            chats.computeIfAbsent(playerId, k -> new ArrayList<>()).add(message);
            return true;
        }

        List<String> chatsOf(UUID playerId) {
            return chats.getOrDefault(playerId, List.of());
        }
    }

    /** Inline task port; laterAsync tasks are recorded for manual, deterministic execution. */
    static final class FakeTasks implements OnboardingPorts.TaskPort {
        record Later(long delayMs, Runnable task) {}

        final List<Later> later = new ArrayList<>();

        @Override
        public void async(Runnable task) {
            task.run();
        }

        @Override
        public void sync(Runnable task) {
            task.run();
        }

        @Override
        public void laterAsync(Runnable task, long delayMs) {
            later.add(new Later(delayMs, task));
        }

        boolean runNextLater() {
            if (later.isEmpty()) {
                return false;
            }
            Later next = later.remove(0);
            next.task().run();
            return true;
        }
    }

    static final class FakeCombatProbe implements OnboardingPorts.CombatProbe {
        boolean available = true;
        boolean selected;
        boolean combatMode;
        boolean inCombat;
        boolean boom;
        final java.util.concurrent.atomic.AtomicInteger availableCalls =
                new java.util.concurrent.atomic.AtomicInteger();

        @Override
        public boolean available() {
            availableCalls.incrementAndGet();
            return available;
        }

        @Override
        public boolean hasSelectedClass(UUID playerId) {
            if (boom) {
                throw new IllegalStateException("probe boom");
            }
            return selected;
        }

        @Override
        public boolean isCombatMode(UUID playerId) {
            if (boom) {
                throw new IllegalStateException("probe boom");
            }
            return combatMode;
        }

        @Override
        public boolean isInCombat(UUID playerId) {
            return inCombat;
        }
    }

    static final class FakeTraderProbe implements OnboardingPorts.TraderProbe {
        boolean available = true;
        boolean anyUnlocked;
        /** When set, returned verbatim (lets tests hold a query in flight). */
        CompletableFuture<Boolean> pendingFuture;
        final java.util.concurrent.atomic.AtomicInteger calls =
                new java.util.concurrent.atomic.AtomicInteger();

        @Override
        public boolean available() {
            return available;
        }

        @Override
        public CompletableFuture<Boolean> anyUnlocked(UUID playerId) {
            calls.incrementAndGet();
            return pendingFuture != null
                    ? pendingFuture
                    : CompletableFuture.completedFuture(anyUnlocked);
        }
    }

    record GrantRequest(UUID playerId, String idempotencyKey, String payload, String currencyId) {}

    static final class FakeRewardGateway implements OnboardingPorts.RewardGateway {
        final List<GrantRequest> requests = new ArrayList<>();
        final List<OperationService.OperationResult> script = new ArrayList<>();
        boolean returnNull;
        Runnable onGrant = () -> {};

        @Override
        public OperationService.OperationResult grant(
                UUID playerId, String idempotencyKey, String payloadJson, String currencyId) {
            onGrant.run();
            requests.add(new GrantRequest(playerId, idempotencyKey, payloadJson, currencyId));
            if (returnNull) {
                return null;
            }
            if (!script.isEmpty()) {
                return script.remove(0);
            }
            return OnboardingTestSupport.ok(false);
        }
    }
}
