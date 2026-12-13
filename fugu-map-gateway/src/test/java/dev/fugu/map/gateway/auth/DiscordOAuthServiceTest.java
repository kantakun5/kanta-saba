package dev.fugu.map.gateway.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.map.gateway.config.MapGatewayConfig;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DiscordOAuthServiceTest {

    private static final byte[] COOKIE_KEY =
            "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8);

    private static MapGatewayConfig baseConfig(boolean production, boolean allowDevMock) {
        return MapGatewayConfig.defaults().toBuilder()
                .production(production)
                .allowDevMockAuth(allowDevMock)
                .devMockToken("local-dev-mock-token-999")
                .discordClientId("123456789012345678")
                .discordOauthSecret("oauth-secret-0123456789abcdef")
                .mapGatewaySecret("gateway-secret-0123456789abcdef")
                .cookieSigningSecret(COOKIE_KEY)
                .build();
    }

    private static Map<String, String> parseQuery(String url) {
        String query = URI.create(url).getRawQuery();
        Map<String, String> out = new LinkedHashMap<>();
        for (String part : query.split("&")) {
            int eq = part.indexOf('=');
            String k = URLDecoder.decode(part.substring(0, eq), StandardCharsets.UTF_8);
            String v = URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8);
            out.put(k, v);
        }
        return out;
    }

    @Test
    void pkceS256AndSingleUseStateFlow(@TempDir Path tempDir) {
        UUID mcUuid = UUID.randomUUID();
        AtomicReference<String> capturedVerifier = new AtomicReference<>();
        DiscordOAuthClient client = (code, verifier, redirectUri) -> {
            capturedVerifier.set(verifier);
            return new DiscordOAuthService.DiscordUserProfile("disc-1", "steve", "SteveGlobal");
        };
        DiscordOAuthService.MemberVerifier verifier = discordId -> new DiscordOAuthService.MemberCheckResult(
                true, true, "LINKED", mcUuid, "Steve", "SteveDisc", "");

        try (SessionStore store = new SessionStore(tempDir.resolve("sessions.db"))) {
            DiscordOAuthService service = new DiscordOAuthService(
                    baseConfig(false, false), store, new SessionCookieSigner(COOKIE_KEY), client, verifier);

            long t0 = 1_000_000L;
            DiscordOAuthService.LoginStartResult start = service.startLogin("198.51.100.1", t0);
            assertTrue(start.allowed());
            assertEquals(302, start.httpStatus());
            Map<String, String> query = parseQuery(start.redirectUrl());
            assertEquals("S256", query.get("code_challenge_method"));
            String state = query.get("state");
            String challenge = query.get("code_challenge");
            assertNotNull(state);
            assertNotNull(challenge);

            DiscordOAuthService.AuthCallbackResult badCookie = service.handleCallback(
                    "code-1", state, "wrong-state-cookie", "198.51.100.1", t0 + 100L);
            assertFalse(badCookie.allowed());
            assertEquals(403, badCookie.httpStatus());

            DiscordOAuthService.AuthCallbackResult ok = service.handleCallback(
                    "code-1", state, "other=1; " + DiscordOAuthService.STATE_COOKIE_NAME + "=" + state, "198.51.100.1", t0 + 200L);
            assertTrue(ok.allowed());
            assertEquals(200, ok.httpStatus());
            assertEquals(challenge, OAuthStateStore.computeS256Challenge(capturedVerifier.get()));
            assertNotNull(ok.session());
            assertEquals(mcUuid, ok.session().mcUuid());
            assertTrue(ok.setCookieHeader().contains("HttpOnly"));

            String cookiePair = ok.setCookieHeader().split(";", 2)[0];
            assertTrue(service.authenticateCookie(cookiePair, t0 + 300L).isPresent());

            DiscordOAuthService.AuthCallbackResult replay = service.handleCallback(
                    "code-1", state, state, "198.51.100.1", t0 + 400L);
            assertFalse(replay.allowed());
            assertEquals(403, replay.httpStatus());
        }
    }

    @Test
    void stateStoreEnforces1024CapAndTtlExpiration(@TempDir Path tempDir) {
        UUID mcUuid = UUID.randomUUID();
        DiscordOAuthClient client = (c, v, r) -> new DiscordOAuthService.DiscordUserProfile("d1", "u", "g");
        DiscordOAuthService.MemberVerifier verifier = d -> new DiscordOAuthService.MemberCheckResult(
                true, true, "LINKED", mcUuid, "Steve", "D", "");

        try (SessionStore store = new SessionStore(tempDir.resolve("sessions.db"))) {
            DiscordOAuthService service = new DiscordOAuthService(
                    baseConfig(false, false),
                    store,
                    new SessionCookieSigner(COOKIE_KEY),
                    client,
                    verifier,
                    new OAuthStateStore(1024, 300_000L),
                    new IpRateLimiter(5_000, 60_000L));

            long t0 = 1_000_000L;
            String firstState = parseQuery(service.startLogin("198.51.100.1", t0).redirectUrl()).get("state");
            String lastState = firstState;
            for (int i = 1; i < 1025; i++) {
                lastState = parseQuery(service.startLogin("198.51.100.2", t0).redirectUrl()).get("state");
            }
            assertEquals(1024, service.stateStore().size());

            DiscordOAuthService.AuthCallbackResult evicted = service.handleCallback(
                    "c", firstState, firstState, "198.51.100.9", t0 + 10L);
            assertFalse(evicted.allowed());
            assertEquals(403, evicted.httpStatus());

            DiscordOAuthService.AuthCallbackResult expired = service.handleCallback(
                    "c", lastState, lastState, "198.51.100.9", t0 + 300_000L);
            assertFalse(expired.allowed());
            assertEquals(403, expired.httpStatus());
        }
    }

    @Test
    void ipRateLimitAllowsTenPerMinute(@TempDir Path tempDir) {
        DiscordOAuthClient client = (c, v, r) -> new DiscordOAuthService.DiscordUserProfile("d1", "u", "g");
        DiscordOAuthService.MemberVerifier verifier = d -> new DiscordOAuthService.MemberCheckResult(
                true, true, "LINKED", UUID.randomUUID(), "S", "D", "");

        try (SessionStore store = new SessionStore(tempDir.resolve("sessions.db"))) {
            DiscordOAuthService service = new DiscordOAuthService(
                    baseConfig(false, false), store, new SessionCookieSigner(COOKIE_KEY), client, verifier);
            long t0 = 2_000_000L;
            for (int i = 0; i < 10; i++) {
                assertTrue(service.startLogin("203.0.113.5", t0 + i * 100L).allowed());
            }
            DiscordOAuthService.LoginStartResult eleventh = service.startLogin("203.0.113.5", t0 + 2_000L);
            assertFalse(eleventh.allowed());
            assertEquals(429, eleventh.httpStatus());

            assertTrue(service.startLogin("203.0.113.6", t0 + 2_000L).allowed());
            assertTrue(service.startLogin("203.0.113.5", t0 + 60_000L).allowed());
        }
    }

    @Test
    void failsClosedWhenPaperDownOrUnlinkedOrBanned(@TempDir Path tempDir) {
        DiscordOAuthClient client = (c, v, r) -> new DiscordOAuthService.DiscordUserProfile("d1", "u", "g");
        try (SessionStore store = new SessionStore(tempDir.resolve("sessions.db"))) {
            DiscordOAuthService paperDown = new DiscordOAuthService(
                    baseConfig(false, false), store, new SessionCookieSigner(COOKIE_KEY), client,
                    id -> new DiscordOAuthService.MemberCheckResult(false, false, "UNAVAILABLE", null, "", "", "offline"));
            String st1 = parseQuery(paperDown.startLogin("127.0.0.1", 1000L).redirectUrl()).get("state");
            DiscordOAuthService.AuthCallbackResult r1 = paperDown.handleCallback("c", st1, st1, "127.0.0.1", 1100L);
            assertFalse(r1.allowed());
            assertEquals(503, r1.httpStatus());

            DiscordOAuthService unlinked = new DiscordOAuthService(
                    baseConfig(false, false), store, new SessionCookieSigner(COOKIE_KEY), client,
                    id -> new DiscordOAuthService.MemberCheckResult(true, false, "UNLINKED", null, "", "", "not_linked"));
            String st2 = parseQuery(unlinked.startLogin("127.0.0.2", 1000L).redirectUrl()).get("state");
            DiscordOAuthService.AuthCallbackResult r2 = unlinked.handleCallback("c", st2, st2, "127.0.0.2", 1100L);
            assertFalse(r2.allowed());
            assertEquals(403, r2.httpStatus());
            assertEquals("mc_unlinked", r2.errorCode());

            DiscordOAuthService banned = new DiscordOAuthService(
                    baseConfig(false, false), store, new SessionCookieSigner(COOKIE_KEY), client,
                    id -> new DiscordOAuthService.MemberCheckResult(true, false, "BANNED", UUID.randomUUID(), "Bad", "D", "banned"));
            String st3 = parseQuery(banned.startLogin("127.0.0.3", 1000L).redirectUrl()).get("state");
            DiscordOAuthService.AuthCallbackResult r3 = banned.handleCallback("c", st3, st3, "127.0.0.3", 1100L);
            assertFalse(r3.allowed());
            assertEquals(403, r3.httpStatus());
            assertEquals("mc_banned", r3.errorCode());
        }
    }

    @Test
    void devMockLoginEnforcesProxyHeaderRejectionAndTokenMatch(@TempDir Path tempDir) {
        UUID mcUuid = UUID.randomUUID();
        try (SessionStore store = new SessionStore(tempDir.resolve("sessions.db"))) {
            DiscordOAuthService devService = new DiscordOAuthService(
                    baseConfig(false, true), store, new SessionCookieSigner(COOKIE_KEY), null, null);

            Map<String, String> validHeaders = Map.of("x-fugu-dev-mock-token", "local-dev-mock-token-999");
            DiscordOAuthService.AuthCallbackResult ok = devService.handleDevMockLogin(
                    validHeaders, "disc-dev", mcUuid, "DevBot", "DevBot", 5_000L);
            assertTrue(ok.allowed());
            assertEquals(200, ok.httpStatus());

            for (String proxyHeader : new String[] {
                    "CF-Connecting-IP", "CF-Ray", "CF-Visitor",
                    "X-Forwarded-For", "X-Forwarded-Host", "X-Forwarded-Proto",
                    "Forwarded", "X-Real-IP", "True-Client-IP"}) {
                Map<String, String> proxied = Map.of(
                        "x-fugu-dev-mock-token", "local-dev-mock-token-999",
                        proxyHeader, "203.0.113.10");
                DiscordOAuthService.AuthCallbackResult denied = devService.handleDevMockLogin(
                        proxied, "disc-dev", mcUuid, "DevBot", "DevBot", 5_000L);
                assertFalse(denied.allowed());
                assertEquals(403, denied.httpStatus());
            }

            DiscordOAuthService.AuthCallbackResult badToken = devService.handleDevMockLogin(
                    Map.of("x-fugu-dev-mock-token", "wrong-token"), "disc-dev", mcUuid, "DevBot", "DevBot", 5_000L);
            assertFalse(badToken.allowed());
            assertEquals(403, badToken.httpStatus());

            DiscordOAuthService.AuthCallbackResult noToken = devService.handleDevMockLogin(
                    Map.of(), "disc-dev", mcUuid, "DevBot", "DevBot", 5_000L);
            assertFalse(noToken.allowed());
            assertEquals(403, noToken.httpStatus());

            DiscordOAuthService prodLike = new DiscordOAuthService(
                    baseConfig(true, false), store, new SessionCookieSigner(COOKIE_KEY), null, null);
            DiscordOAuthService.AuthCallbackResult prodDenied = prodLike.handleDevMockLogin(
                    validHeaders, "disc-dev", mcUuid, "DevBot", "DevBot", 5_000L);
            assertFalse(prodDenied.allowed());
            assertEquals(403, prodDenied.httpStatus());
        }
    }

    @Test
    void isSecureCookieReflectsProductionAndOrigin(@TempDir Path tempDir) {
        try (SessionStore store = new SessionStore(tempDir.resolve("sessions.db"))) {
            DiscordOAuthService httpDev = new DiscordOAuthService(
                    baseConfig(false, true).toBuilder().publicOrigin("http://127.0.0.1:8789").build(),
                    store, new SessionCookieSigner(COOKIE_KEY), null, null);
            assertFalse(httpDev.isSecureCookie());
            DiscordOAuthService.LoginStartResult httpStart = httpDev.startLogin("127.0.0.1", 1_000L);
            assertFalse(httpStart.stateCookieHeader().contains("; Secure"));
            DiscordOAuthService.AuthCallbackResult httpMock = httpDev.handleDevMockLogin(
                    Map.of("x-fugu-dev-mock-token", "local-dev-mock-token-999"),
                    "d1", UUID.randomUUID(), "Steve", "SteveD", 1_000L);
            assertFalse(httpMock.setCookieHeader().contains("; Secure"));

            DiscordOAuthService httpsDev = new DiscordOAuthService(
                    baseConfig(false, true).toBuilder().publicOrigin("https://KNT5.COM:443/").build(),
                    store, new SessionCookieSigner(COOKIE_KEY), null, null);
            assertTrue(httpsDev.isSecureCookie());
            assertTrue(httpsDev.startLogin("127.0.0.1", 1_000L).stateCookieHeader().contains("; Secure"));

            DiscordOAuthService prod = new DiscordOAuthService(
                    baseConfig(true, false), store, new SessionCookieSigner(COOKIE_KEY), null, null);
            assertTrue(prod.isSecureCookie());
            assertTrue(prod.startLogin("127.0.0.1", 1_000L).stateCookieHeader().contains("; Secure"));
        }
    }

    @Test
    void authenticateCookieSlidesExpiryWithoutUpdatingLastVerifiedAndEnforcesCaps(@TempDir Path tempDir) {
        long hourMs = 3_600_000L;
        long dayMs = 24L * hourMs;
        long sevenDaysMs = 7L * dayMs;
        long t0 = 10_000_000L;
        UUID mcUuid = UUID.randomUUID();
        SessionCookieSigner signer = new SessionCookieSigner(COOKIE_KEY);

        try (SessionStore store = new SessionStore(tempDir.resolve("sessions.db"))) {
            DiscordOAuthService service = new DiscordOAuthService(
                    baseConfig(false, true), store, signer, null, null);
            DiscordOAuthService.AuthCallbackResult login = service.handleDevMockLogin(
                    Map.of("x-fugu-dev-mock-token", "local-dev-mock-token-999"),
                    "disc-slide", mcUuid, "SlideUser", "SlideUser", t0);
            assertTrue(login.allowed());
            String cookiePair = login.setCookieHeader().split(";", 2)[0];

            // (a) Immediate through 11 hours: throttled, expiresAtMs unchanged
            SessionStore.WebSession at1s = service.authenticateCookie(cookiePair, t0 + 1_000L).orElseThrow();
            assertEquals(t0 + dayMs, at1s.expiresAtMs());
            assertEquals(t0, at1s.lastVerifiedMs());

            SessionStore.WebSession at11h = service.authenticateCookie(cookiePair, t0 + 11L * hourMs).orElseThrow();
            assertEquals(t0 + dayMs, at11h.expiresAtMs());
            assertEquals(t0, at11h.lastVerifiedMs());

            // (b) At 13 hours (remaining < 12h): slides to nowMs + 24h while keeping lastVerifiedMs unchanged
            long t13 = t0 + 13L * hourMs;
            SessionStore.WebSession at13h = service.authenticateCookie(cookiePair, t13).orElseThrow();
            assertEquals(t13 + dayMs, at13h.expiresAtMs());
            assertEquals(t0, at13h.lastVerifiedMs());
            SessionStore.WebSession persisted = store.findById(at13h.sessionId()).orElseThrow();
            assertEquals(t13 + dayMs, persisted.expiresAtMs());
            assertEquals(t0, persisted.lastVerifiedMs());

            // (c) Daily access slides up to 7-day hard cap and expires at 7 days
            long cursor = t13;
            while (cursor + 18L * hourMs < t0 + sevenDaysMs) {
                cursor += 18L * hourMs;
                SessionStore.WebSession active = service.authenticateCookie(cookiePair, cursor).orElseThrow();
                assertEquals(t0, active.lastVerifiedMs());
                assertTrue(active.expiresAtMs() <= t0 + sevenDaysMs);
            }
            SessionStore.WebSession nearCap = service.authenticateCookie(cookiePair, t0 + sevenDaysMs - hourMs).orElseThrow();
            assertEquals(t0 + sevenDaysMs, nearCap.expiresAtMs());
            assertEquals(t0, nearCap.lastVerifiedMs());
            assertTrue(service.authenticateCookie(cookiePair, t0 + sevenDaysMs).isEmpty());

            // (d) Inactive for >= 24 hours expires without sliding
            DiscordOAuthService.AuthCallbackResult idleLogin = service.handleDevMockLogin(
                    Map.of("x-fugu-dev-mock-token", "local-dev-mock-token-999"),
                    "disc-idle", mcUuid, "IdleUser", "IdleUser", t0);
            String idleCookie = idleLogin.setCookieHeader().split(";", 2)[0];
            assertTrue(service.authenticateCookie(idleCookie, t0 + dayMs).isEmpty());
            assertTrue(service.authenticateCookie(idleCookie, t0 + dayMs + 60_000L).isEmpty());
        }
    }
}
