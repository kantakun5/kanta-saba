package dev.fugu.combat.prep;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.combat.BossPrepService.Family;
import dev.fugu.api.combat.BossPrepService.Kind;
import dev.fugu.api.combat.BossPrepService.Snapshot;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** {@link BossPrepServiceImpl} の合成規則テスト（B-251 Slice 2 §2・§5）。 */
class BossPrepServiceImplTest {

    private static final double EPS = 1.0e-9;
    private static final long DUR = 60_000L;

    private record Fixture(BossPrepServiceImpl service, AtomicLong now) {}

    private static Fixture fixture() {
        AtomicLong now = new AtomicLong(1_000_000L);
        return new Fixture(new BossPrepServiceImpl(now::get), now);
    }

    @Test
    void 未知プレイヤーはNEUTRALでnullはNEUTRAL() {
        Fixture f = fixture();
        assertEquals(Snapshot.NEUTRAL, f.service().snapshot(UUID.randomUUID()));
        assertEquals(Snapshot.NEUTRAL, f.service().snapshot(null));
        assertFalse(f.service().isActive(UUID.randomUUID(), Kind.DISH_OFFENSE));
        assertFalse(f.service().isActive(null, Kind.DISH_OFFENSE));
        assertFalse(f.service().isActive(UUID.randomUUID(), null));
    }

    @Test
    void 与ダメは加算して1回乗算() {
        Fixture f = fixture();
        UUID player = UUID.randomUUID();
        assertTrue(f.service().apply(player, Kind.DISH_OFFENSE, 0.03, DUR));
        assertTrue(f.service().apply(player, Kind.POTION_OFFENSE, 0.05, DUR));
        assertEquals(1.08, f.service().snapshot(player).outgoingBossMultiplier(), EPS);
        assertTrue(f.service().apply(player, Kind.WHETSTONE, 0.05, DUR));
        assertEquals(1.13, f.service().snapshot(player).outgoingBossMultiplier(), EPS);
    }

    @Test
    void 被ダメは乗算して下限0_50でクランプ() {
        Fixture f = fixture();
        UUID player = UUID.randomUUID();
        assertTrue(f.service().apply(player, Kind.DISH_DEFENSE, 0.08, DUR));
        assertTrue(f.service().apply(player, Kind.POTION_DEFENSE, 0.06, DUR));
        assertEquals(0.92 * 0.94, f.service().snapshot(player).incomingBossMultiplier(), EPS);

        UUID clamped = UUID.randomUUID();
        assertTrue(f.service().apply(clamped, Kind.DISH_DEFENSE, 0.60, DUR));
        assertTrue(f.service().apply(clamped, Kind.POTION_DEFENSE, 0.50, DUR));
        assertEquals(0.50, f.service().snapshot(clamped).incomingBossMultiplier(), EPS);
    }

    @Test
    void 属性軽減は系統別で下限0_70() {
        Fixture f = fixture();
        UUID firePlayer = UUID.randomUUID();
        assertTrue(f.service().apply(firePlayer, Kind.DISH_ELEMENT_FIRE, 0.10, DUR));
        assertEquals(0.90, f.service().snapshot(firePlayer).fireDamageMultiplier(), EPS);
        assertEquals(1.0, f.service().snapshot(firePlayer).iceDamageMultiplier(), EPS);

        UUID icePlayer = UUID.randomUUID();
        assertTrue(f.service().apply(icePlayer, Kind.DISH_ELEMENT_ICE, 0.10, DUR));
        assertEquals(0.90, f.service().snapshot(icePlayer).iceDamageMultiplier(), EPS);
        assertEquals(1.0, f.service().snapshot(icePlayer).fireDamageMultiplier(), EPS);

        UUID floored = UUID.randomUUID();
        assertTrue(f.service().apply(floored, Kind.DISH_ELEMENT_FIRE, 0.50, DUR));
        assertEquals(0.70, f.service().snapshot(floored).fireDamageMultiplier(), EPS);
    }

