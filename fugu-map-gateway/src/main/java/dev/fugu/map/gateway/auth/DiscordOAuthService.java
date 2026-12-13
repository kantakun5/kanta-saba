package dev.fugu.map.gateway.auth;

import dev.fugu.map.gateway.config.MapGatewayConfig;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Discord OAuth2 (PKCE S256 + single-use 128-bit state) and Fail-Closed session issuer.
 */
public final class DiscordOAuthService {
    public static final String STATE_COOKIE_NAME = "fugu_map_oauth_state";
    public static final String DISCORD_AUTHORIZE_URL = "https://discord.com/oauth2/authorize";
    public static final String DEV_MOCK_TOKEN_HEADER = "x-fugu-dev-mock-token";

    @FunctionalInterface
    public interface MemberVerifier {
        MemberCheckResult verifyByDiscordId(String discordUserId);
    }

    public record MemberCheckResult(
            boolean paperAvailable,
            boolean allowed,
            String status,
            UUID mcUuid,
            String mcName,
            String discordName,
            String reason) {
        public MemberCheckResult {
            status = status == null ? "" : status;
            mcName = mcName == null ? "" : mcName;
            discordName = discordName == null ? "" : discordName;
            reason = reason == null ? "" : reason;
        }
    }

    @FunctionalInterface
    public interface DiscordOAuthClient {
        DiscordUserProfile exchangeCodeAndFetchUser(String code, String codeVerifier, String redirectUri)
                throws IOException;
    }

    public record DiscordUserProfile(String discordUserId, String username, String globalName) {
        public DiscordUserProfile {
            discordUserId = discordUserId == null ? "" : discordUserId;
            username = username == null ? "" : username;
            globalName = globalName == null ? "" : globalName;
        }
    }

    public record LoginStartResult(
            boolean allowed,
            int httpStatus,
            String errorCode,
            String redirectUrl,
            String stateCookieHeader) {}

    public record AuthCallbackResult(
            boolean allowed,
            int httpStatus,
            String errorCode,
            SessionStore.WebSession session,
            String setCookieHeader,
            String clearStateCookieHeader) {}

    private final MapGatewayConfig config;
    private final SessionStore sessionStore;
    private final SessionCookieSigner cookieSigner;
    private final DiscordOAuthClient oauthClient;
    private final MemberVerifier memberVerifier;
    private final OAuthStateStore stateStore;
    private final IpRateLimiter loginRateLimiter;
    private final IpRateLimiter callbackRateLimiter;

    public DiscordOAuthService(
            MapGatewayConfig config,
            SessionStore sessionStore,
            SessionCookieSigner cookieSigner,
            MemberVerifier memberVerifier) {
        this(
                config,
                sessionStore,
                cookieSigner,
                new HttpDiscordOAuthClient(Objects.requireNonNull(config, "config")),
                memberVerifier);
    }

    public DiscordOAuthService(
            MapGatewayConfig config,
            SessionStore sessionStore,
            DiscordOAuthClient oauthClient,
            MemberVerifier memberVerifier) {
        this(
                config,
                sessionStore,
                new SessionCookieSigner(Objects.requireNonNull(config, "config").cookieSigningSecret()),
                oauthClient,
                memberVerifier);
    }

    public DiscordOAuthService(
            MapGatewayConfig config,
            SessionStore sessionStore,
            SessionCookieSigner cookieSigner,
            DiscordOAuthClient oauthClient,
            MemberVerifier memberVerifier) {
        this(
                config,
                sessionStore,
                cookieSigner,
                oauthClient,
                memberVerifier,
                new OAuthStateStore(
                        Objects.requireNonNull(config, "config").oauthStateMaxEntries(),
                        config.oauthStateTtlMs()),
                new IpRateLimiter(config.loginRatePerMin(), IpRateLimiter.DEFAULT_WINDOW_MS));
    }

    public DiscordOAuthService(
            MapGatewayConfig config,
            SessionStore sessionStore,
            SessionCookieSigner cookieSigner,
            DiscordOAuthClient oauthClient,
            MemberVerifier memberVerifier,
            OAuthStateStore stateStore,
            IpRateLimiter loginRateLimiter) {
        this.config = Objects.requireNonNull(config, "config");
        this.sessionStore = Objects.requireNonNull(sessionStore, "sessionStore");
        this.cookieSigner = Objects.requireNonNull(cookieSigner, "cookieSigner");
        this.oauthClient = oauthClient;
        this.memberVerifier = memberVerifier;
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore");
        this.loginRateLimiter = Objects.requireNonNull(loginRateLimiter, "loginRateLimiter");
        this.callbackRateLimiter = new IpRateLimiter(config.loginRatePerMin(), IpRateLimiter.DEFAULT_WINDOW_MS);
    }

