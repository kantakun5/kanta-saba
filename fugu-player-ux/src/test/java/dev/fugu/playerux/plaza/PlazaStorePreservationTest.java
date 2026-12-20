package dev.fugu.playerux.plaza;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.playerux.plaza.PlazaStore.KitClaimRecord;
import dev.fugu.playerux.plaza.PlazaStore.KitClaimState;
import dev.fugu.playerux.plaza.PlazaStore.ReturnPos;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-304 Lane C1: PlazaStore original preservation, kit state machine and practice reserve. */
class PlazaStorePreservationTest {

    @BeforeAll
    static void silenceLogger() {
        Logger.getLogger(PlazaStore.class.getName()).setUseParentHandlers(false);
    }

    private static PlazaStore store(Path dir) {
        return new PlazaStore(dir.resolve("plaza.yml"));
    }

    private static byte[] write(Path file, String content) throws Exception {
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return Files.readAllBytes(file);
    }

    private static void assertPreserved(Path dir, Path file, byte[] before) throws Exception {
        assertArrayEquals(before, Files.readAllBytes(file), "plaza.yml original must be unchanged");
        assertTrue(Files.exists(dir.resolve("plaza.yml.halted")),
                "expected plaza.yml.halted latch");
        boolean foundCopy = false;
        try (var stream = Files.list(dir)) {
            for (Path candidate : stream.toList()) {
                if (candidate.getFileName().toString().startsWith("plaza.yml.corrupt-")
                        && java.util.Arrays.equals(before, Files.readAllBytes(candidate))) {
                    foundCopy = true;
                    break;
                }
            }
        }
        assertTrue(foundCopy, "expected a preserved plaza.yml.corrupt-*.bak copy");
    }

    private static long countCorruptBackups(Path dir) throws Exception {
        try (var stream = Files.list(dir)) {
            return stream.filter(candidate -> {
                String name = candidate.getFileName().toString();
                return name.startsWith("plaza.yml.corrupt-") && name.endsWith(".bak");
            }).count();
        }
    }

    private static ReturnPos sampleReturnPos(String opId) {
        return new ReturnPos(UUID.randomUUID(), "world", 1.5, 64.0, -2.5,
                90.0f, -10.0f, opId, 1, 123456L);
    }

    @Test
    void normalRoundTripAcrossRestart(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("plaza.yml");
        UUID player = UUID.randomUUID();
        PlazaStore store = store(dir);
        assertTrue(store.isHealthy());
        assertTrue(store.beginKitClaimPending(player, "op-1", 1).join());
        assertTrue(store.completeKitClaimed(player, "op-1", 1).join());
        ReturnPos pos = sampleReturnPos("op-ret");
        assertTrue(store.saveReturnPos(player, pos).join());
        assertEquals(1, store.reservePracticeAttempt(player, "op-pr", 1, 3).join());
        store.closeIntakeAndShutdown(5000L);

        PlazaStore reloaded = store(dir);
        assertTrue(reloaded.isHealthy());
        KitClaimRecord kit = reloaded.kitRecord(player);
        assertEquals(KitClaimState.CLAIMED, kit.state());
        assertEquals("op-1", kit.opId());
        assertEquals(1, kit.generation());
        assertEquals(pos, reloaded.returnPos(player).orElseThrow());
        assertEquals(1, reloaded.practiceAttemptsUsed(player));
        reloaded.closeIntakeAndShutdown(5000L);
        assertTrue(Files.exists(file));
    }

    @Test
    void oneInvalidRowPreservesOriginalAndHaltsAcrossRestart(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("plaza.yml");
        UUID good = UUID.randomUUID();
        UUID bad = UUID.randomUUID();
        String content =
                "schema-version: 1\nconfig-generation: 1\nwrite-seq: 7\nplayers:\n"
                        + "  " + good + ":\n"
                        + "    kit-state: NONE\n    kit-op-id: ''\n"
                        + "    practice-used: 1\n"
                        + "  " + bad + ":\n"
                        + "    kit-state: NONE\n    kit-op-id: ''\n"
                        + "    practice-used: 9\n";
        byte[] before = write(file, content);

        PlazaStore store = store(dir);
        assertFalse(store.isHealthy());
        assertFalse(store.canStartKitClaim(good));
        assertFalse(store.beginKitClaimPending(good, "op-x", 1).join());
        assertEquals(-1, store.reservePracticeAttempt(good, "op-x", 1, 3).join());
        assertPreserved(dir, file, before);
        store.closeIntakeAndShutdown(5000L);

        PlazaStore restarted = store(dir);
        restarted.load();
        assertFalse(restarted.isHealthy(), "halt must survive a second load/restart");
        assertEquals(KitClaimState.NONE, restarted.kitRecord(good).state());
        assertFalse(restarted.canStartKitClaim(good));
        assertPreserved(dir, file, before);
        restarted.closeIntakeAndShutdown(5000L);
    }

