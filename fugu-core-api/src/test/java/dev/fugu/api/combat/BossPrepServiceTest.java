package dev.fugu.api.combat;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.combat.BossPrepService.Family;
import dev.fugu.api.combat.BossPrepService.Kind;
import dev.fugu.api.combat.BossPrepService.Snapshot;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** {@link BossPrepService} の SPI 契約テスト（B-251 Slice 2 §2）。 */
class BossPrepServiceTest {

    @Test
    void NEUTRALの全倍率は1_0() {
        Snapshot neutral = Snapshot.NEUTRAL;
        assertEquals(1.0, neutral.outgoingBossMultiplier());
        assertEquals(1.0, neutral.incomingBossMultiplier());
        assertEquals(1.0, neutral.fireDamageMultiplier());
        assertEquals(1.0, neutral.iceDamageMultiplier());
        assertEquals(1.0, neutral.statusDurationMultiplier());
        assertEquals(1.0, neutral.armorDurabilityMultiplier());
    }

    @Test
    void Snapshotの等価性() {
        Snapshot a = new Snapshot(1.03, 0.92, 0.90, 0.95, 0.70, 0.50);
        Snapshot b = new Snapshot(1.03, 0.92, 0.90, 0.95, 0.70, 0.50);
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
        assertEquals(Snapshot.NEUTRAL, new Snapshot(1.0, 1.0, 1.0, 1.0, 1.0, 1.0));
        assertNotEquals(a, Snapshot.NEUTRAL);
        assertNotEquals(a, new Snapshot(1.04, 0.92, 0.90, 0.95, 0.70, 0.50));
        assertNotEquals(a, new Snapshot(1.03, 0.92, 0.90, 0.95, 0.70, 0.51));
    }

    @Test
    void Kindは10種で順序固定() {
        assertArrayEquals(
                new Kind[] {
                    Kind.DISH_OFFENSE,
                    Kind.DISH_DEFENSE,
                    Kind.DISH_ELEMENT_FIRE,
                    Kind.DISH_ELEMENT_ICE,
                    Kind.DISH_STATUS,
                    Kind.POTION_OFFENSE,
                    Kind.POTION_DEFENSE,
                    Kind.POTION_CLEANSE,
                    Kind.WHETSTONE,
                    Kind.REINFORCE
                },
                Kind.values());
    }

    @Test
    void FamilyはDISHとPOTIONの2種で順序固定() {
        assertArrayEquals(new Family[] {Family.DISH, Family.POTION}, Family.values());
    }

    @Test
    void Kindの所属Family() {
        assertEquals(Family.DISH, Kind.DISH_OFFENSE.family());
        assertEquals(Family.DISH, Kind.DISH_DEFENSE.family());
        assertEquals(Family.DISH, Kind.DISH_ELEMENT_FIRE.family());
        assertEquals(Family.DISH, Kind.DISH_ELEMENT_ICE.family());
        assertEquals(Family.DISH, Kind.DISH_STATUS.family());
        assertEquals(Family.POTION, Kind.POTION_OFFENSE.family());
        assertEquals(Family.POTION, Kind.POTION_DEFENSE.family());
        assertEquals(Family.POTION, Kind.POTION_CLEANSE.family());
        assertEquals(null, Kind.WHETSTONE.family());
        assertEquals(null, Kind.REINFORCE.family());
    }

