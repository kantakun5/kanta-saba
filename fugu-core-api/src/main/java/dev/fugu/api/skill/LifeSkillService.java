package dev.fugu.api.skill;

import java.time.Instant;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Pure-Java life-skill SPI (no Bukkit/Paper types).
 *
 * <p>When no provider is registered, callers fall back to {@link #NOOP}: query methods grant no
 * benefit (level 1, no main jobs, zero XP) and activity recording reports {@link
 * ActivityRecordStatus#UNCONNECTED}. Implementations must never register themselves from this
 * type; registration is the provider plugin's responsibility.
 *
 * <p>Section 3.4 of {@code docs/batches/B-245-FUGU-LIFE-REBORN.md} fixes the nested record and
 * enum shapes below. Per-job bonus-indicator method names and units (fishing/alchemy/crafting/
 * cooking/merchant/explorer indicators) are not fixed in section 3.4, so they are deliberately
 * not invented here; the named core queries are {@link #getJobLevel}, {@link #isMainJob}, {@link
 * #getMainJobs} and {@link #getProfile}.
 */
public interface LifeSkillService {

    /** Seven life jobs, stable id {@code 0..6} equal to {@link #ordinal()}. */
    enum LifeJobKey {
        MINER(0, "採掘師"),
        HARVESTER_CHEF(1, "農林料理師"),
        ANGLER(2, "漁師"),
        BLACKSMITH(3, "鍛冶職人"),
        ALCHEMIST(4, "錬金術師"),
        ARCHITECT(5, "建築士"),
        EXPLORER(6, "探検家");

        private final int stableId;
        private final String displayName;

        LifeJobKey(int stableId, String displayName) {
            this.stableId = stableId;
            this.displayName = displayName;
        }

        /** Stable wire/DB id, {@code 0..6}, identical to {@link #ordinal()}. */
        public int stableId() {
            return stableId;
        }

        /** Japanese display name. */
        public String displayName() {
            return displayName;
        }

        /** Returns the job with the given stable id. */
        public static LifeJobKey fromStableId(int stableId) {
            for (LifeJobKey job : values()) {
                if (job.stableId == stableId) {
                    return job;
                }
            }
            throw new IllegalArgumentException("stableId must be 0..6: " + stableId);
        }
    }

    /** Reward branches an activity can freeze and claim at most once per parent. */
    enum RewardBranch {
        COIN_PAYOUT,
        JOB_XP,
        QUEST_PROGRESS,
        RUNE_XP,
        BYPRODUCT
    }

    /** Top-level outcome of {@link #recordActivity} / {@link #backfillReservedBranches}. */
    enum ActivityRecordStatus {
        UNCONNECTED,
        ACCEPTED,
        DUPLICATE,
        DUPLICATE_CROSS_SOURCE,
        MIXED_PARTIAL_BRANCHES,
        REJECTED,
        TEMPORARILY_BLOCKED,
        PENDING_OUTCOME_UNKNOWN,
        UNKNOWN_QUARANTINED,
        QUARANTINED_CONFLICT
    }

    /** Per-branch outcome state. */
    enum BranchState {
        COMPLETED,
        RESERVED_UNFINISHED,
        PENDING_NOT_APPLIED,
        REJECTED_NOT_ELIGIBLE,
        PENDING_OUTCOME_UNKNOWN,
        UNKNOWN_QUARANTINED,
        QUARANTINED_CONFLICT
    }

    /**
     * Length-prefixed canonical parent id. {@code domain} and {@code entityKind} are {@code
     * ^[a-z][a-z0-9_-]{1,23}$}; {@code components} has {@code 1..4} elements, each {@code
     * ^[A-Za-z0-9._-]{1,64}$}. {@link #canonicalString()} is injective and at most {@code 326}
     * ASCII characters.
     */
    record CanonicalParentId(String domain, String entityKind, List<String> components) {
        /** Maximum length of {@link #canonicalString()}. */
        public static final int MAX_CANONICAL_LENGTH = 326;

        public CanonicalParentId {
            Objects.requireNonNull(domain, "domain");
            Objects.requireNonNull(entityKind, "entityKind");
            components = List.copyOf(Objects.requireNonNull(components, "components"));
            if (!isDomainLike(domain)) {
                throw new IllegalArgumentException("domain must match ^[a-z][a-z0-9_-]{1,23}$");
            }
            if (!isDomainLike(entityKind)) {
                throw new IllegalArgumentException(
                        "entityKind must match ^[a-z][a-z0-9_-]{1,23}$");
            }
            if (components.isEmpty() || components.size() > 4) {
                throw new IllegalArgumentException(
                        "components size must be 1..4: " + components.size());
            }
            for (String component : components) {
                if (!isComponent(component)) {
                    throw new IllegalArgumentException(
                            "component must match ^[A-Za-z0-9._-]{1,64}$");
                }
            }
        }

        /**
         * Injective canonical form {@code <domain>:<entityKind>:v1:<compCount>:<len>/<comp>...}
         * with a {@code :} separator before each length-prefixed component.
         */
        public String canonicalString() {
            StringBuilder out = new StringBuilder();
            out.append(domain).append(':').append(entityKind).append(":v1:");
            out.append(components.size());
            for (String component : components) {
                out.append(':').append(component.length()).append('/').append(component);
            }
            return out.toString();
        }

        private static boolean isDomainLike(String value) {
            if (value.length() < 2 || value.length() > 24) {
                return false;
            }
            char first = value.charAt(0);
            if (first < 'a' || first > 'z') {
                return false;
            }
            for (int i = 1; i < value.length(); i++) {
                char c = value.charAt(i);
                boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-';
                if (!ok) {
                    return false;
                }
            }
            return true;
        }

        private static boolean isComponent(String value) {
            if (value.isEmpty() || value.length() > 64) {
                return false;
            }
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                boolean ok =
                        (c >= 'A' && c <= 'Z')
                                || (c >= 'a' && c <= 'z')
                                || (c >= '0' && c <= '9')
                                || c == '.'
                                || c == '_'
                                || c == '-';
                if (!ok) {
                    return false;
                }
            }
            return true;
        }
    }

    /**
     * Per-branch outcome. {@code resultId} is a non-empty string only when {@code state ==
     * COMPLETED}; for every other state it must be exactly {@code null}.
     */
    record BranchOutcome(RewardBranch branch, BranchState state, String resultId) {
        public BranchOutcome {
            Objects.requireNonNull(branch, "branch");
            Objects.requireNonNull(state, "state");
            if (state == BranchState.COMPLETED) {
                if (resultId == null || resultId.isEmpty()) {
                    throw new IllegalArgumentException(
                            "resultId must be non-empty when state is COMPLETED");
                }
            } else if (resultId != null) {
                throw new IllegalArgumentException(
                        "resultId must be null unless state is COMPLETED");
            }
        }
    }

    /**
     * Unified result of activity recording and backfill. {@code reasonCode} is restricted to the
     * closed set of 20 codes in {@link #REASON_CODES} and must pair with {@code status} as fixed
     * by section 3.4; {@code "REQUEST_ID_CONFLICT"} is never valid here.
     */
    record ActivityRecordResult(
            ActivityRecordStatus status,
            String reasonCode,
            String canonicalParentId,
            Map<RewardBranch, BranchOutcome> branchOutcomes) {

        /** The closed set of exactly 20 permitted reason codes. */
        public static final Set<String> REASON_CODES =
                Set.of(
                        "OK",
                        "DUPLICATE",
                        "DUPLICATE_CROSS_SOURCE",
                        "MIXED_PARTIAL_BRANCHES",
                        "LOCAL_COMMIT_OUTCOME_UNKNOWN",
                        "TEMPORARY_QUERY_UNAVAILABLE",
                        "CLOCK_REGRESSION_BLOCKED",
                        "CORE_MAINTENANCE_BLOCKED",
                        "QUEST_CATALOG_VERSION_UNAVAILABLE",
                        "SOURCE_NOT_REGISTERED",
                        "INVALID_PARENT_ID",
                        "INVALID_EVENT_PAYLOAD",
                        "PARENT_NOT_FOUND",
                        "EMPTY_BRANCHES",
                        "BRANCH_NOT_ELIGIBLE",
                        "USE_BACKFILL_PATH",
                        "PARENT_CONFLICT",
                        "ALREADY_QUARANTINED",
                        "UNRESOLVED_PARENT_OR_MOCK_STATE",
                        "QUEST_SET_QUARANTINED");

        public ActivityRecordResult {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(reasonCode, "reasonCode");
            Objects.requireNonNull(canonicalParentId, "canonicalParentId");
            branchOutcomes = Map.copyOf(Objects.requireNonNull(branchOutcomes, "branchOutcomes"));
            if (!REASON_CODES.contains(reasonCode)) {
                throw new IllegalArgumentException("reasonCode is not in the closed set: " + reasonCode);
            }
            if (!isAllowedPair(status, reasonCode)) {
                throw new IllegalArgumentException(
                        "reasonCode " + reasonCode + " is not allowed for status " + status);
            }
            if (canonicalParentId.isEmpty()
                    || canonicalParentId.length() > CanonicalParentId.MAX_CANONICAL_LENGTH) {
                throw new IllegalArgumentException(
                        "canonicalParentId length must be 1..326: " + canonicalParentId.length());
            }
            for (Map.Entry<RewardBranch, BranchOutcome> entry : branchOutcomes.entrySet()) {
                if (entry.getKey() != entry.getValue().branch()) {
                    throw new IllegalArgumentException(
                            "branchOutcomes key must equal outcome branch: " + entry.getKey());
                }
            }
        }

        private static boolean isAllowedPair(ActivityRecordStatus status, String reasonCode) {
            return switch (status) {
                case UNCONNECTED -> "SOURCE_NOT_REGISTERED".equals(reasonCode);
                case ACCEPTED -> "OK".equals(reasonCode);
                case DUPLICATE -> "DUPLICATE".equals(reasonCode);
                case DUPLICATE_CROSS_SOURCE -> "DUPLICATE_CROSS_SOURCE".equals(reasonCode);
                case MIXED_PARTIAL_BRANCHES -> "MIXED_PARTIAL_BRANCHES".equals(reasonCode);
                case REJECTED ->
                        switch (reasonCode) {
                            case "SOURCE_NOT_REGISTERED",
                                    "INVALID_PARENT_ID",
                                    "INVALID_EVENT_PAYLOAD",
                                    "PARENT_NOT_FOUND",
                                    "EMPTY_BRANCHES",
                                    "BRANCH_NOT_ELIGIBLE",
                                    "USE_BACKFILL_PATH" -> true;
                            default -> false;
                        };
                case TEMPORARILY_BLOCKED ->
                        switch (reasonCode) {
                            case "CLOCK_REGRESSION_BLOCKED",
                                    "CORE_MAINTENANCE_BLOCKED",
                                    "QUEST_CATALOG_VERSION_UNAVAILABLE" -> true;
                            default -> false;
                        };
                case PENDING_OUTCOME_UNKNOWN ->
                        switch (reasonCode) {
                            case "LOCAL_COMMIT_OUTCOME_UNKNOWN",
                                    "TEMPORARY_QUERY_UNAVAILABLE" -> true;
                            default -> false;
                        };
                case UNKNOWN_QUARANTINED ->
                        switch (reasonCode) {
                            case "UNRESOLVED_PARENT_OR_MOCK_STATE",
                                    "QUEST_SET_QUARANTINED",
                                    "ALREADY_QUARANTINED" -> true;
                            default -> false;
                        };
                case QUARANTINED_CONFLICT ->
                        switch (reasonCode) {
                            case "PARENT_CONFLICT", "ALREADY_QUARANTINED" -> true;
                            default -> false;
                        };
                default -> false;
            };
        }
    }

    /**
     * Immutable profile snapshot. {@code mainJobs} holds at most two distinct jobs; {@code levels}
     * and {@code totalXp} cover the same job set, levels are {@code 1..100} and XP is {@code >= 0}.
     */
    record LifeProfileSnapshot(
            UUID playerId,
            List<LifeJobKey> mainJobs,
            Map<LifeJobKey, Integer> levels,
            Map<LifeJobKey, Long> totalXp) {
        public LifeProfileSnapshot {
            Objects.requireNonNull(playerId, "playerId");
            mainJobs = List.copyOf(Objects.requireNonNull(mainJobs, "mainJobs"));
            levels = Map.copyOf(Objects.requireNonNull(levels, "levels"));
            totalXp = Map.copyOf(Objects.requireNonNull(totalXp, "totalXp"));
            if (mainJobs.size() > 2) {
                throw new IllegalArgumentException("mainJobs size must be <= 2: " + mainJobs.size());
            }
            if (new HashSet<>(mainJobs).size() != mainJobs.size()) {
                throw new IllegalArgumentException("mainJobs must not contain duplicates");
            }
            if (!levels.keySet().equals(totalXp.keySet())) {
                throw new IllegalArgumentException("levels and totalXp must cover the same jobs");
            }
            for (Map.Entry<LifeJobKey, Integer> entry : levels.entrySet()) {
                int level = entry.getValue();
                if (level < 1 || level > 100) {
                    throw new IllegalArgumentException("level must be 1..100: " + level);
                }
            }
            for (Long xp : totalXp.values()) {
                if (xp < 0) {
                    throw new IllegalArgumentException("totalXp must be >= 0: " + xp);
                }
            }
        }
    }

    /**
     * Activity carrier event. Structural fields are non-null and collections are defensively
     * copied, but semantic validity (source registration, {@code count}, {@code evidenceVersion},
     * digest format, branch eligibility) is the service layer's decision: implementations report
     * it as {@code REJECTED} results instead of the carrier rejecting construction, so that those
     * rejection paths remain reachable through this typed API.
     */
    record LifeActivityEvent(
            String sourceId,
            String operationId,
            CanonicalParentId parentId,
            Set<RewardBranch> requestedBranches,
            UUID playerId,
            LifeJobKey job,
            String actionKey,
            int count,
            Instant completedAt,
            int evidenceVersion,
            String evidenceDigest) {
        public LifeActivityEvent {
            Objects.requireNonNull(sourceId, "sourceId");
            Objects.requireNonNull(operationId, "operationId");
            Objects.requireNonNull(parentId, "parentId");
            requestedBranches =
                    Set.copyOf(Objects.requireNonNull(requestedBranches, "requestedBranches"));
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(job, "job");
            Objects.requireNonNull(actionKey, "actionKey");
            Objects.requireNonNull(completedAt, "completedAt");
            Objects.requireNonNull(evidenceDigest, "evidenceDigest");
        }
    }

    /**
     * Strict attributed-activity request (B-302 R4-F/R5-F): like {@link LifeActivityEvent} but the
     * caller additionally fixes the {@code attributionDayKey} (the Tokyo 02:00 business day the
     * activity belongs to). The provider must accept only inside the single transaction that also
     * grants the XP, and only when its own accepted day equals {@code attributionDayKey}; a
     * delayed resend landing on another day is refused with {@code DAY_MISMATCH} and writes
     * nothing. {@code requestedBranches} is fixed to {@code {JOB_XP}} by this API (there is no
     * branch field). Structural fields are non-null, but semantic validity ({@code count} in
     * {@code 1..500}, {@code evidenceVersion >= 1}, 64-char lowercase hex {@code evidenceDigest},
     * day-key format, source registration and the source's (actionKey, job) allow-list) is the
     * service layer's decision: implementations report it as {@code REJECTED} instead of the
     * carrier rejecting construction, mirroring {@link LifeActivityEvent}.
     */
    record AttributedActivityRequest(
            String sourceId,
            String operationId,
            CanonicalParentId parentId,
            UUID playerId,
            LifeJobKey job,
            String actionKey,
            int count,
            Instant completedAt,
            int evidenceVersion,
            String evidenceDigest,
            String attributionDayKey) {
        public AttributedActivityRequest {
            Objects.requireNonNull(sourceId, "sourceId");
            Objects.requireNonNull(operationId, "operationId");
            Objects.requireNonNull(parentId, "parentId");
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(job, "job");
            Objects.requireNonNull(actionKey, "actionKey");
            Objects.requireNonNull(completedAt, "completedAt");
            Objects.requireNonNull(evidenceDigest, "evidenceDigest");
            Objects.requireNonNull(attributionDayKey, "attributionDayKey");
        }
    }

    /**
     * Result of {@link #recordAttributedActivity}. This is a separate type from {@link
     * ActivityRecordResult} so the closed 20-code {@link ActivityRecordResult#REASON_CODES} set
     * stays unchanged: the day-mismatch outcome is expressed by {@link Status#DAY_MISMATCH}. For
     * {@code CONFIRMED} and duplicate outcomes {@code acceptedDayKey} is the day the provider
     * durably accepted the parent (the saved parent's {@code day_key} for duplicates); for
     * {@code DAY_MISMATCH} it is the provider-side accepted day computed at decision time (which
     * differs from the requested attribution day; nothing was accepted or written); it is {@code
     * null} when no parent was accepted under the requested canonical parent (rejections,
     * temporary blocks, lookup failures).
     */
    record AttributedActivityResult(
            Status status,
            String reasonCode,
            String canonicalParentId,
            String acceptedDayKey,
            Map<RewardBranch, BranchOutcome> branchOutcomes) {

        /** Top-level outcome of a strict attributed recording. */
        public enum Status {
            CONFIRMED,
            DUPLICATE,
            DUPLICATE_CROSS_SOURCE,
            DAY_MISMATCH,
            REJECTED,
            TEMPORARILY_BLOCKED,
            LOOKUP_UNAVAILABLE,
            PENDING_OUTCOME_UNKNOWN,
            QUARANTINED_CONFLICT,
            UNKNOWN_QUARANTINED,
            UNSUPPORTED
        }

        public AttributedActivityResult {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(reasonCode, "reasonCode");
            Objects.requireNonNull(canonicalParentId, "canonicalParentId");
            branchOutcomes = Map.copyOf(Objects.requireNonNull(branchOutcomes, "branchOutcomes"));
            if (reasonCode.isEmpty()) {
                throw new IllegalArgumentException("reasonCode must be non-empty");
            }
            if (canonicalParentId.isEmpty()
                    || canonicalParentId.length() > CanonicalParentId.MAX_CANONICAL_LENGTH) {
                throw new IllegalArgumentException(
                        "canonicalParentId length must be 1..326: " + canonicalParentId.length());
            }
            if (acceptedDayKey != null && acceptedDayKey.isEmpty()) {
                throw new IllegalArgumentException("acceptedDayKey must be non-empty when present");
            }
            for (Map.Entry<RewardBranch, BranchOutcome> entry : branchOutcomes.entrySet()) {
                if (entry.getKey() != entry.getValue().branch()) {
                    throw new IllegalArgumentException(
                            "branchOutcomes key must equal outcome branch: " + entry.getKey());
                }
            }
        }
    }

    /**
     * Backfill carrier request. As with {@link LifeActivityEvent}, semantic validity (source
     * permission, empty {@code missingBranches}, evidence digest match) is decided by the service
     * layer and reported as an {@link ActivityRecordResult}.
     */
    record BackfillRequest(
            String sourceId,
            CanonicalParentId parentId,
            Set<RewardBranch> missingBranches,
            UUID playerId,
            String expectedEvidenceDigest) {
        public BackfillRequest {
            Objects.requireNonNull(sourceId, "sourceId");
            Objects.requireNonNull(parentId, "parentId");
            missingBranches =
                    Set.copyOf(Objects.requireNonNull(missingBranches, "missingBranches"));
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(expectedEvidenceDigest, "expectedEvidenceDigest");
        }
    }

    /** Default no-benefit provider used until a life-skill implementation is registered. */
    LifeSkillService NOOP = new LifeSkillService() {};

    /** Current level {@code 1..100} of {@code job} for {@code playerId}; {@code 1} when unconnected. */
    default int getJobLevel(UUID playerId, LifeJobKey job) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(job, "job");
        return 1;
    }

    /** Whether {@code job} is one of the player's (at most two) main jobs; {@code false} when unconnected. */
    default boolean isMainJob(UUID playerId, LifeJobKey job) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(job, "job");
        return false;
    }

    /** Immutable main-job list (at most two, no duplicates); empty when unconnected. */
    default List<LifeJobKey> getMainJobs(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        return List.of();
    }

    /** Immutable profile snapshot; a fresh level-1, zero-XP profile for all seven jobs when unconnected. */
    default LifeProfileSnapshot getProfile(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        EnumMap<LifeJobKey, Integer> levels = new EnumMap<>(LifeJobKey.class);
        EnumMap<LifeJobKey, Long> totalXp = new EnumMap<>(LifeJobKey.class);
        for (LifeJobKey job : LifeJobKey.values()) {
            levels.put(job, 1);
            totalXp.put(job, 0L);
        }
        return new LifeProfileSnapshot(playerId, List.of(), levels, totalXp);
    }

    /**
     * Records an activity under its canonical parent id. The provider freezes all eligible branch
     * outputs on first acceptance and applies only the requested branches, exactly as fixed in
     * section 3.4; the default {@link #NOOP} applies nothing and reports {@code UNCONNECTED}.
     */
    default ActivityRecordResult recordActivity(LifeActivityEvent event) {
        Objects.requireNonNull(event, "event");
        EnumMap<RewardBranch, BranchOutcome> outcomes = new EnumMap<>(RewardBranch.class);
        for (RewardBranch branch : event.requestedBranches()) {
            outcomes.put(
                    branch,
                    new BranchOutcome(branch, BranchState.PENDING_NOT_APPLIED, null));
        }
        return new ActivityRecordResult(
                ActivityRecordStatus.UNCONNECTED,
                "SOURCE_NOT_REGISTERED",
                event.parentId().canonicalString(),
                outcomes);
    }

    /**
     * Backfills previously reserved branches. Only branches frozen at first acceptance can ever
     * complete here; the default {@link #NOOP} applies nothing and reports {@code UNCONNECTED}.
     */
    default ActivityRecordResult backfillReservedBranches(BackfillRequest request) {
        Objects.requireNonNull(request, "request");
        EnumMap<RewardBranch, BranchOutcome> outcomes = new EnumMap<>(RewardBranch.class);
        for (RewardBranch branch : request.missingBranches()) {
            outcomes.put(
                    branch,
                    new BranchOutcome(branch, BranchState.PENDING_NOT_APPLIED, null));
        }
        return new ActivityRecordResult(
                ActivityRecordStatus.UNCONNECTED,
                "SOURCE_NOT_REGISTERED",
                request.parentId().canonicalString(),
                outcomes);
    }

    /**
     * Records an attributed activity with an authority-side attribution-day check (B-302
     * R4-F/R5-F). The default implementation (used by {@link #NOOP} and any provider that has not
     * implemented the strict path) applies nothing and reports {@link
     * AttributedActivityResult.Status#UNSUPPORTED}; callers must treat {@code UNSUPPORTED} as
     * unconfirmed and stop granting. Implementations must decide acceptance, the accepted-day
     * comparison and the XP grant in one transaction, must write nothing at all on {@code
     * DAY_MISMATCH}, and must return the saved parent's accepted day for duplicate outcomes.
     */
    default AttributedActivityResult recordAttributedActivity(AttributedActivityRequest request) {
        Objects.requireNonNull(request, "request");
        EnumMap<RewardBranch, BranchOutcome> outcomes = new EnumMap<>(RewardBranch.class);
        outcomes.put(
                RewardBranch.JOB_XP,
                new BranchOutcome(RewardBranch.JOB_XP, BranchState.PENDING_NOT_APPLIED, null));
        return new AttributedActivityResult(
                AttributedActivityResult.Status.UNSUPPORTED,
                "UNSUPPORTED",
                request.parentId().canonicalString(),
                null,
                outcomes);
    }
}
