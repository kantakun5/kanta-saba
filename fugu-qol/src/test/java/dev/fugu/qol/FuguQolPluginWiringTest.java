package dev.fugu.qol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.qol.command.ChunkLoaderCommand;
import dev.fugu.qol.command.QolCommand;
import dev.fugu.qol.feature.concrete.ConcreteMixerListener;
import dev.fugu.qol.feature.concrete.ConcreteMixerPorts;
import dev.fugu.qol.feature.concrete.ConcreteMixerService;
import dev.fugu.qol.feature.concrete.ConcreteMixerStore;
import dev.fugu.qol.feature.concrete.frames.InvisibleFramesListener;
import dev.fugu.qol.feature.concrete.frames.InvisibleFramesStore;
import dev.fugu.qol.feature.creeper.ChunkSealTracker;
import dev.fugu.qol.feature.creeper.CreeperPorts;
import dev.fugu.qol.feature.creeper.CreeperRecoverService;
import dev.fugu.qol.feature.creeper.CreeperStore;
import dev.fugu.qol.feature.dragon.CoreSqliteVerifier;
import dev.fugu.qol.feature.light.AnvilRepairFeature;
import dev.fugu.qol.feature.light.LightQolPorts;
import dev.fugu.qol.feature.loader.FuelChunkLoaderListener;
import dev.fugu.qol.feature.loader.FuelChunkLoaderService;
import dev.fugu.qol.feature.loader.LoaderProtectionPort;
import dev.fugu.qol.feature.loader.LoaderWorldPort;
import dev.fugu.qol.recovery.ApplyStartedRegistry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Wave 2c wiring verification (no live server): the exact supplier/helper paths
 * {@link FuguQolPlugin} uses for {@code diag metrics/identity}, {@code /qol reload} shrink,
 * the Paper {@link LoaderWorldPort} adapter, the real-{@link PlayerDatVerifier} concrete dat
 * port, the reflective bag port and the Core SQLite / bags.yml path resolution all fail closed
 * or report real values as wired.
 */
class FuguQolPluginWiringTest {

    @TempDir Path tempDir;

    private QolDatabase db;

    @BeforeEach
    void openDb() throws Exception {
        db = new QolDatabase(tempDir.resolve("qol-wiring.db"));
        db.open();
    }

    @AfterEach
    void closeDb() {
        if (db != null) {
            db.onDisable(false);
        }
    }

    @Test
    void diagMetricsReflectsRealCreeperServiceCounters() {
        var service = new CreeperRecoverService(
                new CreeperStore(db),
                CreeperPorts.Ports.failClosed(),
                QolConfig.defaults(),
                new ChunkSealTracker(db.bootGen()),
                null);
        service.metrics().incNewChunkLoad();
        service.metrics().incNewChunkLoad();
        service.metrics().incNewChunkLoad();
        service.metrics().incPopulate();
        service.metrics().incPopulate();
        service.metrics().incNonMainThread();
        service.metrics().incSealedChunk();
        service.metrics().incSealedChunk();
        service.metrics().incSealedChunk();
        service.metrics().incSealedChunk();

        // Same supplier shape the plugin installs: () -> creeperService.metrics()
        String json = QolCommand.buildMetricsJson(
                QolCommand.snapshotMetrics(db, new PlayerDatVerifier(), new ChunkActivationGuard(), service.metrics()));
        assertTrue(json.contains("\"creeper_new_chunk_load_count\":3"), json);
        assertTrue(json.contains("\"creeper_populate_event_count\":2"), json);
        assertTrue(json.contains("\"creeper_non_main_thread_event_count\":1"), json);
        assertTrue(json.contains("\"creeper_sealed_chunk_count\":4"), json);
        assertTrue(json.contains("\"db_health\":\"healthy\""), json);
    }

    @Test
    void diagIdentityCarriesAllWiredKeys() {
        String json = QolCommand.buildIdentityJson(
                QolCommand.snapshotIdentity(db, "hash123", true, "[]"));
        assertTrue(json.contains("\"plugin\":\"FuguQoL\""), json);
        assertTrue(json.contains("\"boot_id\":\"" + db.bootId() + "\""), json);
        assertTrue(json.contains("\"boot_gen\":" + db.bootGen()), json);
        assertTrue(json.contains("\"jvm_pid\":" + db.jvmPid()), json);
        assertTrue(json.contains("\"pid\":" + db.jvmPid()), json);
        assertTrue(json.contains("\"process_start_ms\":" + db.jvmStartMs()), json);
        assertTrue(json.contains("\"server_dir_hash\":\"hash123\""), json);
        assertTrue(json.contains("\"sqlite_code_source\":\""), json);
        assertTrue(json.contains("\"db_health\":\"healthy\""), json);
        assertTrue(json.contains("\"standalone_safe\":true"), json);
        assertTrue(json.contains("\"current_tick\":"), json);
        assertTrue(json.contains("\"spi_matrix\":[]"), json);
    }

