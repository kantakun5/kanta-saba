package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.gacha.SlotFingerprintSpec.CompoundVal;
import dev.fugu.gacha.SlotFingerprintSpec.IntArrayVal;
import dev.fugu.gacha.SlotFingerprintSpec.IntVal;
import dev.fugu.gacha.SlotFingerprintSpec.NbtValue;
import dev.fugu.gacha.SlotFingerprintSpec.StringVal;
import dev.fugu.gacha.ledger.GachaLedgerExportTool;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-248 Wave 0 contract tests (Lane A0). Kept in one file to avoid colliding with Lane A1 tests. */
class B248Wave0ContractTest {

    // ---- drop pity policy ----

    @Test
    void fishingThresholdUsesLuckClamp() {
        assertEquals(50, GachaDropPityPolicy.fishingThreshold(0));
        assertEquals(12, GachaDropPityPolicy.fishingThreshold(2048));
        assertEquals(12, GachaDropPityPolicy.fishingThreshold(99999));
        int previous = 51;
        for (int luck = 0; luck <= 2048; luck += 128) {
            int t = GachaDropPityPolicy.fishingThreshold(luck);
            assertTrue(t >= 12 && t <= 50, "threshold out of range at luck " + luck);
            assertTrue(t <= previous, "threshold must be non-increasing with luck");
            previous = t;
        }
    }

    @Test
    void policyDefaultsFailClosedForChestAndCastNet() {
        GachaDropPityPolicy policy = GachaDropPityPolicy.defaults();
        assertFalse(policy.isEnabled(GachaDropPitySource.CHEST));
        assertEquals(0, policy.threshold(GachaDropPitySource.CHEST));
        assertFalse(policy.castNetEnabled());
        assertEquals(10, policy.threshold(GachaDropPitySource.SILK));
        assertEquals(10, policy.threshold(GachaDropPitySource.CRAZY_MOB));
        assertEquals(35, policy.threshold(GachaDropPitySource.SLOT));
        assertEquals(50, policy.threshold(GachaDropPitySource.FISHING, 0));
        assertEquals(12, policy.threshold(GachaDropPitySource.FISHING, 2048));
    }

    // ---- round stats snapshot ----

    @Test
    void roundStatsCanonicalJsonRoundTrips() {
        RoundStatsSnapshot snapshot =
                new RoundStatsSnapshot("00000000-0000-4000-8000-000000000001", 10000L, 25000L, false, 773L);
        assertEquals(1, RoundStatsSnapshot.ROUND_STATS_SNAPSHOT_VERSION);
        assertEquals(
                "{\"v\":1,\"playerUuid\":\"00000000-0000-4000-8000-000000000001\","
                        + "\"wagerMinor\":10000,\"payoutMinor\":25000,\"push\":false,"
                        + "\"poolContribMinor\":773}",
                snapshot.toCanonicalJson());
        assertEquals(snapshot, RoundStatsSnapshot.parseCanonicalJson(snapshot.toCanonicalJson()));
        String v2 = snapshot.toCanonicalJson().replace("\"v\":1", "\"v\":2");
        assertThrows(IllegalArgumentException.class, () -> RoundStatsSnapshot.parseCanonicalJson(v2));
    }

    // ---- RCON ----

    @Test
    void rconResponseStrictGrammar() {
        assertEquals("OK pity-drop-reset u CHEST=0", GachaRconResponse.ok("pity-drop-reset u CHEST=0"));
        assertEquals("ERR LEDGER_FROZEN frozen", GachaRconResponse.err(GachaRconResponse.LEDGER_FROZEN, "frozen"));
        assertTrue(GachaRconResponse.isOk("OK anything"));
        assertFalse(GachaRconResponse.isOk("OKAY anything"));
        assertTrue(GachaRconResponse.isErr("ERR INVALID_COUNT bad"));
        assertThrows(IllegalArgumentException.class, () -> GachaRconResponse.err("NOPE", "x"));
        assertEquals(9, GachaRconResponse.ERROR_CODES.size());
        var parsed = GachaRconResponse.parse("ERR UNKNOWN_PLAYER steve");
        assertFalse(parsed.ok());
        assertEquals("UNKNOWN_PLAYER", parsed.code());
    }

    // ---- login epoch ----