    @Test
    void 状態異常時間は最も強い1つを採用() {
        Fixture f = fixture();
        UUID player = UUID.randomUUID();
        assertTrue(f.service().apply(player, Kind.DISH_STATUS, 0.15, DUR));
        assertTrue(f.service().apply(player, Kind.POTION_CLEANSE, 0.30, DUR));
        assertEquals(0.70, f.service().snapshot(player).statusDurationMultiplier(), EPS);

        UUID dishStronger = UUID.randomUUID();
        assertTrue(f.service().apply(dishStronger, Kind.DISH_STATUS, 0.40, DUR));
        assertTrue(f.service().apply(dishStronger, Kind.POTION_CLEANSE, 0.10, DUR));
        assertEquals(0.60, f.service().snapshot(dishStronger).statusDurationMultiplier(), EPS);
    }

    @Test
    void 耐久は乗算で下限0_25() {
        Fixture f = fixture();
        UUID player = UUID.randomUUID();
        assertTrue(f.service().apply(player, Kind.REINFORCE, 0.50, DUR));
        assertEquals(0.50, f.service().snapshot(player).armorDurabilityMultiplier(), EPS);

        UUID floored = UUID.randomUUID();
        assertTrue(f.service().apply(floored, Kind.REINFORCE, 0.90, DUR));
        assertEquals(0.25, f.service().snapshot(floored).armorDurabilityMultiplier(), EPS);
    }

    @Test
    void 王殺し霊薬は同時1系統のみで旧を解除() {
        Fixture f = fixture();
        UUID player = UUID.randomUUID();
        assertTrue(f.service().apply(player, Kind.POTION_OFFENSE, 0.05, DUR));
        assertTrue(f.service().apply(player, Kind.POTION_DEFENSE, 0.08, DUR));
        assertFalse(f.service().isActive(player, Kind.POTION_OFFENSE));
        assertTrue(f.service().isActive(player, Kind.POTION_DEFENSE));
        Snapshot s = f.service().snapshot(player);
        assertEquals(1.0, s.outgoingBossMultiplier(), EPS);
        assertEquals(0.92, s.incomingBossMultiplier(), EPS);
    }

    @Test
    void 料理は同時1系統のみで旧DISHを解除() {
        Fixture f = fixture();
        UUID player = UUID.randomUUID();
        assertTrue(f.service().apply(player, Kind.DISH_OFFENSE, 0.03, DUR));
        assertTrue(f.service().apply(player, Kind.DISH_DEFENSE, 0.08, DUR));
        assertFalse(f.service().isActive(player, Kind.DISH_OFFENSE));
        Snapshot s = f.service().snapshot(player);
        assertEquals(1.0, s.outgoingBossMultiplier(), EPS);
        assertEquals(0.92, s.incomingBossMultiplier(), EPS);
    }

    @Test
    void 砥石と補強は各1枠で上書きされ他系統と併用可() {
        Fixture f = fixture();
        UUID player = UUID.randomUUID();
        assertTrue(f.service().apply(player, Kind.WHETSTONE, 0.03, DUR));
        assertTrue(f.service().apply(player, Kind.WHETSTONE, 0.05, DUR));
        assertTrue(f.service().apply(player, Kind.REINFORCE, 0.50, DUR));
        assertTrue(f.service().apply(player, Kind.DISH_OFFENSE, 0.03, DUR));
        Snapshot s = f.service().snapshot(player);
        // 同種の再適用は加算せず上書き（0.05 のみ + 料理 0.03）
        assertEquals(1.08, s.outgoingBossMultiplier(), EPS);
        assertEquals(0.50, s.armorDurabilityMultiplier(), EPS);
    }

