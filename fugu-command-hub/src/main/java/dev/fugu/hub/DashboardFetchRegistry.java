package dev.fugu.hub;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Coalesces concurrent dashboard fetches per player (B-257 / G7-M30-03).
 *
 * <p>Every subscriber registered on a flight is settled exactly once: either it is returned by
 * {@link #complete} for the caller to apply, or it is dropped without firing when the flight is
 * invalidated, cleared (quit), abandoned, or expired. A flight is identified by object identity,
 * so a late completion from a previous connection can never drain a reconnected session.
 */
final class DashboardFetchRegistry {
    static final long FETCH_TIMEOUT_MS = 10_000L;

    static final class Waiter {
        private final Runnable callback;
        private final long generation;
        private final String worldName;
        private final AtomicBoolean settled = new AtomicBoolean();

        Waiter(Runnable callback, long generation, String worldName) {
            this.callback = callback;
            this.generation = generation;
            this.worldName = worldName;
        }

        boolean trySettle() {
            return settled.compareAndSet(false, true);
        }

        boolean isSettled() {
            return settled.get();
        }

        Runnable callback() {
            return callback;
        }

        long generation() {
            return generation;
        }

        String worldName() {
            return worldName;
        }
    }

    static final class Flight {
        private final long generation;
        private final long startedAtMs;
        private final List<Waiter> waiters = new ArrayList<>();

        Flight(long generation, long startedAtMs) {
            this.generation = generation;
            this.startedAtMs = startedAtMs;
        }

        long generation() {
            return generation;
        }

        long startedAtMs() {
            return startedAtMs;
        }
    }

    record Registration(Flight flight, boolean started) {}

    record Completion(boolean applied, List<Waiter> waiters) {}

    private static final class Session {
        private long generation;
        private Flight flight;
    }

    private final ConcurrentHashMap<UUID, Session> sessions = new ConcurrentHashMap<>();
    private final Object lock = new Object();

    Registration register(UUID playerId, String worldName, Runnable callback, long nowMs) {
        synchronized (lock) {
            Session session = sessions.computeIfAbsent(playerId, ignored -> new Session());
            Flight flight = session.flight;
            if (flight != null && nowMs - flight.startedAtMs > FETCH_TIMEOUT_MS) {
                settleAll(flight);
                session.flight = null;
                flight = null;
            }
            boolean started = false;
            if (flight == null) {
                flight = new Flight(session.generation, nowMs);
                session.flight = flight;
                started = true;
            }
            if (callback != null) {
                flight.waiters.add(new Waiter(callback, session.generation, worldName));
            }
            return new Registration(flight, started);
        }
    }

    Completion complete(Flight flight, UUID playerId) {
        return complete(flight, playerId, flight == null ? 0L : flight.startedAtMs);
    }

    /** Completes a flight, treating a result that arrives past the deadline as timed out. */
    Completion complete(Flight flight, UUID playerId, long nowMs) {
        synchronized (lock) {
            Session session = sessions.get(playerId);
            if (session == null || flight == null || session.flight != flight) {
                return new Completion(false, List.of());
            }
            session.flight = null;
            if (nowMs - flight.startedAtMs > FETCH_TIMEOUT_MS) {
                settleAll(flight);
                return new Completion(false, List.of());
            }
            List<Waiter> drained = new ArrayList<>(flight.waiters);
            flight.waiters.clear();
            return new Completion(true, drained);
        }
    }

    void abandon(Flight flight, UUID playerId) {
        synchronized (lock) {
            Session session = sessions.get(playerId);
            if (session == null || flight == null || session.flight != flight) {
                return;
            }
            session.flight = null;
            settleAll(flight);
        }
    }

    void invalidate(UUID playerId) {
        synchronized (lock) {
            Session session = sessions.computeIfAbsent(playerId, ignored -> new Session());
            session.generation++;
            if (session.flight != null) {
                settleAll(session.flight);
                session.flight = null;
            }
        }
    }

    void clear(UUID playerId) {
        synchronized (lock) {
            Session session = sessions.remove(playerId);
            if (session != null && session.flight != null) {
                settleAll(session.flight);
                session.flight = null;
            }
        }
    }

    void clearAll() {
        synchronized (lock) {
            for (Session session : sessions.values()) {
                if (session.flight != null) {
                    settleAll(session.flight);
                    session.flight = null;
                }
            }
            sessions.clear();
        }
    }

    long generationOf(UUID playerId) {
        synchronized (lock) {
            Session session = sessions.get(playerId);
            return session == null ? 0L : session.generation;
        }
    }

    int sessionCount() {
        return sessions.size();
    }

    private static void settleAll(Flight flight) {
        for (Waiter waiter : flight.waiters) {
            waiter.trySettle();
        }
        flight.waiters.clear();
    }
}
