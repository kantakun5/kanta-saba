package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.error.FuguErrorCode;
import org.junit.jupiter.api.Test;

final class HuntRewardsTest {
    @Test
    void coreInactiveMessageDoesNotClaimPendingRetention() {
        assertFalse(HuntRewards.CORE_INACTIVE_MESSAGE.contains("保留"));
        assertTrue(HuntRewards.CORE_INACTIVE_MESSAGE.contains("停止中"));
    }

    @Test
    void formatsCoinAndBundleOutcomesCleanly() {
        assertEquals(
                "ふぐコイン 120（郵便不要）",
                HuntRewards.formatCoinOutcome(12_000L, 100L, FuguErrorCode.OK, null));
        assertEquals(
                "コイン付与失敗: INTERNAL",
                HuntRewards.formatCoinOutcome(12_000L, 100L, FuguErrorCode.INTERNAL, null));
        assertEquals(
                "コイン付与失敗: 内部エラー",
                HuntRewards.formatCoinOutcome(12_000L, 100L, FuguErrorCode.OK, new RuntimeException("db")));

        assertEquals(
                "ふぐコイン 80 + コモン ticket（/fugu claim）",
                HuntRewards.formatBundleOutcome(8_000L, 100L, "コモン", FuguErrorCode.OK, null));
        assertEquals(
                "レア ticket（/fugu claim）",
                HuntRewards.formatBundleOutcome(0L, 100L, "レア", FuguErrorCode.OK, null));
        assertEquals(
                "ticket付与失敗: VALIDATION_FAILED",
                HuntRewards.formatBundleOutcome(
                        8_000L, 100L, "コモン", FuguErrorCode.VALIDATION_FAILED, null));
        assertEquals(
                "ticket付与失敗: 内部エラー",
                HuntRewards.formatBundleOutcome(
                        0L, 100L, "レア", null, new IllegalStateException("boom")));
    }

    @Test
    void offMainCallbackNeverRunsDirectlyWhenPluginDisabled() {
        boolean[] ran = {false, false, false};
        assertFalse(
                HuntRewards.dispatchOnMain(
                        false,
                        false,
                        () -> ran[0] = true,
                        () -> ran[1] = true,
                        () -> ran[2] = true));
        assertFalse(ran[0]);
        assertFalse(ran[1]);
        assertTrue(ran[2]);

        boolean[] scheduled = {false, false};
        assertTrue(
                HuntRewards.dispatchOnMain(
                        false,
                        true,
                        () -> scheduled[0] = true,
                        () -> scheduled[1] = true,
                        null));
        assertTrue(scheduled[0]);
        assertFalse(scheduled[1]);

        boolean[] direct = {false};
        assertTrue(
                HuntRewards.dispatchOnMain(
                        true,
                        false,
                        () -> {},
                        () -> direct[0] = true,
                        null));
        assertTrue(direct[0]);
    }
}
