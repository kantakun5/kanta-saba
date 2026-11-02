package dev.fugu.media.gateway;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Startup shared secret. The dev placeholder is never accepted when {@code production} is set.
 * Values are not logged.
 */
public final class GatewaySecret {
    public static final String DEV = "dev-only-change-me";
    public static final int MIN_PRODUCTION_LENGTH = 16;
    public static final int MAX_FILE_BYTES = 4096;
    public static final String WARNING =
            "shared secret is the built-in dev default; it is not a production secret";

    public record Decision(boolean ok, String code, String secret, String warning) {
        static Decision fail(String code) {
            return new Decision(false, code, null, null);
        }

        static Decision ready(String secret, String warning) {
            return new Decision(true, null, secret, warning);
        }
    }

    private GatewaySecret() {}

    /**
     * @param inline value of {@code --secret}, or null when the flag was omitted
     * @param file path of {@code --secret-file}, or null when omitted
     */
    public static Decision resolve(boolean production, String inline, Path file) {
        return resolve(production, inline, file, false);
    }

    /**
     * @param inline value of {@code --secret}, or null when the flag was omitted
     * @param file path of {@code --secret-file}, or null when omitted
     * @param allowDevSecret explicit opt-in for local development only
     */
    public static Decision resolve(
            boolean production, String inline, Path file, boolean allowDevSecret) {
        if (file != null) {
            return fromFile(production, file, allowDevSecret);
        }
        return fromInline(production, inline, allowDevSecret);
    }

    private static Decision fromFile(boolean production, Path file, boolean allowDevSecret) {
        try {
            if (!Files.isRegularFile(file)) {
                return Decision.fail("SECRET_FILE_MISSING");
            }
            long size = Files.size(file);
            if (size > MAX_FILE_BYTES) {
                return Decision.fail("SECRET_TOO_LONG");
            }
            String text = Files.readString(file, StandardCharsets.UTF_8);
            return accept(production, firstLine(text), allowDevSecret);
        } catch (IOException ex) {
            return Decision.fail("SECRET_UNREADABLE");
        }
    }

    private static Decision fromInline(
            boolean production, String inline, boolean allowDevSecret) {
        if (inline == null || inline.isBlank()) {
            if (allowDevSecret && !production) {
                return Decision.ready(DEV, WARNING);
            }
            return Decision.fail("EMPTY_SECRET");
        }
        return accept(production, inline.trim(), allowDevSecret);
    }

    private static Decision accept(
            boolean production, String secret, boolean allowDevSecret) {
        if (secret == null || secret.isBlank()) {
            return Decision.fail("EMPTY_SECRET");
        }
        if (!printableAscii(secret)) {
            return Decision.fail("SECRET_CHARS");
        }
        if (DEV.equals(secret)) {
            if (production || !allowDevSecret) {
                return Decision.fail("DEV_SECRET_REFUSED");
            }
            return Decision.ready(DEV, WARNING);
        }
        if (production && secret.length() < MIN_PRODUCTION_LENGTH) {
            return Decision.fail("SECRET_TOO_SHORT");
        }
        return Decision.ready(secret, null);
    }

    static String firstLine(String text) {
        if (text == null) {
            return "";
        }
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        int cut = text.length();
        int r = text.indexOf('\r');
        int n = text.indexOf('\n');
        if (r >= 0) {
            cut = Math.min(cut, r);
        }
        if (n >= 0) {
            cut = Math.min(cut, n);
        }
        return text.substring(0, cut).trim();
    }

    private static boolean printableAscii(String secret) {
        for (int i = 0; i < secret.length(); i++) {
            char c = secret.charAt(i);
            if (c < 0x20 || c > 0x7E) {
                return false;
            }
        }
        return true;
    }
}
