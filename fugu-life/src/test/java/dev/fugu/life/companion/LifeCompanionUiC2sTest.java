package dev.fugu.life.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dev.fugu.life.companion.LifeCompanionUiService.OutboundFrame;
import dev.fugu.life.core.LifeConsentClientState;
import dev.fugu.life.core.LifeWireCodec;
import dev.fugu.life.ledger.LifeClock;

/**
 * Wave 3 Lane 4a (P1-updated): FLK1 handling (mutations, idempotency, disabled
 * features, consent recipient addressing, switch job-id normalisation).
 * Setup opens the UI once, so the qgen seed has bumped state_version to 1.
 */
class LifeCompanionUiC2sTest {

    @TempDir
    Path tempDir;

    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID BENEFICIARY = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID WORLD = UUID.fromString("00000000-0000-4000-8000-000000000010");
    private static final UUID WORLD2 = UUID.fromString("00000000-0000-4000-8000-000000000011");
    private static final String DAY = "2026-12-13";
    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00+09:00");

    private LifeClock clock;
    private LifeCompanionUiService service;
    private SessionGens gens;

    @BeforeEach
    void setUp() throws Exception {
        clock = new LifeClock(T0);
        service = new LifeCompanionUiService(tempDir.resolve("life.db"), clock, true);
        gens = service.onPlayerSession(PLAYER, WORLD);
        LifeCompanionUiService.OpenUiResult opened = service.openUi(PLAYER);
        assertTrue(opened.success(), opened.reasonCode());
        assertEquals(1L, opened.stateVersion());
    }

    @AfterEach
    void tearDown() {
        if (service != null) {
            service.close();
        }
    }

