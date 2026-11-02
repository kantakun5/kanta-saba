package dev.fugu.media.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class GatewayOriginTest {
    @Test
    void acceptsPlainHttpAndHttpsOrigins() {
        assertEquals(
                "http://practically-terrier.tun.ply.gg:58136",
                GatewayOrigin.accept("http://practically-terrier.tun.ply.gg:58136").orElseThrow());
        assertEquals(
                "https://media.example.com",
                GatewayOrigin.accept(" https://media.example.com/ ").orElseThrow());
        assertEquals(
                "http://127.0.0.1:8787",
                GatewayOrigin.accept("http://127.0.0.1:8787/").orElseThrow());
    }

    @Test
    void rejectsPathsQueriesFragmentsAndUserInfo() {
        assertTrue(GatewayOrigin.accept("http://host/path").isEmpty());
        assertTrue(GatewayOrigin.accept("http://host/?x=1").isEmpty());
        assertTrue(GatewayOrigin.accept("http://host/#frag").isEmpty());
        assertTrue(GatewayOrigin.accept("http://user@host:8787").isEmpty());
        assertTrue(GatewayOrigin.accept("ftp://host:8787").isEmpty());
        assertTrue(GatewayOrigin.accept("javascript:alert(1)").isEmpty());
        assertTrue(GatewayOrigin.accept("http://host:0").isEmpty());
        assertTrue(GatewayOrigin.accept("http://host:99999").isEmpty());
    }

    @Test
    void rejectsBlankAndOversize() {
        assertTrue(GatewayOrigin.accept(null).isEmpty());
        assertTrue(GatewayOrigin.accept("").isEmpty());
        assertTrue(GatewayOrigin.accept("http://" + "a".repeat(GatewayOrigin.MAX_CHARS)).isEmpty());
    }
}