    public LoginStartResult startLogin(String clientIp, long nowMs) {
        if (config.discordClientId().isBlank() || config.discordRedirectUri().isBlank()) {
            return new LoginStartResult(false, 503, "oauth_not_configured", null, null);
        }
        if (!loginRateLimiter.tryAcquire(clientIp, nowMs)) {
            return new LoginStartResult(false, 429, "rate_limited", null, null);
        }
        OAuthStateStore.PendingState pending = stateStore.issue(nowMs);
        String redirectUrl = DISCORD_AUTHORIZE_URL
                + "?response_type=code"
                + "&client_id=" + urlEncode(config.discordClientId())
                + "&scope=identify"
                + "&redirect_uri=" + urlEncode(config.discordRedirectUri())
                + "&state=" + urlEncode(pending.state())
                + "&code_challenge=" + urlEncode(pending.codeChallenge())
                + "&code_challenge_method=S256";
        int ttlSec = (int) Math.min(Integer.MAX_VALUE, Math.max(1L, stateStore.ttlMs() / 1000L));
        String stateCookie = buildStateCookieHeader(pending.state(), ttlSec);
        return new LoginStartResult(true, 302, "", redirectUrl, stateCookie);
    }

    public AuthCallbackResult handleCallback(
            String code, String stateParam, String stateCookie, String clientIp, long nowMs) {
        String clearStateCookie = buildClearStateCookieHeader();
        if (!callbackRateLimiter.tryAcquire(clientIp, nowMs)) {
            return new AuthCallbackResult(false, 429, "rate_limited", null, null, clearStateCookie);
        }
        String resolvedStateCookie = extractStateCookieValue(stateCookie);
        if (code == null || code.isBlank() || stateParam == null || stateParam.isBlank()
                || resolvedStateCookie.isBlank()) {
            return new AuthCallbackResult(false, 400, "missing_oauth_params", null, null, clearStateCookie);
        }
        Optional<OAuthStateStore.PendingState> pendingOpt =
                stateStore.consumeAndVerify(stateParam, resolvedStateCookie, nowMs);
        if (pendingOpt.isEmpty()) {
            return new AuthCallbackResult(false, 403, "invalid_or_expired_state", null, null, clearStateCookie);
        }
        if (oauthClient == null) {
            return new AuthCallbackResult(false, 503, "oauth_client_unavailable", null, null, clearStateCookie);
        }
        DiscordUserProfile profile;
        try {
            profile = oauthClient.exchangeCodeAndFetchUser(
                    code, pendingOpt.get().codeVerifier(), config.discordRedirectUri());
        } catch (IOException | RuntimeException ex) {
            return new AuthCallbackResult(false, 502, "discord_oauth_failed", null, null, clearStateCookie);
        }
        if (profile == null || profile.discordUserId().isBlank()) {
            return new AuthCallbackResult(false, 502, "discord_profile_invalid", null, null, clearStateCookie);
        }
        if (memberVerifier == null) {
            return new AuthCallbackResult(false, 503, "paper_unavailable", null, null, clearStateCookie);
        }
        MemberCheckResult check;
        try {
            check = memberVerifier.verifyByDiscordId(profile.discordUserId());
        } catch (RuntimeException ex) {
            return new AuthCallbackResult(false, 503, "paper_unavailable", null, null, clearStateCookie);
        }
        if (check == null || !check.paperAvailable()) {
            return new AuthCallbackResult(false, 503, "paper_unavailable", null, null, clearStateCookie);
        }
        if (!check.allowed() || check.mcUuid() == null) {
            String errorCode = mapDenialCode(check);
            return new AuthCallbackResult(false, 403, errorCode, null, null, clearStateCookie);
        }

        String mcName = !check.mcName().isBlank() ? check.mcName() : check.mcUuid().toString();
        String discordName = !check.discordName().isBlank()
                ? check.discordName()
                : (!profile.globalName().isBlank() ? profile.globalName() : profile.username());

        SessionStore.WebSession session = sessionStore.createSession(
                profile.discordUserId(), mcUuidOrThrow(check.mcUuid()), mcName, discordName, nowMs, config.sessionTtlMs());
        String setCookie = buildSessionCookieHeader(session.sessionId());
        return new AuthCallbackResult(true, 200, "", session, setCookie, clearStateCookie);
    }

    public AuthCallbackResult handleDevMockLogin(
            Map<String, String> headersLowercase,
            String discordUserId,
            UUID mcUuid,
            String mcName,
            String discordName,
            long nowMs) {
        if (config.production() || !config.allowDevMockAuth()) {
            return new AuthCallbackResult(false, 403, "dev_mock_disabled", null, null, null);
        }
        Map<String, String> headers = normalizeLowercaseKeys(headersLowercase);
        for (String key : headers.keySet()) {
            if (key.startsWith("x-forwarded-")
                    || key.startsWith("cf-")
                    || "forwarded".equals(key)
                    || "x-real-ip".equals(key)
                    || "true-client-ip".equals(key)) {
                return new AuthCallbackResult(false, 403, "proxy_header_forbidden", null, null, null);
            }
        }
        String expectedToken = config.devMockToken();
        if (expectedToken == null || expectedToken.isBlank()) {
            return new AuthCallbackResult(false, 403, "dev_mock_token_not_configured", null, null, null);
        }
        String providedToken = headers.get(DEV_MOCK_TOKEN_HEADER);
        if (providedToken == null
                || !MessageDigest.isEqual(
                        expectedToken.getBytes(StandardCharsets.UTF_8),
                        providedToken.getBytes(StandardCharsets.UTF_8))) {
            return new AuthCallbackResult(false, 403, "invalid_dev_mock_token", null, null, null);
        }
        if (discordUserId == null || discordUserId.isBlank() || mcUuid == null || mcName == null || mcName.isBlank()) {
            return new AuthCallbackResult(false, 400, "invalid_mock_identity", null, null, null);
        }
        String safeDiscordName = (discordName == null || discordName.isBlank()) ? mcName : discordName;
        SessionStore.WebSession session = sessionStore.createSession(
                discordUserId.trim(), mcUuid, mcName.trim(), safeDiscordName.trim(), nowMs, config.sessionTtlMs());
        String setCookie = buildSessionCookieHeader(session.sessionId());
        return new AuthCallbackResult(true, 200, "", session, setCookie, null);
    }