    @Test
    void invalidPlayerUuidAndNonFiniteReturnPosAreCorrupt(@TempDir Path dir) throws Exception {
        Path uuidDir = dir.resolve("uuid");
        Files.createDirectories(uuidDir);
        byte[] uuidBefore = write(uuidDir.resolve("plaza.yml"),
                "schema-version: 1\nconfig-generation: 1\nwrite-seq: 1\nplayers:\n"
                        + "  not-a-uuid:\n    kit-state: NONE\n");
        PlazaStore uuidStore = store(uuidDir);
        assertFalse(uuidStore.isHealthy());
        assertPreserved(uuidDir, uuidDir.resolve("plaza.yml"), uuidBefore);
        uuidStore.closeIntakeAndShutdown(5000L);

        Path nanDir = dir.resolve("nan");
        Files.createDirectories(nanDir);
        UUID player = UUID.randomUUID();
        UUID worldUid = UUID.randomUUID();
        byte[] nanBefore = write(nanDir.resolve("plaza.yml"),
                "schema-version: 1\nconfig-generation: 1\nwrite-seq: 1\nplayers:\n"
                        + "  " + player + ":\n"
                        + "    kit-state: NONE\n"
                        + "    return-pos:\n"
                        + "      world-uid: " + worldUid + "\n"
                        + "      world-name: world\n"
                        + "      x: .nan\n      y: 64.0\n      z: 0.0\n"
                        + "      yaw: 0.0\n      pitch: 0.0\n"
                        + "      op-id: op-1\n      generation: 1\n      saved-at: 1000\n");
        PlazaStore nanStore = store(nanDir);
        assertFalse(nanStore.isHealthy());
        assertPreserved(nanDir, nanDir.resolve("plaza.yml"), nanBefore);
        nanStore.closeIntakeAndShutdown(5000L);
    }

    @Test
    void kitStateMachineNonePendingClaimedAndCertainUndeliveredCycle(@TempDir Path dir) {
        UUID player = UUID.randomUUID();
        PlazaStore store = store(dir);
        assertEquals(KitClaimState.NONE, store.kitRecord(player).state());
        assertTrue(store.canStartKitClaim(player));

        assertTrue(store.beginKitClaimPending(player, "op-1", 1).join());
        assertEquals(KitClaimState.PENDING, store.kitRecord(player).state());
        assertFalse(store.canStartKitClaim(player));
        assertFalse(store.beginKitClaimPending(player, "op-2", 1).join(),
                "PENDING must not restart");
        assertFalse(store.completeKitClaimed(player, "op-wrong", 1).join());
        assertEquals(KitClaimState.PENDING, store.kitRecord(player).state());

        assertTrue(store.abortKitCertainlyUndelivered(player, "op-1", 1).join());
        assertEquals(KitClaimState.CERTAIN_UNDELIVERED, store.kitRecord(player).state());
        assertTrue(store.canStartKitClaim(player));

        assertTrue(store.beginKitClaimPending(player, "op-2", 1).join());
        assertTrue(store.completeKitClaimed(player, "op-2", 1).join());
        assertEquals(KitClaimState.CLAIMED, store.kitRecord(player).state());
        assertFalse(store.canStartKitClaim(player));
        assertFalse(store.beginKitClaimPending(player, "op-3", 1).join());
        store.closeIntakeAndShutdown(5000L);
    }

