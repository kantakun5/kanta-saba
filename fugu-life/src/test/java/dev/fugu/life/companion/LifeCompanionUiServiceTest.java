package dev.fugu.life.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dev.fugu.api.skill.LifeSkillService.LifeJobKey;
import dev.fugu.life.core.LifeHudSyncState;
import dev.fugu.life.core.LifeStatePageAssembler;
import dev.fugu.life.core.LifeVfxSyncState;
import dev.fugu.life.core.LifeWireCodec;
import dev.fugu.life.ledger.LifeClock;
import dev.fugu.life.quest.QuestSetIntegrityEvaluator;
import dev.fugu.life.quest.QuestSetRepository;

/** Wave 3 Lane 4a: fixture seeding, state-page assembly, HUD/VFX sync, sessions. */
class LifeCompanionUiServiceTest {

    @TempDir
    Path tempDir;

    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID WORLD = UUID.fromString("00000000-0000-4000-8000-000000000010");
    private static final UUID WORLD2 = UUID.fromString("00000000-0000-4000-8000-000000000011");
    private static final String DAY = "2026-12-13";
    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00+09:00");

    private LifeCompanionUiService service;

    @BeforeEach
    void setUp() throws Exception {
        service = new LifeCompanionUiService(
                tempDir.resolve("life.db"), new LifeClock(T0), true);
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

    @Test
    void fixtureSeedsProfileJobsAndQuestSetAcceptedByAssemblerAndEvaluator() throws Exception {
        SessionGens gens = service.onPlayerSession(PLAYER, WORLD);
        assertEquals(1L, gens.sessionGen());
        assertEquals(1L, gens.worldTransitionGen());

        // Read-only path before bootstrap: unavailable and writes nothing.
        assertThrows(UiStateUnavailableException.class, () -> service.encodeStatePages(PLAYER));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_profiles WHERE player_uuid='"
                + PLAYER + "'"));

        LifeCompanionUiService.OpenUiResult opened = service.openUi(PLAYER);
        assertTrue(opened.success(), opened.reasonCode());
        assertEquals(1L, opened.stateVersion());
        assertEquals(1, opened.frames().size());
        assertEquals(PLAYER, opened.frames().get(0).recipientId());

        List<byte[]> pages = service.encodeStatePages(PLAYER);
        assertEquals(1, pages.size());
        LifeWireCodec.StatePage page =
                (LifeWireCodec.StatePage) LifeWireCodec.decode(pages.get(0));
        assertEquals(1L, page.sessionGen());
        assertEquals(1L, page.worldTransitionGen());
        assertEquals(1L, page.stateVersion());
        assertEquals(0, page.pageIndex());
        assertEquals(1, page.pageCount());
        assertEquals(List.of(1, 2, 3, 5, 6, 7, 8, 9),
                page.entries().stream().map(LifeWireCodec.SectionEntry::sectionKind).toList());

        LifeWireCodec.ProfileHeader header =
                (LifeWireCodec.ProfileHeader) page.entries().get(0).payload();
        assertEquals(DAY, header.dayKey());
        assertFalse(header.freeSwitchUsedToday());
        assertEquals(List.of(), header.mainJobIds());
        assertEquals(0L, header.dailyGrossMinor());
        assertEquals(0L, header.dailyTaxMinor());
        assertEquals(0, header.taxTier());
        assertFalse(header.hasPendingSwitch());

        LifeWireCodec.JobProgressList jobs =
                (LifeWireCodec.JobProgressList) page.entries().get(1).payload();
        assertEquals(7, jobs.rows().size());
        for (int i = 0; i < 7; i++) {
            LifeWireCodec.JobProgressRow row = jobs.rows().get(i);
            assertEquals(i, row.jobId());
            assertEquals(1, row.level());
            assertEquals(1, row.rankTier());
            assertEquals(0L, row.xpInLevel());
            assertEquals(120L, row.xpToNext());
            assertFalse(row.slot2Unlocked());
        }