    @Test
    void reloadHelperShrinksFailClosedOnBrokenOrMissingConfig() throws Exception {
        Path broken = tempDir.resolve("broken.yml");
        Files.writeString(broken, "enabled: [true\n", StandardCharsets.UTF_8);
        var brokenOutcome = FuguQolPlugin.loadConfigStrictOrAllDisabled(broken);
        assertFalse(brokenOutcome.valid());
        assertNotNull(brokenOutcome.errorDetail());
        for (QolConfig.Feature feature : QolConfig.Feature.values()) {
            assertFalse(
                    brokenOutcome.config().featureEnabled(feature),
                    "broken reload must disable " + feature);
        }

        var missingOutcome = FuguQolPlugin.loadConfigStrictOrAllDisabled(tempDir.resolve("does-not-exist.yml"));
        assertFalse(missingOutcome.valid());
        assertFalse(missingOutcome.config().featureEnabled(QolConfig.Feature.Q22_FUEL_CHUNK_LOADER));

        Path valid = tempDir.resolve("valid.yml");
        Files.writeString(valid, "enabled: false\n", StandardCharsets.UTF_8);
        var validOutcome = FuguQolPlugin.loadConfigStrictOrAllDisabled(valid);
        assertTrue(validOutcome.valid());
        assertNull(validOutcome.errorDetail());
        assertFalse(validOutcome.config().enabled());
    }

    @Test
    void paperLoaderWorldPortFailsClosedWithoutWorldOrPlugin() {
        LoaderWorldPort port = FuguQolPlugin.createPaperLoaderWorldPort(null);
        UUID worldUuid = UUID.randomUUID();
        assertFalse(port.isChunkLoaded(worldUuid, 0, 0));
        assertFalse(port.isBlockLodestone(worldUuid, 0, 64, 0));
        assertTrue(port.readChunkPdc(worldUuid, 0, 0).bothAbsent());
        assertEquals(0L, port.gameTime(worldUuid));
        assertFalse(port.pluginTicketHeld(worldUuid, 0, 0));
        // Ticket issue/remove with no world and no plugin must be a safe no-op.
        port.addPluginChunkTicket(worldUuid, 0, 0);
        port.removePluginChunkTicket(worldUuid, 0, 0);
        assertThrows(
                Exception.class,
                () -> port.loadChunkAsyncNoTicket(worldUuid, 0, 0).get(2, TimeUnit.SECONDS));
        // Null world ids are answered fail-closed, never thrown.
        assertFalse(port.isChunkLoaded(null, 0, 0));
        assertTrue(port.readChunkPdc(null, 0, 0).bothAbsent());
    }

    @Test
    void datVerificationPortFailsClosedForUnknownPlayerAndNullVerifier() {
        ConcreteMixerService.DatVerificationPort port =
                FuguQolPlugin.createDatVerificationPort(new PlayerDatVerifier());
        var unknown = port.verifyDelta(UUID.randomUUID(), "WHITE_CONCRETE");
        assertFalse(unknown.ok());
        assertFalse(unknown.stampOk());
        assertEquals(0L, unknown.delta());

        var nullArgs = port.verifyDelta(null, null);
        assertFalse(nullArgs.ok());

        var noVerifier = FuguQolPlugin.createDatVerificationPort(null).verifyDelta(UUID.randomUUID(), "WHITE_CONCRETE");
        assertFalse(noVerifier.ok());
        assertFalse(noVerifier.stampOk());
    }

    @Test
    void reflectiveBagPortFailsClosedWithoutBagsServiceOrPlayer() {
        var ports = ConcreteMixerPorts.Ports.withBags(new ConcreteMixerPorts.ReflectiveBagContentsAdapter());
        assertTrue(ports.bags().snapshotMaterialCounts(UUID.randomUUID(), "WHITE_CONCRETE").isEmpty());
        // Protection/guard stay fail-closed until the Wave 1b SPI adapters arrive.
        assertEquals(
                ConcreteMixerPorts.ProtectionVerdict.UNKNOWN,
                ports.protection().queryBlock(UUID.randomUUID(), 0, 64, 0));
        assertEquals(ConcreteMixerPorts.GuardDecision.UNKNOWN, ports.actionGuard().evaluate(UUID.randomUUID()));
    }

    @Test
    void coreDbAndBagsPathResolutionIsFailClosedWhenAbsent() throws Exception {
        Path serverDir = tempDir.resolve("server");
        // Real FuguCore DB file name (FuguCorePlugin opens getDataFolder()/fugu-core.db).
        assertEquals(
                serverDir.resolve("plugins").resolve("FuguCore").resolve("fugu-core.db"),
                FuguQolPlugin.resolveCoreDbPath(serverDir));
        assertNull(FuguQolPlugin.resolveBagsYml(serverDir));

        Path bags = serverDir.resolve("plugins").resolve("FuguBags").resolve("bags.yml");
        Files.createDirectories(bags.getParent());
        Files.writeString(bags, "", StandardCharsets.UTF_8);
        assertEquals(bags, FuguQolPlugin.resolveBagsYml(serverDir));

        // Missing Core DB: verification reports unconfirmed instead of throwing.
        var result = new CoreSqliteVerifier(FuguQolPlugin.resolveCoreDbPath(serverDir))
                .verifyPaid(new CoreSqliteVerifier.Basis(
                        "idem-wiring", "hash", "deployment", 1L, UUID.randomUUID(), 100L, "op-wiring"));
        assertFalse(result.confirmed());
    }