    @Test
    void pendingAndUnknownHaltedAreNeverRedeliveredAfterRestart(@TempDir Path dir) {
        UUID pendingPlayer = UUID.randomUUID();
        PlazaStore store = store(dir);
        assertTrue(store.beginKitClaimPending(pendingPlayer, "op-p", 1).join());
        store.closeIntakeAndShutdown(5000L);

        PlazaStore reloaded = store(dir);
        assertEquals(KitClaimState.PENDING, reloaded.kitRecord(pendingPlayer).state());
        assertFalse(reloaded.canStartKitClaim(pendingPlayer));
        assertFalse(reloaded.beginKitClaimPending(pendingPlayer, "op-p2", 1).join());

        UUID unknownPlayer = UUID.randomUUID();
        assertTrue(reloaded.beginKitClaimPending(unknownPlayer, "op-u", 1).join());
        assertTrue(reloaded.markKitUnknownHalted(unknownPlayer, "op-u", 1).join());
        assertEquals(KitClaimState.UNKNOWN_HALTED, reloaded.kitRecord(unknownPlayer).state());
        assertFalse(reloaded.canStartKitClaim(unknownPlayer));
        reloaded.closeIntakeAndShutdown(5000L);

        PlazaStore restarted = store(dir);
        assertEquals(KitClaimState.UNKNOWN_HALTED, restarted.kitRecord(unknownPlayer).state());
        assertFalse(restarted.beginKitClaimPending(unknownPlayer, "op-u2", 1).join());
        assertEquals(KitClaimState.PENDING, restarted.kitRecord(pendingPlayer).state());
        restarted.closeIntakeAndShutdown(5000L);
    }

    @Test
    void practiceReserveCountsOneToThreeAndRefusesFourth(@TempDir Path dir) {
        UUID player = UUID.randomUUID();
        PlazaStore store = store(dir);
        assertEquals(0, store.practiceAttemptsUsed(player));
        assertEquals(1, store.reservePracticeAttempt(player, "pr-1", 1, 3).join());
        assertEquals(2, store.reservePracticeAttempt(player, "pr-2", 1, 3).join());
        assertEquals(3, store.reservePracticeAttempt(player, "pr-3", 1, 3).join());
        assertEquals(-1, store.reservePracticeAttempt(player, "pr-4", 1, 3).join());
        assertEquals(3, store.practiceAttemptsUsed(player));
        store.closeIntakeAndShutdown(5000L);

        PlazaStore reloaded = store(dir);
        assertEquals(3, reloaded.practiceAttemptsUsed(player));
        assertEquals(-1, reloaded.reservePracticeAttempt(player, "pr-5", 1, 3).join());
        reloaded.closeIntakeAndShutdown(5000L);
    }

    @Test
    void returnPosSaveWrongOpClearAndIdempotentClear(@TempDir Path dir) {
        UUID player = UUID.randomUUID();
        PlazaStore store = store(dir);
        assertTrue(store.returnPos(player).isEmpty());
        ReturnPos pos = sampleReturnPos("ret-op");
        assertTrue(store.saveReturnPos(player, pos).join());
        assertEquals(pos, store.returnPos(player).orElseThrow());

        assertFalse(store.clearReturnPos(player, "other-op").join());
        assertEquals(pos, store.returnPos(player).orElseThrow());

        assertTrue(store.clearReturnPos(player, "ret-op").join());
        assertTrue(store.returnPos(player).isEmpty());
        assertTrue(store.clearReturnPos(player, "ret-op").join(),
                "clearing an absent return pos is idempotent");
        store.closeIntakeAndShutdown(5000L);

        PlazaStore reloaded = store(dir);
        assertTrue(reloaded.returnPos(player).isEmpty());
        reloaded.closeIntakeAndShutdown(5000L);
    }

    @Test
    void invalidReturnPosSaveIsRefusedWithoutHalting(@TempDir Path dir) {
        UUID player = UUID.randomUUID();
        PlazaStore store = store(dir);
        ReturnPos nan = new ReturnPos(UUID.randomUUID(), "world",
                Double.NaN, 64.0, 0.0, 0.0f, 0.0f, "op", 1, 1000L);
        assertFalse(store.saveReturnPos(player, nan).join());
        assertTrue(store.isHealthy());
        assertTrue(store.returnPos(player).isEmpty());
        store.closeIntakeAndShutdown(5000L);
    }

