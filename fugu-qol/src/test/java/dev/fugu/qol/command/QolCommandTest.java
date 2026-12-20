package dev.fugu.qol.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.qol.ChunkActivationGuard;
import dev.fugu.qol.QolConfig;
import dev.fugu.qol.QolDatabase;
import dev.fugu.qol.feature.creeper.CreeperMetrics;
import dev.fugu.qol.feature.dragon.DragonCorePort;
import dev.fugu.qol.feature.dragon.DragonRewardsService;
import dev.fugu.qol.store.PlayerPrefsStore;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QolCommandTest {

    @TempDir Path tempDir;

    private QolDatabase db;
    private PlayerPrefsStore prefs;
    private final UUID playerUuid = UUID.randomUUID();

    @BeforeEach
    void openDb() throws Exception {
        db = new QolDatabase(tempDir.resolve("qol-cmd.db"));
        db.open();
        prefs = new PlayerPrefsStore(db);
    }

    @AfterEach
    void closeDb() {
        if (db != null) {
            db.onDisable(false);
        }
    }

    private QolCommand command(AtomicBoolean reloadCalled) {
        return new QolCommand(
                prefs,
                QolConfig::defaults,
                () -> db,
                null,
                ChunkActivationGuard::new,
                CreeperMetrics::new,
                null,
                () -> {
                    if (reloadCalled != null) {
                        reloadCalled.set(true);
                    }
                    return true;
                },
                () -> "deadbeef",
                () -> true,
                () -> "[]",
                null);
    }

    // ---- permission gates ----

    @Test
    void nonOpDiagRejected() {
        var fake = new FakeSenders.FakePlayer(playerUuid, false, Set.of());
        command(null).onCommand(fake.asPlayer(), null, "qol", new String[] {"diag", "metrics"});
        assertTrue(fake.joined().contains("コンソールまたは OP"), fake.joined());
        assertFalse(fake.joined().contains("\"queue_depth\""), fake.joined());
    }

    @Test
    void nonOpReloadRejectedAndCallbackNotInvoked() {
        var fake = new FakeSenders.FakePlayer(playerUuid, false, Set.of());
        AtomicBoolean called = new AtomicBoolean(false);
        command(called).onCommand(fake.asPlayer(), null, "qol", new String[] {"reload"});
        assertFalse(called.get());
        assertTrue(fake.joined().contains("OP または管理権限"), fake.joined());
    }

    @Test
    void consoleDiagAndReloadAllowed() {
        var console = new FakeSenders.FakeConsole();
        var sender = console.asConsole();
        AtomicBoolean called = new AtomicBoolean(false);
        QolCommand cmd = command(called);
        cmd.onCommand(sender, null, "qol", new String[] {"diag", "identity"});
        cmd.onCommand(sender, null, "qol", new String[] {"reload"});
        assertTrue(called.get());
        assertTrue(console.joined().contains("\"boot_id\""), console.joined());
        assertTrue(console.joined().contains("再読込しました"), console.joined());
    }

    @Test
    void opDiagAllowed() {
        var fake = new FakeSenders.FakePlayer(playerUuid, true, Set.of());
        command(null).onCommand(fake.asPlayer(), null, "qol", new String[] {"diag", "metrics"});
        assertTrue(fake.joined().contains("\"queue_depth\""), fake.joined());
    }

    // ---- diag JSON completeness ----

    @Test
    void identityJsonHasAllRequiredKeys() {
        String json =
                QolCommand.buildIdentityJson(
                        QolCommand.snapshotIdentity(db, "abc123", true, "[]"));
        for (String key :
                new String[] {
                    "\"boot_id\"", "\"boot_gen\"", "\"jvm_pid\"", "\"pid\"", "\"process_start_ms\"",
                    "\"server_dir_hash\"", "\"sqlite_code_source\"", "\"db_health\"", "\"current_tick\"",
                    "\"standalone_safe\"", "\"spi_matrix\""
                }) {
            assertTrue(json.contains(key), "missing " + key + " in " + json);
        }
        assertTrue(json.contains("\"server_dir_hash\":\"abc123\""), json);
        assertTrue(json.contains("\"db_health\":\"healthy\""), json);
    }

    @Test
    void metricsJsonHasAllRequiredKeys() {
        String json =
                QolCommand.buildMetricsJson(
                        QolCommand.snapshotMetrics(db, null, new ChunkActivationGuard(), new CreeperMetrics()));
        for (String key :
                new String[] {
                    "\"queue_depth\"", "\"tx_count\"", "\"tx_p95_ms\"", "\"tx_max_ms\"",
                    "\"dat_save_write_p95_ms\"", "\"dat_save_write_max_ms\"",
                    "\"dat_snapshot_read_p95_ms\"", "\"dat_snapshot_read_max_ms\"",
                    "\"active_loader_tickets\"", "\"activating_ticketed_count\"",
                    "\"activating_pending_async_count\"", "\"actual_plugin_tickets\"",
                    "\"peak_active_loader_tickets\"", "\"peak_actual_plugin_tickets\"",
                    "\"creeper_new_chunk_load_count\"", "\"creeper_populate_event_count\"",
                    "\"creeper_non_main_thread_event_count\"", "\"creeper_sealed_chunk_count\"",
                    "\"db_health\""
                }) {
            assertTrue(json.contains(key), "missing " + key + " in " + json);
        }
    }

    // ---- toggle validation + CAS flow ----

    @Test
    void toggleRejectsUnknownKey() {
        assertEquals(QolCommand.ToggleVerdict.UNKNOWN_KEY, QolCommand.evaluateToggle("no-such-feature"));
        assertNull(QolCommand.resolveToggleFeature("no-such-feature"));
        var fake = new FakeSenders.FakePlayer(playerUuid, false, Set.of());
        command(null).onCommand(fake.asPlayer(), null, "qol", new String[] {"toggle", "no-such-feature"});
        assertTrue(fake.joined().contains("不明な機能キー"), fake.joined());
    }

    @Test
    void toggleRejectsNonToggleableFeature() {
        // creeper-recover is a known feature but not a personal toggle target.
        assertEquals(QolConfig.Feature.Q12_CREEPER_RECOVER, QolCommand.resolveToggleFeature("creeper-recover"));
        assertEquals(QolCommand.ToggleVerdict.NOT_TOGGLEABLE, QolCommand.evaluateToggle("creeper-recover"));
        assertEquals(QolCommand.ToggleVerdict.NOT_TOGGLEABLE, QolCommand.evaluateToggle("Q-12"));
        var fake = new FakeSenders.FakePlayer(playerUuid, false, Set.of());
        command(null).onCommand(fake.asPlayer(), null, "qol", new String[] {"toggle", "creeper-recover"});
        assertTrue(fake.joined().contains("個人切替の対象ではありません"), fake.joined());
    }

    @Test
    void toggleAcceptsPersonalFeatureByKeyIdAndEnumName() {
        assertEquals(QolCommand.ToggleVerdict.OK, QolCommand.evaluateToggle("durability-alert"));
        assertEquals(QolCommand.ToggleVerdict.OK, QolCommand.evaluateToggle("Q-01"));
        assertEquals(QolCommand.ToggleVerdict.OK, QolCommand.evaluateToggle("Q01_DURABILITY_ALERT"));
    }

    @Test
    void toggleFlipsPersistedPreferenceThroughStrictCas() throws Exception {
        var fake = new FakeSenders.FakePlayer(playerUuid, false, Set.of());
        QolCommand cmd = command(null);
        cmd.onCommand(fake.asPlayer(), null, "qol", new String[] {"toggle", "durability-alert"});
        assertTrue(fake.awaitMessage("OFF に切替えました", 5_000L), fake.joined());
        // Default ON -> first toggle persists OFF at pref_gen 1.
        prefs.loadAndCache(playerUuid).get();
        assertFalse(prefs.isEnabled(playerUuid, QolConfig.Feature.Q01_DURABILITY_ALERT));

        fake.messages.clear();
        cmd.onCommand(fake.asPlayer(), null, "qol", new String[] {"toggle", "durability-alert"});
        assertTrue(fake.awaitMessage("ON に切替えました", 5_000L), fake.joined());
        prefs.loadAndCache(playerUuid).get();
        assertTrue(prefs.isEnabled(playerUuid, QolConfig.Feature.Q01_DURABILITY_ALERT));
    }

    @Test
    void inspectStickWithoutBridgeIssuesNothing() {
        var fake = new FakeSenders.FakePlayer(playerUuid, false, Set.of());
        command(null).onCommand(fake.asPlayer(), null, "qol", new String[] {"inspectstick"});
        assertTrue(fake.joined().contains("調査棒ブリッジが利用できません"), fake.joined());
    }

    private QolCommand dragonCommand() {
        var dragonService = new DragonRewardsService(db, DragonCorePort.failClosed(), null, Runnable::run);
        return new QolCommand(
                prefs,
                QolConfig::defaults,
                () -> db,
                null,
                ChunkActivationGuard::new,
                CreeperMetrics::new,
                null,
                () -> true,
                () -> "deadbeef",
                () -> true,
                () -> "[]",
                () -> dragonService,
                null);
    }

    @Test
    void opsResolveDecisionParsing() {
        assertEquals(DragonRewardsService.ResolveDecision.CONFIRMED_PAID,
                QolCommand.parseOpsResolveDecision("paid"));
        assertEquals(DragonRewardsService.ResolveDecision.CONFIRMED_PAID,
                QolCommand.parseOpsResolveDecision(" PAID "));
        assertEquals(DragonRewardsService.ResolveDecision.CONFIRMED_UNPAID_VOID,
                QolCommand.parseOpsResolveDecision("void"));
        // §4.4 spellings (Wave 3B): case-insensitive.
        assertEquals(DragonRewardsService.ResolveDecision.CONFIRMED_PAID,
                QolCommand.parseOpsResolveDecision("CONFIRMED_PAID"));
        assertEquals(DragonRewardsService.ResolveDecision.CONFIRMED_PAID,
                QolCommand.parseOpsResolveDecision("confirmed_paid"));
        assertEquals(DragonRewardsService.ResolveDecision.CONFIRMED_UNPAID_VOID,
                QolCommand.parseOpsResolveDecision("CONFIRMED_UNPAID_VOID"));
        assertEquals(DragonRewardsService.ResolveDecision.CONFIRMED_UNPAID_VOID,
                QolCommand.parseOpsResolveDecision("Confirmed_Unpaid_Void"));
        assertNull(QolCommand.parseOpsResolveDecision("bogus"));
        assertNull(QolCommand.parseOpsResolveDecision(null));
    }

    @Test
    void opsResolveRejectsNonOp() {
        var fake = new FakeSenders.FakePlayer(playerUuid, false, Set.of());
        dragonCommand().onCommand(fake.asPlayer(), null, "qol",
                new String[] {"ops", "resolve", UUID.randomUUID().toString(), "paid"});
        assertTrue(fake.joined().contains("OP またはコンソール"), fake.joined());
    }

    @Test
    void opsResolveWiringReportsMissingPayout() throws Exception {
        var fake = new FakeSenders.FakePlayer(playerUuid, true, Set.of());
        dragonCommand().onCommand(fake.asPlayer(), null, "qol",
                new String[] {"ops", "resolve", UUID.randomUUID().toString(), "paid"});
        assertTrue(fake.awaitMessage("payout not found", 5_000L), fake.joined());
    }

    @Test
    void opsTabCompletionHiddenForNonOpAndDecisionsForOp() {
        QolCommand cmd = dragonCommand();
        var player = new FakeSenders.FakePlayer(playerUuid, false, Set.of()).asPlayer();
        assertFalse(cmd.onTabComplete(player, null, "qol", new String[] {""}).contains("ops"));
        var op = new FakeSenders.FakePlayer(playerUuid, true, Set.of()).asPlayer();
        assertTrue(cmd.onTabComplete(op, null, "qol", new String[] {""}).contains("ops"));
        assertEquals(java.util.List.of("resolve"),
                cmd.onTabComplete(op, null, "qol", new String[] {"ops", ""}));
        assertEquals(java.util.List.of("paid", "void", "CONFIRMED_PAID", "CONFIRMED_UNPAID_VOID"),
                cmd.onTabComplete(op, null, "qol", new String[] {"ops", "resolve", "some-op", ""}));
        assertTrue(cmd.onTabComplete(player, null, "qol",
                new String[] {"ops", "resolve", "some-op", ""}).isEmpty());
    }

    @Test
    void opsResolveConfirmedFormsWithEvidenceAndNoteReachHandlerForUnknownOp() throws Exception {
        // §4.4 form with an operator evidence hash + free-text note: the handler (not
        // "Unknown command") must answer, discriminating the missing op_id.
        String missingOp = UUID.randomUUID().toString();
        var fake = new FakeSenders.FakePlayer(playerUuid, true, Set.of());
        dragonCommand().onCommand(fake.asPlayer(), null, "qol",
                new String[] {"ops", "resolve", missingOp, "CONFIRMED_PAID", "abc123evidence", "note", "words"});
        assertTrue(fake.awaitMessage("payout not found for op_id=" + missingOp, 5_000L), fake.joined());
        assertFalse(fake.joined().contains("不明なサブコマンド"), fake.joined());

        fake.messages.clear();
        dragonCommand().onCommand(fake.asPlayer(), null, "qol",
                new String[] {"ops", "resolve", missingOp, "confirmed_unpaid_void", "def456evidence"});
        assertTrue(fake.awaitMessage("payout not found for op_id=" + missingOp, 5_000L), fake.joined());
    }

    @Test
    void opsResolveInvalidDecisionReturnsHandlerValidationError() {
        var fake = new FakeSenders.FakePlayer(playerUuid, true, Set.of());
        dragonCommand().onCommand(fake.asPlayer(), null, "qol",
                new String[] {"ops", "resolve", UUID.randomUUID().toString(), "bogus"});
        assertTrue(fake.joined().contains("解決方法が不正です"), fake.joined());
        assertTrue(fake.joined().contains("CONFIRMED_PAID"), fake.joined());
        assertFalse(fake.joined().contains("不明なサブコマンド"), fake.joined());

        fake.messages.clear();
        dragonCommand().onCommand(fake.asPlayer(), null, "qol",
                new String[] {"ops", "resolve", UUID.randomUUID().toString()});
        assertTrue(fake.joined().contains("使い方: /qol ops resolve"), fake.joined());
        assertTrue(fake.joined().contains("CONFIRMED_UNPAID_VOID"), fake.joined());
    }

    @Test
    void dragonStatusJsonBuilderDegradesToNone() {
        assertEquals(
                "{\"latest_op_id\":null,\"status\":\"NONE\",\"unknown_needs_review_count\":0,\"pending_ops\":[]}",
                QolCommand.buildDragonStatusJson(null));
    }

    @Test
    void dragonStatusOnEmptyDbReturnsNoneJsonForConsole() throws Exception {
        var console = new FakeSenders.FakeConsole();
        dragonCommand().onCommand(console.asConsole(), null, "qol", new String[] {"dragon", "status"});
        assertTrue(console.awaitMessage("\"latest_op_id\":null", 5_000L), console.joined());
        assertTrue(
                console
                        .joined()
                        .contains(
                                "{\"latest_op_id\":null,\"status\":\"NONE\",\"unknown_needs_review_count\":0,\"pending_ops\":[]}"),
                console.joined());
    }

    @Test
    void dragonStatusConsoleSendsJsonSynchronouslyBeforeOnCommandReturns() {
        var console = new FakeSenders.FakeConsole();
        boolean handled =
                dragonCommand().onCommand(console.asConsole(), null, "qol", new String[] {"dragon", "status"});
        assertTrue(handled);
        // Immediate check (no awaitMessage/polling): the console/RCON packet is flushed when
        // onCommand returns, so the JSON must already be sent at this point (Savant H3 P1-5).
        assertEquals(
                "{\"latest_op_id\":null,\"status\":\"NONE\",\"unknown_needs_review_count\":0,\"pending_ops\":[]}",
                console.joined());
    }

    @Test
    void dragonStatusRconSendsJsonSynchronouslyBeforeOnCommandReturns() throws Exception {
        String opId = UUID.randomUUID().toString();
        seedDragonPayoutForStatus(
                "enc-rcon-" + UUID.randomUUID(), opId, 2, UUID.randomUUID(), "UNKNOWN_NEEDS_REVIEW", 5000L);
        var rcon = new FakeSenders.FakeRemoteConsole();
        boolean handled =
                dragonCommand()
                        .onCommand(rcon.asRemoteConsole(), null, "qol", new String[] {"dragon", "status"});
        assertTrue(handled);
        // No awaitMessage: the seeded snapshot must already be sent when onCommand returns.
        String joined = rcon.joined();
        assertTrue(joined.contains("\"latest_op_id\":\"" + opId + "\""), joined);
        assertTrue(joined.contains("\"status\":\"UNKNOWN_NEEDS_REVIEW\""), joined);
        assertTrue(joined.contains("\"unknown_needs_review_count\":1"), joined);
    }

    @Test
    void dragonStatusRejectsNonOpAndBadSubcommand() {
        var fake = new FakeSenders.FakePlayer(playerUuid, false, Set.of());
        dragonCommand().onCommand(fake.asPlayer(), null, "qol", new String[] {"dragon", "status"});
        assertTrue(fake.joined().contains("OP またはコンソール"), fake.joined());
        assertFalse(fake.joined().contains("latest_op_id"), fake.joined());

        var op = new FakeSenders.FakePlayer(playerUuid, true, Set.of());
        dragonCommand().onCommand(op.asPlayer(), null, "qol", new String[] {"dragon"});
        assertTrue(op.joined().contains("使い方: /qol dragon status"), op.joined());
    }

    private void seedDragonPayoutForStatus(
            String encounterId, String opId, int rank, UUID player, String status, long createdMs) throws Exception {
        long amount = switch (rank) {
            case 1 -> 300_000L;
            case 2 -> 150_000L;
            default -> 50_000L;
        };
        String payoutId = UUID.randomUUID().toString();
        db.submit(
                        conn -> {
                            try (var ps = conn.prepareStatement(
                                    "INSERT OR IGNORE INTO dragon_encounters(encounter_id, dragon_uuid, world_uuid,"
                                            + " boot_gen, origin_verified, initial_hp, final_hp, status, started_ms, updated_ms)"
                                            + " VALUES (?, ?, ?, ?, 1, 200.0, 0.0, 'FROZEN', ?, ?)")) {
                                ps.setString(1, encounterId);
                                ps.setString(2, UUID.randomUUID().toString());
                                ps.setString(3, UUID.randomUUID().toString());
                                ps.setLong(4, db.bootGen());
                                ps.setLong(5, createdMs);
                                ps.setLong(6, createdMs);
                                ps.executeUpdate();
                            }
                            try (var ps = conn.prepareStatement(
                                    "INSERT INTO qol_ops(op_id, op_type, actor_uuid, target_key, coord_op_gen, op_gen,"
                                            + " boot_gen, player_dat_state, world_entity_state, status, created_ms, updated_ms)"
                                            + " VALUES (?, 'DRAGON_PAYOUT', 'SYSTEM', ?, 1, 1, ?, 'NOT_APPLICABLE',"
                                            + " 'NOT_APPLICABLE', 'REVIEW_REQUIRED', ?, ?)")) {
                                ps.setString(1, opId);
                                ps.setString(2, "dragon_payout:" + payoutId);
                                ps.setLong(3, db.bootGen());
                                ps.setLong(4, createdMs);
                                ps.setLong(5, createdMs);
                                ps.executeUpdate();
                            }
                            try (var ps = conn.prepareStatement(
                                    "INSERT INTO dragon_payouts(payout_id, qol_op_id, encounter_id, rank, player_uuid,"
                                            + " currency_id, sink_account_id, amount_minor, idempotency_key, reason,"
                                            + " payload_hash, status, created_ms, updated_ms)"
                                            + " VALUES (?, ?, ?, ?, ?, 'fugu_coin', ?, ?, ?, ?, 'hash', ?, ?, ?)")) {
                                ps.setString(1, payoutId);
                                ps.setString(2, opId);
                                ps.setString(3, encounterId);
                                ps.setInt(4, rank);
                                ps.setString(5, player.toString());
                                ps.setString(6, "player:" + player + ":fugu_coin");
                                ps.setLong(7, amount);
                                ps.setString(8, "idem-" + opId);
                                ps.setString(9, "fuguqol.dragon_dmg.rank_" + rank);
                                ps.setString(10, status);
                                ps.setLong(11, createdMs);
                                ps.setLong(12, createdMs);
                                ps.executeUpdate();
                            }
                        })
                .get(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    @Test
    void dragonStatusReportsLatestUnknownCountAndPendingOps() throws Exception {
        String encounterId = "enc-status-" + UUID.randomUUID();
        UUID playerB = UUID.randomUUID();
        UUID playerC = UUID.randomUUID();
        String paidOp = UUID.randomUUID().toString();
        String unknownOp = UUID.randomUUID().toString();
        String dispatchingOp = UUID.randomUUID().toString();
        seedDragonPayoutForStatus(encounterId, paidOp, 1, UUID.randomUUID(), "PAID", 1000L);
        seedDragonPayoutForStatus(encounterId, unknownOp, 2, playerB, "UNKNOWN_NEEDS_REVIEW", 2000L);
        seedDragonPayoutForStatus(encounterId, dispatchingOp, 3, playerC, "DISPATCHING", 3000L);

        var fake = new FakeSenders.FakePlayer(playerUuid, true, Set.of());
        dragonCommand().onCommand(fake.asPlayer(), null, "qol", new String[] {"dragon", "status"});
        assertTrue(fake.awaitMessage("\"latest_op_id\":\"" + dispatchingOp + "\"", 5_000L), fake.joined());
        String json = fake.joined();
        assertTrue(json.contains("\"status\":\"DISPATCHING\""), json);
        assertTrue(json.contains("\"unknown_needs_review_count\":1"), json);
        assertTrue(
                json.contains(
                        "{\"op_id\":\"" + unknownOp + "\",\"status\":\"UNKNOWN_NEEDS_REVIEW\",\"player_uuid\":\""
                                + playerB + "\"}"),
                json);
        assertTrue(
                json.contains(
                        "{\"op_id\":\"" + dispatchingOp + "\",\"status\":\"DISPATCHING\",\"player_uuid\":\""
                                + playerC + "\"}"),
                json);
        // The terminal PAID payout is neither latest nor pending.
        assertFalse(json.contains("\"op_id\":\"" + paidOp + "\""), json);
    }

    @Test
    void dragonTabCompletionOnlyForAdmin() {
        QolCommand cmd = dragonCommand();
        var op = new FakeSenders.FakePlayer(playerUuid, true, Set.of()).asPlayer();
        assertTrue(cmd.onTabComplete(op, null, "qol", new String[] {""}).contains("dragon"));
        assertEquals(
                java.util.List.of("status"),
                cmd.onTabComplete(op, null, "qol", new String[] {"dragon", ""}));
        var player = new FakeSenders.FakePlayer(playerUuid, false, Set.of()).asPlayer();
        assertFalse(cmd.onTabComplete(player, null, "qol", new String[] {""}).contains("dragon"));
        assertTrue(cmd.onTabComplete(player, null, "qol", new String[] {"dragon", ""}).isEmpty());
    }

    @Test
    void inspectStickTabCompletionHiddenForRegularPlayerShownForOpPermissionAndConsole() {
        QolCommand cmd = command(null);
        // Regular player (non-OP, no permission): inspectstick is not suggested (B-243c-1 Q1-3 案C).
        var player = new FakeSenders.FakePlayer(playerUuid, false, Set.of()).asPlayer();
        var regularRoot = cmd.onTabComplete(player, null, "qol", new String[] {""});
        assertFalse(regularRoot.contains("inspectstick"), regularRoot.toString());
        assertTrue(regularRoot.contains("list"), regularRoot.toString());
        assertTrue(regularRoot.contains("toggle"), regularRoot.toString());
        assertTrue(regularRoot.contains("help"), regularRoot.toString());

        // OP player: suggested.
        var op = new FakeSenders.FakePlayer(playerUuid, true, Set.of()).asPlayer();
        assertTrue(
                cmd.onTabComplete(op, null, "qol", new String[] {""}).contains("inspectstick"));

        // Explicit fugu.qol.inspectstick permission holder (non-OP): suggested.
        var permitted = new FakeSenders.FakePlayer(
                        playerUuid, false, Set.of("fugu.qol.inspectstick"))
                .asPlayer();
        assertTrue(
                cmd.onTabComplete(permitted, null, "qol", new String[] {""}).contains("inspectstick"));

        // Console: suggested.
        var console = new FakeSenders.FakeConsole().asConsole();
        assertTrue(
                cmd.onTabComplete(console, null, "qol", new String[] {""}).contains("inspectstick"));
    }

    @Test
    void tabCompletionFiltersAndHidesPrivilegedSubsFromNonOp() {
        var player = new FakeSenders.FakePlayer(playerUuid, false, Set.of()).asPlayer();
        QolCommand cmd = command(null);
        var root = cmd.onTabComplete(player, null, "qol", new String[] {""});
        assertTrue(root.contains("toggle"), root.toString());
        assertFalse(root.contains("diag"), root.toString());
        assertFalse(root.contains("reload"), root.toString());
        var toggleKeys = cmd.onTabComplete(player, null, "qol", new String[] {"toggle", "dur"});
        assertEquals(java.util.List.of("durability-alert"), toggleKeys);
    }
}
