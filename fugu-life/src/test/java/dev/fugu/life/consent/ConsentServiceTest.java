package dev.fugu.life.consent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.combat.CombatModeQuerySpi;
import dev.fugu.life.skill.FixedLifeClock;
import dev.fugu.life.skill.ProtectionQueryResult;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteConfig;

/** Full-matrix tests for spec 3.6.5 against the isolated in-memory consent service. */
class ConsentServiceTest {

    @TempDir
    Path tempDir;

    private static final UUID CASTER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID WORLD = UUID.fromString("00000000-0000-4000-8000-000000000010");
    private static final UUID PARTY = UUID.fromString("00000000-0000-4000-8000-000000000020");

    private static UUID benef(int n) {
        return UUID.fromString(String.format("00000000-0000-4000-8000-%012d", n));
    }

    private static CombatModeQuerySpi provider(String id) {
        return new CombatModeQuerySpi() {
            @Override public String providerId() { return id; }
            @Override public boolean isInCombatMode(UUID playerId) { return false; }
            @Override public boolean isInRestrictedEncounter(UUID playerId) { return false; }
            @Override public long providerGeneration() { return 1L; }
        };
    }

    private static List<CombatModeQuerySpi> healthyProviders() {
        return List.of(provider("COMBAT"), provider("RPG"), provider("RAID"));
    }

    private static CombatModeQuerySpi combatProvider() {
        return new CombatModeQuerySpi() {
            @Override public String providerId() { return "COMBAT"; }
            @Override public boolean isInCombatMode(UUID playerId) { return CASTER.equals(playerId); }
            @Override public boolean isInRestrictedEncounter(UUID playerId) { return false; }
            @Override public long providerGeneration() { return 1L; }
        };
    }

    private static List<CombatModeQuerySpi> combatProviders() {
        return List.of(combatProvider(), provider("RPG"), provider("RAID"));
    }

    private static CastSkillRequest selfCastRequest(String requestId,
                                                    List<CombatModeQuerySpi> providers,
                                                    ProtectionQueryResult protection,
                                                    Set<UUID> allowedWorlds) {
        return new CastSkillRequest(CASTER, requestId, null, false, null, 0L, 0L,
            0, 1, 0, 7L, 1L, 0L, false, 1, "item:1", "0".repeat(64), true,
            providers, protection, allowedWorlds, WORLD);
    }

    private static ConsentIssueRequest issueRequestWith(String consentId, UUID beneficiary,
                                                        int slot, int resolvedSkillId, String targetRef) {
        return new ConsentIssueRequest(new BindingKey(CASTER, beneficiary, 0, slot), consentId,
            1L, 1L, 1L, 1L, resolvedSkillId, false, 7L, 1, targetRef, WORLD,
            partyFor(beneficiary), 30_000L, false, 0L);
    }

