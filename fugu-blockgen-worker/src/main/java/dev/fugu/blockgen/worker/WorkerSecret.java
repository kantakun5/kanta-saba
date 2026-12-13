package dev.fugu.blockgen.worker;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;

/**
 * Shared-secret handling with the same discipline as {@code GatewaySecret}:
 * production rejects the dev placeholder and short secrets, non-ASCII is rejected,
 * and secret values are never included in messages/logs.
 */
public final class WorkerSecret {
    public static final String DEV = "dev-only-change-me";
    public static final int MIN_PRODUCTION_LENGTH = 16;
    public static final int MAX_FILE_BYTES = 4096;
    public static final String WARNING =
            "shared secret is the built-in dev default; it is not a production secret";

    public record Decision(boolean ok, String code, String secret, String warning) {
        static Decision fail(String code) { return new Decision(false, code, null, null); }
        static Decision ready(String secret, String warning) { return new Decision(true, null, secret, warning); }
    }

    private WorkerSecret() {}

    public static Decision resolve(boolean production, String inline, Path file) {
        return resolve(production, inline, file, false);
    }

    public static Decision resolve(boolean production, String inline, Path file, boolean allowDevSecret) {
        if (file != null) return fromFile(production, file, allowDevSecret);
        return fromInline(production, inline, allowDevSecret);
    }

    /** Throws {@link IllegalArgumentException} carrying only a stable code, never the secret. */
    public static String resolveOrThrow(boolean production, String inline, Path file, boolean allowDevSecret) {
        Decision d = resolve(production, inline, file, allowDevSecret);
        if (!d.ok()) throw new IllegalArgumentException("secret rejected: " + d.code());
        return d.secret();
    }

    /** Constant-time comparison without logging either value. */
    public static boolean matches(String presented, String expected) {
        if (presented == null || expected == null) return false;
        byte[] a = presented.getBytes(StandardCharsets.UTF_8);
        byte[] b = expected.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(a, b);
    }

    private static Decision fromFile(boolean production, Path file, boolean allowDevSecret) {
        try {
            if (Files.isSymbolicLink(file)) return Decision.fail("SECRET_FILE_INVALID");
            java.nio.file.attribute.BasicFileAttributes attrs;
            try {
                attrs = Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class,
                        java.nio.file.LinkOption.NOFOLLOW_LINKS);
            } catch (java.io.IOException e) {
                return Decision.fail("SECRET_FILE_MISSING");
            }
            if (attrs.isOther() || !attrs.isRegularFile()) {
                return Decision.fail("SECRET_FILE_INVALID");
            }
            if (!Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                return Decision.fail("SECRET_FILE_MISSING");
            }
            if (Files.size(file) > MAX_FILE_BYTES) return Decision.fail("SECRET_TOO_LONG");
            String text = Files.readString(file, StandardCharsets.UTF_8);
            return accept(production, firstLine(text), allowDevSecret);
        } catch (IOException ex) {
            return Decision.fail("SECRET_UNREADABLE");
        }
    }

    private static Decision fromInline(boolean production, String inline, boolean allowDevSecret) {
        if (inline == null || inline.isBlank()) {
            if (allowDevSecret && !production) return Decision.ready(DEV, WARNING);
            return Decision.fail("EMPTY_SECRET");
        }
        return accept(production, inline.trim(), allowDevSecret);
    }

    private static Decision accept(boolean production, String secret, boolean allowDevSecret) {
        if (secret == null || secret.isBlank()) return Decision.fail("EMPTY_SECRET");
        if (!printableAscii(secret)) return Decision.fail("SECRET_CHARS");
        if (DEV.equals(secret)) {
            if (production || !allowDevSecret) return Decision.fail("DEV_SECRET_REFUSED");
            return Decision.ready(DEV, WARNING);
        }
        if (production && secret.length() < MIN_PRODUCTION_LENGTH) return Decision.fail("SECRET_TOO_SHORT");
        return Decision.ready(secret, null);
    }

    static String firstLine(String text) {
        if (text == null) return "";
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        int cut = text.length();
        int r = text.indexOf('\r');
        int n = text.indexOf('\n');
        if (r >= 0) cut = Math.min(cut, r);
        if (n >= 0) cut = Math.min(cut, n);
        return text.substring(0, cut).trim();
    }

    private static boolean printableAscii(String secret) {
        for (int i = 0; i < secret.length(); i++) {
            char c = secret.charAt(i);
            if (c < 0x20 || c > 0x7E) return false;
        }
        return true;
    }
}