    @Test
    void 期限切れでsnapshotとisActiveから除外() {
        Fixture f = fixture();
        UUID player = UUID.randomUUID();
        long start = f.now().get();
        assertTrue(f.service().apply(player, Kind.DISH_OFFENSE, 0.03, 1_000L));
        f.now().set(start + 999L);
        assertTrue(f.service().isActive(player, Kind.DISH_OFFENSE));
        f.now().set(start + 1_000L);
        assertFalse(f.service().isActive(player, Kind.DISH_OFFENSE));
        assertEquals(Snapshot.NEUTRAL, f.service().snapshot(player));
    }

    @Test
    void applyは期限を延長せず上書き時刻から数える() {
        Fixture f = fixture();
        UUID player = UUID.randomUUID();
        long start = f.now().get();
        assertTrue(f.service().apply(player, Kind.WHETSTONE, 0.05, 1_000L));
        f.now().set(start + 900L);
        assertTrue(f.service().apply(player, Kind.WHETSTONE, 0.05, 1_000L));
        f.now().set(start + 1_500L);
        assertTrue(f.service().isActive(player, Kind.WHETSTONE));
        f.now().set(start + 1_900L);
        assertFalse(f.service().isActive(player, Kind.WHETSTONE));
    }

    @Test
    void clearで全解除されnullでも例外なし() {
        Fixture f = fixture();
        UUID player = UUID.randomUUID();
        assertTrue(f.service().apply(player, Kind.DISH_OFFENSE, 0.03, DUR));
        assertTrue(f.service().apply(player, Kind.POTION_DEFENSE, 0.08, DUR));
        f.service().noteBossCombat(player);
        f.service().clear(player);
        assertEquals(Snapshot.NEUTRAL, f.service().snapshot(player));
        assertFalse(f.service().isActive(player, Kind.DISH_OFFENSE));
        assertFalse(f.service().isBossCombatRecent(player));
        f.service().clear(player);
        f.service().clear(null);
    }

    @Test
    void 値域外はfalseで既存効果を壊さない() {
        Fixture f = fixture();
        UUID player = UUID.randomUUID();
        assertTrue(f.service().apply(player, Kind.DISH_OFFENSE, 0.03, DUR));
        assertFalse(f.service().apply(player, Kind.DISH_OFFENSE, -0.01, DUR));
        assertFalse(f.service().apply(player, Kind.DISH_OFFENSE, 1.01, DUR));
        assertFalse(f.service().apply(player, Kind.DISH_OFFENSE, Double.NaN, DUR));
        assertFalse(f.service().apply(player, Kind.DISH_OFFENSE, Double.POSITIVE_INFINITY, DUR));
        assertFalse(f.service().apply(player, Kind.DISH_OFFENSE, 0.05, 0L));
        assertFalse(f.service().apply(player, Kind.DISH_OFFENSE, 0.05, -1L));
        assertFalse(f.service().apply(player, Kind.DISH_OFFENSE, 0.05, 3_600_001L));
        assertFalse(f.service().apply(null, Kind.DISH_OFFENSE, 0.05, DUR));
        assertFalse(f.service().apply(player, null, 0.05, DUR));
        assertEquals(1.03, f.service().snapshot(player).outgoingBossMultiplier(), EPS);
    }

    @Test
    void 値域境界は受理される() {
        Fixture f = fixture();
        UUID player = UUID.randomUUID();
        assertTrue(f.service().apply(player, Kind.DISH_OFFENSE, 0.0, 1L));
        assertTrue(f.service().apply(player, Kind.WHETSTONE, 1.0, 3_600_000L));
        assertEquals(2.0, f.service().snapshot(player).outgoingBossMultiplier(), EPS);
    }

    @Test
    void ボス戦闘ウィンドウは10秒で切れる() {
        Fixture f = fixture();
        UUID player = UUID.randomUUID();
        assertFalse(f.service().isBossCombatRecent(player));
        long start = f.now().get();
        f.service().noteBossCombat(player);
        assertTrue(f.service().isBossCombatRecent(player));
        f.now().set(start + 10_000L);
        assertTrue(f.service().isBossCombatRecent(player));
        f.now().set(start + 10_001L);
        assertFalse(f.service().isBossCombatRecent(player));
        assertFalse(f.service().isBossCombatRecent(null));
    }

