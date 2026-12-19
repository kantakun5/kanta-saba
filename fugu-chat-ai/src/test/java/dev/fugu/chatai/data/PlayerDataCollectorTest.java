package dev.fugu.chatai.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.chatai.consent.ConsentPolicy;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.money.Money;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlayerDataCollectorTest {

    private static final UUID PLAYER = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
    private static final String DAY = "2026-12-19";

    @Test
    void collectMergesLiveAndPersistentSections(@TempDir Path pluginsDir) throws Exception {
        writeLifeDb(pluginsDir);
        writeCombatYml(pluginsDir);
        writeRpgYml(pluginsDir);

        LivePlayerData live =
                new LivePlayerData(
                        PLAYER,
                        7L,
                        123_456L,
                        List.of(new PlayerDataSnapshot.JobLevel("Hunter", 5L, 40L, 60L)),
                        new PlayerDataSnapshot.AdvancementSummary(3, List.of("石のツルハシ")),
                        List.of(new PlayerDataSnapshot.MaterialCount("IRON_SWORD", 2L)));

        PlayerDataCollector collector =
                new PlayerDataCollector(pluginsDir, fakeBalanceAdapter(12_345L));
        PlayerDataSnapshot snapshot =
                collector.collect(
                        PLAYER,
                        live,
                        DAY,
                        Set.of(
                                ConsentPolicy.Category.BALANCE,
                                ConsentPolicy.Category.LIFE_JOBS,
                                ConsentPolicy.Category.LIFE_QUESTS,
                                ConsentPolicy.Category.COMBAT,
                                ConsentPolicy.Category.JOBS,
                                ConsentPolicy.Category.RPG,
                                ConsentPolicy.Category.ADVANCEMENTS,
                                ConsentPolicy.Category.INVENTORY));

        assertEquals(DAY, snapshot.dayKey());
        assertEquals(123_456L, snapshot.capturedAtMs());
        assertEquals(12_345L, snapshot.balanceMinor().value());
        assertTrue(snapshot.lifeJobs().available());
        assertEquals("採掘師", snapshot.lifeJobs().value().get(0).catalogName());
        assertTrue(snapshot.lifeQuests().available());
        assertEquals(3, snapshot.lifeQuests().value().slots().size());
        assertTrue(snapshot.lifeHistory().available());
        assertEquals(2, snapshot.lifeHistory().value().size());
        assertEquals("2026-12-18", snapshot.lifeHistory().value().get(0).dayKey());
        assertEquals(
                PlayerDataSnapshot.LifeQuestStatus.CLAIMED,
                snapshot.lifeHistory().value().get(0).status());
        assertEquals(
                PlayerDataSnapshot.LifeQuestStatus.COMPLETED,
                snapshot.lifeHistory().value().get(1).status());
        assertTrue(snapshot.combat().available());
        assertEquals("ハンター", snapshot.combat().value().jobCatalogName());
        assertTrue(snapshot.combatHunter().available());
        assertTrue(snapshot.jobsJobs().available());
        assertTrue(snapshot.rpg().available());
        assertEquals(12_000L, snapshot.rpg().value().lifetimeXp());
        assertTrue(snapshot.advancements().available());
        assertTrue(snapshot.inventoryMaterials().available());
        // Not needed categories stay unavailable without any read attempt.
        assertFalse(snapshot.fishing().available());
        assertFalse(snapshot.cooking().available());
        assertFalse(snapshot.raid().available());
        assertFalse(snapshot.hunt().available());

        String text =
                snapshot.formatForModel(
                        ConsentPolicy.Scope.LOCAL_VERIFIED,
                        Set.of(),
                        Set.of(ConsentPolicy.Category.values()));
        assertTrue(text.contains("12,345"), text);
        assertFalse(text.contains(PLAYER.toString()), "model text must not contain the UUID");
        assertTrue(text.contains("2026-12-18"), text);

        String externalText =
                snapshot.formatForModel(
                        ConsentPolicy.Scope.EXTERNAL,
                        Set.of(ConsentPolicy.Category.values()),
                        Set.of(ConsentPolicy.Category.values()));
        assertFalse(externalText.contains("過去の依頼履歴"), externalText);
        assertFalse(externalText.contains("2026-12-18"), externalText);
    }

    @Test
    void collectorSurvivesUnavailableCoreAndKeepsFileSections(@TempDir Path pluginsDir)
            throws Exception {
        // Patrol C-2: constructing the collector (and its default currency adapter) must
        // not link Core types; without a server/Core the balance section alone degrades.
        writeLifeDb(pluginsDir);
        PlayerDataCollector collector = new PlayerDataCollector(pluginsDir);
        PlayerDataSnapshot snapshot =
                collector.collect(
                        PLAYER,
                        null,
                        DAY,
                        Set.of(
                                ConsentPolicy.Category.BALANCE,
                                ConsentPolicy.Category.LIFE_JOBS,
                                ConsentPolicy.Category.LIFE_QUESTS));
        assertFalse(snapshot.balanceMinor().available());
        assertTrue(snapshot.lifeJobs().available());
        assertTrue(snapshot.lifeQuests().available());
        assertTrue(snapshot.lifeHistory().available());
    }

    @Test
    void collectWithoutNeededCategoriesReadsNothing(@TempDir Path pluginsDir) throws Exception {
        writeLifeDb(pluginsDir);
        writeCombatYml(pluginsDir);

        PlayerDataCollector collector = new PlayerDataCollector(pluginsDir);
        PlayerDataSnapshot snapshot =
                collector.collect(PLAYER, null, DAY, Set.of(ConsentPolicy.Category.RPG));
        assertFalse(snapshot.lifeJobs().available());
        assertFalse(snapshot.lifeQuests().available());
        assertFalse(snapshot.combat().available());
        // No FuguRpg files were written: unavailable, not an error.
        assertFalse(snapshot.rpg().available());
    }

    @Test
    void collectWithMissingStoresIsUnavailableNotZero(@TempDir Path pluginsDir) {
        PlayerDataCollector collector =
                new PlayerDataCollector(pluginsDir.resolve("missing")); 
        PlayerDataSnapshot snapshot =
                collector.collect(
                        PLAYER,
                        null,
                        DAY,
                        Set.of(
                                ConsentPolicy.Category.BALANCE,
                                ConsentPolicy.Category.LIFE_JOBS,
                                ConsentPolicy.Category.LIFE_QUESTS,
                                ConsentPolicy.Category.COMBAT,
                                ConsentPolicy.Category.RPG));
        assertFalse(snapshot.balanceMinor().available());
        assertFalse(snapshot.lifeJobs().available());
        assertFalse(snapshot.lifeQuests().available());
        assertFalse(snapshot.combat().available());
        assertFalse(snapshot.rpg().available());
    }

    @Test
    void collectNullPlayerIsEmptySnapshot(@TempDir Path pluginsDir) {
        PlayerDataCollector collector = new PlayerDataCollector(pluginsDir);
        PlayerDataSnapshot snapshot =
                collector.collect(null, null, DAY, Set.of(ConsentPolicy.Category.BALANCE));
        assertEquals(DAY, snapshot.dayKey());
        assertFalse(snapshot.balanceMinor().available());
        assertFalse(snapshot.rpg().available());
    }

    @Test
    void liveCaptureWithoutServerOrNullPlayerDegradesSafely() {
        LivePlayerData nullCapture = LivePlayerData.capture(null, 3L, 42L);
        assertNull(nullCapture.playerId());
        assertNull(nullCapture.jobsJobs());
        assertNull(nullCapture.advancements());
        assertNull(nullCapture.inventoryMaterials());

        LivePlayerData capture = LivePlayerData.capture(JobsDataReaderTest.fakePlayer(), 3L, 42L);
        assertEquals(PLAYER, capture.playerId());
        assertEquals(3L, capture.loginGeneration());
        // Jobs is absent without a server; L3b readers are isolated per section.
        assertNull(capture.jobsJobs());
    }

    private static CoreCurrencyAdapter fakeBalanceAdapter(long minor) {
        CurrencyService service =
                new CurrencyService() {
                    @Override
                    public CurrencyService.BalanceResult getBalance(
                            CurrencyService.BalanceRequest request) {
                        return CurrencyService.BalanceResult.ok(
                                Money.ofMinor(new CurrencyId("fugu_coin"), minor));
                    }

                    @Override
                    public CurrencyService.PostingResult postSourceReward(
                            CurrencyService.PostingRequest request) {
                        return CurrencyService.PostingResult.error(FuguErrorCode.INTERNAL);
                    }
                };
        ControlContext context = new ControlContext(new DeploymentId("test"), 1L);
        return new CoreCurrencyAdapter(
                "fugu_coin", () -> Optional.of(new CoreCurrencyAdapter.Resolved(service, context)));
    }

    private static void writeLifeDb(Path pluginsDir) throws Exception {
        Path dir = pluginsDir.resolve("FuguLife");
        Files.createDirectories(dir);
        Path db = dir.resolve("life.db");
        Class.forName("org.sqlite.JDBC");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db.toAbsolutePath());
                Statement st = conn.createStatement()) {
            st.execute(
                    "CREATE TABLE life_job_progress(player_uuid TEXT, job_id INTEGER, "
                            + "level INTEGER, xp_in_level INTEGER, total_xp INTEGER)");
            st.execute(
                    "CREATE TABLE life_daily_quest_sets(player_uuid TEXT, day_key TEXT, "
                            + "quarantined INTEGER)");
            st.execute(
                    "CREATE TABLE life_daily_quests(player_uuid TEXT, day_key TEXT, "
                            + "slot INTEGER, tier INTEGER, job_id INTEGER, "
                            + "initial_template_id TEXT, template_id TEXT, goal INTEGER, "
                            + "progress INTEGER, reward_minor INTEGER, reward_xp INTEGER, "
                            + "status INTEGER, quest_slot_version INTEGER)");
            st.execute(
                    "CREATE TABLE life_quest_claim_acceptances(player_uuid TEXT, day_key TEXT, "
                            + "slot INTEGER)");
            st.execute(
                    "INSERT INTO life_job_progress VALUES('"
                            + PLAYER
                            + "',0,10,100,2540)");
            st.execute(
                    "INSERT INTO life_daily_quest_sets VALUES('"
                            + PLAYER
                            + "','"
                            + DAY
                            + "',0)");
            insertQuest(st, DAY, 0, 0, 0, "b_miner_coal", 10L, 3L, 100_000L, 250L, 0);
            insertQuest(st, DAY, 1, 1, 3, "i_smith_repair", 5L, 5L, 250_000L, 600L, 1);
            insertQuest(st, DAY, 2, 2, 4, "e_alch_brew", 3L, 3L, 400_000L, 1_200L, 3);
            // Recent history rows (yesterday claimed, 6 days ago completed).
            insertQuest(st, "2026-12-18", 0, 0, 0, "b_miner_stone", 10L, 10L, 100_000L, 250L, 3);
            insertQuest(st, "2026-12-13", 1, 1, 3, "i_smith_iron", 5L, 5L, 250_000L, 600L, 1);
            st.execute(
                    "INSERT INTO life_quest_claim_acceptances VALUES('"
                            + PLAYER
                            + "','"
                            + DAY
                            + "',2)");
        }
    }

    private static void insertQuest(
            Statement st,
            String day,
            int slot,
            int tier,
            int jobId,
            String templateId,
            long goal,
            long progress,
            long rewardMinor,
            long rewardXp,
            int status)
            throws Exception {
        st.execute(
                "INSERT INTO life_daily_quests VALUES('"
                        + PLAYER
                        + "','"
                        + day
                        + "',"
                        + slot
                        + ","
                        + tier
                        + ","
                        + jobId
                        + ",'"
                        + templateId
                        + "','"
                        + templateId
                        + "',"
                        + goal
                        + ","
                        + progress
                        + ","
                        + rewardMinor
                        + ","
                        + rewardXp
                        + ","
                        + status
                        + ",0)");
    }

    private static void writeCombatYml(Path pluginsDir) throws Exception {
        Path dir = pluginsDir.resolve("FuguCombat");
        Files.createDirectories(dir);
        Files.writeString(
                dir.resolve("players.yml"),
                """
                players:
                  %s:
                    job: hunter
                    combat-xp: 600
                    job-xp:
                      hunter: 1600
                """.formatted(PLAYER),
                StandardCharsets.UTF_8);
    }

    private static void writeRpgYml(Path pluginsDir) throws Exception {
        Path dir = pluginsDir.resolve("FuguRpg");
        Files.createDirectories(dir);
        Files.writeString(
                dir.resolve("lifetime-xp.yml"), PLAYER + ": 12000\n", StandardCharsets.UTF_8);
        Files.writeString(
                dir.resolve("attack-tree.yml"),
                """
                players:
                  %s:
                  - ATK01
                  - ATK02
                """.formatted(PLAYER),
                StandardCharsets.UTF_8);
    }
}
