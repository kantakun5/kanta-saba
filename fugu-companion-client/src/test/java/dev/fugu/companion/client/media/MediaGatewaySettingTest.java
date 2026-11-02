package dev.fugu.companion.client.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class MediaGatewaySettingTest {
    @Test
    void serverHintWinsOverEverything() {
        assertEquals(
                "http://public.example:58136",
                MediaGatewaySetting.choose(
                        "http://public.example:58136",
                        "http://session.example:8787",
                        "http://file.example:8787"));
    }

    @Test
    void sessionWinsOverTheFile() {
        assertEquals(
                "http://session.example:8787",
                MediaGatewaySetting.choose(
                        " ", "http://session.example:8787", "http://file.example:8787"));
    }

    @Test
    void fileWinsOverTheBuiltInDefault() {
        assertEquals(
                "http://file.example:8787",
                MediaGatewaySetting.choose(null, null, "http://file.example:8787"));
    }

    @Test
    void fallsBackToLoopbackWhenEverythingIsBlank() {
        assertEquals(MediaGatewaySetting.DEFAULT_GATEWAY, MediaGatewaySetting.choose("", " ", null));
    }

    @Test
    void loopbackServerTriesTheFileGatewayFirstButKeepsThePublicFallback() {
        assertEquals(
                List.of(
                        "http://file.example:8787",
                        "http://public.example:58136",
                        "http://session.example:8787"),
                MediaGatewaySetting.uploadOrder(
                        "http://public.example:58136",
                        "http://session.example:8787",
                        "http://file.example:8787",
                        true));
        assertEquals(
                "http://file.example:8787",
                MediaGatewaySetting.choose(
                        "http://public.example:58136",
                        "http://session.example:8787",
                        "http://file.example:8787",
                        true));
    }

    @Test
    void remoteServerTriesTheServerHintFirst() {
        assertEquals(
                List.of("http://public.example:58136", "http://session.example:8787", "http://file.example:8787"),
                MediaGatewaySetting.uploadOrder(
                        "http://public.example:58136",
                        "http://session.example:8787",
                        "http://file.example:8787",
                        false));
    }

    @Test
    void duplicateCandidatesAreRemoved() {
        assertEquals(
                List.of("http://same.example:8787"),
                MediaGatewaySetting.uploadOrder(
                        "http://same.example:8787", null, "http://same.example:8787/", true));
    }

    @Test
    void detectsLoopbackServerAddresses() {
        assertTrue(MediaGatewaySetting.isLoopbackAddress("127.0.0.1:1123"));
        assertTrue(MediaGatewaySetting.isLoopbackAddress("127.0.0.2"));
        assertTrue(MediaGatewaySetting.isLoopbackAddress("localhost:25565"));
        assertTrue(MediaGatewaySetting.isLoopbackAddress("[::1]:1123"));
        assertTrue(MediaGatewaySetting.isLoopbackAddress("::1"));
        assertFalse(MediaGatewaySetting.isLoopbackAddress("192.168.0.10:25565"));
        assertFalse(MediaGatewaySetting.isLoopbackAddress("example.com"));
        assertFalse(MediaGatewaySetting.isLoopbackAddress("127.0.0.999"));
    }
}