    @Test
    void serverDirDerivationUsesPluginsParent() {
        Path plugins = tempDir.resolve("server").resolve("plugins");
        assertEquals(tempDir.resolve("server"), FuguQolPlugin.serverDirOf(plugins));
        assertEquals(
                Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize(),
                FuguQolPlugin.serverDirOf(null));
    }

    @Test
    void datVerificationPortSevenArgFailsClosedForUnknownPlayerAndNullVerifier() {
        // New op-bound overload (Fix-A Worker 2): stamp + powder/result deltas, fail-closed.
        ConcreteMixerService.DatVerificationPort port =
                FuguQolPlugin.createDatVerificationPort(new PlayerDatVerifier());
        var unknown = port.verifyDelta(
                UUID.randomUUID(), "WHITE_CONCRETE", "op-wiring", 1L, "WHITE_CONCRETE_POWDER", -1L, 1L);
        assertFalse(unknown.ok());
        assertFalse(unknown.stampOk());
        assertEquals(0L, unknown.delta());

        var nullArgs = port.verifyDelta(null, null, null, 0L, null, 0L, 0L);
        assertFalse(nullArgs.ok());
        assertFalse(nullArgs.stampOk());

        var noVerifier = FuguQolPlugin.createDatVerificationPort(null)
                .verifyDelta(UUID.randomUUID(), "WHITE_CONCRETE", "op-wiring", 1L, "WHITE_CONCRETE_POWDER", 0L, 0L);
        assertFalse(noVerifier.ok());
        assertFalse(noVerifier.stampOk());
    }

    @Test
    void frameDatVerificationPortFailsClosedForUnknownPlayerAndNullVerifier() {
        var port = FuguQolPlugin.createFrameDatVerificationPort(new PlayerDatVerifier());
        assertFalse(port.verify(UUID.randomUUID(), "op-frame", 1L));
        assertFalse(port.verify(null, null, 0L));
        assertFalse(FuguQolPlugin.createFrameDatVerificationPort(null).verify(UUID.randomUUID(), "op-frame", 1L));
    }

    @Test
    void reloadIntakeReopenRequiresStageBAndAllHealthGates() throws Exception {
        // db from @BeforeEach is HEALTHY: only the full gate tuple reopens intake.
        assertTrue(FuguQolPlugin.shouldReopenIntakeAfterReload(true, false, true, false, db));
        // Stage B never reached: a successful reload alone must not open intake.
        assertFalse(FuguQolPlugin.shouldReopenIntakeAfterReload(false, false, true, false, db));
        assertFalse(FuguQolPlugin.shouldReopenIntakeAfterReload(true, true, true, false, db));
        assertFalse(FuguQolPlugin.shouldReopenIntakeAfterReload(true, false, false, false, db));
        assertFalse(FuguQolPlugin.shouldReopenIntakeAfterReload(true, false, true, true, db));
        assertFalse(FuguQolPlugin.shouldReopenIntakeAfterReload(true, false, true, false, null));

        // A closed (non-HEALTHY) database never reopens intake either.
        QolDatabase closed = new QolDatabase(tempDir.resolve("closed-reopen.db"));
        closed.open();
        closed.onDisable(false);
        assertFalse(FuguQolPlugin.shouldReopenIntakeAfterReload(true, false, true, false, closed));
    }

    @Test
    void cleanEligibleRequiresStageACompleteAndHealthyDb() throws Exception {
        // Patrol 4 P2-2: stageAComplete is mandatory even when everything else is fine.
        assertTrue(FuguQolPlugin.isCleanEligible(true, true, false, db));
        assertFalse(FuguQolPlugin.isCleanEligible(false, true, false, db));
        assertFalse(FuguQolPlugin.isCleanEligible(true, false, false, db));
        assertFalse(FuguQolPlugin.isCleanEligible(true, true, true, db));
        assertFalse(FuguQolPlugin.isCleanEligible(true, true, false, null));

        QolDatabase closed = new QolDatabase(tempDir.resolve("closed-clean.db"));
        closed.open();
        closed.onDisable(false);
        assertFalse(FuguQolPlugin.isCleanEligible(true, true, false, closed));
    }

    @Test
    void convergeWaitBudgetSharesThe5000MsDisableBudget() {
        // Max 2,000ms, never beyond the remaining shared budget.
        assertEquals(2_000L, FuguQolPlugin.convergeWaitBudgetMs(0L, 0L));
        assertEquals(2_000L, FuguQolPlugin.convergeWaitBudgetMs(0L, 3_000L));
        assertEquals(1_000L, FuguQolPlugin.convergeWaitBudgetMs(0L, 4_000L));
        assertEquals(1L, FuguQolPlugin.convergeWaitBudgetMs(0L, 4_999L));
        assertEquals(0L, FuguQolPlugin.convergeWaitBudgetMs(0L, 5_000L));
        assertEquals(0L, FuguQolPlugin.convergeWaitBudgetMs(0L, 6_000L));
        assertEquals(2_000L, FuguQolPlugin.convergeWaitBudgetMs(1_000L, 500L));
    }

