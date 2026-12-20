package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * B-296 L4: source-level wiring contract — generation counters are owned by
 * {@code FuguCompanionClient} only (incremented once each, before the voice
 * handlers), {@code FuguHudStateTicker.register()} is called exactly once
 * before the END_CLIENT_TICK registration, and the preview gate in
 * {@code VoicePlaybackService.tick} admits ChatScreen or (VoiceMessageScreen
 * + PREVIEW). Live tick/screen behavior needs a game instance, hence the
 * repo contract-test pattern (same as FuguHudStateTickerTest).
 */
class B296L4WiringContractTest {

    private static String readClientSource(String relative) {
        Path moduleRelative = Path.of("src/client/java/" + relative);
        Path path = Files.exists(moduleRelative)
                ? moduleRelative
                : Path.of("fugu-companion-fabric/src/client/java/" + relative);
        assertTrue(Files.exists(path), "client source missing: " + path);
        try {
            return Files.readString(path, StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new AssertionError("Failed to read " + path, e);
        }
    }

    private static int occurrences(String text, String needle) {
        int count = 0;
        for (int i = text.indexOf(needle); i >= 0; i = text.indexOf(needle, i + needle.length())) {
            count++;
        }
        return count;
    }

    @Test
    void generationCountersHaveASingleIncrementSiteEach() {
        String client =
                readClientSource("dev/fugu/companion/fabric/client/FuguCompanionClient.java");
        assertTrue(client.contains("public static long connectionGeneration()"));
        assertTrue(client.contains("public static long worldGeneration()"));
        assertEquals(1, occurrences(client, "CONNECTION_GENERATION.incrementAndGet()"));
        assertEquals(1, occurrences(client, "WORLD_GENERATION.incrementAndGet()"));
        // Increment happens before the existing voice handlers run.
        assertTrue(
                client.indexOf("CONNECTION_GENERATION.incrementAndGet()")
                        < client.indexOf("ChatVoiceUi.onDisconnect()"));
        assertTrue(
                client.indexOf("WORLD_GENERATION.incrementAndGet()")
                        < client.indexOf("ChatVoiceUi.onLevelChange()"));
        // Existing handler calls stay (no-arg signatures preserved).
        assertTrue(client.contains("ChatVoiceUi.onDisconnect();"));
        assertTrue(client.contains("ChatVoiceUi.onLevelChange();"));
    }

    @Test
    void hudTickerIsRegisteredOnceBeforeTickRegistration() {
        String client =
                readClientSource("dev/fugu/companion/fabric/client/FuguCompanionClient.java");
        assertEquals(1, occurrences(client, "FuguHudStateTicker.register()"));
        assertTrue(
                client.indexOf("FuguHudStateTicker.register()")
                        < client.indexOf("ClientTickEvents.END_CLIENT_TICK.register"));
        assertTrue(client.contains("ChatVoiceUi.tick(client);"));
        assertTrue(client.contains("VoicePlaybackService.tick(client);"));
    }

    @Test
    void previewGateAdmitsVoiceScreenOnlyForPreviewKind() {
        String service =
                readClientSource(
                        "dev/fugu/companion/fabric/client/voice/VoicePlaybackService.java");
        assertTrue(service.contains("screen instanceof ChatScreen"));
        assertTrue(service.contains("screen instanceof VoiceMessageScreen"));
        assertTrue(service.contains("MODEL.kind() == VoicePlaybackModel.Kind.PREVIEW"));
        assertTrue(service.contains("stopForScreenChange()"));
    }
}
