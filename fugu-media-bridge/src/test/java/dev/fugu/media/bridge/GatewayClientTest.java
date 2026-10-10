package dev.fugu.media.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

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
}
