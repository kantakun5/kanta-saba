package dev.fugu.map.gateway.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Bounded, single-use OAuth2 state + PKCE (S256) store.
 *
 * <p>Uses 128-bit CSPRNG {@code state}, 256-bit CSPRNG {@code code_verifier}, enforces
 * {@code maxEntries} (default 1024) and {@code ttlMs} (default 5 minutes), and consumes
 * state with constant-time comparison.
 */
public final class OAuthStateStore {
    public static final int DEFAULT_MAX_ENTRIES = 1024;
    public static final long DEFAULT_TTL_MS = 5L * 60_000L;
    private static final int STATE_BYTES = 16; // 128-bit
    private static final int CODE_VERIFIER_BYTES = 32;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    public record PendingState(
            String state,
            String codeVerifier,
            String codeChallenge,
            long createdAtMs,
            long expiresAtMs) {}

    private final int maxEntries;
    private final long ttlMs;
    private final LinkedHashMap<String, PendingState> entries = new LinkedHashMap<>();

    public OAuthStateStore() {
        this(DEFAULT_MAX_ENTRIES, DEFAULT_TTL_MS);
    }

    public OAuthStateStore(int maxEntries, long ttlMs) {
        if (maxEntries < 1) {
            throw new IllegalArgumentException("maxEntries must be >= 1");
        }
        if (ttlMs < 1_000L) {
            throw new IllegalArgumentException("ttlMs must be >= 1000");
        }
        this.maxEntries = maxEntries;
        this.ttlMs = ttlMs;
    }

    public synchronized PendingState issue(long nowMs) {
        purgeExpiredLocked(nowMs);
        while (entries.size() >= maxEntries) {
            Iterator<String> it = entries.keySet().iterator();
            if (!it.hasNext()) {
                break;
            }
            it.next();
            it.remove();
        }
        String state = randomBase64Url(STATE_BYTES);
        String verifier = randomBase64Url(CODE_VERIFIER_BYTES);
        String challenge = computeS256Challenge(verifier);
        long expiresAtMs = nowMs > Long.MAX_VALUE - ttlMs ? Long.MAX_VALUE : nowMs + ttlMs;
        PendingState pending = new PendingState(state, verifier, challenge, nowMs, expiresAtMs);
        entries.put(state, pending);
        return pending;
    }

    public synchronized Optional<PendingState> consumeAndVerify(
            String stateParam, String stateCookie, long nowMs) {
        purgeExpiredLocked(nowMs);
        if (stateParam == null || stateParam.isBlank() || stateCookie == null || stateCookie.isBlank()) {
            return Optional.empty();
        }
        byte[] paramBytes = stateParam.getBytes(StandardCharsets.UTF_8);
        byte[] cookieBytes = stateCookie.getBytes(StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(paramBytes, cookieBytes)) {
            return Optional.empty();
        }
        PendingState removed = entries.remove(stateParam);
        if (removed == null || removed.expiresAtMs() <= nowMs) {
            return Optional.empty();
        }
        return Optional.of(removed);
    }

    public synchronized int size() {
        return entries.size();
    }

    public int maxEntries() {
        return maxEntries;
    }

    public long ttlMs() {
        return ttlMs;
    }

    public static String computeS256Challenge(String codeVerifier) {
        if (codeVerifier == null || codeVerifier.isBlank()) {
            throw new IllegalArgumentException("codeVerifier must not be blank");
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(codeVerifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hashed);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private void purgeExpiredLocked(long nowMs) {
        Iterator<Map.Entry<String, PendingState>> it = entries.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().expiresAtMs() <= nowMs) {
                it.remove();
            }
        }
    }

    private static String randomBase64Url(int numBytes) {
        byte[] buf = new byte[numBytes];
        SECURE_RANDOM.nextBytes(buf);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
    }
}