        LifeWireCodec.QuestList quests =
                (LifeWireCodec.QuestList) page.entries().get(2).payload();
        assertFalse(quests.dailyRerollUsed());
        assertEquals(-1, quests.rerolledSlot());
        assertEquals(3, quests.rows().size());
        assertQuest(quests.rows().get(0), 0, 10, 100_000L, 250L, "b_");
        assertQuest(quests.rows().get(1), 1, 5, 250_000L, 600L, "i_");
        assertQuest(quests.rows().get(2), 2, 3, 400_000L, 1_200L, "e_");

        LifeWireCodec.MilestoneList milestones =
                (LifeWireCodec.MilestoneList) page.entries().get(3).payload();
        assertEquals(42, milestones.rows().size());
        assertEquals(150_000L, milestones.rows().get(0).rewardMinor());
        assertEquals(0, milestones.rows().get(0).milestoneStatus());

        LifeWireCodec.SettingsAndFlags settings =
                (LifeWireCodec.SettingsAndFlags) page.entries().get(4).payload();
        assertTrue(settings.hudEnabled());
        assertEquals(0, settings.wandPreviewMode());
        assertFalse(settings.autoConsentDeny());
        assertEquals(-1, settings.pinnedQuestSlot());
        assertEquals(0L, settings.featureFlagsMask());

        // B-283 sections: mastery zero-filled 7 rows, no weekly trials (no mains),
        // empty codex masks; week key is the Monday of the business week.
        LifeWireCodec.MasteryList mastery =
                (LifeWireCodec.MasteryList) page.entries().get(5).payload();
        assertEquals(7, mastery.rows().size());
        for (int i = 0; i < 7; i++) {
            assertEquals(i, mastery.rows().get(i).jobId());
            assertEquals(0L, mastery.rows().get(i).masteryXp());
            assertEquals(0, mastery.rows().get(i).masteryRank());
            assertEquals(0, mastery.rows().get(i).proofCount());
        }
        LifeWireCodec.WeeklyTrialList trials =
                (LifeWireCodec.WeeklyTrialList) page.entries().get(6).payload();
        assertEquals("2026-12-07", trials.weekKey());
        assertTrue(trials.rows().isEmpty(), trials.rows().toString());
        LifeWireCodec.CodexList codex =
                (LifeWireCodec.CodexList) page.entries().get(7).payload();
        assertEquals(7, codex.rows().size());
        for (int i = 0; i < 7; i++) {
            assertEquals(i, codex.rows().get(i).jobId());
            assertEquals(0, codex.rows().get(i).slotMask());
        }

