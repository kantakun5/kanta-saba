package dev.fugu.media.bridge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Same startup rules as the gateway: the dev placeholder is not a production secret.
 * The secret value is not logged.
 */
public final class MediaSecret {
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

    private MediaSecret() {}

    public static Decision fromConfig(boolean production, String inline, String fileSetting, Path dataFolder) {
        return fromConfig(production, inline, fileSetting, dataFolder, false);
    }

    public static Decision fromConfig(
            boolean production,
            String inline,
            String fileSetting,
            Path dataFolder,
            boolean allowDevSecret) {
        if (fileSetting != null && !fileSetting.isBlank()) {
            Path file = resolve(fileSetting.trim(), dataFolder);
            if (file == null) {
                return Decision.fail("SECRET_PATH");
            }
            return fromFile(production, file, allowDevSecret);
        }
        if (inline == null || inline.isBlank()) {
            if (allowDevSecret && !production) {
                return Decision.ready(DEV, WARNING);
            }
            return Decision.fail("EMPTY_SECRET");
        }
        return accept(production, inline.trim(), allowDevSecret);
    }

    private static Path resolve(String setting, Path dataFolder) {
        Path raw = Path.of(setting);
        if (raw.isAbsolute()) {
            return raw.normalize();
        }
        if (dataFolder == null) {
            return null;
        }
        Path base = dataFolder.toAbsolutePath().normalize();
        Path resolved = base.resolve(raw).normalize();
        if (!resolved.startsWith(base)) {
            return null;
        }
        return resolved;
    }

    private static Decision fromFile(boolean production, Path file, boolean allowDevSecret) {
        try {
            if (!Files.isRegularFile(file)) {
                return Decision.fail("SECRET_FILE_MISSING");
            }
            if (Files.size(file) > MAX_FILE_BYTES) {
                return Decision.fail("SECRET_TOO_LONG");
            }
            String text = Files.readString(file, StandardCharsets.UTF_8);
            return accept(production, firstLine(text), allowDevSecret);
        } catch (IOException ex) {
            return Decision.fail("SECRET_UNREADABLE");
        }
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
