package dev.fugu.potions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.event.player.PlayerResourcePackStatusEvent.Status;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PotionResourcePackServiceTest {

    @Test
    void resolvesAutoPortsForVerifySlots() {
        assertEquals(8169, PotionResourcePackService.resolvePort(0, 1123));
        assertEquals(8269, PotionResourcePackService.resolvePort(0, 1124));
        assertEquals(8369, PotionResourcePackService.resolvePort(0, 1125));
        assertEquals(8169, PotionResourcePackService.resolvePort(0, 25565));
        assertEquals(9123, PotionResourcePackService.resolvePort(9123, 1124));
    }

    @Test
    void discardRetriesOncePerSessionAndIgnoresOtherPacksOrTerminalStatuses(@TempDir Path tempDir)
            throws IOException {
        Path zipPath = tempDir.resolve("FuguPotions3D.zip");
        Files.write(zipPath, "PK\u0003\u0004dummy-zip".getBytes(StandardCharsets.UTF_8));

        PotionResourcePackService svc = new PotionResourcePackService(null, Logger.getLogger("test"));
        UUID playerId = UUID.randomUUID();
        UUID otherPackId = UUID.randomUUID();

        // Disabled service never retries
        assertFalse(svc.shouldRetryOnDiscard(playerId, PotionResourcePackService.PACK_ID, Status.DISCARDED));

        svc.startWith(zipPath, 0, 1124, "http://127.0.0.1:0", "/FuguPotions3D.zip", "Test", false);
        try {
            assertTrue(svc.enabled());

            // Different pack UUID or null inputs are ignored
            assertFalse(svc.shouldRetryOnDiscard(playerId, otherPackId, Status.DISCARDED));
            assertFalse(svc.shouldRetryOnDiscard(null, PotionResourcePackService.PACK_ID, Status.DISCARDED));
            assertFalse(svc.shouldRetryOnDiscard(playerId, PotionResourcePackService.PACK_ID, null));

            // Non-DISCARDED statuses never trigger retry
            assertFalse(svc.shouldRetryOnDiscard(playerId, PotionResourcePackService.PACK_ID, Status.DECLINED));
            assertFalse(svc.shouldRetryOnDiscard(playerId, PotionResourcePackService.PACK_ID, Status.FAILED_DOWNLOAD));
            assertFalse(svc.shouldRetryOnDiscard(playerId, PotionResourcePackService.PACK_ID, Status.ACCEPTED));
            assertFalse(svc.shouldRetryOnDiscard(playerId, PotionResourcePackService.PACK_ID, Status.FAILED_RELOAD));
            assertFalse(svc.shouldRetryOnDiscard(playerId, PotionResourcePackService.PACK_ID, Status.INVALID_URL));

            // DISCARDED retries once, then latches false to prevent loops
            assertTrue(svc.shouldRetryOnDiscard(playerId, PotionResourcePackService.PACK_ID, Status.DISCARDED));
            assertFalse(svc.shouldRetryOnDiscard(playerId, PotionResourcePackService.PACK_ID, Status.DISCARDED));

            // SUCCESSFULLY_LOADED releases latch
            assertFalse(svc.shouldRetryOnDiscard(playerId, PotionResourcePackService.PACK_ID, Status.SUCCESSFULLY_LOADED));
            assertTrue(svc.shouldRetryOnDiscard(playerId, PotionResourcePackService.PACK_ID, Status.DISCARDED));
            assertFalse(svc.shouldRetryOnDiscard(playerId, PotionResourcePackService.PACK_ID, Status.DISCARDED));

            // clearPlayerState releases latch
            svc.clearPlayerState(playerId);
            assertTrue(svc.shouldRetryOnDiscard(playerId, PotionResourcePackService.PACK_ID, Status.DISCARDED));
            assertFalse(svc.shouldRetryOnDiscard(playerId, PotionResourcePackService.PACK_ID, Status.DISCARDED));

            // stop() clears all latches; restarting permits retry again
            svc.stop();
            assertFalse(svc.shouldRetryOnDiscard(playerId, PotionResourcePackService.PACK_ID, Status.DISCARDED));
            svc.startWith(zipPath, 0, 1124, "http://127.0.0.1:0", "/FuguPotions3D.zip", "Test", false);
            assertTrue(svc.shouldRetryOnDiscard(playerId, PotionResourcePackService.PACK_ID, Status.DISCARDED));
        } finally {
            svc.stop();
        }
    }
}