    @Test
    void loginEpochTokensAreMonotonicAndInvalidatedByRelogin() {
        LoginEpochRegistry registry = new LoginEpochRegistry();
        UUID player = UUID.randomUUID();
        long first = registry.registerLogin(player);
        long secondPlayer = registry.registerLogin(UUID.randomUUID());
        assertTrue(first > 0 && secondPlayer > first);
        var token = registry.requireCapture(player, "op-1");
        assertEquals(first, token.loginEpoch());
        assertTrue(registry.verify(token));
        registry.registerLogin(player);
        assertFalse(registry.verify(token));
        registry.remove(player);
        assertEquals(0L, registry.currentEpoch(player));
        assertTrue(registry.capture(player, "op-2").isEmpty());
    }

    // ---- config migration ----

    @Test
    void configMigrationDecisionMatrix() {
        assertEquals(
                GachaConfigMigration.Decision.MIGRATE_UNSET_TO_50,
                GachaConfigMigration.decide(null, false, null, false));
        assertEquals(
                GachaConfigMigration.Decision.MIGRATE_PROVEN_90_TO_50,
                GachaConfigMigration.decide(1, true, 90, true));
        assertEquals(
                GachaConfigMigration.Decision.KEEP_VALUE_ADD_V2,
                GachaConfigMigration.decide(1, true, 90, false));
        assertEquals(
                GachaConfigMigration.Decision.KEEP_VALUE_ADD_V2,
                GachaConfigMigration.decide(null, true, 75, true));
        assertEquals(
                GachaConfigMigration.Decision.ALREADY_V2,
                GachaConfigMigration.decide(2, true, 90, true));
        assertEquals(
                GachaConfigMigration.Decision.FAIL_CLOSED_UNKNOWN_VERSION,
                GachaConfigMigration.decide(3, true, 50, false));
        assertEquals(
                GachaConfigMigration.Decision.FAIL_CLOSED_UNKNOWN_TYPE,
                GachaConfigMigration.decide(null, true, "ninety", false));
    }

    @Test
    void configMigrationKeepsUnproven90AndBacksUp(@TempDir Path dir) throws Exception {
        Path config = dir.resolve("config.yml");
        Files.writeString(config, "pity-threshold: 90\n");
        var result = GachaConfigMigration.migrateFile(config.toFile(), false);
        assertEquals(GachaConfigMigration.Decision.KEEP_VALUE_ADD_V2, result.decision());
        assertEquals(90, result.effectivePityThreshold());
        String after = Files.readString(config);
        assertTrue(after.contains("pity-threshold: 90"), after);
        assertTrue(after.contains("config-schema-version: 2"), after);
        assertTrue(result.backupCreated());
        assertEquals("pity-threshold: 90\n", Files.readString(dir.resolve("config.yml.v1.bak")));
    }

    @Test
    void configMigrationProven90Becomes50(@TempDir Path dir) throws Exception {
        Path config = dir.resolve("config.yml");
        Files.writeString(config, "pity-threshold: 90\n");
        var result = GachaConfigMigration.migrateFile(config.toFile(), true);
        assertEquals(50, result.effectivePityThreshold());
        assertTrue(Files.readString(config).contains("pity-threshold: 50"));
    }

    // ---- playerdata paths ----

    @Test
    void playerdataPathsModernLegacyConflictAndUnknown(@TempDir Path dir) throws Exception {
        Path levelRoot = dir.resolve("world");
        Files.createDirectories(levelRoot.resolve("players/data"));
        UUID player = UUID.randomUUID();
        var resolved = GachaPlayerdataPaths.resolve(levelRoot, player);
        assertEquals(GachaPlayerdataPaths.Kind.MODERN, resolved.kind());
        assertEquals(levelRoot.resolve("players/data/" + player + ".dat"), resolved.path());

        // Legacy file must never substitute when players/ exists, but both files = conflict.
        Files.createDirectories(levelRoot.resolve("playerdata"));
        Files.writeString(resolved.path(), "modern");
        Files.writeString(levelRoot.resolve("playerdata/" + player + ".dat"), "legacy");
        assertThrows(
                GachaPlayerdataPaths.PlayerdataPathException.class,
                () -> GachaPlayerdataPaths.resolve(levelRoot, player));

        Path legacyRoot = dir.resolve("legacy-world");
        Files.createDirectories(legacyRoot);
        Files.writeString(legacyRoot.resolve("level.dat"), "x");
        assertEquals(
                GachaPlayerdataPaths.Kind.LEGACY,
                GachaPlayerdataPaths.resolve(legacyRoot, player).kind());

        Path unknownRoot = dir.resolve("empty-world");
        Files.createDirectories(unknownRoot);
        assertThrows(
                GachaPlayerdataPaths.PlayerdataPathException.class,
                () -> GachaPlayerdataPaths.resolve(unknownRoot, player));
        assertThrows(
                GachaPlayerdataPaths.PlayerdataPathException.class,
                () -> GachaPlayerdataPaths.resolveLevelRoot(unknownRoot));
    }