    @Test
    void 複合料理2効果が同時に有効で別料理で両方消える() {
        Fixture f = fixture();
        UUID player = UUID.randomUUID();
        // 紅蓮の炭火焼き相当: 炎ダメージ -10% + ボス与ダメ +3%
        assertTrue(f.service().applyFamily(
                player, Family.DISH,
                Map.of(Kind.DISH_ELEMENT_FIRE, 0.10, Kind.DISH_OFFENSE, 0.03), DUR));
        assertTrue(f.service().isActive(player, Kind.DISH_ELEMENT_FIRE));
        assertTrue(f.service().isActive(player, Kind.DISH_OFFENSE));
        Snapshot s = f.service().snapshot(player);
        assertEquals(0.90, s.fireDamageMultiplier(), EPS);
        assertEquals(1.03, s.outgoingBossMultiplier(), EPS);

        // 別料理を適用すると旧料理の両方が消える（1枠 = 1皿）
        assertTrue(f.service().applyFamily(
                player, Family.DISH, Map.of(Kind.DISH_DEFENSE, 0.08), DUR));
        assertFalse(f.service().isActive(player, Kind.DISH_ELEMENT_FIRE));
        assertFalse(f.service().isActive(player, Kind.DISH_OFFENSE));
        Snapshot replaced = f.service().snapshot(player);
        assertEquals(1.0, replaced.fireDamageMultiplier(), EPS);
        assertEquals(1.0, replaced.outgoingBossMultiplier(), EPS);
        assertEquals(0.92, replaced.incomingBossMultiplier(), EPS);
    }

    @Test
    void 深淵の霊薬2効果が同時に有効() {
        Fixture f = fixture();
        UUID player = UUID.randomUUID();
        // 深淵の霊薬相当: 被ダメ -6% + 与ダメ +3%
        assertTrue(f.service().applyFamily(
                player, Family.POTION,
                Map.of(Kind.POTION_DEFENSE, 0.06, Kind.POTION_OFFENSE, 0.03), DUR));
        Snapshot s = f.service().snapshot(player);
        assertEquals(0.94, s.incomingBossMultiplier(), EPS);
        assertEquals(1.03, s.outgoingBossMultiplier(), EPS);
    }

    @Test
    void 料理と霊薬は共存し片方の入れ替えで他方は消えない() {
        Fixture f = fixture();
        UUID player = UUID.randomUUID();
        assertTrue(f.service().applyFamily(
                player, Family.DISH,
                Map.of(Kind.DISH_ELEMENT_ICE, 0.10, Kind.DISH_STATUS, 0.25), DUR));
        assertTrue(f.service().applyFamily(
                player, Family.POTION,
                Map.of(Kind.POTION_DEFENSE, 0.06, Kind.POTION_OFFENSE, 0.03), DUR));
        Snapshot both = f.service().snapshot(player);
        assertEquals(0.90, both.iceDamageMultiplier(), EPS);
        assertEquals(0.75, both.statusDurationMultiplier(), EPS);
        assertEquals(0.94, both.incomingBossMultiplier(), EPS);
        assertEquals(1.03, both.outgoingBossMultiplier(), EPS);

        // 新しい霊薬は料理に触れない（ただし状態異常は最強の浄化30%が優先される）
        assertTrue(f.service().applyFamily(
                player, Family.POTION, Map.of(Kind.POTION_CLEANSE, 0.30), DUR));
        assertTrue(f.service().isActive(player, Kind.DISH_ELEMENT_ICE));
        assertFalse(f.service().isActive(player, Kind.POTION_OFFENSE));
        assertEquals(0.70, f.service().snapshot(player).statusDurationMultiplier(), EPS);
    }

