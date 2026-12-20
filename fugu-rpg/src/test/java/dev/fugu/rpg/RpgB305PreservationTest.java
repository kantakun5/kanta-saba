package dev.fugu.rpg;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import dev.fugu.rpg.catchup.CatchUpActivity;
import dev.fugu.rpg.catchup.CatchUpBonus;
import dev.fugu.rpg.catchup.CatchUpLedger;
import dev.fugu.rpg.catchup.CatchUpSettings;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-305 preservation contract for {@code lifetime-xp.yml} / {@code catch-up.yml} (strict load,
 * non-overwriting {@code .corrupt-*} copies, atomic saves, rollback) plus the caller-side gates
 * in {@link CatchUpBonus} and {@link AttackTreeService#tryUnlock}.
 */
class RpgB305PreservationTest {

    private static final String LETTER_UUID = "123e4567-e89b-12d3-a456-426614174000";

    private static Logger logger() {
        return Logger.getLogger("b305-preservation-test");
    }

    private static LifetimeXpStore lifetimeStore(Path file) {
        return new LifetimeXpStore(file, logger());
    }

    private static CatchUpLedger ledgerStore(Path file) {
        return new CatchUpLedger(file, logger());
    }

    private static CatchUpBonus bonus(LifetimeXpStore lifetime, CatchUpLedger ledger) {
        return new CatchUpBonus(
                CatchUpSettings.defaults(),
                () -> 11,
                lifetime,
                ledger,
                new CatchUpActivity(60L),
                () -> 10_000L);
    }

    private static List<Path> corruptCopies(Path dir, String fileName) throws IOException {
        try (Stream<Path> stream = Files.list(dir)) {
            return stream
                    .filter(p -> p.getFileName().toString().startsWith(fileName + ".corrupt-"))
                    .sorted()
                    .toList();
        }
    }

    private static List<Path> tmpFiles(Path dir) throws IOException {
        try (Stream<Path> stream = Files.list(dir)) {
            return stream.filter(p -> p.getFileName().toString().endsWith(".tmp")).sorted().toList();
        }
    }

    /** A file path whose parent is a regular file: strict load sees "absent", save must fail. */
    private static Path blockedFile(Path dir, String fileName) throws IOException {
        Path blocker = dir.resolve("blocker");
        Files.writeString(blocker, "x");
        return blocker.resolve(fileName);
    }

    /**
     * Store-backed {@code RuntimePort} fake mirroring {@code BukkitRuntimePort}: health gates and
     * XP writes go through the real stores, so degraded/blocked-save scenarios exercise the
     * provider's fail-closed notices against real store behaviour.
     */
    private static final class FakeRuntime implements RpgHubPanelProvider.RuntimePort {
        boolean online = true;
        final Map<String, Boolean> perms = new HashMap<>();
        final List<RpgHubPanelProvider.OnlinePlayerSummary> players = new ArrayList<>();
        LifetimeXpStore xpStore;
        CatchUpBonus catchUp;

        @Override
        public boolean isEnabled() {
            return true;
        }

        @Override
        public boolean isPrimaryThread() {
            return true;
        }

        @Override
        public void scheduleSync(Runnable task) {
            task.run();
        }

        @Override
        public boolean isOnline(UUID playerId) {
            return online;
        }

        @Override
        public RpgHubPanelProvider.Access checkAccess(UUID playerId, String permission) {
            return online ? RpgHubPanelProvider.Access.ALLOWED : RpgHubPanelProvider.Access.OFFLINE;
        }

        @Override
        public boolean hasPermission(UUID playerId, String permission) {
            return online && Boolean.TRUE.equals(perms.get(permission));
        }

        @Override
        public void openRunes(UUID playerId) {}

        @Override
        public List<RpgHubPanelProvider.OnlinePlayerSummary> onlinePlayers() {
            return List.copyOf(players);
        }

        @Override
        public RpgHubPanelProvider.HuntOpSummary huntSummary() {
            return new RpgHubPanelProvider.HuntOpSummary(false, true, "待機中", true);
        }

        @Override
        public long grantXp(UUID targetId, long amount) {
            return amount + 500L;
        }

        @Override
        public long setXp(UUID targetId, long amount) {
            return amount;
        }

        @Override
        public boolean canGrantXp() {
            return xpStore != null && xpStore.ensureHealthy();
        }

        @Override
        public boolean canSetXp() {
            return xpStore != null
                    && xpStore.ensureHealthy()
                    && catchUp != null
                    && catchUp.isHealthy();
        }

        @Override
        public RpgHubPanelProvider.XpWriteResult tryGrantXp(UUID targetId, long amount) {
            if (xpStore != null) {
                boolean ok = xpStore.tryAddAndSave(targetId, amount);
                return new RpgHubPanelProvider.XpWriteResult(ok, xpStore.get(targetId));
            }
            return new RpgHubPanelProvider.XpWriteResult(true, grantXp(targetId, amount));
        }

        @Override
        public RpgHubPanelProvider.XpWriteResult trySetXp(UUID targetId, long amount) {
            if (xpStore != null && catchUp != null) {
                boolean ok = catchUp.trySetProgress(targetId, amount);
                return new RpgHubPanelProvider.XpWriteResult(ok, xpStore.get(targetId));
            }
            return new RpgHubPanelProvider.XpWriteResult(true, setXp(targetId, amount));
        }

        @Override
        public String setHuntArenaHere(UUID actorId) {
            return "";
        }

        @Override
        public String stopHunt() {
            return "";
        }
    }

    private record OpFixture(
            RpgHubPanelProvider provider,
            FakeRuntime runtime,
            CatchUpBonus catchUp,
            UUID opId,
            UUID targetId) {}

    private static OpFixture opFixture(
            Path dir, LifetimeXpStore xpStore, CatchUpLedger ledger) {
        FakeRuntime rt = new FakeRuntime();
        CatchUpBonus catchUp = bonus(xpStore, ledger);
        rt.xpStore = xpStore;
        rt.catchUp = catchUp;
        UUID opId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        rt.players.add(new RpgHubPanelProvider.OnlinePlayerSummary(opId, "Admin", 100L, 0));
        rt.players.add(new RpgHubPanelProvider.OnlinePlayerSummary(targetId, "Hanako", 500L, 1));
        rt.perms.put(RpgHubPanelProvider.PERM_PROGRESS_GRANT, true);
        SkillPointService sp = new SkillPointService(xpStore);
        AttackTreeService tree = new AttackTreeService(dir.resolve("attack-tree.yml"), logger());
        RpgHubPanelProvider provider =
                new RpgHubPanelProvider(xpStore, sp, tree, catchUp, true, rt);
        // inspect() populates OpState.lastPlayerIds (Admin=0, Hanako=1); without it,
        // select_player_1 cannot resolve Hanako and falls back to the actor (Admin).
        provider.inspect(
                        HubPanelRequest.inspect(opId, "Admin", RpgHubPanelProvider.ENTRY_OP_RPG))
                .join();
        return new OpFixture(provider, rt, catchUp, opId, targetId);
    }

    private static HubPanelView opAct(OpFixture fixture, String actionId) {
        return fixture
                .provider()
                .act(
                        HubPanelRequest.action(
                                fixture.opId(), "Admin", RpgHubPanelProvider.ENTRY_OP_RPG, actionId))
                .join();
    }

    private static HubPanelView opAct(OpFixture fixture, String actionId, String input) {
        return fixture
                .provider()
                .act(
                        HubPanelRequest.action(
                                fixture.opId(),
                                "Admin",
                                RpgHubPanelProvider.ENTRY_OP_RPG,
                                actionId,
                                input))
                .join();
    }

    /**
     * Selects Hanako via {@code select_player_1} (index 1 in {@code onlinePlayers()} order:
     * Admin=0, Hanako=1) and verifies the OK notice. Requires {@link #opFixture}'s inspect()
     * to have populated {@code lastPlayerIds} first.
     */
    private static void opSelectHanako(OpFixture fixture) {
        HubPanelView selected = opAct(fixture, "select_player_1");
        assertEquals(HubPanelView.TONE_OK, selected.noticeTone());
        assertEquals("対象プレイヤーを選択しました: Hanako", selected.notice());
    }

    private static boolean tryCreateSymbolicLink(Path link, Path target) {
        try {
            Files.createSymbolicLink(link, target);
            return true;
        } catch (IOException | RuntimeException ex) {
            // FileSystemException (IOException) / UnsupportedOperationException (RuntimeException)
            // on hosts without symlink privilege: deterministic path-kind assertions still run.
            return false;
        }
    }

    /** {@code CatchUpLedger} is in another package; its package-private helpers need reflection. */
    private static boolean ledgerPathKind(String methodName, Path path) throws Exception {
        Method method = CatchUpLedger.class.getDeclaredMethod(methodName, Path.class);
        method.setAccessible(true);
        return (Boolean) method.invoke(null, path);
    }

    private static void invokeLedgerPreserve(CatchUpLedger ledger, long epochMillis)
            throws Exception {
        Method method =
                CatchUpLedger.class.getDeclaredMethod("preserveCorruptCopy", long.class);
        method.setAccessible(true);
        method.invoke(ledger, epochMillis);
    }

    private static List<String> invalidContents(UUID id) {
        String key = id.toString();
        String upper = LETTER_UUID.toUpperCase(Locale.ROOT);
        return List.of(
                "",
                "  \n",
                key + ": 1\n" + key + ": 2\n",
                "not-a-uuid: 10\n",
                LETTER_UUID + ": 1\n" + upper + ": 2\n",
                key + ": -1\n",
                key + ": \"10\"\n",
                key + ": 1.5\n",
                key + ": true\n",
                key + ":\n",
                key + ":\n  nested: 1\n",
                key + ": [1, 2]\n",
                "- 1\n- 2\n");
    }

    // ------------------------------------------------------------------ absent / empty

    @Test
    void absentFileLoadsHealthyAndPureGettersDoNotLoad(@TempDir Path dir) {
        LifetimeXpStore lifetime = lifetimeStore(dir.resolve("lifetime-xp.yml"));
        // Pure getters must not trigger the lazy load.
        assertFalse(lifetime.isLoadedSuccessfully());
        assertEquals(0L, lifetime.loadGeneration());
        assertFalse(lifetime.isLoaded());
        assertFalse(lifetime.isDegraded());
        assertEquals(0L, lifetime.get(UUID.randomUUID()));
        assertFalse(lifetime.known(UUID.randomUUID()));
        assertEquals(0L, lifetime.loadGeneration(), "pure getters must stay lazy");

        assertTrue(lifetime.ensureHealthy());
        assertTrue(lifetime.isLoadedSuccessfully());
        assertTrue(lifetime.isLoaded());
        assertFalse(lifetime.isDegraded());
        assertEquals(1L, lifetime.loadGeneration());

        CatchUpLedger ledger = ledgerStore(dir.resolve("catch-up.yml"));
        assertFalse(ledger.isLoadedSuccessfully());
        assertEquals(0L, ledger.loadGeneration());
        assertFalse(ledger.isDegraded());
        assertTrue(ledger.ensureHealthy());
        assertTrue(ledger.isLoadedSuccessfully());
        assertEquals(1L, ledger.loadGeneration());
    }

    @Test
    void emptySaveIsCanonicalBracesAndReloads(@TempDir Path dir) throws Exception {
        Path lifetimeFile = dir.resolve("lifetime-xp.yml");
        LifetimeXpStore lifetime = lifetimeStore(lifetimeFile);
        assertTrue(lifetime.ensureHealthy());
        assertTrue(lifetime.trySave());
        assertEquals("{}\n", Files.readString(lifetimeFile));
        assertTrue(Files.size(lifetimeFile) > 0L, "0-byte output is forbidden");

        LifetimeXpStore reloadedLifetime = lifetimeStore(lifetimeFile);
        reloadedLifetime.load();
        assertTrue(reloadedLifetime.isLoadedSuccessfully());
        assertEquals(1L, reloadedLifetime.loadGeneration());
        UUID id = UUID.randomUUID();
        assertFalse(reloadedLifetime.known(id));

        Path ledgerFile = dir.resolve("catch-up.yml");
        CatchUpLedger ledger = ledgerStore(ledgerFile);
        assertTrue(ledger.ensureHealthy());
        assertTrue(ledger.trySave());
        assertEquals("{}\n", Files.readString(ledgerFile));
        assertTrue(Files.size(ledgerFile) > 0L, "0-byte output is forbidden");

        CatchUpLedger reloadedLedger = ledgerStore(ledgerFile);
        reloadedLedger.load();
        assertTrue(reloadedLedger.isLoadedSuccessfully());
        assertFalse(reloadedLedger.known(id));
        assertTrue(tmpFiles(dir).isEmpty(), "no tmp file may remain after a successful save");
    }

    @Test
    void successfulRoundTripPersistsValues(@TempDir Path dir) throws Exception {
        UUID id = UUID.randomUUID();
        Path lifetimeFile = dir.resolve("lifetime-xp.yml");
        LifetimeXpStore lifetime = lifetimeStore(lifetimeFile);
        assertTrue(lifetime.tryAddAndSave(id, 100L));
        assertEquals(100L, lifetime.get(id));
        assertTrue(lifetime.trySetAndSave(id, 123_456L));
        LifetimeXpStore reloadedLifetime = lifetimeStore(lifetimeFile);
        reloadedLifetime.load();
        assertEquals(123_456L, reloadedLifetime.get(id));
        assertTrue(reloadedLifetime.known(id));

        Path ledgerFile = dir.resolve("catch-up.yml");
        CatchUpLedger ledger = ledgerStore(ledgerFile);
        assertTrue(ledger.trySetAndSave(id, 42L));
        CatchUpLedger reloadedLedger = ledgerStore(ledgerFile);
        reloadedLedger.load();
        assertEquals(42L, reloadedLedger.get(id));
        assertTrue(tmpFiles(dir).isEmpty());
    }

    // ------------------------------------------------------------------ strict rejection

    @Test
    void lifetimeRejectsInvalidContents(@TempDir Path dir) throws Exception {
        List<String> cases = invalidContents(UUID.randomUUID());
        for (int i = 0; i < cases.size(); i++) {
            Path caseDir = dir.resolve("case-" + i);
            Files.createDirectories(caseDir);
            Path file = caseDir.resolve("lifetime-xp.yml");
            Files.writeString(file, cases.get(i));
            LifetimeXpStore store = lifetimeStore(file);
            store.load();
            assertFalse(store.isLoadedSuccessfully(), "case " + i + " must be rejected");
            assertEquals(0L, store.loadGeneration(), "case " + i);
            assertTrue(store.isDegraded(), "case " + i);
            assertFalse(store.isLoaded(), "degraded store must report not-loaded (TAB UNKNOWN)");
            assertEquals(cases.get(i), Files.readString(file), "original file must be untouched");
        }
    }

    @Test
    void ledgerRejectsInvalidContents(@TempDir Path dir) throws Exception {
        List<String> cases = invalidContents(UUID.randomUUID());
        for (int i = 0; i < cases.size(); i++) {
            Path caseDir = dir.resolve("case-" + i);
            Files.createDirectories(caseDir);
            Path file = caseDir.resolve("catch-up.yml");
            Files.writeString(file, cases.get(i));
            CatchUpLedger store = ledgerStore(file);
            store.load();
            assertFalse(store.isLoadedSuccessfully(), "case " + i + " must be rejected");
            assertEquals(0L, store.loadGeneration(), "case " + i);
            assertTrue(store.isDegraded(), "case " + i);
            assertEquals(cases.get(i), Files.readString(file), "original file must be untouched");
        }
    }

    @Test
    void lifetimeDirectoryIsRejectedWithoutPreservationCopy(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("lifetime-xp.yml");
        Files.createDirectory(file);
        LifetimeXpStore store = lifetimeStore(file);
        store.load();
        assertFalse(store.isLoadedSuccessfully());
        assertEquals(0L, store.loadGeneration());
        assertTrue(store.isDegraded());
        assertFalse(store.isLoaded());

        UUID id = UUID.randomUUID();
        assertEquals(0L, store.add(id, 100L), "degraded add must not mutate memory");
        assertFalse(store.known(id));
        store.set(id, 100L);
        assertFalse(store.known(id), "degraded set must not mutate memory");
        assertFalse(store.trySave());
        store.save();
        assertFalse(store.tryAddAndSave(id, 1L));
        assertFalse(store.trySetAndSave(id, 1L));
        assertFalse(store.known(id));
        assertTrue(Files.isDirectory(file), "the directory path must never be overwritten");
        assertTrue(corruptCopies(dir, "lifetime-xp.yml").isEmpty());
    }

    @Test
    void ledgerDirectoryIsRejectedWithoutPreservationCopy(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("catch-up.yml");
        Files.createDirectory(file);
        CatchUpLedger store = ledgerStore(file);
        store.load();
        assertFalse(store.isLoadedSuccessfully());
        assertTrue(store.isDegraded());

        UUID id = UUID.randomUUID();
        assertEquals(0L, store.add(id, 100L));
        assertFalse(store.known(id));
        store.set(id, 100L);
        assertFalse(store.known(id));
        assertFalse(store.trySave());
        store.save();
        assertFalse(store.trySetAndSave(id, 1L));
        assertTrue(Files.isDirectory(file));
        assertTrue(corruptCopies(dir, "catch-up.yml").isEmpty());
    }

    // ------------------------------------------------------------------ preservation copies

    @Test
    void lifetimeCorruptFileGetsPreservationCopyAndOriginalIsUntouched(@TempDir Path dir)
            throws Exception {
        UUID id = UUID.randomUUID();
        Path file = dir.resolve("lifetime-xp.yml");
        String corrupt = id + ": not-a-number\n";
        Files.writeString(file, corrupt);

        LifetimeXpStore store = lifetimeStore(file);
        store.load();
        assertFalse(store.isLoadedSuccessfully());
        assertFalse(store.isLoaded(), "TAB must fall back to UNKNOWN while degraded");
        assertEquals(corrupt, Files.readString(file));

        List<Path> copies = corruptCopies(dir, "lifetime-xp.yml");
        assertEquals(1, copies.size());
        assertArrayEquals(
                Files.readAllBytes(file), Files.readAllBytes(copies.get(0)));

        // A second failed load must add a new copy, never overwrite the first.
        store.load();
        assertEquals(2, corruptCopies(dir, "lifetime-xp.yml").size());
        assertEquals(corrupt, Files.readString(file));

        // Shutdown-style save while degraded must not overwrite the original.
        store.save();
        assertFalse(store.trySave());
        assertEquals(corrupt, Files.readString(file));
    }

    @Test
    void ledgerCorruptFileGetsPreservationCopyAndOriginalIsUntouched(@TempDir Path dir)
            throws Exception {
        UUID id = UUID.randomUUID();
        Path file = dir.resolve("catch-up.yml");
        String corrupt = id + ": -5\n";
        Files.writeString(file, corrupt);

        CatchUpLedger store = ledgerStore(file);
        store.load();
        assertFalse(store.isLoadedSuccessfully());
        assertEquals(corrupt, Files.readString(file));

        List<Path> copies = corruptCopies(dir, "catch-up.yml");
        assertEquals(1, copies.size());
        assertArrayEquals(Files.readAllBytes(file), Files.readAllBytes(copies.get(0)));

        store.save();
        assertFalse(store.trySave());
        assertEquals(corrupt, Files.readString(file));
    }

    @Test
    void failedReloadLeavesRunningMapUntouched(@TempDir Path dir) throws Exception {
        UUID id = UUID.randomUUID();
        Path lifetimeFile = dir.resolve("lifetime-xp.yml");
        Files.writeString(lifetimeFile, id + ": 123\n");
        LifetimeXpStore lifetime = lifetimeStore(lifetimeFile);
        lifetime.load();
        assertTrue(lifetime.isLoadedSuccessfully());
        assertEquals(123L, lifetime.get(id));

        String corrupt = id + ": broken\n";
        Files.writeString(lifetimeFile, corrupt);
        lifetime.load();
        assertFalse(lifetime.isLoadedSuccessfully());
        assertEquals(0L, lifetime.loadGeneration());
        assertEquals(123L, lifetime.get(id), "running map must survive a failed reload");
        assertEquals(123L, lifetime.add(id, 1L), "degraded add must be suppressed");
        lifetime.set(id, 999L);
        assertEquals(123L, lifetime.get(id), "degraded set must be suppressed");
        lifetime.save();
        assertEquals(corrupt, Files.readString(lifetimeFile));

        Path ledgerFile = dir.resolve("catch-up.yml");
        Files.writeString(ledgerFile, id + ": 77\n");
        CatchUpLedger ledger = ledgerStore(ledgerFile);
        ledger.load();
        assertEquals(77L, ledger.get(id));
        Files.writeString(ledgerFile, id + ": -1\n");
        ledger.load();
        assertFalse(ledger.isLoadedSuccessfully());
        assertEquals(77L, ledger.get(id));
        ledger.set(id, 1L);
        assertEquals(77L, ledger.get(id));
    }

    // ------------------------------------------------------------------ rollback on save failure

    @Test
    void lifetimeTryAddAndTrySetRollBackOnSaveFailure(@TempDir Path dir) throws Exception {
        Path file = blockedFile(dir, "lifetime-xp.yml");
        LifetimeXpStore store = lifetimeStore(file);
        assertTrue(store.ensureHealthy(), "absent-under-blocker loads as healthy empty");

        UUID id = UUID.randomUUID();
        assertFalse(store.tryAddAndSave(id, 100L));
        assertFalse(store.known(id), "failed tryAddAndSave must roll back to absent");
        assertEquals(0L, store.get(id));

        store.set(id, 50L);
        assertFalse(store.trySetAndSave(id, 999L));
        assertEquals(50L, store.get(id), "failed trySetAndSave must restore the old value");
        assertFalse(store.tryAddAndSave(id, 10L));
        assertEquals(50L, store.get(id));
    }

    @Test
    void ledgerTrySetRollsBackOnSaveFailure(@TempDir Path dir) throws Exception {
        Path file = blockedFile(dir, "catch-up.yml");
        CatchUpLedger store = ledgerStore(file);
        assertTrue(store.ensureHealthy());

        UUID id = UUID.randomUUID();
        assertFalse(store.trySetAndSave(id, 100L));
        assertFalse(store.known(id));

        store.set(id, 30L);
        assertFalse(store.trySetAndSave(id, 999L));
        assertEquals(30L, store.get(id));
        assertFalse(store.tryAddAndSave(id, 5L));
        assertEquals(30L, store.get(id));
    }

    @Test
    void catchUpBonusTrySetProgressSuccessAndRollback(@TempDir Path dir) throws Exception {
        // Success: both stores persisted.
        {
            LifetimeXpStore lifetime = lifetimeStore(dir.resolve("ok-lifetime.yml"));
            CatchUpLedger ledger = ledgerStore(dir.resolve("ok-ledger.yml"));
            CatchUpBonus bonus = bonus(lifetime, ledger);
            UUID id = UUID.randomUUID();
            assertTrue(bonus.trySetProgress(id, 4000L));
            assertEquals(4000L, lifetime.get(id));
            assertEquals(4000L, ledger.get(id));
            LifetimeXpStore reloaded = lifetimeStore(dir.resolve("ok-lifetime.yml"));
            reloaded.load();
            assertEquals(4000L, reloaded.get(id));
        }

        // Lifetime save fails (blocker): both memories roll back, ledger disk unchanged.
        {
            LifetimeXpStore lifetime = lifetimeStore(blockedFile(dir, "bad-lifetime.yml"));
            // blockedFile() above created dir/blocker; the lifetime path lives under it.
            Path ledgerFile = dir.resolve("ledger-a.yml");
            CatchUpLedger ledger = ledgerStore(ledgerFile);
            CatchUpBonus bonus = bonus(lifetime, ledger);
            UUID id = UUID.randomUUID();
            lifetime.set(id, 10L);
            ledger.set(id, 20L);
            assertTrue(ledger.trySave());

            assertFalse(bonus.trySetProgress(id, 999L));
            assertEquals(10L, lifetime.get(id));
            assertEquals(20L, ledger.get(id));
            CatchUpLedger reloadedLedger = ledgerStore(ledgerFile);
            reloadedLedger.load();
            assertEquals(20L, reloadedLedger.get(id));

            UUID fresh = UUID.randomUUID();
            assertFalse(bonus.trySetProgress(fresh, 555L));
            assertFalse(lifetime.known(fresh), "rollback must restore the absent state");
            assertFalse(ledger.known(fresh), "rollback must restore the absent state");
        }

        // Ledger save fails (blocker): lifetime was already persisted, compensating save
        // must restore both its memory and its disk content.
        {
            Path lifetimeFile = dir.resolve("lifetime-b.yml");
            LifetimeXpStore lifetime = lifetimeStore(lifetimeFile);
            Path ledgerBlocker = dir.resolve("blocker2");
            Files.writeString(ledgerBlocker, "x");
            CatchUpLedger ledger = ledgerStore(ledgerBlocker.resolve("bad-ledger.yml"));
            CatchUpBonus bonus = bonus(lifetime, ledger);
            UUID id = UUID.randomUUID();
            lifetime.set(id, 10L);
            assertTrue(lifetime.trySave());
            ledger.set(id, 20L);

            assertFalse(bonus.trySetProgress(id, 999L));
            assertEquals(10L, lifetime.get(id));
            assertEquals(20L, ledger.get(id));
            LifetimeXpStore reloadedLifetime = lifetimeStore(lifetimeFile);
            reloadedLifetime.load();
            assertEquals(10L, reloadedLifetime.get(id), "disk must be compensated back to old");
        }

        // Degraded lifetime: nothing is mutated.
        {
            Path lifetimeFile = dir.resolve("corrupt-lifetime.yml");
            Files.writeString(lifetimeFile, "bad-key: 1\n");
            LifetimeXpStore lifetime = lifetimeStore(lifetimeFile);
            CatchUpLedger ledger = ledgerStore(dir.resolve("ledger-c.yml"));
            CatchUpBonus bonus = bonus(lifetime, ledger);
            UUID id = UUID.randomUUID();
            ledger.set(id, 7L);
            assertFalse(bonus.trySetProgress(id, 999L));
            assertEquals(7L, ledger.get(id));
            assertFalse(lifetime.known(id));
        }
    }

    // ------------------------------------------------------------------ attack tree gates

    @Test
    void attackTreeCorruptFileGetsPreservationCopyAndSaveIsSuppressed(@TempDir Path dir)
            throws Exception {
        Path file = dir.resolve("attack-tree.yml");
        String corrupt = "players: [not-a-map]\n";
        Files.writeString(file, corrupt);

        AttackTreeService tree =
                new AttackTreeService(file, logger());
        tree.load();
        assertFalse(tree.isLoadedSuccessfully());
        assertEquals(0L, tree.loadGeneration());
        assertEquals(corrupt, Files.readString(file));

        List<Path> copies = corruptCopies(dir, "attack-tree.yml");
        assertEquals(1, copies.size());
        assertArrayEquals(Files.readAllBytes(file), Files.readAllBytes(copies.get(0)));

        assertFalse(tree.save(), "degraded save must be suppressed");
        assertEquals(corrupt, Files.readString(file));
        assertFalse(Files.exists(dir.resolve("attack-tree.yml.tmp")));
        assertTrue(tmpFiles(dir).isEmpty());
    }

    @Test
    void attackTreeDirectoryIsRejected(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("attack-tree.yml");
        Files.createDirectory(file);
        AttackTreeService tree = new AttackTreeService(file, logger());
        tree.load();
        assertFalse(tree.isLoadedSuccessfully());
        assertEquals(0L, tree.loadGeneration());
        assertTrue(tree.isDegraded());
        assertFalse(tree.ensureHealthy());
        assertTrue(Files.isDirectory(file));
        assertTrue(corruptCopies(dir, "attack-tree.yml").isEmpty());
    }

    @Test
    void attackTreeTryUnlockRefusedWhenLifetimeStoreDegraded(@TempDir Path dir) throws Exception {
        Path lifetimeFile = dir.resolve("lifetime-xp.yml");
        Files.writeString(lifetimeFile, "not-a-uuid: 10\n");
        LifetimeXpStore lifetime = lifetimeStore(lifetimeFile);
        // Not loaded yet: the gate must trigger the lazy load and still refuse.
        SkillPointService sp = new SkillPointService(lifetime);
        assertFalse(sp.isBackingStoreDegraded(), "not attempted yet");

        AttackTreeService tree =
                new AttackTreeService(dir.resolve("attack-tree.yml"), logger());
        UUID id = UUID.randomUUID();
        String refusal = tree.tryUnlock(id, "ATK01", sp);
        assertEquals("生涯XPストア破損縮退中のため解放できません", refusal);
        assertTrue(tree.unlocked(id).isEmpty());
        assertTrue(lifetime.isDegraded());
        assertFalse(lifetime.isLoaded());

        // Already-attempted degradation takes the same gate.
        String refusal2 = tree.tryUnlock(id, "ATK01", sp);
        assertEquals("生涯XPストア破損縮退中のため解放できません", refusal2);
        assertTrue(tree.unlocked(id).isEmpty());

        // Positive control: a healthy lifetime store lets the unlock through.
        LifetimeXpStore healthyXp = lifetimeStore(dir.resolve("healthy-lifetime.yml"));
        UUID rich = UUID.randomUUID();
        healthyXp.add(rich, 100_000L);
        SkillPointService healthySp = new SkillPointService(healthyXp);
        AttackTreeService healthyTree =
                new AttackTreeService(dir.resolve("healthy-attack-tree.yml"), logger());
        assertTrue(
                healthyTree.tryUnlock(rich, "ATK01", healthySp).startsWith("OK"));
        assertTrue(healthyTree.unlocked(rich).contains("ATK01"));
    }

    // ------------------------------------------------------------------ OP panel fail-closed

    @Test
    void opPanelHealthyGrantAndSetReturnOk(@TempDir Path dir) {
        LifetimeXpStore lifetime = lifetimeStore(dir.resolve("lifetime-xp.yml"));
        CatchUpLedger ledger = ledgerStore(dir.resolve("catch-up.yml"));
        OpFixture fixture = opFixture(dir, lifetime, ledger);
        assertTrue(fixture.catchUp().isHealthy());
        opSelectHanako(fixture);

        HubPanelView reqGrant = opAct(fixture, "req_xp_grant", "1000");
        assertEquals(HubPanelView.TONE_WARN, reqGrant.noticeTone());
        assertTrue(
                reqGrant.actions().stream().anyMatch(a -> "confirm_xp_grant".equals(a.id())));
        HubPanelView confirmGrant = opAct(fixture, "confirm_xp_grant", "999999");
        assertEquals(HubPanelView.TONE_OK, confirmGrant.noticeTone());
        assertTrue(confirmGrant.notice().contains("付与しました"));
        assertTrue(confirmGrant.notice().contains("合計 1000 XP"));
        assertEquals(1000L, lifetime.get(fixture.targetId()));

        HubPanelView reqSet = opAct(fixture, "req_xp_set", "2500");
        assertEquals(HubPanelView.TONE_WARN, reqSet.noticeTone());
        assertTrue(reqSet.actions().stream().anyMatch(a -> "confirm_xp_set".equals(a.id())));
        HubPanelView confirmSet = opAct(fixture, "confirm_xp_set", "0");
        assertEquals(HubPanelView.TONE_OK, confirmSet.noticeTone());
        assertTrue(confirmSet.notice().contains("設定しました"));
        assertTrue(confirmSet.notice().contains("2500 XP"));
        assertEquals(2500L, lifetime.get(fixture.targetId()));
        assertEquals(2500L, ledger.get(fixture.targetId()));
    }

    @Test
    void opPanelReqBlockedWhenLifetimeDegraded(@TempDir Path dir) throws Exception {
        Path lifetimeFile = dir.resolve("lifetime-xp.yml");
        Files.writeString(lifetimeFile, "not-a-uuid: 10\n");
        LifetimeXpStore lifetime = lifetimeStore(lifetimeFile);
        CatchUpLedger ledger = ledgerStore(dir.resolve("catch-up.yml"));
        OpFixture fixture = opFixture(dir, lifetime, ledger);
        opSelectHanako(fixture);

        HubPanelView reqGrant = opAct(fixture, "req_xp_grant", "1000");
        assertEquals(HubPanelView.TONE_DANGER, reqGrant.noticeTone());
        assertEquals("現在RPGデータの保護モード中のため生涯XPを付与できません", reqGrant.notice());
        assertFalse(reqGrant.notice().contains("付与しました"));
        assertFalse(
                reqGrant.actions().stream().anyMatch(a -> "confirm_xp_grant".equals(a.id())),
                "degraded req must not enter the confirm-pending state");

        HubPanelView reqSet = opAct(fixture, "req_xp_set", "2500");
        assertEquals(HubPanelView.TONE_DANGER, reqSet.noticeTone());
        assertEquals("現在RPGデータの保護モード中のため生涯XPを設定できません", reqSet.notice());
        assertFalse(reqSet.notice().contains("設定しました"));
        assertFalse(reqSet.actions().stream().anyMatch(a -> "confirm_xp_set".equals(a.id())));
        assertFalse(lifetime.isLoadedSuccessfully());
    }

    @Test
    void opPanelReqSetBlockedWhenLedgerDegraded(@TempDir Path dir) throws Exception {
        LifetimeXpStore lifetime = lifetimeStore(dir.resolve("lifetime-xp.yml"));
        Path ledgerFile = dir.resolve("catch-up.yml");
        Files.writeString(ledgerFile, "not-a-uuid: 10\n");
        CatchUpLedger ledger = ledgerStore(ledgerFile);
        OpFixture fixture = opFixture(dir, lifetime, ledger);
        assertFalse(fixture.catchUp().isHealthy(), "ledger degradation must fail isHealthy()");
        lifetime.set(fixture.targetId(), 500L);
        opSelectHanako(fixture);

        HubPanelView reqSet = opAct(fixture, "req_xp_set", "2500");
        assertEquals(HubPanelView.TONE_DANGER, reqSet.noticeTone());
        assertEquals("現在RPGデータの保護モード中のため生涯XPを設定できません", reqSet.notice());
        assertFalse(reqSet.notice().contains("設定しました"));
        assertFalse(reqSet.actions().stream().anyMatch(a -> "confirm_xp_set".equals(a.id())));
        assertEquals(
                500L, lifetime.get(fixture.targetId()), "blocked set must not mutate lifetime");

        // Grant depends only on the lifetime store, so it still reaches the confirm step.
        HubPanelView reqGrant = opAct(fixture, "req_xp_grant", "1000");
        assertEquals(HubPanelView.TONE_WARN, reqGrant.noticeTone());
        assertTrue(
                reqGrant.actions().stream().anyMatch(a -> "confirm_xp_grant".equals(a.id())));
        assertEquals(500L, lifetime.get(fixture.targetId()), "req alone must not mutate XP");
    }

    @Test
    void opPanelConfirmSaveFailureReturnsDanger(@TempDir Path dir) throws Exception {
        // confirm_xp_grant: lifetime save fails (parent is a regular file).
        {
            Path sub = dir.resolve("grant-fail");
            Files.createDirectories(sub);
            Path blocker = sub.resolve("blocker");
            Files.writeString(blocker, "x");
            LifetimeXpStore lifetime = lifetimeStore(blocker.resolve("lifetime-xp.yml"));
            CatchUpLedger ledger = ledgerStore(sub.resolve("catch-up.yml"));
            OpFixture fixture = opFixture(sub, lifetime, ledger);
            opSelectHanako(fixture);
            HubPanelView req = opAct(fixture, "req_xp_grant", "1000");
            assertEquals(HubPanelView.TONE_WARN, req.noticeTone());
            assertTrue(req.actions().stream().anyMatch(a -> "confirm_xp_grant".equals(a.id())));

            HubPanelView confirm = opAct(fixture, "confirm_xp_grant");
            assertEquals(HubPanelView.TONE_DANGER, confirm.noticeTone());
            assertEquals(
                    "RPGデータの保存に失敗したため生涯XPの付与を中止しました（保護モードまたは書込エラー）",
                    confirm.notice());
            assertFalse(confirm.notice().contains("付与しました"));
            assertFalse(lifetime.known(fixture.targetId()), "failed grant must roll back");
        }

        // confirm_xp_set: ledger save fails; lifetime compensating save restores old value.
        {
            Path sub = dir.resolve("set-fail");
            Files.createDirectories(sub);
            Path lifetimeFile = sub.resolve("lifetime-xp.yml");
            LifetimeXpStore lifetime = lifetimeStore(lifetimeFile);
            Path blocker = sub.resolve("blocker");
            Files.writeString(blocker, "x");
            CatchUpLedger ledger = ledgerStore(blocker.resolve("catch-up.yml"));
            OpFixture fixture = opFixture(sub, lifetime, ledger);
            lifetime.set(fixture.targetId(), 500L);
            assertTrue(lifetime.trySave());
            opSelectHanako(fixture);
            HubPanelView req = opAct(fixture, "req_xp_set", "2500");
            assertEquals(HubPanelView.TONE_WARN, req.noticeTone());
            assertTrue(req.actions().stream().anyMatch(a -> "confirm_xp_set".equals(a.id())));

            HubPanelView confirm = opAct(fixture, "confirm_xp_set");
            assertEquals(HubPanelView.TONE_DANGER, confirm.noticeTone());
            assertEquals(
                    "RPGデータの保存に失敗したため生涯XPの設定を中止しました（保護モードまたは書込エラー）",
                    confirm.notice());
            assertFalse(confirm.notice().contains("設定しました"));
            assertEquals(500L, lifetime.get(fixture.targetId()));
            assertFalse(
                    ledger.known(fixture.targetId()), "failed set must roll back ledger memory");
            LifetimeXpStore reloaded = lifetimeStore(lifetimeFile);
            reloaded.load();
            assertEquals(500L, reloaded.get(fixture.targetId()), "disk must be compensated to old");
        }
    }

    // ------------------------------------------------------------------ compensating failure

    @Test
    void catchUpBonusCompensatingSaveFailureMarksLifetimeDegraded(@TempDir Path dir)
            throws Exception {
        Path lifeDir = dir.resolve("life");
        Files.createDirectories(lifeDir);
        Path lifetimeFile = lifeDir.resolve("lifetime-xp.yml");
        LifetimeXpStore lifetime = lifetimeStore(lifetimeFile);
        UUID id = UUID.randomUUID();
        lifetime.set(id, 10L);
        assertTrue(lifetime.trySave());

        // Ledger is healthy-absent under a regular-file blocker, so its save fails only after
        // serializing its (deliberately large) map. That serialization widens the window
        // between the first lifetime save and the compensating save, letting the watcher
        // deterministically block the lifetime parent path before compensation runs.
        Path blocker = dir.resolve("ledger-blocker");
        Files.writeString(blocker, "x");
        CatchUpLedger ledger = ledgerStore(blocker.resolve("catch-up.yml"));
        for (int i = 0; i < 60_000; i++) {
            ledger.set(UUID.randomUUID(), 1L);
        }
        ledger.set(id, 20L);
        CatchUpBonus bonus = bonus(lifetime, ledger);
        assertTrue(bonus.isHealthy());

        AtomicBoolean sabotaged = new AtomicBoolean(false);
        AtomicBoolean stop = new AtomicBoolean(false);
        Thread watcher =
                new Thread(
                        () -> {
                            while (!stop.get()) {
                                try {
                                    if (Files.isRegularFile(lifetimeFile)
                                            && Files.readString(lifetimeFile)
                                                    .contains("999999")) {
                                        Files.delete(lifetimeFile);
                                        Files.delete(lifeDir);
                                        Files.writeString(lifeDir, "blocked");
                                        sabotaged.set(true);
                                        return;
                                    }
                                } catch (IOException | RuntimeException ignored) {
                                    // File is being atomically replaced; keep watching.
                                }
                                try {
                                    Thread.sleep(1L);
                                } catch (InterruptedException interrupted) {
                                    Thread.currentThread().interrupt();
                                    return;
                                }
                            }
                        });
        watcher.setDaemon(true);
        watcher.start();

        boolean result;
        try {
            result = bonus.trySetProgress(id, 999_999L);
        } finally {
            stop.set(true);
            watcher.join(10_000L);
        }

        assertFalse(result);
        assertTrue(sabotaged.get(), "watcher must block the lifetime parent before compensation");
        assertFalse(
                lifetime.isLoadedSuccessfully(),
                "compensating save failure must fail-close lifetime into protection mode");
        assertEquals(0L, lifetime.loadGeneration());
        assertEquals(10L, lifetime.get(id), "in-memory rollback must still apply");
        assertFalse(lifetime.tryAddAndSave(id, 1L), "protection mode must reject later writes");
        assertFalse(lifetime.isLoadedSuccessfully());
        assertFalse(bonus.isHealthy());
    }

    // ------------------------------------------------------------------ attack tree matrix

    @Test
    void attackTreeEmptyCanonicalFormRoundTrips(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("attack-tree.yml");
        AttackTreeService tree = new AttackTreeService(file, logger());
        assertTrue(tree.ensureHealthy(), "absent file loads as healthy empty");
        assertTrue(tree.save());
        assertEquals("players: {}\n", Files.readString(file));

        AttackTreeService reloaded = new AttackTreeService(file, logger());
        reloaded.load();
        assertTrue(reloaded.isLoadedSuccessfully());
        assertEquals(1L, reloaded.loadGeneration());
        assertTrue(reloaded.unlocked(UUID.randomUUID()).isEmpty());

        UUID id = UUID.randomUUID();
        Path validFile = dir.resolve("valid-attack-tree.yml");
        Files.writeString(validFile, "players:\n  " + id + ":\n  - ATK01\n");
        AttackTreeService valid = new AttackTreeService(validFile, logger());
        valid.load();
        assertTrue(valid.isLoadedSuccessfully(), "valid non-empty form must load");
        assertTrue(valid.unlocked(id).contains("ATK01"));
    }

    @Test
    void attackTreeRejectsInvalidMatrix(@TempDir Path dir) throws Exception {
        String upper = LETTER_UUID.toUpperCase(Locale.ROOT);
        List<String> cases =
                List.of(
                        "",
                        "  \n",
                        "{}\n",
                        "unknown: {}\n",
                        "players:\n  " + LETTER_UUID + ": ATK01\n",
                        "players:\n  " + LETTER_UUID + ":\n  - ATK99\n",
                        "players:\n  "
                                + LETTER_UUID
                                + ":\n  - ATK01\n  "
                                + upper
                                + ":\n  - ATK02\n");
        for (int i = 0; i < cases.size(); i++) {
            Path caseDir = dir.resolve("case-" + i);
            Files.createDirectories(caseDir);
            Path file = caseDir.resolve("attack-tree.yml");
            Files.writeString(file, cases.get(i));
            AttackTreeService tree = new AttackTreeService(file, logger());
            tree.load();
            assertFalse(tree.isLoadedSuccessfully(), "case " + i + " must be rejected");
            assertEquals(0L, tree.loadGeneration(), "case " + i);
            assertTrue(tree.isDegraded(), "case " + i);
            assertEquals(cases.get(i), Files.readString(file), "case " + i + " original untouched");
            assertFalse(tree.save(), "case " + i + " degraded save must be suppressed");
            assertEquals(cases.get(i), Files.readString(file), "case " + i + " still untouched");
        }
    }

    // ------------------------------------------------------------------ epoch collision / symlink

    @Test
    void corruptCopyEpochCollisionUsesSequentialSuffixes(@TempDir Path dir) throws Exception {
        long ts = 1_700_000_000_000L;

        {
            Path sub = dir.resolve("lifetime");
            Files.createDirectories(sub);
            Path file = sub.resolve("lifetime-xp.yml");
            String corrupt = "bad: 1\n";
            Files.writeString(file, corrupt);
            Path base = sub.resolve("lifetime-xp.yml.corrupt-" + ts);
            Path one = sub.resolve("lifetime-xp.yml.corrupt-" + ts + "-1");
            Files.writeString(base, "pre-base");
            Files.writeString(one, "pre-1");
            lifetimeStore(file).preserveCorruptCopy(ts);
            assertEquals("pre-base", Files.readString(base));
            assertEquals("pre-1", Files.readString(one));
            assertEquals(
                    corrupt,
                    Files.readString(sub.resolve("lifetime-xp.yml.corrupt-" + ts + "-2")));
            assertEquals(corrupt, Files.readString(file));
        }

        {
            Path sub = dir.resolve("ledger");
            Files.createDirectories(sub);
            Path file = sub.resolve("catch-up.yml");
            String corrupt = "bad: 1\n";
            Files.writeString(file, corrupt);
            Path base = sub.resolve("catch-up.yml.corrupt-" + ts);
            Path one = sub.resolve("catch-up.yml.corrupt-" + ts + "-1");
            Files.writeString(base, "pre-base");
            Files.writeString(one, "pre-1");
            invokeLedgerPreserve(ledgerStore(file), ts);
            assertEquals("pre-base", Files.readString(base));
            assertEquals("pre-1", Files.readString(one));
            assertEquals(
                    corrupt, Files.readString(sub.resolve("catch-up.yml.corrupt-" + ts + "-2")));
            assertEquals(corrupt, Files.readString(file));
        }

        {
            Path sub = dir.resolve("attack");
            Files.createDirectories(sub);
            Path file = sub.resolve("attack-tree.yml");
            String corrupt = "bad: [1\n";
            Files.writeString(file, corrupt);
            Path base = sub.resolve("attack-tree.yml.corrupt-" + ts);
            Path one = sub.resolve("attack-tree.yml.corrupt-" + ts + "-1");
            Files.writeString(base, "pre-base");
            Files.writeString(one, "pre-1");
            new AttackTreeService(file, logger()).preserveCorruptCopy(ts);
            assertEquals("pre-base", Files.readString(base));
            assertEquals("pre-1", Files.readString(one));
            assertEquals(
                    corrupt,
                    Files.readString(sub.resolve("attack-tree.yml.corrupt-" + ts + "-2")));
            assertEquals(corrupt, Files.readString(file));
        }
    }

    @Test
    void symbolicLinkPathsAreRejectedByAllStores(@TempDir Path dir) throws Exception {
        // LifetimeXpStore: deterministic path-kind assertions always run; the real-filesystem
        // symlink check additionally runs only when this host permits symlink creation.
        {
            Path sub = dir.resolve("lifetime");
            Files.createDirectories(sub);
            Path absent = sub.resolve("absent.yml");
            Path regular = sub.resolve("lifetime-xp.yml");
            Files.writeString(regular, "{}\n");
            Path directory = sub.resolve("directory.yml");
            Files.createDirectory(directory);
            assertTrue(LifetimeXpStore.isAbsentNoFollow(absent));
            assertFalse(LifetimeXpStore.isRegularFileNoFollow(absent));
            assertFalse(LifetimeXpStore.isAbsentNoFollow(regular));
            assertTrue(LifetimeXpStore.isRegularFileNoFollow(regular));
            assertFalse(LifetimeXpStore.isAbsentNoFollow(directory));
            assertFalse(LifetimeXpStore.isRegularFileNoFollow(directory));

            Path link = sub.resolve("link.yml");
            if (tryCreateSymbolicLink(link, regular)) {
                assertTrue(Files.isSymbolicLink(link));
                assertFalse(LifetimeXpStore.isAbsentNoFollow(link));
                assertFalse(LifetimeXpStore.isRegularFileNoFollow(link));
                LifetimeXpStore store = lifetimeStore(link);
                store.load();
                assertFalse(store.isLoadedSuccessfully(), "symlink must be rejected");
                assertTrue(store.isDegraded());
                assertFalse(store.trySave());
                assertEquals("{}\n", Files.readString(regular), "symlink target must be untouched");
            }
        }

        {
            Path sub = dir.resolve("ledger");
            Files.createDirectories(sub);
            Path absent = sub.resolve("absent.yml");
            Path regular = sub.resolve("catch-up.yml");
            Files.writeString(regular, "{}\n");
            Path directory = sub.resolve("directory.yml");
            Files.createDirectory(directory);
            assertTrue(ledgerPathKind("isAbsentNoFollow", absent));
            assertFalse(ledgerPathKind("isRegularFileNoFollow", absent));
            assertFalse(ledgerPathKind("isAbsentNoFollow", regular));
            assertTrue(ledgerPathKind("isRegularFileNoFollow", regular));
            assertFalse(ledgerPathKind("isAbsentNoFollow", directory));
            assertFalse(ledgerPathKind("isRegularFileNoFollow", directory));

            Path link = sub.resolve("link.yml");
            if (tryCreateSymbolicLink(link, regular)) {
                assertTrue(Files.isSymbolicLink(link));
                assertFalse(ledgerPathKind("isAbsentNoFollow", link));
                assertFalse(ledgerPathKind("isRegularFileNoFollow", link));
                CatchUpLedger store = ledgerStore(link);
                store.load();
                assertFalse(store.isLoadedSuccessfully(), "symlink must be rejected");
                assertTrue(store.isDegraded());
                assertFalse(store.trySave());
                assertEquals("{}\n", Files.readString(regular), "symlink target must be untouched");
            }
        }

        {
            Path sub = dir.resolve("attack");
            Files.createDirectories(sub);
            Path absent = sub.resolve("absent.yml");
            Path regular = sub.resolve("attack-tree.yml");
            Files.writeString(regular, "players: {}\n");
            Path directory = sub.resolve("directory.yml");
            Files.createDirectory(directory);
            assertTrue(AttackTreeService.isAbsentNoFollow(absent));
            assertFalse(AttackTreeService.isRegularFileNoFollow(absent));
            assertFalse(AttackTreeService.isAbsentNoFollow(regular));
            assertTrue(AttackTreeService.isRegularFileNoFollow(regular));
            assertFalse(AttackTreeService.isAbsentNoFollow(directory));
            assertFalse(AttackTreeService.isRegularFileNoFollow(directory));

            Path link = sub.resolve("link.yml");
            if (tryCreateSymbolicLink(link, regular)) {
                assertTrue(Files.isSymbolicLink(link));
                assertFalse(AttackTreeService.isAbsentNoFollow(link));
                assertFalse(AttackTreeService.isRegularFileNoFollow(link));
                AttackTreeService store = new AttackTreeService(link, logger());
                store.load();
                assertFalse(store.isLoadedSuccessfully(), "symlink must be rejected");
                assertTrue(store.isDegraded());
                assertFalse(store.save());
                assertEquals(
                        "players: {}\n",
                        Files.readString(regular),
                        "symlink target must be untouched");
            }
        }
    }

    @Test
    void markDegradedSuppressesWrites(@TempDir Path dir) throws Exception {
        LifetimeXpStore lifetime = lifetimeStore(dir.resolve("lifetime-xp.yml"));
        assertTrue(lifetime.ensureHealthy());
        lifetime.markDegraded("test");
        assertFalse(lifetime.isLoadedSuccessfully());
        assertEquals(0L, lifetime.loadGeneration());
        UUID id = UUID.randomUUID();
        assertFalse(lifetime.tryAddAndSave(id, 1L));
        assertFalse(lifetime.trySave());

        CatchUpLedger ledger = ledgerStore(dir.resolve("catch-up.yml"));
        assertTrue(ledger.ensureHealthy());
        ledger.markDegraded("test");
        assertFalse(ledger.isLoadedSuccessfully());
        assertEquals(0L, ledger.loadGeneration());
        assertFalse(ledger.trySetAndSave(id, 1L));
        assertFalse(ledger.trySave());

        AttackTreeService tree = new AttackTreeService(dir.resolve("attack-tree.yml"), logger());
        assertTrue(tree.ensureHealthy());
        tree.markDegraded("test");
        assertFalse(tree.isLoadedSuccessfully());
        assertEquals(0L, tree.loadGeneration());
        assertFalse(tree.save());
    }
}
