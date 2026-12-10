package dev.fugu.potions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.pack.UnifiedResourcePackService;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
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

    @Test
    void startDelegatingToUnifiedStopsPreviousStandaloneServerAndStopClearsUnified(@TempDir Path tempDir)
            throws IOException {
        Path zipPath = tempDir.resolve("FuguPotions3D.zip");
        Files.write(zipPath, "PK\u0003\u0004dummy-zip".getBytes(StandardCharsets.UTF_8));

        UnifiedResourcePackService stub = new UnifiedResourcePackService() {
            @Override
            public boolean isActive() {
                return true;
            }

            @Override
            public boolean sendToPlayer(UUID playerId) {
                return true;
            }

            @Override
            public String downloadUrl() {
                return "https://example.com/packs/FuguUnifiedPack.zip";
            }

            @Override
            public String sha1Hex() {
                return "fedcba9876543210fedcba9876543210fedcba98";
            }

            @Override
            public int boundPort() {
                return 8165;
            }
        };

        AtomicReference<UnifiedResourcePackService> unifiedRef = new AtomicReference<>(null);
        PotionResourcePackService svc =
                new PotionResourcePackService(null, Logger.getLogger("test"), unifiedRef::get);
        try {
            // Start standalone first
            svc.startWith(zipPath, 0, 1124, "", "/FuguPotions3D.zip", "Test", false);
            int standalonePort = svc.boundPort();
            assertTrue(standalonePort > 0);

            // Switch to unified delegation via start(config) -> old standalone server must be closed
            unifiedRef.set(stub);
            svc.start(new YamlConfiguration());
            assertTrue(svc.enabled());
            assertEquals("https://example.com/packs/FuguUnifiedPack.zip", svc.downloadUrl());
            assertEquals(8165, svc.boundPort());

            // Verify standalone port can be re-bound (i.e. old HttpServer was stopped)
            try (ServerSocket rebound = new ServerSocket(standalonePort)) {
                assertEquals(standalonePort, rebound.getLocalPort());
            }

            // stop() clears unified delegation
            svc.stop();
            assertFalse(svc.enabled());
            assertEquals(0, svc.boundPort());
        } finally {
            svc.stop();
        }
    }
}