    @Test
    void clearKindのdefault実装は旧実装を壊さず何もしない() {
        AtomicInteger applyCalls = new AtomicInteger();
        BossPrepService legacy = new BossPrepService() {
            @Override
            public boolean apply(UUID playerId, Kind kind, double value, long durationMillis) {
                applyCalls.incrementAndGet();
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
            public void clear(UUID playerId) {}
        };
        UUID player = UUID.randomUUID();
        assertDoesNotThrow(() -> legacy.clearKind(player, Kind.WHETSTONE));
        assertDoesNotThrow(() -> legacy.clearKind(null, null));
        // default の applyFamily は Family 外 Kind を apply せずに弾く
        assertFalse(legacy.applyFamily(
                player, Family.DISH, Map.of(Kind.POTION_OFFENSE, 0.05), 1_000L));
        assertEquals(0, applyCalls.get());
    }

    @Test
    void applyFamily既定実装は有効と無効が混在したら何も適用しない() {
        UUID player = UUID.randomUUID();
        List<Kind> applied = new ArrayList<>();
        BossPrepService legacy = recordingService(applied);

        // 全て有効なら全部適用する
        Map<Kind, Double> valid = new LinkedHashMap<>();
        valid.put(Kind.DISH_OFFENSE, 0.03);
        valid.put(Kind.DISH_ELEMENT_FIRE, 0.10);
        assertTrue(legacy.applyFamily(player, Family.DISH, valid, 1_000L));
        assertEquals(List.of(Kind.DISH_OFFENSE, Kind.DISH_ELEMENT_FIRE), applied);

        // Family 不一致が混ざると、有効エントリも適用しない
        applied.clear();
        Map<Kind, Double> familyMismatch = new LinkedHashMap<>();
        familyMismatch.put(Kind.DISH_OFFENSE, 0.03);
        familyMismatch.put(Kind.POTION_OFFENSE, 0.05);
        assertFalse(legacy.applyFamily(player, Family.DISH, familyMismatch, 1_000L));
        assertTrue(applied.isEmpty(), "不正エントリ混在時は有効側も未適用: " + applied);

        // 値域外（1.0 超）が混ざると、有効エントリも適用しない
        applied.clear();
        Map<Kind, Double> outOfRange = new LinkedHashMap<>();
        outOfRange.put(Kind.DISH_OFFENSE, 0.03);
        outOfRange.put(Kind.DISH_DEFENSE, 1.5);
        assertFalse(legacy.applyFamily(player, Family.DISH, outOfRange, 1_000L));
        assertTrue(applied.isEmpty(), "値域外混在時は有効側も未適用: " + applied);

        // NaN が混ざると、有効エントリも適用しない
        applied.clear();
        Map<Kind, Double> nan = new LinkedHashMap<>();
        nan.put(Kind.DISH_OFFENSE, 0.03);
        nan.put(Kind.DISH_DEFENSE, Double.NaN);
        assertFalse(legacy.applyFamily(player, Family.DISH, nan, 1_000L));
        assertTrue(applied.isEmpty(), "NaN混在時は有効側も未適用: " + applied);

        // null 値が混ざると、有効エントリも適用しない
        applied.clear();
        Map<Kind, Double> nullValue = new LinkedHashMap<>();
        nullValue.put(Kind.DISH_OFFENSE, 0.03);
        nullValue.put(Kind.DISH_DEFENSE, null);
        assertFalse(legacy.applyFamily(player, Family.DISH, nullValue, 1_000L));
        assertTrue(applied.isEmpty(), "null値混在時は有効側も未適用: " + applied);

        // null キーが混ざると、有効エントリも適用しない
        applied.clear();
        Map<Kind, Double> nullKey = new LinkedHashMap<>();
        nullKey.put(Kind.DISH_OFFENSE, 0.03);
        nullKey.put(null, 0.05);
        assertFalse(legacy.applyFamily(player, Family.DISH, nullKey, 1_000L));
        assertTrue(applied.isEmpty(), "nullキー混在時は有効側も未適用: " + applied);
    }

    /** {@code apply} の呼出を記録する旧実装相当のフェイク（既定 {@code applyFamily} の検証用）。 */
    private static BossPrepService recordingService(List<Kind> applied) {
        return new BossPrepService() {
            @Override
            public boolean apply(UUID playerId, Kind kind, double value, long durationMillis) {
                applied.add(kind);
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
            public void clear(UUID playerId) {}
        };
    }
}
