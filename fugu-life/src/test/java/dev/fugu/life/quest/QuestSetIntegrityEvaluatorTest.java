package dev.fugu.life.quest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import dev.fugu.life.core.LifeJobId;
import dev.fugu.life.core.LifeQuestDrawer;
import dev.fugu.life.quest.QuestSetIntegrityEvaluator.CatalogResolver;
import dev.fugu.life.quest.QuestSetIntegrityEvaluator.Evaluation;
import dev.fugu.life.quest.QuestSetIntegrityEvaluator.IntegrityStatus;
import dev.fugu.life.quest.QuestSetIntegrityEvaluator.JournalSnapshot;
import dev.fugu.life.quest.QuestSetIntegrityEvaluator.SetRow;
import dev.fugu.life.quest.QuestSetIntegrityEvaluator.SlotRow;

class QuestSetIntegrityEvaluatorTest {

    private static final String PLAYER = "00000000-0000-4000-8000-000000000001";
    private static final String DAY = "2026-12-13";

    private static LifeQuestDrawer.QuestCandidate candidate(int tier, int job, String template,
                                                            int goal, long rewardMinor, long rewardXp) {
        return new LifeQuestDrawer.QuestCandidate(
                LifeQuestDrawer.QuestTier.fromOrdinal(tier), LifeJobId.fromOrdinal(job), template,
                goal, rewardMinor, rewardXp);
    }

    private static List<LifeQuestDrawer.QuestCandidate> catalog() {
        return List.of(
                candidate(0, 0, "b_miner_coal", 10, 100_000L, 250L),
                candidate(0, 0, "b_miner_stone", 10, 100_000L, 250L),
                candidate(0, 1, "b_chef_wheat", 10, 100_000L, 250L),
                candidate(1, 3, "i_smith_anvil", 5, 250_000L, 600L),
                candidate(1, 3, "i_smith_iron", 5, 250_000L, 600L),
                candidate(1, 3, "i_smith_repair", 5, 250_000L, 600L),
                candidate(2, 0, "e_miner_diamond", 3, 400_000L, 1_200L),
                candidate(2, 4, "e_alch_brew", 3, 400_000L, 1_200L),
                candidate(2, 5, "e_arch_build", 3, 400_000L, 1_200L));
    }

    private static CatalogResolver resolverV1() {
        return version -> version == 1 ? Optional.of(catalog()) : Optional.empty();
    }

    private static String fingerprint() {
        return LifeQuestDrawer.catalogFingerprintSha256(1, catalog());
    }

    private static SetRow baseSet() {
        return new SetRow(PLAYER, DAY, 1, fingerprint(), "v1", 0, 3, 0, 0, null, null, 0, 7L);
    }

    private static List<SlotRow> baseSlots() {
        return List.of(
                new SlotRow(PLAYER, DAY, 0, 0, 0, "b_miner_coal", "b_miner_coal", 10, 0, 100_000L, 250L, 0, 0L),
                new SlotRow(PLAYER, DAY, 1, 1, 3, "i_smith_repair", "i_smith_repair", 5, 0, 250_000L, 600L, 0, 0L),
                new SlotRow(PLAYER, DAY, 2, 2, 4, "e_alch_brew", "e_alch_brew", 3, 0, 400_000L, 1_200L, 0, 0L));
    }

    private static JournalSnapshot qgen() {
        String payload = "{\"dayKey\":\"" + DAY + "\",\"questDefVersion\":1,"
                + "\"catalogFingerprintSha256\":\"" + fingerprint() + "\","
                + "\"taxPolicyVersion\":\"v1\","
                + "\"initialTemplateIds\":[\"b_miner_coal\",\"i_smith_repair\",\"e_alch_brew\"],"
                + "\"bonusTargetJob\":0}";
        return new JournalSnapshot("quest_generate", payload);
    }

    @Test
    void validGoldenSetPassesPureEvaluation() {
        Evaluation evaluation = QuestSetIntegrityEvaluator.evaluate(
                baseSet(), baseSlots(), qgen(), List.of(), resolverV1());
        assertEquals(IntegrityStatus.VALID, evaluation.status());
        assertTrue(evaluation.corruptionReasons().isEmpty());
        // pure: repeated evaluation is identical and side-effect free (no DB handle exists here)
        Evaluation again = QuestSetIntegrityEvaluator.evaluate(
                baseSet(), baseSlots(), qgen(), List.of(), resolverV1());
        assertEquals(evaluation, again);
    }

    @Test
    void alreadyQuarantinedPreGateWinsEvenWhenCatalogMissing() {
        SetRow quarantined = new SetRow(PLAYER, DAY, 1, fingerprint(), "v1", 0, 3, 0,
                0, null, null, 1, 7L);
        Evaluation evaluation = QuestSetIntegrityEvaluator.evaluate(
                quarantined, baseSlots(), qgen(), List.of(), version -> Optional.empty());
        assertEquals(IntegrityStatus.ALREADY_QUARANTINED, evaluation.status());
    }

    @Test
    void catalogUnavailableIsIndeterminateHoldNotCorruption() {
        Evaluation empty = QuestSetIntegrityEvaluator.evaluate(
                baseSet(), baseSlots(), qgen(), List.of(), version -> Optional.empty());
        assertEquals(IntegrityStatus.CATALOG_UNAVAILABLE_INDETERMINATE, empty.status());
        Evaluation throwing = QuestSetIntegrityEvaluator.evaluate(
                baseSet(), baseSlots(), qgen(), List.of(),
                version -> {
                    throw new IllegalStateException("catalog store down");
                });
        assertEquals(IntegrityStatus.CATALOG_UNAVAILABLE_INDETERMINATE, throwing.status());
    }