    @Test
    void applyStartedUnionMergesRegistryAndLoaderOpIds() {
        assertEquals(
                Set.of("a", "b", "c"),
                FuguQolPlugin.unionApplyStarted(Set.of("a", "b"), Set.of("b", "c")));
        assertEquals(Set.of("a"), FuguQolPlugin.unionApplyStarted(Set.of("a"), null));
        assertEquals(Set.of("c"), FuguQolPlugin.unionApplyStarted(null, Set.of("c")));
        assertTrue(FuguQolPlugin.unionApplyStarted(null, null).isEmpty());
    }

    @Test
    void spiMatrixJsonRendersSupplierEntriesAndFailsClosedToEmptyArray() {
        // Wave 1b swap point: entries come from the supplier, never a fixed literal.
        assertEquals("[]", FuguQolPlugin.spiMatrixJson(List::of));
        assertEquals("[]", FuguQolPlugin.spiMatrixJson(null));
        assertEquals(
                "[\"qol-a\",\"qol-b\"]",
                FuguQolPlugin.spiMatrixJson(() -> List.of("qol-a", "qol-b")));
        // Diag schema unification: JSON-object entries are embedded verbatim (object array),
        // matching /enchantbridge diag identity.
        String objectEntry =
                "{\"contract\":\"ProtectedBlockQuerySpi\",\"plugin\":\"FuguQoL\",\"state\":\"REGISTERED_READY\","
                        + "\"provider\":\"fuguqol-protected-block\",\"reg_gen\":2,\"load_gen\":1,\"reason\":\"\"}";
        assertEquals(
                "[" + objectEntry + "]",
                FuguQolPlugin.spiMatrixJson(() -> List.of(objectEntry)));
        assertEquals(
                "[]",
                FuguQolPlugin.spiMatrixJson(
                        () -> {
                            throw new IllegalStateException("spi not registered");
                        }));
    }

    // ---- Q-10 absolute-count verification (mix/pickup, via the snapshot seam) ----

    private static PlayerDatVerifier.Verification verification(
            Map<Integer, PlayerDatVerifier.ItemEntry> inventory,
            Optional<PlayerDatVerifier.ItemEntry> offhand,
            Map<String, Object> bukkitValues) {
        return new PlayerDatVerifier.Verification(
                true, "ok", 1, 0, 0f, inventory, offhand, bukkitValues, bukkitValues.keySet());
    }

    private static PlayerDatVerifier.ItemEntry entry(int slot, String id, int count) {
        return new PlayerDatVerifier.ItemEntry(slot, id, count, 0, "fp");
    }

    private static Map<String, Object> stamp(String opId, long opGen) {
        Map<String, Object> values = new java.util.HashMap<>();
        values.put(
                PlayerDatVerifier.QOL_BUKKIT_VALUES_PREFIX + PlayerDatVerifier.OP_ID_KEY_SUFFIX, opId);
        values.put(
                PlayerDatVerifier.QOL_BUKKIT_VALUES_PREFIX + PlayerDatVerifier.OP_GEN_KEY_SUFFIX, opGen);
        return values;
    }

    @Test
    void verifyMixAbsoluteMatchesStampAndBothAbsoluteCounts() {
        var verifier = new PlayerDatVerifier();
        // Powder 9 in storage; result 2 in storage + 1 offhand representative = 3 absolute.
        var ok = verification(
                Map.of(
                        0, entry(0, "minecraft:white_concrete_powder", 9),
                        1, entry(1, "minecraft:white_concrete", 2)),
                Optional.of(entry(-106, "minecraft:white_concrete", 1)),
                stamp("op-mix", 7L));
        var result = FuguQolPlugin.verifyMixAbsoluteFromVerification(
                verifier, ok, "WHITE_CONCRETE", "op-mix", 7L, "WHITE_CONCRETE_POWDER", 0L, 9L, 3L);
        assertTrue(result.stampOk());
        assertTrue(result.ok());
        assertEquals(3L, result.delta(), "delta is the observed result increase over resultBefore");
    }

