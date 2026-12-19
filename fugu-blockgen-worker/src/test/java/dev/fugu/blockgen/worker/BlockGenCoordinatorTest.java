package dev.fugu.blockgen.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.blocks.BlockGenDtos;
import dev.fugu.contracts.blocks.BlockGenEffort;
import dev.fugu.contracts.blocks.BlockResolution;
import dev.fugu.contracts.blocks.BlockScriptAst;
import dev.fugu.contracts.blocks.CustomModelAst;
import dev.fugu.contracts.blocks.CustomBlockContract;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class BlockGenCoordinatorTest {

    // ----- fake generator -----

    static final class FakeGenerator implements BlockAstGenerator {
        volatile Function<BlockGenDtos.GenerateRequest, CustomModelAst> onGenerate =
                req -> AstTestFixtures.simpleAst(req.resolution(), 0x334455);
        volatile Function<BlockGenDtos.EditRequest, CustomModelAst> onEdit =
                req -> AstTestFixtures.simpleAst(req.resolution(), 0x556677);
        final AtomicInteger calls = new AtomicInteger();
        final ConcurrentHashMap<String, AtomicInteger> callsById = new ConcurrentHashMap<>();
        final AtomicInteger active = new AtomicInteger();
        final AtomicInteger maxActive = new AtomicInteger();

        @Override public CustomModelAst generate(BlockGenDtos.GenerateRequest req) {
            calls.incrementAndGet();
            callsById.computeIfAbsent(req.requestId(), k -> new AtomicInteger()).incrementAndGet();
            int now = active.incrementAndGet();
            maxActive.accumulateAndGet(now, Math::max);
            try {
                return onGenerate.apply(req);
            } finally {
                active.decrementAndGet();
            }
        }

        @Override public CustomModelAst generateForEdit(BlockGenDtos.EditRequest req) {
            calls.incrementAndGet();
            callsById.computeIfAbsent(req.requestId(), k -> new AtomicInteger()).incrementAndGet();
            return onEdit.apply(req);
        }

        int callsFor(String id) {
            AtomicInteger c = callsById.get(id);
            return c == null ? 0 : c.get();
        }
    }

    private static BlockGenCoordinator coordinator(AtomicLong clock, int inf, int raster, int queue,
                                                   long infTimeoutMs, long totalMs, int cacheMax, long ttlMs) {
        return new BlockGenCoordinator(inf, raster, queue, 1, infTimeoutMs, totalMs, cacheMax, ttlMs, clock::get);
    }

    private static void awaitTrue(Supplier<Boolean> cond, String what) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            if (cond.get()) return;
            Thread.sleep(10);
        }
        throw new AssertionError("timed out waiting for " + what);
    }

    private static void assertSlotsFree(BlockGenCoordinator c, String player) {
        assertEquals(0, c.activeCount(), "active");
        assertEquals(0, c.runningInference(), "inference");
        assertEquals(0, c.runningRaster(), "raster");
        assertEquals(0, c.queuedDepth(), "queued");
        assertFalse(c.isPlayerInFlight(player), "player slot");
    }

    @Test
    void contractDefaultsAreLocked() {
        assertEquals(2, CustomBlockContract.WORKER_MAX_CONCURRENT_INFERENCE);
        assertEquals(8, CustomBlockContract.WORKER_MAX_CONCURRENT_RASTER);
        assertEquals(32, CustomBlockContract.WORKER_MAX_QUEUE_DEPTH);
        assertEquals(1, CustomBlockContract.WORKER_MAX_IN_FLIGHT_PER_PLAYER);
        assertEquals(524_288, CustomBlockContract.WORKER_MAX_REQUEST_BODY_BYTES);
        assertEquals(370_000L, CustomBlockContract.WORKER_INFERENCE_TIMEOUT_MS);
        assertEquals(390_000L, CustomBlockContract.WORKER_TOTAL_DEADLINE_MS);
        assertEquals(420_000L, CustomBlockContract.WORKER_CLIENT_HTTP_TIMEOUT_MS);
        assertEquals(128, CustomBlockContract.WORKER_IDEMPOTENCY_CACHE_MAX_ENTRIES);
        assertEquals(300L, CustomBlockContract.WORKER_IDEMPOTENCY_TTL_SECONDS);
        assertEquals(65_536, CustomBlockContract.MAX_PNG_BYTES);
    }

    /**
     * Deterministic step clock: the first read is {@code first}, every later read is
     * {@code later}. executeTask reads the clock once at admission and again for the
     * inference budget, so advancing the fake clock past a profile's total deadline
     * makes that profile time out immediately (no real waiting for profile durations),
     * while a larger profile still has budget at {@code later} and succeeds instantly.
     */
    private static final class StepClock implements LongSupplier {
        private final long first;
        private final long later;
        private final AtomicInteger calls = new AtomicInteger();

        StepClock(long first, long later) {
            this.first = first;
            this.later = later;
        }

        @Override
        public long getAsLong() {
            return calls.getAndIncrement() == 0 ? first : later;
        }
    }

    private static final long PROFILE_T0 = 1_700_000_000_000L;

    @Test
    void noArgCoordinatorDefaultsToMediumProfile() {
        try (BlockGenCoordinator c = new BlockGenCoordinator()) {
            assertEquals(BlockGenEffort.MEDIUM, c.defaultEffort());
            assertEquals(100_000L, c.resolveInferenceTimeoutMs(null));
            assertEquals(120_000L, c.resolveTotalDeadlineMs(null));
            assertEquals(310_000L, c.resolveInferenceTimeoutMs(BlockGenEffort.HIGH));
            assertEquals(330_000L, c.resolveTotalDeadlineMs(BlockGenEffort.HIGH));
        }
        try (BlockGenCoordinator c = new BlockGenCoordinator(BlockGenEffort.LOW, new StepClock(PROFILE_T0, PROFILE_T0))) {
            assertEquals(BlockGenEffort.LOW, c.defaultEffort());
            assertEquals(70_000L, c.resolveInferenceTimeoutMs(null));
            assertEquals(90_000L, c.resolveTotalDeadlineMs(null));
        }
    }

    @Test
    void defaultEffortProfileAppliesWhenRequestEffortUnset() throws Exception {
        FakeGenerator gen = new FakeGenerator();
        // Advance 95s after admission: past LOW total (90s) but inside MEDIUM/HIGH totals.
        BlockGenCoordinator low = new BlockGenCoordinator(
                BlockGenEffort.LOW, new StepClock(PROFILE_T0, PROFILE_T0 + 95_000));
        try {
            assertEquals(70_000L, low.resolveInferenceTimeoutMs(null));
            assertEquals(90_000L, low.resolveTotalDeadlineMs(null));
            BlockGenDtos.BlockGenResult r = low.generate(AstTestFixtures.generateRequestWithEffort(
                    "prof-low-1", "player-prof1", BlockResolution.R16, null, PROFILE_T0 + 600_000), gen);
            assertEquals(BlockGenDtos.BlockGenStatus.TIMEOUT, r.status());
            awaitTrue(() -> low.runningInference() == 0, "low-profile inference slot drained");
            assertEquals(0, low.activeCount());
            assertFalse(low.isPlayerInFlight("player-prof1"));
        } finally {
            low.close();
        }

        BlockGenCoordinator high = new BlockGenCoordinator(
                BlockGenEffort.HIGH, new StepClock(PROFILE_T0, PROFILE_T0 + 95_000));
        try {
            assertEquals(310_000L, high.resolveInferenceTimeoutMs(null));
            assertEquals(330_000L, high.resolveTotalDeadlineMs(null));
            BlockGenDtos.BlockGenResult r = high.generate(AstTestFixtures.generateRequestWithEffort(
                    "prof-high-1", "player-prof2", BlockResolution.R16, null, PROFILE_T0 + 600_000), gen);
            assertTrue(r.isSuccess(), String.valueOf(r.errorCode()));
        } finally {
            high.close();
        }
    }

    @Test
    void requestEffortOverridesDefaultEffortProfileBothWays() throws Exception {
        FakeGenerator gen = new FakeGenerator();
        BlockGenCoordinator lowDefault = new BlockGenCoordinator(
                BlockGenEffort.LOW, new StepClock(PROFILE_T0, PROFILE_T0 + 95_000));
        try {
            BlockGenDtos.BlockGenResult r = lowDefault.generate(AstTestFixtures.generateRequestWithEffort(
                    "prof-req-high", "player-prof3", BlockResolution.R16, BlockGenEffort.HIGH, PROFILE_T0 + 600_000), gen);
            assertTrue(r.isSuccess(), "explicit HIGH must override LOW default: " + r.errorCode());
        } finally {
            lowDefault.close();
        }

        BlockGenCoordinator highDefault = new BlockGenCoordinator(
                BlockGenEffort.HIGH, new StepClock(PROFILE_T0, PROFILE_T0 + 95_000));
        try {
            BlockGenDtos.BlockGenResult r = highDefault.generate(AstTestFixtures.generateRequestWithEffort(
                    "prof-req-low", "player-prof4", BlockResolution.R16, BlockGenEffort.LOW, PROFILE_T0 + 600_000), gen);
            assertEquals(BlockGenDtos.BlockGenStatus.TIMEOUT, r.status(),
                    "explicit LOW must override HIGH default");
        } finally {
            highDefault.close();
        }
    }

    @Test
    void customFixedTimeoutsApplyOnlyWhenRequestEffortUnset() throws Exception {
        // 9-arg custom coordinator with tiny fixed timeouts (5s/6s).
        FakeGenerator gen = new FakeGenerator();
        BlockGenCoordinator fixedNull = new BlockGenCoordinator(1, 1, 4, 1, 5_000, 6_000, 128, 300_000,
                new StepClock(PROFILE_T0, PROFILE_T0 + 95_000));
        try {
            assertEquals(BlockGenEffort.MEDIUM, fixedNull.defaultEffort());
            assertEquals(5_000L, fixedNull.resolveInferenceTimeoutMs(null));
            assertEquals(6_000L, fixedNull.resolveTotalDeadlineMs(null));
            assertEquals(310_000L, fixedNull.resolveInferenceTimeoutMs(BlockGenEffort.HIGH));
            assertEquals(330_000L, fixedNull.resolveTotalDeadlineMs(BlockGenEffort.HIGH));
            BlockGenDtos.BlockGenResult r = fixedNull.generate(AstTestFixtures.generateRequestWithEffort(
                    "prof-fixed-null", "player-prof5", BlockResolution.R16, null, PROFILE_T0 + 600_000), gen);
            assertEquals(BlockGenDtos.BlockGenStatus.TIMEOUT, r.status(),
                    "null request effort must use the custom fixed timeouts");
        } finally {
            fixedNull.close();
        }

        BlockGenCoordinator fixedHigh = new BlockGenCoordinator(1, 1, 4, 1, 5_000, 6_000, 128, 300_000,
                new StepClock(PROFILE_T0, PROFILE_T0 + 95_000));
        try {
            BlockGenDtos.BlockGenResult r = fixedHigh.generate(AstTestFixtures.generateRequestWithEffort(
                    "prof-fixed-high", "player-prof6", BlockResolution.R16, BlockGenEffort.HIGH, PROFILE_T0 + 600_000), gen);
            assertTrue(r.isSuccess(), "explicit HIGH must override custom fixed timeouts: " + r.errorCode());
        } finally {
            fixedHigh.close();
        }
    }

    @Test
    void editUsesEffectiveEffortProfile() throws Exception {
        FakeGenerator gen = new FakeGenerator();
        var base = AstTestFixtures.deskAst(BlockResolution.R16);

        BlockGenCoordinator lowNull = new BlockGenCoordinator(
                BlockGenEffort.LOW, new StepClock(PROFILE_T0, PROFILE_T0 + 95_000));
        try {
            var req = AstTestFixtures.editRequestWithEffort(
                    "prof-edit-low", "player-prof7", BlockResolution.R16, base,
                    "make it blueish", PROFILE_T0 + 600_000, null);
            assertEquals(BlockGenDtos.BlockGenStatus.TIMEOUT, lowNull.edit(req, gen).status());
        } finally {
            lowNull.close();
        }

        BlockGenCoordinator lowDefault = new BlockGenCoordinator(
                BlockGenEffort.LOW, new StepClock(PROFILE_T0, PROFILE_T0 + 95_000));
        try {
            var req = AstTestFixtures.editRequestWithEffort(
                    "prof-edit-high", "player-prof8", BlockResolution.R16, base,
                    "make it blueish", PROFILE_T0 + 600_000, BlockGenEffort.HIGH);
            BlockGenDtos.BlockGenResult r = lowDefault.edit(req, gen);
            assertTrue(r.isSuccess(), "explicit HIGH edit must override LOW default: " + r.errorCode());
        } finally {
            lowDefault.close();
        }
    }

    @Test
    void inferenceCapPlayerCapAndQueueCapWithExactlyOnceRelease() throws Exception {
        AtomicLong clock = new AtomicLong(System.currentTimeMillis());
        BlockGenCoordinator c = coordinator(clock, 2, 2, 2, 10_000, 30_000, 128, 300_000);
        FakeGenerator gen = new FakeGenerator();
        CountDownLatch entered = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        gen.onGenerate = req -> {
            entered.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
            return AstTestFixtures.simpleAst(req.resolution(), 0x334455);
        };
        ExecutorService pool = Executors.newFixedThreadPool(10);
        try {
            CompletableFuture<BlockGenDtos.BlockGenResult> a = CompletableFuture.supplyAsync(
                    () -> c.generate(AstTestFixtures.generateRequest("cin-1", "player-a1", BlockResolution.R16), gen), pool);
            CompletableFuture<BlockGenDtos.BlockGenResult> b = CompletableFuture.supplyAsync(
                    () -> c.generate(AstTestFixtures.generateRequest("cin-2", "player-b1", BlockResolution.R16), gen), pool);
            assertTrue(entered.await(10, TimeUnit.SECONDS));

            // Same player, different requestId -> immediate PLAYER_IN_FLIGHT.
            BlockGenDtos.BlockGenResult dupPlayer = c.generate(
                    AstTestFixtures.generateRequest("cin-3", "player-a1", BlockResolution.R16), gen);
            assertEquals("PLAYER_IN_FLIGHT", dupPlayer.errorCode().name());

            // Fill the waiting queue (2), then the next distinct player is WORKER_BUSY.
            CompletableFuture<BlockGenDtos.BlockGenResult> d = CompletableFuture.supplyAsync(
                    () -> c.generate(AstTestFixtures.generateRequest("cin-4", "player-c1", BlockResolution.R16), gen), pool);
            CompletableFuture<BlockGenDtos.BlockGenResult> e = CompletableFuture.supplyAsync(
                    () -> c.generate(AstTestFixtures.generateRequest("cin-5", "player-d1", BlockResolution.R16), gen), pool);
            awaitTrue(() -> c.queuedDepth() >= 2, "queue filled");
            BlockGenDtos.BlockGenResult busy = c.generate(
                    AstTestFixtures.generateRequest("cin-6", "player-e1", BlockResolution.R16), gen);
            assertEquals("WORKER_BUSY", busy.errorCode().name());

            release.countDown();
            for (var f : List.of(a, b, d, e)) {
                assertTrue(f.get(10, TimeUnit.SECONDS).isSuccess());
            }
            assertEquals(2, gen.maxActive.get(), "inference concurrency must cap at 2");
            assertSlotsFree(c, "player-a1");
            assertSlotsFree(c, "player-c1");
        } finally {
            release.countDown();
            pool.shutdownNow();
            c.close();
        }
    }

    @Test
    void timeoutReleasesSlotsAndLateResponseIsDiscarded() throws Exception {
        AtomicLong clock = new AtomicLong(System.currentTimeMillis());
        BlockGenCoordinator c = coordinator(clock, 1, 1, 4, 150, 5_000, 128, 300_000);
        FakeGenerator gen = new FakeGenerator();
        CountDownLatch lateRelease = new CountDownLatch(1);
        gen.onGenerate = req -> {
            // Deliberately ignores interrupts until released (late AI arrival).
            long end = System.currentTimeMillis() + 10_000;
            while (System.currentTimeMillis() < end) {
                try {
                    if (lateRelease.await(50, TimeUnit.MILLISECONDS)) break;
                } catch (InterruptedException ignored) {
                    // stay ignoring: simulates an uninterruptible late downstream
                }
            }
            return AstTestFixtures.simpleAst(req.resolution(), 0x334455);
        };
        try {
            long start = System.nanoTime();
            BlockGenDtos.BlockGenResult r = c.generate(
                    AstTestFixtures.generateRequest("tout-1", "player-t1", BlockResolution.R16), gen);
            long elapsedMs = (System.nanoTime() - start) / 1_000_000;
            assertEquals(BlockGenDtos.BlockGenStatus.TIMEOUT, r.status());
            assertTrue(elapsedMs < 5_000, "timeout must be timely: " + elapsedMs);
            // Terminal/active/player/queue slots are released immediately; the
            // inference counter is released only by the (still-running, interrupt-
            // ignoring) worker's finally block, so it may lag until it returns.
            assertEquals(0, c.activeCount());
            assertEquals(0, c.queuedDepth());
            assertFalse(c.isPlayerInFlight("player-t1"));
            assertEquals(1, gen.callsFor("tout-1"));

            // Cached terminal timeout: a retry with the same id must not apply a late success.
            BlockGenDtos.BlockGenResult retry = c.generate(
                    AstTestFixtures.generateRequest("tout-1", "player-t1", BlockResolution.R16), gen);
            assertEquals(BlockGenDtos.BlockGenStatus.TIMEOUT, retry.status());
            assertEquals(1, gen.callsFor("tout-1"));

            lateRelease.countDown();
            awaitTrue(() -> c.runningInference() == 0 && c.activeCount() == 0 && c.queuedDepth() == 0,
                    "late worker finally releases inference slot");

            gen.onGenerate = req -> AstTestFixtures.simpleAst(req.resolution(), 0x334455);
            BlockGenDtos.BlockGenResult ok = c.generate(
                    AstTestFixtures.generateRequest("tout-2", "player-t1", BlockResolution.R16), gen);
            assertTrue(ok.isSuccess());
            assertSlotsFree(c, "player-t1");
        } finally {
            lateRelease.countDown();
            c.close();
        }
    }

    @Test
    void cancelReleasesSlotsExactlyOnce() throws Exception {
        AtomicLong clock = new AtomicLong(System.currentTimeMillis());
        BlockGenCoordinator c = coordinator(clock, 1, 1, 4, 10_000, 30_000, 128, 300_000);
        FakeGenerator gen = new FakeGenerator();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch never = new CountDownLatch(1);
        gen.onGenerate = req -> {
            entered.countDown();
            try {
                never.await();
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
            return AstTestFixtures.simpleAst(req.resolution(), 0x334455);
        };
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            CompletableFuture<BlockGenDtos.BlockGenResult> leader = CompletableFuture.supplyAsync(
                    () -> c.generate(AstTestFixtures.generateRequest("can-1", "player-x1", BlockResolution.R16), gen), pool);
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            assertTrue(c.cancel("can-1"));
            assertFalse(c.cancel("can-1"));
            BlockGenDtos.BlockGenResult r = leader.get(10, TimeUnit.SECONDS);
            assertEquals(BlockGenDtos.BlockGenStatus.CANCELLED, r.status());
            // Inference counter is released by the interrupted worker's finally.
            awaitTrue(() -> c.runningInference() == 0 && c.runningRaster() == 0
                    && c.queuedDepth() == 0 && c.activeCount() == 0, "cancel releases all counters");
            assertSlotsFree(c, "player-x1");

            gen.onGenerate = req -> AstTestFixtures.simpleAst(req.resolution(), 0x334455);
            assertTrue(c.generate(AstTestFixtures.generateRequest("can-2", "player-x1", BlockResolution.R16), gen).isSuccess());
            assertSlotsFree(c, "player-x1");
        } finally {
            never.countDown();
            pool.shutdownNow();
            c.close();
        }
    }

    @Test
    void cancelCompetitionRecoversAllCountersToZero() throws Exception {
        AtomicLong clock = new AtomicLong(System.currentTimeMillis());
        BlockGenCoordinator c = coordinator(clock, 1, 1, 8, 10_000, 30_000, 128, 300_000);
        FakeGenerator gen = new FakeGenerator();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        gen.onGenerate = req -> {
            entered.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
            return AstTestFixtures.simpleAst(req.resolution(), 0x334455);
        };
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            // One running task saturates the single inference slot.
            CompletableFuture<BlockGenDtos.BlockGenResult> running = CompletableFuture.supplyAsync(
                    () -> c.generate(AstTestFixtures.generateRequest("race-run", "race-player0", BlockResolution.R16), gen), pool);
            assertTrue(entered.await(10, TimeUnit.SECONDS));

            // Three queued tasks (distinct players) waiting behind it.
            List<CompletableFuture<BlockGenDtos.BlockGenResult>> queued = new java.util.ArrayList<>();
            for (int i = 1; i <= 3; i++) {
                String id = "race-q" + i;
                String player = "race-player" + i;
                queued.add(CompletableFuture.supplyAsync(
                        () -> c.generate(AstTestFixtures.generateRequest(id, player, BlockResolution.R16), gen), pool));
            }
            awaitTrue(() -> c.activeCount() >= 4, "queued tasks admitted");

            // Race multiple concurrent cancel calls against the queued+running tasks.
            ExecutorService cancelPool = Executors.newFixedThreadPool(4);
            try {
                List<CompletableFuture<Boolean>> cancels = new java.util.ArrayList<>();
                for (String id : List.of("race-q1", "race-q2", "race-q3", "race-run")) {
                    for (int k = 0; k < 2; k++) {
                        cancels.add(CompletableFuture.supplyAsync(() -> c.cancel(id), cancelPool));
                    }
                }
                for (var f : cancels) f.get(10, TimeUnit.SECONDS);
            } finally {
                cancelPool.shutdownNow();
            }

            for (var f : queued) {
                assertEquals(BlockGenDtos.BlockGenStatus.CANCELLED, f.get(10, TimeUnit.SECONDS).status());
            }
            var runningResult = running.get(10, TimeUnit.SECONDS);
            assertEquals(BlockGenDtos.BlockGenStatus.CANCELLED, runningResult.status());

            release.countDown();
            awaitTrue(() -> c.runningInference() == 0 && c.runningRaster() == 0
                    && c.queuedDepth() == 0 && c.activeCount() == 0,
                    "all counters recover to zero after cancel competition");
            assertFalse(c.isPlayerInFlight("race-player0"));

            // Coordinator remains usable after the race.
            gen.onGenerate = req -> AstTestFixtures.simpleAst(req.resolution(), 0x334455);
            assertTrue(c.generate(
                    AstTestFixtures.generateRequest("race-after", "race-player0", BlockResolution.R16), gen).isSuccess());
            assertSlotsFree(c, "race-player0");
        } finally {
            release.countDown();
            pool.shutdownNow();
            c.close();
        }
    }

    @Test
    void duplicateAndLateCancelReturnFalseAndWinnerStaysConsistent() throws Exception {
        AtomicLong clock = new AtomicLong(System.currentTimeMillis());
        BlockGenCoordinator c = coordinator(clock, 1, 1, 4, 10_000, 30_000, 128, 300_000);
        FakeGenerator gen = new FakeGenerator();
        try {
            // Completed task: cancel must report false and the cached winner stays SUCCEEDED.
            var doneReq = AstTestFixtures.generateRequest("done-1", "player-done1", BlockResolution.R16);
            var done = c.generate(doneReq, gen);
            assertTrue(done.isSuccess());
            assertFalse(c.cancel("done-1"));
            assertFalse(c.cancel("done-1"));
            var doneAgain = c.generate(doneReq, gen);
            assertTrue(doneAgain.isSuccess());
            assertEquals(done.previewSha256(), doneAgain.previewSha256());

            // Concurrent duplicate cancels on a blocked task: exactly one claims it.
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch never = new CountDownLatch(1);
            gen.onGenerate = req -> {
                entered.countDown();
                try {
                    never.await();
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
                return AstTestFixtures.simpleAst(req.resolution(), 0x334455);
            };
            ExecutorService pool = Executors.newFixedThreadPool(4);
            try {
                var blockedReq = AstTestFixtures.generateRequest("dup-cancel-1", "player-dup1", BlockResolution.R16);
                CompletableFuture<BlockGenDtos.BlockGenResult> leader = CompletableFuture.supplyAsync(
                        () -> c.generate(blockedReq, gen), pool);
                assertTrue(entered.await(10, TimeUnit.SECONDS));
                var cancelA = CompletableFuture.supplyAsync(() -> c.cancel("dup-cancel-1"), pool);
                var cancelB = CompletableFuture.supplyAsync(() -> c.cancel("dup-cancel-1"), pool);
                boolean a = cancelA.get(15, TimeUnit.SECONDS);
                boolean b = cancelB.get(15, TimeUnit.SECONDS);
                assertTrue(a ^ b, "exactly one duplicate cancel may claim the task: a=" + a + " b=" + b);
                var leaderResult = leader.get(15, TimeUnit.SECONDS);
                assertEquals(BlockGenDtos.BlockGenStatus.CANCELLED, leaderResult.status());
                // Cached winner agrees with the leader, and a late cancel is false.
                var again = c.generate(blockedReq, gen);
                assertEquals(BlockGenDtos.BlockGenStatus.CANCELLED, again.status());
                assertFalse(c.cancel("dup-cancel-1"));
                awaitTrue(() -> c.runningInference() == 0 && c.activeCount() == 0
                        && c.queuedDepth() == 0, "counters drained after duplicate cancels");
            } finally {
                never.countDown();
                pool.shutdownNow();
            }
        } finally {
            c.close();
        }
    }

    @Test
    void generatorExceptionReleasesSlotsAndHidesDetail() {
        AtomicLong clock = new AtomicLong(System.currentTimeMillis());
        BlockGenCoordinator c = coordinator(clock, 1, 1, 4, 10_000, 30_000, 128, 300_000);
        FakeGenerator gen = new FakeGenerator();
        gen.onGenerate = req -> { throw new IllegalStateException("boom-secret-marker"); };
        try {
            BlockGenDtos.BlockGenResult r = c.generate(
                    AstTestFixtures.generateRequest("err-1", "player-e9", BlockResolution.R16), gen);
            assertEquals(BlockGenDtos.BlockGenStatus.FAILED, r.status());
            assertFalse(r.errorMessage().contains("boom-secret-marker"));
            assertSlotsFree(c, "player-e9");
            gen.onGenerate = req -> AstTestFixtures.simpleAst(req.resolution(), 0x334455);
            assertTrue(c.generate(AstTestFixtures.generateRequest("err-2", "player-e9", BlockResolution.R16), gen).isSuccess());
        } finally {
            c.close();
        }
    }

    @Test
    void idempotentConcurrentSequentialAndPlayerMismatch() throws Exception {
        AtomicLong clock = new AtomicLong(System.currentTimeMillis());
        BlockGenCoordinator c = coordinator(clock, 2, 2, 8, 10_000, 30_000, 128, 300_000);
        FakeGenerator gen = new FakeGenerator();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        gen.onGenerate = req -> {
            entered.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
            return AstTestFixtures.simpleAst(req.resolution(), 0x334455);
        };
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            var req = AstTestFixtures.generateRequest("idem-1", "player-i1", BlockResolution.R16);
            CompletableFuture<BlockGenDtos.BlockGenResult> first = CompletableFuture.supplyAsync(() -> c.generate(req, gen), pool);
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            CompletableFuture<BlockGenDtos.BlockGenResult> dup = CompletableFuture.supplyAsync(() -> c.generate(req, gen), pool);
            Thread.sleep(300);
            // Player mismatch while active.
            BlockGenDtos.BlockGenResult mismatchActive = c.generate(
                    AstTestFixtures.generateRequest("idem-1", "player-i2", BlockResolution.R16), gen);
            assertEquals("IDEMPOTENCY_CONFLICT", mismatchActive.errorCode().name());
            release.countDown();
            var r1 = first.get(10, TimeUnit.SECONDS);
            var r2 = dup.get(10, TimeUnit.SECONDS);
            assertTrue(r1.isSuccess() && r2.isSuccess());
            assertEquals(r1.previewSha256(), r2.previewSha256());
            assertEquals(1, gen.callsFor("idem-1"));

            // Sequential cache hit: no new inference.
            var r3 = c.generate(req, gen);
            assertEquals(r1.previewSha256(), r3.previewSha256());
            assertEquals(1, gen.callsFor("idem-1"));

            // Player mismatch against cache.
            var mismatchCached = c.generate(
                    AstTestFixtures.generateRequest("idem-1", "player-i2", BlockResolution.R16), gen);
            assertEquals("IDEMPOTENCY_CONFLICT", mismatchCached.errorCode().name());
            assertEquals(1, gen.callsFor("idem-1"));
            assertSlotsFree(c, "player-i1");
        } finally {
            release.countDown();
            pool.shutdownNow();
            c.close();
        }
    }

    @Test
    void idempotencyTtlExpiryAndLruEviction() {
        AtomicLong clock = new AtomicLong(System.currentTimeMillis());
        BlockGenCoordinator c = coordinator(clock, 2, 2, 8, 10_000, 30_000, 128, 1_000);
        FakeGenerator gen = new FakeGenerator();
        try {
            var req = AstTestFixtures.generateRequestAt("ttl-1", "player-t7", BlockResolution.R16, clock.get() + 60_000);
            assertTrue(c.generate(req, gen).isSuccess());
            assertEquals(1, gen.callsFor("ttl-1"));
            clock.addAndGet(1_001);
            var req2 = AstTestFixtures.generateRequestAt("ttl-1", "player-t7", BlockResolution.R16, clock.get() + 60_000);
            assertTrue(c.generate(req2, gen).isSuccess());
            assertEquals(2, gen.callsFor("ttl-1"), "expired entry must re-run");
        } finally {
            c.close();
        }

        AtomicLong clock2 = new AtomicLong(System.currentTimeMillis());
        BlockGenCoordinator lru = coordinator(clock2, 2, 2, 8, 10_000, 30_000, 2, 300_000);
        FakeGenerator gen2 = new FakeGenerator();
        try {
            for (String id : List.of("lru-a", "lru-b", "lru-c")) {
                assertTrue(lru.generate(
                        AstTestFixtures.generateRequestAt(id, "player-l1", BlockResolution.R16, clock2.get() + 60_000), gen2).isSuccess());
            }
            assertTrue(lru.cacheSize() <= 2);
            assertTrue(lru.generate(
                    AstTestFixtures.generateRequestAt("lru-a", "player-l1", BlockResolution.R16, clock2.get() + 60_000), gen2).isSuccess());
            assertEquals(2, gen2.callsFor("lru-a"), "evicted LRU entry must re-run");
            assertEquals(1, gen2.callsFor("lru-c"));
        } finally {
            lru.close();
        }
    }

    @Test
    void rasterPoolCapIsEnforcedAndReleased() throws Exception {
        AtomicLong clock = new AtomicLong(System.currentTimeMillis());
        BlockGenCoordinator c = coordinator(clock, 2, 2, 8, 10_000, 30_000, 128, 300_000);
        CountDownLatch entered = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger max = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<CompletableFuture<Integer>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < 6; i++) {
                futures.add(CompletableFuture.supplyAsync(() -> {
                    try {
                        return c.submitRasterBounded(() -> {
                            int now = active.incrementAndGet();
                            max.accumulateAndGet(now, Math::max);
                            entered.countDown();
                            try {
                                release.await();
                            } finally {
                                active.decrementAndGet();
                            }
                            return 1;
                        }).get(15, TimeUnit.SECONDS);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }, pool));
            }
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            Thread.sleep(300);
            assertEquals(2, max.get());
            assertEquals(2, c.runningRaster());
            release.countDown();
            for (var f : futures) assertEquals(1, (int) f.get(15, TimeUnit.SECONDS));
            assertEquals(0, c.runningRaster());
        } finally {
            release.countDown();
            pool.shutdownNow();
            c.close();
        }
    }

    @Test
    void editThroughCoordinatorSuccess() throws Exception {
        AtomicLong clock = new AtomicLong(System.currentTimeMillis());
        BlockGenCoordinator c = coordinator(clock, 1, 1, 4, 10_000, 30_000, 128, 300_000);
        FakeGenerator gen = new FakeGenerator();
        CustomModelAst revised = AstTestFixtures.simpleAst(BlockResolution.R16, 0x556677);
        gen.onEdit = req -> revised;
        var req = AstTestFixtures.editRequest(
                "edit-1", "player-ed1", BlockResolution.R16,
                AstTestFixtures.deskAst(BlockResolution.R16), "make it blueish",
                clock.get() + 60_000);
        try {
            BlockGenDtos.BlockGenResult r = c.edit(req, gen);
            assertTrue(r.isSuccess(), String.valueOf(r.errorCode()));
            assertEquals(revised, r.modelAst());
            assertEquals(1, gen.calls.get());
            byte[] png = Base64.getDecoder().decode(r.pngBase64());
            assertEquals(r.previewSha256(), Sha256.hex(png));
            var decoded = DeterministicPngCodec.decode(png);
            assertEquals(384, decoded.width());
            assertEquals(384, decoded.height());
            assertSlotsFree(c, "player-ed1");
        } finally {
            c.close();
        }
    }

    @Test
    void resolutionMismatchFromGeneratorFailsClosed() {
        AtomicLong clock = new AtomicLong(System.currentTimeMillis());
        BlockGenCoordinator c = coordinator(clock, 1, 1, 4, 10_000, 30_000, 128, 300_000);
        FakeGenerator gen = new FakeGenerator();
        // AI returns a valid R64 AST for an R16 request: must be rejected, not rasterized.
        gen.onGenerate = req -> AstTestFixtures.simpleAst(BlockResolution.R64, 0x334455);
        try {
            BlockGenDtos.BlockGenResult r = c.generate(
                    AstTestFixtures.generateRequest("res-mismatch-1", "player-rm1", BlockResolution.R16), gen);
            assertEquals(BlockGenDtos.BlockGenStatus.FAILED, r.status());
            assertEquals("MODEL_AST_INVALID", r.errorCode().name());
            assertSlotsFree(c, "player-rm1");
        } finally {
            c.close();
        }
    }

    @Test
    void editInvalidBaseRejectedBeforeAnyAiCall() {
        AtomicLong clock = new AtomicLong(System.currentTimeMillis());
        BlockGenCoordinator c = coordinator(clock, 1, 1, 4, 10_000, 30_000, 128, 300_000);
        FakeGenerator gen = new FakeGenerator();
        try {
            long deadline = clock.get() + 60_000;
            String deskJson = ModelAstParser.toJson(AstTestFixtures.deskAst(BlockResolution.R16));

            // (a) Hash mismatch (well-formed but wrong SHA)
            var badHash = new BlockGenDtos.EditRequest(
                    "edit-pre-1", "draft-1", "player-ep1", 0, "0".repeat(64), deskJson,
                    "x", BlockResolution.R16, deadline);
            var r1 = c.edit(badHash, gen);
            assertEquals("MODEL_HASH_MISMATCH", r1.errorCode().name());
            assertEquals(0, gen.calls.get(), "AI must not be called for a bad base hash");

            // (b) Malformed base JSON (correct SHA)
            String garbage = "{not json";
            var malformed = new BlockGenDtos.EditRequest(
                    "edit-pre-2", "draft-1", "player-ep2", 0, Sha256.hex(garbage), garbage,
                    "x", BlockResolution.R16, deadline);
            var r2 = c.edit(malformed, gen);
            assertEquals("MODEL_AST_INVALID", r2.errorCode().name());
            assertEquals(0, gen.calls.get(), "AI must not be called for malformed base JSON");

            // (c) Semantically invalid base model (vertex out of bounds), correct SHA
            String outOfBounds = deskJson.replace("[64,48,32]", "[999,48,32]");
            var invalidModel = new BlockGenDtos.EditRequest(
                    "edit-pre-3", "draft-1", "player-ep3", 0, Sha256.hex(outOfBounds), outOfBounds,
                    "x", BlockResolution.R16, deadline);
            var r3 = c.edit(invalidModel, gen);
            assertEquals("MODEL_AST_INVALID", r3.errorCode().name());
            assertEquals(0, gen.calls.get(), "AI must not be called for an invalid base model");

            // (d) Base resolution (R32) differs from request resolution (R16), correct SHA
            String r32Json = ModelAstParser.toJson(AstTestFixtures.deskAst(BlockResolution.R32));
            var wrongRes = new BlockGenDtos.EditRequest(
                    "edit-pre-4", "draft-1", "player-ep4", 0, Sha256.hex(r32Json), r32Json,
                    "x", BlockResolution.R16, deadline);
            var r4 = c.edit(wrongRes, gen);
            assertEquals("MODEL_AST_INVALID", r4.errorCode().name());
            assertEquals(0, gen.calls.get(), "AI must not be called for a resolution-mismatched base");

            assertSlotsFree(c, "player-ep1");
        } finally {
            c.close();
        }
    }

    @Test
    void cancelledQueuedTasksDoNotClogExecutorQueueAndBusyRetrySucceeds() throws Exception {
        AtomicLong clock = new AtomicLong(System.currentTimeMillis());
        // Default-like budgets: inference 2, queue 32 (total admitted 34).
        BlockGenCoordinator c = coordinator(clock, 2, 8, 32, 30_000, 60_000, 128, 300_000);
        FakeGenerator gen = new FakeGenerator();
        CountDownLatch entered = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        gen.onGenerate = req -> {
            entered.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
            return AstTestFixtures.simpleAst(req.resolution(), 0x334455);
        };
        ExecutorService pool = Executors.newFixedThreadPool(48);
        try {
            List<CompletableFuture<BlockGenDtos.BlockGenResult>> running = new java.util.ArrayList<>();
            for (int i = 0; i < 2; i++) {
                int idx = i;
                running.add(CompletableFuture.supplyAsync(
                        () -> c.generate(AstTestFixtures.generateRequest(
                                "queue-run-" + idx, "queue-runner-" + idx, BlockResolution.R16), gen), pool));
            }
            assertTrue(entered.await(10, TimeUnit.SECONDS));

            // 36 waiting submissions against a 32-deep queue: 32 admitted, rest busy.
            List<CompletableFuture<BlockGenDtos.BlockGenResult>> waiting = new java.util.ArrayList<>();
            List<String> waitingIds = new java.util.ArrayList<>();
            for (int i = 0; i < 36; i++) {
                String id = "queue-wait-" + i;
                String player = "queue-waiter-" + i;
                waitingIds.add(id);
                waiting.add(CompletableFuture.supplyAsync(
                        () -> c.generate(AstTestFixtures.generateRequest(id, player, BlockResolution.R16), gen), pool));
            }
            awaitTrue(() -> c.activeCount() >= 34, "queue filled to capacity");
            // Deterministic settle: exactly the 4 over-capacity submissions must
            // already have been rejected (done futures) before we cancel, so no
            // still-unadmitted leader can slip in after the cancels free slots.
            awaitTrue(() -> c.activeCount() >= 34
                    && waiting.stream().filter(java.util.concurrent.CompletableFuture::isDone).count() >= 4,
                    "all waiting leaders settled admission");

            // Synchronously rejected while full; this attempt must not be cached.
            var busy = c.generate(AstTestFixtures.generateRequest(
                    "queue-busy-1", "queue-busy-player", BlockResolution.R16), gen);
            assertEquals("WORKER_BUSY", busy.errorCode().name());
            assertEquals(0, gen.callsFor("queue-busy-1"));

            // Cancel everything waiting: futures must leave the executor queue now.
            for (String id : waitingIds) {
                c.cancel(id);
            }
            String busyWaitingId = null;
            for (int i = 0; i < waiting.size(); i++) {
                var w = waiting.get(i).get(15, TimeUnit.SECONDS);
                assertTrue(w.status() == BlockGenDtos.BlockGenStatus.CANCELLED
                        || (w.status() == BlockGenDtos.BlockGenStatus.FAILED
                        && "WORKER_BUSY".equals(w.errorCode().name())), w.toString());
                if (w.status() == BlockGenDtos.BlockGenStatus.FAILED) {
                    busyWaitingId = waitingIds.get(i);
                }
            }

            release.countDown();
            for (var f : running) {
                assertTrue(f.get(15, TimeUnit.SECONDS).isSuccess());
            }
            awaitTrue(() -> c.runningInference() == 0 && c.runningRaster() == 0
                    && c.queuedDepth() == 0 && c.activeCount() == 0,
                    "executor queue and counters fully recovered");

            // Retry of the transiently-busy request succeeds (cache not polluted)
            // and actually reaches the generator exactly once.
            var retry = c.generate(AstTestFixtures.generateRequest(
                    "queue-busy-1", "queue-busy-player", BlockResolution.R16), gen);
            assertTrue(retry.isSuccess(), String.valueOf(retry.errorCode()));
            assertEquals(1, gen.callsFor("queue-busy-1"));
            if (busyWaitingId != null) {
                int idx = waitingIds.indexOf(busyWaitingId);
                var retry2 = c.generate(AstTestFixtures.generateRequest(
                        busyWaitingId, "queue-waiter-" + idx, BlockResolution.R16), gen);
                assertTrue(retry2.isSuccess(), String.valueOf(retry2.errorCode()));
                assertEquals(1, gen.callsFor(busyWaitingId));
            }
        } finally {
            release.countDown();
            pool.shutdownNow();
            c.close();
        }
    }

    @Test
    void leaderResultAlwaysMatchesCachedWinnerWhenCancelRaces() throws Exception {
        AtomicLong clock = new AtomicLong(System.currentTimeMillis());
        BlockGenCoordinator c = coordinator(clock, 2, 2, 8, 10_000, 30_000, 128, 300_000);
        FakeGenerator gen = new FakeGenerator();
        gen.onGenerate = req -> {
            try {
                Thread.sleep(30);
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
            return AstTestFixtures.simpleAst(req.resolution(), 0x334455);
        };
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            for (int i = 0; i < 30; i++) {
                String id = "split-" + i;
                String player = "split-player-" + i;
                var req = AstTestFixtures.generateRequest(id, player, BlockResolution.R16);
                CompletableFuture<BlockGenDtos.BlockGenResult> leader =
                        CompletableFuture.supplyAsync(() -> c.generate(req, gen), pool);
                Thread.sleep((i * 7L) % 40);
                c.cancel(id);
                var r1 = leader.get(15, TimeUnit.SECONDS);
                // Duplicate call hits the idempotency cache: it must agree with
                // what the leader returned (no split-brain local candidate).
                var r2 = c.generate(req, gen);
                assertEquals(r1.status(), r2.status(), "iteration " + i);
                if (r1.isSuccess()) {
                    assertEquals(r1.previewSha256(), r2.previewSha256(), "iteration " + i);
                }
                assertTrue(r1.status() == BlockGenDtos.BlockGenStatus.SUCCEEDED
                        || r1.status() == BlockGenDtos.BlockGenStatus.CANCELLED,
                        "iteration " + i + ": " + r1.status());
            }
            awaitTrue(() -> c.runningInference() == 0 && c.runningRaster() == 0
                    && c.queuedDepth() == 0 && c.activeCount() == 0, "counters drained");
        } finally {
            pool.shutdownNow();
            c.close();
        }
    }

    @Test
    void validateScriptThroughCoordinator() {
        AtomicLong clock = new AtomicLong(System.currentTimeMillis());
        BlockGenCoordinator c = coordinator(clock, 1, 1, 4, 10_000, 30_000, 128, 300_000);
        try {
            var ok = c.validateScript(new BlockGenDtos.ValidateScriptRequest("vs-1",
                    BlockScriptAst.of(List.of(BlockScriptAst.ScriptNode.message(
                            BlockScriptAst.Trigger.ON_PLACE, BlockScriptAst.Condition.ALWAYS, "hello")))));
            assertTrue(ok.valid());
            var bad = c.validateScript(new BlockGenDtos.ValidateScriptRequest("vs-2",
                    BlockScriptAst.of(List.of(BlockScriptAst.ScriptNode.message(
                            BlockScriptAst.Trigger.ON_PERIODIC, BlockScriptAst.Condition.ALWAYS, "hello")
                            .withPeriodicInterval(5)))));
            assertFalse(bad.valid());
        } finally {
            c.close();
        }
    }
}
