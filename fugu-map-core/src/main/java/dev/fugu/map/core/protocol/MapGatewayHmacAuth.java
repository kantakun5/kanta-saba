package dev.fugu.map.core.protocol;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Objects;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Bidirectional HMAC-SHA256 challenge-response for the Paper &lt;-&gt; Gateway loopback
 * stream (FMG1). Each side issues a challenge carrying its own 32-byte CSPRNG nonce;
 * the peer answers with HMAC over deployment-id, both nonces and the challenge timestamp.
 * Verification is fail-closed: wrong nonce length, deployment mismatch, a timestamp
 * outside the +/-30s window, or a MAC length other than 32 bytes all fail.
 * Comparisons use {@link MessageDigest#isEqual} (constant time for equal-length inputs).
 *
 * <p>Both peers use this class symmetrically, but never with the same role in one
 * exchange: the challenger role is bound into the MAC, the responder must hold the
 * opposite role (reflection of a challenge back at its issuer is refused), and the
 * challenger verifies responses to its own challenge. Every MAC part is fed with a
 * 4-byte length prefix so field boundaries can never be shifted by crafted values
 * (for example a deployment-id containing ':' or NUL bytes).</p>
 */
public final class MapGatewayHmacAuth {
    public static final int NONCE_BYTES = 32;
    public static final int MAC_BYTES = 32;
    public static final long WINDOW_MS = 30_000L;
    public static final int MIN_SECRET_BYTES = 16;

    public enum Role {
        PAPER,
        GATEWAY
    }

    /** Immutable challenge issued by one peer. */
    public record Challenge(byte[] nonce, String deploymentId, long timestampMs, Role challengerRole) {
        public Challenge {
            Objects.requireNonNull(nonce, "nonce");
            Objects.requireNonNull(deploymentId, "deploymentId");
            Objects.requireNonNull(challengerRole, "challengerRole");
            nonce = nonce.clone();
            if (nonce.length != NONCE_BYTES) {
                throw new IllegalArgumentException("challenge nonce must be " + NONCE_BYTES + " bytes: " + nonce.length);
            }
            if (deploymentId.isEmpty()) {
                throw new IllegalArgumentException("deploymentId must not be empty");
            }
            if (timestampMs < 0) {
                throw new IllegalArgumentException("challenge timestampMs must be >= 0: " + timestampMs);
            }
        }

        @Override
        public byte[] nonce() {
            return nonce.clone();
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof Challenge other)) {
                return false;
            }
            return timestampMs == other.timestampMs && deploymentId.equals(other.deploymentId)
                    && challengerRole == other.challengerRole && Arrays.equals(nonce, other.nonce);
        }

        @Override
        public int hashCode() {
            int h = Objects.hash(deploymentId, timestampMs, challengerRole);
            return 31 * h + Arrays.hashCode(nonce);
        }
    }

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final byte[] DOMAIN = "FMG1-HMAC-AUTH-v1".getBytes(StandardCharsets.UTF_8);

    private final byte[] secret;
    private final String deploymentId;
    private final Role role;

    public MapGatewayHmacAuth(byte[] secret, String deploymentId, Role role) {
        Objects.requireNonNull(secret, "secret");
        Objects.requireNonNull(deploymentId, "deploymentId");
        Objects.requireNonNull(role, "role");
        if (secret.length < MIN_SECRET_BYTES) {
            throw new IllegalArgumentException("secret must be at least " + MIN_SECRET_BYTES + " bytes");
        }
        if (deploymentId.isEmpty() || deploymentId.length() > 128) {
            throw new IllegalArgumentException("deploymentId length out of range 1..128");
        }
        this.secret = secret.clone();
        this.deploymentId = deploymentId;
        this.role = role;
    }

    public MapGatewayHmacAuth(byte[] secret, String deploymentId) {
        this(secret, deploymentId, Role.PAPER);
    }

    public String deploymentId() {
        return deploymentId;
    }

    public Role role() {
        return role;
    }

    public static byte[] generateNonce() {
        byte[] nonce = new byte[NONCE_BYTES];
        SECURE_RANDOM.nextBytes(nonce);
        return nonce;
    }

    public Challenge createChallenge(long nowMs) {
        if (nowMs < 0) {
            throw new IllegalArgumentException("nowMs must be >= 0: " + nowMs);
        }
        return new Challenge(generateNonce(), deploymentId, nowMs, role);
    }

    public boolean isWithinWindow(Challenge challenge, long nowMs) {
        Objects.requireNonNull(challenge, "challenge");
        if (nowMs < 0) {
            return false;
        }
        long delta = nowMs - challenge.timestampMs();
        // Overflow-safe absolute check: timestamps are non-negative and bounded by epoch millis.
        return delta >= -WINDOW_MS && delta <= WINDOW_MS;
    }

    /**
     * Computes the response MAC for {@code challenge} using this peer's own nonce.
     * Throws if the challenge was issued by this peer's own role (reflection attack),
     * is for a different deployment, or is outside the time window.
     */
    public byte[] computeResponse(Challenge challenge, byte[] responderNonce, long nowMs) {
        Objects.requireNonNull(challenge, "challenge");
        Objects.requireNonNull(responderNonce, "responderNonce");
        if (responderNonce.length != NONCE_BYTES) {
            throw new IllegalArgumentException("responder nonce must be " + NONCE_BYTES + " bytes: "
                    + responderNonce.length);
        }
        if (challenge.challengerRole() == role) {
            throw new IllegalArgumentException(
                    "refusing to answer a challenge issued by own role " + role + " (reflection attack)");
        }
        if (!deploymentId.equals(challenge.deploymentId())) {
            throw new IllegalArgumentException("challenge deploymentId mismatch");
        }
        if (!isWithinWindow(challenge, nowMs)) {
            throw new IllegalArgumentException("challenge timestamp outside +/-" + WINDOW_MS + "ms window");
        }
        return responseMac(challenge, responderNonce);
    }

    /** Fail-closed verification. Any malformed input yields {@code false}, never an exception leak of secrets. */
    public boolean verifyResponse(Challenge challenge, byte[] responderNonce, byte[] mac, long nowMs) {
        if (challenge == null || responderNonce == null || mac == null) {
            return false;
        }
        if (mac.length != MAC_BYTES || responderNonce.length != NONCE_BYTES) {
            return false;
        }
        if (challenge.challengerRole() != role) {
            // Only the peer that issued the challenge (same role as the challenger) may verify it.
            return false;
        }
        if (!deploymentId.equals(challenge.deploymentId())) {
            return false;
        }
        if (!isWithinWindow(challenge, nowMs)) {
            return false;
        }
        byte[] expected = responseMac(challenge, responderNonce);
        return MessageDigest.isEqual(expected, mac);
    }

    private byte[] responseMac(Challenge challenge, byte[] responderNonce) {
        return hmac(secret, DOMAIN,
                challenge.challengerRole().name().getBytes(StandardCharsets.UTF_8),
                challenge.deploymentId().getBytes(StandardCharsets.UTF_8),
                challenge.nonce(), responderNonce, longToBytes(challenge.timestampMs()));
    }

    /** Feeds every part as {@code int32BE length || bytes}, making part boundaries unambiguous. */
    static byte[] hmac(byte[] key, byte[]... parts) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            for (byte[] part : parts) {
                mac.update(intToBytes(part.length));
                mac.update(part);
            }
            return mac.doFinal();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }

    private static byte[] intToBytes(int v) {
        return new byte[] { (byte) (v >>> 24), (byte) (v >>> 16), (byte) (v >>> 8), (byte) v };
    }

    public static byte[] hmacSha256(byte[] key, byte[] data) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(data, "data");
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }

    public static boolean constantTimeEquals(byte[] a, byte[] b) {
        if (a == null || b == null) {
            return false;
        }
        return MessageDigest.isEqual(a, b);
    }

    private static byte[] longToBytes(long v) {
        byte[] out = new byte[8];
        for (int i = 7; i >= 0; i--) {
            out[i] = (byte) (v & 0xFF);
            v >>>= 8;
        }
        return out;
    }
}
