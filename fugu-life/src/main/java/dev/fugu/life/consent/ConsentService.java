package dev.fugu.life.consent;

import dev.fugu.life.skill.LifeClock;
import dev.fugu.life.skill.LifeEligibilityEvaluator;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * In-memory consent state machine (spec 3.6.5): ten epoch-bound conditions,
 * single non-terminal consent per BindingKey, journaled idempotent responses
 * (evaluation steps 0 / 0.5 / 1-4), entry expiry settlement, caster-directed
 * status supply, read-only resync, and the N2 clock-independent safety gate.
 * Public operations are synchronized on this service instance, except that the
 * durable safety-revocation append (and the failure-count read) run outside that
 * lock so a slow store cannot block other consent operations (N2).
 */
public final class ConsentService {

    public enum Outcome {
        CONFIRMED,
        REJECTED
    }

    public record IssueResult(Outcome outcome, String reasonCode, ConsentRecord record) {
    }

    public record ResponseResult(Outcome outcome, String reasonCode, String consentId,
                                 ConsentState stateAfter) {
    }

    public record CastResult(Outcome outcome, String reasonCode, String consentId,
                             ConsentState stateAfter) {
    }

    public record SyncResult(boolean accepted, String reasonCode,
                             List<ConsentRecord> activeConsents,
                             List<ConsentStatusEvent> statusEvents) {
        public SyncResult {
            activeConsents = List.copyOf(activeConsents);
            statusEvents = List.copyOf(statusEvents);
        }
    }

    private record PairKey(UUID casterUuid, UUID beneficiaryUuid) {
    }

    private record ProtectionKey(UUID worldId, int targetKind, String targetRef) {
    }

    private record BlockedMark(String consentId, long minBlockedEpoch) {
    }

    /** Durable-append snapshot assembled under the lock; handed to the store outside it. */
    private record SafetyAppendSnapshot(String consentId, UUID playerUuid, String bindingKey,
                                        SafetyTrigger trigger, String terminatedState,
                                        long revokedEffectBindingEpoch) {
    }

    /** Response outcome plus its lock-free durable-append snapshot (nullable when none). */
    private record ResponseEvaluation(ResponseResult result, SafetyAppendSnapshot safetySnapshot) {
    }

    public static final long DEFAULT_CONSENT_TTL_MS = 30_000L;
    public static final String JOURNAL_KIND_RESPONSE = "consent_response";
    public static final String JOURNAL_KIND_CAST = "consent_cast";

    private final LifeClock clock;
    private final SafetyRevocationStore safetyStore;
    private final ConsentRequestJournal journal;

    private final Map<BindingKey, Long> currentEpochByKey = new LinkedHashMap<>();
    private final Map<BindingKey, Long> lastConsentGenByKey = new LinkedHashMap<>();
    private final Map<BindingKey, ConsentRecord> nonTerminalByKey = new LinkedHashMap<>();
    private final Map<String, ConsentRecord> recordByConsentId = new LinkedHashMap<>();
    private final Map<PairKey, Long> eligibilityByPair = new LinkedHashMap<>();
    private final Map<ProtectionKey, Long> protectionByTarget = new LinkedHashMap<>();
    private final Map<UUID, Long> sessionGenByPlayer = new LinkedHashMap<>();
    private final Map<UUID, Long> worldTransitionGenByPlayer = new LinkedHashMap<>();
    private final Map<BindingKey, BlockedMark> forceStoppedByKey = new LinkedHashMap<>();
    private final List<ConsentStatusEvent> pendingStatusEvents = new ArrayList<>();
    private final AtomicInteger safetyStoreFailureCount = new AtomicInteger();

    public ConsentService(LifeClock clock, SafetyRevocationStore safetyStore) {
        this(clock, safetyStore, new ConsentRequestJournal());
    }

