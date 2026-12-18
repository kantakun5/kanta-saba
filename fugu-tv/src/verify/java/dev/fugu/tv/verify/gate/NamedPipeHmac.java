package dev.fugu.tv.verify.gate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** HMAC-SHA256 named-pipe token helpers (constant-time comparison). */
public final class NamedPipeHmac {

    private NamedPipeHmac() {}

    public static String hmacSha256Hex(byte[] secret, String message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Challenge bound to run/phase/pid so a captured token cannot be replayed across boots. */
    public static String tokenFor(byte[] secret, String outerRunId, String phase, long pid) {
        return hmacSha256Hex(secret, outerRunId + "|" + phase + "|" + pid);
    }

    public static boolean verifyToken(byte[] secret, String outerRunId, String phase, long pid, String actual) {
        if (secret == null || actual == null || actual.isBlank()) {
            return false;
        }
        String expected = tokenFor(secret, outerRunId, phase, pid);
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8), actual.trim().getBytes(StandardCharsets.UTF_8));
    }
}