        String player = PLAYER.toString();
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_profiles WHERE player_uuid='"
                + player + "'"));
        assertEquals(1L, queryLong("SELECT state_version FROM life_profiles "
                + "WHERE player_uuid='" + player + "'"));
        assertEquals(7L, queryLong("SELECT COUNT(*) FROM life_job_progress "
                + "WHERE player_uuid='" + player + "'"));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_request_journal "
                + "WHERE player_uuid='" + player + "' AND request_id='qgen:" + DAY + "'"));
        // qgen journal carries the real version transition 0 -> 1 (seed bump).
        assertEquals(0L, queryLong("SELECT prev_state_version FROM life_request_journal "
                + "WHERE player_uuid='" + player + "' AND request_id='qgen:" + DAY + "'"));
        assertEquals(1L, queryLong("SELECT post_state_version FROM life_request_journal "
                + "WHERE player_uuid='" + player + "' AND request_id='qgen:" + DAY + "'"));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_clock_state "
                + "WHERE singleton_id=1 AND max_day_key='" + DAY + "'"));

        QuestSetRepository.Snapshot snapshot =
                QuestSetRepository.loadSnapshot(service.engine(), player, DAY);
        QuestSetIntegrityEvaluator.Evaluation evaluation = QuestSetIntegrityEvaluator.evaluate(
                snapshot.set(), snapshot.slots(), snapshot.qgenJournal(),
                snapshot.rerollJournals(),
                version -> version == 1
                        ? Optional.of(LifeCompanionUiService.verificationCatalog())
                        : Optional.empty());
        assertEquals(QuestSetIntegrityEvaluator.IntegrityStatus.VALID, evaluation.status(),
                evaluation.corruptionReasons().toString());
        assertEquals(LifeCompanionUiService.verificationCatalogFingerprint(),
                snapshot.set().catalogFingerprintSha256());

        LifeStatePageAssembler assembler = new LifeStatePageAssembler();
        assembler.onWorldChanged(1L, WORLD, 1L);
        assertTrue(assembler.onStatePage(pages.get(0), 1_000L));
        assertEquals(LifeStatePageAssembler.SyncState.SYNCED, assembler.syncState());
        assertTrue(assembler.isDisplayOpen());
    }

    private static void assertQuest(LifeWireCodec.QuestRow row, int slot, int goal,
                                    long rewardMinor, long rewardXp, String prefix) {
        assertEquals(slot, row.slot());
        assertEquals(slot, row.tier());
        assertEquals(goal, row.goal());
        assertEquals(0, row.progress());
        assertEquals(rewardMinor, row.rewardMinor());
        assertEquals(rewardXp, row.rewardXp());
        assertEquals(0, row.questStatus());
        assertTrue(row.templateId().startsWith(prefix), row.templateId());
    }

    @Test
    void fixtureDisabledSeedsProductionCatalogOnOpenUi() throws Exception {
        try (LifeCompanionUiService noFixture = new LifeCompanionUiService(
                tempDir.resolve("nofixture.db"), new LifeClock(T0), false)) {
            noFixture.onPlayerSession(PLAYER, WORLD);
            // Read-only paths before bootstrap still fabricate nothing.
            UiStateUnavailableException thrown = assertThrows(UiStateUnavailableException.class,
                    () -> noFixture.encodeStatePages(PLAYER));
            assertEquals("UI_STATE_NOT_AVAILABLE", thrown.reasonCode());
            assertTrue(thrown.getMessage().contains("UI 状態未提供（依頼カタログ未設定）"),
                    thrown.getMessage());
            assertThrows(UiStateUnavailableException.class,
                    () -> noFixture.encodeHudSnapshot(PLAYER));
            assertEquals(0L, queryLongIn(noFixture,
                    "SELECT COUNT(*) FROM life_daily_quest_sets WHERE player_uuid='"
                            + PLAYER + "'"));
            assertEquals(0L, queryLongIn(noFixture,
                    "SELECT COUNT(*) FROM life_profiles WHERE player_uuid='" + PLAYER + "'"));
            assertEquals(0L, queryLongIn(noFixture,
                    "SELECT COUNT(*) FROM life_request_journal WHERE player_uuid='"
                            + PLAYER + "'"));
            assertEquals(0L, queryLongIn(noFixture,
                    "SELECT COUNT(*) FROM life_clock_state"));

            // B-245b: fixture off still seeds production catalog v1 on openUi.
            LifeCompanionUiService.OpenUiResult opened = noFixture.openUi(PLAYER);
            assertTrue(opened.success(), opened.reasonCode());
            assertEquals(1L, opened.stateVersion());
            assertEquals(1, opened.frames().size());
            assertEquals(1, noFixture.encodeStatePages(PLAYER).size());
            assertEquals(1L, queryLongIn(noFixture,
                    "SELECT COUNT(*) FROM life_daily_quest_sets WHERE player_uuid='"
                            + PLAYER + "' AND quest_def_version=1 AND tax_policy_version='v1'"));
            assertEquals(3L, queryLongIn(noFixture,
                    "SELECT COUNT(*) FROM life_daily_quests WHERE player_uuid='" + PLAYER + "'"));
            assertEquals(1L, queryLongIn(noFixture,
                    "SELECT COUNT(*) FROM life_profiles WHERE player_uuid='" + PLAYER + "'"));
            assertEquals(7L, queryLongIn(noFixture,
                    "SELECT COUNT(*) FROM life_job_progress WHERE player_uuid='" + PLAYER + "'"));
            assertEquals(1L, queryLongIn(noFixture,
                    "SELECT COUNT(*) FROM life_request_journal WHERE player_uuid='"
                            + PLAYER + "' AND request_id='qgen:" + DAY + "'"));
            assertEquals(1L, queryLongIn(noFixture,
                    "SELECT COUNT(*) FROM life_clock_state WHERE singleton_id=1"));

            // Second openUi is a no-op seed-wise (no extra qgen / version bump).
            LifeCompanionUiService.OpenUiResult again = noFixture.openUi(PLAYER);
            assertTrue(again.success());
            assertEquals(1L, again.stateVersion());
            assertEquals(1L, queryLongIn(noFixture,
                    "SELECT COUNT(*) FROM life_request_journal WHERE player_uuid='"
                            + PLAYER + "' AND request_id='qgen:" + DAY + "'"));
        }
    }

    private static long queryLongIn(LifeCompanionUiService target, String sql) throws Exception {
        return target.engine().read(conn -> {
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                return rs.next() ? rs.getLong(1) : -1L;
            }
        }).get();
    }

    @Test
    void hudSnapshotAndClearSyncMonotonically() {
        service.onPlayerSession(PLAYER, WORLD);
        assertTrue(service.openUi(PLAYER).success());
        LifeWireCodec.HudSnapshot snapshot = (LifeWireCodec.HudSnapshot) LifeWireCodec.decode(
                service.encodeHudSnapshot(PLAYER));
        assertEquals(1L, snapshot.seq());
        assertEquals(List.of(), snapshot.mains());
        assertEquals(List.of(), snapshot.cooldowns());
        assertFalse(snapshot.hasPinnedQuest());

        LifeHudSyncState hud = new LifeHudSyncState();
        hud.onWorldChanged(1L, WORLD, 1L);
        assertTrue(hud.onHudSnapshot(snapshot));
        assertEquals(LifeHudSyncState.HudSyncState.SYNCED, hud.syncState());
        assertTrue(hud.isHudOpen());

        LifeWireCodec.HudClear clear = (LifeWireCodec.HudClear) LifeWireCodec.decode(
                service.encodeHudClear(PLAYER, 1));
        assertEquals(2L, clear.seq());
        assertTrue(hud.onHudClear(clear));
        assertFalse(hud.isHudOpen());

        assertThrows(IllegalArgumentException.class, () -> service.encodeHudClear(PLAYER, 5));
    }

    @Test
    void vfxSonarWandAndClearAreAcceptedWithSharedSequence() {
        service.onPlayerSession(PLAYER, WORLD);
        LifeVfxSyncState vfx = new LifeVfxSyncState();
        vfx.onWorldChanged(1L, WORLD, 1L);

        LifeWireCodec.SonarPoints sonar = (LifeWireCodec.SonarPoints) LifeWireCodec.decode(
                service.encodeVfxSonar(PLAYER,
                        List.of(new LifeWireCodec.SonarPoint(1, 2, 3, 1)), 5_000).get(0));
        assertEquals(1L, sonar.vfxSeq());
        assertEquals(WORLD, sonar.worldId());
        assertTrue(vfx.onSonarPoints(sonar, 1_000L));
        assertTrue(vfx.sonarActive());

        LifeWireCodec.WandGhost wand = (LifeWireCodec.WandGhost) LifeWireCodec.decode(
                service.encodeWandGhost(PLAYER,
                        List.of(new LifeWireCodec.WandCell(0, 64, 0, 0)), 3_000, 1).get(0));
        assertEquals(2L, wand.vfxSeq());
        assertTrue(vfx.onWandGhost(wand, 1_000L));
        assertTrue(vfx.wandActive());

        LifeWireCodec.VfxClear clear = (LifeWireCodec.VfxClear) LifeWireCodec.decode(
                service.encodeVfxClear(PLAYER, 0).get(0));
        assertEquals(3L, clear.vfxSeq());
        assertTrue(vfx.onVfxClear(clear));
        assertFalse(vfx.sonarActive());
        assertFalse(vfx.wandActive());

        assertThrows(RuntimeException.class, () -> service.encodeVfxSonar(PLAYER,
                List.of(new LifeWireCodec.SonarPoint(1, 2, 3, 1)), 15_001));
    }

    @Test
    void readOnlyEncodePathsWriteNothingWhenUnbootstrapped() throws Exception {
        service.onPlayerSession(PLAYER, WORLD);
        assertThrows(UiStateUnavailableException.class, () -> service.encodeStatePages(PLAYER));
        assertThrows(UiStateUnavailableException.class, () -> service.encodeHudSnapshot(PLAYER));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_profiles WHERE player_uuid='"
                + PLAYER + "'"));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_job_progress WHERE player_uuid='"
                + PLAYER + "'"));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_daily_quest_sets "
                + "WHERE player_uuid='" + PLAYER + "'"));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_request_journal "
                + "WHERE player_uuid='" + PLAYER + "'"));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_clock_state"));
    }

    @Test
    void openUiDuringClockRegressionWritesNothing() throws Exception {
        LifeClock mutable = new LifeClock(T0);
        UUID other = UUID.fromString("00000000-0000-4000-8000-000000000003");
        try (LifeCompanionUiService local = new LifeCompanionUiService(
                tempDir.resolve("regress.db"), mutable, true)) {
            local.onPlayerSession(PLAYER, WORLD);
            assertTrue(local.openUi(PLAYER).success());
            mutable.set(Instant.parse("2026-12-12T10:00:00+09:00"));
            LifeCompanionUiService.OpenUiResult blocked = local.openUi(PLAYER);
            assertFalse(blocked.success());
            assertEquals("CLOCK_REGRESSION_BLOCKED", blocked.reasonCode());
            assertEquals(1L, blocked.stateVersion());
            local.onPlayerSession(other, WORLD);
            LifeCompanionUiService.OpenUiResult blockedOther = local.openUi(other);
            assertFalse(blockedOther.success());
            assertEquals("CLOCK_REGRESSION_BLOCKED", blockedOther.reasonCode());
            assertEquals(0L, queryLongIn(local,
                    "SELECT COUNT(*) FROM life_profiles WHERE player_uuid='" + other + "'"));
            assertEquals(1L, queryLongIn(local,
                    "SELECT state_version FROM life_profiles WHERE player_uuid='"
                            + PLAYER + "'"));
            assertEquals(1L, queryLongIn(local,
                    "SELECT COUNT(*) FROM life_request_journal WHERE player_uuid='"
                            + PLAYER + "' AND request_id='qgen:" + DAY + "'"));
        }
    }

    @Test
    void milestoneStatusMainOnlyLevelsLockedForNonMainJobs() throws Exception {
        service.onPlayerSession(PLAYER, WORLD);
        assertTrue(service.openUi(PLAYER).success());
        // Job 0 (MINER) reached Lv100 as a non-main; job 1 (HARVESTER_CHEF) is the main to Lv100.
        assertTrue(service.activityService().adminSetJobLevel(PLAYER, LifeJobKey.MINER, 100));
        assertTrue(service.activityService().adminSetJobLevel(PLAYER, LifeJobKey.HARVESTER_CHEF, 100));
        service.engine().execute(conn -> {
            try (Statement st = conn.createStatement()) {
                st.executeUpdate("UPDATE life_profiles SET main_job_0=1 WHERE player_uuid='"
                        + PLAYER + "'");
            }
            return null;
        });

        LifeWireCodec.StatePage page = (LifeWireCodec.StatePage) LifeWireCodec.decode(
                service.encodeStatePages(PLAYER).get(0));
        LifeWireCodec.MilestoneList milestones =
                (LifeWireCodec.MilestoneList) page.entries().get(3).payload();
        assertEquals(42, milestones.rows().size());
        Map<String, Integer> statusByJobLevel = new HashMap<>();
        for (LifeWireCodec.MilestoneRow row : milestones.rows()) {
            statusByJobLevel.put(row.jobId() + ":" + row.milestoneLevel(), row.milestoneStatus());
        }
        // Non-main reached Lv100: Lv10/25/40 claimable (1), Lv60/80/100 locked (0) under B-284.
        assertEquals(1, statusByJobLevel.get("0:10"));
        assertEquals(1, statusByJobLevel.get("0:25"));
        assertEquals(1, statusByJobLevel.get("0:40"));
        assertEquals(0, statusByJobLevel.get("0:60"));
        assertEquals(0, statusByJobLevel.get("0:80"));
        assertEquals(0, statusByJobLevel.get("0:100"));
        // Main reached Lv100: every milestone level claimable (1).
        for (int level : new int[] {10, 25, 40, 60, 80, 100}) {
            assertEquals(1, statusByJobLevel.get("1:" + level), "main milestone level=" + level);
        }
        // Unreached job (Lv1): every milestone still locked (0).
        for (int level : new int[] {10, 25, 40, 60, 80, 100}) {
            assertEquals(0, statusByJobLevel.get("2:" + level), "unreached milestone level=" + level);
        }
    }

    @Test
    void sessionAndWorldGenerationsFollowLifecycle() {
        assertEquals(new SessionGens(PLAYER, WORLD, 1L, 1L),
                service.onPlayerSession(PLAYER, WORLD));
        assertEquals(new SessionGens(PLAYER, WORLD, 1L, 1L),
                service.onPlayerSession(PLAYER, WORLD));
        assertEquals(1L, service.onWorldChanged(PLAYER, WORLD).worldTransitionGen());
        SessionGens moved = service.onWorldChanged(PLAYER, WORLD2);
        assertEquals(1L, moved.sessionGen());
        assertEquals(2L, moved.worldTransitionGen());
        assertEquals(2L, service.onWorldChanged(PLAYER, WORLD2).worldTransitionGen());
        SessionGens reset = service.resetPlayerSession(PLAYER, WORLD2);
        assertEquals(2L, reset.sessionGen());
        assertEquals(1L, reset.worldTransitionGen());
        assertEquals(reset, service.findSession(PLAYER).orElseThrow());
    }

    private LifeWireCodec.StatePage currentPage() throws Exception {
        List<byte[]> pages = service.encodeStatePages(PLAYER);
        assertEquals(1, pages.size());
        return (LifeWireCodec.StatePage) LifeWireCodec.decode(pages.get(0));
    }

    private static LifeWireCodec.WeeklyTrialList trialsOf(LifeWireCodec.StatePage page) {
        for (LifeWireCodec.SectionEntry entry : page.entries()) {
            if (entry.sectionKind() == 8) {
                return (LifeWireCodec.WeeklyTrialList) entry.payload();
            }
        }
        throw new AssertionError("no weekly trial section");
    }

    private static LifeWireCodec.CodexList codexOf(LifeWireCodec.StatePage page) {
        for (LifeWireCodec.SectionEntry entry : page.entries()) {
            if (entry.sectionKind() == 9) {
                return (LifeWireCodec.CodexList) entry.payload();
            }
        }
        throw new AssertionError("no codex section");
    }

    @Test
    void weeklySectionShowsVirtualLv100MainRowsAndPersistedRowsSorted() throws Exception {
        service.onPlayerSession(PLAYER, WORLD);
        assertTrue(service.openUi(PLAYER).success());
        // Unsorted input is normalised; BLACKSMITH stays Lv1, MINER becomes Lv100.
        assertTrue(service.adminSetMainJobs(PLAYER,
                List.of(LifeJobKey.BLACKSMITH, LifeJobKey.MINER)));
        assertTrue(service.activityService().adminSetJobLevel(PLAYER, LifeJobKey.MINER, 100));

        LifeWireCodec.WeeklyTrialList trials = trialsOf(currentPage());
        assertEquals("2026-12-07", trials.weekKey());
        assertEquals(1, trials.rows().size());
        LifeWireCodec.WeeklyTrialRow virtual = trials.rows().get(0);
        assertEquals(0, virtual.jobId());
        assertEquals(0, virtual.choice());
        assertEquals(0, virtual.status());
        assertEquals(0, virtual.progressXp());
        assertTrue(virtual.eligible());

        // A persisted (former-main style) trial is merged job-id ascending with
        // eligibility recomputed from the current mains/levels (BLACKSMITH Lv1 -> false).
        String player = PLAYER.toString();
        service.engine().execute(conn -> {
            try (java.sql.PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO life_weekly_trials(player_uuid, week_key, job_id, choice, status, "
                            + "delivered_kind, progress_xp, chosen_at_ms, completed_at_ms, claimed_at_ms) "
                            + "VALUES(?,?,?, 'JOB_XP', 'ACTIVE', NULL, 100, ?, NULL, NULL)")) {
                ps.setString(1, player);
                ps.setString(2, "2026-12-07");
                ps.setInt(3, 3);
                ps.setLong(4, T0.toEpochMilli());
                ps.executeUpdate();
            }
            dev.fugu.life.mastery.LifeMasteryRepository.ensureCollectionSlot(
                    conn, player, 0, 1, T0.toEpochMilli());
            return null;
        });
        LifeWireCodec.StatePage page = currentPage();
        trials = trialsOf(page);
        assertEquals(2, trials.rows().size());
        assertEquals(0, trials.rows().get(0).jobId());
        LifeWireCodec.WeeklyTrialRow persisted = trials.rows().get(1);
        assertEquals(3, persisted.jobId());
        assertEquals(2, persisted.choice());
        assertEquals(0, persisted.status());
        assertEquals(100, persisted.progressXp());
        assertFalse(persisted.eligible());

        LifeWireCodec.CodexList codex = codexOf(page);
        assertEquals(1 << 1, codex.rows().get(0).slotMask());
        assertEquals(0, codex.rows().get(3).slotMask());
    }

    @Test
    void adminGrantMasteryXpRequiresLv100AndWritesOneLedgerRow() throws Exception {
        service.onPlayerSession(PLAYER, WORLD);
        assertTrue(service.openUi(PLAYER).success());
        // Lv1: rejected without any mastery/ledger writes (grantxp Lv100 gate).
        assertFalse(service.adminGrantMasteryXp(PLAYER, LifeJobKey.MINER, 500L));
        assertFalse(service.adminGrantMasteryXp(PLAYER, LifeJobKey.MINER, 0L));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_mastery_progress "
                + "WHERE player_uuid='" + PLAYER + "'"));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_mastery_ledger "
                + "WHERE player_uuid='" + PLAYER + "'"));

        assertTrue(service.activityService().adminSetJobLevel(PLAYER, LifeJobKey.MINER, 100));
        assertTrue(service.adminGrantMasteryXp(PLAYER, LifeJobKey.MINER, 500L));
        assertEquals(500L, queryLong("SELECT mastery_xp FROM life_mastery_progress "
                + "WHERE player_uuid='" + PLAYER + "' AND job_id=0"));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_mastery_ledger "
                + "WHERE player_uuid='" + PLAYER + "' AND entry_kind='JOB_XP' "
                + "AND earned_job_xp=500 AND mastery_xp_delta=500"));
    }
}