    public Optional<SessionStore.WebSession> authenticateCookie(String cookieHeader, long nowMs) {
        Map<String, String> cookies = SessionCookieSigner.parseCookies(cookieHeader);
        String rawSid = cookies.get(SessionCookieSigner.COOKIE_NAME);
        if (rawSid == null || rawSid.isBlank()) {
            return Optional.empty();
        }
        Optional<String> sessionIdOpt = cookieSigner.verifyAndExtract(rawSid);
        if (sessionIdOpt.isEmpty()) {
            return Optional.empty();
        }
        Optional<SessionStore.WebSession> sessionOpt = sessionStore.findValidSession(sessionIdOpt.get(), nowMs);
        if (sessionOpt.isEmpty()) {
            return Optional.empty();
        }
        SessionStore.WebSession session = sessionOpt.get();
        long remainingMs = session.expiresAtMs() - nowMs;
        long hardCapMs = safeAdd(session.createdAtMs(), config.sessionMaxLifetimeMs());
        if (remainingMs < config.sessionTtlMs() / 2L && session.expiresAtMs() < hardCapMs) {
            return sessionStore.touchSession(
                    session.sessionId(),
                    nowMs,
                    config.sessionTtlMs(),
                    config.sessionMaxLifetimeMs(),
                    false);
        }
        return sessionOpt;
    }

    public OAuthStateStore stateStore() {
        return stateStore;
    }

    public boolean isSecureCookie() {
        return config.production() || config.normalizedPublicOrigin().startsWith("https://");
    }

    private String buildSessionCookieHeader(String sessionId) {
        String signed = cookieSigner.sign(sessionId);
        int maxAgeSec = (int) Math.min(Integer.MAX_VALUE, Math.max(1L, config.sessionMaxLifetimeMs() / 1000L));
        return cookieSigner.buildSetCookieHeader(signed, isSecureCookie(), maxAgeSec);
    }

    private String buildStateCookieHeader(String state, int maxAgeSeconds) {
        return STATE_COOKIE_NAME + "=" + state
                + "; Path=/map/auth; HttpOnly; SameSite=Lax; Max-Age=" + Math.max(0, maxAgeSeconds)
                + (isSecureCookie() ? "; Secure" : "");
    }

    private String buildClearStateCookieHeader() {
        return STATE_COOKIE_NAME + "=; Path=/map/auth; HttpOnly; SameSite=Lax; Max-Age=0"
                + (isSecureCookie() ? "; Secure" : "");
    }

    private static String mapDenialCode(MemberCheckResult check) {
        String status = check.status().toUpperCase(Locale.ROOT);
        return switch (status) {
            case "BANNED" -> "mc_banned";
            case "NOT_IN_GUILD" -> "not_in_guild";
            case "CONFLICT" -> "identity_conflict";
            case "UNLINKED", "TOMBSTONED" -> "mc_unlinked";
            case "UNAVAILABLE" -> "paper_unavailable";
            default -> check.reason().isBlank() ? "member_not_allowed" : check.reason();
        };
    }

    private static Map<String, String> normalizeLowercaseKeys(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null) {
                out.put(entry.getKey().trim().toLowerCase(Locale.ROOT), entry.getValue());
            }
        }
        return out;
    }

    private static UUID mcUuidOrThrow(UUID mcUuid) {
        return Objects.requireNonNull(mcUuid, "mcUuid");
    }

    private static String extractStateCookieValue(String rawStateCookie) {
        if (rawStateCookie == null || rawStateCookie.isBlank()) {
            return "";
        }
        String trimmed = rawStateCookie.trim();
        if (trimmed.indexOf('=') >= 0) {
            Map<String, String> parsed = SessionCookieSigner.parseCookies(trimmed);
            String value = parsed.get(STATE_COOKIE_NAME);
            return value == null ? "" : value.trim();
        }
        return trimmed;
    }

    private static long safeAdd(long a, long b) {
        if (b > 0 && a > Long.MAX_VALUE - b) {
            return Long.MAX_VALUE;
        }
        if (b < 0 && a < Long.MIN_VALUE - b) {
            return Long.MIN_VALUE;
        }
        return a + b;
    }

    private static String urlEncode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
