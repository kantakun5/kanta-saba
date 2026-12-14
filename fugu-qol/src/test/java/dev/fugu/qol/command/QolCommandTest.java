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
        assertEquals(java.util.List.of("paid", "void"),
                cmd.onTabComplete(op, null, "qol", new String[] {"ops", "resolve", "some-op", ""}));
        assertTrue(cmd.onTabComplete(player, null, "qol",
                new String[] {"ops", "resolve", "some-op", ""}).isEmpty());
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