    @Test
    void playerdataLevelRootWalksUpFromDimensionFolder(@TempDir Path dir) throws Exception {
        Path levelRoot = dir.resolve("world");
        Files.createDirectories(levelRoot);
        Files.writeString(levelRoot.resolve("level.dat"), "x");
        Path overworld = levelRoot.resolve("dimensions/minecraft/overworld");
        Files.createDirectories(overworld);
        assertEquals(levelRoot, GachaPlayerdataPaths.resolveLevelRoot(overworld));
    }

    // ---- fingerprint spec ----

    @Test
    void fingerprintCanonicalGrammarIsClosed() {
        Map<String, NbtValue> entries = new LinkedHashMap<>();
        entries.put("b", new StringVal("x"));
        entries.put("a", new IntVal(1));
        assertEquals("{1:a=3:1;1:b=8:1:x;}", SlotFingerprintSpec.canonicalCompound(entries));
        assertEquals("[0:0:]", SlotFingerprintSpec.canonicalList(0, List.of()));
        assertEquals("2:ab", SlotFingerprintSpec.canonicalString("ab"));
        assertEquals("00000000", SlotFingerprintSpec.canonicalFloat(-0.0f));
        assertEquals("7fc00000", SlotFingerprintSpec.canonicalFloat(Float.NaN));
        assertEquals("0000000000000000", SlotFingerprintSpec.canonicalDouble(-0.0d));
        assertEquals("7ff8000000000000", SlotFingerprintSpec.canonicalDouble(Double.NaN));
        assertEquals("3:0102ff", SlotFingerprintSpec.canonicalByteArray(new byte[] {1, 2, (byte) 0xff}));
        assertEquals("0:", SlotFingerprintSpec.canonicalIntArray(new int[0]));
        assertEquals(SlotFingerprintSpec.EMPTY_PDC_SHA256, SlotFingerprintSpec.pdcSha256(Map.of()));
        assertEquals("0|EMPTY|0|||" + SlotFingerprintSpec.EMPTY_PDC_SHA256, SlotFingerprintSpec.emptySlotString(0));
        assertEquals(
                SlotFingerprintSpec.EMPTY_PDC_SHA256,
                SlotFingerprintSpec.sha256Hex(""));
    }

    // ---- NBT verifier ----

    @Test
    void nbtVerifierReadsMarkerUuidAndInventory(@TempDir Path dir) throws Exception {
        UUID player = UUID.randomUUID();
        Path dat = dir.resolve(player + ".dat");
        Files.write(dat, gzip(buildPlayerNbt(player, "op-123", 1)));
        var verified = PlayerdataNbtVerifier.verify(dat, player, "op-123");
        assertEquals(player, verified.playerUuid());
        assertEquals("op-123", verified.marker());
        assertEquals(36, verified.slotFingerprints().size());
        assertTrue(verified.slotFingerprints().get(0).contains("minecraft:paper|1|COMMON|t-1|"));

        assertThrows(
                PlayerdataNbtVerifier.VerificationException.class,
                () -> PlayerdataNbtVerifier.verify(dat, player, "op-other"));

        Map<String, NbtValue> pdc = new LinkedHashMap<>();
        pdc.put(SlotFingerprintSpec.TICKET_RARITY_KEY, new StringVal("COMMON"));
        pdc.put(SlotFingerprintSpec.TICKET_ID_KEY, new StringVal("t-1"));
        List<String> before = new ArrayList<>();
        for (int i = 0; i < 36; i++) {
            before.add(SlotFingerprintSpec.emptySlotString(i));
        }
        before.set(0, SlotFingerprintSpec.slotFingerprintFromParts(0, "minecraft:paper", 2, pdc));
        var consumed =
                PlayerdataNbtVerifier.verifyConsumption(dat, player, "op-123", before, "COMMON", 1);
        assertEquals(verified.inventoryFingerprint(), consumed.inventoryFingerprint());
    }

