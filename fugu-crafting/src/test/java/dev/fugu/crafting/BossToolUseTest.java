package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.combat.BossPrepService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** B-251 使用時の BossPrepService 通告内容（モック SPI による記録検証）。 */
class BossToolUseTest {
    private record ApplyCall(UUID playerId, BossPrepService.Kind kind, double value, long durationMillis) {}

    private static final class RecordingPrepService implements BossPrepService {
        boolean applyResult = true;
        boolean throwOnApply;
        boolean throwOnIsActive;
        final java.util.EnumSet<Kind> activeKinds = java.util.EnumSet.noneOf(Kind.class);
        final List<ApplyCall> calls = new ArrayList<>();
        final List<UUID> cleared = new ArrayList<>();
        final List<Kind> isActiveQueries = new ArrayList<>();

        @Override
        public boolean apply(UUID playerId, Kind kind, double value, long durationMillis) {
            calls.add(new ApplyCall(playerId, kind, value, durationMillis));
            if (throwOnApply) {
                throw new IllegalStateException("boom");
            }
            return applyResult;
        }

        @Override
        public Snapshot snapshot(UUID playerId) {
            return Snapshot.NEUTRAL;
        }

        @Override
        public boolean isActive(UUID playerId, Kind kind) {
            isActiveQueries.add(kind);
            if (throwOnIsActive) {
                throw new IllegalStateException("boom");
            }
            return activeKinds.contains(kind);
        }

        @Override
        public void clear(UUID playerId) {
            cleared.add(playerId);
        }
    }

    @Test
    void whetstoneAppliesExactlyPlusFivePercentForTwentyMinutes() {
        RecordingPrepService service = new RecordingPrepService();
        UUID player = UUID.randomUUID();
        assertTrue(BossToolUseListener.tryApply(service, player, BossToolCatalog.WHETSTONE));
        assertEquals(1, service.calls.size());
        ApplyCall call = service.calls.get(0);
        assertEquals(player, call.playerId());
        assertEquals(BossPrepService.Kind.WHETSTONE, call.kind());
        assertEquals(0.05, call.value(), 0.0);
        assertEquals(1_200_000L, call.durationMillis());
    }

    @Test
    void reinforceAppliesExactlyMinusFiftyPercentDurabilityForTwentyMinutes() {
        RecordingPrepService service = new RecordingPrepService();
        UUID player = UUID.randomUUID();
        assertTrue(BossToolUseListener.tryApply(service, player, BossToolCatalog.REINFORCE));
        assertEquals(1, service.calls.size());
        ApplyCall call = service.calls.get(0);
        assertEquals(player, call.playerId());
        assertEquals(BossPrepService.Kind.REINFORCE, call.kind());
        assertEquals(0.50, call.value(), 0.0);
        assertEquals(1_200_000L, call.durationMillis());
    }

    @Test
    void missingServiceOrFailedApplyIsFalseWithoutThrowing() {
        UUID player = UUID.randomUUID();
        assertFalse(BossToolUseListener.tryApply(null, player, BossToolCatalog.WHETSTONE));
        assertFalse(BossToolUseListener.tryApply(new RecordingPrepService(), null, BossToolCatalog.WHETSTONE));
        assertFalse(BossToolUseListener.tryApply(new RecordingPrepService(), player, null));

        RecordingPrepService rejected = new RecordingPrepService();
        rejected.applyResult = false;
        assertFalse(BossToolUseListener.tryApply(rejected, player, BossToolCatalog.REINFORCE));
        assertEquals(1, rejected.calls.size());

        RecordingPrepService throwing = new RecordingPrepService();
        throwing.throwOnApply = true;
        assertFalse(BossToolUseListener.tryApply(throwing, player, BossToolCatalog.WHETSTONE));
    }

    @Test
    void applyFamilyDefaultRouteIsNotUsedForSingleKindTools() {
        // WHETSTONE / REINFORCE は個別枠のため apply を直接呼ぶこと（Family には属さない）。
        assertNull(BossPrepService.Kind.WHETSTONE.family());
        assertNull(BossPrepService.Kind.REINFORCE.family());
        assertEquals(
                BossPrepService.Family.DISH, BossPrepService.Kind.DISH_OFFENSE.family());
        RecordingPrepService service = new RecordingPrepService();
        UUID player = UUID.randomUUID();
        Map<BossPrepService.Kind, Double> ignored = Map.of();
        assertTrue(ignored.isEmpty());
        assertTrue(BossToolUseListener.tryApply(service, player, BossToolCatalog.WHETSTONE));
        assertEquals(BossPrepService.Kind.WHETSTONE, service.calls.get(0).kind());
    }