    private static void createSafetySchema(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE life_consent_safety_revocations("
                + "consent_id TEXT NOT NULL PRIMARY KEY CHECK(length(consent_id) BETWEEN 1 AND 64), "
                + "revocation_seq INTEGER NOT NULL UNIQUE CHECK(typeof(revocation_seq)='integer' AND revocation_seq>=1), "
                + "player_uuid TEXT NOT NULL CHECK(length(player_uuid)=36 AND substr(player_uuid,9,1)='-' AND substr(player_uuid,14,1)='-' AND substr(player_uuid,19,1)='-' AND substr(player_uuid,24,1)='-' AND replace(player_uuid,'-','') NOT GLOB '*[^0-9a-f]*' AND length(replace(player_uuid,'-',''))=32), "
                + "binding_key TEXT NOT NULL CHECK(length(binding_key)>0), "
                + "trigger_kind TEXT NOT NULL CHECK(trigger_kind IN ('USER_REVOKE','PARTY_LEAVE','DISCONNECT','DEATH','WORLD_CHANGE','PROTECTION_CHANGE','PROVIDER_UNHEALTHY')), "
                + "terminated_state TEXT NOT NULL CHECK(terminated_state IN ('REVOKED','REVOKED_STOPPED')), "
                + "revoked_effect_binding_epoch INTEGER NOT NULL CHECK(typeof(revoked_effect_binding_epoch)='integer' AND revoked_effect_binding_epoch>=1))");
            st.execute("CREATE TABLE life_audit_log("
                + "audit_id INTEGER PRIMARY KEY AUTOINCREMENT, "
                + "recorded_at_ms INTEGER NOT NULL CHECK(typeof(recorded_at_ms)='integer' AND recorded_at_ms>=0), "
                + "category TEXT NOT NULL CHECK(category IN ('S2_EXPIRED_OBSERVED','S2_DB_ERROR','S2_QUERY_UNAVAILABLE','S2_QUARANTINE_BRANCH_1A','S2_QUARANTINE_BRANCH_1B_FENCE_MISSING','S2_QUARANTINE_BRANCH_2_COMMITTED_CONFLICT','S2_QUARANTINE_BRANCH_3_PROOF_CONFLICT','S3_REQUEST_ID_CONFLICT','S4_PARENT_QUARANTINE','S6_CORRUPT_QUEST_SET_QUARANTINED','CLOCK_REGRESSION_DETECTED','CONSENT_SAFETY_REVOKED')), "
                + "business_or_entity_id TEXT NOT NULL CHECK(length(business_or_entity_id)>0), "
                + "player_uuid TEXT NULL CHECK(player_uuid IS NULL OR (length(player_uuid)=36 AND substr(player_uuid,9,1)='-' AND substr(player_uuid,14,1)='-' AND substr(player_uuid,19,1)='-' AND substr(player_uuid,24,1)='-' AND replace(player_uuid,'-','') NOT GLOB '*[^0-9a-f]*' AND length(replace(player_uuid,'-',''))=32)), "
                + "reason_code TEXT NOT NULL CHECK(length(reason_code)>0), "
                + "detail_json TEXT NOT NULL CHECK(length(detail_json)>0))");
        }
    }

    private static long queryLong(Connection conn, String sql) throws SQLException {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : Long.MIN_VALUE;
        }
    }

    private static String queryString(Connection conn, String sql) throws SQLException {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private static final class FailingStore implements SafetyRevocationStore {
        @Override
        public SafetyRevocation append(String consentId, UUID playerUuid, String bindingKey,
                                       SafetyTrigger triggerKind, String terminatedState,
                                       long revokedEffectBindingEpoch) {
            throw new IllegalStateException("store unavailable");
        }

        @Override
        public List<SafetyRevocation> all() {
            return List.of();
        }
    }

    private static PartyMembershipSnapshot partyFor(UUID beneficiary) {
        return new PartyMembershipSnapshot(PARTY, 1_000L, List.of(CASTER, beneficiary), 1L, 1L, 1L);
    }

    private static ConsentIssueRequest issueRequest(String consentId, UUID beneficiary,
                                                    boolean continuous, long effectDurationMs) {
        return new ConsentIssueRequest(new BindingKey(CASTER, beneficiary, 0, 1), consentId,
            1L, 1L, 1L, 1L, 0, false, 7L, 1, "item:1", WORLD,
            partyFor(beneficiary), 30_000L, continuous, effectDurationMs);
    }

    private static ConsentResponseRequest response(UUID caller, String requestId,
                                                   ConsentRecord record, ConsentDecision decision) {
        return new ConsentResponseRequest(caller, requestId, record.consentId(),
            record.consentGen(), record.effectBindingEpoch(), decision);
    }

    private static CastSkillRequest castRequest(ConsentRecord record, String requestId) {
        return castRequest(record, requestId, healthyProviders(),
            ProtectionQueryResult.allowed(record.protectionEpoch()), record.skillAssignVersion());
    }

    private static CastSkillRequest castRequest(ConsentRecord record, String requestId,
                                                List<CombatModeQuerySpi> providers,
                                                ProtectionQueryResult protection,
                                                long expectedAssignVersion) {
        return new CastSkillRequest(record.casterUuid(), requestId, record.beneficiaryUuid(), true,
            record.consentId(), record.consentGen(), record.effectBindingEpoch(),
            record.jobId(), record.slot(), record.resolvedSkillId(), expectedAssignVersion,
            record.casterWorldTransitionGen(), record.beneficiaryWorldTransitionGen(),
            record.evolved(), record.targetKind(), record.targetRef(),
            record.membershipSnapshotHash(), true, providers, protection, Set.of(WORLD), WORLD);
    }

    private static ConsentRecord issue(ConsentService service, String consentId, UUID beneficiary) {
        ConsentService.IssueResult result = service.issueConsent(
            issueRequest(consentId, beneficiary, false, 0L));
        assertEquals(ConsentService.Outcome.CONFIRMED, result.outcome(), result.reasonCode());
        return result.record();
    }

    private static ConsentRecord issueContinuous(ConsentService service, String consentId,
                                                 UUID beneficiary, long durationMs) {
        ConsentService.IssueResult result = service.issueConsent(
            issueRequest(consentId, beneficiary, true, durationMs));
        assertEquals(ConsentService.Outcome.CONFIRMED, result.outcome(), result.reasonCode());
        return result.record();
    }

    private static void approve(ConsentService service, ConsentRecord record, String requestId) {
        ConsentService.ResponseResult result = service.handleConsentResponse(
            response(record.beneficiaryUuid(), requestId, record, ConsentDecision.APPROVE));
        assertEquals(ConsentService.Outcome.CONFIRMED, result.outcome(), result.reasonCode());
        assertEquals(ConsentState.APPROVED, record.state());
    }

    // ---------- issuance ----------

    @Test
    void issuanceBindsAllTenConditionsAndEmitsPendingStatus() {
        FixedLifeClock clock = new FixedLifeClock(10_000L);
        ConsentService service = new ConsentService(clock, new SafetyRevocationStore.InMemory());
        ConsentRecord record = issue(service, "c1", benef(2));

        assertEquals(1L, record.consentGen());
        assertEquals(1L, record.effectBindingEpoch());
        assertEquals(40_000L, record.expiresAtMs());
        assertEquals(0L, record.effectExpiresAtMs());
        assertEquals(1L, record.eligibilityEpoch());
        assertEquals(1L, record.protectionEpoch());
        assertEquals(partyFor(benef(2)).membershipSnapshotHash(), record.membershipSnapshotHash());
        assertEquals(7L, record.skillAssignVersion());
        assertEquals(ConsentState.PENDING, record.state());

        List<ConsentStatusEvent> events = service.drainConsentStatusEvents();
        assertEquals(1, events.size());
        assertEquals(1, events.get(0).consentState());
        assertEquals(CASTER, events.get(0).casterUuid());
        assertTrue(events.get(0).consentId().equals("c1"));
    }

    @Test
    void membershipHashIsOrderIndependentCanonicalHex() {
        UUID other = benef(9);
        PartyMembershipSnapshot a = new PartyMembershipSnapshot(PARTY, 5L,
            List.of(benef(2), CASTER, other), 3L, 2L, 4L);
        PartyMembershipSnapshot b = new PartyMembershipSnapshot(PARTY, 5L,
            List.of(other, CASTER, benef(2)), 3L, 2L, 4L);
        assertEquals(a.membershipSnapshotHash(), b.membershipSnapshotHash());
        assertTrue(a.membershipSnapshotHash().matches("[0-9a-f]{64}"));
    }

    @Test
    void registerPlayerSessionRejectsGenerationDowngrade() {
        ConsentService service = new ConsentService(new FixedLifeClock(10_000L),
            new SafetyRevocationStore.InMemory());
        service.registerPlayerSession(CASTER, 5L, 7L);
        assertThrows(IllegalArgumentException.class,
            () -> service.registerPlayerSession(CASTER, 4L, 7L));
        assertThrows(IllegalArgumentException.class,
            () -> service.registerPlayerSession(CASTER, 5L, 6L));
        service.registerPlayerSession(CASTER, 5L, 7L); // equal re-registration is idempotent
        service.registerPlayerSession(CASTER, 6L, 8L); // strict advance is allowed
        assertThrows(IllegalArgumentException.class,
            () -> service.registerPlayerSession(CASTER, 6L, 7L));
    }

    @Test
    void issueConsentRejectsDowngradedSessionGenerations() {
        ConsentService service = new ConsentService(new FixedLifeClock(10_000L),
            new SafetyRevocationStore.InMemory());
        service.registerPlayerSession(CASTER, 2L, 2L);
        ConsentService.IssueResult downgraded =
            service.issueConsent(issueRequest("c-down", benef(2), false, 0L));
        assertEquals(ConsentService.Outcome.REJECTED, downgraded.outcome());
        assertEquals("STALE_SESSION_GEN", downgraded.reasonCode());
        assertTrue(service.activeFor(new BindingKey(CASTER, benef(2), 0, 1)).isEmpty());
        // The current (higher) registration was not overwritten by the rejected issue.
        assertThrows(IllegalArgumentException.class,
            () -> service.registerPlayerSession(CASTER, 1L, 2L));
    }

    @Test
    void issueRequestEnforcesSlotResolvedSkillCorrespondence() {
        // Slot 1 binds jobId*2, slot 2 binds jobId*2+1 (spec 3.6.2 / 3.5 table).
        assertThrows(IllegalArgumentException.class,
            () -> issueRequestWith("c1", benef(2), 1, 1, "item:1"));
        assertThrows(IllegalArgumentException.class,
            () -> issueRequestWith("c1", benef(2), 2, 0, "item:1"));
        assertThrows(IllegalArgumentException.class,
            () -> issueRequestWith("c1", benef(2), 1, 2, "item:1"));
        issueRequestWith("c1", benef(2), 1, 0, "item:1");
        issueRequestWith("c1", benef(2), 2, 1, "item:1");
    }

    @Test
    void issueRequestEnforcesUtf8ByteLengthsForConsentIdAndTargetRef() {
        // 22 chars but 66 UTF-8 bytes exceeds the 64-byte consentId limit.
        assertThrows(IllegalArgumentException.class,
            () -> issueRequestWith("\u3042".repeat(22), benef(2), 1, 0, "item:1"));
        issueRequestWith("\u3042".repeat(21), benef(2), 1, 0, "item:1"); // 63 bytes
        // 43 chars but 129 UTF-8 bytes exceeds the 128-byte targetRef limit.
        assertThrows(IllegalArgumentException.class,
            () -> issueRequestWith("c1", benef(2), 1, 0, "\u3042".repeat(43)));
        issueRequestWith("c1", benef(2), 1, 0, "\u3042".repeat(42)); // 126 bytes
        assertThrows(IllegalArgumentException.class,
            () -> issueRequestWith("c1", benef(2), 1, 0, "a\u0000b"));
    }

    @Test
    void singleNonTerminalInvariantBlocksSecondIssuanceUntilEntrySettlement() {
        FixedLifeClock clock = new FixedLifeClock(10_000L);
        ConsentService service = new ConsentService(clock, new SafetyRevocationStore.InMemory());
        ConsentRecord first = issue(service, "c1", benef(2));

        ConsentService.IssueResult blocked = service.issueConsent(issueRequest("c2", benef(2), false, 0L));
        assertEquals(ConsentService.Outcome.REJECTED, blocked.outcome());
        assertEquals("CONSENT_ALREADY_ACTIVE_OR_PENDING", blocked.reasonCode());
        assertEquals(1L, service.currentEffectBindingEpoch(first.bindingKey()));

        clock.advanceTo(40_000L);
        ConsentService.IssueResult reissued = service.issueConsent(issueRequest("c2", benef(2), false, 0L));
        assertEquals(ConsentService.Outcome.CONFIRMED, reissued.outcome(), reissued.reasonCode());
        assertEquals(ConsentState.EXPIRED, first.state());
        assertEquals(2L, reissued.record().consentGen());
        assertEquals(2L, reissued.record().effectBindingEpoch());
    }

    // ---------- response happy paths and terminal table ----------

    @Test
    void approveHappyPathThenSeparateRequestIdDuplicateIsNotPending() {
        ConsentService service = new ConsentService(new FixedLifeClock(10_000L),
            new SafetyRevocationStore.InMemory());
        ConsentRecord record = issue(service, "c1", benef(2));
        approve(service, record, "req-approve");

        ConsentService.ResponseResult duplicate = service.handleConsentResponse(
            response(record.beneficiaryUuid(), "req-approve-2", record, ConsentDecision.APPROVE));
        assertEquals(ConsentService.Outcome.REJECTED, duplicate.outcome());
        assertEquals("CONSENT_NOT_PENDING", duplicate.reasonCode());
        assertEquals(ConsentState.APPROVED, record.state());
        assertEquals(1L, service.currentEffectBindingEpoch(record.bindingKey()));
    }

    @Test
    void denyAdvancesEpochAndDuplicateDenyIsAlreadyTerminal() {
        ConsentService service = new ConsentService(new FixedLifeClock(10_000L),
            new SafetyRevocationStore.InMemory());
        ConsentRecord record = issue(service, "c1", benef(2));

        ConsentService.ResponseResult denied = service.handleConsentResponse(
            response(record.beneficiaryUuid(), "req-deny", record, ConsentDecision.DENY));
        assertEquals(ConsentService.Outcome.CONFIRMED, denied.outcome());
        assertEquals("CONSENT_DENIED", denied.reasonCode());
        assertEquals(ConsentState.DENIED, record.state());
        assertEquals(2L, service.currentEffectBindingEpoch(record.bindingKey()));

        ConsentService.ResponseResult duplicate = service.handleConsentResponse(
            response(record.beneficiaryUuid(), "req-deny-2", record, ConsentDecision.DENY));
        assertEquals(ConsentService.Outcome.CONFIRMED, duplicate.outcome());
        assertEquals("CONSENT_ALREADY_TERMINAL", duplicate.reasonCode());
        assertEquals(2L, service.currentEffectBindingEpoch(record.bindingKey()));
    }

    @Test
    void denyOnApprovedIsNotPendingAndRevokeOnApprovedWorks() {
        ConsentService service = new ConsentService(new FixedLifeClock(10_000L),
            new SafetyRevocationStore.InMemory());
        ConsentRecord record = issue(service, "c1", benef(2));
        approve(service, record, "req-approve");

        ConsentService.ResponseResult denied = service.handleConsentResponse(
            response(record.beneficiaryUuid(), "req-deny", record, ConsentDecision.DENY));
        assertEquals(ConsentService.Outcome.REJECTED, denied.outcome());
        assertEquals("CONSENT_NOT_PENDING", denied.reasonCode());
        assertEquals(ConsentState.APPROVED, record.state());

        ConsentService.ResponseResult revoked = service.handleConsentResponse(
            response(record.beneficiaryUuid(), "req-revoke", record, ConsentDecision.REVOKE));
        assertEquals("CONSENT_REVOKED", revoked.reasonCode());
        assertEquals(ConsentState.REVOKED, record.state());
        assertEquals(2L, service.currentEffectBindingEpoch(record.bindingKey()));
    }

    @Test
    void unauthorizedSendersAndStaleTriplesAreRejectedWithoutStateChange() {
        ConsentService service = new ConsentService(new FixedLifeClock(10_000L),
            new SafetyRevocationStore.InMemory());
        ConsentRecord record = issue(service, "c1", benef(2));

        ConsentService.ResponseResult casterApprove = service.handleConsentResponse(
            response(CASTER, "req-caster", record, ConsentDecision.APPROVE));
        assertEquals("CONSENT_UNAUTHORIZED_SENDER", casterApprove.reasonCode());

        ConsentService.ResponseResult thirdRevoke = service.handleConsentResponse(
            response(benef(77), "req-third", record, ConsentDecision.REVOKE));
        assertEquals("CONSENT_UNAUTHORIZED_SENDER", thirdRevoke.reasonCode());

        ConsentService.ResponseResult staleGen = service.handleConsentResponse(
            new ConsentResponseRequest(record.beneficiaryUuid(), "req-stale-gen", "c1",
                record.consentGen() + 1, record.effectBindingEpoch(), ConsentDecision.APPROVE));
        assertEquals("STALE_CONSENT_OR_EPOCH", staleGen.reasonCode());

        ConsentService.ResponseResult staleEpoch = service.handleConsentResponse(
            new ConsentResponseRequest(record.beneficiaryUuid(), "req-stale-epoch", "c1",
                record.consentGen(), record.effectBindingEpoch() + 5, ConsentDecision.DENY));
        assertEquals("STALE_CONSENT_OR_EPOCH", staleEpoch.reasonCode());

        ConsentService.ResponseResult unknown = service.handleConsentResponse(
            new ConsentResponseRequest(record.beneficiaryUuid(), "req-unknown", "missing",
                1L, 1L, ConsentDecision.APPROVE));
        assertEquals("STALE_CONSENT_OR_EPOCH", unknown.reasonCode());

        assertEquals(ConsentState.PENDING, record.state());
        assertEquals(1L, service.currentEffectBindingEpoch(record.bindingKey()));
    }

    // ---------- expiry settlement ----------

    @Test
    void approveAtExactExpiryBoundaryExpiresPendingWithEpochAdvance() {
        FixedLifeClock clock = new FixedLifeClock(10_000L);
        ConsentService service = new ConsentService(clock, new SafetyRevocationStore.InMemory());
        ConsentRecord record = issue(service, "c1", benef(2));
        clock.advanceTo(40_000L);

        ConsentService.ResponseResult result = service.handleConsentResponse(
            response(record.beneficiaryUuid(), "req-late", record, ConsentDecision.APPROVE));
        assertEquals(ConsentService.Outcome.REJECTED, result.outcome());
        assertEquals("CONSENT_EXPIRED", result.reasonCode());
        assertEquals(ConsentState.EXPIRED, record.state());
        assertEquals(2L, service.currentEffectBindingEpoch(record.bindingKey()));
    }

    @Test
    void approvedToExpiredOnCastAndDenyAfterExpiryIsAlreadyTerminal() {
        FixedLifeClock clock = new FixedLifeClock(10_000L);
        ConsentService service = new ConsentService(clock, new SafetyRevocationStore.InMemory());
        ConsentRecord record = issue(service, "c1", benef(2));
        approve(service, record, "req-approve");
        clock.advanceTo(45_000L);

        ConsentService.CastResult cast = service.castSkill(castRequest(record, "cast-1"));
        assertEquals(ConsentService.Outcome.REJECTED, cast.outcome());
        assertEquals("CONSENT_EXPIRED", cast.reasonCode());
        assertEquals(ConsentState.EXPIRED, record.state());
        assertEquals(2L, service.currentEffectBindingEpoch(record.bindingKey()));

        ConsentService.ResponseResult deny = service.handleConsentResponse(
            response(record.beneficiaryUuid(), "req-deny-late", record, ConsentDecision.DENY));
        assertEquals("CONSENT_ALREADY_TERMINAL", deny.reasonCode());
        assertEquals(2L, service.currentEffectBindingEpoch(record.bindingKey()));
    }

    @Test
    void expireDueSweepsAllNonTerminalConsents() {
        FixedLifeClock clock = new FixedLifeClock(10_000L);
        ConsentService service = new ConsentService(clock, new SafetyRevocationStore.InMemory());
        ConsentRecord a = issue(service, "ca", benef(2));
        ConsentRecord b = issue(service, "cb", benef(3));
        clock.advanceTo(40_000L);
        assertEquals(2, service.expireDue(40_000L));
        assertEquals(ConsentState.EXPIRED, a.state());
        assertEquals(ConsentState.EXPIRED, b.state());
        assertEquals(0, service.expireDue(999_000L));
    }

    // ---------- journal idempotency, conflict, clock gate ----------

    @Test
    void sameRequestIdReplayReturnsPriorOutcomeWithoutTouchingState() {
        FixedLifeClock clock = new FixedLifeClock(10_000L);
        ConsentService service = new ConsentService(clock, new SafetyRevocationStore.InMemory());
        ConsentRecord record = issue(service, "c1", benef(2));
        ConsentResponseRequest approveRequest =
            response(record.beneficiaryUuid(), "req-a", record, ConsentDecision.APPROVE);
        assertEquals(ConsentService.Outcome.CONFIRMED,
            service.handleConsentResponse(approveRequest).outcome());
        service.handleConsentResponse(
            response(record.beneficiaryUuid(), "req-b", record, ConsentDecision.REVOKE));
        assertEquals(ConsentState.REVOKED, record.state());
        assertEquals(2L, service.currentEffectBindingEpoch(record.bindingKey()));

        ConsentService.ResponseResult replay = service.handleConsentResponse(approveRequest);
        assertEquals(ConsentService.Outcome.CONFIRMED, replay.outcome());
        assertEquals("CONSENT_APPROVED", replay.reasonCode());
        assertEquals(ConsentState.REVOKED, record.state());
        assertEquals(2L, service.currentEffectBindingEpoch(record.bindingKey()));

        ConsentService.SyncResult sync = service.handleSyncStateRequest(
            new SyncStateRequest(CASTER, 1L, 1L, 3));
        assertTrue(sync.accepted());
        assertTrue(sync.activeConsents().isEmpty(), "past replay must not reappear as a live consent");
    }

    @Test
    void sameRequestIdWithDifferentFingerprintConflicts() {
        ConsentService service = new ConsentService(new FixedLifeClock(10_000L),
            new SafetyRevocationStore.InMemory());
        ConsentRecord record = issue(service, "c1", benef(2));
        approve(service, record, "req-x");

        ConsentService.ResponseResult conflict = service.handleConsentResponse(
            response(record.beneficiaryUuid(), "req-x", record, ConsentDecision.DENY));
        assertEquals(ConsentService.Outcome.REJECTED, conflict.outcome());
        assertEquals("REQUEST_ID_CONFLICT", conflict.reasonCode());
        assertEquals(ConsentState.APPROVED, record.state());
    }

    @Test
    void clockGateBlocksApproveDenyNonJournaledAndExemptsRevoke() {
        FixedLifeClock clock = new FixedLifeClock(10_000L);
        ConsentService service = new ConsentService(clock, new SafetyRevocationStore.InMemory());
        ConsentRecord first = issue(service, "c1", benef(2));
        clock.setRegressionBlocked(true);

        ConsentService.ResponseResult blockedApprove = service.handleConsentResponse(
            response(first.beneficiaryUuid(), "req-shared", first, ConsentDecision.APPROVE));
        assertEquals("CLOCK_REGRESSION_BLOCKED", blockedApprove.reasonCode());
        assertEquals(ConsentState.PENDING, first.state());
        ConsentService.ResponseResult blockedDeny = service.handleConsentResponse(
            response(first.beneficiaryUuid(), "req-deny-blocked", first, ConsentDecision.DENY));
        assertEquals("CLOCK_REGRESSION_BLOCKED", blockedDeny.reasonCode());
        assertEquals(ConsentState.PENDING, first.state());
        assertTrue(service.journal().find(ConsentService.JOURNAL_KIND_RESPONSE,
            first.beneficiaryUuid(), "req-shared").isEmpty());
        assertTrue(service.journal().find(ConsentService.JOURNAL_KIND_RESPONSE,
            first.beneficiaryUuid(), "req-deny-blocked").isEmpty());

        ConsentService.ResponseResult revoked = service.handleConsentResponse(
            response(first.beneficiaryUuid(), "req-revoke", first, ConsentDecision.REVOKE));
        assertEquals(ConsentService.Outcome.CONFIRMED, revoked.outcome());
        assertEquals("CONSENT_REVOKED", revoked.reasonCode());

        clock.setRegressionBlocked(false);
        ConsentRecord second = issue(service, "c2", benef(2));
        ConsentService.ResponseResult approved = service.handleConsentResponse(
            response(second.beneficiaryUuid(), "req-shared", second, ConsentDecision.APPROVE));
        assertEquals(ConsentService.Outcome.CONFIRMED, approved.outcome());
        assertEquals(ConsentState.APPROVED, second.state());
    }

    @Test
    void journaledReplayIsAllowedDuringClockRegression() {
        FixedLifeClock clock = new FixedLifeClock(10_000L);
        ConsentService service = new ConsentService(clock, new SafetyRevocationStore.InMemory());
        ConsentRecord record = issue(service, "c1", benef(2));
        ConsentResponseRequest approveRequest =
            response(record.beneficiaryUuid(), "req-a", record, ConsentDecision.APPROVE);
        service.handleConsentResponse(approveRequest);
        clock.setRegressionBlocked(true);
        ConsentService.ResponseResult replay = service.handleConsentResponse(approveRequest);
        assertEquals(ConsentService.Outcome.CONFIRMED, replay.outcome());
        assertEquals("CONSENT_APPROVED", replay.reasonCode());
        assertEquals(ConsentState.APPROVED, record.state());
    }

    @Test
    void fingerprintsAreCanonicalAndDecisionSensitive() {
        String base = ConsentService.consentResponseFingerprint(CASTER, "c1", 1L, 2L, ConsentDecision.APPROVE);
        assertEquals(base, ConsentService.consentResponseFingerprint(CASTER, "c1", 1L, 2L, ConsentDecision.APPROVE));
        assertFalse(base.equals(ConsentService.consentResponseFingerprint(
            CASTER, "c1", 1L, 2L, ConsentDecision.DENY)));
        assertFalse(base.equals(ConsentService.consentResponseFingerprint(
            CASTER, "c1", 1L, 3L, ConsentDecision.APPROVE)));
        String castA = ConsentService.castSkillFingerprint(CASTER, 0, 1, 0, 7L, true,
            benef(2).toString(), true, "c1", 1L, 1L);
        String castB = ConsentService.castSkillFingerprint(CASTER, 0, 1, 0, 8L, true,
            benef(2).toString(), true, "c1", 1L, 1L);
        assertFalse(castA.equals(castB));
    }

    // ---------- cast CAS ----------

    @Test
    void castConsumesSingleShotAndReplayNeverDoubleConsumes() {
        ConsentService service = new ConsentService(new FixedLifeClock(10_000L),
            new SafetyRevocationStore.InMemory());
        ConsentRecord record = issue(service, "c1", benef(2));
        approve(service, record, "req-approve");
        service.drainConsentStatusEvents();

        CastSkillRequest castRequest = castRequest(record, "cast-1");
        ConsentService.CastResult cast = service.castSkill(castRequest);
        assertEquals(ConsentService.Outcome.CONFIRMED, cast.outcome(), cast.reasonCode());
        assertEquals(ConsentState.CONSUMED, record.state());
        assertEquals(2L, service.currentEffectBindingEpoch(record.bindingKey()));

        ConsentService.CastResult replay = service.castSkill(castRequest);
        assertEquals(ConsentService.Outcome.CONFIRMED, replay.outcome());
        assertEquals(ConsentState.CONSUMED, record.state());
        assertEquals(2L, service.currentEffectBindingEpoch(record.bindingKey()));

        ConsentService.CastResult second = service.castSkill(castRequest(record, "cast-2"));
        assertEquals(ConsentService.Outcome.REJECTED, second.outcome());
        assertEquals("CONSENT_NOT_APPROVED", second.reasonCode());
    }

    @Test
    void revokeOnConsumedNeverRollsBack() {
        ConsentService service = new ConsentService(new FixedLifeClock(10_000L),
            new SafetyRevocationStore.InMemory());
        ConsentRecord record = issue(service, "c1", benef(2));
        approve(service, record, "req-approve");
        service.castSkill(castRequest(record, "cast-1"));
        long epochAfterConsume = service.currentEffectBindingEpoch(record.bindingKey());

        ConsentService.ResponseResult revoke = service.handleConsentResponse(
            response(record.beneficiaryUuid(), "req-revoke-late", record, ConsentDecision.REVOKE));
        assertEquals(ConsentService.Outcome.REJECTED, revoke.outcome());
        assertEquals("CONSENT_ALREADY_CONSUMED", revoke.reasonCode());
        assertEquals(ConsentState.CONSUMED, record.state());
        assertEquals(epochAfterConsume, service.currentEffectBindingEpoch(record.bindingKey()));
    }

    @Test
    void continuousCastActivatesThenNaturallyCompletes() {
        FixedLifeClock clock = new FixedLifeClock(10_000L);
        ConsentService service = new ConsentService(clock, new SafetyRevocationStore.InMemory());
        ConsentRecord record = issueContinuous(service, "c1", benef(2), 60_000L);
        approve(service, record, "req-approve");

        ConsentService.CastResult cast = service.castSkill(castRequest(record, "cast-1"));
        assertEquals(ConsentService.Outcome.CONFIRMED, cast.outcome(), cast.reasonCode());
        assertEquals(ConsentState.ACTIVE_CONTINUOUS, record.state());
        assertEquals(70_000L, record.effectExpiresAtMs());
        assertEquals(1L, service.currentEffectBindingEpoch(record.bindingKey()));

        clock.advanceTo(70_000L);
        assertEquals(1, service.expireDue(70_000L));
        assertEquals(ConsentState.COMPLETED_EXPIRED, record.state());
        assertEquals(2L, service.currentEffectBindingEpoch(record.bindingKey()));
    }

    @Test
    void revokeActiveContinuousStopsEffectAndWritesSafetyRow() {
        SafetyRevocationStore.InMemory store = new SafetyRevocationStore.InMemory();
        ConsentService service = new ConsentService(new FixedLifeClock(10_000L), store);
        ConsentRecord record = issueContinuous(service, "c1", benef(2), 60_000L);
        approve(service, record, "req-approve");
        service.castSkill(castRequest(record, "cast-1"));

        ConsentService.ResponseResult revoke = service.handleConsentResponse(
            response(CASTER, "req-revoke", record, ConsentDecision.REVOKE));
        assertEquals("CONSENT_REVOKED_STOPPED", revoke.reasonCode());
        assertEquals(ConsentState.REVOKED_STOPPED, record.state());
        assertEquals(1, store.all().size());
        assertEquals(SafetyTrigger.USER_REVOKE, store.all().get(0).triggerKind());
        assertEquals("REVOKED_STOPPED", store.all().get(0).terminatedState());
        assertEquals(1L, store.all().get(0).revocationSeq());
        assertEquals(1L, store.all().get(0).revokedEffectBindingEpoch());
    }

    @Test
    void castRejectsStaleSkillCombatAndProtectionWithoutStateChange() {
        ConsentService service = new ConsentService(new FixedLifeClock(10_000L),
            new SafetyRevocationStore.InMemory());
        ConsentRecord record = issue(service, "c1", benef(2));
        approve(service, record, "req-approve");

        ConsentService.CastResult staleAssign = service.castSkill(
            castRequest(record, "cast-stale", healthyProviders(),
                ProtectionQueryResult.allowed(1L), record.skillAssignVersion() + 1));
        assertEquals("STALE_SKILL_ASSIGNMENT", staleAssign.reasonCode());

        ConsentService.CastResult combatDenied = service.castSkill(
            castRequest(record, "cast-combat", List.of(provider("COMBAT")),
                ProtectionQueryResult.allowed(1L), record.skillAssignVersion()));
        assertEquals("DENIED_COMBAT_PROVIDER_MISSING_OR_UNHEALTHY", combatDenied.reasonCode());

        ConsentService.CastResult protectionDenied = service.castSkill(
            castRequest(record, "cast-protection", healthyProviders(),
                ProtectionQueryResult.denied(1L), record.skillAssignVersion()));
        assertEquals("DENIED_PROTECTION", protectionDenied.reasonCode());

        assertEquals(ConsentState.APPROVED, record.state());
        assertEquals(1L, service.currentEffectBindingEpoch(record.bindingKey()));
    }

    @Test
    void castClockGateIsNonJournaledAndSucceedsAfterRecovery() {
        FixedLifeClock clock = new FixedLifeClock(10_000L);
        ConsentService service = new ConsentService(clock, new SafetyRevocationStore.InMemory());
        ConsentRecord record = issue(service, "c1", benef(2));
        approve(service, record, "req-approve");
        CastSkillRequest castRequest = castRequest(record, "cast-1");

        clock.setRegressionBlocked(true);
        ConsentService.CastResult blocked = service.castSkill(castRequest);
        assertEquals("CLOCK_REGRESSION_BLOCKED", blocked.reasonCode());
        assertEquals(ConsentState.APPROVED, record.state());
        assertTrue(service.journal().find(ConsentService.JOURNAL_KIND_CAST,
            CASTER, "cast-1").isEmpty());

        clock.setRegressionBlocked(false);
        ConsentService.CastResult cast = service.castSkill(castRequest);
        assertEquals(ConsentService.Outcome.CONFIRMED, cast.outcome(), cast.reasonCode());
        assertEquals(ConsentState.CONSUMED, record.state());
    }

    @Test
    void castOnPendingConsentIsNotApproved() {
        ConsentService service = new ConsentService(new FixedLifeClock(10_000L),
            new SafetyRevocationStore.InMemory());
        ConsentRecord record = issue(service, "c1", benef(2));
        ConsentService.CastResult cast = service.castSkill(castRequest(record, "cast-1"));
        assertEquals(ConsentService.Outcome.REJECTED, cast.outcome());
        assertEquals("CONSENT_NOT_APPROVED", cast.reasonCode());
        assertEquals(ConsentState.PENDING, record.state());
    }

    @Test
    void selfCastPassesThroughEligibilityEvaluatorBeforeConfirming() {
        ConsentService service = new ConsentService(new FixedLifeClock(10_000L),
            new SafetyRevocationStore.InMemory());
        service.registerPlayerSession(CASTER, 1L, 1L);

        ConsentService.CastResult healthy = service.castSkill(selfCastRequest("self-ok",
            healthyProviders(), ProtectionQueryResult.allowed(1L), Set.of(WORLD)));
        assertEquals(ConsentService.Outcome.CONFIRMED, healthy.outcome(), healthy.reasonCode());
        assertEquals("OK", healthy.reasonCode());

        ConsentService.CastResult combat = service.castSkill(selfCastRequest("self-combat",
            combatProviders(), ProtectionQueryResult.allowed(1L), Set.of(WORLD)));
        assertEquals(ConsentService.Outcome.REJECTED, combat.outcome());
        assertEquals("DENIED_COMBAT_OR_RESTRICTED", combat.reasonCode());

        ConsentService.CastResult missingProvider = service.castSkill(selfCastRequest("self-missing",
            List.of(provider("COMBAT")), ProtectionQueryResult.allowed(1L), Set.of(WORLD)));
        assertEquals(ConsentService.Outcome.REJECTED, missingProvider.outcome());
        assertEquals("DENIED_COMBAT_PROVIDER_MISSING_OR_UNHEALTHY", missingProvider.reasonCode());

        ConsentService.CastResult worldDenied = service.castSkill(selfCastRequest("self-world",
            healthyProviders(), ProtectionQueryResult.allowed(1L), Set.of(benef(99))));
        assertEquals(ConsentService.Outcome.REJECTED, worldDenied.outcome());
        assertEquals("DENIED_WORLD_NOT_ALLOWED", worldDenied.reasonCode());

        ConsentService.CastResult protectionDenied = service.castSkill(selfCastRequest("self-protection",
            healthyProviders(), ProtectionQueryResult.denied(1L), Set.of(WORLD)));
        assertEquals(ConsentService.Outcome.REJECTED, protectionDenied.outcome());
        assertEquals("DENIED_PROTECTION", protectionDenied.reasonCode());

        ConsentService.CastResult protectionMissing = service.castSkill(selfCastRequest("self-protection-missing",
            healthyProviders(), ProtectionQueryResult.notRegistered(), Set.of(WORLD)));
        assertEquals(ConsentService.Outcome.REJECTED, protectionMissing.outcome());
        assertEquals("DENIED_PROTECTION_PROVIDER_MISSING", protectionMissing.reasonCode());

        CastSkillRequest slotMismatch = new CastSkillRequest(CASTER, "self-slot-mismatch", null, false,
            null, 0L, 0L, 0, 1, 1, 7L, 1L, 0L, false, 1, "item:1", "0".repeat(64), true,
            healthyProviders(), ProtectionQueryResult.allowed(1L), Set.of(WORLD), WORLD);
        assertEquals("STALE_SKILL_ASSIGNMENT", service.castSkill(slotMismatch).reasonCode());
    }

    // ---------- epoch bumps and late arrivals ----------

    @Test
    void eligibilityAndProtectionBumpsTerminateBoundConsent() {
        ConsentService service = new ConsentService(new FixedLifeClock(10_000L),
            new SafetyRevocationStore.InMemory());
        ConsentRecord byEligibility = issue(service, "c1", benef(2));
        long nextEligibility = service.bumpEligibilityEpoch(CASTER, benef(2));
        assertEquals(2L, nextEligibility);
        assertEquals(ConsentState.REVOKED, byEligibility.state());
        assertEquals(2L, service.currentEffectBindingEpoch(byEligibility.bindingKey()));

        ConsentRecord second = issue(service, "c2", benef(3));
        assertEquals(1L, second.eligibilityEpoch());
        long nextProtection = service.bumpProtectionEpoch(WORLD, 1, "item:1");
        assertEquals(2L, nextProtection);
        assertEquals(ConsentState.REVOKED, second.state());
        assertEquals(2L, service.currentEffectBindingEpoch(second.bindingKey()));
    }

    @Test
    void lateRevokeOnOldConsentDoesNotInterfereWithNewConsent() {
        ConsentService service = new ConsentService(new FixedLifeClock(10_000L),
            new SafetyRevocationStore.InMemory());
        ConsentRecord first = issue(service, "c1", benef(2));
        approve(service, first, "req-approve-1");
        service.handleConsentResponse(
            response(first.beneficiaryUuid(), "req-revoke-1", first, ConsentDecision.REVOKE));

        ConsentRecord second = issue(service, "c2", benef(2));
        assertEquals(2L, second.effectBindingEpoch());
        approve(service, second, "req-approve-2");

        ConsentService.ResponseResult late = service.handleConsentResponse(
            response(first.beneficiaryUuid(), "req-revoke-late", first, ConsentDecision.REVOKE));
        assertEquals(ConsentService.Outcome.CONFIRMED, late.outcome());
        assertEquals("CONSENT_ALREADY_TERMINAL", late.reasonCode());
        assertEquals(ConsentState.APPROVED, second.state());
        assertEquals(second, service.activeFor(second.bindingKey()).orElseThrow());
        assertEquals(2L, service.currentEffectBindingEpoch(second.bindingKey()));
    }

    // ---------- N2 safety gate ----------

    @Test
    void allSevenSafetyTriggersStopImmediatelyEvenWithFailingStoreAndBrokenClock() {
        for (SafetyTrigger trigger : SafetyTrigger.values()) {
            FixedLifeClock clock = new FixedLifeClock(10_000L);
            ConsentService service = new ConsentService(clock, new FailingStore());
            ConsentRecord record = issueContinuous(service, "c-" + trigger.name(), benef(2), 60_000L);
            approve(service, record, "req-approve");
            ConsentService.CastResult cast = service.castSkill(castRequest(record, "cast-1"));
            assertEquals(ConsentService.Outcome.CONFIRMED, cast.outcome(), trigger.name());
            assertEquals(ConsentState.ACTIVE_CONTINUOUS, record.state());

            clock.setRegressionBlocked(true);
            clock.advanceTo(999_999L);
            assertTrue(service.safetyTerminate(record.bindingKey(), trigger, CASTER), trigger.name());
            assertEquals(ConsentState.REVOKED_STOPPED, record.state(), trigger.name());
            assertEquals(2L, service.currentEffectBindingEpoch(record.bindingKey()), trigger.name());
            assertTrue(service.isForceStopped(record.bindingKey(), record.consentId()), trigger.name());
            assertEquals(1, service.safetyStoreFailureCount(), trigger.name());

            clock.setRegressionBlocked(false);
            ConsentService.CastResult after = service.castSkill(castRequest(record, "cast-after"));
            assertEquals(ConsentService.Outcome.REJECTED, after.outcome(), trigger.name());
            assertEquals("SAFETY_REVOKED", after.reasonCode(), trigger.name());
        }
    }

    @Test
    void restartInvalidationStopsContinuousEffectAndBlocksResume() {
        ConsentService service = new ConsentService(new FixedLifeClock(10_000L),
            new SafetyRevocationStore.InMemory());
        ConsentRecord record = issueContinuous(service, "c1", benef(2), 60_000L);
        approve(service, record, "req-approve");
        service.castSkill(castRequest(record, "cast-1"));
        assertEquals(ConsentState.ACTIVE_CONTINUOUS, record.state());

        service.restartInvalidateAll();
        assertEquals(ConsentState.REVOKED_STOPPED, record.state());
        assertEquals(2L, service.currentEffectBindingEpoch(record.bindingKey()));
        assertTrue(service.activeFor(record.bindingKey()).isEmpty());

        ConsentService.CastResult after = service.castSkill(castRequest(record, "cast-after-restart"));
        assertEquals(ConsentService.Outcome.REJECTED, after.outcome());
        assertEquals("SAFETY_REVOKED", after.reasonCode());
    }

    // ---------- N2 durable SQLite safety store ----------

    @Test
    void sqliteSafetyStorePersistsRevocationAndAuditRowInOneTransaction() throws Exception {
        Path dbFile = tempDir.resolve("life-consent.db");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbFile.toAbsolutePath())) {
            createSafetySchema(conn);
            SqliteSafetyRevocationStore store = new SqliteSafetyRevocationStore(conn);
            ConsentService service = new ConsentService(new FixedLifeClock(10_000L), store);
            ConsentRecord record = issueContinuous(service, "c1", benef(2), 60_000L);
            approve(service, record, "req-approve");
            assertEquals(ConsentService.Outcome.CONFIRMED,
                service.castSkill(castRequest(record, "cast-1")).outcome());
            assertEquals(ConsentState.ACTIVE_CONTINUOUS, record.state());

            assertTrue(service.safetyTerminate(record.bindingKey(), SafetyTrigger.USER_REVOKE, CASTER));
            assertEquals(ConsentState.REVOKED_STOPPED, record.state());
            assertEquals(2L, service.currentEffectBindingEpoch(record.bindingKey()));
            assertTrue(service.isForceStopped(record.bindingKey(), record.consentId()));
            assertEquals(0, service.safetyStoreFailureCount());

            assertEquals(1, store.all().size());
            assertEquals("c1", store.all().get(0).consentId());
            assertEquals(1L, store.all().get(0).revocationSeq());
            assertEquals(CASTER, store.all().get(0).playerUuid());
            assertEquals(SafetyTrigger.USER_REVOKE, store.all().get(0).triggerKind());
            assertEquals("REVOKED_STOPPED", store.all().get(0).terminatedState());
            assertEquals(1L, store.all().get(0).revokedEffectBindingEpoch());

            assertEquals(1L, queryLong(conn, "SELECT COUNT(*) FROM life_consent_safety_revocations"));
            assertEquals(CASTER.toString(), queryString(conn,
                "SELECT player_uuid FROM life_consent_safety_revocations WHERE consent_id='c1'"));
            assertEquals(record.bindingKey().canonicalString(), queryString(conn,
                "SELECT binding_key FROM life_consent_safety_revocations WHERE consent_id='c1'"));
            assertEquals(1L, queryLong(conn,
                "SELECT COUNT(*) FROM life_audit_log WHERE category='CONSENT_SAFETY_REVOKED' "
                    + "AND business_or_entity_id='c1'"));
            assertEquals("SAFETY_REVOKED", queryString(conn,
                "SELECT reason_code FROM life_audit_log WHERE category='CONSENT_SAFETY_REVOKED'"));
        }
        // Reopen on a fresh connection: both rows were really committed.
        try (Connection reopened = DriverManager.getConnection("jdbc:sqlite:" + dbFile.toAbsolutePath())) {
            assertEquals(1L, queryLong(reopened, "SELECT COUNT(*) FROM life_consent_safety_revocations"));
            assertEquals(1L, queryLong(reopened,
                "SELECT COUNT(*) FROM life_audit_log WHERE category='CONSENT_SAFETY_REVOKED'"));
        }
    }

    @Test
    void sqliteSafetyStoreClosedConnectionStillForceStopsInMemory() throws Exception {
        Path dbFile = tempDir.resolve("life-consent-closed.db");
        Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbFile.toAbsolutePath());
        createSafetySchema(conn);
        conn.close();
        SqliteSafetyRevocationStore store = new SqliteSafetyRevocationStore(conn);
        ConsentService service = new ConsentService(new FixedLifeClock(10_000L), store);
        ConsentRecord record = issueContinuous(service, "c1", benef(2), 60_000L);
        approve(service, record, "req-approve");
        service.castSkill(castRequest(record, "cast-1"));

        assertTrue(service.safetyTerminate(record.bindingKey(), SafetyTrigger.DISCONNECT, CASTER));
        assertEquals(ConsentState.REVOKED_STOPPED, record.state());
        assertEquals(2L, service.currentEffectBindingEpoch(record.bindingKey()));
        assertTrue(service.isForceStopped(record.bindingKey(), record.consentId()));
        assertEquals(1, service.safetyStoreFailureCount());

        ConsentService.CastResult after = service.castSkill(castRequest(record, "cast-after-closed"));
        assertEquals(ConsentService.Outcome.REJECTED, after.outcome());
        assertEquals("SAFETY_REVOKED", after.reasonCode());
    }

    @Test
    void sqliteSafetyStoreReadOnlyConnectionStillForceStopsInMemory() throws Exception {
        Path dbFile = tempDir.resolve("life-consent-readonly.db");
        String url = "jdbc:sqlite:" + dbFile.toAbsolutePath();
        try (Connection setup = DriverManager.getConnection(url)) {
            createSafetySchema(setup);
        }
        // sqlite-jdbc 3.50.3.0 rejects setReadOnly(true) on an established connection,
        // so open the read-only connection fresh via SQLiteConfig instead.
        SQLiteConfig config = new SQLiteConfig();
        config.setReadOnly(true);
        try (Connection conn = config.createConnection(url)) {
            SqliteSafetyRevocationStore store = new SqliteSafetyRevocationStore(conn);
            ConsentService service = new ConsentService(new FixedLifeClock(10_000L), store);
            ConsentRecord record = issueContinuous(service, "c1", benef(2), 60_000L);
            approve(service, record, "req-approve");
            service.castSkill(castRequest(record, "cast-1"));

            assertTrue(service.safetyTerminate(
                record.bindingKey(), SafetyTrigger.PROVIDER_UNHEALTHY, CASTER));
            assertEquals(ConsentState.REVOKED_STOPPED, record.state());
            assertEquals(2L, service.currentEffectBindingEpoch(record.bindingKey()));
            assertTrue(service.isForceStopped(record.bindingKey(), record.consentId()));
            assertEquals(1, service.safetyStoreFailureCount());
            assertEquals(0L, queryLong(conn, "SELECT COUNT(*) FROM life_consent_safety_revocations"));
        }
    }

    // ---------- status supply and sync ----------

    @Test
    void statusEventsTrackEveryConfirmedTransition() {
        ConsentService service = new ConsentService(new FixedLifeClock(10_000L),
            new SafetyRevocationStore.InMemory());
        ConsentRecord record = issue(service, "c1", benef(2));
        approve(service, record, "req-approve");
        service.castSkill(castRequest(record, "cast-1"));

        List<ConsentStatusEvent> events = service.drainConsentStatusEvents();
        assertEquals(3, events.size());
        assertEquals(List.of(1, 2, 7),
            events.stream().map(ConsentStatusEvent::consentState).toList());
        assertTrue(events.stream().allMatch(event -> event.effectBindingEpoch() == 1L));
        assertTrue(events.stream().allMatch(event -> event.casterUuid().equals(CASTER)));
        assertTrue(service.drainConsentStatusEvents().isEmpty());
    }

    @Test
    void syncStateRequestIsReadOnlySnapshotWithGenerationGate() {
        ConsentService service = new ConsentService(new FixedLifeClock(10_000L),
            new SafetyRevocationStore.InMemory());
        ConsentRecord record = issue(service, "c1", benef(2));

        ConsentService.SyncResult full = service.handleSyncStateRequest(
            new SyncStateRequest(CASTER, 1L, 1L, 1));
        assertTrue(full.accepted());
        assertEquals(1, full.activeConsents().size());
        assertEquals(1, full.statusEvents().size());
        assertEquals(1, full.statusEvents().get(0).consentState());

        ConsentService.SyncResult hudOnly = service.handleSyncStateRequest(
            new SyncStateRequest(CASTER, 1L, 1L, 2));
        assertTrue(hudOnly.accepted());
        assertTrue(hudOnly.activeConsents().isEmpty());

        ConsentService.SyncResult consentsOnly = service.handleSyncStateRequest(
            new SyncStateRequest(CASTER, 1L, 1L, 3));
        assertTrue(consentsOnly.accepted());
        assertEquals(1, consentsOnly.activeConsents().size());

        ConsentService.SyncResult staleWorld = service.handleSyncStateRequest(
            new SyncStateRequest(CASTER, 1L, 2L, 3));
        assertFalse(staleWorld.accepted());
        assertEquals("STALE_WORLD_TRANSITION_GEN", staleWorld.reasonCode());

        ConsentService.SyncResult staleSession = service.handleSyncStateRequest(
            new SyncStateRequest(CASTER, 9L, 1L, 3));
        assertFalse(staleSession.accepted());
        assertEquals("STALE_SESSION_GEN", staleSession.reasonCode());

        assertEquals(ConsentState.PENDING, record.state());
        assertEquals(1L, service.currentEffectBindingEpoch(record.bindingKey()));
    }
}