    @Test
    void nbtVerifierRejectsOversizedInput(@TempDir Path dir) throws Exception {
        Path dat = dir.resolve("big.dat");
        Files.write(dat, new byte[PlayerdataNbtVerifier.MAX_COMPRESSED_BYTES + 1]);
        assertThrows(
                PlayerdataNbtVerifier.VerificationException.class,
                () -> PlayerdataNbtVerifier.verify(dat, null, null));
    }

    // ---- wire codec ----

    @Test
    void wireLegacySnapshotRoundTripsWithTailDefaults() {
        var snapshot =
                new GachaWireCodec.GachaSnapshot(
                        true, 1L, 0L, 100L, 2, 10000L, 10000L, 3, 50, 0, 5, 0, false, false,
                        List.of(), "COMMON", "", "", false, false, false, List.of(), List.of(),
                        false, -1L, -1L, -1L, "");
        assertEquals(-1L, snapshot.activeSessionVersion());
        assertTrue(snapshot.dropPities().isEmpty());
        byte[] encoded = GachaWireCodec.encodeSnapshotS2C(snapshot);
        var decoded = GachaWireCodec.decodeSnapshotS2C(encoded);
        assertEquals(snapshot, decoded);
        assertEquals(50, decoded.pityThreshold());
    }

    @Test
    void wireTailFieldsRoundTripAndSentinelIsEnforced() {
        var snapshot =
                new GachaWireCodec.GachaSnapshot(
                                true, 2L, 0L, 0L, 2, 10000L, 10000L, 0, 50, 0, 5, 0, true, false,
                                List.of(), "COMMON", "", "", false, false, false, List.of(), List.of(),
                                true, 100L, 100L, 100L, "")
                        .withUpsidePityInclusive(true)
                        .withDropPities(true, true, List.of(new GachaWireCodec.DropPity("chest", 3, 10)))
                        .withConnectionEpochScreenGen(7L, 4L)
                        .withLastAck("req-12345", "OK")
                        .withActiveSession("session-1", 2L)
                        .withRerollFullCostMinor(300L);
        var decoded = GachaWireCodec.decodeSnapshotS2C(GachaWireCodec.encodeSnapshotS2C(snapshot));
        assertEquals(snapshot, decoded);
        assertTrue(decoded.upsidePityInclusive());
        assertEquals(300L, decoded.rerollFullCostMinor());

        byte[] bad = rawFrame(GachaWireCodec.MAGIC_S2C, "{\"activeSessionId\":\"x\",\"activeSessionVersion\":-1}");
        assertThrows(IllegalArgumentException.class, () -> GachaWireCodec.decodeSnapshotS2C(bad));
        byte[] badCost = rawFrame(GachaWireCodec.MAGIC_S2C, "{\"rerollFullCostMinor\":-2}");
        assertThrows(IllegalArgumentException.class, () -> GachaWireCodec.decodeSnapshotS2C(badCost));
    }

    @Test
    void wireActionTailAndConfirmSession() {
        var legacy = new GachaWireCodec.GachaAction("OPEN", "", 0);
        assertFalse(legacy.isNewClient());
        assertEquals(legacy, GachaWireCodec.decodeActionC2S(GachaWireCodec.encodeActionC2S(legacy)));

        var confirm =
                new GachaWireCodec.GachaAction(
                        "CONFIRM_SESSION", "", 0, "companion_reroll_v1", 3L, "req_12345678",
                        "session-9", 2L, -1L);
        assertTrue(confirm.isValid());
        assertTrue(confirm.isNewClient());
        assertEquals(confirm, GachaWireCodec.decodeActionC2S(GachaWireCodec.encodeActionC2S(confirm)));

        var confirmMissingSession =
                new GachaWireCodec.GachaAction(
                        "CONFIRM_SESSION", "", 0, "companion_reroll_v1", 3L, "req_12345678", "", -1L, -1L);
        assertFalse(confirmMissingSession.isValid());
        assertEquals(15, GachaWireCodec.VALID_ACTION_TYPES.size());
    }

    // ---- transition manifest ----

