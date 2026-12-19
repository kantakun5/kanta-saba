package dev.fugu.rpg.tab;

import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Minecraft inactivity tracker for TAB (5 minutes by default).
 *
 * <p>Only explicit player actions refresh the timestamp. There is no TAB event and no passive
 * server tick here, so opening the player list cannot clear AFK. Discord IDLE is not an input.
 *
 * <p>State rules:
 *
 * <ul>
 *   <li>Never seen (or logged out) is {@link Status#UNKNOWN}; it must not render as AFK.
 *   <li>A clock that moves backwards keeps the player ACTIVE instead of inventing AFK.
 *   <li>A very old activity timestamp is AFK, not UNKNOWN.
 *   <li>{@code afkSeconds == 0} disables the check (always ACTIVE while known).
 * </ul>
 */
public final class AfkTracker {
    public static final long DEFAULT_AFK_SECONDS = 300L;

    public enum Status {
        ACTIVE,
        AFK,
        /** Not tracked yet, logged out, or the tracker is not initialised. */
        UNKNOWN
    }

    private final long afkMillis;
    private final LongSupplier clock;
    private final Map<UUID, Long> lastActivity = new ConcurrentHashMap<>();

    public AfkTracker(long afkSeconds, LongSupplier clock) {
        long seconds = afkSeconds < 0 ? DEFAULT_AFK_SECONDS : afkSeconds;
        this.afkMillis =
                seconds == 0L
                        ? 0L
                        : seconds > Long.MAX_VALUE / 1000L
                                ? Long.MAX_VALUE
                                : seconds * 1000L;
        this.clock = clock;
    }

    /** Join is an explicit action. */
    public void onJoin(UUID id) {
        if (id != null) {
            lastActivity.put(id, clock.getAsLong());
        }
    }

    /** Logout drops the row; the next state is UNKNOWN, not AFK. */
    public void onQuit(UUID id) {
        if (id != null) {
            lastActivity.remove(id);
        }
    }

    /** Move / block / item / inventory / damage / chat / command. */
    public void markActivity(UUID id) {
        if (id != null) {
            lastActivity.put(id, clock.getAsLong());
        }
    }

    public Status status(UUID id) {
        if (id == null) {
            return Status.UNKNOWN;
        }
        Long at = lastActivity.get(id);
        if (at == null) {
            return Status.UNKNOWN;
        }
        if (afkMillis <= 0L) {
            return Status.ACTIVE;
        }
        long now = clock.getAsLong();
        if (now < at) {
            // Clock skew or a past value from before a restart. Do not guess AFK.
            return Status.ACTIVE;
        }
        return now - at >= afkMillis ? Status.AFK : Status.ACTIVE;
    }

    public OptionalLong lastActivityEpochMs(UUID id) {
        Long at = id == null ? null : lastActivity.get(id);
        return at == null ? OptionalLong.empty() : OptionalLong.of(at);
    }

    public void clear() {
        lastActivity.clear();
    }

    public long afkMillis() {
        return afkMillis;
    }
}
