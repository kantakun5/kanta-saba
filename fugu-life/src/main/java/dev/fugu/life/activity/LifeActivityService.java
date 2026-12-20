package dev.fugu.life.activity;

import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import dev.fugu.api.guide.AdventureGuideSignals;
import dev.fugu.api.guide.AdventureGuideSteps;
import dev.fugu.api.skill.LifeSkillService;
import dev.fugu.api.skill.LifeSkillService.ActivityRecordResult;
import dev.fugu.api.skill.LifeSkillService.ActivityRecordStatus;
import dev.fugu.api.life.AttributedActivityRequest;
import dev.fugu.api.life.AttributedActivityResult;
import dev.fugu.api.skill.LifeSkillService.BackfillRequest;
import dev.fugu.api.skill.LifeSkillService.BranchOutcome;
import dev.fugu.api.skill.LifeSkillService.BranchState;
import dev.fugu.api.skill.LifeSkillService.CanonicalParentId;
import dev.fugu.api.skill.LifeSkillService.LifeActivityEvent;
import dev.fugu.api.skill.LifeSkillService.LifeJobKey;
import dev.fugu.api.skill.LifeSkillService.LifeProfileSnapshot;
import dev.fugu.api.skill.LifeSkillService.RewardBranch;
import dev.fugu.life.core.LifePayoutCalculator;
import dev.fugu.life.core.LifeXpCurve;
import dev.fugu.life.db.LifeDatabase;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine.OutcomeUnknownException;
import dev.fugu.life.ledger.LedgerSqlSupport;
import dev.fugu.life.ledger.LifeClock;
import dev.fugu.life.mastery.LifeMasteryRepository;
import dev.fugu.life.ledger.RequestJournalService;
import dev.fugu.life.quest.QuestSetIntegrityEvaluator;
import dev.fugu.life.quest.QuestSetRepository;
import dev.fugu.life.quest.QuestPayloadJson;

/**
 * Sandbox SQLite implementation of {@link LifeSkillService} (spec 3.4 S4).
 *
 * <p>First acceptance freezes every eligible branch output (amounts, XP, quest items, carries,
 * 60-second decay window share) in {@code life_activity_parents} +
 * {@code life_activity_branch_reservations} in one transaction, applies only the requested
 * branches immediately, and keeps the rest {@code RESERVED_UNFINISHED} for the explicit
 * {@code backfillReservedBranches} path. Re-sends follow the exact step order
 * 0 → 0.5 → 1..5 (record) and ① → ①.5 → ②..⑥ (backfill); quarantine vocabulary is
 * {@code QUARANTINED_CONFLICT}/{@code UNKNOWN_QUARANTINED} only, temporary unknowns stay
 * {@code PENDING_OUTCOME_UNKNOWN}, and clock/maintenance gates are {@code TEMPORARILY_BLOCKED}.
 * Preservation writes (parent quarantine / quest-set quarantine) are distinguished from
 * business grants: they change only protective state + audit, never XP/money/progress.
 * When {@code QUEST_PROGRESS} is involved, the pure {@link QuestSetIntegrityEvaluator} runs
 * first at both entry points (catalog-unavailable holds non-destructively; quarantined/corrupt
 * returns the unified {@code UNKNOWN_QUARANTINED/QUEST_SET_QUARANTINED} shape).
 */
public final class LifeActivityService implements LifeSkillService {

    /**
     * Frozen parent snapshot. {@code mainBps} is the frozen <b>coin</b> multiplier only
     * (main 12,000 / non-main 10,000 bps, persisted as {@code life_activity_parents.main_bps}).
     * Work XP is calculated separately via {@code LifePayoutCalculator.xpBps(isMain)}
     * (main 12,000 / non-main 5,000 bps under B-284); never reuse {@code ParentRow.mainBps}
     * or {@code main_bps} to recompute XP or apply the non-main halving a second time --
     * the frozen branch reservations are authoritative for XP.
     */
    private record ParentRow(
            String canonicalParentId, String sourceId, String operationId, String playerUuid,
            int jobId, String actionKey, int count, int evidenceVersion, String evidenceDigest,
            int pricingVersion, int lvStart, int mainBps, String dayKey, String taxPolicyVersion,
            long activitySeq, long acceptedAtMs, String frozenCsv, String parentStatus) {
    }

    private record ReservationRow(
            RewardBranch branch, long reservedPayoutMinor, long reservedGainedXp,
            String reservedQuestItemsJson, long reservedRuneXp, String reservedByproductKey) {
    }

    private record ClaimRow(RewardBranch branch, String claimSourceId, String resultId) {
    }

    private record ProfileRow(long stateVersion, long mainJobsVersion, long payoutCarryRem,
                              Integer mainJob0, Integer mainJob1) {
    }

    private record JobRow(int level, long xpInLevel, long totalXp, long xpCarryRem,
                          int slot1SkillOrd, int slot2SkillOrd, long skillAssignVersion) {
    }

    private record QuestItem(String dayKey, int slot, String templateId, long delta) {
    }

    private record FirstDiscovery(String worldUuid, int chunkX, int chunkZ) {
    }

    private record ClaimedBranch(String resultId, boolean questProgressApplied) {
    }

    private final LifeSingleWriterSqliteEngine engine;
    private final RegisteredSourceRegistry registry;
    private final ActionPricingTable pricingTable;
    private final LifeClock clock;
    private final QuestSetIntegrityEvaluator.CatalogResolver catalogResolver;
    private final BooleanSupplier maintenance;
    private volatile boolean temporaryUnavailable;

    public LifeActivityService(LifeSingleWriterSqliteEngine engine, RegisteredSourceRegistry registry,
                               ActionPricingTable pricingTable, LifeClock clock,
                               QuestSetIntegrityEvaluator.CatalogResolver catalogResolver,
                               BooleanSupplier maintenance) {
        this.engine = Objects.requireNonNull(engine, "engine");
        this.registry = Objects.requireNonNull(registry, "registry");
        this.pricingTable = Objects.requireNonNull(pricingTable, "pricingTable");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.catalogResolver = Objects.requireNonNull(catalogResolver, "catalogResolver");
        this.maintenance = Objects.requireNonNull(maintenance, "maintenance");
    }

    /** Sandbox test hook: simulate a temporary durable-fact query outage at entry step 0.5/①.5. */
    public void setTemporaryUnavailable(boolean unavailable) {
        this.temporaryUnavailable = unavailable;
    }

    // ---- LifeSkillService queries ----

    @Override
    public int getJobLevel(UUID playerId, LifeJobKey job) {
        int level = getJobLevelOrZero(playerId, job);
        return level == 0 ? 1 : level;
    }

