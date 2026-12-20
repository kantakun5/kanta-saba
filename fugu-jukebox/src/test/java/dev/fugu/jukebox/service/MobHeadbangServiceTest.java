package dev.fugu.jukebox.service;

import dev.fugu.jukebox.config.JukeboxConfig;
import dev.fugu.jukebox.core.model.DefaultEqProfiles;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.jukebox.core.viz.VizFile;
import dev.fugu.jukebox.store.LibraryStore;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Pig;
import org.bukkit.entity.Villager;
import org.bukkit.entity.WanderingTrader;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * B-260 L2 service-integration tests: injected (direct/queueing) executor + fixed monotonic
 * clock, Bukkit-free beat-cache refresh, yaw math, 20Hz revalidation gate, viz mirror/retry,
 * and hop-clock helpers. The Bukkit-dependent tick path is exercised only on its
 * session-less branch; eligibility-dependent logic is verified through the extracted helpers.
 */
class MobHeadbangServiceTest {

    private static final long SESSION_EPOCH = 1_000_000L;
    private static final long MONO_T0 = 5_000_000L;

    private static final class DirectExecutorService extends AbstractExecutorService {
        private final AtomicInteger executions = new AtomicInteger();
        private volatile boolean shutdown;

        @Override
        public void execute(Runnable command) {
            if (shutdown) {
                throw new RejectedExecutionException("executor shutdown");
            }
            executions.incrementAndGet();
            command.run();
        }

        @Override public void shutdown() { shutdown = true; }

        @Override public List<Runnable> shutdownNow() {
            shutdown = true;
            return List.of();
        }

        @Override public boolean isShutdown() { return shutdown; }
        @Override public boolean isTerminated() { return shutdown; }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) { return shutdown; }