    @Test
    void verifyMixAbsoluteFailsClosedOnCountMismatchAndStampMismatch() {
        var verifier = new PlayerDatVerifier();
        var wrongPowderCount = verification(
                Map.of(
                        0, entry(0, "minecraft:white_concrete_powder", 10),
                        1, entry(1, "minecraft:white_concrete", 2)),
                Optional.of(entry(-106, "minecraft:white_concrete", 1)),
                stamp("op-mix", 7L));
        var countMismatch = FuguQolPlugin.verifyMixAbsoluteFromVerification(
                verifier, wrongPowderCount, "WHITE_CONCRETE", "op-mix", 7L, "WHITE_CONCRETE_POWDER", 0L, 9L, 3L);
        assertTrue(countMismatch.stampOk(), "stamp itself is fine; only the count must fail");
        assertFalse(countMismatch.ok());

        var wrongStamp = verification(
                Map.of(
                        0, entry(0, "minecraft:white_concrete_powder", 9),
                        1, entry(1, "minecraft:white_concrete", 2)),
                Optional.of(entry(-106, "minecraft:white_concrete", 1)),
                stamp("op-other", 8L));
        var stampMismatch = FuguQolPlugin.verifyMixAbsoluteFromVerification(
                verifier, wrongStamp, "WHITE_CONCRETE", "op-mix", 7L, "WHITE_CONCRETE_POWDER", 0L, 9L, 3L);
        assertFalse(stampMismatch.stampOk());
        assertFalse(stampMismatch.ok(), "stamp failure must fail closed even when counts match");

        assertFalse(FuguQolPlugin.verifyMixAbsoluteFromVerification(
                        verifier, null, "WHITE_CONCRETE", "op-mix", 7L, "WHITE_CONCRETE_POWDER", 0L, 9L, 3L)
                .ok());
        assertFalse(FuguQolPlugin.verifyMixAbsoluteFromVerification(
                        null, wrongStamp, "WHITE_CONCRETE", "op-mix", 7L, "WHITE_CONCRETE_POWDER", 0L, 9L, 3L)
                .ok());
    }

    @Test
    void verifyPickupAbsoluteMatchesExpectedAfterCountAndFailsClosedOnMismatch() {
        // Absolute recipient total: 5 stored + 1 offhand = 6; before=4, expectedAfter=6.
        var snapshot = verification(
                Map.of(1, entry(1, "minecraft:white_concrete", 5)),
                Optional.of(entry(-106, "minecraft:white_concrete", 1)),
                stamp("op-mix", 7L));
        var ok = FuguQolPlugin.verifyPickupAbsoluteFromVerification(snapshot, "WHITE_CONCRETE", 4L, 6L);
        assertTrue(ok.ok());
        assertEquals(2L, ok.delta(), "delta is count - resultBefore, as the pickup classifier expects");

        var mismatch = FuguQolPlugin.verifyPickupAbsoluteFromVerification(snapshot, "WHITE_CONCRETE", 4L, 7L);
        assertFalse(mismatch.ok());
        assertEquals(2L, mismatch.delta());

        var notOk = new PlayerDatVerifier.Verification(
                false, "bad", -1, -1, 0f, Map.of(), Optional.empty(), Map.of(), Set.of());
        assertFalse(FuguQolPlugin.verifyPickupAbsoluteFromVerification(notOk, "WHITE_CONCRETE", 4L, 6L).ok());
        assertFalse(FuguQolPlugin.verifyPickupAbsoluteFromVerification(null, "WHITE_CONCRETE", 4L, 6L).ok());
    }

    @Test
    void absoluteVerificationPortFailsClosedForUnknownPlayerAndNullVerifier() {
        ConcreteMixerService.DatVerificationPort port =
                FuguQolPlugin.createDatVerificationPort(new PlayerDatVerifier());
        assertFalse(port.verifyMixAbsolute(
                        UUID.randomUUID(), "WHITE_CONCRETE", "op-x", 1L, "WHITE_CONCRETE_POWDER", 1L, 0L, 0L, 1L)
                .ok());
        assertFalse(port.verifyPickupAbsolute(UUID.randomUUID(), "WHITE_CONCRETE", "op-x", 0L, 1L).ok());
        var noVerifier = FuguQolPlugin.createDatVerificationPort(null);
        assertFalse(noVerifier.verifyMixAbsolute(
                        UUID.randomUUID(), "WHITE_CONCRETE", "op-x", 1L, "WHITE_CONCRETE_POWDER", 1L, 0L, 0L, 1L)
                .ok());
        assertFalse(noVerifier.verifyPickupAbsolute(UUID.randomUUID(), "WHITE_CONCRETE", "op-x", 0L, 1L).ok());
        assertFalse(noVerifier.verifyPickupAbsolute(null, null, null, 0L, 0L).ok());
    }

    // ---- shared ApplyStartedRegistry + login-session wiring ----

