package dev.fugu.map.gateway.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SessionStoreTest {

    @Test
    void persistsAcrossRestartAndKeepsRevokedFlag(@TempDir Path tempDir) {
        Path dbPath = tempDir.resolve("sessions.db");
        UUID mcUuid = UUID.randomUUID();
        String s1Id;
        String s2Id;
        long t0 = 1_000_000L;
        long ttl = 86_400_000L;

        try (SessionStore store = new SessionStore(dbPath)) {
            SessionStore.WebSession s1 = store.createSession("d1", mcUuid, "Steve", "SteveD", t0, ttl);
            SessionStore.WebSession s2 = store.createSession("d2", UUID.randomUUID(), "Alex", "AlexD", t0, ttl);
            s1Id = s1.sessionId();
            s2Id = s2.sessionId();
            assertNotEquals(s1Id, s2Id);
            assertTrue(store.revokeSession(s1Id));
            assertFalse(store.revokeSession(s1Id));
        }

        try (SessionStore reopened = new SessionStore(dbPath)) {
            assertTrue(reopened.findValidSession(s1Id, t0 + 1_000L).isEmpty());
            SessionStore.WebSession revokedRow = reopened.findById(s1Id).orElseThrow();
            assertTrue(revokedRow.revoked());

            SessionStore.WebSession activeRow = reopened.findValidSession(s2Id, t0 + 1_000L).orElseThrow();
            assertFalse(activeRow.revoked());
            assertEquals("Alex", activeRow.mcName());
        }
    }

    @Test
    void touchSessionEnforcesSevenDayMaxLifetimeCap(@TempDir Path tempDir) {
        Path dbPath = tempDir.resolve("sessions.db");
        long t0 = 10_000_000L;
        long dayMs = 24L * 3_600_000L;
        long sevenDaysMs = 7L * dayMs;

        try (SessionStore store = new SessionStore(dbPath)) {
            SessionStore.WebSession created = store.createSession(
                    "d1", UUID.randomUUID(), "Steve", "SteveD", t0, dayMs);

            SessionStore.WebSession t1 = store.touchSession(
                    created.sessionId(), t0 + dayMs - 1_000L, dayMs, sevenDaysMs, false).orElseThrow();
            assertEquals(t0, t1.lastVerifiedMs());
            assertEquals(t0 + 2 * dayMs - 1_000L, t1.expiresAtMs());

            for (int day = 2; day <= 6; day++) {
                long touchAt = t0 + day * (dayMs - 60_000L);
                SessionStore.WebSession slid = store.touchSession(
                        created.sessionId(), touchAt, dayMs, sevenDaysMs, false).orElseThrow();
                assertEquals(t0, slid.lastVerifiedMs());
                assertEquals(touchAt + dayMs, slid.expiresAtMs());
            }

            long day6Half = t0 + 6L * dayMs + (dayMs / 2L);
            SessionStore.WebSession t2 = store.touchSession(
                    created.sessionId(), day6Half, dayMs, sevenDaysMs, true).orElseThrow();
            assertEquals(t0 + sevenDaysMs, t2.expiresAtMs());
            assertEquals(day6Half, t2.lastVerifiedMs());

            assertTrue(store.touchSession(
                    created.sessionId(), t0 + sevenDaysMs, dayMs, sevenDaysMs, true).isEmpty());
            assertTrue(store.findValidSession(created.sessionId(), t0 + sevenDaysMs).isEmpty());
        }
    }

    @Test
    void touchSessionDoesNotResurrectExpiredOrRevokedSessions(@TempDir Path tempDir) {
        Path dbPath = tempDir.resolve("sessions-expired-touch.db");
        long t0 = 20_000_000L;
        long dayMs = 24L * 3_600_000L;
        long sevenDaysMs = 7L * dayMs;

        try (SessionStore store = new SessionStore(dbPath)) {
            SessionStore.WebSession expired = store.createSession(
                    "d1", UUID.randomUUID(), "Steve", "SteveD", t0, dayMs);
            assertTrue(store.touchSession(
                    expired.sessionId(), t0 + dayMs, dayMs, sevenDaysMs, true).isEmpty());
            assertTrue(store.touchSession(
                    expired.sessionId(), t0 + dayMs + 5_000L, dayMs, sevenDaysMs, true).isEmpty());
            assertTrue(store.findValidSession(expired.sessionId(), t0 + dayMs + 5_000L).isEmpty());

            SessionStore.WebSession revoked = store.createSession(
                    "d2", UUID.randomUUID(), "Alex", "AlexD", t0, dayMs);
            assertTrue(store.revokeSession(revoked.sessionId()));
            assertTrue(store.touchSession(
                    revoked.sessionId(), t0 + 1_000L, dayMs, sevenDaysMs, true).isEmpty());
            assertTrue(store.findById(revoked.sessionId()).map(SessionStore.WebSession::revoked).orElse(false));
        }
    }

    @Test
    void markVerifiedUpdatesOnlyLastVerifiedWithoutExtendingExpiry(@TempDir Path tempDir) {
        Path dbPath = tempDir.resolve("sessions-mark-verified.db");
        long t0 = 50_000_000L;
        long ttlMs = 3_600_000L;

        try (SessionStore store = new SessionStore(dbPath)) {
            SessionStore.WebSession created = store.createSession(
                    "d1", UUID.randomUUID(), "Steve", "SteveD", t0, ttlMs);
            long originalExpiry = created.expiresAtMs();
            long verifyAt = t0 + 300_000L;

            SessionStore.WebSession verified = store.markVerified(created.sessionId(), verifyAt).orElseThrow();
            assertEquals(verifyAt, verified.lastVerifiedMs());
            assertEquals(originalExpiry, verified.expiresAtMs());

            SessionStore.WebSession reloaded = store.findById(created.sessionId()).orElseThrow();
            assertEquals(verifyAt, reloaded.lastVerifiedMs());
            assertEquals(originalExpiry, reloaded.expiresAtMs());

            assertTrue(store.markVerified(created.sessionId(), originalExpiry).isEmpty());
            assertTrue(store.markVerified(created.sessionId(), originalExpiry + 1_000L).isEmpty());
            assertTrue(store.markVerified("missing-session-id", t0 + 1_000L).isEmpty());

            SessionStore.WebSession revoked = store.createSession(
                    "d2", UUID.randomUUID(), "Alex", "AlexD", t0, ttlMs);
            assertTrue(store.revokeSession(revoked.sessionId()));
            assertTrue(store.markVerified(revoked.sessionId(), t0 + 1_000L).isEmpty());
        }
    }

    @Test
    void revokeByMcUuidAndDiscordIdAndReverifyQuery(@TempDir Path tempDir) {
        Path dbPath = tempDir.resolve("sessions.db");
        UUID u1 = UUID.randomUUID();
        UUID u2 = UUID.randomUUID();
        long t0 = 1_000_000L;

        try (SessionStore store = new SessionStore(dbPath)) {
            SessionStore.WebSession a1 = store.createSession("d1", u1, "P1", "D1", t0, 600_000L);
            SessionStore.WebSession a2 = store.createSession("d1", u1, "P1", "D1", t0 + 100L, 600_000L);
            SessionStore.WebSession b1 = store.createSession("d2", u2, "P2", "D2", t0 + 200_000L, 600_000L);

            List<SessionStore.WebSession> needReverify = store.findSessionsNeedingReverify(t0 + 350_000L, 300_000L);
            assertEquals(2, needReverify.size());

            List<String> revokedByMc = store.revokeByMcUuid(u1);
            assertEquals(2, revokedByMc.size());
            assertTrue(revokedByMc.contains(a1.sessionId()));
            assertTrue(revokedByMc.contains(a2.sessionId()));
            assertTrue(store.revokeByMcUuid(u1).isEmpty());

            List<String> revokedByDiscord = store.revokeByDiscordId("d2");
            assertEquals(List.of(b1.sessionId()), revokedByDiscord);
            assertTrue(store.findValidSession(b1.sessionId(), t0 + 250_000L).isEmpty());
        }
    }

    @Test
    void purgeExpiredOnlyDeletesExpiredRows(@TempDir Path tempDir) {
        Path dbPath = tempDir.resolve("sessions.db");
        long t0 = 5_000_000L;
        try (SessionStore store = new SessionStore(dbPath)) {
            SessionStore.WebSession shortLived = store.createSession("d1", UUID.randomUUID(), "S", "D", t0, 10_000L);
            SessionStore.WebSession revokedUnexpired = store.createSession("d2", UUID.randomUUID(), "R", "D", t0, 100_000L);
            store.revokeSession(revokedUnexpired.sessionId());

            int purged = store.purgeExpired(t0 + 20_000L);
            assertEquals(1, purged);
            assertTrue(store.findById(shortLived.sessionId()).isEmpty());
            assertTrue(store.findById(revokedUnexpired.sessionId()).map(SessionStore.WebSession::revoked).orElse(false));
        }
    }

    @Test
    void concurrentThreadsStaySafe(@TempDir Path tempDir) throws Exception {
        Path dbPath = tempDir.resolve("sessions-concurrent.db");
        int threads = 8;
        int perThread = 25;
        try (SessionStore store = new SessionStore(dbPath);
                ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Integer>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                int tid = t;
                futures.add(pool.submit(() -> {
                    start.await();
                    int ok = 0;
                    for (int i = 0; i < perThread; i++) {
                        long now = 1_000_000L + i;
                        SessionStore.WebSession s = store.createSession(
                                "disc-" + tid, UUID.randomUUID(), "Player" + tid, "Disc" + tid, now, 60_000L);
                        Optional<SessionStore.WebSession> found = store.findValidSession(s.sessionId(), now + 1);
                        if (found.isPresent() && store.revokeSession(s.sessionId())) {
                            ok++;
                        }
                    }
                    return ok;
                }));
            }
            start.countDown();
            int total = 0;
            for (Future<Integer> f : futures) {
                total += f.get(30, TimeUnit.SECONDS);
            }
            assertEquals(threads * perThread, total);
        }
    }
}
