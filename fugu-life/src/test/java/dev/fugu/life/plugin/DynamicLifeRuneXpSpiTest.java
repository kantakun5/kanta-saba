package dev.fugu.life.plugin;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import dev.fugu.api.combat.LifeRuneXpSpi;

/**
 * Late-binding rune XP forwarder: delegation, absence, failure safety, and the
 * Slice 2A main-thread hop for off-thread (DB executor) grants.
 */
class DynamicLifeRuneXpSpiTest {

    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final Logger LOGGER =
            Logger.getLogger(DynamicLifeRuneXpSpiTest.class.getName());

    private static final class RecordingProvider implements LifeRuneXpSpi {
        UUID playerId;
        long baseXp;
        String sourceKey;
        String operationId;
        int calls;

        @Override
        public void grantLifeRuneXp(UUID playerId, long baseXp, String sourceKey,
                                    String operationId) {
            this.playerId = playerId;
            this.baseXp = baseXp;
            this.sourceKey = sourceKey;
            this.operationId = operationId;
            calls++;
        }
    }

    @Test
    void delegatesToCurrentlyRegisteredProviderPerCall() {
        RecordingProvider first = new RecordingProvider();
        RecordingProvider second = new RecordingProvider();
        AtomicInteger supplierCalls = new AtomicInteger(0);
        LifeRuneXpSpi[] current = {first};
        DynamicLifeRuneXpSpi dynamic = new DynamicLifeRuneXpSpi(() -> {
            supplierCalls.incrementAndGet();
            return current[0];
        });
        dynamic.grantLifeRuneXp(PLAYER, 42L, "life_quest", "op-1");
        assertEquals(1, first.calls);
        assertEquals(PLAYER, first.playerId);
        assertEquals(42L, first.baseXp);
        assertEquals("life_quest", first.sourceKey);
        assertEquals("op-1", first.operationId);
        // Provider registration changes are picked up on the very next call.
        current[0] = second;
        dynamic.grantLifeRuneXp(PLAYER, 7L, "life_quest", "op-2");
        assertEquals(1, second.calls);
        assertEquals(1, first.calls);
        assertEquals(2, supplierCalls.get());
    }

    @Test
    void missingProviderIsASafeNoOp() {
        DynamicLifeRuneXpSpi dynamic = new DynamicLifeRuneXpSpi(() -> null);
        assertDoesNotThrow(() -> dynamic.grantLifeRuneXp(PLAYER, 10L, "life_quest", "op-1"));
        DynamicLifeRuneXpSpi nullSupplier = new DynamicLifeRuneXpSpi((java.util.function.Supplier<LifeRuneXpSpi>) null);
        assertDoesNotThrow(() -> nullSupplier.grantLifeRuneXp(PLAYER, 10L, "life_quest", "op-2"));
    }

    @Test
    void providerFailuresAreSwallowed() {
        LifeRuneXpSpi throwing = new LifeRuneXpSpi() {
            @Override
            public void grantLifeRuneXp(UUID playerId, long baseXp, String sourceKey,
                                        String operationId) {
                throw new IllegalStateException("combat tree unavailable");
            }
        };
        DynamicLifeRuneXpSpi dynamic = new DynamicLifeRuneXpSpi(() -> throwing);
        assertDoesNotThrow(() -> dynamic.grantLifeRuneXp(PLAYER, 10L, "life_quest", "op-1"));
        DynamicLifeRuneXpSpi brokenLookup = new DynamicLifeRuneXpSpi(() -> {
            throw new IllegalStateException("services down");
        });
        assertDoesNotThrow(() -> brokenLookup.grantLifeRuneXp(PLAYER, 10L, "life_quest", "op-2"));
    }

    @Test
    void selfReferenceDoesNotRecurse() {
        DynamicLifeRuneXpSpi[] self = new DynamicLifeRuneXpSpi[1];
        self[0] = new DynamicLifeRuneXpSpi(() -> self[0]);
        assertDoesNotThrow(() -> self[0].grantLifeRuneXp(PLAYER, 10L, "life_quest", "op-1"));
    }