    @Test
    void sharedApplyStartedRegistryIsPassedToEveryFeature() {
        var registry = new ApplyStartedRegistry();
        UUID session = UUID.randomUUID();
        var datVerifier = new PlayerDatVerifier();

        var anvil = new AnvilRepairFeature(
                null,
                () -> QolConfig.defaults(),
                LightQolPorts.Ports.FAIL_CLOSED,
                db,
                AnvilRepairFeature.datVerificationPort(datVerifier),
                () -> true,
                registry);
        assertSame(registry, anvil.applyStartedRegistry());

        var concreteService = new ConcreteMixerService(
                new ConcreteMixerStore(db),
                ConcreteMixerPorts.Ports.failClosed(),
                QolConfig.defaults(),
                () -> true,
                () -> db.bootGen());
        var concrete = new ConcreteMixerListener(
                null, concreteService, ConcreteMixerPorts.Ports.failClosed(), null, id -> session, registry);
        assertSame(registry, concrete.applyStartedRegistry());

        var invisible = new InvisibleFramesListener(
                null,
                new InvisibleFramesStore(db),
                ConcreteMixerPorts.Ports.failClosed(),
                () -> true,
                () -> true,
                () -> true,
                FuguQolPlugin.createFrameDatVerificationPort(datVerifier),
                () -> false,
                () -> db.bootGen(),
                id -> session,
                registry);
        assertSame(registry, invisible.applyStartedRegistry());

        var creeper = new CreeperRecoverService(
                new CreeperStore(db),
                CreeperPorts.Ports.failClosed(),
                () -> QolConfig.defaults(),
                new ChunkSealTracker(db.bootGen()),
                null,
                registry);
        assertSame(registry, creeper.applyStartedRegistry());

        var loaderService = new FuelChunkLoaderService(
                db,
                () -> QolConfig.defaults(),
                new ChunkActivationGuard(),
                LoaderProtectionPort.failClosed(),
                Runnable::run,
                registry);
        assertSame(registry, loaderService.applyStartedRegistry());

        var loaderListener = new FuelChunkLoaderListener(
                null,
                loaderService,
                LoaderWorldPort.failClosed(),
                LoaderProtectionPort.failClosed(),
                () -> QolConfig.defaults(),
                () -> true,
                () -> false,
                datVerifier,
                Runnable::run,
                () -> 0,
                registry);
        assertSame(registry, loaderListener.applyStartedRegistry());

        var chunkLoaderCommand = new ChunkLoaderCommand(loaderService, db, null, datVerifier, registry);
        assertSame(registry, chunkLoaderCommand.applyStartedRegistry());
    }

    @Test
    void loginSessionIssueLookupAndRevoke() {
        Map<UUID, UUID> sessions = new ConcurrentHashMap<>();
        UUID player = UUID.randomUUID();
        assertNull(FuguQolPlugin.lookupLoginSession(sessions, player));
        assertNull(FuguQolPlugin.lookupLoginSession(sessions, null));
        assertNull(FuguQolPlugin.issueLoginSession(sessions, null));

        UUID first = FuguQolPlugin.issueLoginSession(sessions, player);
        assertNotNull(first);
        assertNotEquals(player, first, "a login session is never the player UUID itself");
        assertEquals(first, FuguQolPlugin.lookupLoginSession(sessions, player));

        UUID relogin = FuguQolPlugin.issueLoginSession(sessions, player);
        assertNotNull(relogin);
        assertNotEquals(first, relogin, "relogin must issue a fresh session");
        assertEquals(relogin, FuguQolPlugin.lookupLoginSession(sessions, player));

        FuguQolPlugin.revokeLoginSession(sessions, player);
        assertNull(FuguQolPlugin.lookupLoginSession(sessions, player));
        // Null-safe revoke/lookup never throws.
        FuguQolPlugin.revokeLoginSession(sessions, null);
        FuguQolPlugin.revokeLoginSession(null, player);
    }

    // ---- single-deadline clamp calculations ----

    @Test
    void singleDeadlineBudgetsClampToRemainingTimeAndNeverGoNegative() {
        long startNanos = 1_000_000_000L;
        long deadlineNanos = startNanos + TimeUnit.MILLISECONDS.toNanos(5_000L);
        assertEquals(5_000L, FuguQolPlugin.remainingMsUntilDeadline(deadlineNanos, startNanos));
        assertEquals(
                1L,
                FuguQolPlugin.remainingMsUntilDeadline(
                        deadlineNanos, deadlineNanos - TimeUnit.MILLISECONDS.toNanos(1L)));
        assertEquals(0L, FuguQolPlugin.remainingMsUntilDeadline(deadlineNanos, deadlineNanos));
        assertEquals(
                0L,
                FuguQolPlugin.remainingMsUntilDeadline(
                        deadlineNanos, deadlineNanos + TimeUnit.MILLISECONDS.toNanos(1L)));

        assertEquals(500L, FuguQolPlugin.executorWaitBudgetMs(deadlineNanos, startNanos));
        assertEquals(
                100L,
                FuguQolPlugin.executorWaitBudgetMs(
                        deadlineNanos, deadlineNanos - TimeUnit.MILLISECONDS.toNanos(100L)));
        assertEquals(0L, FuguQolPlugin.executorWaitBudgetMs(deadlineNanos, deadlineNanos + 1L));

        assertEquals(2_000L, FuguQolPlugin.convergeWaitBudgetMsForDeadline(deadlineNanos, startNanos));
        assertEquals(
                1_000L,
                FuguQolPlugin.convergeWaitBudgetMsForDeadline(
                        deadlineNanos, deadlineNanos - TimeUnit.MILLISECONDS.toNanos(1_000L)));
        assertEquals(0L, FuguQolPlugin.convergeWaitBudgetMsForDeadline(deadlineNanos, deadlineNanos + 1L));

        // The database-side clamp helper follows the same never-negative rule.
        assertEquals(0L, QolDatabase.remainingMs(System.nanoTime() - 1_000_000L));
        assertTrue(QolDatabase.remainingMs(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(60_000L)) > 0L);
    }

    // ---- Wave 1b-2 SPI wiring: mending fragment + vanilla level.dat preset gate ----