    @Test
    void apply単体はFamily相当に委譲され砥石は解除しない() {
        Fixture f = fixture();
        UUID player = UUID.randomUUID();
        assertTrue(f.service().applyFamily(
                player, Family.DISH,
                Map.of(Kind.DISH_ELEMENT_FIRE, 0.10, Kind.DISH_OFFENSE, 0.03), DUR));
        // 単体 apply は単要素 Family として旧 DISH 全解除
        assertTrue(f.service().apply(player, Kind.DISH_DEFENSE, 0.08, DUR));
        assertFalse(f.service().isActive(player, Kind.DISH_ELEMENT_FIRE));
        assertFalse(f.service().isActive(player, Kind.DISH_OFFENSE));
        assertTrue(f.service().isActive(player, Kind.DISH_DEFENSE));

        // 砥石/補強（個別枠）は Family を解除しない
        assertTrue(f.service().applyFamily(
                player, Family.POTION,
                Map.of(Kind.POTION_OFFENSE, 0.05), DUR));
        assertTrue(f.service().apply(player, Kind.WHETSTONE, 0.05, DUR));
        assertTrue(f.service().apply(player, Kind.REINFORCE, 0.50, DUR));
        assertTrue(f.service().isActive(player, Kind.POTION_OFFENSE));
        assertEquals(1.10, f.service().snapshot(player).outgoingBossMultiplier(), EPS);
    }

    @Test
    void applyFamilyの値域拒否と防御的コピー() {
        Fixture f = fixture();
        UUID player = UUID.randomUUID();
        assertTrue(f.service().apply(player, Kind.DISH_OFFENSE, 0.03, DUR));
        assertFalse(f.service().applyFamily(player, Family.DISH, null, DUR));
        assertFalse(f.service().applyFamily(player, Family.DISH, Map.of(), DUR));
        assertFalse(f.service().applyFamily(player, null, Map.of(Kind.DISH_OFFENSE, 0.03), DUR));
        assertFalse(f.service().applyFamily(null, Family.DISH, Map.of(Kind.DISH_OFFENSE, 0.03), DUR));
        assertFalse(f.service().applyFamily(
                player, Family.DISH, Map.of(Kind.POTION_OFFENSE, 0.03), DUR));
        assertFalse(f.service().applyFamily(
                player, Family.DISH, Map.of(Kind.WHETSTONE, 0.03), DUR));
        assertFalse(f.service().applyFamily(
                player, Family.DISH, Map.of(Kind.DISH_OFFENSE, 1.01), DUR));
        assertFalse(f.service().applyFamily(
                player, Family.DISH, Map.of(Kind.DISH_OFFENSE, Double.NaN), DUR));
        assertFalse(f.service().applyFamily(
                player, Family.DISH, Map.of(Kind.DISH_OFFENSE, 0.03), 0L));
        Map<Kind, Double> withNull = new HashMap<>();
        withNull.put(Kind.DISH_OFFENSE, null);
        assertFalse(f.service().applyFamily(player, Family.DISH, withNull, DUR));
        // 拒否時は既存効果を壊さない
        assertEquals(1.03, f.service().snapshot(player).outgoingBossMultiplier(), EPS);

        // 防御的コピー: 呼出側 Map の後変更が効果へ影響しない
        Map<Kind, Double> mutable = new HashMap<>();
        mutable.put(Kind.DISH_OFFENSE, 0.03);
        mutable.put(Kind.DISH_ELEMENT_FIRE, 0.10);
        assertTrue(f.service().applyFamily(player, Family.DISH, mutable, DUR));
        mutable.put(Kind.DISH_OFFENSE, 0.50);
        mutable.clear();
        Snapshot s = f.service().snapshot(player);
        assertEquals(1.03, s.outgoingBossMultiplier(), EPS);
        assertEquals(0.90, s.fireDamageMultiplier(), EPS);
    }