    /**
     * Fail-closed variant for external SPI providers: returns 0 on DB
     * failure/close (callers treat 0 as "no bonus"), 1 for an
     * uninitialised player, and the stored level on success.
     */
    public int getJobLevelOrZero(UUID playerId, LifeJobKey job) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(job, "job");
        try {
            JobRow row = engine.read(conn -> loadJob(conn, playerId.toString(), job.stableId())).get();
            return row == null ? 1 : row.level();
        } catch (Exception e) {
            return 0;
        }
    }

    @Override
    public boolean isMainJob(UUID playerId, LifeJobKey job) {
        return getMainJobs(playerId).contains(job);
    }

    @Override
    public List<LifeJobKey> getMainJobs(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        try {
            ProfileRow profile = engine.read(conn -> loadProfile(conn, playerId.toString())).get();
            if (profile == null) {
                return List.of();
            }
            List<LifeJobKey> out = new ArrayList<>(2);
            if (profile.mainJob0() != null) {
                out.add(LifeJobKey.fromStableId(profile.mainJob0()));
            }
            if (profile.mainJob1() != null) {
                out.add(LifeJobKey.fromStableId(profile.mainJob1()));
            }
            return List.copyOf(out);
        } catch (Exception e) {
            return List.of();
        }
    }

    @Override
    public LifeProfileSnapshot getProfile(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        try {
            return engine.read(conn -> {
                Map<LifeJobKey, Integer> levels = new EnumMap<>(LifeJobKey.class);
                Map<LifeJobKey, Long> totalXp = new EnumMap<>(LifeJobKey.class);
                for (LifeJobKey job : LifeJobKey.values()) {
                    JobRow row = loadJob(conn, playerId.toString(), job.stableId());
                    levels.put(job, row == null ? 1 : row.level());
                    totalXp.put(job, row == null ? 0L : row.totalXp());
                }
                return new LifeProfileSnapshot(playerId, getMainJobsSnapshot(conn, playerId), levels, totalXp);
            }).get();
        } catch (Exception e) {
            return LifeSkillService.NOOP.getProfile(playerId);
        }
    }

    /**
     * Verification-only admin operation (B-268 live-test conduit): sets one
     * job's level exactly, aligning {@code total_xp} with the start of that
     * level so later XP application stays consistent with the stored level.
     * Runs through the single-writer engine; returns {@code false} on any
     * failure instead of throwing.
     */
    public boolean adminSetJobLevel(UUID playerId, LifeJobKey job, int level) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(job, "job");
        LifeXpCurve.requireLevel(level);
        String player = playerId.toString();
        int jobId = job.stableId();
        long totalXp = LifeXpCurve.cumulativeXpToLevel(level);
        try {
            engine.execute(conn -> {
                long now = clock.diagnosticNowMs();
                ensureProfile(conn, player, now);
                ensureJob(conn, player, jobId);
                JobRow old = loadJob(conn, player, jobId);
                int slot1 = old == null ? 0 : old.slot1SkillOrd();
                int slot2 = old == null ? 0 : old.slot2SkillOrd();
                long skillVer = old == null ? 0L : old.skillAssignVersion();
                int oldLevel = old == null ? 1 : old.level();
                if (level >= 25) {
                    if (slot1 == slot2) {
                        slot1 = 0;
                        slot2 = 1;
                    }
                    if ((oldLevel < 25 && level >= 25) || (oldLevel < 40 && level >= 40)) {
                        skillVer++;
                    }
                } else {
                    slot1 = 0;
                    slot2 = 0;
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE life_job_progress SET level=?, xp_in_level=0, total_xp=?, xp_carry_rem=0, "
                                + "slot1_skill_ord=?, slot2_skill_ord=?, skill_assign_version=? "
                                + "WHERE player_uuid=? AND job_id=?")) {
                    ps.setInt(1, level);
                    ps.setLong(2, totalXp);
                    ps.setInt(3, slot1);
                    ps.setInt(4, slot2);
                    ps.setLong(5, skillVer);
                    ps.setString(6, player);
                    ps.setInt(7, jobId);
                    ps.executeUpdate();
                }
                incrementProfileState(conn, player, now);
                return Boolean.TRUE;
            });
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private List<LifeJobKey> getMainJobsSnapshot(Connection conn, UUID playerId) throws SQLException {
        ProfileRow profile = loadProfile(conn, playerId.toString());
        if (profile == null) {
            return List.of();
        }
        List<LifeJobKey> out = new ArrayList<>(2);
        if (profile.mainJob0() != null) {
            out.add(LifeJobKey.fromStableId(profile.mainJob0()));
        }
        if (profile.mainJob1() != null) {
            out.add(LifeJobKey.fromStableId(profile.mainJob1()));
        }
        return List.copyOf(out);
    }

    // ---- recordActivity ----

    @Override
    public ActivityRecordResult recordActivity(LifeActivityEvent event) {
        Objects.requireNonNull(event, "event");
        String canon = event.parentId().canonicalString();
        if (event.requestedBranches().isEmpty()) {
            return new ActivityRecordResult(ActivityRecordStatus.REJECTED, "EMPTY_BRANCHES", canon, Map.of());
        }
        if (!registry.isRegistered(event.sourceId(), event.parentId())) {
            return rejectedPending(event.requestedBranches(), canon, "SOURCE_NOT_REGISTERED");
        }
        OptionalPricingCheck check = validatePayload(event);
        if (!check.ok()) {
            return rejectedPending(event.requestedBranches(), canon, "INVALID_EVENT_PAYLOAD");
        }
        try {
            ActivityRecordResult result = engine.execute(conn -> recordActivityInTx(conn, event, null));
            if (result.status() == ActivityRecordStatus.ACCEPTED) {
                markGuideLifeStep(event);
            }
            return result;
        } catch (OutcomeUnknownException e) {
            return pendingUnknown(event.requestedBranches(), canon, "LOCAL_COMMIT_OUTCOME_UNKNOWN");
        } catch (Exception e) {
            if (isUniqueViolation(e)) {
                quarantineParentBestEffort(canon, event.sourceId(), event.operationId());
                return conflictResult(event.requestedBranches(), canon);
            }
            return pendingUnknown(event.requestedBranches(), canon, "TEMPORARY_QUERY_UNAVAILABLE");
        }
    }

    // ---- recordAttributedActivity (B-302 R4-F/R5-F: authority-side attribution-day check) ----

    /**
     * Strict attributed recording, {@code JOB_XP} only. Entry validation (source registration,
     * payload shape, the {@code fugu_minions} (actionKey, job) allow-list) rejects without any
     * write. Inside the single SQLite transaction the decision order is fixed: (1) an existing
     * quarantined parent answers with the existing quarantine shape, (2) temporary outage /
     * clock regression / maintenance (new parents only) answer {@code TEMPORARILY_BLOCKED}
     * without writes, (3) an existing parent under the same canonical id follows the existing
     * duplicate/conflict judgement and duplicate answers carry the saved parent's {@code
     * day_key}, (4) only when the parent is absent and {@code (source, operationId)} does not
     * collide with a different parent is the accepted day computed — a mismatch with {@code
     * attributionDayKey} returns {@code DAY_MISMATCH} with every related table (parent /
     * reservations / claims / clock / journal) untouched, (5) on a day match the existing
     * freeze-and-claim path runs in the same transaction ({@code JOB_XP} only, existing
     * {@code xpBps} main/sub multipliers applied exactly once) and answers {@code CONFIRMED}
     * with the accepted day. The existing {@link #recordActivity} path is unchanged.
     */
    @Override
    public AttributedActivityResult recordAttributedActivity(AttributedActivityRequest request) {
        Objects.requireNonNull(request, "request");
        String canon = request.parentId().canonicalString();
        if (!registry.isRegistered(request.sourceId(), request.parentId())) {
            return attributedRejected(canon, null, "SOURCE_NOT_REGISTERED");
        }
        String rejection = attributedValidationRejection(request);
        if (rejection != null) {
            return attributedRejected(canon, null, rejection);
        }
        LifeActivityEvent event = new LifeActivityEvent(
                request.sourceId(), request.operationId(), request.parentId(),
                Set.of(RewardBranch.JOB_XP), request.playerId(), request.job(),
                request.actionKey(), request.count(), request.completedAt(),
                request.evidenceVersion(), request.evidenceDigest());
        try {
            return engine.execute(conn -> recordAttributedInTx(conn, event, request));
        } catch (OutcomeUnknownException e) {
            return new AttributedActivityResult(
                    AttributedActivityResult.Status.LOOKUP_UNAVAILABLE,
                    "LOCAL_COMMIT_OUTCOME_UNKNOWN", canon, null,
                    outcomes(Set.of(RewardBranch.JOB_XP),
                            branch -> new BranchOutcome(branch, BranchState.PENDING_OUTCOME_UNKNOWN, null)));
        } catch (Exception e) {
            if (isUniqueViolation(e)) {
                quarantineParentBestEffort(canon, request.sourceId(), request.operationId());
                String savedDay = null;
                try {
                    savedDay = engine.read(conn -> {
                        ParentRow saved = loadParent(conn, canon);
                        return saved == null ? null : saved.dayKey();
                    }).get();
                } catch (Exception ignored) {
                    // The conflict-shaped result still reports the quarantine outcome.
                }
                return toAttributed(conflictResult(Set.of(RewardBranch.JOB_XP), canon), savedDay);
            }
            return new AttributedActivityResult(
                    AttributedActivityResult.Status.LOOKUP_UNAVAILABLE,
                    "TEMPORARY_QUERY_UNAVAILABLE", canon, null,
                    outcomes(Set.of(RewardBranch.JOB_XP),
                            branch -> new BranchOutcome(branch, BranchState.PENDING_OUTCOME_UNKNOWN, null)));
        }
    }

    private String attributedValidationRejection(AttributedActivityRequest request) {
        if (request.evidenceVersion() < 1
                || request.count() < 1
                || request.count() > 500
                || !isHex64(request.evidenceDigest())
                || !isDayKey(request.attributionDayKey())) {
            return "INVALID_EVENT_PAYLOAD";
        }
        var pricing = pricingTable.find(request.actionKey());
        if (pricing.isEmpty() || request.count() > pricing.get().maxCount()) {
            return "INVALID_EVENT_PAYLOAD";
        }
        if (LifeMinionPricing.SOURCE_ID.equals(request.sourceId())
                && !LifeMinionPricing.isAllowed(request.actionKey(), request.job())) {
            return "INVALID_EVENT_PAYLOAD";
        }
        if (!pricing.get().eligibleBranches().contains(RewardBranch.JOB_XP)) {
            return "BRANCH_NOT_ELIGIBLE";
        }
        return null;
    }

    private static boolean isDayKey(String value) {
        if (value == null || value.length() != 10
                || value.charAt(4) != '-' || value.charAt(7) != '-') {
            return false;
        }
        for (int i = 0; i < 10; i++) {
            if (i == 4 || i == 7) {
                continue;
            }
            char c = value.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        int month = Integer.parseInt(value.substring(5, 7));
        int day = Integer.parseInt(value.substring(8, 10));
        return month >= 1 && month <= 12 && day >= 1 && day <= 31;
    }

    private AttributedActivityResult attributedRejected(String canon, String acceptedDayKey,
                                                          String reasonCode) {
        return new AttributedActivityResult(
                AttributedActivityResult.Status.REJECTED, reasonCode, canon, acceptedDayKey,
                outcomes(Set.of(RewardBranch.JOB_XP),
                        branch -> new BranchOutcome(branch, BranchState.PENDING_NOT_APPLIED, null)));
    }

    private AttributedActivityResult toAttributed(ActivityRecordResult internal,
                                                    String acceptedDayKey) {
        AttributedActivityResult.Status status = switch (internal.status()) {
            case ACCEPTED -> AttributedActivityResult.Status.CONFIRMED;
            case DUPLICATE -> AttributedActivityResult.Status.DUPLICATE;
            case DUPLICATE_CROSS_SOURCE -> AttributedActivityResult.Status.DUPLICATE_CROSS_SOURCE;
            case REJECTED -> AttributedActivityResult.Status.REJECTED;
            case TEMPORARILY_BLOCKED -> AttributedActivityResult.Status.TEMPORARILY_BLOCKED;
            case PENDING_OUTCOME_UNKNOWN -> AttributedActivityResult.Status.LOOKUP_UNAVAILABLE;
            case UNKNOWN_QUARANTINED -> AttributedActivityResult.Status.UNKNOWN_QUARANTINED;
            case QUARANTINED_CONFLICT -> AttributedActivityResult.Status.QUARANTINED_CONFLICT;
            case UNCONNECTED -> AttributedActivityResult.Status.UNSUPPORTED;
            case MIXED_PARTIAL_BRANCHES -> AttributedActivityResult.Status.REJECTED;
        };
        return new AttributedActivityResult(status, internal.reasonCode(),
                internal.canonicalParentId(), acceptedDayKey, internal.branchOutcomes());
    }

    private AttributedActivityResult recordAttributedInTx(Connection conn, LifeActivityEvent event,
                                                            AttributedActivityRequest request)
            throws Exception {
        String canon = event.parentId().canonicalString();
        String player = event.playerId().toString();
        Instant acceptedAt = clock.now();
        long acceptedMs = acceptedAt.toEpochMilli();
        String acceptedDay = LifeClock.dayKey(acceptedAt);
        ParentRow parent = loadParent(conn, canon);

        // (1) Existing quarantined parent: existing quarantine answer, no writes.
        if (parent != null && !parent.parentStatus().equals("ACTIVE")) {
            ActivityRecordStatus status = ActivityRecordStatus.valueOf(parent.parentStatus());
            BranchState branchState = BranchState.valueOf(parent.parentStatus());
            return toAttributed(new ActivityRecordResult(status, "ALREADY_QUARANTINED", canon,
                    outcomes(event.requestedBranches(),
                            branch -> new BranchOutcome(branch, branchState, null))), parent.dayKey());
        }
        // (2) Temporary outage / clock regression / maintenance gates: no writes.
        if (temporaryUnavailable) {
            return new AttributedActivityResult(
                    AttributedActivityResult.Status.TEMPORARILY_BLOCKED,
                    "TEMPORARY_QUERY_UNAVAILABLE", canon, null,
                    outcomes(event.requestedBranches(),
                            branch -> new BranchOutcome(branch, BranchState.PENDING_NOT_APPLIED, null)));
        }
        if (LifeDatabase.isClockRegressed(conn, acceptedMs, acceptedDay)) {
            return new AttributedActivityResult(
                    AttributedActivityResult.Status.TEMPORARILY_BLOCKED,
                    "CLOCK_REGRESSION_BLOCKED", canon, null,
                    outcomes(event.requestedBranches(),
                            branch -> new BranchOutcome(branch, BranchState.PENDING_NOT_APPLIED, null)));
        }
        if (parent == null && maintenance.getAsBoolean()) {
            return new AttributedActivityResult(
                    AttributedActivityResult.Status.TEMPORARILY_BLOCKED,
                    "CORE_MAINTENANCE_BLOCKED", canon, null,
                    outcomes(event.requestedBranches(),
                            branch -> new BranchOutcome(branch, BranchState.PENDING_NOT_APPLIED, null)));
        }
        // (3) Existing parent under the same canonical id: existing duplicate/conflict judgement.
        if (parent != null) {
            return toAttributed(existingParent(conn, event, parent, canon), parent.dayKey());
        }
        // (source, operationId) already bound to a different parent: existing conflict quarantine.
        ParentRow bySourceOp = loadParentBySourceOp(conn, event.sourceId(), event.operationId());
        if (bySourceOp != null) {
            quarantineParent(conn, bySourceOp, clock.diagnosticNowMs());
            return toAttributed(conflictResult(event.requestedBranches(), canon), null);
        }
        // (4) Attribution-day check before any write of any kind.
        if (!acceptedDay.equals(request.attributionDayKey())) {
            return new AttributedActivityResult(
                    AttributedActivityResult.Status.DAY_MISMATCH,
                    "DAY_MISMATCH", canon, acceptedDay,
                    outcomes(event.requestedBranches(),
                            branch -> new BranchOutcome(branch, BranchState.PENDING_NOT_APPLIED, null)));
        }
        // (5) Day match: existing freeze-and-claim path in this same transaction.
        ActivityRecordResult created =
                createParent(conn, event, null, acceptedMs, acceptedDay, canon, player);
        String accepted = created.status() == ActivityRecordStatus.ACCEPTED ? acceptedDay : null;
        return toAttributed(created, accepted);
    }

    private void markGuideLifeStep(LifeActivityEvent event) {
        try {
            AdventureGuideSignals.markStep(event.playerId(), AdventureGuideSteps.CH3_LIFE);
        } catch (Throwable ignored) {
            // guide is optional; never affect the primary action
        }
    }

    /**
     * Explorer first-discovery variant (spec 3.9): the {@code life_first_discovery_chunks} row
     * is inserted in the same transaction as parent/reservations/claims, only after the parent
     * exists; duplicate chunks apply nothing, and the 15/min sandbox rate cap is enforced
     * before the parent insert (no partial writes on either refusal).
     */
    public ActivityRecordResult recordFirstDiscovery(LifeActivityEvent event, UUID worldUuid,
                                                     int chunkX, int chunkZ) {
        Objects.requireNonNull(event, "event");
        Objects.requireNonNull(worldUuid, "worldUuid");
        String canon = event.parentId().canonicalString();
        if (event.requestedBranches().isEmpty()) {
            return new ActivityRecordResult(ActivityRecordStatus.REJECTED, "EMPTY_BRANCHES", canon, Map.of());
        }
        if (!registry.isRegistered(event.sourceId(), event.parentId())) {
            return rejectedPending(event.requestedBranches(), canon, "SOURCE_NOT_REGISTERED");
        }
        OptionalPricingCheck check = validatePayload(event);
        if (!check.ok() || !check.pricing().firstDiscovery()) {
            return rejectedPending(event.requestedBranches(), canon, "INVALID_EVENT_PAYLOAD");
        }
        FirstDiscovery discovery = new FirstDiscovery(worldUuid.toString(), chunkX, chunkZ);
        try {
            ActivityRecordResult result = engine.execute(conn -> recordActivityInTx(conn, event, discovery));
            if (result.status() == ActivityRecordStatus.ACCEPTED) {
                markGuideLifeStep(event);
            }
            return result;
        } catch (OutcomeUnknownException e) {
            return pendingUnknown(event.requestedBranches(), canon, "LOCAL_COMMIT_OUTCOME_UNKNOWN");
        } catch (Exception e) {
            if (isUniqueViolation(e)) {
                quarantineParentBestEffort(canon, event.sourceId(), event.operationId());
                return conflictResult(event.requestedBranches(), canon);
            }
            return pendingUnknown(event.requestedBranches(), canon, "TEMPORARY_QUERY_UNAVAILABLE");
        }
    }

    private record OptionalPricingCheck(boolean ok, ActionPricingTable.Pricing pricing) {
    }

    private OptionalPricingCheck validatePayload(LifeActivityEvent event) {
        var pricing = pricingTable.find(event.actionKey());
        boolean ok = event.evidenceVersion() >= 1
                && event.count() >= 1
                && pricing.isPresent()
                && (pricing.isEmpty() || event.count() <= pricing.get().maxCount())
                && isHex64(event.evidenceDigest());
        return new OptionalPricingCheck(ok, pricing.orElse(null));
    }

    private static boolean isHex64(String value) {
        if (value == null || value.length() != 64) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private ActivityRecordResult recordActivityInTx(Connection conn, LifeActivityEvent event,
                                                    FirstDiscovery discovery) throws Exception {
        String canon = event.parentId().canonicalString();
        String player = event.playerId().toString();
        Instant acceptedAt = clock.now();
        long acceptedMs = acceptedAt.toEpochMilli();
        String acceptedDay = LifeClock.dayKey(acceptedAt);
        ParentRow parent = loadParent(conn, canon);

        // Step 0: existing quarantine preservation (read-only, no result-id leakage).
        if (parent != null && !parent.parentStatus().equals("ACTIVE")) {
            ActivityRecordStatus status = ActivityRecordStatus.valueOf(parent.parentStatus());
            BranchState branchState = BranchState.valueOf(parent.parentStatus());
            return new ActivityRecordResult(status, "ALREADY_QUARANTINED", canon,
                    outcomes(event.requestedBranches(), branch -> new BranchOutcome(branch, branchState, null)));
        }
        // Step 0.5: unknown / clock / maintenance gates (before any new-parent or conflict write).
        if (temporaryUnavailable) {
            return pendingUnknown(event.requestedBranches(), canon, "TEMPORARY_QUERY_UNAVAILABLE");
        }
        if (LifeDatabase.isClockRegressed(conn, acceptedMs, acceptedDay)) {
            return new ActivityRecordResult(ActivityRecordStatus.TEMPORARILY_BLOCKED,
                    "CLOCK_REGRESSION_BLOCKED", canon,
                    outcomes(event.requestedBranches(),
                            branch -> new BranchOutcome(branch, BranchState.PENDING_NOT_APPLIED, null)));
        }
        if (parent == null && maintenance.getAsBoolean()) {
            return new ActivityRecordResult(ActivityRecordStatus.TEMPORARILY_BLOCKED,
                    "CORE_MAINTENANCE_BLOCKED", canon,
                    outcomes(event.requestedBranches(),
                            branch -> new BranchOutcome(branch, BranchState.PENDING_NOT_APPLIED, null)));
        }
        if (discovery != null && discoveryExists(conn, player, discovery)) {
            // Duplicate first discovery: hand back the original completed results with
            // zero new grants (never through existingParent, which would quarantine
            // a re-discovery under a different operation as a parent conflict).
            String originalCanon = null;
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT canonical_parent_id FROM life_first_discovery_chunks "
                            + "WHERE player_uuid=? AND world_uuid=? AND chunk_x=? AND chunk_z=?")) {
                ps.setString(1, player);
                ps.setString(2, discovery.worldUuid());
                ps.setInt(3, discovery.chunkX());
                ps.setInt(4, discovery.chunkZ());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        originalCanon = rs.getString(1);
                    }
                }
            }
            Map<RewardBranch, ClaimRow> originalClaims = originalCanon == null
                    ? Map.of() : loadClaims(conn, originalCanon);
            boolean allCovered = event.requestedBranches().stream()
                    .allMatch(originalClaims::containsKey);
            boolean crossSource = originalClaims.values().stream()
                    .anyMatch(claim -> !claim.claimSourceId().equals(event.sourceId()));
            Map<RewardBranch, BranchOutcome> map = new EnumMap<>(RewardBranch.class);
            for (RewardBranch branch : event.requestedBranches()) {
                ClaimRow claim = originalClaims.get(branch);
                if (claim != null) {
                    map.put(branch, new BranchOutcome(branch, BranchState.COMPLETED,
                            claim.resultId()));
                } else {
                    map.put(branch, new BranchOutcome(branch, BranchState.RESERVED_UNFINISHED,
                            null));
                }
            }
            ActivityRecordStatus status = allCovered && crossSource
                    ? ActivityRecordStatus.DUPLICATE_CROSS_SOURCE
                    : ActivityRecordStatus.DUPLICATE;
            return new ActivityRecordResult(status, "DUPLICATE", canon, map);
        }
        if (parent == null) {
            ParentRow bySourceOp = loadParentBySourceOp(conn, event.sourceId(), event.operationId());
            if (bySourceOp != null) {
                // The (source, operation) pair is already bound to a different canonical
                // parent: a definite conflict to quarantine, not a unique-violation crash.
                quarantineParent(conn, bySourceOp, clock.diagnosticNowMs());
                return conflictResult(event.requestedBranches(), canon);
            }
            return createParent(conn, event, discovery, acceptedMs, acceptedDay, canon, player);
        }
        return existingParent(conn, event, parent, canon);
    }

    private ActivityRecordResult createParent(Connection conn, LifeActivityEvent event,
                                              FirstDiscovery discovery, long acceptedMs,
                                              String acceptedDay, String canon, String player)
            throws Exception {
        ActionPricingTable.Pricing pricing = pricingTable.find(event.actionKey()).orElseThrow();
        Set<RewardBranch> eligible = pricing.eligibleBranches();
        if (!eligible.containsAll(event.requestedBranches())) {
            Map<RewardBranch, BranchOutcome> map = new EnumMap<>(RewardBranch.class);
            for (RewardBranch branch : event.requestedBranches()) {
                BranchState state = eligible.contains(branch)
                        ? BranchState.PENDING_NOT_APPLIED : BranchState.REJECTED_NOT_ELIGIBLE;
                map.put(branch, new BranchOutcome(branch, state, null));
            }
            return new ActivityRecordResult(ActivityRecordStatus.REJECTED, "BRANCH_NOT_ELIGIBLE", canon, map);
        }
        if (discovery != null) {
            if (discoveryExists(conn, player, discovery)) {
                // Duplicate first discovery: hand back the original completed results with
                // zero new grants (never a pending shape that invites a second grant).
                String originalCanon = null;
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT canonical_parent_id FROM life_first_discovery_chunks "
                                + "WHERE player_uuid=? AND world_uuid=? AND chunk_x=? AND chunk_z=?")) {
                    ps.setString(1, player);
                    ps.setString(2, discovery.worldUuid());
                    ps.setInt(3, discovery.chunkX());
                    ps.setInt(4, discovery.chunkZ());
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            originalCanon = rs.getString(1);
                        }
                    }
                }
                Map<RewardBranch, ClaimRow> originalClaims = originalCanon == null
                        ? Map.of() : loadClaims(conn, originalCanon);
                boolean allCovered = event.requestedBranches().stream()
                        .allMatch(originalClaims::containsKey);
                boolean crossSource = originalClaims.values().stream()
                        .anyMatch(claim -> !claim.claimSourceId().equals(event.sourceId()));
                Map<RewardBranch, BranchOutcome> map = new EnumMap<>(RewardBranch.class);
                for (RewardBranch branch : event.requestedBranches()) {
                    ClaimRow claim = originalClaims.get(branch);
                    if (claim != null) {
                        map.put(branch, new BranchOutcome(branch, BranchState.COMPLETED,
                                claim.resultId()));
                    } else {
                        map.put(branch, new BranchOutcome(branch, BranchState.RESERVED_UNFINISHED,
                                null));
                    }
                }
                ActivityRecordStatus status = allCovered && crossSource
                        ? ActivityRecordStatus.DUPLICATE_CROSS_SOURCE
                        : ActivityRecordStatus.DUPLICATE;
                return new ActivityRecordResult(status, "DUPLICATE", canon, map);
            }
            long recent = countDiscoveriesSince(conn, player, acceptedMs - 60_000L);
            if (recent >= 15) {
                return rejectedPending(event.requestedBranches(), canon, "INVALID_EVENT_PAYLOAD");
            }
        }
        List<QuestItem> questItems = List.of();
        if (event.requestedBranches().contains(RewardBranch.QUEST_PROGRESS)) {
            QuestSetRepository.Snapshot snapshot =
                    QuestSetRepository.loadSnapshotInTx(conn, player, acceptedDay);
            if (snapshot != null) {
                QuestSetIntegrityEvaluator.Evaluation evaluation = QuestSetIntegrityEvaluator.evaluate(
                        snapshot.set(), snapshot.slots(), snapshot.qgenJournal(),
                        snapshot.rerollJournals(), catalogResolver);
                switch (evaluation.status()) {
                    case CATALOG_UNAVAILABLE_INDETERMINATE -> {
                        return new ActivityRecordResult(ActivityRecordStatus.TEMPORARILY_BLOCKED,
                                "QUEST_CATALOG_VERSION_UNAVAILABLE", canon,
                                outcomes(event.requestedBranches(),
                                        branch -> new BranchOutcome(branch, BranchState.PENDING_NOT_APPLIED, null)));
                    }
                    case ALREADY_QUARANTINED -> {
                        return questQuarantinedResult(event.requestedBranches(), canon);
                    }
                    case CORRUPT_CONFIRMED -> {
                        QuestSetRepository.quarantineInTx(conn, player, acceptedDay,
                                snapshot.set().questDefVersion(), snapshot.set().catalogFingerprintSha256(),
                                snapshot.set().stateVersion(),
                                String.join(",", evaluation.corruptionReasons()), clock.diagnosticNowMs());
                        return questQuarantinedResult(event.requestedBranches(), canon);
                    }
                    case VALID -> {
                        questItems = computeQuestItems(snapshot, event);
                    }
                }
            }
        }
        // Rebuild the decay window BEFORE any profile/job write: an unreconstructable window
        // must stop with zero partial writes, not leave freshly ensured rows behind.
        OptionalLong window = windowBeforeScaled(conn, player, acceptedMs);
        if (window.isEmpty()) {
            return pendingUnknown(event.requestedBranches(), canon, "TEMPORARY_QUERY_UNAVAILABLE");
        }
        ensureProfile(conn, player, acceptedMs);
        ensureJob(conn, player, event.job().stableId());
        ProfileRow profile = loadProfile(conn, player);
        JobRow job = loadJob(conn, player, event.job().stableId());
        boolean isMain = (profile.mainJob0() != null && profile.mainJob0() == event.job().stableId())
                || (profile.mainJob1() != null && profile.mainJob1() == event.job().stableId());
        // B-284: persisted main_bps is the frozen COIN multiplier only (main 12,000 /
        // non-main 10,000). Work XP in calculateWorkEvent uses xpBps(isMain) separately
        // (non-main 5,000); never derive or recompute XP from mainBps/main_bps.
        int mainBps = isMain ? 12_000 : 10_000;
        LifePayoutCalculator.WorkEventResult calc = LifePayoutCalculator.calculateWorkEvent(
                pricing.unitBaseMinor(), pricing.unitBaseXp(), event.count(), pricing.maxCount(),
                job.level(), isMain, window.getAsLong(), profile.payoutCarryRem(), job.xpCarryRem());
        long activitySeq = nextActivitySeq(conn);
        long stateBefore = profile.stateVersion();
        String frozenCsv = frozenCsv(eligible);
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO life_activity_parents(canonical_parent_id, source_id, operation_id, "
                        + "player_uuid, job_id, action_key, count, evidence_version, evidence_digest, "
                        + "pricing_version, lv_start, main_bps, day_key, tax_policy_version, activity_seq, "
                        + "accepted_at_ms, frozen_eligible_branches_csv, parent_status) "
                        + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'ACTIVE')")) {
            ps.setString(1, canon);
            ps.setString(2, event.sourceId());
            ps.setString(3, event.operationId());
            ps.setString(4, player);
            ps.setInt(5, event.job().stableId());
            ps.setString(6, event.actionKey());
            ps.setInt(7, event.count());
            ps.setInt(8, event.evidenceVersion());
            ps.setString(9, event.evidenceDigest());
            ps.setInt(10, pricing.pricingVersion());
            ps.setInt(11, job.level());
            ps.setInt(12, mainBps);
            ps.setString(13, acceptedDay);
            ps.setString(14, pricing.taxPolicyVersion());
            ps.setLong(15, activitySeq);
            ps.setLong(16, acceptedMs);
            ps.setString(17, frozenCsv);
            ps.executeUpdate();
        }
        if (discovery != null) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO life_first_discovery_chunks(player_uuid, world_uuid, chunk_x, chunk_z, "
                            + "canonical_parent_id, discovered_at_ms) VALUES(?,?,?,?,?,?)")) {
                ps.setString(1, player);
                ps.setString(2, discovery.worldUuid());
                ps.setInt(3, discovery.chunkX());
                ps.setInt(4, discovery.chunkZ());
                ps.setString(5, canon);
                ps.setLong(6, acceptedMs);
                ps.executeUpdate();
            }
        }
        ParentRow parent = new ParentRow(canon, event.sourceId(), event.operationId(), player,
                event.job().stableId(), event.actionKey(), event.count(), event.evidenceVersion(),
                event.evidenceDigest(), pricing.pricingVersion(), job.level(), mainBps,
                acceptedDay, pricing.taxPolicyVersion(), activitySeq, acceptedMs, frozenCsv, "ACTIVE");
        long reservedPayout = eligible.contains(RewardBranch.COIN_PAYOUT) ? calc.payoutMinor() : 0L;
        long reservedXp = eligible.contains(RewardBranch.JOB_XP) ? calc.gainedXp() : 0L;
        String questJson = serializeQuestItems(questItems);
        long reservedRune = eligible.contains(RewardBranch.RUNE_XP) ? calc.gainedXp() * 30L / 100L : 0L;
        String reservedByproduct = eligible.contains(RewardBranch.BYPRODUCT) ? pricing.byproductKeyOrNull() : null;
        for (RewardBranch branch : eligible) {
            insertReservationFor(conn, canon, new ReservationRow(branch,
                    branch == RewardBranch.COIN_PAYOUT ? reservedPayout : 0L,
                    branch == RewardBranch.JOB_XP ? reservedXp : 0L,
                    branch == RewardBranch.QUEST_PROGRESS ? questJson : "[]",
                    branch == RewardBranch.RUNE_XP ? reservedRune : 0L,
                    branch == RewardBranch.BYPRODUCT ? reservedByproduct : null));
        }
        Map<RewardBranch, ReservationRow> frozenReservations = loadReservations(conn, canon);
        if (eligible.stream().anyMatch(branch -> frozenReservations.get(branch) == null)) {
            // A just-frozen branch without its reservation row is definite corruption:
            // quarantine before any carry or claim movement, never a null dereference.
            quarantineParent(conn, parent, clock.diagnosticNowMs());
            return conflictResult(event.requestedBranches(), canon);
        }
        // Carries advance exactly once, as this parent's share (frozen thereafter).
        if (eligible.contains(RewardBranch.COIN_PAYOUT)) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE life_profiles SET payout_carry_rem=? WHERE player_uuid=?")) {
                ps.setLong(1, calc.payoutCarryRem());
                ps.setString(2, player);
                ps.executeUpdate();
            }
        }
        if (eligible.contains(RewardBranch.JOB_XP)) {
            // Only an already-maxed (Lv100) job fixes xp_carry_rem to 0 at freeze time.
            // At Lv99 a non-zero carry is DDL-legal, and actual Lv100 arrival sets
            // xp_in_level=0/xp_carry_rem=0 in the JOB_XP claim's same UPDATE below, so a
            // sibling parent's sub-XP carry is never lost here.
            long carryToStore = job.level() >= 100 ? 0L : calc.xpCarryRem();
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE life_job_progress SET xp_carry_rem=? WHERE player_uuid=? AND job_id=?")) {
                ps.setLong(1, carryToStore);
                ps.setString(2, player);
                ps.setInt(3, event.job().stableId());
                ps.executeUpdate();
            }
        }
        Map<RewardBranch, BranchOutcome> map = new EnumMap<>(RewardBranch.class);
        boolean claimedAny = false;
        for (RewardBranch branch : eligible) {
            ReservationRow reservation = frozenReservations.get(branch);
            if (event.requestedBranches().contains(branch)) {
                ClaimedBranch claimed = applyBranchClaim(conn, parent, reservation,
                        event.sourceId(), acceptedMs, stateBefore);
                if (branch == RewardBranch.QUEST_PROGRESS && !claimed.questProgressApplied()) {
                    // Nothing was actually applied: keep the branch RESERVED_UNFINISHED
                    // (no claim row) instead of reporting a completion that never happened.
                    map.put(branch, new BranchOutcome(branch, BranchState.RESERVED_UNFINISHED, null));
                } else {
                    insertClaim(conn, canon, branch, event.sourceId(), claimed.resultId(), acceptedMs);
                    claimedAny = true;
                    map.put(branch, new BranchOutcome(branch, BranchState.COMPLETED,
                            claimed.resultId()));
                }
            } else {
                map.put(branch, new BranchOutcome(branch, BranchState.RESERVED_UNFINISHED, null));
            }
        }
        long stateAfter = stateBefore;
        if (claimedAny) {
            incrementProfileState(conn, player, acceptedMs);
            stateAfter = stateBefore + 1;
        }
        String fingerprint = LedgerSqlSupport.sha256Hex(
                canon + "|" + event.sourceId() + "|" + event.operationId() + "|" + event.evidenceDigest()
                        + "|" + sortedBranchNames(event.requestedBranches()));
        RequestJournalService.insertInTx(conn, new RequestJournalService.JournalRow(
                player, RequestJournalService.activityRequestId(event.sourceId(), event.operationId()),
                "life_pay", LedgerSqlSupport.newTxAttemptToken(), fingerprint,
                stateBefore, stateAfter, acceptedMs, acceptedDay, "ACCEPTED",
                "{\"canonicalParentId\":\"" + canon + "\",\"activitySeq\":" + activitySeq + "}"));
        LifeDatabase.upsertClock(conn, acceptedMs, acceptedDay);
        return new ActivityRecordResult(ActivityRecordStatus.ACCEPTED, "OK", canon, map);
    }

    private ActivityRecordResult existingParent(Connection conn, LifeActivityEvent event,
                                                ParentRow parent, String canon) throws Exception {
        String player = event.playerId().toString();
        ParentRow bySourceOp = loadParentBySourceOp(conn, event.sourceId(), event.operationId());
        boolean conflict = false;
        ParentRow conflictTarget = parent;
        if (bySourceOp != null && !bySourceOp.canonicalParentId().equals(canon)) {
            conflict = true;
            conflictTarget = bySourceOp;
        } else if (!parent.playerUuid().equals(player)
                || parent.jobId() != event.job().stableId()
                || !parent.actionKey().equals(event.actionKey())
                || parent.count() != event.count()
                || !parent.evidenceDigest().equals(event.evidenceDigest())) {
            conflict = true;
        }
        if (conflict) {
            quarantineParent(conn, conflictTarget, clock.diagnosticNowMs());
            return new ActivityRecordResult(ActivityRecordStatus.QUARANTINED_CONFLICT, "PARENT_CONFLICT",
                    canon, outcomes(event.requestedBranches(),
                            branch -> new BranchOutcome(branch, BranchState.QUARANTINED_CONFLICT, null)));
        }
        Set<RewardBranch> frozen = parseFrozen(parent.frozenCsv());
        if (!frozen.containsAll(event.requestedBranches())) {
            Map<RewardBranch, BranchOutcome> map = new EnumMap<>(RewardBranch.class);
            for (RewardBranch branch : event.requestedBranches()) {
                BranchState state = frozen.contains(branch)
                        ? BranchState.PENDING_NOT_APPLIED : BranchState.REJECTED_NOT_ELIGIBLE;
                map.put(branch, new BranchOutcome(branch, state, null));
            }
            return new ActivityRecordResult(ActivityRecordStatus.REJECTED, "BRANCH_NOT_ELIGIBLE", canon, map);
        }
        Map<RewardBranch, ClaimRow> claims = loadClaims(conn, canon);
        Map<RewardBranch, ReservationRow> reservations = loadReservations(conn, canon);
        boolean allCompleted = event.requestedBranches().stream().allMatch(claims::containsKey);
        if (allCompleted) {
            boolean cross = event.requestedBranches().stream()
                    .anyMatch(branch -> !claims.get(branch).claimSourceId().equals(event.sourceId()));
            Map<RewardBranch, BranchOutcome> map = new EnumMap<>(RewardBranch.class);
            for (RewardBranch branch : event.requestedBranches()) {
                map.put(branch, new BranchOutcome(branch, BranchState.COMPLETED, claims.get(branch).resultId()));
            }
            return cross
                    ? new ActivityRecordResult(ActivityRecordStatus.DUPLICATE_CROSS_SOURCE,
                            "DUPLICATE_CROSS_SOURCE", canon, map)
                    : new ActivityRecordResult(ActivityRecordStatus.DUPLICATE, "DUPLICATE", canon, map);
        }
        boolean anyCompleted = event.requestedBranches().stream().anyMatch(claims::containsKey);
        boolean anyReserved = event.requestedBranches().stream()
                .anyMatch(branch -> !claims.containsKey(branch) && reservations.containsKey(branch));
        if (anyCompleted && anyReserved) {
            Map<RewardBranch, BranchOutcome> map = new EnumMap<>(RewardBranch.class);
            for (RewardBranch branch : event.requestedBranches()) {
                if (claims.containsKey(branch)) {
                    map.put(branch, new BranchOutcome(branch, BranchState.COMPLETED,
                            claims.get(branch).resultId()));
                } else {
                    map.put(branch, new BranchOutcome(branch, BranchState.RESERVED_UNFINISHED, null));
                }
            }
            return new ActivityRecordResult(ActivityRecordStatus.MIXED_PARTIAL_BRANCHES,
                    "MIXED_PARTIAL_BRANCHES", canon, map);
        }
        return new ActivityRecordResult(ActivityRecordStatus.REJECTED, "USE_BACKFILL_PATH", canon,
                outcomes(event.requestedBranches(),
                        branch -> new BranchOutcome(branch, BranchState.RESERVED_UNFINISHED, null)));
    }

    // ---- backfill ----

    @Override
    public ActivityRecordResult backfillReservedBranches(BackfillRequest request) {
        Objects.requireNonNull(request, "request");
        String canon = request.parentId().canonicalString();
        if (request.missingBranches().isEmpty()) {
            return new ActivityRecordResult(ActivityRecordStatus.REJECTED, "EMPTY_BRANCHES", canon, Map.of());
        }
        if (!registry.isRegistered(request.sourceId(), request.parentId())) {
            return rejectedPending(request.missingBranches(), canon, "SOURCE_NOT_REGISTERED");
        }
        try {
            return engine.execute(conn -> backfillInTx(conn, request));
        } catch (OutcomeUnknownException e) {
            return pendingUnknown(request.missingBranches(), canon, "LOCAL_COMMIT_OUTCOME_UNKNOWN");
        } catch (Exception e) {
            if (isUniqueViolation(e)) {
                quarantineParentBestEffort(canon, null, null);
                return conflictResult(request.missingBranches(), canon);
            }
            return pendingUnknown(request.missingBranches(), canon, "TEMPORARY_QUERY_UNAVAILABLE");
        }
    }

    private ActivityRecordResult backfillInTx(Connection conn, BackfillRequest request) throws Exception {
        String canon = request.parentId().canonicalString();
        String player = request.playerId().toString();
        Instant acceptedAt = clock.now();
        long acceptedMs = acceptedAt.toEpochMilli();
        String acceptedDay = LifeClock.dayKey(acceptedAt);
        ParentRow parent = loadParent(conn, canon);
        if (parent != null && !parent.parentStatus().equals("ACTIVE")) {
            ActivityRecordStatus status = ActivityRecordStatus.valueOf(parent.parentStatus());
            BranchState branchState = BranchState.valueOf(parent.parentStatus());
            return new ActivityRecordResult(status, "ALREADY_QUARANTINED", canon,
                    outcomes(request.missingBranches(),
                            branch -> new BranchOutcome(branch, branchState, null)));
        }
        if (temporaryUnavailable) {
            return pendingUnknown(request.missingBranches(), canon, "TEMPORARY_QUERY_UNAVAILABLE");
        }
        if (LifeDatabase.isClockRegressed(conn, acceptedMs, acceptedDay)) {
            return new ActivityRecordResult(ActivityRecordStatus.TEMPORARILY_BLOCKED,
                    "CLOCK_REGRESSION_BLOCKED", canon,
                    outcomes(request.missingBranches(),
                            branch -> new BranchOutcome(branch, BranchState.PENDING_NOT_APPLIED, null)));
        }
        if (parent == null) {
            return rejectedPending(request.missingBranches(), canon, "PARENT_NOT_FOUND");
        }
        if (!parent.playerUuid().equals(player)
                || !parent.evidenceDigest().equals(request.expectedEvidenceDigest())) {
            quarantineParent(conn, parent, clock.diagnosticNowMs());
            return new ActivityRecordResult(ActivityRecordStatus.QUARANTINED_CONFLICT, "PARENT_CONFLICT",
                    canon, outcomes(request.missingBranches(),
                            branch -> new BranchOutcome(branch, BranchState.QUARANTINED_CONFLICT, null)));
        }
        Set<RewardBranch> frozen = parseFrozen(parent.frozenCsv());
        Map<RewardBranch, ClaimRow> claims = loadClaims(conn, canon);
        Map<RewardBranch, ReservationRow> reservations = loadReservations(conn, canon);
        if (!frozen.containsAll(request.missingBranches())) {
            Map<RewardBranch, BranchOutcome> map = new EnumMap<>(RewardBranch.class);
            for (RewardBranch branch : request.missingBranches()) {
                BranchState state = frozen.contains(branch)
                        ? BranchState.PENDING_NOT_APPLIED : BranchState.REJECTED_NOT_ELIGIBLE;
                map.put(branch, new BranchOutcome(branch, state, null));
            }
            return new ActivityRecordResult(ActivityRecordStatus.REJECTED, "BRANCH_NOT_ELIGIBLE", canon, map);
        }
        if (request.missingBranches().stream().anyMatch(
                branch -> !claims.containsKey(branch) && reservations.get(branch) == null)) {
            // Frozen branch with no reservation row is definite corruption (never a
            // temporary unavailable): quarantine the parent before any application.
            quarantineParent(conn, parent, clock.diagnosticNowMs());
            return conflictResult(request.missingBranches(), canon);
        }
        boolean allCompleted = request.missingBranches().stream().allMatch(claims::containsKey);
        if (allCompleted) {
            boolean cross = request.missingBranches().stream()
                    .anyMatch(branch -> !claims.get(branch).claimSourceId().equals(request.sourceId()));
            Map<RewardBranch, BranchOutcome> map = new EnumMap<>(RewardBranch.class);
            for (RewardBranch branch : request.missingBranches()) {
                map.put(branch, new BranchOutcome(branch, BranchState.COMPLETED, claims.get(branch).resultId()));
            }
            return cross
                    ? new ActivityRecordResult(ActivityRecordStatus.DUPLICATE_CROSS_SOURCE,
                            "DUPLICATE_CROSS_SOURCE", canon, map)
                    : new ActivityRecordResult(ActivityRecordStatus.DUPLICATE, "DUPLICATE", canon, map);
        }
        boolean anyCompleted = request.missingBranches().stream().anyMatch(claims::containsKey);
        boolean anyReserved = request.missingBranches().stream()
                .anyMatch(branch -> !claims.containsKey(branch) && reservations.containsKey(branch));
        if (anyCompleted && anyReserved) {
            Map<RewardBranch, BranchOutcome> map = new EnumMap<>(RewardBranch.class);
            for (RewardBranch branch : request.missingBranches()) {
                if (claims.containsKey(branch)) {
                    map.put(branch, new BranchOutcome(branch, BranchState.COMPLETED,
                            claims.get(branch).resultId()));
                } else {
                    map.put(branch, new BranchOutcome(branch, BranchState.RESERVED_UNFINISHED, null));
                }
            }
            return new ActivityRecordResult(ActivityRecordStatus.MIXED_PARTIAL_BRANCHES,
                    "MIXED_PARTIAL_BRANCHES", canon, map);
        }
        // All requested branches are reserved-unfinished: the only path that may complete them.
        if (maintenance.getAsBoolean()) {
            return new ActivityRecordResult(ActivityRecordStatus.TEMPORARILY_BLOCKED,
                    "CORE_MAINTENANCE_BLOCKED", canon,
                    outcomes(request.missingBranches(),
                            branch -> new BranchOutcome(branch, BranchState.PENDING_NOT_APPLIED, null)));
        }
        if (request.missingBranches().contains(RewardBranch.QUEST_PROGRESS)) {
            QuestSetRepository.Snapshot snapshot =
                    QuestSetRepository.loadSnapshotInTx(conn, parent.playerUuid(), parent.dayKey());
            if (snapshot != null) {
                QuestSetIntegrityEvaluator.Evaluation evaluation = QuestSetIntegrityEvaluator.evaluate(
                        snapshot.set(), snapshot.slots(), snapshot.qgenJournal(),
                        snapshot.rerollJournals(), catalogResolver);
                switch (evaluation.status()) {
                    case CATALOG_UNAVAILABLE_INDETERMINATE -> {
                        return new ActivityRecordResult(ActivityRecordStatus.TEMPORARILY_BLOCKED,
                                "QUEST_CATALOG_VERSION_UNAVAILABLE", canon,
                                outcomes(request.missingBranches(),
                                        branch -> new BranchOutcome(branch, BranchState.PENDING_NOT_APPLIED, null)));
                    }
                    case ALREADY_QUARANTINED -> {
                        return questQuarantinedResult(request.missingBranches(), canon);
                    }
                    case CORRUPT_CONFIRMED -> {
                        QuestSetRepository.quarantineInTx(conn, parent.playerUuid(), parent.dayKey(),
                                snapshot.set().questDefVersion(), snapshot.set().catalogFingerprintSha256(),
                                snapshot.set().stateVersion(),
                                String.join(",", evaluation.corruptionReasons()), clock.diagnosticNowMs());
                        return questQuarantinedResult(request.missingBranches(), canon);
                    }
                    case VALID -> {
                        // parent keeps its frozen reservations; proceed to apply below
                    }
                }
            }
        }
        ensureProfile(conn, parent.playerUuid(), acceptedMs);
        ProfileRow profile = loadProfile(conn, parent.playerUuid());
        long stateBefore = profile.stateVersion();
        Map<RewardBranch, BranchOutcome> map = new EnumMap<>(RewardBranch.class);
        boolean anyClaimInserted = false;
        List<RewardBranch> sortedMissing = new ArrayList<>(request.missingBranches());
        sortedMissing.sort(java.util.Comparator.comparing(RewardBranch::name));
        for (RewardBranch branch : sortedMissing) {
            ReservationRow reservation = reservations.get(branch);
            ClaimedBranch claimed = applyBranchClaim(conn, parent, reservation,
                    request.sourceId(), acceptedMs, stateBefore);
            if (branch == RewardBranch.QUEST_PROGRESS && !claimed.questProgressApplied()) {
                // Not actually applied: the branch stays RESERVED_UNFINISHED for a later
                // explicit backfill instead of a false completion claim.
                map.put(branch, new BranchOutcome(branch, BranchState.RESERVED_UNFINISHED, null));
            } else {
                insertClaim(conn, canon, branch, request.sourceId(), claimed.resultId(), acceptedMs);
                anyClaimInserted = true;
                map.put(branch, new BranchOutcome(branch, BranchState.COMPLETED,
                        claimed.resultId()));
            }
        }
        long stateAfter = stateBefore;
        if (anyClaimInserted) {
            incrementProfileState(conn, parent.playerUuid(), acceptedMs);
            stateAfter = stateBefore + 1;
            String backfillKey = RequestJournalService.backfillRequestId(request.sourceId(), canon,
                    sortedMissing.stream().map(RewardBranch::name).toList());
            String fingerprint = LedgerSqlSupport.sha256Hex(backfillKey + "|" + parent.evidenceDigest());
            RequestJournalService.insertInTx(conn, new RequestJournalService.JournalRow(
                    parent.playerUuid(), backfillKey, "backfill_reserved_branches",
                    LedgerSqlSupport.newTxAttemptToken(), fingerprint, stateBefore, stateAfter,
                    acceptedMs, acceptedDay, "ACCEPTED",
                    "{\"canonicalParentId\":\"" + canon + "\"}"));
        }
        LifeDatabase.upsertClock(conn, acceptedMs, acceptedDay);
        return new ActivityRecordResult(ActivityRecordStatus.ACCEPTED, "OK", canon, map);
    }

    // ---- branch application (frozen outputs only; never recompute carries/window) ----

    private ClaimedBranch applyBranchClaim(Connection conn, ParentRow parent, ReservationRow reservation,
                                           String claimSourceId, long acceptedMs,
                                           long originStateVersion) throws Exception {
        String canon = parent.canonicalParentId();
        return switch (reservation.branch()) {
            case COIN_PAYOUT -> {
                if (reservation.reservedPayoutMinor() == 0L) {
                    yield new ClaimedBranch("zero_payout_skipped:" + canon, false);
                }
                String businessId = "life_pay:" + parent.dayKey() + ":" + parent.playerUuid()
                        + ":" + parent.activitySeq();
                long grossBefore = grossBeforeDay(conn, parent.playerUuid(), parent.dayKey());
                LifePayoutCalculator.TaxBreakdown tax = LifePayoutCalculator.applyTax(
                        grossBefore, reservation.reservedPayoutMinor());
                String amountHash = LedgerSqlSupport.sha256Hex(businessId + ":" + tax.grossMinor()
                        + ":" + tax.netMinor() + ":" + tax.taxDeltaMinor() + ":" + tax.treasuryMinor()
                        + ":" + tax.burnMinor());
                String fingerprint = LedgerSqlSupport.sha256Hex(amountHash + ":" + canon + ":COIN_PAYOUT");
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO life_payout_outbox(business_id, payout_kind, player_uuid, "
                                + "source_event_id, idempotency_key, day_key, accepted_at_ms, "
                                + "tax_policy_version, deployment_id, control_epoch, origin_state_version, "
                                + "gross_minor, net_minor, tax_delta_minor, treasury_minor, burn_minor, "
                                + "amount_set_hash, fingerprint_sha256, status) "
                                + "VALUES(?, 'LIFE_PAY', ?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?, "
                                + "'PENDING_SEND')")) {
                    ps.setString(1, businessId);
                    ps.setString(2, parent.playerUuid());
                    ps.setString(3, canon + ":COIN_PAYOUT");
                    ps.setString(4, businessId);
                    ps.setString(5, parent.dayKey());
                    ps.setLong(6, parent.acceptedAtMs());
                    ps.setString(7, parent.taxPolicyVersion());
                    ps.setString(8, LedgerSqlSupport.SANDBOX_DEPLOYMENT_ID);
                    ps.setLong(9, LedgerSqlSupport.SANDBOX_CONTROL_EPOCH);
                    ps.setLong(10, originStateVersion);
                    ps.setLong(11, tax.grossMinor());
                    ps.setLong(12, tax.netMinor());
                    ps.setLong(13, tax.taxDeltaMinor());
                    ps.setLong(14, tax.treasuryMinor());
                    ps.setLong(15, tax.burnMinor());
                    ps.setString(16, amountHash);
                    ps.setString(17, fingerprint);
                    ps.executeUpdate();
                }
                yield new ClaimedBranch(businessId, false);
            }
            case JOB_XP -> {
                ensureJob(conn, parent.playerUuid(), parent.jobId());
                JobRow job = loadJob(conn, parent.playerUuid(), parent.jobId());
                LifeXpCurve.LevelUpResult result = LifeXpCurve.applyGainedXp(
                        job.level(), job.xpInLevel(), job.totalXp(),
                        reservation.reservedGainedXp(), job.xpCarryRem());
                int oldLevel = job.level();
                int newLevel = result.level();
                long newXpInLevel = newLevel >= 100 ? 0L : result.xpInLevel();
                long newCarryRem = newLevel >= 100 ? 0L : result.xpCarryRem();
                int slot1 = job.slot1SkillOrd();
                int slot2 = job.slot2SkillOrd();
                boolean crossesLv25 = oldLevel < 25 && newLevel >= 25;
                boolean crossesLv40 = oldLevel < 40 && newLevel >= 40;
                if (newLevel >= 25 && slot1 == slot2) {
                    // Same UPDATE as the level transition: a differing assignment is preserved.
                    slot1 = 0;
                    slot2 = 1;
                }
                long newSkillAssignVersion = job.skillAssignVersion()
                        + ((crossesLv25 || crossesLv40) ? 1L : 0L);
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE life_job_progress SET level=?, xp_in_level=?, total_xp=?, xp_carry_rem=?, "
                                + "slot1_skill_ord=?, slot2_skill_ord=?, skill_assign_version=? "
                                + "WHERE player_uuid=? AND job_id=?")) {
                    ps.setInt(1, newLevel);
                    ps.setLong(2, newXpInLevel);
                    ps.setLong(3, result.totalXp());
                    ps.setLong(4, newCarryRem);
                    ps.setInt(5, slot1);
                    ps.setInt(6, slot2);
                    ps.setLong(7, newSkillAssignVersion);
                    ps.setString(8, parent.playerUuid());
                    ps.setInt(9, parent.jobId());
                    ps.executeUpdate();
                }
                // B-283: only the post-Lv100 overflow (or the full gain at Lv100)
                // feeds mastery, in this same transaction (no new coin outbox).
                long cutoff = LifeXpCurve.TOTAL_XP_LV1_TO_LV100;
                long earned = Math.max(0L,
                        result.totalXp() - Math.max(job.totalXp(), cutoff));
                if (earned > 0L) {
                    LifeMasteryRepository.creditJobXp(conn, parent.playerUuid(), parent.jobId(),
                            earned,
                            LifePayoutCalculator.weekKey(Instant.ofEpochMilli(parent.acceptedAtMs())),
                            parent.canonicalParentId(), parent.acceptedAtMs());
                }
                yield new ClaimedBranch("job_xp:" + canon, false);
            }
            case QUEST_PROGRESS -> {
                boolean applied = applyQuestItems(conn, parent.playerUuid(),
                        parseQuestItems(reservation.reservedQuestItemsJson()));
                yield new ClaimedBranch(
                        applied ? "quest_applied:" + canon : "quest_skipped:" + canon, applied);
            }
            case RUNE_XP -> new ClaimedBranch("rune_xp:" + canon, false);
            case BYPRODUCT -> new ClaimedBranch(
                    reservation.reservedByproductKey() == null
                            ? "byproduct_skipped:" + canon
                            : "byproduct:" + reservation.reservedByproductKey(), false);
        };
    }

    private boolean applyQuestItems(Connection conn, String playerUuid, List<QuestItem> items)
            throws SQLException {
        boolean any = false;
        for (QuestItem item : items) {
            Integer status = null;
            String templateId = null;
            int goal = 0;
            int progress = 0;
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT status, template_id, goal, progress FROM life_daily_quests "
                            + "WHERE player_uuid=? AND day_key=? AND slot=?")) {
                ps.setString(1, playerUuid);
                ps.setString(2, item.dayKey());
                ps.setInt(3, item.slot());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        status = rs.getInt(1);
                        templateId = rs.getString(2);
                        goal = rs.getInt(3);
                        progress = rs.getInt(4);
                    }
                }
            }
            if (status == null || status != 0 || !item.templateId().equals(templateId)) {
                continue;
            }
            long newProgress = Math.min((long) goal, (long) progress + item.delta());
            if (newProgress == progress) {
                continue;
            }
            int newStatus = newProgress >= goal ? 1 : 0;
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE life_daily_quests SET progress=?, status=?, "
                            + "quest_slot_version=quest_slot_version+1 "
                            + "WHERE player_uuid=? AND day_key=? AND slot=?")) {
                ps.setLong(1, newProgress);
                ps.setInt(2, newStatus);
                ps.setString(3, playerUuid);
                ps.setString(4, item.dayKey());
                ps.setInt(5, item.slot());
                ps.executeUpdate();
            }
            any = true;
        }
        return any;
    }

    private List<QuestItem> computeQuestItems(QuestSetRepository.Snapshot snapshot,
                                              LifeActivityEvent event) {
        List<QuestItem> items = new ArrayList<>();
        for (QuestSetIntegrityEvaluator.SlotRow slot : snapshot.slots()) {
            if (slot.status() == 0 && slot.jobId() == event.job().stableId()) {
                items.add(new QuestItem(snapshot.set().dayKey(), slot.slot(), slot.templateId(),
                        event.count()));
            }
        }
        return List.copyOf(items);
    }

    // ---- persistence helpers ----

    private void quarantineParent(Connection conn, ParentRow parent, long diagMs) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE life_activity_parents SET parent_status='QUARANTINED_CONFLICT' "
                        + "WHERE canonical_parent_id=?")) {
            ps.setString(1, parent.canonicalParentId());
            ps.executeUpdate();
        }
        LedgerSqlSupport.insertAudit(conn, "S4_PARENT_QUARANTINE", parent.canonicalParentId(),
                parent.playerUuid(), "PARENT_CONFLICT", "{}", diagMs);
    }

    private ParentRow loadParent(Connection conn, String canon) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT canonical_parent_id, source_id, operation_id, player_uuid, job_id, action_key, "
                        + "count, evidence_version, evidence_digest, pricing_version, lv_start, main_bps, "
                        + "day_key, tax_policy_version, activity_seq, accepted_at_ms, "
                        + "frozen_eligible_branches_csv, parent_status "
                        + "FROM life_activity_parents WHERE canonical_parent_id=?")) {
            ps.setString(1, canon);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapParent(rs) : null;
            }
        }
    }

    private ParentRow loadParentBySourceOp(Connection conn, String sourceId, String operationId)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT canonical_parent_id, source_id, operation_id, player_uuid, job_id, action_key, "
                        + "count, evidence_version, evidence_digest, pricing_version, lv_start, main_bps, "
                        + "day_key, tax_policy_version, activity_seq, accepted_at_ms, "
                        + "frozen_eligible_branches_csv, parent_status "
                        + "FROM life_activity_parents WHERE source_id=? AND operation_id=?")) {
            ps.setString(1, sourceId);
            ps.setString(2, operationId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapParent(rs) : null;
            }
        }
    }

    private ParentRow mapParent(ResultSet rs) throws SQLException {
        return new ParentRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getInt(5), rs.getString(6), rs.getInt(7), rs.getInt(8), rs.getString(9),
                rs.getInt(10), rs.getInt(11), rs.getInt(12), rs.getString(13), rs.getString(14),
                rs.getLong(15), rs.getLong(16), rs.getString(17), rs.getString(18));
    }

    private Map<RewardBranch, ClaimRow> loadClaims(Connection conn, String canon) throws SQLException {
        Map<RewardBranch, ClaimRow> out = new EnumMap<>(RewardBranch.class);
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT reward_branch, claim_source_id, result_id FROM life_activity_branch_claims "
                        + "WHERE canonical_parent_id=?")) {
            ps.setString(1, canon);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    RewardBranch branch = RewardBranch.valueOf(rs.getString(1));
                    out.put(branch, new ClaimRow(branch, rs.getString(2), rs.getString(3)));
                }
            }
        }
        return out;
    }

    private Map<RewardBranch, ReservationRow> loadReservations(Connection conn, String canon)
            throws SQLException {
        Map<RewardBranch, ReservationRow> out = new EnumMap<>(RewardBranch.class);
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT reward_branch, reserved_payout_minor, reserved_gained_xp, "
                        + "reserved_quest_items_json, reserved_rune_xp, reserved_byproduct_key "
                        + "FROM life_activity_branch_reservations WHERE canonical_parent_id=?")) {
            ps.setString(1, canon);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ReservationRow row = mapReservation(rs);
                    out.put(row.branch(), row);
                }
            }
        }
        return out;
    }

    private ReservationRow reservationFor(Connection conn, String canon, RewardBranch branch)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT reward_branch, reserved_payout_minor, reserved_gained_xp, "
                        + "reserved_quest_items_json, reserved_rune_xp, reserved_byproduct_key "
                        + "FROM life_activity_branch_reservations "
                        + "WHERE canonical_parent_id=? AND reward_branch=?")) {
            ps.setString(1, canon);
            ps.setString(2, branch.name());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapReservation(rs) : null;
            }
        }
    }

    private ReservationRow mapReservation(ResultSet rs) throws SQLException {
        return new ReservationRow(RewardBranch.valueOf(rs.getString(1)), rs.getLong(2), rs.getLong(3),
                rs.getString(4), rs.getLong(5), LedgerSqlSupport.getNullableString(rs, 6));
    }

    private void insertReservationFor(Connection conn, String canon, ReservationRow row)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO life_activity_branch_reservations(canonical_parent_id, reward_branch, "
                        + "reserved_payout_minor, reserved_gained_xp, reserved_quest_items_json, "
                        + "reserved_rune_xp, reserved_byproduct_key) VALUES(?,?,?,?,?,?,?)")) {
            ps.setString(1, canon);
            ps.setString(2, row.branch().name());
            ps.setLong(3, row.reservedPayoutMinor());
            ps.setLong(4, row.reservedGainedXp());
            ps.setString(5, row.reservedQuestItemsJson());
            ps.setLong(6, row.reservedRuneXp());
            if (row.reservedByproductKey() == null) {
                ps.setNull(7, java.sql.Types.VARCHAR);
            } else {
                ps.setString(7, row.reservedByproductKey());
            }
            ps.executeUpdate();
        }
    }

    private void insertClaim(Connection conn, String canon, RewardBranch branch, String sourceId,
                             String resultId, long claimedAtMs) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO life_activity_branch_claims(canonical_parent_id, reward_branch, "
                        + "claim_source_id, result_id, claimed_at_ms) VALUES(?,?,?,?,?)")) {
            ps.setString(1, canon);
            ps.setString(2, branch.name());
            ps.setString(3, sourceId);
            ps.setString(4, resultId);
            ps.setLong(5, claimedAtMs);
            ps.executeUpdate();
        }
    }

    private ProfileRow loadProfile(Connection conn, String playerUuid) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT state_version, main_jobs_version, payout_carry_rem, main_job_0, main_job_1 "
                        + "FROM life_profiles WHERE player_uuid=?")) {
            ps.setString(1, playerUuid);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new ProfileRow(rs.getLong(1), rs.getLong(2), rs.getLong(3),
                        LedgerSqlSupport.getNullableInt(rs, 4), LedgerSqlSupport.getNullableInt(rs, 5));
            }
        }
    }

    private JobRow loadJob(Connection conn, String playerUuid, int jobId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT level, xp_in_level, total_xp, xp_carry_rem, slot1_skill_ord, slot2_skill_ord, "
                        + "skill_assign_version FROM life_job_progress "
                        + "WHERE player_uuid=? AND job_id=?")) {
            ps.setString(1, playerUuid);
            ps.setInt(2, jobId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new JobRow(rs.getInt(1), rs.getLong(2), rs.getLong(3), rs.getLong(4),
                        rs.getInt(5), rs.getInt(6), rs.getLong(7));
            }
        }
    }

    private void ensureProfile(Connection conn, String playerUuid, long acceptedMs) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT OR IGNORE INTO life_profiles(player_uuid, state_version, main_jobs_version, "
                        + "payout_carry_rem, updated_at_ms) VALUES(?,0,0,0,?)")) {
            ps.setString(1, playerUuid);
            ps.setLong(2, acceptedMs);
            ps.executeUpdate();
        }
    }

    private void ensureJob(Connection conn, String playerUuid, int jobId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT OR IGNORE INTO life_job_progress(player_uuid, job_id) VALUES(?,?)")) {
            ps.setString(1, playerUuid);
            ps.setInt(2, jobId);
            ps.executeUpdate();
        }
    }

    private void incrementProfileState(Connection conn, String playerUuid, long acceptedMs)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE life_profiles SET state_version=state_version+1, updated_at_ms=? "
                        + "WHERE player_uuid=?")) {
            ps.setLong(1, acceptedMs);
            ps.setString(2, playerUuid);
            ps.executeUpdate();
        }
    }

    private long nextActivitySeq(Connection conn) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COALESCE(MAX(activity_seq),0)+1 FROM life_activity_parents");
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getLong(1) : 1L;
        }
    }

    /**
     * Rebuilds the 60-second decay window head {@code W} (scaled 10^-8 minor units) from
     * durable parent rows in {@code (accepted-60000, accepted]}. Empty when a prior parent's
     * pricing can no longer be reconstructed (calculation must stop, never guess).
     */
    private OptionalLong windowBeforeScaled(Connection conn, String playerUuid, long acceptedMs)
            throws SQLException {
        BigInteger total = BigInteger.ZERO;
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT action_key, count, lv_start, main_bps, pricing_version "
                        + "FROM life_activity_parents "
                        + "WHERE player_uuid=? AND accepted_at_ms>? AND accepted_at_ms<=? "
                        + "ORDER BY activity_seq")) {
            ps.setString(1, playerUuid);
            ps.setLong(2, acceptedMs - 60_000L);
            ps.setLong(3, acceptedMs);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    var pricing = pricingTable.find(rs.getString(1));
                    if (pricing.isEmpty()
                            || pricing.get().pricingVersion() != rs.getInt(5)) {
                        // Frozen parent priced under a different/unknown version: never guess.
                        return OptionalLong.empty();
                    }
                    long totalBaseMinor = Math.multiplyExact(pricing.get().unitBaseMinor(), (long) rs.getInt(2));
                    BigInteger d = BigInteger.valueOf(totalBaseMinor)
                            .multiply(BigInteger.valueOf(LifePayoutCalculator.levelBps(rs.getInt(3))))
                            .multiply(BigInteger.valueOf((long) rs.getInt(4)));
                    total = total.add(d);
                }
            }
        }
        try {
            return OptionalLong.of(total.longValueExact());
        } catch (ArithmeticException e) {
            return OptionalLong.empty();
        }
    }

    private long grossBeforeDay(Connection conn, String playerUuid, String dayKey) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COALESCE(SUM(gross_minor),0) FROM life_payout_outbox "
                        + "WHERE player_uuid=? AND day_key=?")) {
            ps.setString(1, playerUuid);
            ps.setString(2, dayKey);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    private boolean discoveryExists(Connection conn, String playerUuid, FirstDiscovery discovery)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COUNT(*) FROM life_first_discovery_chunks WHERE player_uuid=? "
                        + "AND world_uuid=? AND chunk_x=? AND chunk_z=?")) {
            ps.setString(1, playerUuid);
            ps.setString(2, discovery.worldUuid());
            ps.setInt(3, discovery.chunkX());
            ps.setInt(4, discovery.chunkZ());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getLong(1) > 0;
            }
        }
    }

    private long countDiscoveriesSince(Connection conn, String playerUuid, long exclusiveSinceMs)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COUNT(*) FROM life_first_discovery_chunks WHERE player_uuid=? "
                        + "AND discovered_at_ms>?")) {
            ps.setString(1, playerUuid);
            ps.setLong(2, exclusiveSinceMs);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    // ---- small factories / codecs ----

    private interface OutcomeFactory {
        BranchOutcome create(RewardBranch branch);
    }

    private Map<RewardBranch, BranchOutcome> outcomes(Set<RewardBranch> branches, OutcomeFactory factory) {
        Map<RewardBranch, BranchOutcome> map = new EnumMap<>(RewardBranch.class);
        for (RewardBranch branch : branches) {
            map.put(branch, factory.create(branch));
        }
        return map;
    }

    private ActivityRecordResult rejectedPending(Set<RewardBranch> branches, String canon, String reason) {
        return new ActivityRecordResult(ActivityRecordStatus.REJECTED, reason, canon,
                outcomes(branches, branch -> new BranchOutcome(branch, BranchState.PENDING_NOT_APPLIED, null)));
    }

    private ActivityRecordResult pendingUnknown(Set<RewardBranch> branches, String canon, String reason) {
        return new ActivityRecordResult(ActivityRecordStatus.PENDING_OUTCOME_UNKNOWN, reason, canon,
                outcomes(branches,
                        branch -> new BranchOutcome(branch, BranchState.PENDING_OUTCOME_UNKNOWN, null)));
    }

    private ActivityRecordResult conflictResult(Set<RewardBranch> branches, String canon) {
        return new ActivityRecordResult(ActivityRecordStatus.QUARANTINED_CONFLICT, "PARENT_CONFLICT",
                canon, outcomes(branches,
                        branch -> new BranchOutcome(branch, BranchState.QUARANTINED_CONFLICT, null)));
    }

    /** SQLite UNIQUE violations are definite contradictions, never temporary unavailability. */
    private static boolean isUniqueViolation(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql) {
                String message = sql.getMessage();
                if (sql.getErrorCode() == 19
                        || (message != null && message.contains("UNIQUE constraint failed"))) {
                    return true;
                }
            }
            if (cause.getCause() == cause) {
                break;
            }
        }
        return false;
    }

    /**
     * Best-effort preservation quarantine in a fresh transaction after a rolled-back unique
     * violation: the conflicting ACTIVE parent (by source/operation, else by canonical id)
     * is quarantined so the contradiction stays quarantined instead of temporary.
     */
    private void quarantineParentBestEffort(String canon, String sourceId, String operationId) {
        try {
            engine.execute(conn -> {
                ParentRow target = sourceId != null && operationId != null
                        ? loadParentBySourceOp(conn, sourceId, operationId) : null;
                if (target == null) {
                    target = loadParent(conn, canon);
                }
                if (target != null && "ACTIVE".equals(target.parentStatus())) {
                    quarantineParent(conn, target, clock.diagnosticNowMs());
                }
                return null;
            });
        } catch (Exception ignored) {
            // Preservation is best-effort here; the conflict-shaped result still reports it.
        }
    }

    private ActivityRecordResult questQuarantinedResult(Set<RewardBranch> branches, String canon) {
        Map<RewardBranch, BranchOutcome> map = new EnumMap<>(RewardBranch.class);
        for (RewardBranch branch : branches) {
            BranchState state = branch == RewardBranch.QUEST_PROGRESS
                    ? BranchState.UNKNOWN_QUARANTINED : BranchState.PENDING_NOT_APPLIED;
            map.put(branch, new BranchOutcome(branch, state, null));
        }
        return new ActivityRecordResult(ActivityRecordStatus.UNKNOWN_QUARANTINED,
                "QUEST_SET_QUARANTINED", canon, map);
    }

    private static String frozenCsv(Set<RewardBranch> branches) {
        List<String> names = new ArrayList<>();
        for (RewardBranch branch : branches) {
            names.add(branch.name());
        }
        names.sort(String::compareTo);
        return String.join(",", names);
    }

    private static String sortedBranchNames(Set<RewardBranch> branches) {
        return frozenCsv(branches);
    }

    private static Set<RewardBranch> parseFrozen(String csv) {
        Set<RewardBranch> out = EnumSet.noneOf(RewardBranch.class);
        if (csv == null || csv.isEmpty()) {
            return out;
        }
        for (String name : csv.split(",")) {
            out.add(RewardBranch.valueOf(name.trim()));
        }
        return out;
    }

    private static String serializeQuestItems(List<QuestItem> items) {
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (QuestItem item : items) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append("{\"dayKey\":\"").append(QuestPayloadJson.escape(item.dayKey()))
                    .append("\",\"slot\":").append(item.slot())
                    .append(",\"templateId\":\"").append(QuestPayloadJson.escape(item.templateId()))
                    .append("\",\"delta\":").append(item.delta()).append('}');
        }
        return sb.append(']').toString();
    }

    private static List<QuestItem> parseQuestItems(String json) {
        List<QuestItem> out = new ArrayList<>();
        if (json == null) {
            return out;
        }
        int index = 0;
        while (true) {
            int start = json.indexOf('{', index);
            if (start < 0) {
                break;
            }
            int end = json.indexOf('}', start);
            if (end < 0) {
                break;
            }
            String object = json.substring(start, end + 1);
            String day = QuestPayloadJson.extractString(object, "dayKey");
            Integer slot = QuestPayloadJson.extractInt(object, "slot");
            String template = QuestPayloadJson.extractString(object, "templateId");
            Long delta = QuestPayloadJson.extractLong(object, "delta");
            if (day != null && slot != null && template != null && delta != null) {
                out.add(new QuestItem(day, slot, template, delta));
            }
            index = end + 1;
        }
        return List.copyOf(out);
    }
}
