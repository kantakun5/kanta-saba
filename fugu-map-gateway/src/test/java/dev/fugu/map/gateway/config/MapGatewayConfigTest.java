package dev.fugu.map.gateway.config;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MapGatewayConfigTest {

    private static byte[] validCookieKey() {
        return "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8);
    }

    private static MapGatewayConfig.Builder validProdBuilder() {
        return MapGatewayConfig.defaults().toBuilder()
                .production(true)
                .allowDevMockAuth(false)
                .discordClientId("123456789012345678")
                .mapGatewaySecret("prod-gateway-secret-1234567890")
                .discordOauthSecret("prod-discord-oauth-secret-12345")
                .cookieSigningSecret(validCookieKey());
    }

    @Test
    void defaultsValidateInDevMode() {
        assertDoesNotThrow(() -> MapGatewayConfig.defaults().validateOrThrow());
    }

    @Test
    void validProductionConfigPasses() {
        MapGatewayConfig cfg = validProdBuilder().build().validateOrThrow();
        assertTrue(cfg.production());
        assertFalse(cfg.allowDevMockAuth());
    }

    @Test
    void productionWithAllowDevMockAuthThrows() {
        MapGatewayConfig cfg = validProdBuilder().allowDevMockAuth(true).build();
        assertThrows(IllegalStateException.class, cfg::validateOrThrow);
    }

    @Test
    void productionRejectsEmptyDevAndShortSecrets() {
        assertThrows(IllegalStateException.class,
                () -> validProdBuilder().mapGatewaySecret("").build().validateOrThrow());
        assertThrows(IllegalStateException.class,
                () -> validProdBuilder().mapGatewaySecret("dev").build().validateOrThrow());
        assertThrows(IllegalStateException.class,
                () -> validProdBuilder().mapGatewaySecret("short-15-chars!").build().validateOrThrow());

        assertThrows(IllegalStateException.class,
                () -> validProdBuilder().discordOauthSecret("").build().validateOrThrow());
        assertThrows(IllegalStateException.class,
                () -> validProdBuilder().discordOauthSecret("dev").build().validateOrThrow());
        assertThrows(IllegalStateException.class,
                () -> validProdBuilder().discordOauthSecret("123456789012345").build().validateOrThrow());

        assertThrows(IllegalStateException.class,
                () -> validProdBuilder().cookieSigningSecret(new byte[31]).build().validateOrThrow());
        assertThrows(IllegalStateException.class,
                () -> validProdBuilder().discordClientId("  ").build().validateOrThrow());
    }

    @Test
    void nonLoopbackHostsAreRejected() {
        assertThrows(RuntimeException.class,
                () -> MapGatewayConfig.defaults().toBuilder().publicHost("0.0.0.0").build().validateOrThrow());
        assertThrows(RuntimeException.class,
                () -> MapGatewayConfig.defaults().toBuilder().publicHost("example.com").build().validateOrThrow());
        assertThrows(RuntimeException.class,
                () -> MapGatewayConfig.defaults().toBuilder().paperHost("192.168.1.50").build().validateOrThrow());
        assertThrows(RuntimeException.class,
                () -> MapGatewayConfig.defaults().toBuilder()
                        .mediaGatewayBaseUrl("http://10.0.0.8:8787")
                        .build().validateOrThrow());
    }

    @Test
    void limitsEnforcedOnWsRadiusAndJukeboxChunkBytes() {
        assertThrows(IllegalArgumentException.class,
                () -> MapGatewayConfig.defaults().toBuilder().maxWsGlobal(0).build().validateOrThrow());
        assertThrows(IllegalArgumentException.class,
                () -> MapGatewayConfig.defaults().toBuilder().maxWsGlobal(129).build().validateOrThrow());
        assertThrows(IllegalArgumentException.class,
                () -> MapGatewayConfig.defaults().toBuilder().maxWsGlobal(4).maxWsPerUser(5).build().validateOrThrow());
        assertThrows(IllegalArgumentException.class,
                () -> MapGatewayConfig.defaults().toBuilder().maxWsPerUser(0).build().validateOrThrow());
        assertThrows(IllegalArgumentException.class,
                () -> MapGatewayConfig.defaults().toBuilder().maxChunkSubscribeRadius(0).build().validateOrThrow());
        assertThrows(IllegalArgumentException.class,
                () -> MapGatewayConfig.defaults().toBuilder().maxChunkSubscribeRadius(13).build().validateOrThrow());
        assertThrows(IllegalArgumentException.class,
                () -> MapGatewayConfig.defaults().toBuilder().jukeboxMaxChunkBytes(1023).build().validateOrThrow());
        assertThrows(IllegalArgumentException.class,
                () -> MapGatewayConfig.defaults().toBuilder().jukeboxMaxChunkBytes(1_048_577).build().validateOrThrow());
    }

    @Test
    void cookieSigningSecretReturnsDefensiveClone() {
        byte[] input = validCookieKey();
        MapGatewayConfig cfg = validProdBuilder().cookieSigningSecret(input).build();
        input[0] ^= (byte) 0xFF;

        byte[] copy1 = cfg.cookieSigningSecret();
        assertArrayEquals(validCookieKey(), copy1);
        copy1[0] ^= (byte) 0xFF;
        assertArrayEquals(validCookieKey(), cfg.cookieSigningSecret());
    }

    @Test
    void toStringDoesNotLeakSecrets() {
        String gwSecret = "SUPER-SECRET-GATEWAY-KEY-987654";
        String oauthSecret = "SUPER-SECRET-OAUTH-KEY-123456";
        String mockToken = "SUPER-SECRET-DEV-MOCK-TOKEN";
        byte[] cookieKey = "COOKIE-SECRET-KEY-SHOULD-NOT-APPEAR-IN-LOG".getBytes(StandardCharsets.UTF_8);

        MapGatewayConfig cfg = validProdBuilder()
                .mapGatewaySecret(gwSecret)
                .discordOauthSecret(oauthSecret)
                .devMockToken(mockToken)
                .cookieSigningSecret(cookieKey)
                .build();
        String rendered = cfg.toString();
        assertFalse(rendered.contains(gwSecret));
        assertFalse(rendered.contains(oauthSecret));
        assertFalse(rendered.contains(mockToken));
        assertFalse(rendered.contains("COOKIE-SECRET-KEY"));
        assertTrue(rendered.contains("[REDACTED]"));
    }

    @Test
    void fromPropertiesAndArgsAndEnvLoadFiles(@TempDir Path tempDir) throws IOException {
        Path gwSecretFile = tempDir.resolve("map-gateway.secret");
        Path oauthSecretFile = tempDir.resolve("discord-oauth.secret");
        Path cookieSecretFile = tempDir.resolve("cookie-signing.secret");
        Files.writeString(gwSecretFile, "gateway-file-secret-value-123456\n", StandardCharsets.UTF_8);
        Files.writeString(oauthSecretFile, "oauth-file-secret-value-12345678\n", StandardCharsets.UTF_8);
        Files.writeString(cookieSecretFile, "cookie-file-secret-value-at-least-32-bytes\n", StandardCharsets.UTF_8);

        Properties props = new Properties();
        props.setProperty("public-port", "8889");
        props.setProperty("paper-port", "8890");
        props.setProperty("allowed-emoji-ids", "123456789012345678,987654321098765432");
        MapGatewayConfig fromProps = MapGatewayConfig.fromProperties(props).validateOrThrow();
        assertEquals(8889, fromProps.publicPort());
        assertEquals(8890, fromProps.paperPort());
        assertEquals(Set.of("123456789012345678", "987654321098765432"), fromProps.allowedEmojiIds());

        Map<String, String> env = Map.of(
                "FUGU_MAP_PRODUCTION", "true",
                "FUGU_MAP_DISCORD_CLIENT_ID", "client-123",
                "FUGU_MAP_GATEWAY_SECRET_FILE", gwSecretFile.toString(),
                "FUGU_MAP_DISCORD_OAUTH_SECRET_FILE", oauthSecretFile.toString(),
                "FUGU_MAP_COOKIE_SIGNING_SECRET_FILE", cookieSecretFile.toString());
        String[] args = new String[] {"--public-port=8989", "--paper-port", "8990"};

        MapGatewayConfig merged = MapGatewayConfig.fromArgsAndEnv(args, env).validateOrThrow();
        assertTrue(merged.production());
        assertEquals(8989, merged.publicPort());
        assertEquals(8990, merged.paperPort());
        assertEquals("gateway-file-secret-value-123456", merged.mapGatewaySecret());
        assertEquals("oauth-file-secret-value-12345678", merged.discordOauthSecret());
        assertEquals("cookie-file-secret-value-at-least-32-bytes",
                new String(merged.cookieSigningSecret(), StandardCharsets.UTF_8));
    }

    @Test
    void productionRejectsPlaceholderAllZeroAndLowEntropySecrets() {
        String[] weakTexts = new String[] {
                "changeme-1234567890",
                "change-me-1234567890",
                "placeholder-secret-12345",
                "replace-me-with-real-key",
                "replace_me_with_real_key",
                "example-oauth-secret-123",
                "todo-set-real-secret-123",
                "dummy-secret-value-12345",
                "test-secret-0123456789",
                "dev-gateway-secret-12345",
                "0000000000000000",
                "aaaaaaaaaaaaaaaa",
                "abababababababab"
        };
        for (String weak : weakTexts) {
            assertThrows(IllegalStateException.class,
                    () -> validProdBuilder().mapGatewaySecret(weak).build().validateOrThrow(),
                    "expected rejection for mapGatewaySecret=" + weak);
            assertThrows(IllegalStateException.class,
                    () -> validProdBuilder().discordOauthSecret(weak).build().validateOrThrow(),
                    "expected rejection for discordOauthSecret=" + weak);
        }

        assertThrows(IllegalStateException.class,
                () -> validProdBuilder().cookieSigningSecret(new byte[32]).build().validateOrThrow());
        byte[] lowEntropyBytes = "abababababababababababababababab".getBytes(StandardCharsets.UTF_8);
        assertThrows(IllegalStateException.class,
                () -> validProdBuilder().cookieSigningSecret(lowEntropyBytes).build().validateOrThrow());
        byte[] placeholderBytes = "placeholder-cookie-signing-key-12".getBytes(StandardCharsets.UTF_8);
        assertThrows(IllegalStateException.class,
                () -> validProdBuilder().cookieSigningSecret(placeholderBytes).build().validateOrThrow());
    }

    @Test
    void publicOriginNormalizationAndProductionHttpsEnforcement() {
        MapGatewayConfig normalized = MapGatewayConfig.defaults().toBuilder()
                .publicOrigin("https://KNT5.COM:443/")
                .build()
                .validateOrThrow();
        assertEquals("https://knt5.com", normalized.normalizedPublicOrigin());

        MapGatewayConfig httpDefaultPort = MapGatewayConfig.defaults().toBuilder()
                .publicOrigin("http://LOCALHOST:80/")
                .build()
                .validateOrThrow();
        assertEquals("http://localhost", httpDefaultPort.normalizedPublicOrigin());

        MapGatewayConfig customPort = MapGatewayConfig.defaults().toBuilder()
                .publicOrigin("https://KNT5.COM:8443/")
                .build()
                .validateOrThrow();
        assertEquals("https://knt5.com:8443", customPort.normalizedPublicOrigin());

        assertThrows(IllegalArgumentException.class,
                () -> MapGatewayConfig.defaults().toBuilder().publicOrigin("https://knt5.com/map").build().validateOrThrow());
        assertThrows(IllegalArgumentException.class,
                () -> MapGatewayConfig.defaults().toBuilder().publicOrigin("https://knt5.com?q=1").build().validateOrThrow());
        assertThrows(IllegalArgumentException.class,
                () -> MapGatewayConfig.defaults().toBuilder().publicOrigin("https://user@knt5.com").build().validateOrThrow());

        assertThrows(IllegalStateException.class,
                () -> validProdBuilder().publicOrigin("http://knt5.com").build().validateOrThrow());
        assertThrows(IllegalStateException.class,
                () -> validProdBuilder().discordRedirectUri("http://knt5.com/map/auth/callback").build().validateOrThrow());
    }

    @Test
    void normalizeEnvIgnoresUnprefixedOsEnvironmentVariables() {
        Map<String, String> env = Map.of(
                "FUGU_MAP_PRODUCTION", "true",
                "PRODUCTION", "false",
                "CONFIG", "/nonexistent/should-be-ignored.properties",
                "PUBLIC_PORT", "1234",
                "FUGU_MAP_DISCORD_CLIENT_ID", "client-123",
                "FUGU_MAP_GATEWAY_SECRET", "prod-gateway-secret-1234567890",
                "FUGU_MAP_DISCORD_OAUTH_SECRET", "prod-discord-oauth-secret-12345",
                "FUGU_MAP_COOKIE_SIGNING_SECRET", "0123456789abcdef0123456789abcdef");
        MapGatewayConfig cfg = MapGatewayConfig.fromArgsAndEnv(new String[0], env).validateOrThrow();
        assertTrue(cfg.production());
        assertEquals(MapGatewayConfig.DEFAULT_PUBLIC_PORT, cfg.publicPort());
    }

    @Test
    void fromArgsAndEnvAutoProvisionsCookieSecretInDevMode(@TempDir Path tempDir) throws IOException {
        Map<String, String> env = Map.of("FUGU_MAP_DATA_DIR", tempDir.toString());
        MapGatewayConfig first = MapGatewayConfig.fromArgsAndEnv(new String[0], env).validateOrThrow();
        assertFalse(first.production());
        assertTrue(first.cookieSigningSecret().length >= 32);
        Path secretFile = tempDir.resolve("cookie-signing.secret");
        assertTrue(Files.isRegularFile(secretFile));

        MapGatewayConfig second = MapGatewayConfig.fromArgsAndEnv(new String[0], env).validateOrThrow();
        assertArrayEquals(first.cookieSigningSecret(), second.cookieSigningSecret());
    }
}