    @Test
    void closeIntakeRefusesAllNewMutations(@TempDir Path dir) throws Exception {
        UUID player = UUID.randomUUID();
        PlazaStore store = store(dir);
        assertTrue(store.beginKitClaimPending(player, "op-1", 1).join());
        store.closeIntakeAndShutdown(5000L);
        assertTrue(store.isHealthy(), "graceful intake close is not a health failure");

        Path file = dir.resolve("plaza.yml");
        byte[] before = Files.readAllBytes(file);
        assertFalse(store.beginKitClaimPending(player, "op-2", 1).join());
        assertFalse(store.completeKitClaimed(player, "op-1", 1).join());
        assertEquals(-1, store.reservePracticeAttempt(player, "pr-1", 1, 3).join());
        assertFalse(store.saveReturnPos(player, sampleReturnPos("ret")).join());
        assertFalse(store.clearReturnPos(player, "ret").join());
        assertArrayEquals(before, Files.readAllBytes(file));
        store.closeIntakeAndShutdown(5000L);
    }

    @Test
    void runtimeWriteFailureFiresUnhealthyCallbackOnce(@TempDir Path dir) throws Exception {
        PlazaStore store = store(dir);
        AtomicInteger calls = new AtomicInteger();
        store.setOnUnhealthyCallback(() -> {
            calls.incrementAndGet();
            throw new IllegalStateException("callback failure must be swallowed");
        });
        assertTrue(store.beginKitClaimPending(UUID.randomUUID(), "op-ok", 1).join());
        assertEquals(0, calls.get());

        // plaza.yml をディレクトリに置き換えて実行中の書込失敗を起こす。
        Path file = dir.resolve("plaza.yml");
        Files.delete(file);
        Files.createDirectory(file);
        assertFalse(store.beginKitClaimPending(UUID.randomUUID(), "op-fail", 1).join());
        assertFalse(store.isHealthy());
        assertEquals(1, calls.get(), "unhealthy callback must fire exactly once");

        assertFalse(store.beginKitClaimPending(UUID.randomUUID(), "op-again", 1).join());
        assertEquals(1, calls.get(), "unhealthy callback must not fire twice");
        store.closeIntakeAndShutdown(5000L);
    }

    @Test
    void haltedExistingDoesNotProliferateCorruptBackupsOnReload(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("plaza.yml");
        UUID player = UUID.randomUUID();
        byte[] before = write(file,
                "schema-version: 1\nconfig-generation: 1\nwrite-seq: 1\nplayers:\n"
                        + "  " + player + ":\n"
                        + "    kit-state: NONE\n    kit-op-id: ''\n"
                        + "    practice-used: 9\n");

        PlazaStore first = store(dir);
        assertFalse(first.isHealthy());
        assertPreserved(dir, file, before);
        long backupsAfterFirstLoad = countCorruptBackups(dir);
        assertEquals(1L, backupsAfterFirstLoad);
        first.closeIntakeAndShutdown(5000L);

        PlazaStore restarted = store(dir);
        restarted.load();
        restarted.load();
        assertFalse(restarted.isHealthy(), "halt must survive reload");
        assertEquals(backupsAfterFirstLoad, countCorruptBackups(dir),
                ".halted 既存時は .corrupt-*.bak を増やさない");
        assertPreserved(dir, file, before);
        restarted.closeIntakeAndShutdown(5000L);
    }

    @Test
    void loadNowFalseLeavesCorruptFileUntouched(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("plaza.yml");
        UUID player = UUID.randomUUID();
        byte[] before = write(file,
                "schema-version: 1\nconfig-generation: 1\nwrite-seq: 1\nplayers:\n"
                        + "  " + player + ":\n"
                        + "    kit-state: NONE\n    kit-op-id: ''\n"
                        + "    practice-used: 9\n");

        PlazaStore store = new PlazaStore(file, false);
        assertFalse(store.isHealthy(), "loadNow=false は不健全・空スナップショット");
        assertEquals(KitClaimState.NONE, store.kitRecord(player).state());
        assertFalse(store.canStartKitClaim(player));
        assertFalse(store.beginKitClaimPending(player, "op-x", 1).join());
        store.closeIntakeAndShutdown(5000L);

        assertArrayEquals(before, Files.readAllBytes(file),
                "loadNow=false は原本に触れない");
        assertFalse(Files.exists(dir.resolve("plaza.yml.halted")),
                "loadNow=false は .halted を作らない");
        assertEquals(0L, countCorruptBackups(dir), "loadNow=false は .bak を作らない");
    }
}
