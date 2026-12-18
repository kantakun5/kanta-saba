package dev.fugu.discord.hub.presence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class VoiceStateTrackerTest {
    @Test
    void storesAndReadsVoiceState() {
        VoiceStateTracker tracker = new VoiceStateTracker(60_000L);
        UUID player = UUID.randomUUID();

        tracker.putObserved(player, VoiceStateTracker.VoiceState.IN_VOICE);
        assertEquals(
                VoiceStateTracker.VoiceState.IN_VOICE,
                tracker.get(player).orElseThrow().state());
    }

    @Test
    void entryExpiresAfterTtl() {
        AtomicLong clock = new AtomicLong(1_000_000L);
        VoiceStateTracker tracker = new VoiceStateTracker(60_000L, clock::get);
        UUID player = UUID.randomUUID();
        tracker.putObserved(player, VoiceStateTracker.VoiceState.IN_VOICE);

        clock.addAndGet(60_001L);

        assertTrue(tracker.get(player).isEmpty());
        assertEquals(0, tracker.size());
    }

    @Test
    void unknownDoesNotClobberKnownState() {
        VoiceStateTracker tracker = new VoiceStateTracker(60_000L);
        UUID player = UUID.randomUUID();
        tracker.putObserved(player, VoiceStateTracker.VoiceState.NOT_IN_VOICE);

        tracker.putObserved(player, VoiceStateTracker.VoiceState.UNKNOWN);

        assertEquals(
                VoiceStateTracker.VoiceState.NOT_IN_VOICE,
                tracker.get(player).orElseThrow().state());
    }

    @Test
    void unknownDoesNotRefreshTtl() {
        AtomicLong clock = new AtomicLong(1_000_000L);
        VoiceStateTracker tracker = new VoiceStateTracker(60_000L, clock::get);
        UUID player = UUID.randomUUID();
        tracker.putObserved(player, VoiceStateTracker.VoiceState.IN_VOICE);

        clock.addAndGet(50_000L);
        tracker.putObserved(player, VoiceStateTracker.VoiceState.UNKNOWN);
        clock.addAndGet(10_001L);

        // A stale "in voice" must not be kept alive by a failed lookup.
        assertTrue(tracker.get(player).isEmpty());
    }

    @Test
    void unsupportedReplacesKnownState() {
        VoiceStateTracker tracker = new VoiceStateTracker(60_000L);
        UUID player = UUID.randomUUID();
        tracker.putObserved(player, VoiceStateTracker.VoiceState.IN_VOICE);

        tracker.putObserved(player, VoiceStateTracker.VoiceState.UNSUPPORTED);

        assertEquals(
                VoiceStateTracker.VoiceState.UNSUPPORTED,
                tracker.get(player).orElseThrow().state());
    }

    @Test
    void nullStateIsTreatedAsUnknownAndDoesNotCreateEntry() {
        VoiceStateTracker tracker = new VoiceStateTracker(60_000L);
        UUID player = UUID.randomUUID();

        tracker.putObserved(player, null);

        assertTrue(tracker.get(player).isEmpty());
    }

    @Test
    void clearDropsTheEntry() {
        VoiceStateTracker tracker = new VoiceStateTracker(60_000L);
        UUID player = UUID.randomUUID();
        tracker.putObserved(player, VoiceStateTracker.VoiceState.IN_VOICE);

        tracker.clear(player);
        tracker.clear(null);

        assertTrue(tracker.get(player).isEmpty());
        assertTrue(tracker.get(null).isEmpty());
    }

    @Test
    void entryToStringHasNoChannelName() {
        VoiceStateTracker tracker = new VoiceStateTracker(60_000L);
        UUID player = UUID.randomUUID();
        tracker.putObserved(player, VoiceStateTracker.VoiceState.IN_VOICE);

        String text = tracker.get(player).orElseThrow().toString().toLowerCase();

        assertFalse(text.contains("channel"));
        assertFalse(text.contains("voicechannel"));
        assertTrue(text.contains("in_voice"));
    }

    @Test
    void probeMappingIsExplicit() {
        assertEquals(
                VoiceStateTracker.VoiceState.IN_VOICE,
                VoiceStateTracker.fromProbe(DiscordSrvVoiceLookup.Probe.IN_VOICE));
        assertEquals(
                VoiceStateTracker.VoiceState.NOT_IN_VOICE,
                VoiceStateTracker.fromProbe(DiscordSrvVoiceLookup.Probe.NOT_IN_VOICE));
        assertEquals(
                VoiceStateTracker.VoiceState.UNSUPPORTED,
                VoiceStateTracker.fromProbe(DiscordSrvVoiceLookup.Probe.UNSUPPORTED));
        assertEquals(
                VoiceStateTracker.VoiceState.UNKNOWN,
                VoiceStateTracker.fromProbe(DiscordSrvVoiceLookup.Probe.UNKNOWN));
        assertEquals(
                VoiceStateTracker.VoiceState.UNKNOWN, VoiceStateTracker.fromProbe(null));
    }
}
