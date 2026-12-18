package dev.fugu.life.plugin;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import dev.fugu.api.combat.LifeRuneXpSpi;

/** Late-binding rune XP forwarder: delegation, absence and failure safety. */
class DynamicLifeRuneXpSpiTest {

    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000001");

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
}