    @Test
    void offMainThreadGrantIsQueuedUntilMainThreadRunsIt() {
        RecordingProvider provider = new RecordingProvider();
        List<Runnable> queued = new ArrayList<>();
        DynamicLifeRuneXpSpi dynamic = new DynamicLifeRuneXpSpi(
                () -> provider, () -> false, queued::add, LOGGER);
        dynamic.grantLifeRuneXp(PLAYER, 33L, "life_quest", "op-1");
        assertEquals(0, provider.calls);
        assertEquals(1, queued.size());
        queued.get(0).run();
        assertEquals(1, provider.calls);
        assertEquals(PLAYER, provider.playerId);
        assertEquals(33L, provider.baseXp);
        assertEquals("life_quest", provider.sourceKey);
        assertEquals("op-1", provider.operationId);
    }

    @Test
    void offMainThreadResolvesProviderAtExecutionTime() {
        RecordingProvider first = new RecordingProvider();
        RecordingProvider second = new RecordingProvider();
        LifeRuneXpSpi[] current = {first};
        List<Runnable> queued = new ArrayList<>();
        DynamicLifeRuneXpSpi dynamic = new DynamicLifeRuneXpSpi(
                () -> current[0], () -> false, queued::add, LOGGER);
        dynamic.grantLifeRuneXp(PLAYER, 11L, "life_quest", "op-1");
        // Registration changes while the hop is queued are picked up when it runs.
        current[0] = second;
        queued.get(0).run();
        assertEquals(0, first.calls);
        assertEquals(1, second.calls);
    }

    @Test
    void mainThreadGrantDelegatesImmediatelyWithoutQueueing() {
        RecordingProvider provider = new RecordingProvider();
        List<Runnable> queued = new ArrayList<>();
        DynamicLifeRuneXpSpi dynamic = new DynamicLifeRuneXpSpi(
                () -> provider, () -> true, queued::add, LOGGER);
        dynamic.grantLifeRuneXp(PLAYER, 21L, "life_quest", "op-1");
        assertEquals(1, provider.calls);
        assertTrue(queued.isEmpty());
    }

    @Test
    void mainThreadHopFailureFallsBackToDirectDelegation() {
        RecordingProvider provider = new RecordingProvider();
        Consumer<Runnable> brokenScheduler = task -> {
            throw new IllegalStateException("plugin disabled");
        };
        DynamicLifeRuneXpSpi dynamic = new DynamicLifeRuneXpSpi(
                () -> provider, () -> false, brokenScheduler, LOGGER);
        assertDoesNotThrow(() -> dynamic.grantLifeRuneXp(PLAYER, 5L, "life_quest", "op-1"));
        assertEquals(1, provider.calls);
        assertEquals(5L, provider.baseXp);
        assertEquals("op-1", provider.operationId);
    }

    @Test
    void offMainThreadProviderFailureIsSwallowedWhenTaskRuns() {
        LifeRuneXpSpi throwing = new LifeRuneXpSpi() {
            @Override
            public void grantLifeRuneXp(UUID playerId, long baseXp, String sourceKey,
                                        String operationId) {
                throw new IllegalStateException("combat tree unavailable");
            }
        };
        List<Runnable> queued = new ArrayList<>();
        DynamicLifeRuneXpSpi dynamic = new DynamicLifeRuneXpSpi(
                () -> throwing, () -> false, queued::add, LOGGER);
        dynamic.grantLifeRuneXp(PLAYER, 10L, "life_quest", "op-1");
        assertEquals(1, queued.size());
        assertDoesNotThrow(() -> queued.get(0).run());
    }

    @Test
    void nullSeamsFallBackToImmediateDelegation() {
        RecordingProvider provider = new RecordingProvider();
        DynamicLifeRuneXpSpi dynamic = new DynamicLifeRuneXpSpi(
                () -> provider, null, null, null);
        assertDoesNotThrow(() -> dynamic.grantLifeRuneXp(PLAYER, 9L, "life_quest", "op-1"));
        assertEquals(1, provider.calls);
    }
}
