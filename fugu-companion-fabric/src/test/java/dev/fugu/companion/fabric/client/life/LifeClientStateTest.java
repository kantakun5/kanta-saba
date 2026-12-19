package dev.fugu.companion.fabric.client.life;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.life.LifeHudLayoutMath;
import dev.fugu.companion.client.life.LifeScreenModel;
import dev.fugu.companion.client.life.LifeUiLayoutMath.Rect;
import dev.fugu.life.core.LifeConsentClientState;
import dev.fugu.life.core.LifeWireCodec;
import dev.fugu.life.core.LifeXpCurve;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LifeClientStateTest {
    private static final String DAY_KEY = "2026-12-13";
    private static final Pattern REQUEST_ID = Pattern.compile("^[A-Za-z0-9:._-]{1,64}$");
    private static final UUID CASTER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID BENEFICIARY = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID WORLD_A = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID WORLD_B = UUID.fromString("00000000-0000-0000-0000-000000000002");

    private LifeClientState state;

    @BeforeEach
    void resetState() {
        state = LifeClientState.get();
        state.reset();
    }

    // ---------- sample wire fixtures ----------

    private static LifeWireCodec.JobProgressRow jobRow(int jobId, int level, boolean main) {
        long xpNext = LifeXpCurve.xpToNextLevel(level);
        long xpIn = level == 10 ? 100L : 0L;
        return new LifeWireCodec.JobProgressRow(
                jobId, level, LifeXpCurve.rankTier(level), xpIn, xpNext, xpIn, main, 0, 0,
                level >= 25, main ? 1L : 0L);
    }

    private static LifeWireCodec.StatePage samplePage(
            long sessionGen, long worldGen, long version, boolean hudEnabled) {
        List<LifeWireCodec.JobProgressRow> jobs =
                List.of(
                        jobRow(0, 10, true),
                        jobRow(1, 1, false),
                        jobRow(2, 1, false),
                        jobRow(3, 1, true),
                        jobRow(4, 1, false),
                        jobRow(5, 1, false),
                        jobRow(6, 1, false));
        List<LifeWireCodec.QuestRow> quests =
                List.of(
                        new LifeWireCodec.QuestRow(DAY_KEY, 0, 0, 0, "b_miner_coal", 1, 1L, 3, 10, 100_000L, 250L, 0),
                        new LifeWireCodec.QuestRow(DAY_KEY, 1, 1, 3, "i_smith_repair", 1, 0L, 0, 5, 250_000L, 600L, 0),
                        new LifeWireCodec.QuestRow(DAY_KEY, 2, 2, 4, "e_alch_brew", 1, 0L, 0, 3, 400_000L, 1_200L, 0));
        return new LifeWireCodec.StatePage(
                sessionGen,
                worldGen,
                version,
                0,
                1,
                List.of(
                        new LifeWireCodec.SectionEntry(
                                1,
                                new LifeWireCodec.ProfileHeader(
                                        DAY_KEY, false, List.of(0, 3), 1_500_000L, 0L, 0, false)),
                        new LifeWireCodec.SectionEntry(2, new LifeWireCodec.JobProgressList(jobs)),
                        new LifeWireCodec.SectionEntry(
                                3, new LifeWireCodec.QuestList(false, -1, quests)),
                        new LifeWireCodec.SectionEntry(
                                5,
                                new LifeWireCodec.MilestoneList(
                                        List.of(
                                                new LifeWireCodec.MilestoneRow(0, 10, 150_000L, 1),
                                                new LifeWireCodec.MilestoneRow(3, 10, 150_000L, 0)))),
                        new LifeWireCodec.SectionEntry(
                                6, new LifeWireCodec.SettingsAndFlags(hudEnabled, 0, false, -1, 0L))));
    }

    /** Sample page plus B-283 sections 7 (mastery) / 8 (weekly) / 9 (codex). */
    private static LifeWireCodec.StatePage sampleWaveCPage(long sessionGen, long worldGen, long version) {
        LifeWireCodec.StatePage base = samplePage(sessionGen, worldGen, version, true);
        List<LifeWireCodec.SectionEntry> entries = new ArrayList<>(base.entries());
        entries.add(
                new LifeWireCodec.SectionEntry(
                        7,
                        new LifeWireCodec.MasteryList(
                                List.of(
                                        new LifeWireCodec.MasteryRow(0, 130_000L, 5, 1),
                                        new LifeWireCodec.MasteryRow(1, 250_000L, 10, 1),
                                        new LifeWireCodec.MasteryRow(2, 0L, 0, 0),
                                        new LifeWireCodec.MasteryRow(3, 0L, 0, 0),
                                        new LifeWireCodec.MasteryRow(4, 0L, 0, 0),
                                        new LifeWireCodec.MasteryRow(5, 0L, 0, 0),
                                        new LifeWireCodec.MasteryRow(6, 0L, 0, 0)))));
        entries.add(
                new LifeWireCodec.SectionEntry(
                        8,
                        new LifeWireCodec.WeeklyTrialList(
                                "2026-12-14",
                                List.of(
                                        new LifeWireCodec.WeeklyTrialRow(0, 2, 1, 2_000, true),
                                        new LifeWireCodec.WeeklyTrialRow(1, 0, 0, 0, true)))));
        entries.add(
                new LifeWireCodec.SectionEntry(
                        9,
                        new LifeWireCodec.CodexList(
                                List.of(
                                        new LifeWireCodec.CodexRow(0, 16),
                                        new LifeWireCodec.CodexRow(1, 30),
                                        new LifeWireCodec.CodexRow(2, 0),
                                        new LifeWireCodec.CodexRow(3, 0),
                                        new LifeWireCodec.CodexRow(4, 0),
                                        new LifeWireCodec.CodexRow(5, 0),
                                        new LifeWireCodec.CodexRow(6, 0)))));
        return new LifeWireCodec.StatePage(sessionGen, worldGen, version, 0, 1, entries);
    }

    private static LifeWireCodec.ConsentPrompt sampleConsentPrompt() {
        return new LifeWireCodec.ConsentPrompt(
                1L, 1L, 1L, 1L, "con-1", 1L, 1L, CASTER, BENEFICIARY, 3, 2, 7, 1L, 1,
                "item:target-1", "a".repeat(64), 1_797_120_030_000L);
    }

    private static LifeWireCodec.HudSnapshot sampleHudSnapshot(long seq) {
        return new LifeWireCodec.HudSnapshot(
                1L,
                1L,
                seq,
                List.of(new LifeWireCodec.MainJobEntry(0, 10, 100L, 475L)),
                List.of(new LifeWireCodec.CooldownEntry(0, 1, 15_000, 45_000)),
                true,
                new LifeWireCodec.PinnedQuest(0, 3, 10, 0),
                List.of(new LifeWireCodec.FloatEntry(2, 0, 20L)));
    }

    private static byte[] frame(LifeWireCodec.WireMessage message) {
        return LifeWireCodec.encode(message);
    }

    private void feedSamplePage() {
        assertTrue(state.handleBytes(frame(samplePage(1L, 1L, 3L, true)), 1_000L));
    }

    // ---------- channel mapping ----------

    @Test
    void channelConstantsMatchCodecChannelsExactly() {
        assertEquals("fugu:life_s2c", LifeWireCodec.Channel.S2C.channelId());
        assertEquals("fugu:life_hud_s2c", LifeWireCodec.Channel.HUD.channelId());
        assertEquals("fugu:life_vfx_s2c", LifeWireCodec.Channel.VFX.channelId());
        assertEquals("fugu:life_c2s", LifeWireCodec.Channel.C2S.channelId());
        assertEquals("fugu:life_s2c", LifeClientNetworking.LIFE_S2C_CHANNEL.toString());
        assertEquals("fugu:life_hud_s2c", LifeClientNetworking.LIFE_HUD_S2C_CHANNEL.toString());
        assertEquals("fugu:life_vfx_s2c", LifeClientNetworking.LIFE_VFX_S2C_CHANNEL.toString());
        assertEquals("fugu:life_c2s", LifeClientNetworking.LIFE_C2S_CHANNEL.toString());
        assertEquals(
                "fugu:life_s2c", LifeClientNetworking.LifeS2CPayload.TYPE.id().toString());
        assertEquals(
                "fugu:life_hud_s2c", LifeClientNetworking.LifeHudS2CPayload.TYPE.id().toString());
        assertEquals(
                "fugu:life_vfx_s2c", LifeClientNetworking.LifeVfxS2CPayload.TYPE.id().toString());
        assertEquals(
                "fugu:life_c2s", LifeClientNetworking.LifeC2SPayload.TYPE.id().toString());
    }

    // ---------- STATE_PAGE -> screen model ----------

    @Test
    void statePageAdoptedBuildsScreenModel() {
        feedSamplePage();
        LifeScreenModel model = state.screenModel();
        assertEquals(7, model.roster().size());
        assertEquals(List.of(0, 3), model.mainJobIds());
        assertEquals(10, model.rosterForJob(0).orElseThrow().level());
        assertEquals(100L, model.rosterForJob(0).orElseThrow().xpInLevel());
        assertEquals(14, model.skillSlots().size());
        assertEquals(3, model.quests().size());
        assertEquals(3, model.questBySlot(0).orElseThrow().progress());
        assertEquals(10, model.questBySlot(0).orElseThrow().goal());
        assertEquals(0, model.claimableQuests().size());
        assertEquals(1_500_000L, model.economy().dailyGrossMinor());
        assertEquals(0, model.economy().taxTier());
        assertTrue(model.settings().hudEnabled());
        assertEquals(-1, model.settings().pinnedQuestSlot());
        assertEquals(DAY_KEY, model.dayKey());
        assertEquals(3L, model.stateVersion());
        assertEquals(3L, state.expectedVersion());
        assertTrue(state.isScreenOpen());
        assertTrue(state.isInputOpen());
        assertEquals(10, state.jobProgress(0).orElseThrow().level());
        assertEquals(1, state.questRow(0).orElseThrow().questDefVersion());
        assertEquals(1L, state.questRow(0).orElseThrow().questSlotVersion());
        assertEquals(1, model.claimableMilestones().size());
    }

    @Test
    void waveCSectionsConvertToScreenModel() {
        assertTrue(state.handleBytes(frame(sampleWaveCPage(1L, 1L, 3L)), 1_000L));
        LifeScreenModel model = state.screenModel();

        assertEquals(7, model.mastery().size());
        assertEquals(
                List.of(0, 1, 2, 3, 4, 5, 6),
                model.mastery().stream().map(LifeScreenModel.MasteryView::jobId).toList());
        LifeScreenModel.MasteryView miner = model.masteryForJob(0).orElseThrow();
        assertEquals(130_000L, miner.masteryXp());
        assertEquals(5, miner.rank());
        assertEquals("M5", miner.rankLabel());
        assertEquals(5_000, miner.xpIntoRank());
        assertEquals(1, miner.proofCount());
        assertEquals(2, miner.passiveTier());
        assertTrue(miner.milestoneUnlocked(5));
        assertFalse(miner.milestoneUnlocked(8));
        LifeScreenModel.MasteryView chef = model.masteryForJob(1).orElseThrow();
        assertEquals(250_000L, chef.masteryXp());
        assertTrue(chef.isMaxRank());
        assertTrue(chef.ultimateUnlocked());
        assertEquals(10, chef.cooldownReductionPercent());
        assertEquals(2L, model.totalProofCount());

        assertEquals("2026-12-14", model.weeklyTrial().weekKey());
        assertEquals(2, model.weeklyTrial().rows().size());
        LifeScreenModel.WeeklyTrialRowView minerWeekly = model.weeklyTrialRowForJob(0).orElseThrow();
        assertEquals(2, minerWeekly.choice());
        assertTrue(minerWeekly.isJobXpChoice());
        assertEquals(1, minerWeekly.status());
        assertTrue(minerWeekly.claimable());
        assertEquals(2_000, minerWeekly.progressXp());
        assertTrue(minerWeekly.eligible());
        assertFalse(minerWeekly.canChoose());
        LifeScreenModel.WeeklyTrialRowView chefWeekly = model.weeklyTrialRowForJob(1).orElseThrow();
        assertEquals(0, chefWeekly.choice());
        assertTrue(chefWeekly.canChoose());

        assertEquals(7, model.codex().size());
        LifeScreenModel.CodexJobView minerCodex = model.codexForJob(0).orElseThrow();
        assertEquals(16, minerCodex.slotMask());
        assertTrue(minerCodex.slotUnlocked(4));
        assertFalse(minerCodex.slotUnlocked(0));
        assertEquals(1, minerCodex.unlockedCount());
        LifeScreenModel.CodexJobView chefCodex = model.codexForJob(1).orElseThrow();
        assertEquals(30, chefCodex.slotMask());
        assertTrue(chefCodex.slotUnlocked(1));
        assertTrue(chefCodex.slotUnlocked(2));
        assertTrue(chefCodex.slotUnlocked(3));
        assertTrue(chefCodex.slotUnlocked(4));
        assertEquals(4, chefCodex.unlockedCount());
        assertTrue(chefCodex.titleUnlocked());
        assertTrue(chefCodex.badgeUnlocked());
        assertFalse(chefCodex.particleUnlocked());
        assertEquals(5, model.totalCodexUnlocked());
    }

    @Test
    void missingWaveCSectionsFallBackToEmptyModelParts() {
        feedSamplePage();
        LifeScreenModel model = state.screenModel();
        assertTrue(model.mastery().isEmpty(), "old-server pages have no mastery section");
        assertEquals(LifeScreenModel.WeeklyTrialView.EMPTY, model.weeklyTrial());
        assertEquals("", model.weeklyTrial().weekKey());
        assertTrue(model.weeklyTrial().rows().isEmpty());
        assertTrue(model.codex().isEmpty(), "old-server pages have no codex section");
        assertEquals(0, model.totalCodexUnlocked());
        assertEquals(0L, model.totalProofCount());
        assertTrue(model.masteryForJob(0).isEmpty());
        assertTrue(model.codexForJob(0).isEmpty());
        // Existing sections still convert normally.
        assertEquals(7, model.roster().size());
        assertEquals(10, model.rosterForJob(0).orElseThrow().level());
    }

    @Test
    void weeklyTrialActionBuilderFieldsAndDefensiveRanges() {
        assertEquals(null, state.buildWeeklyTrialAction(0, 1), "no adopted page yet");

        assertTrue(state.handleBytes(frame(sampleWaveCPage(1L, 1L, 3L)), 1_000L));
        LifeWireCodec.WeeklyTrialAction action = state.buildWeeklyTrialAction(0, 1);
        assertNotNull(action);
        assertEquals(1L, action.sessionGen());
        assertEquals(1L, action.worldTransitionGen());
        assertEquals(3L, action.expectedVersion());
        assertEquals(0L, action.clientDeadlineEpochMs());
        assertEquals(0, action.jobId());
        assertEquals(1, action.action());
        assertEquals(0x0B, action.msgType());
        assertTrue(REQUEST_ID.matcher(action.requestId()).matches());
        frame(action); // must encode cleanly
        LifeWireCodec.WireMessage decoded = LifeWireCodec.decode(frame(action));
        assertTrue(decoded instanceof LifeWireCodec.WeeklyTrialAction);
        LifeWireCodec.WeeklyTrialAction decodedAction = (LifeWireCodec.WeeklyTrialAction) decoded;
        assertEquals(action.requestId(), decodedAction.requestId());
        assertEquals(0, decodedAction.jobId());
        assertEquals(1, decodedAction.action());

        assertNotNull(state.buildWeeklyTrialAction(1, 0));
        assertNotNull(state.buildWeeklyTrialAction(0, 2));
        assertEquals(null, state.buildWeeklyTrialAction(-1, 0));
        assertEquals(null, state.buildWeeklyTrialAction(7, 0));
        assertEquals(null, state.buildWeeklyTrialAction(0, -1));
        assertEquals(null, state.buildWeeklyTrialAction(0, 3));

        state.reset();
        assertEquals(null, state.buildWeeklyTrialAction(0, 1), "reset must drop the page generation");
    }

    @Test
    void actionResultUpdatesMessageExpectedVersionAndClosesInputUntilResync() {
        feedSamplePage();
        LifeWireCodec.ActionResult result =
                new LifeWireCodec.ActionResult(1L, 1L, "req-x", 1, "OK", 4L, true, "受取完了");
        assertTrue(state.handleBytes(frame(result), 1_500L));
        assertEquals("受取完了", state.lastActionMessage());
        assertEquals(4L, state.expectedVersion());
        assertEquals(4L, state.lastActionResult().orElseThrow().latestVersion());
        // Latest version moved past the applied page: input stays closed until resync.
        assertFalse(state.isInputOpen());
    }

    // ---------- HUD ----------

    @Test
    void hudSnapshotOpensDeltaAndClearReturnsLegacyChip() {
        feedSamplePage();
        assertTrue(state.handleBytes(frame(sampleHudSnapshot(1L)), 2_000L));
        assertTrue(state.isHudOpen(2_000L, false));
        assertFalse(state.shouldShowLegacyChip(2_000L, false));
        assertFalse(state.isHudOpen(2_000L, true), "combat mode must hide the life HUD");
        assertEquals(1, state.hudClient().mains().size());
        assertEquals(
                15_000,
                state.hudClient().cooldown(0, 1).orElseThrow().remainingAt(2_000L));
        assertEquals(0, state.hudClient().pinnedQuest().orElseThrow().slot());

        LifeWireCodec.HudDelta delta =
                new LifeWireCodec.HudDelta(
                        1L,
                        1L,
                        1L,
                        2L,
                        0x02,
                        null,
                        List.of(new LifeWireCodec.CooldownEntry(0, 1, 0, 0)),
                        null,
                        null,
                        null);
        assertTrue(state.handleBytes(frame(delta), 2_500L));
        assertTrue(state.hudClient().cooldown(0, 1).isEmpty());
        assertTrue(state.isHudOpen(2_500L, false));

        LifeWireCodec.HudClear clear = new LifeWireCodec.HudClear(1L, 1L, 3L, 1);
        assertTrue(state.handleBytes(frame(clear), 3_000L));
        assertFalse(state.isHudOpen(3_000L, false));
        assertTrue(state.shouldShowLegacyChip(3_000L, false), "legacy chip must return after clear");

        assertTrue(state.handleBytes(frame(sampleHudSnapshot(4L)), 3_500L));
        assertTrue(state.isHudOpen(3_500L, false));
        assertFalse(state.shouldShowLegacyChip(3_500L, false));
    }

    @Test
    void hudSettingDisabledHidesLifeHud() {
        feedSamplePage();
        assertTrue(state.handleBytes(frame(sampleHudSnapshot(1L)), 2_000L));
        assertTrue(state.isHudOpen(2_000L, false));
        assertTrue(state.handleBytes(frame(samplePage(1L, 1L, 4L, false)), 2_500L));
        assertFalse(state.screenModel().settings().hudEnabled());
        assertFalse(state.isHudOpen(2_500L, false));
        assertTrue(state.shouldShowLegacyChip(2_500L, false));
    }

    @Test
    void disconnectResetClearsScreenHudConsentAndVfx() {
        feedSamplePage();
        assertTrue(state.handleBytes(frame(sampleHudSnapshot(1L)), 2_000L));
        assertTrue(
                state.handleBytes(
                        frame(
                                new LifeWireCodec.SonarPoints(
                                        1L, 1L, 1L, WORLD_A, 15_000,
                                        List.of(new LifeWireCodec.SonarPoint(10, 64, -5, 2)))),
                        2_000L));
        state.reset();
        assertEquals(LifeScreenModel.EMPTY, state.screenModel());
        assertTrue(state.screenModel().roster().isEmpty());
        assertFalse(state.isHudOpen(2_000L, false));
        assertTrue(state.shouldShowLegacyChip(2_000L, false));
        assertFalse(state.vfxPreview().visible(2_000L));
        assertTrue(state.consentState().activeByBindingKey().isEmpty());
        assertEquals(0L, state.expectedVersion());
        assertFalse(state.isScreenOpen());
        assertFalse(state.isScreenVisible());
        assertFalse(state.wasScreenManuallyClosed());
        assertFalse(state.consumeScreenOpenRequest(), "reset must drop any pending open request");
    }

    // ---------- consent ----------

    @Test
    void consentPromptStatusApplyAndStaleFrameIgnored() {
        LifeWireCodec.ConsentPrompt prompt = sampleConsentPrompt();
        assertTrue(state.handleBytes(frame(prompt), 1_000L));
        LifeConsentClientState.BindingKey key =
                new LifeConsentClientState.BindingKey(CASTER, BENEFICIARY, 3, 2);
        assertEquals(1, state.consentState().activeEntry(key).consentState());

        LifeWireCodec.ConsentStatus approved =
                new LifeWireCodec.ConsentStatus(
                        1L, 1L, "con-1", 1L, 1L, CASTER, BENEFICIARY, 3, 2, 7, 1L, 2,
                        1_797_120_030_000L, 0L);
        assertTrue(state.handleBytes(frame(approved), 1_100L));
        assertEquals(2, state.consentState().activeEntry(key).consentState());

        LifeWireCodec.ConsentStatus stalePending =
                new LifeWireCodec.ConsentStatus(
                        1L, 1L, "con-1", 1L, 1L, CASTER, BENEFICIARY, 3, 2, 7, 1L, 1,
                        1_797_120_030_000L, 0L);
        assertFalse(state.handleBytes(frame(stalePending), 1_200L));
        assertEquals(
                2,
                state.consentState().activeEntry(key).consentState(),
                "stale consent frame must not downgrade the active entry");

        LifeWireCodec.ConsentResponse response = state.buildConsentResponse(key, 3);
        assertNotNull(response);
        assertEquals("con-1", response.consentId());
        assertEquals(1L, response.consentGen());
        assertEquals(1L, response.expectedEffectBindingEpoch());
        assertEquals(3, response.decision());
        assertTrue(REQUEST_ID.matcher(response.requestId()).matches());
        frame(response); // must encode cleanly
    }

    // ---------- locally resolved consent (beneficiary ACTION_RESULT) ----------

    @Test
    void consentResponseConfirmedResolvesLocallyOnlyForSentRequest() {
        assertTrue(state.handleBytes(frame(sampleConsentPrompt()), 1_000L));
        LifeConsentClientState.BindingKey key =
                new LifeConsentClientState.BindingKey(CASTER, BENEFICIARY, 3, 2);
        LifeWireCodec.ConsentResponse response = state.buildConsentResponse(key, 1);
        assertNotNull(response);
        assertEquals("con-1", response.consentId());

        // Null/blank ids are ignored and send alone does not resolve yet.
        state.noteConsentResponseSent(null, "con-1");
        state.noteConsentResponseSent("  ", "con-1");
        state.noteConsentResponseSent(response.requestId(), null);
        state.noteConsentResponseSent(response.requestId(), response.consentId());
        assertFalse(state.isConsentLocallyResolved("con-1"), "pending send alone must not resolve");
        assertFalse(state.isConsentLocallyResolved(null));
        assertFalse(state.isConsentLocallyResolved(" "));
        assertFalse(state.isConsentLocallyResolved("con-other"));

        // A CONFIRMED result for a request this client never sent must not resolve.
        LifeWireCodec.ActionResult unsent =
                new LifeWireCodec.ActionResult(1L, 1L, "req-never-sent", 1, "CONSENT_APPROVED", 1L, false, "");
        assertTrue(state.handleBytes(frame(unsent), 1_100L));
        assertFalse(state.isConsentLocallyResolved("con-1"));

        // The matching CONFIRMED result resolves the consent locally.
        LifeWireCodec.ActionResult confirmed =
                new LifeWireCodec.ActionResult(
                        1L, 1L, response.requestId(), 1, "CONSENT_APPROVED", 1L, false, "");
        assertTrue(state.handleBytes(frame(confirmed), 1_200L));
        assertTrue(
                state.isConsentLocallyResolved("con-1"),
                "beneficiary must hide the consent bar after its own approval");
        assertFalse(state.isConsentLocallyResolved("con-other"));
    }

    @Test
    void consentResponseTransientRejectionDoesNotResolveButTerminalReasonDoes() {
        assertTrue(state.handleBytes(frame(sampleConsentPrompt()), 1_000L));
        LifeConsentClientState.BindingKey key =
                new LifeConsentClientState.BindingKey(CASTER, BENEFICIARY, 3, 2);

        LifeWireCodec.ConsentResponse first = state.buildConsentResponse(key, 1);
        assertNotNull(first);
        state.noteConsentResponseSent(first.requestId(), first.consentId());
        LifeWireCodec.ActionResult blocked =
                new LifeWireCodec.ActionResult(
                        1L, 1L, first.requestId(), 2, "CLOCK_REGRESSION_BLOCKED", 1L, false, "");
        assertTrue(state.handleBytes(frame(blocked), 1_100L));
        assertFalse(
                state.isConsentLocallyResolved("con-1"),
                "a transient rejection must stay unresolved so the player can retry");

        // The transient result consumed the pending entry: a late CONFIRMED for
        // the same requestId no longer resolves.
        LifeWireCodec.ActionResult lateConfirmed =
                new LifeWireCodec.ActionResult(
                        1L, 1L, first.requestId(), 1, "CONSENT_APPROVED", 1L, false, "");
        assertTrue(state.handleBytes(frame(lateConfirmed), 1_200L));
        assertFalse(state.isConsentLocallyResolved("con-1"));

        // A terminal rejection resolves locally (the entry can never become actionable).
        LifeWireCodec.ConsentResponse second = state.buildConsentResponse(key, 1);
        assertNotNull(second);
        state.noteConsentResponseSent(second.requestId(), second.consentId());
        LifeWireCodec.ActionResult expired =
                new LifeWireCodec.ActionResult(
                        1L, 1L, second.requestId(), 2, "CONSENT_EXPIRED", 1L, false, "");
        assertTrue(state.handleBytes(frame(expired), 1_300L));
        assertTrue(state.isConsentLocallyResolved("con-1"));
    }

    @Test
    void locallyResolvedConsentClearedByResetAndWorldGenerationChange() {
        LifeConsentClientState.BindingKey key =
                new LifeConsentClientState.BindingKey(CASTER, BENEFICIARY, 3, 2);

        // Resolved, then disconnect reset clears it.
        assertTrue(state.handleBytes(frame(sampleConsentPrompt()), 1_000L));
        LifeWireCodec.ConsentResponse first = state.buildConsentResponse(key, 1);
        assertNotNull(first);
        state.noteConsentResponseSent(first.requestId(), first.consentId());
        assertTrue(
                state.handleBytes(
                        frame(
                                new LifeWireCodec.ActionResult(
                                        1L, 1L, first.requestId(), 1, "CONSENT_APPROVED", 1L, false, "")),
                        1_100L));
        assertTrue(state.isConsentLocallyResolved("con-1"));
        state.reset();
        assertFalse(state.isConsentLocallyResolved("con-1"), "reset must clear locally resolved ids");

        // Pending only, then a new world/session generation clears the pending map:
        // the late CONFIRMED for the old request must not resolve afterwards.
        assertTrue(state.handleBytes(frame(sampleConsentPrompt()), 2_000L));
        LifeWireCodec.ConsentResponse second = state.buildConsentResponse(key, 1);
        assertNotNull(second);
        state.noteConsentResponseSent(second.requestId(), second.consentId());
        state.onWorldChanged(2L, WORLD_B, 2L);
        assertFalse(state.isConsentLocallyResolved("con-1"));
        assertTrue(
                state.handleBytes(
                        frame(
                                new LifeWireCodec.ActionResult(
                                        2L, 2L, second.requestId(), 1, "CONSENT_APPROVED", 1L, false, "")),
                        2_100L));
        assertFalse(
                state.isConsentLocallyResolved("con-1"),
                "pending entries from the old generation must be dropped");

        // Resolved in the new generation, then another generation change clears it.
        LifeWireCodec.ConsentPrompt promptGen2 =
                new LifeWireCodec.ConsentPrompt(
                        2L, 2L, 2L, 2L, "con-1", 1L, 1L, CASTER, BENEFICIARY, 3, 2, 7, 1L, 1,
                        "item:target-1", "a".repeat(64), 1_797_120_030_000L);
        assertTrue(state.handleBytes(frame(promptGen2), 2_200L));
        LifeWireCodec.ConsentResponse third = state.buildConsentResponse(key, 1);
        assertNotNull(third);
        state.noteConsentResponseSent(third.requestId(), third.consentId());
        assertTrue(
                state.handleBytes(
                        frame(
                                new LifeWireCodec.ActionResult(
                                        2L, 2L, third.requestId(), 1, "CONSENT_APPROVED", 1L, false, "")),
                        2_300L));
        assertTrue(state.isConsentLocallyResolved("con-1"));
        state.onWorldChanged(3L, WORLD_B, 3L);
        assertFalse(
                state.isConsentLocallyResolved("con-1"),
                "a consent generation change must clear locally resolved ids");
    }

    // ---------- LIFE_HUD base width (542x360 must clear the hotbar at x=180) ----------

    @Test
    void lifeHudBaseWidthKeepsDefaultRectClearOfHotbar() {
        assertEquals(200, LifeHudOverlay.LIFE_HUD_BASE_W);
        assertArrayEquals(new int[] {200, 46}, LifeHudOverlay.measureBase());

        // User-confirmed LIFE_HUD defaults stay unchanged.
        var cfg = HudPart.LIFE_HUD.defaultConfig();
        assertEquals(0.85f, cfg.scale(), 0.0001f);
        assertEquals(0.92f, cfg.opacity(), 0.0001f);
        assertEquals(0.01f, cfg.xRatio(), 0.0001f);
        assertEquals(0.99f, cfg.yRatio(), 0.0001f);

        var rect = CombatHudLayout.computeRect(542, 360, LifeHudOverlay.LIFE_HUD_BASE_W, 46, cfg);
        assertEquals(170, rect.width());
        assertEquals(8, rect.x());
        assertEquals(178, rect.x() + rect.width());
        assertTrue(rect.x() + rect.width() < 180, "default LIFE_HUD must not overlap the hotbar");

        // Proportional subdivision still fits the narrower (200px) base box.
        LifeHudLayoutMath.HudRects parts = LifeHudLayoutMath.subdivide(new Rect(0, 0, 200, 46));
        assertTrue(parts.mainBadge().right() <= 200);
        assertTrue(parts.skillSlot1().right() <= 200);
        assertTrue(parts.skillSlot2().width() > 0 && parts.skillSlot2().right() <= 200);
        assertTrue(parts.pinnedLine().width() == 200);
    }

    // ---------- VFX ----------

    @Test
    void vfxSonarAndWandSyncToPreviewAndExpireByTtl() {
        assertTrue(
                state.handleBytes(
                        frame(
                                new LifeWireCodec.SonarPoints(
                                        1L, 1L, 1L, WORLD_A, 15_000,
                                        List.of(new LifeWireCodec.SonarPoint(10, 64, -5, 2)))),
                        3_000L));
        assertTrue(state.vfxPreview().sonarVisible(3_000L));
        assertEquals(2, state.vfxPreview().sonarPoints().get(0).sonarTierWire());
        assertEquals(-5, state.vfxPreview().sonarPoints().get(0).z());

        assertTrue(
                state.handleBytes(
                        frame(
                                new LifeWireCodec.WandGhost(
                                        1L, 1L, 2L, WORLD_A, 2_000, 0,
                                        List.of(new LifeWireCodec.WandCell(10, 64, -5, 1)))),
                        3_000L));
        assertTrue(state.vfxPreview().wandVisible(3_000L));
        assertEquals(1, state.vfxPreview().wandCells().get(0).wandCellStatusWire());

        state.tick(5_000L);
        assertFalse(state.vfxPreview().wandVisible(5_000L), "wand TTL 2000ms must expire");
        assertTrue(state.vfxPreview().sonarVisible(5_000L));

        state.tick(18_000L);
        assertFalse(state.vfxPreview().sonarVisible(18_000L), "sonar TTL 15000ms must expire");
        assertFalse(state.vfxPreview().visible(18_000L));
    }

    @Test
    void vfxWorldMismatchClearsPreview() {
        assertTrue(
                state.handleBytes(
                        frame(
                                new LifeWireCodec.SonarPoints(
                                        1L, 1L, 1L, WORLD_A, 15_000,
                                        List.of(new LifeWireCodec.SonarPoint(1, 64, 1, 0)))),
                        1_000L));
        assertTrue(state.vfxPreview().sonarVisible(1_000L));
        assertFalse(
                state.handleBytes(
                        frame(
                                new LifeWireCodec.SonarPoints(
                                        1L, 1L, 2L, WORLD_B, 15_000,
                                        List.of(new LifeWireCodec.SonarPoint(2, 64, 2, 0)))),
                        2_000L));
        assertFalse(
                state.vfxPreview().sonarVisible(2_000L),
                "unknown-world VFX must not stay drawable");
    }

    // ---------- FLK builders ----------

    @Test
    void questMilestoneAndSettingBuildersEncodeCleanly() {
        feedSamplePage();

        LifeWireCodec.QuestClaim claim = state.buildQuestClaim(0);
        assertNotNull(claim);
        assertEquals(1L, claim.sessionGen());
        assertEquals(1L, claim.worldTransitionGen());
        assertEquals(3L, claim.expectedVersion());
        assertEquals(DAY_KEY, claim.dayKey());
        assertEquals(0, claim.slot());
        assertEquals(1, claim.questDefVersion());
        assertEquals(1L, claim.targetVersion());
        assertTrue(REQUEST_ID.matcher(claim.requestId()).matches());
        frame(claim);

        LifeWireCodec.QuestReroll reroll = state.buildQuestReroll(1);
        assertNotNull(reroll);
        assertTrue(reroll.confirmDiscardProgress());
        frame(reroll);

        LifeWireCodec.MilestoneClaim milestone = state.buildMilestoneClaim(0, 10);
        assertNotNull(milestone);
        frame(milestone);
        assertEquals(null, state.buildMilestoneClaim(0, 11));

        assertNotNull(state.buildToggleSetting(1, 0));
        assertEquals(null, state.buildToggleSetting(1, 2));
        assertNotNull(state.buildToggleSetting(2, 2));
        assertEquals(null, state.buildToggleSetting(2, 3));
        assertNotNull(state.buildToggleSetting(4, -1));
        frame(state.buildToggleSetting(4, 2));

        assertEquals(null, state.buildAssignSkill(0, 2, 1), "slot2 locked below Lv25");
        LifeWireCodec.AssignSkill assign = state.buildAssignSkill(0, 1, 1);
        assertNotNull(assign);
        frame(assign);

        LifeWireCodec.SwitchMainJobs switchJobs = state.buildSwitchMainJobs(List.of(3, 0, 3));
        assertNotNull(switchJobs);
        assertEquals(List.of(0, 3), switchJobs.jobIds());
        assertEquals(DAY_KEY, switchJobs.targetDayKey());
        frame(switchJobs);
    }

    @Test
    void syncStateRequestBuilderUsesCurrentGeneration() {
        feedSamplePage();
        LifeWireCodec.SyncStateRequest sync = state.buildSyncStateRequest(1);
        assertNotNull(sync);
        assertEquals(1, sync.syncScope());
        frame(sync);
        assertEquals(null, state.buildSyncStateRequest(9));
    }

    @Test
    void consentPromptBeforeAnyPageAllowsRecoverySyncWithVersionZero() {
        // No generation confirmed and no page adopted yet: no sync (and no other FLK1).
        assertEquals(null, state.buildSyncStateRequest(1));
        assertEquals(null, state.buildToggleSetting(1, 1));

        // A consent prompt opening the screen first confirms the generation via
        // ensurePageWorld but adopts no page; the recovery sync must still build.
        assertTrue(state.handleBytes(frame(sampleConsentPrompt()), 1_000L));
        assertTrue(state.screenModel().roster().isEmpty(), "no STATE_PAGE adopted yet");
        assertEquals(0L, state.expectedVersion());

        LifeWireCodec.SyncStateRequest sync = state.buildSyncStateRequest(1);
        assertNotNull(sync, "confirmed generation alone must allow the recovery sync");
        assertEquals(1L, sync.sessionGen());
        assertEquals(1L, sync.worldTransitionGen());
        assertEquals(1, sync.syncScope());
        assertEquals(0L, sync.expectedVersion(), "no page held -> expectedVersion 0");
        assertTrue(REQUEST_ID.matcher(sync.requestId()).matches());

        // The built request round-trips as a decodable FLK1 SyncStateRequest.
        LifeWireCodec.WireMessage decoded = LifeWireCodec.decode(frame(sync));
        assertTrue(decoded instanceof LifeWireCodec.SyncStateRequest);
        LifeWireCodec.SyncStateRequest decodedSync = (LifeWireCodec.SyncStateRequest) decoded;
        assertEquals(1L, decodedSync.sessionGen());
        assertEquals(1L, decodedSync.worldTransitionGen());
        assertEquals(0L, decodedSync.expectedVersion());
        assertEquals(1, decodedSync.syncScope());
        assertEquals(sync.requestId(), decodedSync.requestId());

        // Page-dependent builders keep the stricter adopted-page gate.
        assertEquals(null, state.buildToggleSetting(1, 1));
        assertEquals(null, state.buildQuestClaim(0));
    }

    @Test
    void syncStateRequestNullAfterResetAndLevelChangeUntilNewGeneration() {
        assertTrue(state.handleBytes(frame(sampleConsentPrompt()), 1_000L));
        assertNotNull(state.buildSyncStateRequest(1));

        state.reset();
        assertEquals(null, state.buildSyncStateRequest(1), "disconnect reset confirms no generation");

        assertTrue(state.handleBytes(frame(sampleConsentPrompt()), 1_100L));
        assertNotNull(state.buildSyncStateRequest(1));

        state.clearForLevelChange();
        assertEquals(null, state.buildSyncStateRequest(1), "level-change reset confirms no generation");
        assertFalse(
                state.handleBytes(frame(sampleConsentPrompt()), 1_200L),
                "barriered old-generation prompt must be rejected");
        assertEquals(
                null,
                state.buildSyncStateRequest(1),
                "a rejected old-generation frame must not confirm the generation");
    }

    @Test
    void authoritativeWorldConfirmationAloneAllowsRecoverySync() {
        assertEquals(null, state.buildSyncStateRequest(1));
        state.onWorldChanged(1L, WORLD_A, 1L);
        LifeWireCodec.SyncStateRequest sync = state.buildSyncStateRequest(1);
        assertNotNull(sync, "authoritatively confirmed generation allows sync without a page");
        assertEquals(1L, sync.sessionGen());
        assertEquals(1L, sync.worldTransitionGen());
        assertEquals(0L, sync.expectedVersion());
        frame(sync); // must encode cleanly
    }

    @Test
    void screenOpenedFromHubFlagRetainedAcrossCloseAndClearedByResets() {
        assertFalse(state.wasScreenOpenedFromHub());
        state.noteScreenOpenedFromHub(true);
        assertTrue(state.wasScreenOpenedFromHub());

        // Close/open bookkeeping must not drop the return-path fact: a reopen with
        // no active screen inherits the hub parent from it.
        state.noteScreenOpened();
        state.noteScreenClosed();
        assertTrue(state.wasScreenOpenedFromHub(), "manual close must retain the hub-parent fact");

        state.reset();
        assertFalse(state.wasScreenOpenedFromHub(), "disconnect reset must clear it");

        state.noteScreenOpenedFromHub(true);
        state.clearForLevelChange();
        assertFalse(state.wasScreenOpenedFromHub(), "level-change reset must clear it");

        state.noteScreenOpenedFromHub(true);
        state.onWorldChanged(1L, WORLD_A, 1L);
        assertFalse(
                state.wasScreenOpenedFromHub(),
                "a page-generation change must clear the stale hub-parent fact");
    }

    // ---------- level-change reset + screen reopen (C-P1-3 / D-P1-1) ----------

    @Test
    void clearForLevelChangeFullyResetsAndBlocksOldGenerationFrames() {
        feedSamplePage();
        assertTrue(state.handleBytes(frame(sampleHudSnapshot(1L)), 2_000L));
        assertTrue(
                state.handleBytes(
                        frame(
                                new LifeWireCodec.SonarPoints(
                                        1L, 1L, 1L, WORLD_A, 15_000,
                                        List.of(new LifeWireCodec.SonarPoint(10, 64, -5, 2)))),
                        2_000L));
        assertTrue(state.handleBytes(frame(sampleConsentPrompt()), 2_100L));
        LifeWireCodec.ActionResult result =
                new LifeWireCodec.ActionResult(1L, 1L, "req-clear", 1, "OK", 4L, true, "完了");
        assertTrue(state.handleBytes(frame(result), 2_200L));
        state.noteScreenOpened();
        state.noteScreenClosed();
        assertTrue(state.wasScreenManuallyClosed());

        state.clearForLevelChange();

        assertEquals(LifeScreenModel.EMPTY, state.screenModel());
        assertTrue(state.screenModel().roster().isEmpty());
        assertEquals(0L, state.expectedVersion());
        assertTrue(state.lastActionResult().isEmpty());
        assertEquals("", state.lastActionMessage());
        assertFalse(state.isScreenOpen());
        assertFalse(state.isInputOpen());
        assertTrue(state.consentState().activeByBindingKey().isEmpty());
        assertTrue(state.hudClient().mains().isEmpty());
        assertTrue(state.hudClient().floats().isEmpty());
        assertFalse(state.isHudOpen(3_000L, false));
        assertFalse(state.vfxPreview().visible(3_000L));
        assertTrue(state.vfxPreview().sonarPoints().isEmpty());
        assertTrue(state.vfxPreview().wandCells().isEmpty());
        assertTrue(state.jobProgress(0).isEmpty());
        assertTrue(state.questRow(0).isEmpty());
        assertEquals(null, state.buildToggleSetting(1, 1));
        assertEquals(null, state.buildQuestClaim(0));
        assertEquals(null, state.buildSyncStateRequest(1));
        assertEquals(0L, state.pageSessionGen(), "known generations are zero-initialised");
        assertEquals(0L, state.pageWorldTransitionGen());
        assertFalse(state.isScreenVisible());
        assertFalse(
                state.wasScreenManuallyClosed(),
                "manual-close suppression must not carry into the next world");
        assertFalse(state.consumeScreenOpenRequest());

        // Delayed old-generation frames must not be adopted in the next world.
        assertFalse(state.handleBytes(frame(samplePage(1L, 1L, 3L, true)), 3_100L));
        assertEquals(LifeScreenModel.EMPTY, state.screenModel());
        LifeWireCodec.ActionResult oldResult =
                new LifeWireCodec.ActionResult(1L, 1L, "req-old", 1, "OK", 9L, true, "旧結果");
        assertFalse(state.handleBytes(frame(oldResult), 3_200L));
        assertTrue(state.lastActionResult().isEmpty());
        assertEquals(0L, state.expectedVersion());
        assertFalse(state.handleBytes(frame(sampleConsentPrompt()), 3_300L));
        assertTrue(state.consentState().activeByBindingKey().isEmpty());
        assertFalse(state.handleBytes(frame(sampleHudSnapshot(9L)), 3_400L));
        assertTrue(state.hudClient().mains().isEmpty());
        assertFalse(
                state.handleBytes(
                        frame(
                                new LifeWireCodec.SonarPoints(
                                        1L, 1L, 2L, WORLD_A, 15_000,
                                        List.of(new LifeWireCodec.SonarPoint(1, 64, 1, 0)))),
                        3_500L));
        assertFalse(state.vfxPreview().sonarVisible(3_500L));
        assertFalse(state.consumeScreenOpenRequest(), "old frames must not request reopen");

        // The first frame of the next (strictly newer) generation is adopted normally.
        assertTrue(state.handleBytes(frame(samplePage(1L, 2L, 4L, true)), 3_600L));
        assertEquals(4L, state.screenModel().stateVersion());
        assertEquals(7, state.screenModel().roster().size());
        assertTrue(state.consumeScreenOpenRequest());
        assertFalse(state.consumeScreenOpenRequest());
    }

    @Test
    void statePageResendAfterManualCloseRequestsReopenSameVersion() {
        feedSamplePage();
        assertTrue(state.consumeScreenOpenRequest(), "adoption must request opening");
        state.noteScreenOpened();
        assertTrue(state.isScreenVisible());
        assertFalse(state.wasScreenManuallyClosed());

        LifeClientNetworking.noteManualClose();
        assertFalse(state.isScreenVisible());
        assertTrue(state.wasScreenManuallyClosed());

        // /life again: the server resends the identical STATE_PAGE; the assembler
        // rejects the already-applied version, but the resend must reopen the screen.
        assertFalse(state.handleBytes(frame(samplePage(1L, 1L, 3L, true)), 2_000L));
        assertTrue(state.consumeScreenOpenRequest(), "valid resend must request reopen");
        assertFalse(state.consumeScreenOpenRequest());
        assertEquals(3L, state.screenModel().stateVersion());
        assertEquals(7, state.screenModel().roster().size());

        state.noteScreenOpened();
        assertTrue(state.isScreenVisible());
        assertFalse(state.wasScreenManuallyClosed());

        // A late ACTION_RESULT must never request opening.
        LifeWireCodec.ActionResult late =
                new LifeWireCodec.ActionResult(1L, 1L, "req-late", 1, "OK", 3L, true, "遅着");
        assertTrue(state.handleBytes(frame(late), 2_100L));
        assertFalse(state.consumeScreenOpenRequest());
    }

    @Test
    void staleGenerationAndOlderVersionDoNotRequestReopenAfterClose() {
        feedSamplePage();
        assertTrue(state.handleBytes(frame(samplePage(1L, 2L, 4L, true)), 1_500L));
        assertTrue(state.consumeScreenOpenRequest());
        state.noteScreenOpened();
        state.noteScreenClosed();

        assertFalse(
                state.handleBytes(frame(samplePage(1L, 1L, 9L, true)), 2_000L),
                "old world generation must be rejected");
        assertFalse(state.consumeScreenOpenRequest());
        assertFalse(
                state.handleBytes(frame(samplePage(1L, 2L, 3L, true)), 2_100L),
                "older stateVersion must be rejected");
        assertFalse(state.consumeScreenOpenRequest());
        assertEquals(4L, state.screenModel().stateVersion());
    }

    @Test
    void consentPromptRequestsOpenButStatusDoesNot() {
        feedSamplePage();
        assertTrue(state.consumeScreenOpenRequest());

        assertTrue(state.handleBytes(frame(sampleConsentPrompt()), 1_500L));
        assertTrue(state.consumeScreenOpenRequest(), "actionable prompt is an explicit trigger");

        LifeWireCodec.ConsentStatus approved =
                new LifeWireCodec.ConsentStatus(
                        1L, 1L, "con-1", 1L, 1L, CASTER, BENEFICIARY, 3, 2, 7, 1L, 2,
                        1_797_120_030_000L, 0L);
        assertTrue(state.handleBytes(frame(approved), 1_600L));
        assertFalse(state.consumeScreenOpenRequest(), "late status must not steal the screen");
    }

    // ---------- skill labels ----------

    @Test
    void skillLabelsCoverAllFourteenSkillsAndPassives() {
        assertEquals("鉱脈ソナー", LifeSkillLabels.skillName(0));
        assertEquals("旅団のキャンプ旗", LifeSkillLabels.skillName(13));
        assertEquals("―", LifeSkillLabels.skillName(14));
        assertEquals("フィールド修理", LifeSkillLabels.skillNameForSlot(3, 2));
        assertEquals("―", LifeSkillLabels.skillNameForSlot(7, 1));
        for (int job = 0; job <= 6; job++) {
            assertEquals(3, LifeSkillLabels.passiveNames(job).size());
            for (String name : LifeSkillLabels.passiveNames(job)) {
                assertFalse(name.isBlank());
            }
        }
        assertEquals(3, LifeSkillLabels.passiveNames(99).size());
        assertFalse(LifeSkillLabels.isSlot2Unlocked(24));
        assertTrue(LifeSkillLabels.isSlot2Unlocked(25));
        assertFalse(LifeSkillLabels.isEvolved(40, false));
        assertTrue(LifeSkillLabels.isEvolved(40, true));
        assertEquals(7, LifeSkillLabels.resolvedSkillId(3, 1));
        assertEquals(-1, LifeSkillLabels.resolvedSkillId(7, 0));
    }

    @Test
    void weeklyRowTextKeepsFullJobNameProgressAndClaimStateInTwoShortLines() {
        // Line 1 keeps the full job name (also the longest one).
        assertEquals(
                "農林料理師",
                LifeSkillLabels.weeklyRowText("農林料理師", 2, 1, 2_000).jobLine());
        assertEquals(
                "採掘師",
                LifeSkillLabels.weeklyRowText("採掘師", 1, 2, 0).jobLine());

        // Unchosen.
        assertEquals(
                "未選択", LifeSkillLabels.weeklyRowText("採掘師", 0, 0, 0).statusLine());

        // Boss-item delivery: delivered + claim state, no progress numbers.
        assertEquals(
                "①納品済 受取可",
                LifeSkillLabels.weeklyRowText("農林料理師", 1, 1, 0).statusLine());
        assertEquals(
                "①納品済 受取済",
                LifeSkillLabels.weeklyRowText("農林料理師", 1, 2, 0).statusLine());
        assertEquals(
                "①納品済", LifeSkillLabels.weeklyRowText("農林料理師", 1, 0, 0).statusLine());

        // JOB_XP: the /2,000 progress figure is always present in full.
        assertEquals(
                "②XP 1,900/2,000",
                LifeSkillLabels.weeklyRowText("採掘師", 2, 0, 1_900).statusLine());
        assertEquals(
                "②XP 2,000/2,000 受取可",
                LifeSkillLabels.weeklyRowText("農林料理師", 2, 1, 2_000).statusLine());
        assertEquals(
                "②XP 2,000/2,000 受取済",
                LifeSkillLabels.weeklyRowText("採掘師", 2, 2, 2_000).statusLine());

        // Every status line is short (<= 19 chars) and needs no ellipsis trim at
        // the ~131px base-size left text width; progress keeps "/2,000" intact.
        for (int choice = 0; choice <= 2; choice++) {
            for (int status = 0; status <= 2; status++) {
                LifeSkillLabels.WeeklyRowText text =
                        LifeSkillLabels.weeklyRowText("農林料理師", choice, status, 1_900);
                assertTrue(
                        text.statusLine().length() <= 19,
                        "status line too long for choice=" + choice + " status=" + status
                                + ": " + text.statusLine());
                assertFalse(text.statusLine().contains("…"), text.statusLine());
                if (choice == 2) {
                    assertTrue(
                            text.statusLine().contains("/2,000"),
                            "progress figure must survive: " + text.statusLine());
                }
            }
        }

        // Defensive degradation: blank job name and out-of-range choice.
        assertEquals("―", LifeSkillLabels.weeklyRowText(" ", 0, 0, 0).jobLine());
        assertEquals(
                "未選択", LifeSkillLabels.weeklyRowText("採掘師", 9, 0, 0).statusLine());
    }

    @Test
    void vfxRendererColorsAreDistinctPerTierAndStatus() {
        int previous = -1;
        for (int tier = 0; tier <= 3; tier++) {
            int argb = LifeVfxWorldRenderer.sonarArgb(tier);
            assertEquals(200, (argb >>> 24) & 0xFF);
            assertTrue(argb != previous, "sonar tier colors must differ");
            previous = argb;
        }
        assertTrue(LifeVfxWorldRenderer.wandArgb(0) != LifeVfxWorldRenderer.wandArgb(1));
        assertTrue(LifeVfxWorldRenderer.wandArgb(1) != LifeVfxWorldRenderer.wandArgb(2));
    }
}
