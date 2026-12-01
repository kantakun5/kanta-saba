package dev.fugu.companion.fabric.jukebox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.jukebox.core.protocol.JukeboxProtocol;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class VanillaDiscMatchTest {
    @Test
    void standaloneVanillaDiscIsCompleteNoOp() {
        JukeboxClientState state = new JukeboxClientState();
        Optional<JukeboxClientState.VanillaDiscInterrupt> match =
                state.matchVanillaDiscInterrupt("minecraft:overworld", 10.5, 64.5, 10.5, "minecraft:music_disc.cat");
        assertTrue(match.isEmpty(), "Standalone vanilla disc with no server interrupt must not be intercepted");
    }

    @Test
    void matchesExactCoordinateSoundIdAndEpochButRejectsAdjacentJukebox() {
        JukeboxClientState state = new JukeboxClientState();
        Map<String, Object> upsert = new LinkedHashMap<>();
        upsert.put("sessionId", "sess-disc-1");
        upsert.put("instanceId", "inst-1");
        upsert.put("ownerUuid", "11111111-1111-1111-1111-111111111111");
        upsert.put("ownerName", "Steve");
        upsert.put("mode", "VANILLA_DISC");
        upsert.put("world", "world");
        upsert.put("x", 10.0);
        upsert.put("y", 64.0);
        upsert.put("z", 10.0);
        upsert.put("maxRange", 48.0);
        upsert.put("discSoundId", "music_disc.cat");
        upsert.put("interruptEpoch", 7L);
        state.handleS2cBytes(JukeboxProtocol.encodeEnvelope("SESSION_UPSERT", upsert));

        // Exact center match with Paper 'world' <-> Fabric 'minecraft:overworld' and namespace normalization
        Optional<JukeboxClientState.VanillaDiscInterrupt> exact =
                state.matchVanillaDiscInterrupt("minecraft:overworld", 10.5, 64.5, 10.5, "minecraft:music_disc.cat");
        assertTrue(exact.isPresent());
        assertEquals("sess-disc-1", exact.get().sessionId());
        assertEquals(7L, exact.get().interruptEpoch());

        // Adjacent second jukebox at (11, 64, 10) -> sound at (11.5, 64.5, 10.5) is 1.0m away > 0.6m -> MUST NOT match
        assertTrue(
                state.matchVanillaDiscInterrupt("minecraft:overworld", 11.5, 64.5, 10.5, "minecraft:music_disc.cat")
                        .isEmpty());

        // Different disc sound id at same coordinate -> MUST NOT match
        assertTrue(
                state.matchVanillaDiscInterrupt("minecraft:overworld", 10.5, 64.5, 10.5, "minecraft:music_disc.blocks")
                        .isEmpty());

        // Different world -> MUST NOT match
        assertTrue(
                state.matchVanillaDiscInterrupt("minecraft:the_nether", 10.5, 64.5, 10.5, "minecraft:music_disc.cat")
                        .isEmpty());

        // SESSION_STOP clears interrupt snapshot immediately
        Map<String, Object> stop = new LinkedHashMap<>();
        stop.put("sessionId", "sess-disc-1");
        stop.put("instanceId", "inst-1");
        stop.put("interruptEpoch", 7L);
        state.handleS2cBytes(JukeboxProtocol.encodeEnvelope("SESSION_STOP", stop));

        assertTrue(
                state.matchVanillaDiscInterrupt("minecraft:overworld", 10.5, 64.5, 10.5, "minecraft:music_disc.cat")
                        .isEmpty());
    }

    @Test
    void ignoresZeroInterruptEpochAndNonVanillaModes() {
        JukeboxClientState state = new JukeboxClientState();
        Map<String, Object> zeroEpoch = new LinkedHashMap<>();
        zeroEpoch.put("sessionId", "sess-zero");
        zeroEpoch.put("mode", "VANILLA_DISC");
        zeroEpoch.put("world", "minecraft:overworld");
        zeroEpoch.put("x", 5.5);
        zeroEpoch.put("y", 70.5);
        zeroEpoch.put("z", 5.5);
        zeroEpoch.put("discSoundId", "minecraft:music_disc.mellohi");
        zeroEpoch.put("interruptEpoch", 0L);
        state.handleS2cBytes(JukeboxProtocol.encodeEnvelope("SESSION_UPSERT", zeroEpoch));

        assertTrue(
                state.matchVanillaDiscInterrupt("minecraft:overworld", 5.5, 70.5, 5.5, "minecraft:music_disc.mellohi")
                        .isEmpty());
    }
}
