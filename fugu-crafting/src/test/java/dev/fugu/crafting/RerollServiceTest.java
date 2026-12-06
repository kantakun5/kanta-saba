package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class RerollServiceTest {
    private static final AffixRecord COMMON_SWORD =
            new AffixRecord(Rarity.COMMON, List.of(new RolledAffix(AffixKind.ATTACK, 2)));
    private static final AffixRecord LEGENDARY_SWORD =
            new AffixRecord(
                    Rarity.LEGENDARY,
                    List.of(new RolledAffix(AffixKind.ATTACK, 8), new RolledAffix(AffixKind.CRIT, 15)));

    @Test
    void validateCandidateChecksEnabledInFlightItemAffixStackAndEconomy() {
        assertEquals(
                RerollService.CandidateStatus.DISABLED,
                RerollService.validateCandidate(false, false, true, "IRON_SWORD", 1, COMMON_SWORD));
        assertEquals(
                RerollService.CandidateStatus.IN_FLIGHT,
                RerollService.validateCandidate(true, true, true, "IRON_SWORD", 1, COMMON_SWORD));
        assertEquals(
                RerollService.CandidateStatus.NO_ITEM,
                RerollService.validateCandidate(true, false, true, null, 1, COMMON_SWORD));
        assertEquals(
                RerollService.CandidateStatus.NO_ITEM,
                RerollService.validateCandidate(true, false, true, "IRON_SWORD", 0, COMMON_SWORD));
        assertEquals(
                RerollService.CandidateStatus.NOT_TARGET_GEAR,
                RerollService.validateCandidate(true, false, true, "STICK", 1, COMMON_SWORD));
        assertEquals(
                RerollService.CandidateStatus.NO_AFFIX,
                RerollService.validateCandidate(true, false, true, "IRON_SWORD", 1, null));
        assertEquals(
                RerollService.CandidateStatus.STACKED_ITEM,
                RerollService.validateCandidate(true, false, true, "IRON_SWORD", 2, COMMON_SWORD));
        assertEquals(
                RerollService.CandidateStatus.ECONOMY_UNAVAILABLE,
                RerollService.validateCandidate(true, false, false, "IRON_SWORD", 1, COMMON_SWORD));
        assertEquals(
                RerollService.CandidateStatus.OK,
                RerollService.validateCandidate(true, false, true, "IRON_SWORD", 1, COMMON_SWORD));
        assertEquals(
                RerollService.CandidateStatus.OK,
                RerollService.validateCandidate(true, false, true, "IRON_HELMET", 1, COMMON_SWORD));
    }

    @Test
    void evaluateConfirmRequiresTwoClicksForHighRarityFullRerollOnly() {
        long t0 = 10_000L;
        assertEquals(
                RerollService.ConfirmDecision.NOT_REQUIRED,
                RerollService.evaluateConfirm(null, 0, RerollMode.KEEP_RARITY, Rarity.LEGENDARY, t0));
        assertEquals(
                RerollService.ConfirmDecision.NOT_REQUIRED,
                RerollService.evaluateConfirm(null, 0, RerollMode.FULL, Rarity.RARE, t0));

        assertEquals(
                RerollService.ConfirmDecision.PROMPT_CONFIRM,
                RerollService.evaluateConfirm(null, 3, RerollMode.FULL, Rarity.EPIC, t0));

        RerollService.ConfirmState state = RerollService.nextConfirmState(3, RerollMode.FULL, t0, 10);
        assertEquals(t0, state.createdAtMs());
        assertEquals(20_000L, state.expiresAtMs());

        // Within 300ms debounce window -> still PROMPT_CONFIRM and debounced
        assertTrue(RerollService.isConfirmDebounced(state, 3, RerollMode.FULL, t0));
        assertTrue(RerollService.isConfirmDebounced(state, 3, RerollMode.FULL, t0 + 299L));
        assertEquals(
                RerollService.ConfirmDecision.PROMPT_CONFIRM,
                RerollService.evaluateConfirm(state, 3, RerollMode.FULL, Rarity.EPIC, t0 + 299L));
        assertFalse(RerollService.isConfirmDebounced(state, 3, RerollMode.FULL, t0 + 300L));
        assertFalse(RerollService.isConfirmDebounced(state, 4, RerollMode.FULL, t0 + 100L));

        // Same slot & mode at/after 300ms within window -> CONFIRMED
        assertEquals(
                RerollService.ConfirmDecision.CONFIRMED,
                RerollService.evaluateConfirm(state, 3, RerollMode.FULL, Rarity.EPIC, t0 + 300L));
        assertEquals(
                RerollService.ConfirmDecision.CONFIRMED,
                RerollService.evaluateConfirm(state, 3, RerollMode.FULL, Rarity.EPIC, t0 + 5_000L));
        assertEquals(
                RerollService.ConfirmDecision.CONFIRMED,
                RerollService.evaluateConfirm(state, 3, RerollMode.FULL, Rarity.LEGENDARY, t0 + 10_000L));

        // Expired -> PROMPT_CONFIRM
        assertEquals(
                RerollService.ConfirmDecision.PROMPT_CONFIRM,
                RerollService.evaluateConfirm(state, 3, RerollMode.FULL, Rarity.LEGENDARY, t0 + 10_001L));

        // Different slot -> PROMPT_CONFIRM
        assertEquals(
                RerollService.ConfirmDecision.PROMPT_CONFIRM,
                RerollService.evaluateConfirm(state, 4, RerollMode.FULL, Rarity.EPIC, t0 + 1_000L));
    }

    @Test
    void matchesSnapshotRejectsNullAndMismatchedValues() {
        assertFalse(RerollService.matchesSnapshot(null, null));
        assertFalse(RerollService.matchesSnapshot("itemA", null));
        assertFalse(RerollService.matchesSnapshot(null, "itemA"));
        assertFalse(RerollService.matchesSnapshot("itemA", "itemB"));
        assertTrue(RerollService.matchesSnapshot("itemA", "itemA"));
    }

    @Test
    void messagesAreClearAndAccurate() {
        assertEquals(
                "現在経済システム停止中のためリロールできません",
                RerollService.validationMessage(RerollService.CandidateStatus.ECONOMY_UNAVAILABLE));
        assertEquals(
                "現在経済システム停止中のためリロールできません",
                RerollService.chargeFailureMessage(CraftEconomyClient.ChargeOutcome.CORE_INACTIVE, 50_000L, 2));
        assertTrue(
                RerollService.chargeFailureMessage(CraftEconomyClient.ChargeOutcome.INSUFFICIENT_FUNDS, 50_000L, 2)
                        .contains("500 コイン"));

        String summary =
                RerollService.formatResultMessage(
                        RerollMode.KEEP_RARITY, COMMON_SWORD, LEGENDARY_SWORD, 50_000L, 2);
        assertTrue(summary.contains("効果だけリロール"));
        assertTrue(summary.contains("コモン → レジェンダリー"));
        assertTrue(summary.contains("攻撃+ 8%"));
        assertTrue(summary.contains("会心+ 15%"));
        assertTrue(summary.contains("500 コイン"));
    }

    @Test
    void highRarityConfirmPromptUsesRarityWording() {
        String prompt = RerollService.highRarityConfirmPrompt(Rarity.LEGENDARY, 10);
        assertTrue(prompt.contains("レジェンダリー"));
        assertTrue(prompt.contains("レアリティが下がる可能性があります"));
        assertTrue(prompt.contains("10 秒以内"));
        assertFalse(prompt.contains("レア度が下がる"));
    }

    @Test
    void nextRerollCountSaturatesAtIntegerMaxValue() {
        assertEquals(1, RerollService.nextRerollCount(-5));
        assertEquals(1, RerollService.nextRerollCount(0));
        assertEquals(6, RerollService.nextRerollCount(5));
        assertEquals(Integer.MAX_VALUE, RerollService.nextRerollCount(Integer.MAX_VALUE - 1));
        assertEquals(Integer.MAX_VALUE, RerollService.nextRerollCount(Integer.MAX_VALUE));
    }

    @Test
    void runPostChargeApplyRefundsAutomaticallyOnRuntimeException() {
        AtomicInteger refundCalls = new AtomicInteger();
        StringBuilder captured = new StringBuilder();
        CraftEconomy fakeEco =
                new CraftEconomy() {
                    @Override
                    public boolean isAvailable() {
                        return true;
                    }

                    @Override
                    public Optional<Long> balanceMinor(UUID playerId) {
                        return Optional.of(100_000L);
                    }

                    @Override
                    public void chargeSinkAsync(
                            UUID payer,
                            long minor,
                            String reason,
                            String idemSuffix,
                            Consumer<CraftEconomyClient.ChargeOutcome> onMainThread) {}

                    @Override
                    public CompletableFuture<Boolean> refundSinkAsync(
                            UUID playerId, long minor, String reason, String idemSuffix) {
                        refundCalls.incrementAndGet();
                        captured.append(playerId)
                                .append('|')
                                .append(minor)
                                .append('|')
                                .append(reason)
                                .append('|')
                                .append(idemSuffix);
                        return CompletableFuture.completedFuture(true);
                    }
                };

        UUID playerId = UUID.fromString("11111111-2222-3333-4444-555555555555");
        assertTrue(
                RerollService.runPostChargeApply(
                        () -> {}, fakeEco, playerId, 50_000L, "seq-1", null));
        assertEquals(0, refundCalls.get());

        assertFalse(
                RerollService.runPostChargeApply(
                        () -> {
                            throw new IllegalStateException("boom");
                        },
                        fakeEco,
                        playerId,
                        50_000L,
                        "seq-2",
                        null));
        assertEquals(1, refundCalls.get());
        assertEquals(
                playerId + "|50000|craft_reroll_refund|refund-seq-2", captured.toString());
    }
}