    @Test
    void serviceActiveGateRejectsReapplyEvenWithDifferentItemOrExpiredMark() {
        // P1-2(1): プレイヤー単位で活性中なら、目印なし・期限切れでも拒否（無消費の根拠）。
        long now = 500_000L;
        assertEquals(
                BossToolUseListener.ApplyGate.REJECT_SERVICE_ACTIVE,
                BossToolUseListener.decideApply(true, null, now));
        assertEquals(
                BossToolUseListener.ApplyGate.REJECT_SERVICE_ACTIVE,
                BossToolUseListener.decideApply(true, now - 1_000L, now));
        assertEquals(
                BossToolUseListener.ApplyGate.REJECT_SERVICE_ACTIVE,
                BossToolUseListener.decideApply(true, now + 600_000L, now));
    }

    @Test
    void serviceInactiveWithActiveMarkIsStaleAndStrippable() {
        // P1-2(2): サービス非活性＋目印有効 = 陳腐化。strip して再適用できる。
        long now = 500_000L;
        assertEquals(
                BossToolUseListener.ApplyGate.STRIP_STALE_MARK,
                BossToolUseListener.decideApply(false, now + 600_000L, now));
        assertEquals(
                BossToolUseListener.ApplyGate.PROCEED,
                BossToolUseListener.decideApply(false, null, now));
        assertEquals(
                BossToolUseListener.ApplyGate.PROCEED,
                BossToolUseListener.decideApply(false, now, now));
        assertEquals(
                BossToolUseListener.ApplyGate.PROCEED,
                BossToolUseListener.decideApply(false, now - 1L, now));
    }

    @Test
    void isServiceActiveQueriesKindAndIsNullSafe() {
        UUID player = UUID.randomUUID();
        RecordingPrepService service = new RecordingPrepService();
        assertFalse(BossToolUseListener.isServiceActive(service, player, BossToolCatalog.WHETSTONE));
        assertEquals(
                java.util.List.of(BossPrepService.Kind.WHETSTONE), service.isActiveQueries);

        service.activeKinds.add(BossPrepService.Kind.REINFORCE);
        assertTrue(BossToolUseListener.isServiceActive(service, player, BossToolCatalog.REINFORCE));
        assertFalse(BossToolUseListener.isServiceActive(service, player, BossToolCatalog.WHETSTONE));

        assertFalse(BossToolUseListener.isServiceActive(null, player, BossToolCatalog.WHETSTONE));
        assertFalse(
                BossToolUseListener.isServiceActive(service, null, BossToolCatalog.WHETSTONE));
        assertFalse(BossToolUseListener.isServiceActive(service, player, null));

        RecordingPrepService throwing = new RecordingPrepService();
        throwing.throwOnIsActive = true;
        assertFalse(
                BossToolUseListener.isServiceActive(throwing, player, BossToolCatalog.WHETSTONE));
    }

    @Test
    void shouldCancelOnlyForMainHandToolOrEstablishedResolutionAndNeverWhenOff() {
        // P2-1: OFF時はメイン手道具でも素通し。
        assertFalse(BossToolUseListener.shouldCancel(false, true, true));
        assertFalse(BossToolUseListener.shouldCancel(false, true, false));
        assertFalse(BossToolUseListener.shouldCancel(false, false, true));
        assertFalse(BossToolUseListener.shouldCancel(false, false, false));
        // 有効時: メイン手道具（イベントアイテム自体）または対象解決成立で取消し。
        assertTrue(BossToolUseListener.shouldCancel(true, true, false));
        assertTrue(BossToolUseListener.shouldCancel(true, true, true));
        assertTrue(BossToolUseListener.shouldCancel(true, false, true));
        // オフハンド道具のみ＋不正対象（解決なし・メイン手非道具）は素通し。
        assertFalse(BossToolUseListener.shouldCancel(true, false, false));
    }
}