    @Test
    void mendingFragmentAppendsBeforeClosingBraceAndIgnoresBlankOrNonObject() {
        String metrics = "{\"queue_depth\":1,\"db_health\":\"healthy\"}";
        assertEquals(
                "{\"queue_depth\":1,\"db_health\":\"healthy\",\"mending_tx_count\":42}",
                QolCommand.withMendingFragment(metrics, ",\"mending_tx_count\":42"));
        assertEquals(
                "{\"queue_depth\":1,\"db_health\":\"healthy\",\"mending_tx_count\":42}",
                QolCommand.withMendingFragment(metrics, "\"mending_tx_count\":42"));
        assertEquals(metrics, QolCommand.withMendingFragment(metrics, null));
        assertEquals(metrics, QolCommand.withMendingFragment(metrics, "  "));
        assertEquals("not-json", QolCommand.withMendingFragment("not-json", ",\"mending_tx_count\":1"));
        assertNull(QolCommand.withMendingFragment(null, ",\"mending_tx_count\":1"));
    }

    private Path writeLevelDat(String fileName, String settings) throws Exception {
        return writeLevelDat(fileName, "minecraft:overworld", "minecraft:noise", settings);
    }

    private Path writeLevelDat(String fileName, String dimensionName, String type, String settings) throws Exception {
        PureJavaNbt.Tag generator =
                PureJavaNbt.Tag.ofCompound(
                        "generator",
                        Map.of(
                                "type", PureJavaNbt.Tag.ofString("type", type),
                                "settings", PureJavaNbt.Tag.ofString("settings", settings)));
        PureJavaNbt.Tag dimension =
                PureJavaNbt.Tag.ofCompound(dimensionName, Map.of("generator", generator));
        PureJavaNbt.Tag dimensions =
                PureJavaNbt.Tag.ofCompound("dimensions", Map.of(dimensionName, dimension));
        PureJavaNbt.Tag worldGen =
                PureJavaNbt.Tag.ofCompound("WorldGenSettings", Map.of("dimensions", dimensions));
        PureJavaNbt.Tag root =
                PureJavaNbt.Tag.ofCompound("", Map.of("Data", PureJavaNbt.Tag.ofCompound("Data", Map.of("WorldGenSettings", worldGen))));
        Path file = tempDir.resolve(fileName);
        Files.write(file, PureJavaNbt.gzip(root));
        return file;
    }

    private Path writeMinimalLevelDat(Path worldRoot) throws Exception {
        Files.createDirectories(worldRoot);
        PureJavaNbt.Tag root = PureJavaNbt.Tag.ofCompound(
                "", Map.of("Data", PureJavaNbt.Tag.ofCompound("Data", Map.of())));
        Path levelDat = worldRoot.resolve("level.dat");
        Files.write(levelDat, PureJavaNbt.gzip(root));
        return levelDat;
    }

    private Path savedData262Path(Path worldRoot) {
        return worldRoot.resolve("dimensions").resolve("minecraft").resolve("overworld")
                .resolve("data").resolve("minecraft").resolve("world_gen_settings.dat");
    }

    private Path writeWorldGenSettingsDat(Path file, String dimensionName, String type, String settings)
            throws Exception {
        PureJavaNbt.Tag generator =
                PureJavaNbt.Tag.ofCompound(
                        "generator",
                        Map.of(
                                "type", PureJavaNbt.Tag.ofString("type", type),
                                "settings", PureJavaNbt.Tag.ofString("settings", settings)));
        PureJavaNbt.Tag dimension =
                PureJavaNbt.Tag.ofCompound(dimensionName, Map.of("generator", generator));
        PureJavaNbt.Tag dimensions =
                PureJavaNbt.Tag.ofCompound("dimensions", Map.of(dimensionName, dimension));
        PureJavaNbt.Tag root =
                PureJavaNbt.Tag.ofCompound(
                        "", Map.of("data", PureJavaNbt.Tag.ofCompound("data", Map.of("dimensions", dimensions))));
        Files.createDirectories(file.getParent());
        Files.write(file, PureJavaNbt.gzip(root));
        return file;
    }

    @Test
    void vanillaLevelDatCheckerAcceptsStandardPresetsOnly() throws Exception {
        Path standard = writeLevelDat("level-standard.dat", "minecraft:overworld");
        assertTrue(VanillaLevelDatChecker.hasOnlyStandardGeneratorPresets(standard));

        Path custom = writeLevelDat("level-custom.dat", "minecraft:custom_preset");
        assertFalse(
                VanillaLevelDatChecker.hasOnlyStandardGeneratorPresets(custom),
                "non-standard datapack generator preset must fail closed");

        assertFalse(VanillaLevelDatChecker.hasOnlyStandardGeneratorPresets(tempDir.resolve("missing.dat")));
        Path garbage = tempDir.resolve("level-garbage.dat");
        Files.write(garbage, new byte[] {1, 2, 3});
        assertFalse(VanillaLevelDatChecker.hasOnlyStandardGeneratorPresets(garbage));
        assertFalse(VanillaLevelDatChecker.hasOnlyStandardGeneratorPresets(null));
    }