        int executions() { return executions.get(); }
    }

    private static final class QueueingExecutorService extends AbstractExecutorService {
        private final List<Runnable> pending = new ArrayList<>();
        private final AtomicInteger submissions = new AtomicInteger();
        private volatile boolean shutdown;

        @Override
        public void execute(Runnable command) {
            if (shutdown) {
                throw new RejectedExecutionException("executor shutdown");
            }
            submissions.incrementAndGet();
            pending.add(command);
        }

        @Override public void shutdown() { shutdown = true; }

        @Override public List<Runnable> shutdownNow() {
            shutdown = true;
            List<Runnable> drained = new ArrayList<>(pending);
            pending.clear();
            return drained;
        }

        @Override public boolean isShutdown() { return shutdown; }
        @Override public boolean isTerminated() { return shutdown; }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) { return shutdown; }

        int pendingCount() { return pending.size(); }

        int submissionCount() { return submissions.get(); }

        void runAll() {
            List<Runnable> tasks = new ArrayList<>(pending);
            pending.clear();
            tasks.forEach(Runnable::run);
        }
    }

    private static JukeboxConfig masterConfig(
            Path dir, boolean allowTamed, boolean allowNamed, double threshold, int spread,
            Map<String, Boolean> groups) {
        return new JukeboxConfig(
                "yt-dlp", "ffmpeg", "ffprobe",
                "opus", 192, false,
                1800, 50, 2, 16, 3,
                180, 600, 300,
                10_000_000L, 50_000_000L, 100_000_000L, Set.of("youtube.com"),
                JukeboxConfig.MediaMode.GATEWAY, "https://media.example.com", "http://127.0.0.1:8787",
                "test-secret-0123456789", false, true, false,
                "deploy-test", dir.resolve("media"), "127.0.0.1", 28765, "",
                900L, 600L,
                48.0, true, 24.0, 32, 64, true,
                allowTamed, allowNamed, threshold, spread, groups
        );
    }

    private static LibraryStore newStore(Path dir) throws Exception {
        LibraryStore store = new LibraryStore(dir.resolve("data"), dir.resolve("media"), true);
        store.load();
        return store;
    }

    private static String validHash(int value) {
        return String.format("%064x", value);
    }

    private static VizFile testViz() {
        byte[] energies = new byte[100 * VizFile.BAND_COUNT];
        Arrays.fill(energies, (byte) 200); // unsigned 200 -> bass/overall ~0.784
        return new VizFile(128.0f, 50, VizFile.BAND_COUNT, 100, new int[]{500, 1000}, energies);
    }

    private static PlaybackSession placedSession(String sessionId, UUID owner, String audioHash) {
        TrackMeta track = new TrackMeta(
                "trk_1", audioHash, "", "Song", "Artist", 180_000L, "yt:1", "opus", "", 1000L);
        return new PlaybackSession(
                sessionId, UUID.randomUUID(), owner, "Tester", PlaybackSession.Mode.PLACED,
                UUID.randomUUID(), "minecraft:overworld", 0.5, 64.5, 0.5, 48.0,
                track, "", List.of(track), 0, "", "", 1L, SESSION_EPOCH, 0L, false,
                DefaultEqProfiles.FLAT, 1L);
    }

    private static PlaybackSession vanillaSession(String sessionId, UUID owner) {
        return new PlaybackSession(
                sessionId, UUID.randomUUID(), owner, "Tester", PlaybackSession.Mode.VANILLA_DISC,
                UUID.randomUUID(), "minecraft:overworld", 0.5, 64.5, 0.5, 48.0,
                null, "", List.of(), 0, "minecraft:music_disc.pigstep", "Pigstep", 1L,
                SESSION_EPOCH, 0L, false, DefaultEqProfiles.FLAT, 1L);
    }

    private static PlaybackSession pausedPlacedSession(String sessionId, UUID owner) {
        TrackMeta track = new TrackMeta(
                "trk_1", validHash(31), "", "Song", "Artist", 180_000L, "yt:1", "opus", "", 1000L);
        return new PlaybackSession(
                sessionId, UUID.randomUUID(), owner, "Tester", PlaybackSession.Mode.PLACED,
                UUID.randomUUID(), "minecraft:overworld", 0.5, 64.5, 0.5, 48.0,
                track, "", List.of(track), 0, "", "", 1L, SESSION_EPOCH, 0L, true,
                DefaultEqProfiles.FLAT, 1L);
    }

    private static Map<String, PlaybackSession> eligible(PlaybackSession... sessions) {
        Map<String, PlaybackSession> map = new LinkedHashMap<>();
        for (PlaybackSession session : sessions) {
            map.put(session.sessionId(), session);
        }
        return map;
    }

    @Test
    void vanillaDiscBeatIsCachedAsFallbackWithoutAsyncLoad(@TempDir Path dir) throws Exception {
        LibraryStore store = newStore(dir);
        DirectExecutorService executor = new DirectExecutorService();
        AtomicLong mono = new AtomicLong(MONO_T0);
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), store, executor, mono::get);
        PlaybackSession session = vanillaSession("ses_vanilla", UUID.randomUUID());

        service.refreshBeatCache(eligible(session), SESSION_EPOCH + 1000L);

        MobHeadbangBeatAnalysis.BeatView beat = service.latestBeatForSession("ses_vanilla");
        assertNotNull(beat);
        assertFalse(beat.vizPresent());
        assertEquals(120.0f, beat.bpm(), 0.0f);
        assertEquals(0, executor.executions(), "VANILLA_DISC must not trigger async viz loads");
        service.close();
    }

    @Test
    void mirrorHitProducesVizBeatOnNextTick(@TempDir Path dir) throws Exception {
        LibraryStore store = newStore(dir);
        String hash = validHash(7);
        store.cacheVizFile(hash, testViz());
        DirectExecutorService executor = new DirectExecutorService();
        AtomicLong mono = new AtomicLong(MONO_T0);
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), store, executor, mono::get);
        PlaybackSession session = placedSession("ses_placed", UUID.randomUUID(), hash);

        service.refreshBeatCache(eligible(session), SESSION_EPOCH + 1000L);
        assertTrue(service.vizMirror.containsKey(hash), "direct executor completes the load synchronously");
        assertFalse(service.latestBeatForSession("ses_placed").vizPresent(),
                "the miss tick itself still falls back");
        int[] sharedBeats = service.vizMirror.get(hash).sortedBeatTimes();

        service.refreshBeatCache(eligible(session), SESSION_EPOCH + 1000L);
        MobHeadbangBeatAnalysis.BeatView beat = service.latestBeatForSession("ses_placed");
        assertNotNull(beat);
        assertTrue(beat.vizPresent());
        assertEquals(128.0f, beat.bpm(), 0.0f);
        assertTrue(beat.onBeat(), "beat at 1000ms is within the 110ms window");
        assertTrue(beat.hype(), "avg overall 200/255 over >=1000ms coverage clears 0.62");
        assertSame(sharedBeats, beat.beatTimesMs(), "sorted beats are shared by reference, never cloned per tick");
        service.close();
    }

    @Test
    void ineligibleSessionsAreEvictedFromBeatCacheEveryTick(@TempDir Path dir) throws Exception {
        LibraryStore store = newStore(dir);
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), store,
                new DirectExecutorService(), new AtomicLong(MONO_T0)::get);
        PlaybackSession first = vanillaSession("ses_a", UUID.randomUUID());
        PlaybackSession second = vanillaSession("ses_b", UUID.randomUUID());

        service.refreshBeatCache(eligible(first), SESSION_EPOCH);
        assertNotNull(service.latestBeatForSession("ses_a"));

        service.refreshBeatCache(Map.of(), SESSION_EPOCH);
        assertNull(service.latestBeatForSession("ses_a"), "no eligible sessions -> cache emptied");

        service.refreshBeatCache(eligible(first), SESSION_EPOCH);
        service.refreshBeatCache(eligible(second), SESSION_EPOCH);
        assertNull(service.latestBeatForSession("ses_a"), "replaced session is evicted");
        assertNotNull(service.latestBeatForSession("ses_b"));
        assertNull(service.latestBeatForSession(null));
        assertNull(service.latestBeatForSession("ses_missing"));
        service.close();
    }

    @Test
    void tickWithNoSessionsClearsBeatCacheWithoutBukkit(@TempDir Path dir) throws Exception {
        LibraryStore store = newStore(dir);
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), store,
                new DirectExecutorService(), new AtomicLong(MONO_T0)::get);
        service.refreshBeatCache(eligible(vanillaSession("ses_tick", UUID.randomUUID())), SESSION_EPOCH);
        assertNotNull(service.latestBeatForSession("ses_tick"));

        service.tickMainThread(null, SESSION_EPOCH);
        assertNull(service.latestBeatForSession("ses_tick"));

        service.refreshBeatCache(eligible(vanillaSession("ses_tick", UUID.randomUUID())), SESSION_EPOCH);
        assertNotNull(service.latestBeatForSession("ses_tick"));
        service.tickMainThread(List.of(), SESSION_EPOCH);
        assertNull(service.latestBeatForSession("ses_tick"));
        service.close();
    }

    @Test
    void reloadConfigSwapsConfigAndDerivedValuesFollow(@TempDir Path dir) throws Exception {
        LibraryStore store = newStore(dir);
        JukeboxConfig before = masterConfig(dir, false, false, 0.62, 90, Map.of("quad", false));
        JukeboxConfig after = masterConfig(dir, true, false, 0.10, 200, Map.of("slime", false));
        MobHeadbangService service = new MobHeadbangService(before, store);
        assertSame(before, service.currentConfig());

        service.reloadConfig(after);

        assertSame(after, service.currentConfig());
        MobHeadbangFilter.EligibilityOptions options = MobHeadbangService.optionsFromConfig(after);
        assertTrue(options.allowTamedPets());
        assertFalse(options.allowNamedVillagers());
        assertEquals(MobHeadbangFilter.EligibilityOptions.DEFAULT,
                MobHeadbangService.optionsFromConfig(null));
        Set<MobHeadbangChoreography.MobGroup> groups =
                MobHeadbangService.enabledGroupsFromConfig(after.mobHeadbangGroups());
        assertEquals(7, groups.size());
        assertTrue(groups.contains(MobHeadbangChoreography.MobGroup.QUAD));
        assertFalse(groups.contains(MobHeadbangChoreography.MobGroup.SLIME));
        service.close();
    }

    @Test
    void closeSuppressesSubmissionsAndShutsDownInjectedExecutor(@TempDir Path dir) throws Exception {
        LibraryStore store = newStore(dir);
        QueueingExecutorService executor = new QueueingExecutorService();
        AtomicLong mono = new AtomicLong(MONO_T0);
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), store, executor, mono::get);

        service.requestVizAsync(validHash(11));
        assertEquals(1, executor.pendingCount());

        service.close();
        assertTrue(executor.isShutdown(), "injected executor is owned and shut down by close()");

        service.requestVizAsync(validHash(12));
        // shutdownNow() drains the fake's pending queue, so verify the intent (no new
        // submissions after close) via the submission counter instead of pendingCount.
        assertEquals(1, executor.submissionCount(), "no new submissions after close");
        assertFalse(service.vizInFlight.containsKey(validHash(12)));

        // Fallback behavior survives close: refresh still caches a fallback beat.
        PlaybackSession session = placedSession("ses_closed", UUID.randomUUID(), validHash(13));
        service.refreshBeatCache(eligible(session), SESSION_EPOCH);
        MobHeadbangBeatAnalysis.BeatView beat = service.latestBeatForSession("ses_closed");
        assertNotNull(beat);
        assertFalse(beat.vizPresent());

        service.close(); // idempotent
    }

    @Test
    void inFlightDeduplicatesAndFailureClearsInFlightWithRetry(@TempDir Path dir) throws Exception {
        LibraryStore store = newStore(dir); // empty store: every load misses
        QueueingExecutorService executor = new QueueingExecutorService();
        AtomicLong mono = new AtomicLong(MONO_T0);
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), store, executor, mono::get);
        String hash = validHash(21);

        service.requestVizAsync(hash);
        service.requestVizAsync(hash);
        assertEquals(1, executor.pendingCount(), "duplicate in-flight request is suppressed");
        assertTrue(service.vizInFlight.containsKey(hash));

        executor.runAll();
        assertFalse(service.vizInFlight.containsKey(hash), "in-flight is always cleared on completion");
        assertEquals(MONO_T0 + MobHeadbangService.VIZ_RETRY_INTERVAL_MS,
                service.vizRetryAfterMs.get(hash));
        service.close();
    }

    @Test
    void retryDeadlineBlocksUntilItPasses(@TempDir Path dir) throws Exception {
        LibraryStore store = newStore(dir);
        DirectExecutorService executor = new DirectExecutorService();
        AtomicLong mono = new AtomicLong(MONO_T0);
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), store, executor, mono::get);
        String hash = validHash(22);

        service.requestVizAsync(hash);
        assertEquals(1, executor.executions());
        service.requestVizAsync(hash);
        assertEquals(1, executor.executions(), "retry not yet due");

        mono.set(MONO_T0 + MobHeadbangService.VIZ_RETRY_INTERVAL_MS - 1L);
        service.requestVizAsync(hash);
        assertEquals(1, executor.executions(), "1ms before the deadline still blocks");

        mono.set(MONO_T0 + MobHeadbangService.VIZ_RETRY_INTERVAL_MS);
        service.requestVizAsync(hash);
        assertEquals(2, executor.executions(), "deadline reached -> retry allowed");
        assertEquals(MONO_T0 + 2L * MobHeadbangService.VIZ_RETRY_INTERVAL_MS,
                service.vizRetryAfterMs.get(hash));
        service.close();
    }

    @Test
    void successfulLoadClearsRetryAndPopulatesMirror(@TempDir Path dir) throws Exception {
        LibraryStore store = newStore(dir);
        DirectExecutorService executor = new DirectExecutorService();
        AtomicLong mono = new AtomicLong(MONO_T0);
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), store, executor, mono::get);
        String hash = validHash(23);

        service.requestVizAsync(hash); // miss -> retry recorded
        assertTrue(service.vizRetryAfterMs.containsKey(hash));

        store.cacheVizFile(hash, testViz());
        mono.set(MONO_T0 + MobHeadbangService.VIZ_RETRY_INTERVAL_MS);
        service.requestVizAsync(hash);

        assertTrue(service.vizMirror.containsKey(hash));
        assertFalse(service.vizRetryAfterMs.containsKey(hash), "success clears the retry deadline");
        assertTrue(service.vizInFlight.isEmpty());
        service.close();
    }

    @Test
    void vizMirrorEvictsOldestBeyondCap32(@TempDir Path dir) throws Exception {
        LibraryStore store = newStore(dir);
        DirectExecutorService executor = new DirectExecutorService();
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), store, executor,
                new AtomicLong(MONO_T0)::get);
        for (int i = 1; i <= 33; i++) {
            String hash = validHash(i);
            store.cacheVizFile(hash, testViz());
            service.requestVizAsync(hash);
        }
        assertEquals(MobHeadbangService.VIZ_MIRROR_MAX, service.vizMirror.size());
        assertFalse(service.vizMirror.containsKey(validHash(1)), "oldest entry evicted first");
        assertTrue(service.vizMirror.containsKey(validHash(2)));
        assertTrue(service.vizMirror.containsKey(validHash(33)), "newest entry retained");
        service.close();
    }

    @Test
    void normalizeYawWrapsAndComputeTargetYawSuppressesNonFinite() {
        assertEquals(0.0f, MobHeadbangService.normalizeYaw(0.0f), 0.0f);
        assertEquals(180.0f, MobHeadbangService.normalizeYaw(180.0f), 0.0f);
        assertEquals(180.0f, MobHeadbangService.normalizeYaw(-180.0f), 0.0f);
        assertEquals(-179.0f, MobHeadbangService.normalizeYaw(181.0f), 0.0f);
        assertEquals(179.0f, MobHeadbangService.normalizeYaw(-181.0f), 0.0f);
        assertEquals(180.0f, MobHeadbangService.normalizeYaw(540.0f), 0.0f);
        assertEquals(90.0f, MobHeadbangService.normalizeYaw(-270.0f), 0.0f);
        assertEquals(45.0f, MobHeadbangService.normalizeYaw(765.0f), 0.0f);

        assertEquals(-170.0f, MobHeadbangService.computeTargetYaw(170.0f, 20.0f), 0.0f);
        assertEquals(170.0f, MobHeadbangService.computeTargetYaw(-170.0f, -20.0f), 0.0f);
        assertEquals(15.0f, MobHeadbangService.computeTargetYaw(10.0f, 5.0f), 0.0f);
        assertTrue(Float.isNaN(MobHeadbangService.computeTargetYaw(Float.NaN, 5.0f)),
                "non-finite body yaw suppresses yaw application");
        assertTrue(Float.isNaN(MobHeadbangService.computeTargetYaw(5.0f, Float.NaN)));
        assertTrue(Float.isNaN(MobHeadbangService.computeTargetYaw(Float.POSITIVE_INFINITY, 5.0f)));
    }

    @Test
    void lookTargetPointsThreeBlocksAlongYawAndPitch() {
        double[] south = MobHeadbangService.lookTarget(1.0, 2.0, 3.0, 0.0f, 0.0f);
        assertEquals(1.0, south[0], 1e-9);
        assertEquals(2.0, south[1], 1e-9);
        assertEquals(6.0, south[2], 1e-9);

        double[] west = MobHeadbangService.lookTarget(1.0, 2.0, 3.0, 90.0f, 0.0f);
        assertEquals(-2.0, west[0], 1e-9);
        assertEquals(2.0, west[1], 1e-9);
        assertEquals(3.0, west[2], 1e-6);

        double[] down = MobHeadbangService.lookTarget(1.0, 2.0, 3.0, 0.0f, 90.0f);
        assertEquals(1.0, down[0], 1e-6);
        assertEquals(-1.0, down[1], 1e-9);
        assertEquals(3.0, down[2], 1e-6);
    }

    private static MobHeadbangFilter.MobCandidate candidate(String type, boolean tamed, boolean leashed) {
        return new MobHeadbangFilter.MobCandidate(
                UUID.randomUUID(), type, false, true, true, false, true, false,
                leashed, false, false, false, tamed, false, false, Set.of(), Set.of(), 4.0);
    }

    @Test
    void passesRevalidationRequiresAllFourGates() {
        MobHeadbangFilter.EligibilityOptions strict = MobHeadbangFilter.EligibilityOptions.DEFAULT;
        MobHeadbangFilter.EligibilityOptions relaxed = new MobHeadbangFilter.EligibilityOptions(true, true);
        Set<MobHeadbangChoreography.MobGroup> allGroups =
                EnumSet.allOf(MobHeadbangChoreography.MobGroup.class);
        Set<MobHeadbangChoreography.MobGroup> noQuad = EnumSet.allOf(MobHeadbangChoreography.MobGroup.class);
        noQuad.remove(MobHeadbangChoreography.MobGroup.QUAD);

        MobHeadbangFilter.MobCandidate pig = candidate("PIG", false, false);
        assertTrue(MobHeadbangService.passesRevalidation(pig, true, true, true, strict, allGroups));
        assertFalse(MobHeadbangService.passesRevalidation(pig, false, true, true, strict, allGroups),
                "(i) dead/invalid mob");
        assertFalse(MobHeadbangService.passesRevalidation(pig, true, false, true, strict, allGroups),
                "(ii) session no longer eligible");
        assertFalse(MobHeadbangService.passesRevalidation(pig, true, true, false, strict, allGroups),
                "(iii) wrong world or out of radius");
        assertFalse(MobHeadbangService.passesRevalidation(null, true, true, true, strict, allGroups));
        assertFalse(MobHeadbangService.passesRevalidation(
                        candidate("PIG", false, true), true, true, true, relaxed, allGroups),
                "(iv) leashed mob stays excluded even with relaxed options");
        assertFalse(MobHeadbangService.passesRevalidation(
                        candidate("WOLF", true, false), true, true, true, strict, allGroups),
                "(iv) tamed pet excluded under strict options");
        assertTrue(MobHeadbangService.passesRevalidation(
                        candidate("WOLF", true, false), true, true, true, relaxed, allGroups),
                "(iv) standing tamed pet allowed under relaxed options");
        assertFalse(MobHeadbangService.passesRevalidation(pig, true, true, true, strict, noQuad),
                "(iv) group disabled");
        assertTrue(MobHeadbangService.passesRevalidation(pig, true, true, true, strict, null),
                "null groups keep legacy all-enabled behavior");
        assertFalse(MobHeadbangService.passesRevalidation(pig, true, true, true, strict, Set.of()),
                "empty group set fails closed");

        assertTrue(MobHeadbangService.isWithinRadiusSq(4.0, 4.0));
        assertFalse(MobHeadbangService.isWithinRadiusSq(4.01, 4.0));
        assertFalse(MobHeadbangService.isWithinRadiusSq(Double.NaN, 4.0));
    }

    @Test
    void hopElapsedMissingEntryIsInfiniteAndTrackerCapsAt4096() {
        LinkedHashMap<UUID, Long> hops = new LinkedHashMap<>();
        UUID mob = UUID.randomUUID();
        assertEquals(Long.MAX_VALUE, MobHeadbangService.elapsedSinceHopMs(hops, mob, 12_345L),
                "first hop: no entry means elapsed infinity");
        MobHeadbangService.putHopTimestamp(hops, mob, 1000L);
        assertEquals(500L, MobHeadbangService.elapsedSinceHopMs(hops, mob, 1500L));
        assertTrue(MobHeadbangService.elapsedSinceHopMs(hops, mob, 500L) < 0L,
                "backwards clock yields negative elapsed (suppressed)");

        MobHeadbangBeatAnalysis.BeatView onBeat = new MobHeadbangBeatAnalysis.BeatView(
                true, true, 0.65f, 0.5f, false, 1000L, 120.0f, new int[0]);
        assertTrue(MobHeadbangChoreography.shouldHop(
                        MobHeadbangChoreography.MobGroup.QUAD, onBeat, Long.MAX_VALUE),
                "first hop is allowed when the shared beat is hot");

        LinkedHashMap<UUID, Long> capped = new LinkedHashMap<>();
        UUID first = new UUID(0L, 0L);
        MobHeadbangService.putHopTimestamp(capped, first, 0L);
        for (int i = 1; i <= MobHeadbangService.HOP_TRACKER_MAX; i++) {
            MobHeadbangService.putHopTimestamp(capped, new UUID(0L, i), i);
        }
        assertEquals(MobHeadbangService.HOP_TRACKER_MAX, capped.size());
        assertFalse(capped.containsKey(first), "eldest entry evicted beyond the cap");
        assertTrue(capped.containsKey(new UUID(0L, MobHeadbangService.HOP_TRACKER_MAX)));

        LinkedHashMap<UUID, Long> order = new LinkedHashMap<>();
        UUID x = UUID.randomUUID();
        UUID y = UUID.randomUUID();
        MobHeadbangService.putHopTimestamp(order, x, 0L);
        MobHeadbangService.putHopTimestamp(order, y, 1L);
        MobHeadbangService.putHopTimestamp(order, x, 2L); // re-hop refreshes recency
        assertEquals(y, order.keySet().iterator().next());
    }

    @Test
    void enabledGroupsFromConfigMapping() {
        Map<String, Boolean> partial = new HashMap<>();
        partial.put("quad", false);
        partial.put("slime", null); // null value counts as missing -> enabled
        Set<MobHeadbangChoreography.MobGroup> partialSet =
                MobHeadbangService.enabledGroupsFromConfig(partial);
        assertEquals(7, partialSet.size());
        assertFalse(partialSet.contains(MobHeadbangChoreography.MobGroup.QUAD));
        assertTrue(partialSet.contains(MobHeadbangChoreography.MobGroup.SLIME));
        assertTrue(partialSet.contains(MobHeadbangChoreography.MobGroup.DEFAULT));

        assertEquals(8, MobHeadbangService.enabledGroupsFromConfig(null).size());
        assertEquals(8, MobHeadbangService.enabledGroupsFromConfig(Map.of()).size(),
                "missing keys default to enabled");

        Map<String, Boolean> allOff = new HashMap<>();
        for (String key : List.of(
                "quad", "humanoid", "arthropod", "small", "slime", "floating", "heavy", "default")) {
            allOff.put(key, false);
        }
        assertTrue(MobHeadbangService.enabledGroupsFromConfig(allOff).isEmpty(),
                "all-false config fails closed");
    }

    @Test
    void legacyConstructorsAreCompatibleAndCloseIsIdempotent(@TempDir Path dir) throws Exception {
        LibraryStore store = newStore(dir);
        JukeboxConfig cfg = masterConfig(dir, true, true, 0.62, 90, null);
        MobHeadbangService twoArg = new MobHeadbangService(cfg, store);
        MobHeadbangService threeArg = new MobHeadbangService(cfg, store, 7);
        assertTrue(twoArg.vizMirror.isEmpty() && twoArg.vizInFlight.isEmpty());
        assertTrue(threeArg.vizMirror.isEmpty() && threeArg.vizInFlight.isEmpty());

        twoArg.close();
        twoArg.close(); // idempotent, also safe before lazy executor creation
        twoArg.requestVizAsync(validHash(99));
        assertTrue(twoArg.vizInFlight.isEmpty(), "closed service never submits");
        threeArg.close();
    }

    @Test
    void resolveBeatViewHelperFallsBackOnNullEntry() {
        MobHeadbangBeatAnalysis.BeatView fallback = MobHeadbangService.resolveBeatView(null, 500L, 0.62);
        assertFalse(fallback.vizPresent());
        assertEquals(120.0f, fallback.bpm(), 0.0f);
        assertTrue(fallback.onBeat(), "500 % 500 < 110");

        VizFile viz = testViz();
        MobHeadbangService.VizEntry entry = new MobHeadbangService.VizEntry(
                viz, MobHeadbangBeatAnalysis.prepareBeatTimes(viz));
        MobHeadbangBeatAnalysis.BeatView resolved = MobHeadbangService.resolveBeatView(entry, 1000L, 0.62);
        assertTrue(resolved.vizPresent());
        assertEquals(128.0f, resolved.bpm(), 0.0f);
        assertTrue(resolved.onBeat());
    }

    // ---------- B-260 rev4: named villager/trader freeze ----------

    /** Stateful fake mob state: AI flag is mutated by setAI/hasAI like a real Mob. */
    private static final class FakeMobState {
        final UUID id;
        final EntityType type;
        final Component customName;
        boolean ai = true;
        boolean valid = true;
        boolean throwOnIsValid;
        boolean invulnerable;
        boolean silent;
        boolean leashed;
        boolean sleeping;
        Set<String> scoreboardTags = Set.of();
        Set<NamespacedKey> pdcKeys = Set.of();
        /** Real PDC value store (B-260b): marker writes/removals land here like a real container. */
        final Map<NamespacedKey, Object> pdcValues = new LinkedHashMap<>();
        boolean throwOnPdcSet;
        boolean throwOnPdcGet;
        boolean throwOnPdcRemove;
        int pdcSetCalls;
        int pdcRemoveCalls;
        World world;
        Location location;
        Location eyeLocation;
        Vector velocity = new Vector(0.0, 0.0, 0.0);
        double height = 1.9;
        boolean onGround = true;
        int setAiCalls;
        boolean throwOnSetAiFalse;
        boolean throwOnSetAiTrue;
        int setRotationCalls;
        float lastRotationYaw;
        float lastRotationPitch;
        boolean throwOnSetRotation;
        int lookAtCalls;
        double[] lastLookAt;
        boolean throwOnLookAt;

        FakeMobState(EntityType type, String name) {
            this(UUID.randomUUID(), type, name);
        }

        FakeMobState(UUID id, EntityType type, String name) {
            this.id = id;
            this.type = type;
            this.customName = name == null ? null : Component.text(name);
        }
    }

    private static Object defaultValue(Class<?> rt) {
        if (rt == boolean.class) return false;
        if (rt == int.class) return 0;
        if (rt == long.class) return 0L;
        if (rt == double.class) return 0.0;
        if (rt == float.class) return 0.0f;
        if (rt == short.class) return (short) 0;
        if (rt == byte.class) return (byte) 0;
        if (rt == char.class) return (char) 0;
        return null;
    }

    private static Block fakeBlock(boolean passable) {
        return (Block) Proxy.newProxyInstance(
                MobHeadbangServiceTest.class.getClassLoader(),
                new Class<?>[]{Block.class},
                (p, m, a) -> "isPassable".equals(m.getName()) ? passable : defaultValue(m.getReturnType()));
    }

    private static World fakeWorld(Block block) {
        return (World) Proxy.newProxyInstance(
                MobHeadbangServiceTest.class.getClassLoader(),
                new Class<?>[]{World.class},
                (p, m, a) -> "getBlockAt".equals(m.getName()) ? block : defaultValue(m.getReturnType()));
    }

    private static void placeMob(FakeMobState state, World world,
                                 double x, double y, double z, float bodyYaw, float eyeYaw) {
        state.world = world;
        state.location = new Location(world, x, y, z, bodyYaw, 0.0f);
        state.eyeLocation = new Location(world, x, y + 1.62, z, eyeYaw, 0.0f);
    }

    private static boolean hasFrozenMarker(FakeMobState state) {
        return hasFrozenMarker(state, MobHeadbangService.FROZEN_NOAI_KEY);
    }

    private static boolean hasFrozenMarker(FakeMobState state, NamespacedKey key) {
        return Byte.valueOf((byte) 1).equals(state.pdcValues.get(key));
    }

    private static <T> T fakeMob(Class<T> iface, FakeMobState state) {
        PersistentDataContainer pdc = (PersistentDataContainer) Proxy.newProxyInstance(
                MobHeadbangServiceTest.class.getClassLoader(),
                new Class<?>[]{PersistentDataContainer.class},
                (p, m, a) -> {
                    switch (m.getName()) {
                        case "getKeys" -> {
                            Set<NamespacedKey> keys = new LinkedHashSet<>(state.pdcKeys);
                            keys.addAll(state.pdcValues.keySet());
                            return keys;
                        }
                        case "set" -> {
                            state.pdcSetCalls++;
                            if (state.throwOnPdcSet) {
                                throw new RuntimeException("fake PDC set failure");
                            }
                            state.pdcValues.put((NamespacedKey) a[0], a[2]);
                            return null;
                        }
                        case "get" -> {
                            if (state.throwOnPdcGet) {
                                throw new RuntimeException("fake PDC get failure");
                            }
                            Object value = state.pdcValues.get((NamespacedKey) a[0]);
                            return value != null ? value : (a.length >= 3 ? a[2] : null);
                        }
                        case "remove" -> {
                            state.pdcRemoveCalls++;
                            if (state.throwOnPdcRemove) {
                                throw new RuntimeException("fake PDC remove failure");
                            }
                            return state.pdcValues.remove((NamespacedKey) a[0]);
                        }
                        case "has" -> {
                            if (state.throwOnPdcGet) {
                                throw new RuntimeException("fake PDC has failure");
                            }
                            return state.pdcValues.containsKey((NamespacedKey) a[0]);
                        }
                        default -> {
                            return defaultValue(m.getReturnType());
                        }
                    }
                });
        Object mob = Proxy.newProxyInstance(
                MobHeadbangServiceTest.class.getClassLoader(),
                new Class<?>[]{iface},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getUniqueId" -> { return state.id; }
                        case "getType" -> { return state.type; }
                        case "hasAI" -> { return state.ai; }
                        case "setAI" -> {
                            state.setAiCalls++;
                            boolean value = (Boolean) args[0];
                            if (!value && state.throwOnSetAiFalse) {
                                throw new RuntimeException("fake setAI(false) failure");
                            }
                            if (value && state.throwOnSetAiTrue) {
                                throw new RuntimeException("fake setAI(true) failure");
                            }
                            state.ai = value;
                            return null;
                        }
                        case "customName" -> { return state.customName; }
                        case "isValid" -> {
                            if (state.throwOnIsValid) {
                                throw new RuntimeException("fake isValid failure");
                            }
                            return state.valid;
                        }
                        case "isDead" -> { return false; }
                        case "isInvulnerable" -> { return state.invulnerable; }
                        case "isSilent" -> { return state.silent; }
                        case "isLeashed" -> { return state.leashed; }
                        case "isSleeping" -> { return state.sleeping; }
                        case "getPassengers" -> { return List.of(); }
                        case "getPersistentDataContainer" -> { return pdc; }
                        case "getScoreboardTags" -> { return state.scoreboardTags; }
                        case "getWorld" -> { return state.world; }
                        case "getLocation" -> {
                            if (state.location == null) {
                                state.location = new Location(state.world, 0.0, 64.0, 0.0);
                            }
                            return state.location;
                        }
                        case "getEyeLocation" -> {
                            if (state.eyeLocation == null) {
                                Location base = state.location == null
                                        ? new Location(state.world, 0.0, 64.0, 0.0) : state.location;
                                state.eyeLocation = base.clone().add(0.0, 1.62, 0.0);
                            }
                            return state.eyeLocation;
                        }
                        case "getVelocity" -> { return state.velocity; }
                        case "setVelocity" -> {
                            state.velocity = (Vector) args[0];
                            return null;
                        }
                        case "isOnGround" -> { return state.onGround; }
                        case "getHeight" -> { return state.height; }
                        case "setRotation" -> {
                            state.setRotationCalls++;
                            state.lastRotationYaw = ((Number) args[0]).floatValue();
                            state.lastRotationPitch = ((Number) args[1]).floatValue();
                            if (state.throwOnSetRotation) {
                                throw new RuntimeException("fake setRotation failure");
                            }
                            return null;
                        }
                        case "lookAt" -> {
                            state.lookAtCalls++;
                            if (args != null && args.length >= 3 && args[0] instanceof Number x) {
                                state.lastLookAt = new double[]{
                                        x.doubleValue(),
                                        ((Number) args[1]).doubleValue(),
                                        ((Number) args[2]).doubleValue(),
                                        args.length > 3 ? ((Number) args[3]).doubleValue() : 0.0,
                                        args.length > 4 ? ((Number) args[4]).doubleValue() : 0.0};
                            }
                            if (state.throwOnLookAt) {
                                throw new RuntimeException("fake lookAt failure");
                            }
                            return null;
                        }
                        default -> { return defaultValue(method.getReturnType()); }
                    }
                });
        return iface.cast(mob);
    }

    @Test
    void toCandidateFrozenOverloadOverridesHasAiOnlyForFrozenIds() {
        FakeMobState state = new FakeMobState(EntityType.VILLAGER, "Bob");
        state.ai = false;
        Villager villager = fakeMob(Villager.class, state);
        MobHeadbangFilter.EligibilityOptions allowNamed =
                new MobHeadbangFilter.EligibilityOptions(false, true);

        MobHeadbangFilter.MobCandidate frozen =
                MobHeadbangService.toCandidate(villager, 4.0, Set.of(state.id));
        assertTrue(frozen.hasAi(), "freeze-managed mob counts as hasAi=true");
        assertEquals(state.id, frozen.entityId());
        assertEquals("VILLAGER", frozen.entityTypeName());
        assertTrue(frozen.villagerOrTraderWithCustomName());
        assertEquals(4.0, frozen.distanceSq(), 0.0);
        assertTrue(MobHeadbangFilter.isEligible(frozen, allowNamed));

        assertFalse(MobHeadbangService.toCandidate(villager, 4.0, Set.of()).hasAi(),
                "non-frozen mob keeps its original hasAi=false");
        assertFalse(MobHeadbangService.toCandidate(villager, 4.0).hasAi(),
                "legacy overload delegates with Set.of()");
        assertFalse(MobHeadbangService.toCandidate(villager, 4.0, null).hasAi(),
                "null frozen set behaves like empty");
        assertFalse(MobHeadbangService.toCandidate(villager, 4.0, Set.of(UUID.randomUUID())).hasAi(),
                "a different frozen id does not leak onto this mob");
        assertFalse(MobHeadbangFilter.isEligible(MobHeadbangService.toCandidate(villager, 4.0), allowNamed),
                "unmanaged NoAI villager stays excluded");

        state.ai = true;
        assertTrue(MobHeadbangService.toCandidate(villager, 4.0, Set.of(UUID.randomUUID())).hasAi(),
                "non-frozen mob keeps its original hasAi=true");
    }

    @Test
    void isFreezeEligibleOnlyForNamedVillagerAndTrader() {
        assertTrue(MobHeadbangService.isFreezeEligible(
                fakeMob(Villager.class, new FakeMobState(EntityType.VILLAGER, "Bob"))));
        assertTrue(MobHeadbangService.isFreezeEligible(
                fakeMob(WanderingTrader.class, new FakeMobState(EntityType.WANDERING_TRADER, "Trader"))));
        assertFalse(MobHeadbangService.isFreezeEligible(
                fakeMob(Villager.class, new FakeMobState(EntityType.VILLAGER, null))),
                "unnamed villager is never frozen");
        assertFalse(MobHeadbangService.isFreezeEligible(
                fakeMob(WanderingTrader.class, new FakeMobState(EntityType.WANDERING_TRADER, null))),
                "unnamed trader is never frozen");
        assertFalse(MobHeadbangService.isFreezeEligible(
                fakeMob(Pig.class, new FakeMobState(EntityType.PIG, "Petunia"))),
                "named non-villager mob is never frozen");
        assertFalse(MobHeadbangService.isFreezeEligible(
                fakeMob(Pig.class, new FakeMobState(EntityType.PIG, null))));
        assertFalse(MobHeadbangService.isFreezeEligible(null));
    }

    @Test
    void computeFrozenReleaseIsDifferenceAndDoesNotMutateInputs() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        Set<UUID> frozen = new LinkedHashSet<>(List.of(a, b, c));
        Set<UUID> applied = Set.of(b);

        assertEquals(Set.of(a, c), MobHeadbangService.computeFrozenRelease(frozen, applied));
        assertEquals(List.of(a, b, c), List.copyOf(frozen), "frozen input is not mutated");
        assertEquals(Set.of(a, b, c), MobHeadbangService.computeFrozenRelease(frozen, null),
                "null applied releases everything");
        assertEquals(Set.of(a, b, c), MobHeadbangService.computeFrozenRelease(frozen, Set.of()));
        assertTrue(MobHeadbangService.computeFrozenRelease(frozen, Set.of(a, b, c, UUID.randomUUID())).isEmpty(),
                "applied superset releases nothing");
        assertTrue(MobHeadbangService.computeFrozenRelease(null, applied).isEmpty());
        assertTrue(MobHeadbangService.computeFrozenRelease(Set.of(), applied).isEmpty());
        assertTrue(MobHeadbangService.computeFrozenRelease(null, null).isEmpty());
    }

    @Test
    void freezeVillagerManagesTimestampAndSkipsPlayerNoAi() {
        Map<UUID, Long> frozen = new LinkedHashMap<>();
        FakeMobState state = new FakeMobState(EntityType.VILLAGER, "Bob");
        Villager villager = fakeMob(Villager.class, state);

        assertTrue(MobHeadbangService.freezeVillager(villager, frozen, 1000L, true));
        assertFalse(state.ai, "freeze turns AI off");
        assertEquals(1000L, frozen.get(state.id));
        assertEquals(1, state.setAiCalls);

        assertTrue(MobHeadbangService.freezeVillager(villager, frozen, 1500L, true),
                "already frozen mob stays managed");
        assertEquals(1500L, frozen.get(state.id), "last-applied timestamp is refreshed");
        assertEquals(1, state.setAiCalls, "setAI(false) is not repeated while managed");

        FakeMobState traderState = new FakeMobState(EntityType.WANDERING_TRADER, "Trader");
        Map<UUID, Long> frozenWhenDenied = new LinkedHashMap<>();
        assertFalse(MobHeadbangService.freezeVillager(
                fakeMob(WanderingTrader.class, traderState), frozenWhenDenied, 1000L, false),
                "allowNamedVillagers=false never freezes");
        assertTrue(traderState.ai);
        assertEquals(0, traderState.setAiCalls);
        assertTrue(frozenWhenDenied.isEmpty());

        FakeMobState playerNoAi = new FakeMobState(EntityType.VILLAGER, "Bob");
        playerNoAi.ai = false;
        Map<UUID, Long> frozenForNoAi = new LinkedHashMap<>();
        assertFalse(MobHeadbangService.freezeVillager(
                fakeMob(Villager.class, playerNoAi), frozenForNoAi, 1000L, true),
                "player-set NoAI outside management is left unmanaged");
        assertEquals(0, playerNoAi.setAiCalls);
        assertTrue(frozenForNoAi.isEmpty());

        FakeMobState unnamed = new FakeMobState(EntityType.VILLAGER, null);
        assertFalse(MobHeadbangService.freezeVillager(
                fakeMob(Villager.class, unnamed), frozen, 1000L, true),
                "unnamed villager is never frozen");
        assertTrue(unnamed.ai);
    }

    @Test
    void unappliedFrozenVillagersAreReleasedAtTickEnd(@TempDir Path dir) throws Exception {
        LibraryStore store = newStore(dir);
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), store,
                new DirectExecutorService(), new AtomicLong(MONO_T0)::get);
        FakeMobState villagerState = new FakeMobState(EntityType.VILLAGER, "Bob");
        FakeMobState traderState = new FakeMobState(EntityType.WANDERING_TRADER, "Trader");
        Villager villager = fakeMob(Villager.class, villagerState);
        WanderingTrader trader = fakeMob(WanderingTrader.class, traderState);
        service.frozenEntityLookup = id -> {
            if (id.equals(villagerState.id)) return villager;
            if (id.equals(traderState.id)) return trader;
            return null;
        };

        assertTrue(MobHeadbangService.freezeVillager(villager, service.frozenVillagers, MONO_T0, true));
        assertTrue(MobHeadbangService.freezeVillager(trader, service.frozenVillagers, MONO_T0, true));
        assertFalse(villagerState.ai);
        assertFalse(traderState.ai);

        service.releaseUnappliedFrozenVillagers(Set.of(villagerState.id));
        assertFalse(villagerState.ai, "applied this tick stays frozen");
        assertTrue(service.frozenVillagers.containsKey(villagerState.id));
        assertTrue(traderState.ai, "not applied this tick is restored");
        assertFalse(service.frozenVillagers.containsKey(traderState.id));

        service.releaseUnappliedFrozenVillagers(Set.of());
        assertTrue(villagerState.ai);
        assertTrue(service.frozenVillagers.isEmpty());
        service.close();
    }

    @Test
    void closeReleasesAllFrozenVillagers(@TempDir Path dir) throws Exception {
        LibraryStore store = newStore(dir);
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), store,
                new DirectExecutorService(), new AtomicLong(MONO_T0)::get);
        FakeMobState villagerState = new FakeMobState(EntityType.VILLAGER, "Bob");
        FakeMobState traderState = new FakeMobState(EntityType.WANDERING_TRADER, "Trader");
        Villager villager = fakeMob(Villager.class, villagerState);
        WanderingTrader trader = fakeMob(WanderingTrader.class, traderState);
        service.frozenEntityLookup = id -> {
            if (id.equals(villagerState.id)) return villager;
            if (id.equals(traderState.id)) return trader;
            return null;
        };
        assertTrue(MobHeadbangService.freezeVillager(villager, service.frozenVillagers, MONO_T0, true));
        assertTrue(MobHeadbangService.freezeVillager(trader, service.frozenVillagers, MONO_T0, true));

        service.close();

        assertTrue(villagerState.ai, "close restores AI on every frozen villager");
        assertTrue(traderState.ai);
        assertTrue(service.frozenVillagers.isEmpty());
        service.close(); // idempotent
    }

    @Test
    void reloadConfigDisablingNamedVillagersReleasesAllFrozen(@TempDir Path dir) throws Exception {
        LibraryStore store = newStore(dir);
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), store,
                new DirectExecutorService(), new AtomicLong(MONO_T0)::get);
        FakeMobState state = new FakeMobState(EntityType.VILLAGER, "Bob");
        Villager villager = fakeMob(Villager.class, state);
        service.frozenEntityLookup = id -> id.equals(state.id) ? villager : null;
        assertTrue(MobHeadbangService.freezeVillager(villager, service.frozenVillagers, MONO_T0, true));

        service.reloadConfig(masterConfig(dir, true, true, 0.62, 90, null));
        assertFalse(state.ai, "reload keeping allow=true keeps the freeze");
        assertFalse(service.frozenVillagers.isEmpty());

        service.reloadConfig(masterConfig(dir, true, false, 0.62, 90, null));
        assertTrue(state.ai, "reload to allow=false releases and restores AI");
        assertTrue(service.frozenVillagers.isEmpty());
        service.close();
    }

    @Test
    void emptyAndNoEligibleTicksReleaseFrozenVillagers(@TempDir Path dir) throws Exception {
        LibraryStore store = newStore(dir);
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), store,
                new DirectExecutorService(), new AtomicLong(MONO_T0)::get);
        FakeMobState state = new FakeMobState(EntityType.VILLAGER, "Bob");
        Villager villager = fakeMob(Villager.class, state);
        service.frozenEntityLookup = id -> id.equals(state.id) ? villager : null;

        assertTrue(MobHeadbangService.freezeVillager(villager, service.frozenVillagers, MONO_T0, true));
        service.tickMainThread(List.of(), SESSION_EPOCH);
        assertTrue(state.ai, "empty-session early return releases frozen villagers");
        assertTrue(service.frozenVillagers.isEmpty());

        assertTrue(MobHeadbangService.freezeVillager(villager, service.frozenVillagers, MONO_T0 + 100L, true));
        service.tickMainThread(null, SESSION_EPOCH);
        assertTrue(state.ai, "null-session early return releases frozen villagers");
        assertTrue(service.frozenVillagers.isEmpty());

        assertTrue(MobHeadbangService.freezeVillager(villager, service.frozenVillagers, MONO_T0 + 200L, true));
        service.tickMainThread(
                List.of(pausedPlacedSession("ses_paused", UUID.randomUUID())), SESSION_EPOCH);
        assertTrue(state.ai, "no-eligible-session early return releases frozen villagers");
        assertTrue(service.frozenVillagers.isEmpty());
        service.close();
    }

    // ---------- B-260 rev5: frozen direct rotation, re-freeze, exception safety ----------

    @Test
    void frozenVillagerUsesSetRotationWithBodyYawAndClampedPitchWithoutLookAt(@TempDir Path dir) throws Exception {
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), newStore(dir),
                new DirectExecutorService(), new AtomicLong(MONO_T0)::get);
        UUID id = UUID.fromString("11111111-2222-3333-4444-555555555555");
        FakeMobState state = new FakeMobState(id, EntityType.VILLAGER, "Bob");
        World world = fakeWorld(fakeBlock(true));
        placeMob(state, world, 0.5, 64.5, 0.5, 35.0f, -10.0f);
        Villager villager = fakeMob(Villager.class, state);
        service.frozenVillagers.put(id, MONO_T0);
        state.ai = false;

        MobHeadbangBeatAnalysis.BeatView beat = MobHeadbangBeatAnalysis.fallback(125L);
        MobHeadbangChoreography.Pose pose = MobHeadbangChoreography.pose(
                MobHeadbangChoreography.MobGroup.HUMANOID, beat, beat.posMs(), id, 0.0);
        float expectedPitch = Math.max(-40.0f, Math.min(40.0f, pose.pitchDeg()));
        assertTrue(Math.abs(pose.yawOffsetDeg()) > 1.0f,
                "fixed fixture must produce a non-trivial yaw offset, got " + pose.yawOffsetDeg());
        assertTrue(Math.abs(expectedPitch) > 1.0f, "fixed fixture must produce a non-trivial pitch");

        service.applyHeadbang(villager, beat, 0.0, MONO_T0 + 50L);

        assertEquals(1, state.setRotationCalls, "frozen mob receives setRotation directly");
        assertEquals(35.0f, state.lastRotationYaw, 0.0f, "body yaw is passed unchanged (no yaw offset)");
        assertEquals(expectedPitch, state.lastRotationPitch, 1e-4f);
        assertEquals(0, state.lookAtCalls, "frozen mob must not be driven via lookAt (LookControl is stopped)");
        float wouldBeLookYaw = MobHeadbangService.computeTargetYaw(35.0f, pose.yawOffsetDeg());
        assertTrue(Math.abs(state.lastRotationYaw - wouldBeLookYaw) > 1.0f,
                "yaw offset must not be applied to frozen mobs");
        service.close();
    }

    @Test
    void frozenVillagerWithNonFiniteBodyYawFallsBackToEyeYawThenZero(@TempDir Path dir) throws Exception {
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), newStore(dir),
                new DirectExecutorService(), new AtomicLong(MONO_T0)::get);
        MobHeadbangBeatAnalysis.BeatView beat = MobHeadbangBeatAnalysis.fallback(125L);

        FakeMobState eyeState = new FakeMobState(EntityType.VILLAGER, "Bob");
        World world = fakeWorld(fakeBlock(true));
        placeMob(eyeState, world, 0.5, 64.5, 0.5, Float.NaN, 77.0f);
        service.frozenVillagers.put(eyeState.id, MONO_T0);
        service.applyHeadbang(fakeMob(Villager.class, eyeState), beat, 0.0, MONO_T0);
        assertEquals(77.0f, eyeState.lastRotationYaw, 0.0f, "finite eye yaw is the fallback");

        FakeMobState zeroState = new FakeMobState(EntityType.VILLAGER, "Bob");
        placeMob(zeroState, world, 0.5, 64.5, 0.5, Float.POSITIVE_INFINITY, Float.NaN);
        service.frozenVillagers.put(zeroState.id, MONO_T0);
        service.applyHeadbang(fakeMob(Villager.class, zeroState), beat, 0.0, MONO_T0);
        assertEquals(0.0f, zeroState.lastRotationYaw, 0.0f, "both non-finite falls back to 0 (no IllegalArgumentException)");
        service.close();
    }

    @Test
    void nonFrozenPigUsesLookAtAndNotSetRotationViaStep(@TempDir Path dir) throws Exception {
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), newStore(dir),
                new DirectExecutorService(), new AtomicLong(MONO_T0)::get);
        UUID id = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
        FakeMobState state = new FakeMobState(id, EntityType.PIG, null);
        World world = fakeWorld(fakeBlock(true));
        placeMob(state, world, 0.5, 64.5, 0.5, 20.0f, 20.0f);
        Pig pig = fakeMob(Pig.class, state);
        MobHeadbangBeatAnalysis.BeatView beat = MobHeadbangBeatAnalysis.fallback(125L);
        Set<UUID> applied = new HashSet<>();

        boolean appliedResult = service.applyHeadbangStep(pig, beat, 0.0, MONO_T0, true,
                true, world, 0.5, 64.5, 0.5, 24.0 * 24.0,
                new MobHeadbangFilter.EligibilityOptions(false, true),
                EnumSet.allOf(MobHeadbangChoreography.MobGroup.class), applied);

        assertTrue(appliedResult);
        assertEquals(1, state.lookAtCalls);
        assertEquals(0, state.setRotationCalls, "non-frozen mob keeps the lookAt path");
        assertTrue(state.ai, "non-villager mob is never frozen");
        assertEquals(0, state.setAiCalls);
        assertTrue(service.frozenVillagers.isEmpty());
        assertTrue(applied.isEmpty(), "only freeze-managed mobs are recorded as applied");
        MobHeadbangChoreography.Pose pose = MobHeadbangChoreography.pose(
                MobHeadbangChoreography.MobGroup.QUAD, beat, beat.posMs(), id, 0.0);
        float clampedPitch = Math.max(-40.0f, Math.min(40.0f, pose.pitchDeg()));
        // yaw-zero fallback: lookAt yaw = current body yaw only (B-260 plan §3.5 rev6).
        // The choreography pose still computes a non-trivial yaw offset, but the service
        // must not apply it; this pins the fallback so re-adding the offset fails here.
        float lookYaw = MobHeadbangService.computeTargetYaw(20.0f, 0.0f);
        assertEquals(20.0f, lookYaw, 0.0f, "yaw-zero fallback: lookAt yaw is the current body yaw");
        assertTrue(Math.abs(pose.yawOffsetDeg()) > 1.0f,
                "fixed fixture must produce a non-trivial yaw offset, got " + pose.yawOffsetDeg());
        float offsetTargetYaw = MobHeadbangService.computeTargetYaw(20.0f, pose.yawOffsetDeg());
        assertTrue(Math.abs(offsetTargetYaw - lookYaw) >= 1.0f,
                "yaw-zero fallback target must differ from the yaw-offset target by >= 1deg: "
                        + offsetTargetYaw + " vs " + lookYaw);
        double[] expected = MobHeadbangService.lookTarget(0.5, 66.12, 0.5, lookYaw, clampedPitch);
        assertNotNull(state.lastLookAt);
        assertEquals(expected[0], state.lastLookAt[0], 1e-6);
        assertEquals(expected[1], state.lastLookAt[1], 1e-6);
        assertEquals(expected[2], state.lastLookAt[2], 1e-6);
        assertEquals(60.0, state.lastLookAt[3], 0.0);
        assertEquals(45.0, state.lastLookAt[4], 0.0);
        service.close();
    }

    @Test
    void managedVillagerIsReFrozenWhenHasAiReturnsTrue() {
        Map<UUID, Long> frozen = new LinkedHashMap<>();
        FakeMobState state = new FakeMobState(EntityType.VILLAGER, "Bob");
        Villager villager = fakeMob(Villager.class, state);

        assertTrue(MobHeadbangService.freezeVillager(villager, frozen, 1000L, true));
        assertFalse(state.ai);
        assertEquals(1, state.setAiCalls);

        state.ai = true; // externally re-enabled while managed
        assertTrue(MobHeadbangService.freezeVillager(villager, frozen, 1500L, true));
        assertFalse(state.ai, "managed mob whose AI came back is frozen again");
        assertEquals(2, state.setAiCalls);
        assertEquals(1500L, frozen.get(state.id));

        assertTrue(MobHeadbangService.freezeVillager(villager, frozen, 2000L, true));
        assertEquals(2, state.setAiCalls, "still-NoAI managed mob only refreshes the timestamp");
        assertEquals(2000L, frozen.get(state.id));
    }

    @Test
    void freezeVillagerSetAiFailureReturnsFalseWithoutRegisteringOrRefreshing() {
        FakeMobState fresh = new FakeMobState(EntityType.VILLAGER, "Bob");
        fresh.throwOnSetAiFalse = true;
        Map<UUID, Long> frozen = new LinkedHashMap<>();
        assertFalse(MobHeadbangService.freezeVillager(
                fakeMob(Villager.class, fresh), frozen, 1000L, true));
        assertTrue(frozen.isEmpty(), "failed freeze of a new mob does not register it");
        assertTrue(fresh.ai, "failed setAI(false) leaves the AI flag unchanged");
        assertEquals(1, fresh.setAiCalls, "the failing setAI(false) was attempted once");

        FakeMobState managed = new FakeMobState(EntityType.VILLAGER, "Bob");
        managed.ai = true; // externally re-enabled while managed
        managed.throwOnSetAiFalse = true;
        Map<UUID, Long> managedFrozen = new LinkedHashMap<>();
        managedFrozen.put(managed.id, 1000L);
        assertFalse(MobHeadbangService.freezeVillager(
                fakeMob(Villager.class, managed), managedFrozen, 1500L, true));
        assertEquals(1000L, managedFrozen.get(managed.id),
                "failed re-freeze keeps the record but does not refresh the timestamp");
        assertTrue(managed.ai);
    }

    @Test
    void releaseSetAiFailureKeepsRecordReleasesOthersAndRetrySucceeds(@TempDir Path dir) throws Exception {
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), newStore(dir),
                new DirectExecutorService(), new AtomicLong(MONO_T0)::get);
        FakeMobState failing = new FakeMobState(EntityType.VILLAGER, "Bob");
        FakeMobState healthy = new FakeMobState(EntityType.WANDERING_TRADER, "Trader");
        Villager failingVillager = fakeMob(Villager.class, failing);
        WanderingTrader healthyTrader = fakeMob(WanderingTrader.class, healthy);
        service.frozenEntityLookup = id -> {
            if (id.equals(failing.id)) return failingVillager;
            if (id.equals(healthy.id)) return healthyTrader;
            return null;
        };
        assertTrue(MobHeadbangService.freezeVillager(failingVillager, service.frozenVillagers, MONO_T0, true));
        assertTrue(MobHeadbangService.freezeVillager(healthyTrader, service.frozenVillagers, MONO_T0, true));

        failing.throwOnSetAiTrue = true;
        service.releaseFrozenVillagers(new LinkedHashSet<>(List.of(failing.id, healthy.id)));
        assertTrue(service.frozenVillagers.containsKey(failing.id),
                "failed release keeps its record for a later retry");
        assertFalse(failing.ai);
        assertTrue(healthy.ai, "other mobs are still released after one failure");
        assertFalse(service.frozenVillagers.containsKey(healthy.id));

        failing.throwOnSetAiTrue = false;
        service.releaseFrozenVillagers(Set.of(failing.id));
        assertTrue(failing.ai, "retry releases the previously failing mob");
        assertTrue(service.frozenVillagers.isEmpty());
        service.close();
    }

    @Test
    void releaseLookupExceptionNullAndInvalidMobOnlyRemoveRecord(@TempDir Path dir) throws Exception {
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), newStore(dir),
                new DirectExecutorService(), new AtomicLong(MONO_T0)::get);
        FakeMobState lookupFails = new FakeMobState(EntityType.VILLAGER, "Bob");
        FakeMobState invalid = new FakeMobState(EntityType.VILLAGER, "Eve");
        FakeMobState missing = new FakeMobState(EntityType.WANDERING_TRADER, "Trader");
        FakeMobState validThrows = new FakeMobState(EntityType.VILLAGER, "Ann");
        Villager lookupVillager = fakeMob(Villager.class, lookupFails);
        Villager invalidVillager = fakeMob(Villager.class, invalid);
        Villager validThrowsVillager = fakeMob(Villager.class, validThrows);
        service.frozenEntityLookup = id -> {
            if (id.equals(lookupFails.id)) {
                throw new RuntimeException("fake lookup failure");
            }
            if (id.equals(invalid.id)) return invalidVillager;
            if (id.equals(validThrows.id)) return validThrowsVillager;
            return null;
        };
        assertTrue(MobHeadbangService.freezeVillager(lookupVillager, service.frozenVillagers, MONO_T0, true));
        assertTrue(MobHeadbangService.freezeVillager(invalidVillager, service.frozenVillagers, MONO_T0, true));
        assertTrue(MobHeadbangService.freezeVillager(validThrowsVillager, service.frozenVillagers, MONO_T0, true));
        service.frozenVillagers.put(missing.id, MONO_T0);
        int lookupCallsAfterFreeze = lookupFails.setAiCalls;
        int invalidCallsAfterFreeze = invalid.setAiCalls;
        int validThrowsCallsAfterFreeze = validThrows.setAiCalls;
        invalid.valid = false;
        validThrows.throwOnIsValid = true;

        service.releaseUnappliedFrozenVillagers(Set.of());

        assertFalse(service.frozenVillagers.containsKey(lookupFails.id));
        assertFalse(service.frozenVillagers.containsKey(invalid.id));
        assertFalse(service.frozenVillagers.containsKey(missing.id),
                "lookup exception / null / invalid entity remove only the record");
        assertEquals(lookupCallsAfterFreeze, lookupFails.setAiCalls,
                "lookup failure must not call setAI");
        assertEquals(invalidCallsAfterFreeze, invalid.setAiCalls,
                "invalid mob must not receive setAI(true)");
        assertTrue(service.frozenVillagers.containsKey(validThrows.id),
                "an isValid() failure keeps the record for a later retry");
        assertEquals(validThrowsCallsAfterFreeze, validThrows.setAiCalls);

        validThrows.throwOnIsValid = false;
        service.releaseUnappliedFrozenVillagers(Set.of());
        assertTrue(validThrows.ai, "retry after isValid recovers releases the mob");
        assertTrue(service.frozenVillagers.isEmpty());
        service.close();
    }

    @Test
    void toCandidateFrozenPreservesOtherExclusionsAndInvulnerableAfterFreezeIsExcluded() {
        FakeMobState state = new FakeMobState(EntityType.VILLAGER, "Bob");
        state.ai = false; // frozen
        Villager villager = fakeMob(Villager.class, state);
        MobHeadbangFilter.EligibilityOptions allowNamed =
                new MobHeadbangFilter.EligibilityOptions(false, true);

        state.invulnerable = true;
        MobHeadbangFilter.MobCandidate invulnerable =
                MobHeadbangService.toCandidate(villager, 4.0, Set.of(state.id));
        assertTrue(invulnerable.hasAi(), "frozen mob still counts as hasAi=true");
        assertTrue(invulnerable.invulnerable(), "invulnerable flag is preserved by the frozen overload");
        assertFalse(MobHeadbangFilter.isEligible(invulnerable, allowNamed),
                "a mob invulnerable after freezing is excluded");

        state.invulnerable = false;
        NamespacedKey denied = NamespacedKey.fromString("fugu-raid:npc");
        assertNotNull(denied);
        state.pdcKeys = Set.of(denied);
        MobHeadbangFilter.MobCandidate pdcCandidate =
                MobHeadbangService.toCandidate(villager, 4.0, Set.of(state.id));
        assertTrue(pdcCandidate.hasAi());
        assertTrue(pdcCandidate.pdcKeysAndNamespaces().contains("fugu-raid"),
                "PDC tokens are preserved by the frozen overload");
        assertFalse(MobHeadbangFilter.isEligible(pdcCandidate, allowNamed),
                "denied PDC token still excludes a frozen mob");

        state.pdcKeys = Set.of();
        state.scoreboardTags = Set.of("trader");
        MobHeadbangFilter.MobCandidate tagged =
                MobHeadbangService.toCandidate(villager, 4.0, Set.of(state.id));
        assertTrue(tagged.scoreboardTags().contains("trader"));
        assertFalse(MobHeadbangFilter.isEligible(tagged, allowNamed),
                "denied scoreboard tag still excludes a frozen mob");

        state.scoreboardTags = Set.of();
        state.leashed = true;
        MobHeadbangFilter.MobCandidate leashed =
                MobHeadbangService.toCandidate(villager, 4.0, Set.of(state.id));
        assertTrue(leashed.leashed());
        assertFalse(MobHeadbangFilter.isEligible(leashed, allowNamed),
                "leashed still excludes a frozen mob");
    }

    @Test
    void extractedStepFreezesAppliesSetRotationRecordsAndReleasesWhenUnapplied(@TempDir Path dir) throws Exception {
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), newStore(dir),
                new DirectExecutorService(), new AtomicLong(MONO_T0)::get);
        FakeMobState state = new FakeMobState(EntityType.VILLAGER, "Bob");
        World world = fakeWorld(fakeBlock(true));
        placeMob(state, world, 0.5, 64.5, 0.5, 30.0f, -5.0f);
        Villager villager = fakeMob(Villager.class, state);
        service.frozenEntityLookup = id -> id.equals(state.id) ? villager : null;
        MobHeadbangBeatAnalysis.BeatView beat = MobHeadbangBeatAnalysis.fallback(125L);
        MobHeadbangFilter.EligibilityOptions options =
                new MobHeadbangFilter.EligibilityOptions(false, true);
        Set<MobHeadbangChoreography.MobGroup> allGroups =
                EnumSet.allOf(MobHeadbangChoreography.MobGroup.class);
        Set<UUID> applied = new HashSet<>();

        boolean result = service.applyHeadbangStep(villager, beat, 0.0, MONO_T0, true,
                true, world, 0.5, 64.5, 0.5, 24.0 * 24.0, options, allGroups, applied);

        assertTrue(result, "revalidated named villager is applied");
        assertFalse(state.ai, "step freezes the villager before applying");
        assertEquals(1, state.setRotationCalls);
        assertEquals(30.0f, state.lastRotationYaw, 0.0f);
        assertEquals(0, state.lookAtCalls);
        assertTrue(applied.contains(state.id), "successful application is recorded after applyHeadbang");
        assertTrue(service.frozenVillagers.containsKey(state.id));

        service.releaseUnappliedFrozenVillagers(Set.of());
        assertTrue(state.ai, "a tick that does not apply the mob releases the freeze");
        assertTrue(service.frozenVillagers.isEmpty());

        // Re-freeze, then a tick where the step is gated out: no application, release follows.
        assertTrue(MobHeadbangService.freezeVillager(villager, service.frozenVillagers, MONO_T0 + 100L, true));
        Set<UUID> gatedApplied = new HashSet<>();
        boolean gated = service.applyHeadbangStep(villager, beat, 0.0, MONO_T0 + 100L, true,
                true, world, 0.5, 64.5, 0.5, 24.0 * 24.0, options, Set.of(), gatedApplied);
        assertFalse(gated, "empty enabled-group set fails closed in the extracted step");
        assertEquals(1, state.setRotationCalls, "gated-out mob is not applied again");
        assertTrue(gatedApplied.isEmpty());
        service.releaseUnappliedFrozenVillagers(gatedApplied);
        assertTrue(state.ai);
        assertTrue(service.frozenVillagers.isEmpty());
        service.close();
    }

    @Test
    void applyFailureAfterFreezeIsReleasedThroughFinallyPath(@TempDir Path dir) throws Exception {
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), newStore(dir),
                new DirectExecutorService(), new AtomicLong(MONO_T0)::get);
        FakeMobState state = new FakeMobState(EntityType.VILLAGER, "Bob");
        World world = fakeWorld(fakeBlock(true));
        placeMob(state, world, 0.5, 64.5, 0.5, 10.0f, 10.0f);
        Villager villager = fakeMob(Villager.class, state);
        service.frozenEntityLookup = id -> id.equals(state.id) ? villager : null;
        state.throwOnSetRotation = true;
        MobHeadbangBeatAnalysis.BeatView beat = MobHeadbangBeatAnalysis.fallback(125L);
        Set<UUID> applied = new HashSet<>();

        assertThrows(RuntimeException.class, () -> {
            try {
                service.applyHeadbangStep(villager, beat, 0.0, MONO_T0, true,
                        true, world, 0.5, 64.5, 0.5, 24.0 * 24.0,
                        new MobHeadbangFilter.EligibilityOptions(false, true),
                        EnumSet.allOf(MobHeadbangChoreography.MobGroup.class), applied);
            } finally {
                service.releaseUnappliedFrozenVillagers(applied);
            }
        });

        assertFalse(applied.contains(state.id),
                "appliedThisTick is recorded only after applyHeadbang succeeds");
        assertTrue(state.ai, "finally-path release restores AI after an apply failure");
        assertTrue(service.frozenVillagers.isEmpty());
        service.close();
    }

    @Test
    void closeShutsDownExecutorAndReleasesOthersEvenWhenOneReleaseFails(@TempDir Path dir) throws Exception {
        DirectExecutorService executor = new DirectExecutorService();
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), newStore(dir),
                executor, new AtomicLong(MONO_T0)::get);
        FakeMobState failing = new FakeMobState(EntityType.VILLAGER, "Bob");
        FakeMobState healthy = new FakeMobState(EntityType.WANDERING_TRADER, "Trader");
        Villager failingVillager = fakeMob(Villager.class, failing);
        WanderingTrader healthyTrader = fakeMob(WanderingTrader.class, healthy);
        service.frozenEntityLookup = id -> {
            if (id.equals(failing.id)) return failingVillager;
            if (id.equals(healthy.id)) return healthyTrader;
            return null;
        };
        assertTrue(MobHeadbangService.freezeVillager(failingVillager, service.frozenVillagers, MONO_T0, true));
        assertTrue(MobHeadbangService.freezeVillager(healthyTrader, service.frozenVillagers, MONO_T0, true));
        failing.throwOnSetAiTrue = true;

        service.close();

        assertTrue(executor.isShutdown(), "close reaches executor shutdown despite the failing release");
        assertTrue(healthy.ai, "close still releases healthy mobs");
        assertFalse(service.frozenVillagers.containsKey(healthy.id));
        assertTrue(service.frozenVillagers.containsKey(failing.id),
                "failed release record is retained across close for retry");

        failing.throwOnSetAiTrue = false;
        service.close(); // idempotent; retries the retained release
        assertTrue(failing.ai);
        assertTrue(service.frozenVillagers.isEmpty());
    }

    // ---------- B-260b: frozen-NoAI PDC marker + load/unload recovery ----------

    @Test
    void frozenNoAiMarkerKeyIsFugujukeboxByteOne() {
        assertEquals("fugujukebox", MobHeadbangService.PDC_FROZEN_NOAI_NAMESPACE);
        assertEquals("headbang_frozen_noai", MobHeadbangService.PDC_FROZEN_NOAI_KEY);
        assertEquals("fugujukebox:headbang_frozen_noai", MobHeadbangService.FROZEN_NOAI_KEY.asString());
    }

    @Test
    void freezeWritesMarkerThenTurnsAiOff() {
        Map<UUID, Long> frozen = new LinkedHashMap<>();
        FakeMobState state = new FakeMobState(EntityType.VILLAGER, "Bob");
        Villager villager = fakeMob(Villager.class, state);

        assertTrue(MobHeadbangService.freezeVillager(villager, frozen, 1000L, true));
        assertFalse(state.ai, "freeze turns AI off");
        assertTrue(hasFrozenMarker(state), "marker BYTE 1 is written for crash/unload recovery");
        assertEquals(Byte.valueOf((byte) 1), state.pdcValues.get(MobHeadbangService.FROZEN_NOAI_KEY));
        assertEquals(1000L, frozen.get(state.id));
    }

    @Test
    void markerWriteFailureLeavesMobUnfrozenAndUnrecorded() {
        Map<UUID, Long> frozen = new LinkedHashMap<>();
        FakeMobState state = new FakeMobState(EntityType.VILLAGER, "Bob");
        state.throwOnPdcSet = true;
        Villager villager = fakeMob(Villager.class, state);

        assertFalse(MobHeadbangService.freezeVillager(villager, frozen, 1000L, true));
        assertTrue(state.ai, "AI stays on when the marker cannot be written");
        assertEquals(0, state.setAiCalls, "setAI(false) is never attempted without a marker");
        assertFalse(hasFrozenMarker(state));
        assertTrue(frozen.isEmpty());
    }

    @Test
    void setAiFalseFailureRollsBackMarkerAndDoesNotRecord() {
        Map<UUID, Long> frozen = new LinkedHashMap<>();
        FakeMobState state = new FakeMobState(EntityType.VILLAGER, "Bob");
        state.throwOnSetAiFalse = true;
        Villager villager = fakeMob(Villager.class, state);

        assertFalse(MobHeadbangService.freezeVillager(villager, frozen, 1000L, true));
        assertTrue(state.ai);
        assertFalse(hasFrozenMarker(state), "marker is rolled back when setAI(false) fails");
        assertTrue(state.pdcRemoveCalls >= 1, "rollback removes the marker");
        assertTrue(frozen.isEmpty());
    }

    @Test
    void managedRefreezeRestoresMarkerAfterExternalAiReEnabled() {
        Map<UUID, Long> frozen = new LinkedHashMap<>();
        FakeMobState state = new FakeMobState(EntityType.VILLAGER, "Bob");
        Villager villager = fakeMob(Villager.class, state);
        assertTrue(MobHeadbangService.freezeVillager(villager, frozen, 1000L, true));
        assertTrue(hasFrozenMarker(state));

        state.pdcValues.remove(MobHeadbangService.FROZEN_NOAI_KEY); // marker lost externally
        state.ai = true; // AI externally re-enabled while managed
        assertTrue(MobHeadbangService.freezeVillager(villager, frozen, 1500L, true));
        assertFalse(state.ai, "managed mob is frozen again");
        assertTrue(hasFrozenMarker(state), "re-freeze re-writes the marker");
        assertEquals(1500L, frozen.get(state.id));

        state.ai = true; // externally re-enabled again
        state.throwOnPdcSet = true;
        assertFalse(MobHeadbangService.freezeVillager(villager, frozen, 2000L, true),
                "marker write failure blocks re-freeze");
        assertTrue(state.ai, "AI untouched when the marker cannot be re-written");
        assertEquals(1500L, frozen.get(state.id), "failed re-freeze does not refresh the timestamp");
    }

    @Test
    void unappliedReleaseEmptyTickReloadOffAndCloseRemoveMarker(@TempDir Path dir) throws Exception {
        LibraryStore store = newStore(dir);
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), store,
                new DirectExecutorService(), new AtomicLong(MONO_T0)::get);
        FakeMobState state = new FakeMobState(EntityType.VILLAGER, "Bob");
        Villager villager = fakeMob(Villager.class, state);
        service.frozenEntityLookup = id -> id.equals(state.id) ? villager : null;

        // Normal (unapplied) release.
        assertTrue(MobHeadbangService.freezeVillager(villager, service.frozenVillagers, MONO_T0, true));
        assertTrue(hasFrozenMarker(state));
        service.releaseUnappliedFrozenVillagers(Set.of());
        assertTrue(state.ai);
        assertFalse(hasFrozenMarker(state), "release removes the marker after setAI(true)");
        assertTrue(service.frozenVillagers.isEmpty());

        // Empty tick.
        assertTrue(MobHeadbangService.freezeVillager(villager, service.frozenVillagers, MONO_T0 + 100L, true));
        service.tickMainThread(List.of(), SESSION_EPOCH);
        assertTrue(state.ai, "empty tick releases");
        assertFalse(hasFrozenMarker(state));
        assertTrue(service.frozenVillagers.isEmpty());

        // reloadConfig with named villagers disabled.
        assertTrue(MobHeadbangService.freezeVillager(villager, service.frozenVillagers, MONO_T0 + 200L, true));
        service.reloadConfig(masterConfig(dir, true, false, 0.62, 90, null));
        assertTrue(state.ai, "reload OFF releases");
        assertFalse(hasFrozenMarker(state));
        assertTrue(service.frozenVillagers.isEmpty());

        // close().
        assertTrue(MobHeadbangService.freezeVillager(villager, service.frozenVillagers, MONO_T0 + 300L, true));
        service.close();
        assertTrue(state.ai, "close releases");
        assertFalse(hasFrozenMarker(state));
        assertTrue(service.frozenVillagers.isEmpty());
    }

    @Test
    void releaseSetAiAndMarkerRemovalFailuresKeepRecordAndRetry(@TempDir Path dir) throws Exception {
        LibraryStore store = newStore(dir);
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), store,
                new DirectExecutorService(), new AtomicLong(MONO_T0)::get);
        FakeMobState state = new FakeMobState(EntityType.VILLAGER, "Bob");
        Villager villager = fakeMob(Villager.class, state);
        service.frozenEntityLookup = id -> id.equals(state.id) ? villager : null;
        assertTrue(MobHeadbangService.freezeVillager(villager, service.frozenVillagers, MONO_T0, true));

        state.throwOnPdcRemove = true;
        service.releaseUnappliedFrozenVillagers(Set.of());
        assertTrue(state.ai, "setAI(true) already succeeded");
        assertTrue(hasFrozenMarker(state), "marker-removal failure keeps the marker");
        assertTrue(service.frozenVillagers.containsKey(state.id),
                "record kept so the next tick retries marker removal");

        state.throwOnPdcRemove = false;
        state.throwOnSetAiTrue = true;
        service.releaseUnappliedFrozenVillagers(Set.of());
        assertTrue(hasFrozenMarker(state), "setAI(true) failure keeps the marker");
        assertTrue(service.frozenVillagers.containsKey(state.id), "setAI(true) failure keeps the record");

        state.throwOnSetAiTrue = false;
        service.releaseUnappliedFrozenVillagers(Set.of());
        assertTrue(state.ai);
        assertFalse(hasFrozenMarker(state), "retry finally removes the marker");
        assertTrue(service.frozenVillagers.isEmpty());
        service.close();
    }

    @Test
    void releaseOfUnresolvableOrInvalidMobRemovesRecordOnlyAndKeepsMarker(@TempDir Path dir) throws Exception {
        LibraryStore store = newStore(dir);
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), store,
                new DirectExecutorService(), new AtomicLong(MONO_T0)::get);
        FakeMobState missing = new FakeMobState(EntityType.WANDERING_TRADER, "Trader");
        FakeMobState invalid = new FakeMobState(EntityType.VILLAGER, "Eve");
        WanderingTrader missingTrader = fakeMob(WanderingTrader.class, missing);
        Villager invalidVillager = fakeMob(Villager.class, invalid);
        assertTrue(MobHeadbangService.freezeVillager(missingTrader, service.frozenVillagers, MONO_T0, true));
        assertTrue(MobHeadbangService.freezeVillager(invalidVillager, service.frozenVillagers, MONO_T0, true));
        int invalidCallsAfterFreeze = invalid.setAiCalls;
        invalid.valid = false;
        service.frozenEntityLookup = id -> id.equals(invalid.id) ? invalidVillager : null;

        service.releaseUnappliedFrozenVillagers(Set.of());

        assertFalse(service.frozenVillagers.containsKey(missing.id));
        assertFalse(service.frozenVillagers.containsKey(invalid.id));
        assertTrue(hasFrozenMarker(missing), "unresolvable mob keeps its marker for load-time recovery");
        assertTrue(hasFrozenMarker(invalid), "invalid mob keeps its marker for load-time recovery");
        assertFalse(missing.ai);
        assertFalse(invalid.ai);
        assertEquals(invalidCallsAfterFreeze, invalid.setAiCalls, "invalid mob receives no setAI call");
        service.close();
    }

    @Test
    void recoverLoadedEntitiesRestoresMarkedMobDropsStaleRecordAndSparesUnmarked(@TempDir Path dir) throws Exception {
        LibraryStore store = newStore(dir);
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), store,
                new DirectExecutorService(), new AtomicLong(MONO_T0)::get);
        FakeMobState marked = new FakeMobState(EntityType.VILLAGER, "Bob");
        marked.ai = false;
        marked.pdcValues.put(MobHeadbangService.FROZEN_NOAI_KEY, (byte) 1);
        Villager markedVillager = fakeMob(Villager.class, marked);
        service.frozenVillagers.put(marked.id, MONO_T0); // stale record from before unload/crash

        FakeMobState playerNoAi = new FakeMobState(EntityType.VILLAGER, "Eve");
        playerNoAi.ai = false; // player-set NoAI: no marker
        Villager playerVillager = fakeMob(Villager.class, playerNoAi);

        FakeMobState healthy = new FakeMobState(EntityType.WANDERING_TRADER, "Trader");
        healthy.ai = true;
        WanderingTrader healthyTrader = fakeMob(WanderingTrader.class, healthy);

        service.recoverLoadedEntities(List.of(markedVillager, playerVillager, healthyTrader));

        assertTrue(marked.ai, "marked mob gets AI restored on load");
        assertFalse(hasFrozenMarker(marked), "marker removed on recovery");
        assertFalse(service.frozenVillagers.containsKey(marked.id), "stale record dropped on recovery");
        assertFalse(playerNoAi.ai, "player-set NoAI without marker is untouched");
        assertEquals(0, playerNoAi.setAiCalls);
        assertTrue(healthy.ai);
        assertEquals(0, healthy.setAiCalls, "unmarked AI-on mob is untouched");

        service.recoverLoadedEntities(null); // tolerated
        service.recoverLoadedEntities(List.of());
        FakeMobState second = new FakeMobState(EntityType.VILLAGER, "Ann");
        second.ai = false;
        second.pdcValues.put(MobHeadbangService.FROZEN_NOAI_KEY, (byte) 1);
        service.recoverLoadedEntities(Arrays.asList(null, fakeMob(Villager.class, second)));
        assertTrue(second.ai, "null elements are skipped and later mobs still recover");
        service.close();
    }

    @Test
    void recoverLoadedEntitiesSetAiFailureKeepsMarkerAndProcessesOthers(@TempDir Path dir) throws Exception {
        LibraryStore store = newStore(dir);
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), store,
                new DirectExecutorService(), new AtomicLong(MONO_T0)::get);
        FakeMobState failing = new FakeMobState(EntityType.VILLAGER, "Bob");
        failing.ai = false;
        failing.pdcValues.put(MobHeadbangService.FROZEN_NOAI_KEY, (byte) 1);
        failing.throwOnSetAiTrue = true;
        Villager failingVillager = fakeMob(Villager.class, failing);
        service.frozenVillagers.put(failing.id, MONO_T0);

        FakeMobState healthy = new FakeMobState(EntityType.WANDERING_TRADER, "Trader");
        healthy.ai = false;
        healthy.pdcValues.put(MobHeadbangService.FROZEN_NOAI_KEY, (byte) 1);
        WanderingTrader healthyTrader = fakeMob(WanderingTrader.class, healthy);
        service.frozenVillagers.put(healthy.id, MONO_T0);

        service.recoverLoadedEntities(List.of(failingVillager, healthyTrader));

        assertFalse(failing.ai, "failed setAI(true) leaves AI off");
        assertTrue(hasFrozenMarker(failing), "failure keeps the marker for the next retry");
        assertTrue(service.frozenVillagers.containsKey(failing.id), "failure keeps the record for a retry");
        assertTrue(healthy.ai, "later mobs still recover after an earlier failure");
        assertFalse(hasFrozenMarker(healthy));
        assertFalse(service.frozenVillagers.containsKey(healthy.id));
        service.close();
    }

    @Test
    void recoverUnloadingEntitiesRestoresMarkedSparesUnmarkedAndKeepsMarkerOnFailure(@TempDir Path dir) throws Exception {
        LibraryStore store = newStore(dir);
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), store,
                new DirectExecutorService(), new AtomicLong(MONO_T0)::get);
        FakeMobState failing = new FakeMobState(EntityType.VILLAGER, "Bob");
        failing.ai = false;
        failing.pdcValues.put(MobHeadbangService.FROZEN_NOAI_KEY, (byte) 1);
        failing.throwOnSetAiTrue = true;
        Villager failingVillager = fakeMob(Villager.class, failing);
        service.frozenVillagers.put(failing.id, MONO_T0);

        FakeMobState marked = new FakeMobState(EntityType.WANDERING_TRADER, "Trader");
        marked.ai = false;
        marked.pdcValues.put(MobHeadbangService.FROZEN_NOAI_KEY, (byte) 1);
        WanderingTrader markedTrader = fakeMob(WanderingTrader.class, marked);
        service.frozenVillagers.put(marked.id, MONO_T0);

        FakeMobState playerNoAi = new FakeMobState(EntityType.VILLAGER, "Eve");
        playerNoAi.ai = false;
        Villager playerVillager = fakeMob(Villager.class, playerNoAi);

        service.recoverUnloadingEntities(List.of(failingVillager, markedTrader, playerVillager));

        assertFalse(failing.ai);
        assertTrue(hasFrozenMarker(failing), "unload failure keeps the marker in the saved entity");
        assertTrue(marked.ai, "marked mob is restored before unload so NoAI is not persisted");
        assertFalse(hasFrozenMarker(marked));
        assertFalse(service.frozenVillagers.containsKey(marked.id),
                "unload recovery drops the management record");
        assertFalse(playerNoAi.ai, "unmarked player NoAI is untouched on unload");
        assertEquals(0, playerNoAi.setAiCalls);
        assertFalse(hasFrozenMarker(playerNoAi));
        service.close();
    }

    @Test
    void markedFrozenVillagerStaysEligibleThroughCandidateAndFilter() {
        Map<UUID, Long> frozen = new LinkedHashMap<>();
        FakeMobState state = new FakeMobState(EntityType.VILLAGER, "Bob");
        Villager villager = fakeMob(Villager.class, state);
        assertTrue(MobHeadbangService.freezeVillager(villager, frozen, 1000L, true));
        assertFalse(state.ai);
        assertTrue(hasFrozenMarker(state));

        MobHeadbangFilter.MobCandidate candidate =
                MobHeadbangService.toCandidate(villager, 4.0, frozen.keySet());
        assertTrue(candidate.hasAi(), "freeze-managed marked mob counts as hasAi=true");
        assertTrue(candidate.pdcKeysAndNamespaces().contains("fugujukebox"),
                "marker namespace appears in candidate PDC tokens");
        assertTrue(candidate.pdcKeysAndNamespaces().contains("fugujukebox:headbang_frozen_noai"),
                "marker full key appears in candidate PDC tokens");
        MobHeadbangFilter.EligibilityOptions allowNamed =
                new MobHeadbangFilter.EligibilityOptions(false, true);
        assertTrue(MobHeadbangFilter.isEligible(candidate, allowNamed),
                "fugujukebox marker namespace is not a deny token: marked frozen mob stays eligible");
    }

    // ---------- B-260b patrol-A P2: PDC get/remove failures, managed marker loss, injected key ----------

    @Test
    void recoverLoadedEntitiesPdcGetFailureTreatsMarkedMobAsUnmarkedAndSparesPlayerNoAi(@TempDir Path dir) throws Exception {
        LibraryStore store = newStore(dir);
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), store,
                new DirectExecutorService(), new AtomicLong(MONO_T0)::get);
        FakeMobState marked = new FakeMobState(EntityType.VILLAGER, "Bob");
        marked.ai = false;
        marked.pdcValues.put(MobHeadbangService.FROZEN_NOAI_KEY, (byte) 1);
        marked.throwOnPdcGet = true; // marker read throws -> treated as "no marker"
        Villager markedVillager = fakeMob(Villager.class, marked);
        service.frozenVillagers.put(marked.id, MONO_T0);

        FakeMobState playerNoAi = new FakeMobState(EntityType.VILLAGER, "Eve");
        playerNoAi.ai = false; // player-set NoAI without a marker
        Villager playerVillager = fakeMob(Villager.class, playerNoAi);

        service.recoverLoadedEntities(List.of(markedVillager, playerVillager));

        assertFalse(marked.ai, "marker-read failure leaves AI untouched (treated as unmarked)");
        assertEquals(0, marked.setAiCalls, "setAI is never called when the marker cannot be read");
        assertTrue(hasFrozenMarker(marked), "existing marker is preserved (map is read directly)");
        assertTrue(service.frozenVillagers.containsKey(marked.id), "record is preserved for a later retry");
        assertFalse(playerNoAi.ai, "player-set NoAI without marker is untouched");
        assertEquals(0, playerNoAi.setAiCalls);

        marked.throwOnPdcGet = false;
        service.recoverLoadedEntities(List.of(markedVillager, playerVillager));
        assertTrue(marked.ai, "retry after the read failure clears still recovers the marked mob");
        assertFalse(hasFrozenMarker(marked));
        assertFalse(service.frozenVillagers.containsKey(marked.id));
        assertFalse(playerNoAi.ai);
        assertEquals(0, playerNoAi.setAiCalls);
        service.close();
    }

    @Test
    void recoverUnloadingEntitiesPdcGetFailureTreatsMarkedMobAsUnmarkedAndSparesPlayerNoAi(@TempDir Path dir) throws Exception {
        LibraryStore store = newStore(dir);
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), store,
                new DirectExecutorService(), new AtomicLong(MONO_T0)::get);
        FakeMobState marked = new FakeMobState(EntityType.VILLAGER, "Bob");
        marked.ai = false;
        marked.pdcValues.put(MobHeadbangService.FROZEN_NOAI_KEY, (byte) 1);
        marked.throwOnPdcGet = true; // marker read throws -> treated as "no marker"
        Villager markedVillager = fakeMob(Villager.class, marked);
        service.frozenVillagers.put(marked.id, MONO_T0);

        FakeMobState playerNoAi = new FakeMobState(EntityType.VILLAGER, "Eve");
        playerNoAi.ai = false; // player-set NoAI without a marker
        Villager playerVillager = fakeMob(Villager.class, playerNoAi);

        service.recoverUnloadingEntities(List.of(markedVillager, playerVillager));

        assertFalse(marked.ai, "marker-read failure leaves AI untouched (treated as unmarked)");
        assertEquals(0, marked.setAiCalls, "setAI is never called when the marker cannot be read");
        assertTrue(hasFrozenMarker(marked), "existing marker is preserved (map is read directly)");
        assertTrue(service.frozenVillagers.containsKey(marked.id), "record is preserved for a later retry");
        assertFalse(playerNoAi.ai, "player-set NoAI without marker is untouched");
        assertEquals(0, playerNoAi.setAiCalls);

        marked.throwOnPdcGet = false;
        service.recoverUnloadingEntities(List.of(markedVillager, playerVillager));
        assertTrue(marked.ai, "retry after the read failure clears still recovers the marked mob");
        assertFalse(hasFrozenMarker(marked));
        assertFalse(service.frozenVillagers.containsKey(marked.id));
        assertFalse(playerNoAi.ai);
        assertEquals(0, playerNoAi.setAiCalls);
        service.close();
    }

    @Test
    void freezeVillagerVerificationGetFailureLeavesMobUnfrozenAndUnrecorded() {
        Map<UUID, Long> frozen = new LinkedHashMap<>();
        FakeMobState state = new FakeMobState(EntityType.VILLAGER, "Bob");
        state.throwOnPdcGet = true; // set lands, but the post-write verification get throws
        Villager villager = fakeMob(Villager.class, state);

        assertFalse(MobHeadbangService.freezeVillager(villager, frozen, 1000L, true));
        assertTrue(state.ai, "verification-get failure leaves the mob unfrozen");
        assertEquals(0, state.setAiCalls, "setAI(false) is never attempted when verification fails");
        assertTrue(frozen.isEmpty(), "verification-get failure does not record the mob");
    }

    @Test
    void normalReleaseVerificationGetFailureKeepsRecordForRetry(@TempDir Path dir) throws Exception {
        LibraryStore store = newStore(dir);
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), store,
                new DirectExecutorService(), new AtomicLong(MONO_T0)::get);
        FakeMobState state = new FakeMobState(EntityType.VILLAGER, "Bob");
        Villager villager = fakeMob(Villager.class, state);
        service.frozenEntityLookup = id -> id.equals(state.id) ? villager : null;
        assertTrue(MobHeadbangService.freezeVillager(villager, service.frozenVillagers, MONO_T0, true));
        assertTrue(hasFrozenMarker(state));

        state.throwOnPdcGet = true; // remove lands, but the post-remove verification get throws
        service.releaseUnappliedFrozenVillagers(Set.of());
        assertTrue(state.ai, "setAI(true) already succeeded before marker removal");
        assertTrue(service.frozenVillagers.containsKey(state.id),
                "failed removal verification keeps the record for a later retry");
        // Note: remove() landed in the map before verification threw, so marker
        // presence is not asserted for this attempt; the retry below is the contract.

        state.throwOnPdcGet = false;
        service.releaseUnappliedFrozenVillagers(Set.of());
        assertTrue(state.ai);
        assertFalse(hasFrozenMarker(state), "retry removes/verifies the marker");
        assertTrue(service.frozenVillagers.isEmpty(), "retry finally drops the record");
        service.close();
    }

    @Test
    void recoverLoadedEntitiesMarkerRemovalFailureKeepsMarkerAndRecordUntilRetry(@TempDir Path dir) throws Exception {
        LibraryStore store = newStore(dir);
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), store,
                new DirectExecutorService(), new AtomicLong(MONO_T0)::get);
        FakeMobState marked = new FakeMobState(EntityType.VILLAGER, "Bob");
        marked.ai = false;
        marked.pdcValues.put(MobHeadbangService.FROZEN_NOAI_KEY, (byte) 1);
        marked.throwOnPdcRemove = true;
        Villager markedVillager = fakeMob(Villager.class, marked);
        service.frozenVillagers.put(marked.id, MONO_T0);

        service.recoverLoadedEntities(List.of(markedVillager));

        assertTrue(marked.ai, "AI is restored before the failing marker removal");
        assertEquals(1, marked.setAiCalls);
        assertTrue(hasFrozenMarker(marked), "failed removal keeps the marker");
        assertTrue(service.frozenVillagers.containsKey(marked.id), "failed removal keeps the record");

        marked.throwOnPdcRemove = false;
        service.recoverLoadedEntities(List.of(markedVillager));

        assertTrue(marked.ai);
        assertEquals(2, marked.setAiCalls, "retry re-applies setAI(true) before removing the marker");
        assertFalse(hasFrozenMarker(marked), "retry finally removes the marker");
        assertFalse(service.frozenVillagers.containsKey(marked.id), "retry finally drops the record");
        service.close();
    }

    @Test
    void recoverUnloadingEntitiesMarkerRemovalFailureKeepsMarkerAndRecordUntilRetry(@TempDir Path dir) throws Exception {
        LibraryStore store = newStore(dir);
        MobHeadbangService service = new MobHeadbangService(
                masterConfig(dir, true, true, 0.62, 90, null), store,
                new DirectExecutorService(), new AtomicLong(MONO_T0)::get);
        FakeMobState marked = new FakeMobState(EntityType.VILLAGER, "Bob");
        marked.ai = false;
        marked.pdcValues.put(MobHeadbangService.FROZEN_NOAI_KEY, (byte) 1);
        marked.throwOnPdcRemove = true;
        Villager markedVillager = fakeMob(Villager.class, marked);
        service.frozenVillagers.put(marked.id, MONO_T0);

        service.recoverUnloadingEntities(List.of(markedVillager));

        assertTrue(marked.ai, "AI is restored before the failing marker removal");
        assertEquals(1, marked.setAiCalls);
        assertTrue(hasFrozenMarker(marked), "failed removal keeps the marker");
        assertTrue(service.frozenVillagers.containsKey(marked.id), "failed removal keeps the record");

        marked.throwOnPdcRemove = false;
        service.recoverUnloadingEntities(List.of(markedVillager));

        assertTrue(marked.ai);
        assertEquals(2, marked.setAiCalls, "retry re-applies setAI(true) before removing the marker");
        assertFalse(hasFrozenMarker(marked), "retry finally removes the marker");
        assertFalse(service.frozenVillagers.containsKey(marked.id), "retry finally drops the record");
        service.close();
    }

    @Test
    void managedStillFrozenMissingMarkerIsRewrittenAndTimestampRefreshed() {
        Map<UUID, Long> frozen = new LinkedHashMap<>();
        FakeMobState state = new FakeMobState(EntityType.VILLAGER, "Bob");
        Villager villager = fakeMob(Villager.class, state);
        assertTrue(MobHeadbangService.freezeVillager(villager, frozen, 1000L, true));
        assertEquals(1, state.setAiCalls);

        state.pdcValues.remove(MobHeadbangService.FROZEN_NOAI_KEY); // marker-only loss, still frozen/managed
        assertFalse(state.ai);

        assertTrue(MobHeadbangService.freezeVillager(villager, frozen, 1500L, true));
        assertFalse(state.ai, "still-frozen mob stays frozen");
        assertTrue(hasFrozenMarker(state), "missing marker is re-written for a managed still-frozen mob");
        assertEquals(1500L, frozen.get(state.id), "timestamp is refreshed on successful re-write");
        assertEquals(1, state.setAiCalls, "still-frozen mob does not get setAI(false) again");
    }

    @Test
    void managedStillFrozenMarkerRewriteFailureKeepsRecordTimestampAndAiOff() {
        Map<UUID, Long> frozen = new LinkedHashMap<>();
        FakeMobState state = new FakeMobState(EntityType.VILLAGER, "Bob");
        Villager villager = fakeMob(Villager.class, state);
        assertTrue(MobHeadbangService.freezeVillager(villager, frozen, 1000L, true));

        state.pdcValues.remove(MobHeadbangService.FROZEN_NOAI_KEY); // marker-only loss, still frozen/managed
        state.throwOnPdcSet = true;

        assertFalse(MobHeadbangService.freezeVillager(villager, frozen, 1500L, true),
                "marker re-write failure blocks the still-frozen refresh");
        assertFalse(state.ai, "AI stays off (false) when the marker re-write fails");
        assertFalse(hasFrozenMarker(state), "failed re-write leaves the marker absent");
        assertEquals(1000L, frozen.get(state.id), "record kept, timestamp not refreshed");
        assertEquals(1, state.setAiCalls, "setAI is untouched on re-write failure");
    }

    @Test
    void managedRefreezeSetAiFailureRollsBackMarker() {
        Map<UUID, Long> frozen = new LinkedHashMap<>();
        FakeMobState state = new FakeMobState(EntityType.VILLAGER, "Bob");
        Villager villager = fakeMob(Villager.class, state);
        assertTrue(MobHeadbangService.freezeVillager(villager, frozen, 1000L, true));
        assertTrue(hasFrozenMarker(state));

        state.ai = true; // externally re-enabled while managed (marker still present at entry)
        state.throwOnSetAiFalse = true;

        assertFalse(MobHeadbangService.freezeVillager(villager, frozen, 1500L, true));
        assertTrue(state.ai, "failed setAI(false) leaves AI on");
        assertFalse(hasFrozenMarker(state),
                "rollback removes the (re-)written marker after a managed setAI(false) failure");
        assertTrue(state.pdcRemoveCalls >= 1, "rollback attempted marker removal");
        assertEquals(1000L, frozen.get(state.id), "record kept without timestamp refresh");
    }

    @Test
    void injectedFrozenNoAiKeyIsExposedAndUsedForFreezeAndRecovery(@TempDir Path dir) throws Exception {
        LibraryStore store = newStore(dir);
        JukeboxConfig config = masterConfig(dir, true, true, 0.62, 90, null);
        NamespacedKey customKey = NamespacedKey.fromString("fugujukebox:custom_frozen_noai");
        assertNotNull(customKey);
        MobHeadbangService service = new MobHeadbangService(config, store, customKey);
        assertEquals(customKey, service.frozenNoAiKey(), "injected-key constructor exposes the custom key");
        assertSame(customKey, service.frozenNoAiKey());

        MobHeadbangService defaultService = new MobHeadbangService(config, store);
        assertEquals(MobHeadbangService.FROZEN_NOAI_KEY, defaultService.frozenNoAiKey(),
                "legacy constructor keeps the default key");
        defaultService.close();

        FakeMobState state = new FakeMobState(EntityType.VILLAGER, "Bob");
        Villager villager = fakeMob(Villager.class, state);
        assertTrue(MobHeadbangService.freezeVillager(
                villager, service.frozenVillagers, MONO_T0, true, customKey));
        assertFalse(state.ai);
        assertTrue(hasFrozenMarker(state, customKey), "5-arg freeze writes the custom-key marker");
        assertFalse(hasFrozenMarker(state), "5-arg freeze does not write the default-key marker");
        assertFalse(state.pdcValues.containsKey(MobHeadbangService.FROZEN_NOAI_KEY));

        FakeMobState defaultOnly = new FakeMobState(EntityType.VILLAGER, "Eve");
        defaultOnly.ai = false;
        defaultOnly.pdcValues.put(MobHeadbangService.FROZEN_NOAI_KEY, (byte) 1);
        Villager defaultVillager = fakeMob(Villager.class, defaultOnly);

        service.recoverLoadedEntities(List.of(villager, defaultVillager));

        assertTrue(state.ai, "custom-key service recovers the custom-key marked mob");
        assertFalse(hasFrozenMarker(state, customKey), "custom-key marker removed on recovery");
        assertFalse(service.frozenVillagers.containsKey(state.id), "record dropped on recovery");
        assertFalse(defaultOnly.ai, "default-key-only mob is untouched by a custom-key service");
        assertEquals(0, defaultOnly.setAiCalls);
        assertTrue(hasFrozenMarker(defaultOnly), "default-key marker is untouched by a custom-key service");
        service.close();
    }
}
