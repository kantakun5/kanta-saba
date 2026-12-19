package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.combat.BossElement;
import dev.fugu.api.combat.BossStanceRegistry;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * {@link HuntBossKit} の体勢配線テスト（plugin=null の軽量キット）。
 * bossOrNull は Bukkit サーバ不在でも当たる経路を避ける（崩し通知の boss 取得はキット側で保護）。
 */
class HuntBossKitStanceTest {

    @AfterEach
    void clearRegistry() {
        BossStanceRegistry.clearAll();
    }

    private static HuntBossKit newKit(HuntKitKind kind, UUID bossId, AtomicLong mono) {
        HuntBossKit kit =
                new HuntBossKit(null, null, "stance-test", bossId, List.of(), id -> true, kind);
        kit.stanceBridge().setClock(mono::get, () -> mono.get() * 1_000_000L);
        return kit;
    }

    private static Player playerProxy(UUID id) {
        return (Player)
                Proxy.newProxyInstance(
                        HuntBossKitStanceTest.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) -> {
                            if ("getUniqueId".equals(method.getName())) {
                                return id;
                            }
                            return defaultValue(method.getReturnType());
                        });
    }

    private static LivingEntity bossProxy(UUID id) {
        return (LivingEntity)
                Proxy.newProxyInstance(
                        HuntBossKitStanceTest.class.getClassLoader(),
                        new Class<?>[] {LivingEntity.class},
                        (proxy, method, args) -> {
                            if ("getUniqueId".equals(method.getName())) {
                                return id;
                            }
                            return defaultValue(method.getReturnType());
                        });
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == char.class) {
            return 0;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0.0f;
        }
        if (type == double.class) {
            return 0.0d;
        }
        return null;
    }

    @Test
    void nonAshvaldHitAccumulatesWeaknessAndPublishesView() {
        UUID bossId = UUID.randomUUID();
        AtomicLong mono = new AtomicLong(1_000L);
        HuntBossKit kit = newKit(HuntKitKind.NIKILLUM, bossId, mono);
        Player attacker = playerProxy(UUID.randomUUID());
        LivingEntity boss = bossProxy(bossId);

        kit.onBossStanceHit(attacker, boss, BossElement.LIGHTNING);
        assertEquals(4.0d, kit.stanceBridge().progress(mono.get()), 1.0e-9d);
        assertEquals(1.0d, kit.incomingMultiplier(), 1.0e-9d);

        kit.onBossStanceHit(attacker, boss, null);
        assertEquals(6.0d, kit.stanceBridge().progress(mono.get()), 1.0e-9d);

        // 非弱点元素でも通常 +2。
        kit.onBossStanceHit(attacker, boss, BossElement.FIRE);
        assertEquals(8.0d, kit.stanceBridge().progress(mono.get()), 1.0e-9d);

        kit.publishStanceView();
        var view = BossStanceRegistry.find(bossId);
        assertTrue(view.isPresent());
        assertEquals(BossElement.LIGHTNING, view.get().weakness());
        assertEquals(8.0d, view.get().progress(), 1.0e-9d);
        assertFalse(view.get().displayOnly());
    }

    @Test
    void justDodgeAndCounterAccumulateTwelveEach() {
        UUID bossId = UUID.randomUUID();
        AtomicLong mono = new AtomicLong(1_000L);
        HuntBossKit kit = newKit(HuntKitKind.CHOGATH, bossId, mono);
        Player player = playerProxy(UUID.randomUUID());

        kit.onPlayerJustDodged(player);
        assertEquals(12.0d, kit.stanceBridge().progress(mono.get()), 1.0e-9d);
        kit.onStanceCounter();
        assertEquals(24.0d, kit.stanceBridge().progress(mono.get()), 1.0e-9d);
    }

    @Test
    void breakAtHundredMultiplierIsOnePointFive() {
        UUID bossId = UUID.randomUUID();
        AtomicLong mono = new AtomicLong(1_000L);
        HuntBossKit kit = newKit(HuntKitKind.GLACIES_MECH, bossId, mono);
        Player attacker = playerProxy(UUID.randomUUID());
        LivingEntity boss = bossProxy(bossId);

        for (int i = 0; i < 25; i++) {
            kit.onBossStanceHit(attacker, boss, BossElement.FIRE);
        }
        assertTrue(kit.stanceBridge().isBroken(mono.get()));
        assertEquals(1.5d, kit.incomingMultiplier(), 1.0e-9d);
    }

    @Test
    void ashvaldKitNeverAccumulatesCommonStance() {
        UUID bossId = UUID.randomUUID();
        AtomicLong mono = new AtomicLong(1_000L);
        HuntBossKit kit = newKit(HuntKitKind.ASHVALD, bossId, mono);
        Player attacker = playerProxy(UUID.randomUUID());
        LivingEntity boss = bossProxy(bossId);

        kit.onBossStanceHit(attacker, boss, BossElement.NATURE);
        kit.onPlayerJustDodged(attacker);
        kit.onStanceCounter();
        assertEquals(0.0d, kit.stanceBridge().progress(mono.get()), 1.0e-9d);
        assertEquals(1.0d, kit.incomingMultiplier(), 1.0e-9d);
    }

    @Test
    void ashvaldPublishIsDisplayOnlyNatureView() {
        UUID bossId = UUID.randomUUID();
        AtomicLong mono = new AtomicLong(1_000L);
        HuntBossKit kit = newKit(HuntKitKind.ASHVALD, bossId, mono);

        kit.publishStanceView();
        var view = BossStanceRegistry.find(bossId);
        assertTrue(view.isPresent());
        assertEquals(BossElement.NATURE, view.get().weakness());
        assertTrue(view.get().displayOnly());
        assertEquals(0.0d, view.get().progress(), 1.0e-9d);
    }
}
