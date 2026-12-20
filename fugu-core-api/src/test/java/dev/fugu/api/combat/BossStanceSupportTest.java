package dev.fugu.api.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** {@link BossStanceRegistry} / {@link BossHitContext} / {@link BossStanceSignals} のテスト（B-275 §3.1・§3.3）。 */
class BossStanceSupportTest {

    @BeforeEach
    void setUp() {
        BossStanceRegistry.clearAll();
        BossStanceSignals.clearListeners();
        BossHitContext.clear();
    }

    @AfterEach
    void tearDown() {
        BossStanceRegistry.clearAll();
        BossStanceSignals.clearListeners();
        BossHitContext.clear();
    }

    private static BossStanceView view(String bossId) {
        return new BossStanceView(
                bossId, BossElement.FIRE, 10.0, 100.0, false, false, 1L, 0L, 0L);
    }

    @Test
    void Registryのpublish_find_remove_clearAll() {
        UUID id = UUID.randomUUID();
        assertTrue(BossStanceRegistry.find(id).isEmpty());
        BossStanceRegistry.publish(id, view("nikillum"));
        assertEquals(1, BossStanceRegistry.size());
        assertEquals("nikillum", BossStanceRegistry.find(id).orElseThrow().bossId());

        // 置換
        BossStanceRegistry.publish(id, view("chogath"));
        assertEquals(1, BossStanceRegistry.size());
        assertEquals("chogath", BossStanceRegistry.find(id).orElseThrow().bossId());

        assertTrue(BossStanceRegistry.remove(id));
        assertFalse(BossStanceRegistry.remove(id));
        assertTrue(BossStanceRegistry.find(id).isEmpty());

        BossStanceRegistry.publish(id, view("nikillum"));
        BossStanceRegistry.publish(UUID.randomUUID(), view("chogath"));
        assertEquals(2, BossStanceRegistry.size());
        BossStanceRegistry.clearAll();
        assertEquals(0, BossStanceRegistry.size());
    }

    @Test
    void Registryのnull扱い() {
        assertThrows(IllegalArgumentException.class,
                () -> BossStanceRegistry.publish(null, view("nikillum")));
        assertThrows(IllegalArgumentException.class,
                () -> BossStanceRegistry.publish(UUID.randomUUID(), null));
        assertTrue(BossStanceRegistry.find(null).isEmpty());
        assertFalse(BossStanceRegistry.remove(null));
        assertEquals(0, BossStanceRegistry.size());
    }

    @Test
    void HitContextの基本とネスト復元() {
        assertNull(BossHitContext.current());
        BossHitContext.run(BossElement.FIRE, () -> {
            assertEquals(BossElement.FIRE, BossHitContext.current());
            BossHitContext.run(BossElement.ICE, () ->
                    assertEquals(BossElement.ICE, BossHitContext.current()));
            assertEquals(BossElement.FIRE, BossHitContext.current());
            // null は「元素なし」で実行し、外側へ復元する。
            BossHitContext.run(null, () -> assertNull(BossHitContext.current()));
            assertEquals(BossElement.FIRE, BossHitContext.current());
        });
        assertNull(BossHitContext.current());
    }

    @Test
    void HitContextは例外時も復元する() {
        BossHitContext.run(BossElement.LIGHTNING, () -> {
            assertThrows(IllegalStateException.class, () ->
                    BossHitContext.run(BossElement.FIRE, () -> {
                        throw new IllegalStateException("boom");
                    }));
            assertEquals(BossElement.LIGHTNING, BossHitContext.current());
        });
        assertNull(BossHitContext.current());
    }

    @Test
    void HitContextのスレッド分離() throws Exception {
        AtomicReference<BossElement> inThread = new AtomicReference<>();
        AtomicReference<BossElement> threadAfter = new AtomicReference<>(BossElement.DARK);
        Thread thread = new Thread(() -> {
            BossHitContext.run(BossElement.ICE, () -> inThread.set(BossHitContext.current()));
            threadAfter.set(BossHitContext.current());
        });
        thread.start();
        thread.join();
        assertEquals(BossElement.ICE, inThread.get());
        assertNull(threadAfter.get());
        assertNull(BossHitContext.current());
    }

    @Test
    void Signalsの登録解除と重複防止() {
        List<String> calls = new ArrayList<>();
        BossStanceSignals.Listener listener = new BossStanceSignals.Listener() {
            @Override
            public void onJustDodge(UUID playerId, UUID sourceEntityId) {
                calls.add("dodge:" + playerId + ":" + sourceEntityId);
            }

            @Override
            public void onCounter(UUID playerId, UUID sourceEntityId) {
                calls.add("counter:" + playerId + ":" + sourceEntityId);
            }
        };
        UUID player = UUID.randomUUID();
        UUID source = UUID.randomUUID();

        BossStanceSignals.register(listener);
        BossStanceSignals.register(listener); // 重複防止
        BossStanceSignals.register(null); // 無視
        assertEquals(1, BossStanceSignals.listenerCount());

        BossStanceSignals.emitJustDodge(player, source);
        BossStanceSignals.emitCounter(player, source);
        assertEquals(List.of(
                "dodge:" + player + ":" + source,
                "counter:" + player + ":" + source), calls);

        BossStanceSignals.unregister(listener);
        BossStanceSignals.unregister(listener); // 未登録でも無視
        BossStanceSignals.unregister(null);
        assertEquals(0, BossStanceSignals.listenerCount());
        BossStanceSignals.emitJustDodge(player, source);
        assertEquals(2, calls.size());
    }

    @Test
    void Signalsのリスナー例外は隔離される() {
        List<UUID> received = new ArrayList<>();
        BossStanceSignals.Listener bad = new BossStanceSignals.Listener() {
            @Override
            public void onJustDodge(UUID playerId, UUID sourceEntityId) {
                throw new IllegalStateException("bad listener");
            }

            @Override
            public void onCounter(UUID playerId, UUID sourceEntityId) {
                throw new IllegalStateException("bad listener");
            }
        };
        BossStanceSignals.Listener good = new BossStanceSignals.Listener() {
            @Override
            public void onJustDodge(UUID playerId, UUID sourceEntityId) {
                received.add(playerId);
            }

            @Override
            public void onCounter(UUID playerId, UUID sourceEntityId) {
                received.add(sourceEntityId);
            }
        };
        BossStanceSignals.register(bad);
        BossStanceSignals.register(good);
        UUID player = UUID.randomUUID();
        UUID source = UUID.randomUUID();
        // 例外が発火側へ伝播しない。
        BossStanceSignals.emitJustDodge(player, source);
        BossStanceSignals.emitCounter(player, source);
        assertEquals(List.of(player, source), received);

        BossStanceSignals.clearListeners();
        assertEquals(0, BossStanceSignals.listenerCount());
        BossStanceSignals.emitJustDodge(player, source);
        assertEquals(2, received.size());
    }
}
