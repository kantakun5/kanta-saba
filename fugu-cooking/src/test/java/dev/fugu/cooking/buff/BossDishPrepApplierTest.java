package dev.fugu.cooking.buff;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.api.combat.BossPrepService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * B-251: ボス料理の対ボス効果が {@code applyFamily(DISH, 2効果, 600_000)} で呼ばれることの検証。
 *
 * <p>P2-3（headless限界）: {@code CookingBuffManager.applyDishBuff}／食卓経路
 * （{@code FeastDisplayManager}）の実PDC・実Player統合は Bukkit/Paper のモック基盤が無く
 * 本テストでは検証しない。両経路が共通で通る喫食時分岐
 * {@link BossDishPrepApplier#applyOnConsume} をフェイクSPIで検証し、
 * 実機統合はライブテストで確認する。</p>
 */
class BossDishPrepApplierTest {

    private record FamilyCall(
            UUID playerId,
            BossPrepService.Family family,
            Map<BossPrepService.Kind, Double> values,
            long durationMillis) {}

    /** モックSPI相当の記録用フェイク（Mockito不使用）。 */
    private static final class RecordingBossPrepService implements BossPrepService {
        final List<FamilyCall> familyCalls = new ArrayList<>();
        final List<String> applyCalls = new ArrayList<>();
        final List<BossPrepService.Kind> clearKindCalls = new ArrayList<>();
        final List<UUID> clearCalls = new ArrayList<>();
        boolean throwOnApplyFamily;

        @Override
        public boolean apply(UUID playerId, Kind kind, double value, long durationMillis) {
            applyCalls.add(kind + "=" + value + "@" + durationMillis);
            return true;
        }

        @Override
        public boolean applyFamily(
                UUID playerId, Family family, Map<Kind, Double> values, long durationMillis) {
            familyCalls.add(new FamilyCall(playerId, family, Map.copyOf(values), durationMillis));
            if (throwOnApplyFamily) {
                throw new IllegalStateException("fake applyFamily failure");
            }
            return true;
        }

        @Override
        public Snapshot snapshot(UUID playerId) {
            return Snapshot.NEUTRAL;
        }

        @Override
        public boolean isActive(UUID playerId, Kind kind) {
            return false;
        }

        @Override
        public void clear(UUID playerId) {
            clearCalls.add(playerId);
        }

        @Override
        public void clearKind(UUID playerId, Kind kind) {
            clearKindCalls.add(kind);
        }
    }

    @Test
    void applyFamilyIsCalledOnceWithDishFamilyTwoEffectsAndTenMinutes() {
        UUID player = UUID.randomUUID();
        Map<String, Map<BossPrepService.Kind, Double>> expected = Map.of(
                "boss_ignis_grill", Map.of(
                        BossPrepService.Kind.DISH_ELEMENT_FIRE, 0.10,
                        BossPrepService.Kind.DISH_OFFENSE, 0.03),
                "boss_glacies_soup", Map.of(
                        BossPrepService.Kind.DISH_ELEMENT_ICE, 0.10,
                        BossPrepService.Kind.DISH_STATUS, 0.25),
                "boss_ashvald_course", Map.of(
                        BossPrepService.Kind.DISH_DEFENSE, 0.08,
                        BossPrepService.Kind.DISH_STATUS, 0.15),
                "boss_void_feast", Map.of(
                        BossPrepService.Kind.DISH_DEFENSE, 0.10,
                        BossPrepService.Kind.DISH_OFFENSE, 0.03));

        for (Map.Entry<String, Map<BossPrepService.Kind, Double>> entry : expected.entrySet()) {
            RecordingBossPrepService fake = new RecordingBossPrepService();
            boolean ok = BossDishPrepApplier.applyForDishId(player, entry.getKey(), fake);
            assertTrue(ok, entry.getKey());
            assertEquals(1, fake.familyCalls.size(), "applyFamily は1回だけ: " + entry.getKey());
            assertTrue(fake.applyCalls.isEmpty(),
                    "単一applyではなくapplyFamilyで同時適用する: " + entry.getKey());

            FamilyCall call = fake.familyCalls.get(0);
            assertEquals(player, call.playerId());
            assertEquals(BossPrepService.Family.DISH, call.family());
            assertEquals(entry.getValue(), call.values(), entry.getKey());
            assertEquals(2, call.values().size(), entry.getKey());
            assertEquals(600_000L, call.durationMillis(), entry.getKey());
            assertEquals(600_000L, BossDishPrepApplier.BOSS_DISH_DURATION_MILLIS);
        }
    }

    @Test
    void standardDishAndUnknownDishNeverCallBossPrep() {
        UUID player = UUID.randomUUID();
        RecordingBossPrepService fake = new RecordingBossPrepService();
        assertFalse(BossDishPrepApplier.applyForDishId(player, "fugu_sashimi", fake));
        assertFalse(BossDishPrepApplier.applyForDishId(player, "no_such_dish", fake));
        assertFalse(BossDishPrepApplier.applyForDishId(player, null, fake));
        assertFalse(BossDishPrepApplier.applyForDishId(player, "", fake));
        assertTrue(fake.familyCalls.isEmpty());
        assertTrue(BossDishPrepApplier.bossPrepForDishId("fugu_sashimi").isEmpty());
        assertTrue(BossDishPrepApplier.bossPrepForDishId(null).isEmpty());
    }

    @Test
    void missingServiceOrEmptyPrepIsQuietNoOp() {
        UUID player = UUID.randomUUID();
        Map<BossPrepService.Kind, Double> prep = Map.of(
                BossPrepService.Kind.DISH_OFFENSE, 0.03);

        // サービス未登録（null明示）でもNPEしない
        assertFalse(BossDishPrepApplier.applyBossPrep(player, prep, null));
        assertFalse(BossDishPrepApplier.applyBossPrep(null, prep, new RecordingBossPrepService()));

        // 空マップでは呼ばない
        RecordingBossPrepService fake = new RecordingBossPrepService();
        assertFalse(BossDishPrepApplier.applyBossPrep(player, Map.of(), fake));
        assertFalse(BossDishPrepApplier.applyBossPrep(player, null, fake));
        assertTrue(fake.familyCalls.isEmpty());

        // ServicesManager解決経由（単体テスト環境ではサーバー無し）でも例外にならない
        assertFalse(BossDishPrepApplier.applyBossPrep(player, prep));
        assertFalse(BossDishPrepApplier.applyForDishId(player, "boss_ignis_grill"));
    }

    @Test
    void clearDishFamilyClearsOnlyTheFiveDishKinds() {
        UUID player = UUID.randomUUID();
        RecordingBossPrepService fake = new RecordingBossPrepService();

        boolean ok = BossDishPrepApplier.clearDishFamily(player, fake);
        assertTrue(ok);

        // DISH系の現行Kindすべて（5種）が個別に解除される
        assertEquals(
                List.of(
                        BossPrepService.Kind.DISH_OFFENSE,
                        BossPrepService.Kind.DISH_DEFENSE,
                        BossPrepService.Kind.DISH_ELEMENT_FIRE,
                        BossPrepService.Kind.DISH_ELEMENT_ICE,
                        BossPrepService.Kind.DISH_STATUS),
                fake.clearKindCalls);
        assertEquals(5, fake.clearKindCalls.size());

        // POTION/WHETSTONE/REINFORCE は解除されない（全消去APIも呼ばれない）
        assertTrue(fake.clearKindCalls.stream().noneMatch(k ->
                k == BossPrepService.Kind.POTION_OFFENSE
                        || k == BossPrepService.Kind.POTION_DEFENSE
                        || k == BossPrepService.Kind.POTION_CLEANSE
                        || k == BossPrepService.Kind.WHETSTONE
                        || k == BossPrepService.Kind.REINFORCE));
        assertTrue(fake.clearCalls.isEmpty(), "clear（全消去）は呼ばれない");
        assertEquals(BossDishPrepApplier.DISH_KINDS, fake.clearKindCalls);

        // null引数では何も呼ばれない
        RecordingBossPrepService fake2 = new RecordingBossPrepService();
        assertFalse(BossDishPrepApplier.clearDishFamily(null, fake2));
        assertFalse(BossDishPrepApplier.clearDishFamily(player, null));
        assertTrue(fake2.clearKindCalls.isEmpty());

        // サービス解決経由（単体テスト環境ではサーバー無し）でも例外にならない
        assertFalse(BossDishPrepApplier.clearDishFamily(player));
    }

    @Test
    void applyOnConsumeStandardDishClearsDishFamily() {
        UUID player = UUID.randomUUID();
        RecordingBossPrepService fake = new RecordingBossPrepService();

        // 定番料理（例: fugu_sashimi）を食べたら旧DISH効果を必ず解除する（P1-1・1枠ルール）
        boolean ok = BossDishPrepApplier.applyOnConsume(player, "fugu_sashimi", true, fake);
        assertTrue(ok);
        assertEquals(BossDishPrepApplier.DISH_KINDS, fake.clearKindCalls);
        assertEquals(5, fake.clearKindCalls.size());
        assertTrue(fake.familyCalls.isEmpty(), "非ボス料理ではapplyFamilyを呼ばない");

        // AI創作・未知IDの料理も同じく解除する（bossPrepが空の全料理が対象）
        RecordingBossPrepService fakeAi = new RecordingBossPrepService();
        assertTrue(BossDishPrepApplier.applyOnConsume(player, "ai_custom_dish_hash", true, fakeAi));
        assertEquals(BossDishPrepApplier.DISH_KINDS, fakeAi.clearKindCalls);
        assertTrue(fakeAi.familyCalls.isEmpty());
    }

    @Test
    void applyOnConsumeBossDishAppliesFamilyWithoutClearing() {
        UUID player = UUID.randomUUID();
        RecordingBossPrepService fake = new RecordingBossPrepService();

        boolean ok = BossDishPrepApplier.applyOnConsume(player, "boss_ignis_grill", true, fake);
        assertTrue(ok);
        assertEquals(1, fake.familyCalls.size());
        assertEquals(BossPrepService.Family.DISH, fake.familyCalls.get(0).family());
        assertEquals(600_000L, fake.familyCalls.get(0).durationMillis());
        assertTrue(fake.clearKindCalls.isEmpty(),
                "ボス料理ではclearDishFamilyを呼ばずapplyFamilyの同一Family置換に任せる");
    }

    @Test
    void applyOnConsumeBossDishWithGateOffClearsWithoutApplying() {
        UUID player = UUID.randomUUID();
        RecordingBossPrepService fake = new RecordingBossPrepService();

        // ゲートOFF: 既存ボス料理アイテムでも対ボス効果は出さず、旧DISHのみ解除する（P2-2）
        boolean ok = BossDishPrepApplier.applyOnConsume(player, "boss_void_feast", false, fake);
        assertTrue(ok);
        assertTrue(fake.familyCalls.isEmpty(), "ゲートOFF時はapplyFamilyを呼ばない");
        assertEquals(BossDishPrepApplier.DISH_KINDS, fake.clearKindCalls);
    }

    @Test
    void applyFamilyExceptionIsCaughtAndReturnsFalse() {
        UUID player = UUID.randomUUID();
        RecordingBossPrepService fake = new RecordingBossPrepService();
        fake.throwOnApplyFamily = true;
        Map<BossPrepService.Kind, Double> prep = Map.of(
                BossPrepService.Kind.DISH_OFFENSE, 0.03,
                BossPrepService.Kind.DISH_ELEMENT_FIRE, 0.10);

        // サービス例外が素通りしない（P2-4）
        assertFalse(BossDishPrepApplier.applyBossPrep(player, prep, fake));
        assertFalse(BossDishPrepApplier.applyOnConsume(player, "boss_ignis_grill", true, fake));
        assertTrue(fake.clearKindCalls.isEmpty(),
                "例外時もボス料理ONではclearへ倒さない（applyFamily試行の失敗として扱う）");
    }

    @Test
    void formatBossPrepDescribesEffectsInJapanese() {
        assertEquals(
                "ボスへの与ダメージ +3% / 炎ダメージ -10%",
                BossDishPrepApplier.formatBossPrep(Map.of(
                        BossPrepService.Kind.DISH_ELEMENT_FIRE, 0.10,
                        BossPrepService.Kind.DISH_OFFENSE, 0.03)));
        assertEquals(
                "氷ダメージ -10% / 状態異常時間 -25%",
                BossDishPrepApplier.formatBossPrep(Map.of(
                        BossPrepService.Kind.DISH_ELEMENT_ICE, 0.10,
                        BossPrepService.Kind.DISH_STATUS, 0.25)));
        assertEquals(
                "ボスからの被ダメージ -8% / 状態異常時間 -15%",
                BossDishPrepApplier.formatBossPrep(Map.of(
                        BossPrepService.Kind.DISH_DEFENSE, 0.08,
                        BossPrepService.Kind.DISH_STATUS, 0.15)));
        String voidLine = BossDishPrepApplier.formatBossPrep(Map.of(
                BossPrepService.Kind.DISH_DEFENSE, 0.10,
                BossPrepService.Kind.DISH_OFFENSE, 0.03));
        assertTrue(voidLine.contains("ボスからの被ダメージ -10%"), voidLine);
        assertTrue(voidLine.contains("ボスへの与ダメージ +3%"), voidLine);
        assertEquals("", BossDishPrepApplier.formatBossPrep(Map.of()));
        assertEquals("", BossDishPrepApplier.formatBossPrep(null));
    }
}
