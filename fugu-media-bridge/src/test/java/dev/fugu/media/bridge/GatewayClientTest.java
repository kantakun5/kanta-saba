package dev.fugu.media.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class GatewayClientTest {
    @Test
    void extractsTokenField() {
        assertEquals(
                "abc.def",
                GatewayClient.extractJsonString("{\"ok\":true,\"token\":\"abc.def\"}", "token"));
    }

    @Test
    void missingField() {
        assertNull(GatewayClient.extractJsonString("{\"ok\":true}", "token"));
    }

    @Test
    void controlUrlMustBeLoopback() {
        assertTrue(GatewayClient.isLoopback("http://127.0.0.1:8787"));
        assertTrue(GatewayClient.isLoopback("http://localhost:8787"));
        assertFalse(GatewayClient.isLoopback("http://practically-terrier.tun.ply.gg:58136"));
        assertFalse(GatewayClient.isLoopback("not a url"));
    }
}