    @Test
    void manifestHighWaterToleranceAndCases(@TempDir Path dir) {
        var manifest =
                new GachaLedgerTransitionManifest.Manifest(
                        GachaLedgerTransitionManifest.STATUS_EXPORTED_FOR_DOWNGRADE,
                        2L, 1_000_000L, Map.of("pity.yml", "a".repeat(64)), Map.of());
        assertFalse(GachaLedgerTransitionManifest.isHighWaterMarkRegressed(manifest, 700_000L));
        assertTrue(GachaLedgerTransitionManifest.isHighWaterMarkRegressed(manifest, 699_999L));

        String shaA = "a".repeat(64);
        var same = Map.of("pity.yml", shaA);
        assertEquals(
                GachaLedgerTransitionManifest.ReupgradeCase.CASE_1A_INACTIVE_ROLLBACK,
                GachaLedgerTransitionManifest.classifyReupgrade(manifest, same, f -> true).caseKind());
        assertEquals(
                GachaLedgerTransitionManifest.ReupgradeCase.CASE_1B_AFTER_OLD_RAN,
                GachaLedgerTransitionManifest.classifyReupgrade(
                                manifest, Map.of("pity.yml", "b".repeat(64)), f -> true)
                        .caseKind());
        assertFalse(
                GachaLedgerTransitionManifest.classifyReupgrade(manifest, same, f -> false).eligible());

        GachaLedgerTransitionManifest.writeCurrent(dir, manifest);
        var loaded = GachaLedgerTransitionManifest.loadCurrent(dir).orElseThrow();
        assertEquals(manifest, loaded);
    }

    // ---- ledger db ----

    @Test
    void ledgerCleanInitSchemaAndDropPity(@TempDir Path dir) {
        GachaLedgerDb db = new GachaLedgerDb(dir, testLogger());
        try {
            var result =
                    db.startupInitialize(GachaLedgerDb.defaultYamlProbe(dir), null, false);
            assertEquals(GachaLedgerDb.StartupStep.STEP3_CLEAN_INIT, result.step());
            assertTrue(db.hasAllTables(), "all Wave-0 tables must exist");
            assertEquals(19, GachaLedgerDb.TABLE_NAMES.size());
            assertEquals("1", db.getMeta("transition_epoch").orElseThrow());

            UUID player = UUID.randomUUID();
            GachaDropPityEvaluationAssert.assertStreak(db, player);
        } finally {
            db.close();
        }
    }