    public ConsentService(LifeClock clock, SafetyRevocationStore safetyStore,
                          ConsentRequestJournal journal) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.safetyStore = safetyStore;
        this.journal = Objects.requireNonNull(journal, "journal");
    }

    // ---------- canonical fingerprints (spec 3.6.5) ----------

    public static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /** Envelope fields (session/world generations, expectedVersion, deadline) are excluded by construction. */
    public static String consentResponseFingerprint(UUID callerUuid, String consentId,
                                                    long consentGen, long expectedEffectBindingEpoch,
                                                    ConsentDecision decision) {
        String canonical = "consent_response:v1:"
            + callerUuid.toString().toLowerCase(Locale.ROOT) + ":" + consentId + ":"
            + consentGen + ":" + expectedEffectBindingEpoch + ":" + decision.name();
        return sha256Hex(canonical);
    }

    public static String castSkillFingerprint(UUID casterUuid, int jobId, int slot, int expectedSkillId,
                                              long expectedSkillAssignVersion, boolean hasTargetPlayer,
                                              String targetPlayerUuidOrEmpty, boolean hasConsent,
                                              String consentIdOrEmpty, long consentGenOr0,
                                              long expectedEffectBindingEpochOr0) {
        String canonical = "cast_skill:v1:"
            + casterUuid.toString().toLowerCase(Locale.ROOT) + ":" + jobId + ":" + slot + ":"
            + expectedSkillId + ":" + expectedSkillAssignVersion + ":" + hasTargetPlayer + ":"
            + targetPlayerUuidOrEmpty + ":" + hasConsent + ":" + consentIdOrEmpty + ":"
            + consentGenOr0 + ":" + expectedEffectBindingEpochOr0;
        return sha256Hex(canonical);
    }

    // ---------- registries ----------

    /**
     * Records the server-current generations for a player. Setup only; never bumps epochs.
     * Generations are monotonic per player: re-registering the same values is idempotent
     * and strictly greater values advance, but a downgrade to an older generation is
     * rejected so a stale registration can never overwrite the current one.
     */
    public synchronized void registerPlayerSession(UUID playerId, long sessionGen, long worldTransitionGen) {
        Objects.requireNonNull(playerId, "playerId");
        if (sessionGen < 1 || worldTransitionGen < 1) {
            throw new IllegalArgumentException("generations must be >= 1");
        }
        requireMonotonicPlayerGenerations(playerId, sessionGen, worldTransitionGen);
        sessionGenByPlayer.put(playerId, sessionGen);
        worldTransitionGenByPlayer.put(playerId, worldTransitionGen);
    }

    private void requireMonotonicPlayerGenerations(UUID playerId, long sessionGen, long worldTransitionGen) {
        String downgradeReason = generationDowngradeReason(playerId, sessionGen, worldTransitionGen);
        if (downgradeReason != null) {
            throw new IllegalArgumentException(
                downgradeReason + ": generations must not decrease for player " + playerId);
        }
    }

    private String generationDowngradeReason(UUID playerId, long sessionGen, long worldTransitionGen) {
        Long currentSessionGen = sessionGenByPlayer.get(playerId);
        if (currentSessionGen != null && sessionGen < currentSessionGen) {
            return "STALE_SESSION_GEN";
        }
        Long currentWorldTransitionGen = worldTransitionGenByPlayer.get(playerId);
        if (currentWorldTransitionGen != null && worldTransitionGen < currentWorldTransitionGen) {
            return "STALE_WORLD_TRANSITION_GEN";
        }
        return null;
    }

    private static boolean isWithinUtf8ByteLength(String value, int minBytes, int maxBytes) {
        int bytes = value.getBytes(StandardCharsets.UTF_8).length;
        return bytes >= minBytes && bytes <= maxBytes;
    }

    public synchronized long currentEffectBindingEpoch(BindingKey key) {
        return currentEpoch(key);
    }

    public synchronized long currentConsentGen(BindingKey key) {
        return lastConsentGenByKey.getOrDefault(key, 0L);
    }

    public synchronized long currentEligibilityEpoch(UUID casterUuid, UUID beneficiaryUuid) {
        return eligibilityByPair.getOrDefault(new PairKey(casterUuid, beneficiaryUuid), 1L);
    }

    public synchronized long currentProtectionEpoch(UUID worldId, int targetKind, String targetRef) {
        return protectionByTarget.getOrDefault(new ProtectionKey(worldId, targetKind, targetRef), 1L);
    }

    public synchronized Optional<ConsentRecord> findByConsentId(String consentId) {
        return Optional.ofNullable(recordByConsentId.get(consentId));
    }

    public synchronized Optional<ConsentRecord> activeFor(BindingKey key) {
        return Optional.ofNullable(nonTerminalByKey.get(key));
    }

    public synchronized List<ConsentStatusEvent> drainConsentStatusEvents() {
        List<ConsentStatusEvent> drained = List.copyOf(pendingStatusEvents);
        pendingStatusEvents.clear();
        return drained;
    }

    public ConsentRequestJournal journal() {
        return journal;
    }

    public int safetyStoreFailureCount() {
        return safetyStoreFailureCount.get();
    }

    public synchronized boolean isForceStopped(BindingKey key, String consentId) {
        BlockedMark mark = forceStoppedByKey.get(key);
        return mark != null && Objects.equals(mark.consentId(), consentId);
    }

    // ---------- issuance ----------

    public synchronized IssueResult issueConsent(ConsentIssueRequest request) {
        Objects.requireNonNull(request, "request");
        if (clock.isRegressionBlocked()) {
            return new IssueResult(Outcome.REJECTED, "CLOCK_REGRESSION_BLOCKED", null);
        }
        BindingKey key = request.bindingKey();
        reconcileExpiredInternal(key, clock.nowMs());
        if (nonTerminalByKey.containsKey(key)) {
            return new IssueResult(Outcome.REJECTED, "CONSENT_ALREADY_ACTIVE_OR_PENDING", null);
        }
        if (recordByConsentId.containsKey(request.consentId())) {
            return new IssueResult(Outcome.REJECTED, "CONSENT_ID_CONFLICT", null);
        }
        // Defensive re-validation (ConsentIssueRequest already enforces these): slot 1
        // binds resolvedSkillId = jobId*2 and slot 2 binds jobId*2+1, and consentId /
        // targetRef are limited in UTF-8 bytes (StandardCharsets.UTF_8), not chars.
        int expectedResolvedSkillId = request.bindingKey().jobId() * 2 + (request.bindingKey().slot() - 1);
        if (request.resolvedSkillId() != expectedResolvedSkillId) {
            throw new IllegalArgumentException(
                "resolvedSkillId must match slot: expected " + expectedResolvedSkillId);
        }
        if (!isWithinUtf8ByteLength(request.consentId(), 1, 64)
            || !isWithinUtf8ByteLength(request.targetRef(), 1, 128)
            || request.targetRef().indexOf('\0') >= 0) {
            throw new IllegalArgumentException("consentId/targetRef UTF-8 byte length out of range");
        }
        // Pre-check both players before registering either, so a downgraded generation
        // cannot leave a half-registered pair behind; issuance rejects it as stale.
        String downgradeReason = generationDowngradeReason(request.bindingKey().casterUuid(),
            request.casterSessionGen(), request.casterWorldTransitionGen());
        if (downgradeReason == null) {
            downgradeReason = generationDowngradeReason(request.bindingKey().beneficiaryUuid(),
                request.beneficiarySessionGen(), request.beneficiaryWorldTransitionGen());
        }
        if (downgradeReason != null) {
            return new IssueResult(Outcome.REJECTED, downgradeReason, null);
        }
        registerPlayerSession(request.bindingKey().casterUuid(), request.casterSessionGen(),
            request.casterWorldTransitionGen());
        registerPlayerSession(request.bindingKey().beneficiaryUuid(), request.beneficiarySessionGen(),
            request.beneficiaryWorldTransitionGen());
        long consentGen = lastConsentGenByKey.getOrDefault(key, 0L) + 1L;
        lastConsentGenByKey.put(key, consentGen);
        long issuedAtMs = clock.nowMs();
        long expiresAtMs = Math.addExact(issuedAtMs, request.ttlMs());
        PartyMembershipSnapshot party = request.party();
        ConsentRecord record = new ConsentRecord(key, request.consentId(), consentGen,
            currentEpoch(key), request.casterSessionGen(), request.beneficiarySessionGen(),
            request.casterWorldTransitionGen(), request.beneficiaryWorldTransitionGen(),
            request.resolvedSkillId(), request.evolved(), request.skillAssignVersion(),
            request.targetKind(), request.targetRef(), request.worldId(),
            party.partyId(), party.partyCreatedAtMs(),
            party.casterJoinIncarnation(), party.beneficiaryJoinIncarnation(),
            party.membershipEpoch(), party.membershipSnapshotHash(),
            currentEligibilityEpoch(key.casterUuid(), key.beneficiaryUuid()),
            currentProtectionEpoch(request.worldId(), request.targetKind(), request.targetRef()),
            issuedAtMs, expiresAtMs, request.continuous(), request.effectDurationMs());
        recordByConsentId.put(record.consentId(), record);
        nonTerminalByKey.put(key, record);
        queueStatus(record);
        return new IssueResult(Outcome.CONFIRMED, "OK", record);
    }

    // ---------- consent responses: steps 0, 0.5, 1-4 ----------

    public ResponseResult handleConsentResponse(ConsentResponseRequest request) {
        Objects.requireNonNull(request, "request");
        ResponseEvaluation evaluation;
        synchronized (this) {
            evaluation = handleConsentResponseLocked(request);
        }
        if (evaluation.safetySnapshot() != null) {
            appendSafetySnapshot(evaluation.safetySnapshot());
        }
        return evaluation.result();
    }

    /** Lock-held half of a consent response: evaluation, state transition and snapshot only. */
    private ResponseEvaluation handleConsentResponseLocked(ConsentResponseRequest request) {
        String fingerprint = consentResponseFingerprint(request.callerUuid(), request.consentId(),
            request.consentGen(), request.expectedEffectBindingEpoch(), request.decision());
        Optional<ConsentRequestJournal.JournalEntry> prior =
            journal.find(JOURNAL_KIND_RESPONSE, request.callerUuid(), request.requestId());
        if (prior.isPresent()) {
            ConsentRequestJournal.JournalEntry entry = prior.get();
            if (entry.fingerprintSha256().equals(fingerprint)) {
                ConsentRecord record = recordByConsentId.get(request.consentId());
                return new ResponseEvaluation(new ResponseResult(Outcome.valueOf(entry.outcome()),
                    entry.reasonCode(), request.consentId(),
                    record == null ? null : record.state()), null);
            }
            return new ResponseEvaluation(new ResponseResult(Outcome.REJECTED,
                "REQUEST_ID_CONFLICT", request.consentId(), null), null);
        }
        if (clock.isRegressionBlocked() && request.decision() != ConsentDecision.REVOKE) {
            // Non-journaled gate: the same requestId must succeed after clock recovery.
            return new ResponseEvaluation(new ResponseResult(Outcome.REJECTED,
                "CLOCK_REGRESSION_BLOCKED", request.consentId(), null), null);
        }
        ResponseEvaluation evaluation = evaluateResponse(request);
        ResponseResult result = evaluation.result();
        journal.record(JOURNAL_KIND_RESPONSE, request.callerUuid(), request.requestId(),
            new ConsentRequestJournal.JournalEntry(fingerprint, result.outcome().name(), result.reasonCode()));
        return evaluation;
    }

    private ResponseEvaluation evaluateResponse(ConsentResponseRequest request) {
        ConsentRecord record = recordByConsentId.get(request.consentId());
        if (record == null) {
            return new ResponseEvaluation(new ResponseResult(Outcome.REJECTED,
                "STALE_CONSENT_OR_EPOCH", request.consentId(), null), null);
        }
        boolean authorized = switch (request.decision()) {
            case APPROVE, DENY -> request.callerUuid().equals(record.beneficiaryUuid());
            case REVOKE -> request.callerUuid().equals(record.beneficiaryUuid())
                || request.callerUuid().equals(record.casterUuid());
        };
        if (!authorized) {
            return new ResponseEvaluation(new ResponseResult(Outcome.REJECTED,
                "CONSENT_UNAUTHORIZED_SENDER", request.consentId(), record.state()), null);
        }
        if (request.consentGen() != record.consentGen()
            || request.expectedEffectBindingEpoch() != record.effectBindingEpoch()) {
            return new ResponseEvaluation(new ResponseResult(Outcome.REJECTED,
                "STALE_CONSENT_OR_EPOCH", request.consentId(), record.state()), null);
        }
        ConsentState priorState = record.state();
        boolean expiredNow = settleRecordExpiry(record, clock.effectiveNowMs());
        return switch (request.decision()) {
            case APPROVE -> approveResult(record, priorState, expiredNow);
            case DENY -> denyResult(record, expiredNow);
            case REVOKE -> revokeResult(record, expiredNow, request.callerUuid());
        };
    }

    private ResponseEvaluation approveResult(ConsentRecord record, ConsentState priorState, boolean expiredNow) {
        if (!expiredNow && record.state() == ConsentState.PENDING) {
            if (!tenConditionsCurrent(record)) {
                return new ResponseEvaluation(new ResponseResult(Outcome.REJECTED,
                    "STALE_CONSENT_OR_EPOCH", record.consentId(), record.state()), null);
            }
            record.transitionTo(ConsentState.APPROVED);
            queueStatus(record);
            return new ResponseEvaluation(new ResponseResult(Outcome.CONFIRMED,
                "CONSENT_APPROVED", record.consentId(), record.state()), null);
        }
        if (expiredNow && priorState == ConsentState.PENDING) {
            return new ResponseEvaluation(new ResponseResult(Outcome.REJECTED,
                "CONSENT_EXPIRED", record.consentId(), record.state()), null);
        }
        return new ResponseEvaluation(new ResponseResult(Outcome.REJECTED,
            "CONSENT_NOT_PENDING", record.consentId(), record.state()), null);
    }

    private ResponseEvaluation denyResult(ConsentRecord record, boolean expiredNow) {
        if (!expiredNow && record.state() == ConsentState.PENDING) {
            record.transitionTo(ConsentState.DENIED);
            advanceEpochOnly(record.bindingKey());
            removeNonTerminal(record);
            queueStatus(record);
            return new ResponseEvaluation(new ResponseResult(Outcome.CONFIRMED,
                "CONSENT_DENIED", record.consentId(), record.state()), null);
        }
        if (record.state().isTerminal()) {
            return new ResponseEvaluation(new ResponseResult(Outcome.CONFIRMED,
                "CONSENT_ALREADY_TERMINAL", record.consentId(), record.state()), null);
        }
        return new ResponseEvaluation(new ResponseResult(Outcome.REJECTED,
            "CONSENT_NOT_PENDING", record.consentId(), record.state()), null);
    }

    private ResponseEvaluation revokeResult(ConsentRecord record, boolean expiredNow, UUID callerUuid) {
        if (record.state() == ConsentState.CONSUMED) {
            return new ResponseEvaluation(new ResponseResult(Outcome.REJECTED,
                "CONSENT_ALREADY_CONSUMED", record.consentId(), record.state()), null);
        }
        if (!expiredNow && record.state() == ConsentState.PENDING
            || !expiredNow && record.state() == ConsentState.APPROVED) {
            SafetyAppendSnapshot safetySnapshot =
                safetyTerminateRecord(record, SafetyTrigger.USER_REVOKE, callerUuid);
            return new ResponseEvaluation(new ResponseResult(Outcome.CONFIRMED,
                "CONSENT_REVOKED", record.consentId(), record.state()), safetySnapshot);
        }
        if (!expiredNow && record.state() == ConsentState.ACTIVE_CONTINUOUS) {
            SafetyAppendSnapshot safetySnapshot =
                safetyTerminateRecord(record, SafetyTrigger.USER_REVOKE, callerUuid);
            return new ResponseEvaluation(new ResponseResult(Outcome.CONFIRMED,
                "CONSENT_REVOKED_STOPPED", record.consentId(), record.state()), safetySnapshot);
        }
        if (record.state().isTerminal()) {
            return new ResponseEvaluation(new ResponseResult(Outcome.CONFIRMED,
                "CONSENT_ALREADY_TERMINAL", record.consentId(), record.state()), null);
        }
        return new ResponseEvaluation(new ResponseResult(Outcome.REJECTED,
            "CONSENT_NOT_PENDING", record.consentId(), record.state()), null);
    }

    // ---------- cast entry: step 0 idempotency, 0.5 clock gate, atomic CAS ----------

    public synchronized CastResult castSkill(CastSkillRequest request) {
        Objects.requireNonNull(request, "request");
        boolean hasTarget = request.hasTargetPlayer();
        String fingerprint = castSkillFingerprint(request.casterUuid(), request.jobId(), request.slot(),
            request.expectedSkillId(), request.expectedSkillAssignVersion(), hasTarget,
            hasTarget ? request.targetPlayerOrNull().toString().toLowerCase(Locale.ROOT) : "",
            request.hasConsent(), request.hasConsent() ? request.consentIdOrNull() : "",
            request.hasConsent() ? request.consentGen() : 0L,
            request.hasConsent() ? request.expectedEffectBindingEpoch() : 0L);
        Optional<ConsentRequestJournal.JournalEntry> prior =
            journal.find(JOURNAL_KIND_CAST, request.casterUuid(), request.requestId());
        if (prior.isPresent()) {
            ConsentRequestJournal.JournalEntry entry = prior.get();
            if (entry.fingerprintSha256().equals(fingerprint)) {
                ConsentRecord record = request.consentIdOrNull() == null ? null
                    : recordByConsentId.get(request.consentIdOrNull());
                return new CastResult(Outcome.valueOf(entry.outcome()), entry.reasonCode(),
                    request.consentIdOrNull(), record == null ? null : record.state());
            }
            return new CastResult(Outcome.REJECTED, "REQUEST_ID_CONFLICT", request.consentIdOrNull(), null);
        }
        if (clock.isRegressionBlocked()) {
            return new CastResult(Outcome.REJECTED, "CLOCK_REGRESSION_BLOCKED",
                request.consentIdOrNull(), null);
        }
        CastResult result = evaluateCast(request);
        journal.record(JOURNAL_KIND_CAST, request.casterUuid(), request.requestId(),
            new ConsentRequestJournal.JournalEntry(fingerprint, result.outcome().name(), result.reasonCode()));
        return result;
    }

    private CastResult evaluateCast(CastSkillRequest request) {
        int expectedSkillIdForSlot = request.jobId() * 2 + (request.slot() - 1);
        if (request.expectedSkillId() != expectedSkillIdForSlot) {
            return new CastResult(Outcome.REJECTED, "STALE_SKILL_ASSIGNMENT",
                request.consentIdOrNull(), null);
        }
        Long currentCasterWorld = worldTransitionGenByPlayer.get(request.casterUuid());
        if (currentCasterWorld != null && request.casterWorldTransitionGen() != currentCasterWorld) {
            return new CastResult(Outcome.REJECTED, "STALE_WORLD_TRANSITION_GEN",
                request.consentIdOrNull(), null);
        }
        if (request.hasConsent() && !request.hasTargetPlayer()) {
            return new CastResult(Outcome.REJECTED, "REJECT_CONSENT_WITHOUT_TARGET",
                request.consentIdOrNull(), null);
        }
        if (!request.hasTargetPlayer()) {
            // Self-cast: no consent is involved, but the composite eligibility denial
            // (required combat providers, combat/restricted encounter, allowed world,
            // protection) applies exactly as for other-player casts and must pass
            // before CONFIRMED/OK is returned.
            LifeEligibilityEvaluator.Evaluation evaluation = LifeEligibilityEvaluator.evaluate(
                request.casterUuid(), null, request.combatProviders(), request.protection(),
                request.allowedWorlds(), request.casterWorldId(), true);
            if (!evaluation.allowed()) {
                return new CastResult(Outcome.REJECTED, evaluation.reasonCode(), null, null);
            }
            return new CastResult(Outcome.CONFIRMED, "OK", null, null);
        }
        UUID target = request.targetPlayerOrNull();
        if (target.equals(request.casterUuid())) {
            return new CastResult(Outcome.REJECTED, "REJECT_SELF_TARGET_NOT_ALLOWED",
                request.consentIdOrNull(), null);
        }
        if (!request.hasConsent()) {
            return new CastResult(Outcome.REJECTED, "DENIED_CONSENT_INVALID",
                request.consentIdOrNull(), null);
        }
        ConsentRecord record = recordByConsentId.get(request.consentIdOrNull());
        if (record == null) {
            return new CastResult(Outcome.REJECTED, "STALE_CONSENT_OR_EPOCH",
                request.consentIdOrNull(), null);
        }
        BindingKey expectedKey = new BindingKey(request.casterUuid(), target,
            request.jobId(), request.slot());
        if (!expectedKey.equals(record.bindingKey())
            || request.consentGen() != record.consentGen()
            || request.expectedEffectBindingEpoch() != record.effectBindingEpoch()) {
            return new CastResult(Outcome.REJECTED, "STALE_CONSENT_OR_EPOCH",
                record.consentId(), record.state());
        }
        Long currentBeneficiaryWorld = worldTransitionGenByPlayer.get(target);
        if (currentBeneficiaryWorld != null
            && request.beneficiaryWorldTransitionGen() != currentBeneficiaryWorld) {
            return new CastResult(Outcome.REJECTED, "STALE_WORLD_TRANSITION_GEN",
                record.consentId(), record.state());
        }
        if (isForceStopped(record.bindingKey(), record.consentId())) {
            return new CastResult(Outcome.REJECTED, "SAFETY_REVOKED",
                record.consentId(), record.state());
        }
        boolean expiredNow = settleRecordExpiry(record, clock.effectiveNowMs());
        if (expiredNow) {
            return new CastResult(Outcome.REJECTED, "CONSENT_EXPIRED",
                record.consentId(), record.state());
        }
        if (record.state() != ConsentState.APPROVED) {
            return new CastResult(Outcome.REJECTED, "CONSENT_NOT_APPROVED",
                record.consentId(), record.state());
        }
        if (record.effectBindingEpoch() != currentEpoch(record.bindingKey())
            || record.eligibilityEpoch() != currentEligibilityEpoch(record.casterUuid(), record.beneficiaryUuid())
            || !tenConditionsCurrent(record)) {
            return new CastResult(Outcome.REJECTED, "STALE_CONSENT_OR_EPOCH",
                record.consentId(), record.state());
        }
        if (request.protection() != null
            && (record.protectionEpoch() != request.protection().protectionEpoch()
                || record.protectionEpoch() != currentProtectionEpoch(
                    record.worldId(), record.targetKind(), record.targetRef()))) {
            return new CastResult(Outcome.REJECTED, "DENIED_PROTECTION",
                record.consentId(), record.state());
        }
        if (record.skillAssignVersion() != request.expectedSkillAssignVersion()
            || record.resolvedSkillId() != request.expectedSkillId()
            || record.evolved() != request.serverEvolved()) {
            return new CastResult(Outcome.REJECTED, "STALE_SKILL_ASSIGNMENT",
                record.consentId(), record.state());
        }
        if (record.targetKind() != request.targetKind()
            || !record.targetRef().equals(request.targetRef())
            || !record.membershipSnapshotHash().equals(request.currentMembershipSnapshotHash())) {
            return new CastResult(Outcome.REJECTED, "STALE_CONSENT_OR_EPOCH",
                record.consentId(), record.state());
        }
        if (!request.sameParty()) {
            return new CastResult(Outcome.REJECTED, "DENIED_CONSENT_INVALID",
                record.consentId(), record.state());
        }
        LifeEligibilityEvaluator.Evaluation evaluation = LifeEligibilityEvaluator.evaluate(
            request.casterUuid(), target, request.combatProviders(), request.protection(),
            request.allowedWorlds(), request.casterWorldId(), true);
        if (!evaluation.allowed()) {
            return new CastResult(Outcome.REJECTED, evaluation.reasonCode(),
                record.consentId(), record.state());
        }
        if (record.continuous()) {
            long effectExpiresAt = Math.addExact(clock.effectiveNowMs(), record.effectDurationMs());
            record.setEffectExpiresAtMs(effectExpiresAt);
            record.transitionTo(ConsentState.ACTIVE_CONTINUOUS);
            queueStatus(record);
            return new CastResult(Outcome.CONFIRMED, "OK", record.consentId(), record.state());
        }
        record.transitionTo(ConsentState.CONSUMED);
        advanceEpochOnly(record.bindingKey());
        removeNonTerminal(record);
        queueStatus(record);
        return new CastResult(Outcome.CONFIRMED, "OK", record.consentId(), record.state());
    }

    private boolean tenConditionsCurrent(ConsentRecord record) {
        if (record.effectBindingEpoch() != currentEpoch(record.bindingKey())) {
            return false;
        }
        if (record.eligibilityEpoch() != currentEligibilityEpoch(
            record.casterUuid(), record.beneficiaryUuid())) {
            return false;
        }
        if (record.protectionEpoch() != currentProtectionEpoch(
            record.worldId(), record.targetKind(), record.targetRef())) {
            return false;
        }
        Long casterSession = sessionGenByPlayer.get(record.casterUuid());
        if (casterSession != null && casterSession.longValue() != record.casterSessionGen()) {
            return false;
        }
        Long beneficiarySession = sessionGenByPlayer.get(record.beneficiaryUuid());
        if (beneficiarySession != null && beneficiarySession.longValue() != record.beneficiarySessionGen()) {
            return false;
        }
        Long casterWorld = worldTransitionGenByPlayer.get(record.casterUuid());
        if (casterWorld != null && casterWorld.longValue() != record.casterWorldTransitionGen()) {
            return false;
        }
        Long beneficiaryWorld = worldTransitionGenByPlayer.get(record.beneficiaryUuid());
        return beneficiaryWorld == null
            || beneficiaryWorld.longValue() == record.beneficiaryWorldTransitionGen();
    }

    // ---------- expiry settlement ----------

    public synchronized boolean reconcileExpired(BindingKey key, long nowMs) {
        Objects.requireNonNull(key, "key");
        ConsentRecord record = nonTerminalByKey.get(key);
        if (record == null) {
            return false;
        }
        long effectiveNow = Math.max(nowMs, clock.maxAcceptedAtMs());
        return settleRecordExpiry(record, effectiveNow);
    }

    public synchronized boolean reconcileExpired(BindingKey key) {
        return reconcileExpired(key, clock.nowMs());
    }

    public synchronized int expireDue(long nowMs) {
        int settled = 0;
        for (BindingKey key : new ArrayList<>(nonTerminalByKey.keySet())) {
            if (reconcileExpired(key, nowMs)) {
                settled++;
            }
        }
        return settled;
    }

    private boolean reconcileExpiredInternal(BindingKey key, long nowMs) {
        return reconcileExpired(key, nowMs);
    }

    /** Settles one non-terminal record; returns true when an expiry transition happened (epoch +1 included). */
    private boolean settleRecordExpiry(ConsentRecord record, long effectiveNowMs) {
        if (!record.isNonTerminal()) {
            return false;
        }
        ConsentState state = record.state();
        if ((state == ConsentState.PENDING || state == ConsentState.APPROVED)
            && effectiveNowMs >= record.expiresAtMs()) {
            record.transitionTo(ConsentState.EXPIRED);
            advanceEpochOnly(record.bindingKey());
            removeNonTerminal(record);
            queueStatus(record);
            return true;
        }
        if (state == ConsentState.ACTIVE_CONTINUOUS && record.effectExpiresAtMs() > 0
            && effectiveNowMs >= record.effectExpiresAtMs()) {
            record.transitionTo(ConsentState.COMPLETED_EXPIRED);
            advanceEpochOnly(record.bindingKey());
            removeNonTerminal(record);
            queueStatus(record);
            return true;
        }
        return false;
    }

    // ---------- epoch-advance triggers 1-6 ----------

    public synchronized void onSessionGenChanged(UUID playerId) {
        advanceAndTerminateForPlayer(playerId);
    }

    public synchronized void onPartyChanged(UUID playerId) {
        advanceAndTerminateForPlayer(playerId);
    }

    public synchronized void onSkillAssignmentChanged(BindingKey key) {
        advanceAndTerminate(key);
    }

    public synchronized void onTargetChanged(BindingKey key) {
        advanceAndTerminate(key);
    }

    public synchronized long bumpEligibilityEpoch(UUID casterUuid, UUID beneficiaryUuid) {
        PairKey pair = new PairKey(casterUuid, beneficiaryUuid);
        long next = eligibilityByPair.getOrDefault(pair, 1L) + 1L;
        eligibilityByPair.put(pair, next);
        for (BindingKey key : keysForPair(pair)) {
            advanceAndTerminate(key);
        }
        return next;
    }

    public synchronized long bumpProtectionEpoch(UUID worldId, int targetKind, String targetRef) {
        ProtectionKey target = new ProtectionKey(worldId, targetKind, targetRef);
        long next = protectionByTarget.getOrDefault(target, 1L) + 1L;
        protectionByTarget.put(target, next);
        List<BindingKey> affected = new ArrayList<>();
        for (ConsentRecord record : nonTerminalByKey.values()) {
            if (record.worldId().equals(worldId) && record.targetKind() == targetKind
                && record.targetRef().equals(targetRef)) {
                affected.add(record.bindingKey());
            }
        }
        for (BindingKey key : affected) {
            advanceAndTerminate(key);
        }
        return next;
    }

    private List<BindingKey> keysForPair(PairKey pair) {
        Set<BindingKey> keys = new LinkedHashSet<>();
        for (BindingKey key : currentEpochByKey.keySet()) {
            if (key.casterUuid().equals(pair.casterUuid())
                && key.beneficiaryUuid().equals(pair.beneficiaryUuid())) {
                keys.add(key);
            }
        }
        for (BindingKey key : nonTerminalByKey.keySet()) {
            if (key.casterUuid().equals(pair.casterUuid())
                && key.beneficiaryUuid().equals(pair.beneficiaryUuid())) {
                keys.add(key);
            }
        }
        return new ArrayList<>(keys);
    }

    private void advanceAndTerminateForPlayer(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        List<BindingKey> affected = new ArrayList<>();
        for (BindingKey key : nonTerminalByKey.keySet()) {
            if (key.involves(playerId)) {
                affected.add(key);
            }
        }
        for (BindingKey key : affected) {
            advanceAndTerminate(key);
        }
    }

    /** Trigger transition: epoch +1 and terminalization of the bound record are one atomic step. */
    private void advanceAndTerminate(BindingKey key) {
        advanceEpochOnly(key);
        ConsentRecord record = nonTerminalByKey.get(key);
        if (record != null) {
            record.transitionTo(record.state().revokedTerminalState());
            removeNonTerminal(record);
            queueStatus(record);
        }
    }

    // ---------- N2 clock-independent safety termination ----------

    /**
     * Immediate irreversible stop: the in-memory force-stop mark and epoch advance
     * happen before any durable append is attempted, and a failing store can never
     * roll the stop back. No clock settlement is consulted. The durable append runs
     * outside the service lock, so store latency cannot block other consent
     * operations (N2); it still completes before this method returns.
     */
    public boolean safetyTerminate(BindingKey key, SafetyTrigger trigger, UUID playerUuid) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(trigger, "trigger");
        Objects.requireNonNull(playerUuid, "playerUuid");
        SafetyAppendSnapshot snapshot;
        synchronized (this) {
            ConsentRecord record = nonTerminalByKey.get(key);
            if (record == null) {
                forceStoppedByKey.putIfAbsent(key, new BlockedMark("", currentEpoch(key)));
                return false;
            }
            snapshot = safetyTerminateRecord(record, trigger, playerUuid);
        }
        appendSafetySnapshot(snapshot);
        return true;
    }

    public int safetyTerminateForPlayer(UUID playerId, SafetyTrigger trigger) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(trigger, "trigger");
        List<BindingKey> affected = new ArrayList<>();
        synchronized (this) {
            for (BindingKey key : nonTerminalByKey.keySet()) {
                if (key.involves(playerId)) {
                    affected.add(key);
                }
            }
        }
        int terminated = 0;
        for (BindingKey key : affected) {
            if (safetyTerminate(key, trigger, playerId)) {
                terminated++;
            }
        }
        return terminated;
    }

    /**
     * Lock-held half of safety termination: force-stop mark, state transition, epoch
     * advance and the durable-append snapshot only. Must be called under the lock.
     */
    private SafetyAppendSnapshot safetyTerminateRecord(ConsentRecord record, SafetyTrigger trigger,
                                                       UUID playerUuid) {
        BindingKey key = record.bindingKey();
        forceStoppedByKey.put(key, new BlockedMark(record.consentId(), record.effectBindingEpoch()));
        record.transitionTo(record.state().revokedTerminalState());
        advanceEpochOnly(key);
        removeNonTerminal(record);
        queueStatus(record);
        if (safetyStore == null) {
            return null;
        }
        return new SafetyAppendSnapshot(record.consentId(), playerUuid, key.canonicalString(),
            trigger, record.state().name(), record.effectBindingEpoch());
    }

    /** Lock-free half of safety termination: a slow or hanging store blocks no other consent operation. */
    private void appendSafetySnapshot(SafetyAppendSnapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        try {
            safetyStore.append(snapshot.consentId(), snapshot.playerUuid(), snapshot.bindingKey(),
                snapshot.trigger(), snapshot.terminatedState(), snapshot.revokedEffectBindingEpoch());
        } catch (RuntimeException e) {
            safetyStoreFailureCount.incrementAndGet();
        }
    }

    /** Restart initialisation: every consent becomes inactive and every known epoch advances. */
    public synchronized void restartInvalidateAll() {
        Set<BindingKey> keys = new LinkedHashSet<>();
        keys.addAll(currentEpochByKey.keySet());
        keys.addAll(nonTerminalByKey.keySet());
        for (ConsentRecord record : recordByConsentId.values()) {
            keys.add(record.bindingKey());
        }
        for (BindingKey key : keys) {
            ConsentRecord record = nonTerminalByKey.get(key);
            if (record != null) {
                forceStoppedByKey.put(key, new BlockedMark(record.consentId(), record.effectBindingEpoch()));
                record.transitionTo(record.state().revokedTerminalState());
                removeNonTerminal(record);
                queueStatus(record);
            }
            advanceEpochOnly(key);
        }
    }

    // ---------- read-only resync (FLK1 0x0A) ----------

    /**
     * Returns current-snapshot events only. Past journaled outcomes stay replayable
     * through the response/cast handlers and are never re-issued here: no state,
     * epoch, or journal mutation happens in this method.
     */
    public synchronized SyncResult handleSyncStateRequest(SyncStateRequest request) {
        Objects.requireNonNull(request, "request");
        Long currentSession = sessionGenByPlayer.get(request.callerUuid());
        if (currentSession == null || currentSession.longValue() != request.sessionGen()) {
            return new SyncResult(false, "STALE_SESSION_GEN", List.of(), List.of());
        }
        Long currentWorld = worldTransitionGenByPlayer.get(request.callerUuid());
        if (currentWorld == null || currentWorld.longValue() != request.worldTransitionGen()) {
            return new SyncResult(false, "STALE_WORLD_TRANSITION_GEN", List.of(), List.of());
        }
        if (request.syncScope() == 2) {
            return new SyncResult(true, "OK", List.of(), List.of());
        }
        List<ConsentRecord> active = new ArrayList<>();
        for (ConsentRecord record : nonTerminalByKey.values()) {
            if (record.bindingKey().involves(request.callerUuid())) {
                active.add(record);
            }
        }
        List<ConsentStatusEvent> events = new ArrayList<>(active.size());
        for (ConsentRecord record : active) {
            events.add(ConsentStatusEvent.of(record));
        }
        return new SyncResult(true, "OK", active, events);
    }

    // ---------- internal helpers ----------

    private long currentEpoch(BindingKey key) {
        return currentEpochByKey.getOrDefault(key, 1L);
    }

    private long advanceEpochOnly(BindingKey key) {
        long next = currentEpoch(key) + 1L;
        currentEpochByKey.put(key, next);
        return next;
    }

    private void removeNonTerminal(ConsentRecord record) {
        nonTerminalByKey.remove(record.bindingKey(), record);
    }

    private void queueStatus(ConsentRecord record) {
        pendingStatusEvents.add(ConsentStatusEvent.of(record));
    }
}
