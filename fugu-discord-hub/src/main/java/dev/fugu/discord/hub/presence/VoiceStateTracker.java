package dev.fugu.discord.hub.presence;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Short-lived voice-channel state for TAB. Updated by the existing 30 second presence poll only;
 * TAB/PAPI reads never touch JDA.
 *
 * <p>The state is deliberately coarse: {@code IN_VOICE}, {@code NOT_IN_VOICE}, {@code UNKNOWN}
 * (not proven yet) and {@code UNSUPPORTED} (this server cannot read voice state). No channel name,
 * no Discord id and no game/custom status is stored, so they cannot leak.
 *
 * <p>{@code NOT_IN_VOICE} is only written after the voice channel lookup succeeded and returned
 * null. A failed or unavailable lookup maps to {@code UNKNOWN}, never to "not in voice".
 */
public final class VoiceStateTracker {
    public enum VoiceState {
        IN_VOICE,
        NOT_IN_VOICE,
        UNKNOWN,
        UNSUPPORTED
    }

    public record Entry(UUID minecraftUuid, VoiceState state, long updatedAtMillis) {
        public Entry {
            Objects.requireNonNull(minecraftUuid, "minecraftUuid");
            Objects.requireNonNull(state, "state");
        }

        @Override
        public String toString() {
            return "Entry[minecraftUuid="
                    + minecraftUuid
                    + ", state="
                    + state
                    + ", updatedAtMillis="
                    + updatedAtMillis
                    + "]";
        }
    }

    private final Map<UUID, Entry> byMinecraft = new ConcurrentHashMap<>();
    private final long ttlMillis;
    private final LongSupplier clock;

    public VoiceStateTracker(long ttlMillis) {
        this(ttlMillis, System::currentTimeMillis);
    }

    public VoiceStateTracker(long ttlMillis, LongSupplier clock) {
        this.ttlMillis = Math.max(5_000L, ttlMillis);
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Records a poll result. {@code UNKNOWN} never overwrites a known state and never refreshes its
     * TTL, so a stale "in voice" cannot be kept alive by repeated failed lookups. A definite
     * {@code UNSUPPORTED} replaces the previous state because it describes the capability, not a
     * momentary miss.
     */
    public void putObserved(UUID minecraftUuid, VoiceState state) {
        Objects.requireNonNull(minecraftUuid, "minecraftUuid");
        VoiceState next = state == null ? VoiceState.UNKNOWN : state;
        if (next == VoiceState.UNKNOWN) {
            return;
        }
        byMinecraft.put(
                minecraftUuid, new Entry(minecraftUuid, next, clock.getAsLong()));
    }

    public Optional<Entry> get(UUID minecraftUuid) {
        if (minecraftUuid == null) {
            return Optional.empty();
        }
        Entry entry = byMinecraft.get(minecraftUuid);
        if (entry == null) {
            return Optional.empty();
        }
        long now = clock.getAsLong();
        long age = now - entry.updatedAtMillis();
        if (age < 0 || age > ttlMillis) {
            byMinecraft.remove(minecraftUuid, entry);
            return Optional.empty();
        }
        return Optional.of(entry);
    }

    public void clear(UUID minecraftUuid) {
        if (minecraftUuid != null) {
            byMinecraft.remove(minecraftUuid);
        }
    }

    public int size() {
        return byMinecraft.size();
    }

    public static VoiceState fromProbe(DiscordSrvVoiceLookup.Probe probe) {
        if (probe == null) {
            return VoiceState.UNKNOWN;
        }
        return switch (probe) {
            case IN_VOICE -> VoiceState.IN_VOICE;
            case NOT_IN_VOICE -> VoiceState.NOT_IN_VOICE;
            case UNSUPPORTED -> VoiceState.UNSUPPORTED;
            case UNKNOWN -> VoiceState.UNKNOWN;
        };
    }
}
