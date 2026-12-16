package dev.fugu.life.quest;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import dev.fugu.life.core.LifeJobId;
import dev.fugu.life.core.LifeQuestDrawer;

/**
 * Pure quest-set integrity judgement (spec 3.2.3 S6): four-state table with strictly no
 * side effects. {@link #evaluate} never writes; the separate local quarantine command lives
 * in {@link QuestSetRepository#quarantineInTx} and is invoked by callers only on
 * {@link IntegrityStatus#CORRUPT_CONFIRMED}.
 *
 * <ul>
 *   <li>{@code ALREADY_QUARANTINED} — pre-gate {@code quarantined=1}, block everything.</li>
 *   <li>{@code CATALOG_UNAVAILABLE_INDETERMINATE} — frozen catalog version unresolvable:
 *       non-destructive hold, never confused with confirmed corruption.</li>
 *   <li>{@code CORRUPT_CONFIRMED} — fingerprint mismatch on the resolved catalog, draw
 *       re-derivation mismatch, bonus-target mismatch, qgen/reroll journal mismatch, or any
 *       structural (slot count/day/template/status/progress) contradiction.</li>
 *   <li>{@code VALID} — all checks pass.</li>
 * </ul>
 */
public final class QuestSetIntegrityEvaluator {

    public enum IntegrityStatus {
        VALID,
        ALREADY_QUARANTINED,
        CATALOG_UNAVAILABLE_INDETERMINATE,
        CORRUPT_CONFIRMED
    }

    /** Frozen parent row ({@code life_daily_quest_sets}) plus the profile state version snapshot. */
    public record SetRow(
            String playerUuid,
            String dayKey,
            int questDefVersion,
            String catalogFingerprintSha256,
            String taxPolicyVersion,
            Integer initialMainJob0,
            Integer initialMainJob1,
            int bonusTargetJob,
            int rerollUsed,
            Integer rerolledSlot,
            Long rerollUsedAtMs,
            int quarantined,
            long stateVersion) {
    }

    /** One child row ({@code life_daily_quests}). */
    public record SlotRow(
            String playerUuid,
            String dayKey,
            int slot,
            int tier,
            int jobId,
            String initialTemplateId,
            String templateId,
            int goal,
            int progress,
            long rewardMinor,
            long rewardXp,
            int status,
            long questSlotVersion) {
    }

    /** Journal snapshot (kind + frozen result payload) used for qgen/reroll anchoring. */
    public record JournalSnapshot(String requestKind, String resultPayloadJson) {
    }

    /** Resolves the historical catalog for a frozen version; empty/null/exception = unavailable. */
    @FunctionalInterface
    public interface CatalogResolver {
        Optional<List<LifeQuestDrawer.QuestCandidate>> resolve(int questDefVersion) throws Exception;
    }

    public record Evaluation(IntegrityStatus status, List<String> corruptionReasons) {
        public Evaluation {
            Objects.requireNonNull(status, "status");
            corruptionReasons = List.copyOf(Objects.requireNonNull(corruptionReasons, "corruptionReasons"));
        }

        public boolean isValid() {
            return status == IntegrityStatus.VALID;
        }
    }

    private QuestSetIntegrityEvaluator() {
    }