    @Test
    void fingerprintMismatchOnResolvedCatalogIsCorruptConfirmed() {
        SetRow wrong = new SetRow(PLAYER, DAY, 1, "0".repeat(64), "v1", 0, 3, 0,
                0, null, null, 0, 7L);
        Evaluation evaluation = QuestSetIntegrityEvaluator.evaluate(
                wrong, baseSlots(), qgen(), List.of(), resolverV1());
        assertEquals(IntegrityStatus.CORRUPT_CONFIRMED, evaluation.status());
        assertTrue(evaluation.corruptionReasons().contains("CATALOG_FINGERPRINT_MISMATCH"));
    }

    @Test
    void initialDrawMismatchIsCorrupt() {
        List<SlotRow> slots = List.of(
                new SlotRow(PLAYER, DAY, 0, 0, 0, "b_miner_stone", "b_miner_stone", 10, 0, 100_000L, 250L, 0, 0L),
                baseSlots().get(1), baseSlots().get(2));
        Evaluation evaluation = QuestSetIntegrityEvaluator.evaluate(
                baseSet(), slots, qgen(), List.of(), resolverV1());
        assertEquals(IntegrityStatus.CORRUPT_CONFIRMED, evaluation.status());
        assertTrue(evaluation.corruptionReasons().contains("INITIAL_DRAW_MISMATCH"));
    }

    @Test
    void bonusTargetMismatchIsCorrupt() {
        SetRow wrong = new SetRow(PLAYER, DAY, 1, fingerprint(), "v1", 0, 3, 1,
                0, null, null, 0, 7L);
        Evaluation evaluation = QuestSetIntegrityEvaluator.evaluate(
                wrong, baseSlots(), qgen(), List.of(), resolverV1());
        assertEquals(IntegrityStatus.CORRUPT_CONFIRMED, evaluation.status());
        assertTrue(evaluation.corruptionReasons().stream().anyMatch(r -> r.contains("BONUS")));
    }

    @Test
    void missingOrMismatchedQgenJournalIsCorrupt() {
        assertEquals(IntegrityStatus.CORRUPT_CONFIRMED, QuestSetIntegrityEvaluator.evaluate(
                baseSet(), baseSlots(), null, List.of(), resolverV1()).status());
        JournalSnapshot tampered = new JournalSnapshot("quest_generate", qgen().resultPayloadJson()
                .replace("\"v1\"", "\"v9\""));
        Evaluation evaluation = QuestSetIntegrityEvaluator.evaluate(
                baseSet(), baseSlots(), tampered, List.of(), resolverV1());
        assertEquals(IntegrityStatus.CORRUPT_CONFIRMED, evaluation.status());
        assertTrue(evaluation.corruptionReasons().contains("QGEN_JOURNAL_MISMATCH"));
    }

    @Test
    void structuralProblemsAndFakeCalendarDayAreCorrupt() {
        List<SlotRow> twoSlots = baseSlots().subList(0, 2);
        assertEquals(IntegrityStatus.CORRUPT_CONFIRMED, QuestSetIntegrityEvaluator.evaluate(
                baseSet(), twoSlots, qgen(), List.of(), resolverV1()).status());
        SetRow fakeDay = new SetRow(PLAYER, "2026-02-30", 1, fingerprint(), "v1", 0, 3, 0,
                0, null, null, 0, 7L);
        Evaluation evaluation = QuestSetIntegrityEvaluator.evaluate(
                fakeDay, baseSlots(), qgen(), List.of(), resolverV1());
        assertEquals(IntegrityStatus.CORRUPT_CONFIRMED, evaluation.status());
        assertTrue(evaluation.corruptionReasons().contains("DAY_KEY_NOT_REAL_DATE"));
    }

    @Test
    void rerolledGoldenSetValidatesWithJournalAnchorAndRederivation() {
        SetRow rerolled = new SetRow(PLAYER, DAY, 1, fingerprint(), "v1", 0, 3, 0,
                1, 1, 12345L, 0, 8L);
        List<SlotRow> slots = List.of(
                baseSlots().get(0),
                new SlotRow(PLAYER, DAY, 1, 1, 3, "i_smith_repair", "i_smith_iron", 5, 0,
                        250_000L, 600L, 0, 1L),
                baseSlots().get(2));
        String payload = "{\"dayKey\":\"" + DAY + "\",\"questDefVersion\":1,\"rerolledSlot\":1,"
                + "\"oldTemplateId\":\"i_smith_repair\",\"newTemplateId\":\"i_smith_iron\","
                + "\"rerollUsedAtMs\":12345}";
        Evaluation evaluation = QuestSetIntegrityEvaluator.evaluate(
                rerolled, slots, qgen(), List.of(new JournalSnapshot("quest_reroll", payload)),
                resolverV1());
        assertEquals(IntegrityStatus.VALID, evaluation.status(),
                () -> "reasons=" + evaluation.corruptionReasons());
        // missing reroll journal for a used reroll is corruption
        assertEquals(IntegrityStatus.CORRUPT_CONFIRMED, QuestSetIntegrityEvaluator.evaluate(
                rerolled, slots, qgen(), List.of(), resolverV1()).status());
        // reroll_used=0 but a template changed is corruption
        Evaluation changed = QuestSetIntegrityEvaluator.evaluate(
                baseSet(), slots, qgen(), List.of(), resolverV1());
        assertEquals(IntegrityStatus.CORRUPT_CONFIRMED, changed.status());
    }
}