    @Test
    void ledgerStep3FailClosedWhenConfigAlreadyV2(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("config.yml"), "config-schema-version: 2\npity-threshold: 50\n");
        GachaLedgerDb db = new GachaLedgerDb(dir, testLogger());
        try {
            assertThrows(
                    GachaLedgerDb.StartupFailClosedException.class,
                    () -> db.startupInitialize(GachaLedgerDb.defaultYamlProbe(dir), null, true));
            assertFalse(Files.exists(dir.resolve(GachaLedgerDb.DB_FILE_NAME)));
            assertTrue(db.isFailClosed());
        } finally {
            db.close();
        }
    }

    @Test
    void ledgerRecoveryFreezesResidues(@TempDir Path dir) {
        GachaLedgerDb db = new GachaLedgerDb(dir, testLogger());
        try {
            db.startupInitialize(GachaLedgerDb.defaultYamlProbe(dir), null, false);
            UUID player = UUID.randomUUID();
            String playerId = player.toString();
            long now = System.currentTimeMillis();
            db.insertTicketConsumptionReserved(
                    new GachaLedgerDb.TicketConsumptionRow(
                            "attempt-1", playerId, "SINGLE_CLASSIC", "COMMON", 1, 0, null, null,
                            "attempt-1:consume", null, null, 0L, "RESERVED", now, now));
            db.insertDeliveryEntitlement(
                    new GachaLedgerDb.DeliveryEntitlementRow(
                            "delivery-1", "idem-1", "attempt-1", null, "SESSION", "s1", false, 2, 0, 2, 0,
                            2, "PENDING_DELIVERY", 1L, "dlv-1", "dlv-1:deliver", null, null, null, null,
                            null, null, "DELIVERY_DISPATCHED_VERIFYING", null, now, now));
            db.insertPaymentAttempt(
                    new GachaLedgerDb.PaymentAttemptRow(
                            "pay-1", playerId, "COIN_CLASSIC", "fugu_coin", 10000L, "2026-12-14", 1, 10000,
                            null, null, "fp", "pay-idem-1", "gacha_common", "hash", 1L, "[]", null, null,
                            null, null, null, null, null, null, null, null, null, null, null,
                            "PENDING_CHARGE", now, now));
            db.tryBeginWagerHold(
                    new GachaLedgerDb.WagerHoldRow(
                            "res-1", null, null, playerId, "2026-12-14", 5000L, "SLOT", "RESERVED", now, now),
                    1_000_000L);
            assertEquals(5000L, db.dailyUsedMinor(playerId, "2026-12-14"));

            var report = db.runStartupRecovery();
            assertEquals(1L, report.ticketConsumptionsFrozen());
            assertEquals(1L, report.deliveryEntitlementsFrozen());
            var delivery = db.getDeliveryEntitlement("delivery-1").orElseThrow();
            assertEquals("DELIVERY_UNKNOWN_FROZEN", delivery.state());
            assertEquals(2, delivery.unknownQty());
            assertEquals(0, delivery.confirmedUndeliveredQty());
            assertEquals(2, delivery.confirmedDeliveredQty() + delivery.confirmedUndeliveredQty() + delivery.unknownQty());
            assertEquals("CHARGE_UNKNOWN_FROZEN", db.getPaymentAttempt("pay-1").orElseThrow().state());
            assertEquals(
                    "CONSUMPTION_UNKNOWN_FROZEN",
                    db.getTicketConsumption("attempt-1").orElseThrow().state());
            assertEquals(5000L, db.dailyUsedMinor(playerId, "2026-12-14"), "frozen hold stays counted");
        } finally {
            db.close();
        }
    }

    @Test
    void wagerHoldBeginAttachCommitKeepsDailyUsage(@TempDir Path dir) {
        GachaLedgerDb db = new GachaLedgerDb(dir, testLogger());
        try {
            db.startupInitialize(GachaLedgerDb.defaultYamlProbe(dir), null, false);
            String playerId = UUID.randomUUID().toString();
            long now = System.currentTimeMillis();
            var hold =
                    new GachaLedgerDb.WagerHoldRow(
                            "res-9", null, "spin-9", playerId, "2026-12-14", 7000L, "SLOT", "RESERVED",
                            now, now);
            assertTrue(db.tryBeginWagerHold(hold, 10_000L));
            assertFalse(
                    db.tryBeginWagerHold(
                            new GachaLedgerDb.WagerHoldRow(
                                    "res-10", null, null, playerId, "2026-12-14", 4000L, "SLOT", "RESERVED",
                                    now, now),
                            10_000L));
            assertTrue(db.casWagerHoldState("res-9", "RESERVED", "ATTACHED", "hold-op-9"));
            assertEquals(7000L, db.dailyUsedMinor(playerId, "2026-12-14"));
            assertTrue(db.commitWagerHold("hold-op-9"));
            assertEquals(7000L, db.dailyUsedMinor(playerId, "2026-12-14"));
            assertFalse(db.commitWagerHold("hold-op-9"), "second commit must not double-count");
        } finally {
            db.close();
        }
    }

    @Test
    void exportToolRefusesNonTerminalRows(@TempDir Path dir) {
        GachaLedgerDb db = new GachaLedgerDb(dir, testLogger());
        long now = System.currentTimeMillis();
        try {
            db.startupInitialize(GachaLedgerDb.defaultYamlProbe(dir), null, false);
            db.insertTicketConsumptionReserved(
                    new GachaLedgerDb.TicketConsumptionRow(
                            "attempt-x", UUID.randomUUID().toString(), "SINGLE_CLASSIC", "COMMON", 1, 0,
                            null, null, "attempt-x:consume", null, null, 0L, "RESERVED", now, now));
        } finally {
            db.close();
        }
        assertEquals(GachaLedgerExportTool.EXIT_FAIL_CLOSED, GachaLedgerExportTool.run(dir, true));
        assertEquals("2026_12_14", GachaLedgerExportTool.yamlDay("2026-12-14"));
        assertEquals("2026-12-14", GachaLedgerExportTool.isoDay("2026_12_14"));
    }

    // ---- helpers ----

    private static java.util.logging.Logger testLogger() {
        return java.util.logging.Logger.getLogger("B248Wave0ContractTest");
    }

    private static final class GachaDropPityEvaluationAssert {
        static void assertStreak(GachaLedgerDb db, UUID player) {
            for (int i = 1; i <= 9; i++) {
                var eval =
                        db.evaluateDropPityTx(
                                player, GachaDropPitySource.CHEST, "chest-attempt-" + i, null,
                                List.of(), "COMMON", 10, 0L);
                assertFalse(eval.pityTriggered());
                assertEquals(i, eval.streakAfter());
            }
            var dup =
                    db.evaluateDropPityTx(
                            player, GachaDropPitySource.CHEST, "chest-attempt-9", null, List.of(),
                            "COMMON", 10, 0L);
            assertTrue(dup.duplicate());
            assertEquals(9, dup.streakAfter());
            var pity =
                    db.evaluateDropPityTx(
                            player, GachaDropPitySource.CHEST, "chest-attempt-10", null, List.of(),
                            "RARE", 10, 0L);
            assertTrue(pity.pityTriggered());
            assertEquals(List.of("RARE"), pity.grantedRarities());
            assertEquals(0, pity.streakAfter());
            var natural =
                    db.evaluateDropPityTx(
                            player, GachaDropPitySource.CHEST, "chest-attempt-11", null,
                            List.of("EPIC"), "COMMON", 10, 0L);
            assertEquals("NATURAL_HIT", natural.outcomeCategory());
            assertEquals(0, db.getMissStreak(player, GachaDropPitySource.CHEST));
        }
    }

    private static byte[] rawFrame(int magic, String json) {
        byte[] utf = json.getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf = ByteBuffer.allocate(5 + utf.length);
        buf.putInt(magic);
        buf.put((byte) 1);
        buf.put(utf);
        return buf.array();
    }

    private static byte[] gzip(byte[] raw) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
            gz.write(raw);
        }
        return out.toByteArray();
    }

    private static byte[] buildPlayerNbt(UUID player, String marker, int paperCount) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeByte(out, 10);
        writeUtf(out, "");
        // UUID int array
        writeEntryHeader(out, 11, "UUID");
        writeInt(out, 4);
        writeInt(out, (int) (player.getMostSignificantBits() >>> 32));
        writeInt(out, (int) player.getMostSignificantBits());
        writeInt(out, (int) (player.getLeastSignificantBits() >>> 32));
        writeInt(out, (int) player.getLeastSignificantBits());
        // BukkitValues { marker }
        writeEntryHeader(out, 10, "BukkitValues");
        writeEntryHeader(out, 8, PlayerdataNbtVerifier.MARKER_PDC_KEY);
        writeUtf(out, marker);
        writeByte(out, 0); // end BukkitValues
        // Inventory list of one compound
        writeEntryHeader(out, 9, "Inventory");
        writeByte(out, 10);
        writeInt(out, 1);
        writeEntryHeader(out, 1, "Slot");
        writeByte(out, 0);
        writeEntryHeader(out, 8, "id");
        writeUtf(out, "minecraft:paper");
        writeEntryHeader(out, 3, "count");
        writeInt(out, paperCount);
        writeEntryHeader(out, 10, "components");
        writeEntryHeader(out, 10, "minecraft:custom_data");
        writeEntryHeader(out, 10, "PublicBukkitValues");
        writeEntryHeader(out, 8, SlotFingerprintSpec.TICKET_RARITY_KEY);
        writeUtf(out, "COMMON");
        writeEntryHeader(out, 8, SlotFingerprintSpec.TICKET_ID_KEY);
        writeUtf(out, "t-1");
        writeByte(out, 0); // end PublicBukkitValues
        writeByte(out, 0); // end custom_data
        writeByte(out, 0); // end components
        writeByte(out, 0); // end item
        writeByte(out, 0); // end root
        return out.toByteArray();
    }

    private static void writeEntryHeader(ByteArrayOutputStream out, int tag, String name) throws Exception {
        writeByte(out, tag);
        writeUtf(out, name);
    }

    private static void writeByte(ByteArrayOutputStream out, int value) {
        out.write(value & 0xff);
    }

    private static void writeInt(ByteArrayOutputStream out, int value) {
        out.write((value >>> 24) & 0xff);
        out.write((value >>> 16) & 0xff);
        out.write((value >>> 8) & 0xff);
        out.write(value & 0xff);
    }

    private static void writeUtf(ByteArrayOutputStream out, String value) throws Exception {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.write((bytes.length >>> 8) & 0xff);
        out.write(bytes.length & 0xff);
        out.write(bytes);
    }

    // Referenced only to keep the canonical model imports used by future fixture growth.
    @SuppressWarnings("unused")
    private static List<Class<?>> modelTypes() {
        return List.of(
                CompoundVal.class, IntArrayVal.class, IntVal.class, StringVal.class, NbtValue.class);
    }
}