    public static Evaluation evaluate(SetRow set, List<SlotRow> slots, JournalSnapshot qgenJournal,
                                      List<JournalSnapshot> rerollJournals, CatalogResolver resolver) {
        Objects.requireNonNull(set, "set");
        Objects.requireNonNull(slots, "slots");
        Objects.requireNonNull(resolver, "resolver");
        List<JournalSnapshot> rerolls = rerollJournals == null ? List.of() : rerollJournals;

        // Pre-gate: already quarantined blocks every entry point with zero diff.
        if (set.quarantined() == 1) {
            return new Evaluation(IntegrityStatus.ALREADY_QUARANTINED, List.of());
        }

        // Historical catalog resolution: unavailable means indeterminate hold, never quarantine.
        List<LifeQuestDrawer.QuestCandidate> catalog;
        try {
            Optional<List<LifeQuestDrawer.QuestCandidate>> resolved = resolver.resolve(set.questDefVersion());
            if (resolved == null || resolved.isEmpty() || resolved.get().isEmpty()) {
                return new Evaluation(IntegrityStatus.CATALOG_UNAVAILABLE_INDETERMINATE, List.of());
            }
            catalog = LifeQuestDrawer.normalizeCatalog(resolved.get());
        } catch (Exception e) {
            return new Evaluation(IntegrityStatus.CATALOG_UNAVAILABLE_INDETERMINATE, List.of());
        }

        List<String> reasons = new ArrayList<>();
        // Real calendar day (DB CHECK only bounds month/day ranges; LocalDate is the app layer).
        try {
            LocalDate.parse(set.dayKey());
        } catch (DateTimeParseException | NullPointerException e) {
            reasons.add("DAY_KEY_NOT_REAL_DATE");
        }
        if (set.initialMainJob1() != null
                && (set.initialMainJob0() == null || set.initialMainJob0() >= set.initialMainJob1())) {
            reasons.add("INITIAL_MAIN_ORDER");
        }
        String catalogFingerprint = LifeQuestDrawer.catalogFingerprintSha256(set.questDefVersion(), catalog);
        if (!catalogFingerprint.equals(set.catalogFingerprintSha256())) {
            reasons.add("CATALOG_FINGERPRINT_MISMATCH");
        }

        List<SlotRow> sorted = new ArrayList<>(slots);
        sorted.sort(Comparator.comparingInt(SlotRow::slot));
        if (sorted.size() != 3) {
            reasons.add("SLOT_COUNT_NOT_3");
        }
        Set<Integer> slotIds = new HashSet<>();
        Set<String> templateIds = new HashSet<>();
        SlotRow slot0 = null;
        for (SlotRow slot : sorted) {
            slotIds.add(slot.slot());
            if (!templateIds.add(slot.templateId())) {
                reasons.add("DUPLICATE_TEMPLATE_ID");
            }
            if (!set.dayKey().equals(slot.dayKey())) {
                reasons.add("SLOT_DAY_KEY_MISMATCH");
            }
            if (slot.tier() != slot.slot() || slot.slot() < 0 || slot.slot() > 2) {
                reasons.add("SLOT_TIER_MISMATCH");
            }
            if (slot.status() < 0 || slot.status() > 5) {
                reasons.add("SLOT_STATUS_RANGE");
            }
            if (slot.progress() < 0 || slot.progress() > slot.goal()) {
                reasons.add("SLOT_PROGRESS_RANGE");
            }
            LifeQuestDrawer.QuestCandidate current = candidateByTemplate(catalog, slot.templateId());
            if (current == null) {
                reasons.add("CURRENT_TEMPLATE_NOT_IN_CATALOG");
            } else if (current.tierOrdinal() != slot.slot() || current.jobOrdinal() != slot.jobId()
                    || current.goal() != slot.goal() || current.rewardMinor() != slot.rewardMinor()
                    || current.rewardXp() != slot.rewardXp()) {
                reasons.add("CURRENT_TEMPLATE_TUPLE_MISMATCH");
            }
            if (candidateByTemplate(catalog, slot.initialTemplateId()) == null) {
                reasons.add("INITIAL_TEMPLATE_NOT_IN_CATALOG");
            }
            if (slot.slot() == 0) {
                slot0 = slot;
            }
        }
        if (!slotIds.equals(Set.of(0, 1, 2))) {
            reasons.add("SLOT_IDS_NOT_012");
        }

        // Bonus target derivation (frozen initial main head, else slot-0 initial template job).
        if (set.initialMainJob0() != null) {
            if (set.bonusTargetJob() != set.initialMainJob0()) {
                reasons.add("BONUS_TARGET_MISMATCH");
            }
        } else if (slot0 != null) {
            LifeQuestDrawer.QuestCandidate initial0 = candidateByTemplate(catalog, slot0.initialTemplateId());
            if (initial0 == null || initial0.jobOrdinal() != set.bonusTargetJob()) {
                reasons.add("BONUS_TARGET_MISMATCH");
            }
        } else {
            reasons.add("BONUS_TARGET_UNRESOLVABLE");
        }

        // Initial draw re-derivation from frozen inputs (deterministic, step 0).
        List<LifeQuestDrawer.QuestCandidate> initialDraw = null;
        UUID playerUuid;
        try {
            playerUuid = UUID.fromString(set.playerUuid());
        } catch (RuntimeException e) {
            reasons.add("PLAYER_UUID_INVALID");
            playerUuid = null;
        }
        if (playerUuid != null && slotIds.equals(Set.of(0, 1, 2)) && sorted.size() == 3) {
            try {
                initialDraw = LifeQuestDrawer.drawInitial(set.dayKey(), playerUuid, set.questDefVersion(),
                        jobOrNull(set.initialMainJob0()), jobOrNull(set.initialMainJob1()), catalog);
                for (int i = 0; i < 3; i++) {
                    if (!initialDraw.get(i).templateId().equals(sorted.get(i).initialTemplateId())) {
                        reasons.add("INITIAL_DRAW_MISMATCH");
                        break;
                    }
                }
            } catch (RuntimeException e) {
                reasons.add("INITIAL_DRAW_UNRESOLVABLE");
            }
        }

        // qgen journal anchor.
        if (qgenJournal == null) {
            reasons.add("QGEN_JOURNAL_MISSING");
        } else {
            String payload = qgenJournal.resultPayloadJson();
            if (!"quest_generate".equals(qgenJournal.requestKind())
                    || !set.dayKey().equals(QuestPayloadJson.extractString(payload, "dayKey"))
                    || !Objects.equals(QuestPayloadJson.extractInt(payload, "questDefVersion"), set.questDefVersion())
                    || !set.catalogFingerprintSha256().equals(
                            QuestPayloadJson.extractString(payload, "catalogFingerprintSha256"))
                    || !set.taxPolicyVersion().equals(QuestPayloadJson.extractString(payload, "taxPolicyVersion"))
                    || !Objects.equals(QuestPayloadJson.extractInt(payload, "bonusTargetJob"), set.bonusTargetJob())) {
                reasons.add("QGEN_JOURNAL_MISMATCH");
            } else {
                List<String> anchored = QuestPayloadJson.extractStringArray(payload, "initialTemplateIds");
                List<String> actualInitial = sorted.stream().map(SlotRow::initialTemplateId).toList();
                if (!actualInitial.equals(anchored)) {
                    reasons.add("QGEN_INITIAL_TEMPLATES_MISMATCH");
                }
            }
        }

        // reroll journal anchoring + re-derivation.
        if (set.rerollUsed() == 0) {
            if (!rerolls.isEmpty()) {
                reasons.add("REROLL_JOURNAL_UNEXPECTED");
            }
            if (set.rerolledSlot() != null || set.rerollUsedAtMs() != null) {
                reasons.add("REROLL_FIELDS_NOT_NULL");
            }
            for (SlotRow slot : sorted) {
                if (!slot.templateId().equals(slot.initialTemplateId())) {
                    reasons.add("REROLL_USED_0_BUT_TEMPLATE_CHANGED");
                    break;
                }
            }
        } else if (set.rerollUsed() == 1) {
            if (set.rerolledSlot() == null || set.rerollUsedAtMs() == null) {
                reasons.add("REROLL_FIELDS_NULL");
            }
            if (rerolls.size() != 1) {
                reasons.add("REROLL_JOURNAL_COUNT");
            } else if (set.rerolledSlot() != null && set.rerolledSlot() >= 0 && set.rerolledSlot() <= 2) {
                String payload = rerolls.get(0).resultPayloadJson();
                SlotRow rerolled = null;
                for (SlotRow slot : sorted) {
                    if (slot.slot() == set.rerolledSlot()) {
                        rerolled = slot;
                    } else if (!slot.templateId().equals(slot.initialTemplateId())) {
                        reasons.add("REROLL_OTHER_SLOT_CHANGED");
                    }
                }
                if (rerolled == null
                        || !"quest_reroll".equals(rerolls.get(0).requestKind())
                        || !set.dayKey().equals(QuestPayloadJson.extractString(payload, "dayKey"))
                        || !Objects.equals(QuestPayloadJson.extractInt(payload, "questDefVersion"), set.questDefVersion())
                        || !Objects.equals(QuestPayloadJson.extractInt(payload, "rerolledSlot"), set.rerolledSlot())
                        || !rerolled.initialTemplateId().equals(QuestPayloadJson.extractString(payload, "oldTemplateId"))
                        || !rerolled.templateId().equals(QuestPayloadJson.extractString(payload, "newTemplateId"))
                        || !Objects.equals(QuestPayloadJson.extractLong(payload, "rerollUsedAtMs"), set.rerollUsedAtMs())) {
                    reasons.add("REROLL_JOURNAL_MISMATCH");
                }
                if (rerolled != null && rerolled.templateId().equals(rerolled.initialTemplateId())) {
                    reasons.add("REROLL_TEMPLATE_UNCHANGED");
                }
                if (rerolled != null && rerolled.questSlotVersion() < 1) {
                    reasons.add("REROLL_SLOT_VERSION_LT_1");
                }
                if (rerolled != null && initialDraw != null && playerUuid != null) {
                    try {
                        LifeQuestDrawer.QuestCandidate expected = LifeQuestDrawer.drawReroll(
                                set.dayKey(), playerUuid, set.questDefVersion(),
                                jobOrNull(set.initialMainJob0()), jobOrNull(set.initialMainJob1()),
                                catalog, initialDraw, set.rerolledSlot());
                        if (!expected.templateId().equals(rerolled.templateId())) {
                            reasons.add("REROLL_DRAW_MISMATCH");
                        }
                    } catch (RuntimeException e) {
                        reasons.add("REROLL_DRAW_UNRESOLVABLE");
                    }
                }
            }
        } else {
            reasons.add("REROLL_USED_RANGE");
        }

        if (reasons.isEmpty()) {
            return new Evaluation(IntegrityStatus.VALID, List.of());
        }
        return new Evaluation(IntegrityStatus.CORRUPT_CONFIRMED, List.copyOf(new HashSet<>(reasons)));
    }

    private static LifeQuestDrawer.QuestCandidate candidateByTemplate(
            List<LifeQuestDrawer.QuestCandidate> catalog, String templateId) {
        if (templateId == null) {
            return null;
        }
        for (LifeQuestDrawer.QuestCandidate candidate : catalog) {
            if (candidate.templateId().equals(templateId)) {
                return candidate;
            }
        }
        return null;
    }

    private static LifeJobId jobOrNull(Integer ordinal) {
        return ordinal == null ? null : LifeJobId.fromOrdinal(ordinal);
    }
}