    @Test
    void 期限切れとclearで状態を除去してMapを肥大させない() {
        Fixture f = fixture();
        UUID player = UUID.randomUUID();
        assertTrue(f.service().apply(player, Kind.DISH_OFFENSE, 0.03, 1_000L));
        assertEquals(1, f.service().trackedStateCount());
        f.now().addAndGet(2_000L);
        assertEquals(Snapshot.NEUTRAL, f.service().snapshot(player));
        assertEquals(0, f.service().trackedStateCount());

        assertTrue(f.service().apply(player, Kind.POTION_OFFENSE, 0.05, DUR));
        assertEquals(1, f.service().trackedStateCount());
        f.service().clear(player);
        assertEquals(0, f.service().trackedStateCount());
    }

    @Test
    void clearKindは指定種別のみ解除し他系統は残る() {
        Fixture f = fixture();
        UUID player = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        assertTrue(f.service().applyFamily(
                player, Family.DISH,
                Map.of(Kind.DISH_ELEMENT_FIRE, 0.10, Kind.DISH_OFFENSE, 0.03), DUR));
        assertTrue(f.service().apply(player, Kind.POTION_OFFENSE, 0.05, DUR));
        assertTrue(f.service().apply(player, Kind.WHETSTONE, 0.05, DUR));
        assertTrue(f.service().apply(player, Kind.REINFORCE, 0.50, DUR));
        assertTrue(f.service().apply(other, Kind.WHETSTONE, 0.05, DUR));

        f.service().clearKind(player, Kind.WHETSTONE);
        assertFalse(f.service().isActive(player, Kind.WHETSTONE));
        assertTrue(f.service().isActive(player, Kind.REINFORCE));
        assertTrue(f.service().isActive(player, Kind.DISH_OFFENSE));
        assertTrue(f.service().isActive(player, Kind.POTION_OFFENSE));
        assertTrue(f.service().isActive(other, Kind.WHETSTONE));

        f.service().clearKind(player, Kind.REINFORCE);
        assertFalse(f.service().isActive(player, Kind.REINFORCE));
        assertTrue(f.service().isActive(player, Kind.DISH_ELEMENT_FIRE));

        f.service().clearKind(player, Kind.DISH_OFFENSE);
        assertFalse(f.service().isActive(player, Kind.DISH_OFFENSE));
        assertTrue(f.service().isActive(player, Kind.DISH_ELEMENT_FIRE));

        // 不在種別・未知プレイヤー・null でも例外なしで他を壊さない
        f.service().clearKind(player, Kind.POTION_DEFENSE);
        f.service().clearKind(UUID.randomUUID(), Kind.WHETSTONE);
        f.service().clearKind(null, Kind.WHETSTONE);
        f.service().clearKind(player, null);
        assertTrue(f.service().isActive(player, Kind.POTION_OFFENSE));
    }

    @Test
    void clearKindで最後の効果が消えれば状態も除去される() {
        Fixture f = fixture();
        UUID player = UUID.randomUUID();
        assertTrue(f.service().apply(player, Kind.WHETSTONE, 0.05, DUR));
        assertEquals(1, f.service().trackedStateCount());
        f.service().clearKind(player, Kind.WHETSTONE);
        assertEquals(0, f.service().trackedStateCount());
        assertEquals(Snapshot.NEUTRAL, f.service().snapshot(player));
    }

    @Test
    void 貢献者記録は指定ボスの窓内のみ() {
        Fixture f = fixture();
        UUID player = UUID.randomUUID();
        UUID boss = UUID.randomUUID();
        assertTrue(f.service().contributorsWithin(boss).isEmpty());
        f.service().noteBossCombat(player, boss);
        assertEquals(java.util.Set.of(player), f.service().contributorsWithin(boss));
        // ボス未指定の記録は貢献者には入らない（戦闘ウィンドウのみ）
        UUID windowOnly = UUID.randomUUID();
        f.service().noteBossCombat(windowOnly);
        assertFalse(f.service().contributorsWithin(boss).contains(windowOnly));
        assertTrue(f.service().isBossCombatRecent(windowOnly));
        // 窓を過ぎれば貢献者から外れる
        f.now().addAndGet(10_001L);
        assertTrue(f.service().contributorsWithin(boss).isEmpty());
        assertTrue(f.service().contributorsWithin(null).isEmpty());
    }

