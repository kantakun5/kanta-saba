package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.combat.BossStanceRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class HuntDeepeningFieldsTest {

    @AfterEach
    void clearRegistry() {
        BossStanceRegistry.clearAll();
    }

    @Test
    void stanceHitIsGuardedByPositiveFinalDamage() throws Exception {
        // 再パトロールP2: finalDamage <= 0 のヒットでは体勢蓄積（および蓄積ログ）を出さない。
        String listener =
                Files.readString(Path.of("src/main/java/dev/fugu/rpg/hunt/HuntListener.java"));
        int statsIdx = listener.indexOf("hunt.onDamage(attacker.getUniqueId()");
        int guardIdx = listener.indexOf("if (event.getFinalDamage() > 0.0d)");
        int stanceIdx = listener.indexOf("hunt.onBossStanceHit(attacker, victim, BossHitContext.current())");
        assertTrue(statsIdx >= 0 && guardIdx > statsIdx && stanceIdx > guardIdx, listener);
    }

    @Test
    void meteorInnerRingDoesNotConsumeGroundAoEZones() throws Exception {
        // 再パトロールP3: 内側二段予兆は HuntGroundAoE.Zone を新規消費せずパーティクル表示にする。
        String kit = Files.readString(Path.of("src/main/java/dev/fugu/rpg/hunt/HuntBossKit.java"));
        assertTrue(kit.contains("HuntTelegraph.drawStatic(dropAt, 1.8d, Particle.FLAME, 20)"));
        assertFalse(kit.contains("ZoneSpec.circle(dropAt, 1.8d)"));
        assertFalse(kit.contains("ZoneSpec.circle(dropAt, 1.8)"));
    }

    // ---- チョガス棘床 ----

    @Test
    void spikeFloorDamagesEveryHalfSecondForFourSeconds() {
        HuntChogathSpikeField field = new HuntChogathSpikeField();
        HuntChogathSpikeField.Floor floor = field.spawn(10, 64, 10, 1_000L);
        assertEquals(1_000L + HuntChogathSpikeField.DURATION_MS, floor.expiresMs());

        assertTrue(field.pollDue(1_499L).isEmpty());
        assertEquals(1, field.pollDue(1_500L).size());
        assertEquals(1, field.pollDue(2_000L).size());
        // まとめて進めても経過分すべて返る（1500/2000 消費済み、2500/3000/3500/4000/4500）。
        assertEquals(5, field.pollDue(4_999L).size());
        // 期限（5000）で失効し、期限ちょうどのダメージは出ない。
        assertTrue(field.pollDue(5_000L).isEmpty());
        assertTrue(field.isEmpty(5_000L));
        assertEquals(1.5d, HuntChogathSpikeField.DAMAGE, 1.0e-9d);
    }

    @Test
    void spikeFloorContainsOnlyWithinRadius() {
        HuntChogathSpikeField field = new HuntChogathSpikeField();
        HuntChogathSpikeField.Floor floor = field.spawn(0, 0, 0, 0L);
        assertTrue(field.contains(2.0, 0, floor));
        assertTrue(field.contains(0, -2.0, floor));
        assertFalse(field.contains(2.1, 0, floor));
    }

    @Test
    void spikeFloorPollDueDoesNotDeleteExpiredFloors() {
        // P0回帰: pollDue/isEmpty/size を先に呼んでも失効床は削除されず、
        // pruneExpired が Zone close 用に戻り値として返す。
        HuntChogathSpikeField field = new HuntChogathSpikeField();
        HuntChogathSpikeField.Floor floor = field.spawn(0, 0, 0, 0L);
        assertTrue(field.pollDue(10_000L).isEmpty());
        assertTrue(field.isEmpty(10_000L));
        assertEquals(0, field.size(10_000L));
        assertEquals(List.of(floor), field.pruneExpired(10_000L));
        assertTrue(field.pruneExpired(10_000L).isEmpty());
    }

    @Test
    void spikeFloorPruneReturnsExpired() {
        HuntChogathSpikeField field = new HuntChogathSpikeField();
        field.spawn(0, 0, 0, 0L);
        field.spawn(5, 0, 0, 2_000L);
        List<HuntChogathSpikeField.Floor> removed = field.pruneExpired(4_000L);
        assertEquals(1, removed.size());
        assertEquals(1, field.size(4_000L));
    }

    // ---- イグニス溶岩床 ----

    @Test
    void lavaFloorDamagesEveryHalfSecondWhileLava() {
        HuntIgnisLavaField field = new HuntIgnisLavaField();
        HuntIgnisLavaField.Floor floor = field.spawn(0, 0, 0, 0L);
        assertTrue(field.isDamageActive(floor.id(), 0L));
        assertEquals(1, field.pollDue(500L).size());
        assertEquals(1, field.pollDue(1_000L).size());
        assertEquals(2.0d, HuntIgnisLavaField.DAMAGE, 1.0e-9d);
    }

    @Test
    void lavaCoolNearestWithinRangeOnlyAndNeverReignites() {
        HuntIgnisLavaField field = new HuntIgnisLavaField();
        HuntIgnisLavaField.Floor far = field.spawn(20, 0, 0, 0L);
        HuntIgnisLavaField.Floor near = field.spawn(3, 0, 0, 0L);
        // (0,0) からは near が 3m で最近接、far は範囲外。
        var cooled = field.coolNearest(0, 0, 1_000L);
        assertTrue(cooled.isPresent());
        assertEquals(near.id(), cooled.get().id());
        assertEquals(HuntIgnisLavaField.State.COOLED, cooled.get().state());
        assertEquals(1_000L + HuntIgnisLavaField.COOLED_DURATION_MS, cooled.get().expiresMs());
        assertFalse(field.isDamageActive(near.id(), 1_000L));
        assertTrue(field.isDamageActive(far.id(), 1_000L));

        // 冷却済みは再冷却対象にならず、同位置でもう一度呼んでも far（範囲外）は冷却されない。
        assertTrue(field.coolNearest(0, 0, 2_000L).isEmpty());
        // 冷却中はダメージ間隔に含まれない。
        List<HuntIgnisLavaField.DamageDue> due = field.pollDue(2_000L);
        assertTrue(due.stream().allMatch(d -> d.floor().id() == far.id()));
        // 元の 8 秒期限を過ぎても安全床だけが残り、10 秒（冷却起点 1000 + 10000 = 11000）で失効する。
        assertEquals(1, field.activeFloors(8_500L).size());
        assertEquals(0, field.size(11_000L));
    }

    @Test
    void lavaPollDueAndCoolDoNotDeleteExpiredFloors() {
        // P0回帰: pollDue/coolNearest/isDamageActive を先に呼んでも失効床は削除されず、
        // pruneExpired が Zone close 用に戻り値として返す。冷却対象にもならない。
        HuntIgnisLavaField field = new HuntIgnisLavaField();
        HuntIgnisLavaField.Floor floor = field.spawn(0, 0, 0, 0L);
        assertTrue(field.pollDue(9_000L).isEmpty());
        assertTrue(field.coolNearest(0, 0, 9_000L).isEmpty());
        assertFalse(field.isDamageActive(floor.id(), 9_000L));
        assertEquals(List.of(floor), field.pruneExpired(9_000L));
        assertTrue(field.pruneExpired(9_000L).isEmpty());
    }

    @Test
    void lavaCoolOutOfRangeDoesNothing() {
        HuntIgnisLavaField field = new HuntIgnisLavaField();
        field.spawn(10, 0, 0, 0L);
        assertTrue(field.coolNearest(0, 0, 100L).isEmpty());
        // ちょうど 4.5m は範囲内。
        assertTrue(field.coolNearest(5.5, 0, 100L).isPresent());
    }

    @Test
    void lavaFloorExpiresAfterEightSeconds() {
        HuntIgnisLavaField field = new HuntIgnisLavaField();
        field.spawn(0, 0, 0, 0L);
        assertEquals(1, field.size(7_999L));
        assertEquals(0, field.size(8_000L));
    }

    // ---- グラキエス氷牢 ----

    @Test
    void prisonFireHitReducesAllByTenAndFreesAtZero() {
        HuntGlaciesPrisonField field = new HuntGlaciesPrisonField();
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        field.imprison(a, 0L);
        field.imprison(b, 0L);
        assertEquals(20, field.remainingDurability(a, 0L));

        assertTrue(field.damageByFireHit(100L).isEmpty());
        assertEquals(10, field.remainingDurability(a, 100L));
        assertEquals(10, field.remainingDurability(b, 100L));

        List<UUID> freed = field.damageByFireHit(200L);
        assertEquals(2, freed.size());
        assertFalse(field.isImprisoned(a, 200L));
        assertEquals(20, HuntGlaciesPrisonField.MAX_DURABILITY);
    }

    @Test
    void prisonShellHitReducesFiveAndFreesAtZero() {
        HuntGlaciesPrisonField field = new HuntGlaciesPrisonField();
        UUID target = UUID.randomUUID();
        field.imprison(target, 0L);
        HuntGlaciesPrisonField.HitResult first = field.damageByShellHit(target, 100L);
        assertTrue(first.applied());
        assertFalse(first.freed());
        assertEquals(15, first.remainingDurability());

        field.damageByShellHit(target, 200L);
        field.damageByShellHit(target, 300L);
        HuntGlaciesPrisonField.HitResult last = field.damageByShellHit(target, 400L);
        assertTrue(last.applied());
        assertTrue(last.freed());
        assertEquals(0, last.remainingDurability());
        assertFalse(field.damageByShellHit(target, 500L).applied());
    }

    @Test
    void prisonInteractCooldownPerAttackerTargetPair() {
        HuntGlaciesPrisonField field = new HuntGlaciesPrisonField();
        UUID target = UUID.randomUUID();
        UUID ally1 = UUID.randomUUID();
        UUID ally2 = UUID.randomUUID();
        field.imprison(target, 0L);

        assertTrue(field.damageByInteract(target, ally1, 1_000L).applied());
        assertEquals(15, field.remainingDurability(target, 1_000L));
        // 同一攻撃者は 0.5 秒 CD。
        assertFalse(field.damageByInteract(target, ally1, 1_200L).applied());
        assertEquals(15, field.remainingDurability(target, 1_200L));
        // 別プレイヤーは CD 対象外。
        assertTrue(field.damageByInteract(target, ally2, 1_200L).applied());
        // 本人の右クリックは無効。
        assertFalse(field.damageByInteract(target, target, 2_000L).applied());
        // CD 経過後は再び適用される。
        assertTrue(field.damageByInteract(target, ally1, 1_500L).applied());
    }

    @Test
    void prisonExpiredShellsAreNotImplicitlyDeleted() {
        // 統一方針: 失効削除は expire() のみ。参照系メソッドは対象外として扱うだけ。
        HuntGlaciesPrisonField field = new HuntGlaciesPrisonField();
        UUID a = UUID.randomUUID();
        field.imprison(a, 0L);
        assertFalse(field.isImprisoned(a, 7_000L));
        assertEquals(0, field.remainingDurability(a, 7_000L));
        assertEquals(0, field.size(7_000L));
        assertTrue(field.imprisonedIds(7_000L).isEmpty());
        // 失効後は炎ヒットでも解放一覧に入らない。
        assertTrue(field.damageByFireHit(7_000L).isEmpty());
        // expire() が失効分を返す（呼び出し側で releasePrisonEffects できる）。
        assertEquals(List.of(a), field.expire(7_000L));
        assertTrue(field.expire(7_000L).isEmpty());
    }

    @Test
    void prisonExpiresAfterSevenSecondsAndReleaseWorks() {
        HuntGlaciesPrisonField field = new HuntGlaciesPrisonField();
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        field.imprison(a, 1_000L);
        assertTrue(field.isImprisoned(a, 7_999L));
        assertEquals(List.of(a), field.expire(8_000L));
        assertFalse(field.isImprisoned(a, 8_000L));

        field.imprison(b, 0L);
        assertTrue(field.release(b));
        assertFalse(field.release(b));
        assertFalse(field.isImprisoned(b, 0L));
    }
}
