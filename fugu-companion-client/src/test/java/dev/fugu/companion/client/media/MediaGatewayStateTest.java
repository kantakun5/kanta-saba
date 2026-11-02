package dev.fugu.companion.client.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MediaGatewayStateTest {

    @BeforeEach
    @AfterEach
    void reset() {
        MediaGatewayState.clear();
        MediaGatewayState.localGateway("");
    }

    @Test
    void remoteServerUsesTheOfferGateway() {
        MediaGatewayState.localGateway("http://127.0.0.1:8787");
        MediaGatewayState.localServer(false);
        MediaGatewayState.accept("http://public.example:58136");

        assertEquals("http://public.example:58136", MediaGatewayState.serverGateway());
        assertEquals(
                "http://public.example:58136",
                MediaGatewayState.fetchGateway("http://public.example:58136"));
        assertEquals(
                List.of("http://public.example:58136"),
                MediaGatewayState.fetchOrder("http://public.example:58136"));
    }

    @Test
    void loopbackServerFetchesFromTheLocalGatewayFirst() {
        MediaGatewayState.localGateway("http://127.0.0.1:8787");
        MediaGatewayState.localServer(true);
        MediaGatewayState.accept("http://public.example:58136");

        assertEquals(
                "http://127.0.0.1:8787",
                MediaGatewayState.fetchGateway("http://public.example:58136"));
        assertEquals(
                List.of("http://127.0.0.1:8787", "http://public.example:58136"),
                MediaGatewayState.fetchOrder("http://public.example:58136"));
    }

    @Test
    void loopbackServerWithoutAConfiguredGatewayUsesTheOffer() {
        MediaGatewayState.localGateway(" ");
        MediaGatewayState.localServer(true);

        assertEquals(
                "http://public.example:58136",
                MediaGatewayState.fetchGateway("http://public.example:58136"));
    }

    @Test
    void clearResetsTheConnectionButKeepsTheLocalConfiguration() {
        MediaGatewayState.localGateway("http://127.0.0.1:8787");
        MediaGatewayState.localServer(true);
        MediaGatewayState.accept("http://public.example:58136", "grant-1");

        MediaGatewayState.clear();

        assertFalse(MediaGatewayState.localServer());
        assertTrue(MediaGatewayState.serverGateway().isEmpty());
        assertTrue(MediaGatewayState.serverGrant().isEmpty());
        assertEquals("http://127.0.0.1:8787", MediaGatewayState.localGateway());
    }

    @Test
    void grantTravelsWithTheServerGateway() {
        MediaGatewayState.accept("http://public.example:58136", "grant-1");
        assertEquals("grant-1", MediaGatewayState.serverGrant());
        MediaGatewayState.accept("http://public.example:58136");
        assertTrue(MediaGatewayState.serverGrant().isEmpty());
    }
}