    @Test
    void 未討伐終了で残る貢献者記録は保持期間後に掃除される() {
        Fixture f = fixture();
        UUID player = UUID.randomUUID();
        UUID boss = UUID.randomUUID();
        f.service().noteBossCombat(player, boss);
        assertEquals(1, f.service().trackedBossCount());

        // 保持期間内は掃除されない
        f.now().addAndGet(BossPrepServiceImpl.CONTRIBUTOR_RETENTION_MS - 1L);
        f.service().pruneStaleBossContributors();
        assertEquals(1, f.service().trackedBossCount());

        // 保持期間を超えれば除去される（討伐イベントが来なくても残らない）
        f.now().addAndGet(2L);
        f.service().pruneStaleBossContributors();
        assertEquals(0, f.service().trackedBossCount());
        assertTrue(f.service().contributorsWithin(boss).isEmpty());
    }

    @Test
    void プレイヤー退出で貢献者記録も全て除去される() {
        Fixture f = fixture();
        UUID player = UUID.randomUUID();
        f.service().noteBossCombat(player, UUID.randomUUID());
        f.service().noteBossCombat(player, UUID.randomUUID());
        assertEquals(2, f.service().trackedBossCount());

        f.service().clear(player);
        assertEquals(0, f.service().trackedBossCount());
    }

    @Test
    void 並行applyとsnapshotで例外なし() throws Exception {
        BossPrepServiceImpl service = new BossPrepServiceImpl();
        UUID player = UUID.randomUUID();
        Kind[] kinds = Kind.values();
        int threads = 8;
        int iterations = 400;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            int offset = t;
            futures.add(pool.submit(() -> {
                start.await();
                for (int i = 0; i < iterations; i++) {
                    Kind kind = kinds[(offset + i) % kinds.length];
                    service.apply(player, kind, 0.05, DUR);
                    Snapshot s = service.snapshot(player);
                    service.isActive(player, kind);
                    assertTrue(s.incomingBossMultiplier() >= 0.50 - EPS);
                    assertTrue(s.fireDamageMultiplier() >= 0.70 - EPS);
                    assertTrue(s.armorDurabilityMultiplier() >= 0.25 - EPS);
                }
                return null;
            }));
        }
        start.countDown();
        for (Future<?> future : futures) {
            future.get();
        }
        pool.shutdownNow();
        Snapshot end = service.snapshot(player);
        assertTrue(end.outgoingBossMultiplier() >= 1.0);
        assertTrue(end.incomingBossMultiplier() >= 0.50);
    }

    @Test
    void 並行clearとapplyの競合後も最終適用が孤児にならない() throws Exception {
        BossPrepServiceImpl service = new BossPrepServiceImpl();
        UUID player = UUID.randomUUID();
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            futures.add(pool.submit(() -> {
                start.await();
                for (int i = 0; i < 300; i++) {
                    service.apply(player, Kind.DISH_OFFENSE, 0.03, DUR);
                    service.clear(player);
                    service.applyFamily(
                            player, Family.POTION, Map.of(Kind.POTION_OFFENSE, 0.05), DUR);
                    service.snapshot(player);
                }
                return null;
            }));
        }
        start.countDown();
        for (Future<?> future : futures) {
            future.get();
        }
        pool.shutdownNow();
        // 竞合が終わった後の適用は確実に可視でなければならない（孤児状態への書込み防止）
        service.clear(player);
        assertTrue(service.apply(player, Kind.WHETSTONE, 0.05, DUR));
        assertTrue(service.isActive(player, Kind.WHETSTONE));
        assertEquals(1.05, service.snapshot(player).outgoingBossMultiplier(), EPS);
        assertEquals(1, service.trackedStateCount());
        service.clear(player);
        assertEquals(0, service.trackedStateCount());
    }
}