    private long queryLong(String sql) throws Exception {
        return service.engine().read(conn -> {
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                return rs.next() ? rs.getLong(1) : -1L;
            }
        }).get();
    }

    private void execSql(String sql) throws Exception {
        service.engine().execute(conn -> {
            try (Statement st = conn.createStatement()) {
                st.executeUpdate(sql);
            }
            return null;
        });
    }

    private static LifeWireCodec.ActionResult actionOf(List<OutboundFrame> frames) {
        return (LifeWireCodec.ActionResult) LifeWireCodec.decode(frames.get(0).frame());
    }

    private static List<OutboundFrame> framesFor(List<OutboundFrame> frames, UUID recipient) {
        return frames.stream().filter(f -> f.recipientId().equals(recipient)).toList();
    }

    private static OutboundFrame frameOfType(List<OutboundFrame> frames, UUID recipient,
                                             Class<?> type) {
        for (OutboundFrame frame : frames) {
            if (frame.recipientId().equals(recipient)
                    && type.isInstance(LifeWireCodec.decode(frame.frame()))) {
                return frame;
            }
        }
        throw new AssertionError("no " + type.getSimpleName() + " frame for " + recipient);
    }

    private static LifeWireCodec.StatePage pageOf(List<OutboundFrame> frames) {
        for (OutboundFrame frame : frames) {
            LifeWireCodec.WireMessage decoded = LifeWireCodec.decode(frame.frame());
            if (decoded instanceof LifeWireCodec.StatePage page) {
                return page;
            }
        }
        throw new AssertionError("no STATE_PAGE in frames");
    }

    private static LifeWireCodec.SettingsAndFlags settingsOf(LifeWireCodec.StatePage page) {
        for (LifeWireCodec.SectionEntry entry : page.entries()) {
            if (entry.sectionKind() == 6) {
                return (LifeWireCodec.SettingsAndFlags) entry.payload();
            }
        }
        throw new AssertionError("no settings section");
    }

    private static LifeWireCodec.ProfileHeader headerOf(LifeWireCodec.StatePage page) {
        return (LifeWireCodec.ProfileHeader) page.entries().get(0).payload();
    }

    private byte[] toggleFrame(String requestId, long expected, int key, int value) {
        return LifeWireCodec.encode(new LifeWireCodec.ToggleSetting(
                gens.sessionGen(), gens.worldTransitionGen(), requestId, expected, 0L,
                key, value));
    }

    @Test
    void toggleSettingBumpsOnceReplaysAndRejectsConflictAndStale() throws Exception {
        byte[] frame = toggleFrame("t-1", 1L, 2, 2);
        List<OutboundFrame> frames = service.handleC2S(PLAYER, WORLD, frame);
        assertEquals(3, frames.size());
        assertTrue(frames.stream().allMatch(f -> f.recipientId().equals(PLAYER)));
        LifeWireCodec.ActionResult action = actionOf(frames);
        assertEquals(1, action.outcome());
        assertEquals("OK", action.reasonCode());
        assertEquals(2L, action.latestVersion());
        assertEquals(2L, pageOf(frames).stateVersion());
        assertEquals(2, settingsOf(pageOf(frames)).wandPreviewMode());
        assertEquals(2, service.settingsOf(PLAYER).wandPreviewMode());
        assertEquals(2L, queryLong("SELECT state_version FROM life_profiles "
                + "WHERE player_uuid='" + PLAYER + "'"));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_request_journal "
                + "WHERE player_uuid='" + PLAYER + "' AND request_id='c2s:t-1'"));

        List<OutboundFrame> replay = service.handleC2S(PLAYER, WORLD, frame);
        assertEquals("OK", actionOf(replay).reasonCode());
        assertEquals(2L, actionOf(replay).latestVersion());
        assertEquals(2L, queryLong("SELECT state_version FROM life_profiles "
                + "WHERE player_uuid='" + PLAYER + "'"));

        List<OutboundFrame> conflict = service.handleC2S(PLAYER, WORLD,
                toggleFrame("t-1", 2L, 2, 1));
        assertEquals(3, actionOf(conflict).outcome());
        assertEquals("REQUEST_ID_CONFLICT", actionOf(conflict).reasonCode());
        assertEquals(2L, actionOf(conflict).latestVersion());
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_audit_log "
                + "WHERE category='S3_REQUEST_ID_CONFLICT'"));
        assertEquals(2L, queryLong("SELECT state_version FROM life_profiles "
                + "WHERE player_uuid='" + PLAYER + "'"));

        List<OutboundFrame> stale = service.handleC2S(PLAYER, WORLD, toggleFrame("t-2", 1L, 2, 1));
        assertEquals("STALE_STATE_VERSION", actionOf(stale).reasonCode());
        assertEquals(2L, actionOf(stale).latestVersion());
        assertEquals(2, service.settingsOf(PLAYER).wandPreviewMode());

        List<OutboundFrame> pinned = service.handleC2S(PLAYER, WORLD, toggleFrame("t-3", 2L, 4, 2));
        assertEquals(1, actionOf(pinned).outcome());
        LifeWireCodec.HudSnapshot hud = (LifeWireCodec.HudSnapshot) LifeWireCodec.decode(
                service.encodeHudSnapshot(PLAYER));
        assertTrue(hud.hasPinnedQuest());
        assertEquals(2, hud.pinnedQuest().slot());
        assertEquals(3, hud.pinnedQuest().goal());
    }

    @Test
    void freeSwitchOnceThenAlreadyUsedSameSetNoopPaidAndDayMismatchRejected()
            throws Exception {
        byte[] free = LifeWireCodec.encode(LifeWireCodec.SwitchMainJobs.free(
                1L, 1L, "sw-1", 1L, DAY, List.of(0, 2)));
        List<OutboundFrame> frames = service.handleC2S(PLAYER, WORLD, free);
        assertEquals(1, actionOf(frames).outcome());
        assertEquals(2L, actionOf(frames).latestVersion());
        assertEquals(List.of(0, 2), headerOf(pageOf(frames)).mainJobIds());
        assertTrue(headerOf(pageOf(frames)).freeSwitchUsedToday());
        String player = PLAYER.toString();
        assertEquals(0L, queryLong("SELECT main_job_0 FROM life_profiles "
                + "WHERE player_uuid='" + player + "'"));
        assertEquals(2L, queryLong("SELECT main_job_1 FROM life_profiles "
                + "WHERE player_uuid='" + player + "'"));
        assertEquals(1L, queryLong("SELECT main_jobs_version FROM life_profiles "
                + "WHERE player_uuid='" + player + "'"));
        assertEquals(1L, queryLong("SELECT skill_assign_version FROM life_job_progress "
                + "WHERE player_uuid='" + player + "' AND job_id=0"));
        assertEquals(0L, queryLong("SELECT skill_assign_version FROM life_job_progress "
                + "WHERE player_uuid='" + player + "' AND job_id=1"));

        List<OutboundFrame> second = service.handleC2S(PLAYER, WORLD, LifeWireCodec.encode(
                LifeWireCodec.SwitchMainJobs.free(1L, 1L, "sw-2", 2L, DAY, List.of(1))));
        assertEquals("FREE_SWITCH_ALREADY_USED", actionOf(second).reasonCode());
        assertEquals(2L, actionOf(second).latestVersion());
        assertEquals(1L, queryLong("SELECT main_jobs_version FROM life_profiles "
                + "WHERE player_uuid='" + player + "'"));

        List<OutboundFrame> sameSet = service.handleC2S(PLAYER, WORLD, LifeWireCodec.encode(
                LifeWireCodec.SwitchMainJobs.free(1L, 1L, "sw-3", 2L, DAY, List.of(0, 2))));
        assertEquals(1, actionOf(sameSet).outcome());
        assertEquals(2L, actionOf(sameSet).latestVersion());

        List<OutboundFrame> paid = service.handleC2S(PLAYER, WORLD, LifeWireCodec.encode(
                LifeWireCodec.SwitchMainJobs.paid(1L, 1L, "sw-4", 2L, 0L, DAY,
                        List.of(3), "q-1", 100_000L, 9_999_999_999_999L)));
        assertEquals("FEATURE_DISABLED_PAID_SWITCH", actionOf(paid).reasonCode());
        assertEquals(2L, actionOf(paid).latestVersion());

        List<OutboundFrame> wrongDay = service.handleC2S(PLAYER, WORLD, LifeWireCodec.encode(
                LifeWireCodec.SwitchMainJobs.free(1L, 1L, "sw-5", 2L, "2026-12-12", List.of(3))));
        assertEquals("DAY_KEY_MISMATCH", actionOf(wrongDay).reasonCode());

        // Duplicates / out-of-range ids are rejected before they can reach the
        // service: the frozen wire codec refuses to encode them, and the
        // service-side normalisation rejects them defensively as
        // INVALID_JOB_IDS if such a frame ever arrives.
        assertThrows(LifeWireCodec.WireFormatException.class, () -> LifeWireCodec.encode(
                LifeWireCodec.SwitchMainJobs.free(1L, 1L, "sw-6", 2L, DAY, List.of(1, 1))));
        assertThrows(LifeWireCodec.WireFormatException.class, () -> LifeWireCodec.encode(
                LifeWireCodec.SwitchMainJobs.free(1L, 1L, "sw-7", 2L, DAY, List.of(7))));
        assertEquals(2L, queryLong("SELECT state_version FROM life_profiles "
                + "WHERE player_uuid='" + player + "'"));
    }

    @Test
    void switchMainJobsNormalizesUnorderedIdsAndReplaysIdempotently() throws Exception {
        // [3,0] received order is not preserved: normalised to [0,3].
        byte[] unordered = LifeWireCodec.encode(LifeWireCodec.SwitchMainJobs.free(
                1L, 1L, "sw-n1", 1L, DAY, List.of(3, 0)));
        List<OutboundFrame> frames = service.handleC2S(PLAYER, WORLD, unordered);
        assertEquals(1, actionOf(frames).outcome());
        assertEquals("OK", actionOf(frames).reasonCode());
        assertEquals(2L, actionOf(frames).latestVersion());
        assertEquals(List.of(0, 3), headerOf(pageOf(frames)).mainJobIds());
        String player = PLAYER.toString();
        assertEquals(0L, queryLong("SELECT main_job_0 FROM life_profiles "
                + "WHERE player_uuid='" + player + "'"));
        assertEquals(3L, queryLong("SELECT main_job_1 FROM life_profiles "
                + "WHERE player_uuid='" + player + "'"));
        assertEquals(2L, queryLong("SELECT state_version FROM life_profiles "
                + "WHERE player_uuid='" + player + "'"));
        assertEquals(1L, queryLong("SELECT main_jobs_version FROM life_profiles "
                + "WHERE player_uuid='" + player + "'"));

        // Same requestId + same unordered frame: idempotent replay, no bump.
        List<OutboundFrame> replay = service.handleC2S(PLAYER, WORLD, unordered);
        assertEquals(1, actionOf(replay).outcome());
        assertEquals(2L, actionOf(replay).latestVersion());
        assertEquals(2L, queryLong("SELECT state_version FROM life_profiles "
                + "WHERE player_uuid='" + player + "'"));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_request_journal "
                + "WHERE player_uuid='" + player + "' AND request_id='c2s:sw-n1'"));

        // Same requestId with the already-sorted order is the same normalised
        // request (fingerprint match, not a conflict).
        List<OutboundFrame> crossOrder = service.handleC2S(PLAYER, WORLD, LifeWireCodec.encode(
                LifeWireCodec.SwitchMainJobs.free(1L, 1L, "sw-n1", 1L, DAY, List.of(0, 3))));
        assertEquals(1, actionOf(crossOrder).outcome());
        assertEquals("OK", actionOf(crossOrder).reasonCode());
        assertEquals(2L, queryLong("SELECT state_version FROM life_profiles "
                + "WHERE player_uuid='" + player + "'"));
        assertEquals(1L, queryLong("SELECT main_jobs_version FROM life_profiles "
                + "WHERE player_uuid='" + player + "'"));
    }

    @Test
    void assignSkillLockedRejectsSwapSucceedsAndNoopKeepsVersion() throws Exception {
        String player = PLAYER.toString();
        execSql("UPDATE life_job_progress SET level=25, xp_in_level=0, total_xp=0, "
                + "slot1_skill_ord=0, slot2_skill_ord=1, skill_assign_version=0 "
                + "WHERE player_uuid='" + player + "' AND job_id=0");

        List<OutboundFrame> locked = service.handleC2S(PLAYER, WORLD, LifeWireCodec.encode(
                new LifeWireCodec.AssignSkill(1L, 1L, "a-1", 1L, 0L, 1, 2, 1)));
        assertEquals("SKILL_NOT_UNLOCKED", actionOf(locked).reasonCode());
        assertEquals(1L, actionOf(locked).latestVersion());

        List<OutboundFrame> swapped = service.handleC2S(PLAYER, WORLD, LifeWireCodec.encode(
                new LifeWireCodec.AssignSkill(1L, 1L, "a-2", 1L, 0L, 0, 1, 1)));
        assertEquals(1, actionOf(swapped).outcome());
        assertEquals(2L, actionOf(swapped).latestVersion());
        assertEquals(1L, queryLong("SELECT slot1_skill_ord FROM life_job_progress "
                + "WHERE player_uuid='" + player + "' AND job_id=0"));
        assertEquals(0L, queryLong("SELECT slot2_skill_ord FROM life_job_progress "
                + "WHERE player_uuid='" + player + "' AND job_id=0"));
        assertEquals(1L, queryLong("SELECT skill_assign_version FROM life_job_progress "
                + "WHERE player_uuid='" + player + "' AND job_id=0"));

        List<OutboundFrame> noop = service.handleC2S(PLAYER, WORLD, LifeWireCodec.encode(
                new LifeWireCodec.AssignSkill(1L, 1L, "a-3", 2L, 0L, 0, 1, 1)));
        assertEquals(1, actionOf(noop).outcome());
        assertEquals(2L, actionOf(noop).latestVersion());
        assertEquals(2L, queryLong("SELECT state_version FROM life_profiles "
                + "WHERE player_uuid='" + player + "'"));

        List<OutboundFrame> stale = service.handleC2S(PLAYER, WORLD, LifeWireCodec.encode(
                new LifeWireCodec.AssignSkill(1L, 1L, "a-4", 0L, 0L, 0, 2, 1)));
        assertEquals("STALE_STATE_VERSION", actionOf(stale).reasonCode());
    }

    @Test
    void castClaimRerollBonusAndMilestoneStayFeatureDisabledWithoutVersionChange()
            throws Exception {
        assertDisabled(new LifeWireCodec.CastSkill(
                1L, 1L, "c-1", 1L, 0L, 0, 1, 0, 0L, false, null, false, null, 0L, 0L));
        // QuestClaim is real since B-245b (see questClaimOnActiveSlotRejectsNotCompleted).
        assertDisabled(new LifeWireCodec.QuestReroll(
                1L, 1L, "q-2", 1L, 0L, DAY, 0, 1, 0L, true));
        assertDisabled(new LifeWireCodec.QuestBonusQuery(1L, 1L, "q-3", 1L, 0L, DAY));
        assertDisabled(new LifeWireCodec.MilestoneClaim(1L, 1L, "m-1", 1L, 0L, 0, 10));
        assertEquals(1L, queryLong("SELECT state_version FROM life_profiles "
                + "WHERE player_uuid='" + PLAYER + "'"));
    }

    @Test
    void questClaimOnActiveSlotRejectsNotCompletedWithoutVersionChange() throws Exception {
        List<OutboundFrame> frames = service.handleC2S(PLAYER, WORLD, LifeWireCodec.encode(
                new LifeWireCodec.QuestClaim(1L, 1L, "q-1", 1L, 0L, DAY, 0, 1, 0L)));
        assertEquals(1, frames.size());
        assertEquals(3, actionOf(frames).outcome());
        assertEquals("SLOT_NOT_COMPLETED", actionOf(frames).reasonCode());
        assertEquals(1L, actionOf(frames).latestVersion());
        assertEquals(1L, queryLong("SELECT state_version FROM life_profiles "
                + "WHERE player_uuid='" + PLAYER + "'"));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_quest_claim_acceptances "
                + "WHERE player_uuid='" + PLAYER + "'"));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_payout_outbox "
                + "WHERE player_uuid='" + PLAYER + "'"));
    }

    private void assertDisabled(LifeWireCodec.WireMessage message) {
        List<OutboundFrame> frames = service.handleC2S(PLAYER, WORLD, LifeWireCodec.encode(message));
        assertEquals(1, frames.size());
        assertEquals(PLAYER, frames.get(0).recipientId());
        assertEquals(3, actionOf(frames).outcome());
        assertEquals("FEATURE_DISABLED", actionOf(frames).reasonCode());
        assertEquals(1L, actionOf(frames).latestVersion());
    }

    @Test
    void clockRegressionBlocksMutationsButAllowsReadOnlySync() throws Exception {
        List<OutboundFrame> ok = service.handleC2S(PLAYER, WORLD, toggleFrame("t-1", 1L, 1, 0));
        assertEquals(1, actionOf(ok).outcome());
        assertEquals(2L, actionOf(ok).latestVersion());
        clock.set(Instant.parse("2026-12-12T10:00:00+09:00"));

        List<OutboundFrame> blocked = service.handleC2S(PLAYER, WORLD, toggleFrame("t-9", 2L, 1, 1));
        assertEquals("CLOCK_REGRESSION_BLOCKED", actionOf(blocked).reasonCode());
        assertEquals(2L, actionOf(blocked).latestVersion());
        assertEquals(2L, queryLong("SELECT state_version FROM life_profiles "
                + "WHERE player_uuid='" + PLAYER + "'"));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_request_journal "
                + "WHERE player_uuid='" + PLAYER + "' AND request_id='c2s:t-9'"));
        assertFalse(service.settingsOf(PLAYER).hudEnabled());

        // SYNC is read-only: during regression the regressed-day snapshot is
        // absent, so it returns an explicit unavailable rejection and writes
        // nothing (journal stays qgen + the one accepted toggle).
        List<OutboundFrame> sync = service.handleC2S(PLAYER, WORLD, LifeWireCodec.encode(
                new LifeWireCodec.SyncStateRequest(1L, 1L, "sync-1", 999L, 0L, 1)));
        assertEquals(3, actionOf(sync).outcome());
        assertEquals("UI_STATE_NOT_AVAILABLE", actionOf(sync).reasonCode());
        assertEquals(2L, actionOf(sync).latestVersion());
        assertEquals(2L, queryLong("SELECT state_version FROM life_profiles "
                + "WHERE player_uuid='" + PLAYER + "'"));
        assertEquals(2L, queryLong("SELECT COUNT(*) FROM life_request_journal "
                + "WHERE player_uuid='" + PLAYER + "'"));
    }

    @Test
    void clockRegressionBeforeBootstrapWritesNoProfile() throws Exception {
        UUID fresh = UUID.fromString("00000000-0000-4000-8000-000000000009");
        service.onPlayerSession(fresh, WORLD);
        clock.set(Instant.parse("2026-12-12T10:00:00+09:00"));
        byte[] frame = LifeWireCodec.encode(new LifeWireCodec.ToggleSetting(
                1L, 1L, "t-fresh", 0L, 0L, 1, 1));
        List<OutboundFrame> blocked = service.handleC2S(fresh, WORLD, frame);
        assertEquals("CLOCK_REGRESSION_BLOCKED", actionOf(blocked).reasonCode());
        assertEquals(0L, actionOf(blocked).latestVersion());
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_profiles "
                + "WHERE player_uuid='" + fresh + "'"));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_job_progress "
                + "WHERE player_uuid='" + fresh + "'"));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_request_journal "
                + "WHERE player_uuid='" + fresh + "'"));
    }

    @Test
    void syncIgnoresExpectedVersionAndReturnsCurrentState() {
        List<OutboundFrame> frames = service.handleC2S(PLAYER, WORLD, LifeWireCodec.encode(
                new LifeWireCodec.SyncStateRequest(1L, 1L, "sync-1", 999L, 0L, 1)));
        assertEquals(3, frames.size());
        assertTrue(frames.stream().allMatch(f -> f.recipientId().equals(PLAYER)));
        assertEquals(1, actionOf(frames).outcome());
        assertEquals("OK", actionOf(frames).reasonCode());
        assertEquals(1L, actionOf(frames).latestVersion());
        assertEquals(1L, pageOf(frames).stateVersion());
    }

    @Test
    void syncBeforeBootstrapReturnsUnavailableWithoutWriting() throws Exception {
        UUID fresh = UUID.fromString("00000000-0000-4000-8000-00000000000a");
        service.onPlayerSession(fresh, WORLD);
        List<OutboundFrame> frames = service.handleC2S(fresh, WORLD, LifeWireCodec.encode(
                new LifeWireCodec.SyncStateRequest(1L, 1L, "sync-fresh", 0L, 0L, 1)));
        assertEquals(1, frames.size());
        assertEquals(fresh, frames.get(0).recipientId());
        assertEquals("UI_STATE_NOT_AVAILABLE", actionOf(frames).reasonCode());
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_profiles "
                + "WHERE player_uuid='" + fresh + "'"));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_request_journal "
                + "WHERE player_uuid='" + fresh + "'"));
    }

    @Test
    void consentVerificationIssueApproveRevokeFlowAndNotFound() throws Exception {
        service.onPlayerSession(BENEFICIARY, WORLD);
        LifeCompanionUiService.ConsentIssueVerification issued =
                service.issueConsentForVerification(PLAYER, BENEFICIARY, 3, 1);
        LifeWireCodec.ConsentPrompt prompt = (LifeWireCodec.ConsentPrompt)
                LifeWireCodec.decode(issued.promptFrame());
        assertEquals(PLAYER, prompt.casterUuid());
        assertEquals(BENEFICIARY, prompt.beneficiaryUuid());
        assertEquals(3, prompt.jobId());
        assertEquals(1, prompt.slot());
        assertEquals(6, prompt.resolvedSkillId());
        assertEquals(issued.consentId(), prompt.consentId());
        assertEquals(1L, prompt.consentGen());

        // Recipient addressing at issuance: prompt -> beneficiary,
        // drained PENDING status -> caster (PLAYER).
        assertEquals(BENEFICIARY,
                frameOfType(issued.frames(), BENEFICIARY, LifeWireCodec.ConsentPrompt.class)
                        .recipientId());
        OutboundFrame pendingFrame = frameOfType(issued.frames(), PLAYER,
                LifeWireCodec.ConsentStatus.class);
        LifeWireCodec.ConsentStatus pending =
                (LifeWireCodec.ConsentStatus) LifeWireCodec.decode(pendingFrame.frame());
        assertEquals(1, pending.consentState());
        assertEquals(issued.consentId(), pending.consentId());

        LifeConsentClientState beneficiaryClient = new LifeConsentClientState();
        beneficiaryClient.onWorldChanged(1L, WORLD, 1L);
        assertTrue(beneficiaryClient.onConsentPrompt(prompt));

        byte[] approve = LifeWireCodec.encode(new LifeWireCodec.ConsentResponse(
                1L, 1L, "cr-1", 0L, 0L, issued.consentId(), issued.consentGen(),
                issued.effectBindingEpoch(), 1));
        List<OutboundFrame> approveFrames = service.handleC2S(BENEFICIARY, WORLD, approve);
        // Responder (beneficiary) gets only ACTION_RESULT; the caster gets
        // the APPROVED CONSENT_STATUS. No status goes to the beneficiary.
        assertEquals(1, framesFor(approveFrames, BENEFICIARY).size());
        assertEquals(1, actionOf(framesFor(approveFrames, BENEFICIARY)).outcome());
        assertEquals("CONSENT_APPROVED",
                actionOf(framesFor(approveFrames, BENEFICIARY)).reasonCode());
        OutboundFrame approvedFrame = frameOfType(approveFrames, PLAYER,
                LifeWireCodec.ConsentStatus.class);
        LifeWireCodec.ConsentStatus approved = (LifeWireCodec.ConsentStatus)
                LifeWireCodec.decode(approvedFrame.frame());
        assertEquals(2, approved.consentState());

        LifeConsentClientState casterClient = new LifeConsentClientState();
        casterClient.onWorldChanged(1L, WORLD, 1L);
        assertTrue(casterClient.onConsentStatus(approved));

        assertThrows(IllegalStateException.class,
                () -> service.issueConsentForVerification(PLAYER, BENEFICIARY, 3, 1));

        byte[] revoke = LifeWireCodec.encode(new LifeWireCodec.ConsentResponse(
                1L, 1L, "cr-2", 0L, 0L, issued.consentId(), issued.consentGen(),
                issued.effectBindingEpoch(), 3));
        List<OutboundFrame> revokeFrames = service.handleC2S(BENEFICIARY, WORLD, revoke);
        assertEquals("CONSENT_REVOKED",
                actionOf(framesFor(revokeFrames, BENEFICIARY)).reasonCode());
        OutboundFrame revokedFrame = frameOfType(revokeFrames, PLAYER,
                LifeWireCodec.ConsentStatus.class);
        LifeWireCodec.ConsentStatus revoked = (LifeWireCodec.ConsentStatus)
                LifeWireCodec.decode(revokedFrame.frame());
        assertEquals(4, revoked.consentState());
        assertTrue(casterClient.onConsentStatus(revoked));

        // DENY also drains a caster-addressed status (fresh consent).
        LifeCompanionUiService.ConsentIssueVerification second =
                service.issueConsentForVerification(PLAYER, BENEFICIARY, 3, 1);
        byte[] deny = LifeWireCodec.encode(new LifeWireCodec.ConsentResponse(
                1L, 1L, "cr-3", 0L, 0L, second.consentId(), second.consentGen(),
                second.effectBindingEpoch(), 2));
        List<OutboundFrame> denyFrames = service.handleC2S(BENEFICIARY, WORLD, deny);
        assertEquals("CONSENT_DENIED",
                actionOf(framesFor(denyFrames, BENEFICIARY)).reasonCode());
        LifeWireCodec.ConsentStatus denied = (LifeWireCodec.ConsentStatus) LifeWireCodec.decode(
                frameOfType(denyFrames, PLAYER, LifeWireCodec.ConsentStatus.class).frame());
        assertEquals(second.consentId(), denied.consentId());
        assertEquals(3, denied.consentState());

        byte[] unknown = LifeWireCodec.encode(new LifeWireCodec.ConsentResponse(
                1L, 1L, "cr-9", 0L, 0L, "con-none", 1L, 1L, 1));
        List<OutboundFrame> unknownFrames = service.handleC2S(BENEFICIARY, WORLD, unknown);
        assertEquals(1, unknownFrames.size());
        assertEquals(BENEFICIARY, unknownFrames.get(0).recipientId());
        assertEquals("CONSENT_NOT_FOUND", actionOf(unknownFrames).reasonCode());
    }

    @Test
    void undecodableWrongGenerationWrongWorldAndS2cFramesAreDiscarded() {
        assertTrue(service.handleC2S(PLAYER, WORLD, new byte[] {1, 2, 3}).isEmpty());
        byte[] wrongGen = LifeWireCodec.encode(new LifeWireCodec.ToggleSetting(
                99L, 1L, "t-x", 1L, 0L, 1, 1));
        assertTrue(service.handleC2S(PLAYER, WORLD, wrongGen).isEmpty());
        byte[] valid = toggleFrame("t-y", 1L, 1, 1);
        assertTrue(service.handleC2S(PLAYER, WORLD2, valid).isEmpty());
        byte[] s2c = service.encodeStatePages(PLAYER).get(0);
        assertTrue(service.handleC2S(PLAYER, WORLD, s2c).isEmpty());
        assertTrue(service.settingsOf(PLAYER).hudEnabled());
    }
}