    @Test
    void vanillaLevelDatCheckerAcceptsNetherAndEndPresetAliases() throws Exception {
        // Paper/vanilla spellings: nether = minecraft:nether | minecraft:the_nether,
        // end = minecraft:end | minecraft:the_end. Both must be accepted.
        assertTrue(VanillaLevelDatChecker.hasOnlyStandardGeneratorPresets(
                writeLevelDat("level-nether.dat", "minecraft:the_nether", "minecraft:noise", "minecraft:nether")));
        assertTrue(VanillaLevelDatChecker.hasOnlyStandardGeneratorPresets(
                writeLevelDat("level-the-nether.dat", "minecraft:the_nether", "minecraft:noise", "minecraft:the_nether")));
        assertTrue(VanillaLevelDatChecker.hasOnlyStandardGeneratorPresets(
                writeLevelDat("level-end.dat", "minecraft:the_end", "minecraft:noise", "minecraft:end")));
        assertTrue(VanillaLevelDatChecker.hasOnlyStandardGeneratorPresets(
                writeLevelDat("level-the-end.dat", "minecraft:the_end", "minecraft:noise", "minecraft:the_end")));

        // Abnormal: custom nether/end presets and non-noise generator types fail closed.
        assertFalse(VanillaLevelDatChecker.hasOnlyStandardGeneratorPresets(
                writeLevelDat("level-nether-custom.dat", "minecraft:the_nether", "minecraft:noise", "minecraft:custom_nether")));
        assertFalse(VanillaLevelDatChecker.hasOnlyStandardGeneratorPresets(
                writeLevelDat("level-end-custom.dat", "minecraft:the_end", "minecraft:noise", "minecraft:custom_end")));
        assertFalse(VanillaLevelDatChecker.hasOnlyStandardGeneratorPresets(
                writeLevelDat("level-flat.dat", "minecraft:overworld", "minecraft:flat", "minecraft:overworld")));
    }

    @Test
    void vanillaLevelDatCheckerAccepts262SavedDataStandardPresetsOnly() throws Exception {
        // 26.2 layout: level.dat has no WorldGenSettings; presets live in SavedData
        // dimensions/minecraft/overworld/data/minecraft/world_gen_settings.dat
        // (root {data:{dimensions:{...}}}, same generator structure as legacy).
        Path standardRoot = tempDir.resolve("world-standard262");
        Path standardLevelDat = writeMinimalLevelDat(standardRoot);
        writeWorldGenSettingsDat(
                savedData262Path(standardRoot), "minecraft:overworld", "minecraft:noise", "minecraft:overworld");
        assertTrue(VanillaLevelDatChecker.hasOnlyStandardGeneratorPresets(standardLevelDat));

        Path customRoot = tempDir.resolve("world-custom262");
        Path customLevelDat = writeMinimalLevelDat(customRoot);
        writeWorldGenSettingsDat(
                savedData262Path(customRoot), "minecraft:overworld", "minecraft:noise", "minecraft:custom_preset");
        assertFalse(
                VanillaLevelDatChecker.hasOnlyStandardGeneratorPresets(customLevelDat),
                "non-standard SavedData generator preset must fail closed");

        Path flatRoot = tempDir.resolve("world-flat262");
        Path flatLevelDat = writeMinimalLevelDat(flatRoot);
        writeWorldGenSettingsDat(
                savedData262Path(flatRoot), "minecraft:overworld", "minecraft:flat", "minecraft:overworld");
        assertFalse(
                VanillaLevelDatChecker.hasOnlyStandardGeneratorPresets(flatLevelDat),
                "non-noise SavedData generator type must fail closed");

        // Fallback location <worldRoot>/data/minecraft/world_gen_settings.dat, no primary file.
        Path fallbackRoot = tempDir.resolve("world-fallback262");
        Path fallbackLevelDat = writeMinimalLevelDat(fallbackRoot);
        writeWorldGenSettingsDat(
                fallbackRoot.resolve("data").resolve("minecraft").resolve("world_gen_settings.dat"),
                "minecraft:overworld",
                "minecraft:noise",
                "minecraft:overworld");
        assertTrue(VanillaLevelDatChecker.hasOnlyStandardGeneratorPresets(fallbackLevelDat));
    }

    @Test
    void vanillaLevelDatCheckerFailsClosedWhen262SavedDataMissingOrCorrupt() throws Exception {
        Path missingRoot = tempDir.resolve("world-missing262");
        Path missingLevelDat = writeMinimalLevelDat(missingRoot);
        assertFalse(
                VanillaLevelDatChecker.hasOnlyStandardGeneratorPresets(missingLevelDat),
                "missing world_gen_settings.dat must fail closed");

        Path corruptRoot = tempDir.resolve("world-corrupt262");
        Path corruptLevelDat = writeMinimalLevelDat(corruptRoot);
        Path corruptFile = savedData262Path(corruptRoot);
        Files.createDirectories(corruptFile.getParent());
        Files.write(corruptFile, new byte[] {1, 2, 3});
        assertFalse(
                VanillaLevelDatChecker.hasOnlyStandardGeneratorPresets(corruptLevelDat),
                "corrupt world_gen_settings.dat must fail closed");
    }
}
