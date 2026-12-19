package dev.fugu.proposal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Fail-closed policy for the proposal HMAC secret (B-221e).
 *
 * <p>Resolution order mirrors the sibling {@code MediaSecret} contract: a configured
 * {@code shared-secret-file} wins over the inline {@code shared-secret}; when a file is
 * configured there is no fallback to the inline value. Relative file paths resolve against
 * the server root ({@code <Target>}) and must stay inside it; absolute paths must also lie
 * inside the server root. File content is the first line, BOM/CRLF normalized. The dev
 * placeholder, known placeholder values (case-insensitive, mirroring the preflight
 * denylist in {@code prod-preflight-check.ps1}), and the {@code __RESUPPLY_REQUIRED__}
 * backup mask are never accepted as a production secret. Secret values are never
 * logged; only reason codes leave this class.
 */
public final class ProposalSecretPolicy {
    public static final String DEV_SECRET = "dev-only-change-me";
    public static final String RESUPPLY_PLACEHOLDER = "__RESUPPLY_REQUIRED__";
    public static final int MIN_PRODUCTION_LENGTH = 16;
    public static final int MAX_SECRET_FILE_BYTES = 4096;

    public record Decision(boolean ok, String code, String secret, boolean devWarning) {
        @Override
        public String toString() {
            return "Decision[ok=" + ok
                    + ", code=" + code
                    + ", secret=" + (secret == null ? "null" : "[redacted]")
                    + ", devWarning=" + devWarning + "]";
        }

        static Decision fail(String code) {
            return new Decision(false, code, null, false);
        }

        static Decision ready(String secret, boolean devWarning) {
            return new Decision(true, null, secret, devWarning);
        }
    }

    private ProposalSecretPolicy() {}

    public static boolean allowed(String secret, boolean allowDevSecret, boolean production) {
        return accept(secret, allowDevSecret, production).ok();
    }

    /**
     * Resolves the effective secret. An external file, when configured, takes priority over
     * the inline value and fails closed (no inline fallback) when missing or outside the
     * server root. With no file configured, a blank inline value only yields the dev secret
     * for an explicit non-production verify opt-in ({@code allowDevSecret}).
     */
    public static Decision resolve(
            String inlineSecret,
            String secretFileSetting,
            Path serverRoot,
            boolean allowDevSecret,
            boolean production) {
        if (secretFileSetting != null && !secretFileSetting.isBlank()) {
            Path file;
            try {
                // A syntactically invalid path string (e.g. containing NUL) must fail
                // closed with its own code instead of escaping as InvalidPathException.
                Path.of(secretFileSetting.trim());
                file = resolveWithinRoot(secretFileSetting.trim(), serverRoot);
            } catch (InvalidPathException ex) {
                return Decision.fail("SECRET_PATH_INVALID");
            }
            if (file == null) {
                return Decision.fail("SECRET_PATH_OUTSIDE_ROOT");
            }
            return fromFile(file, production, allowDevSecret);
        }
        if (inlineSecret == null || inlineSecret.isBlank()) {
            if (allowDevSecret && !production) {
                return Decision.ready(DEV_SECRET, true);
            }
            return Decision.fail("EMPTY_SECRET");
        }
        return accept(inlineSecret.trim(), allowDevSecret, production);
    }

    /**
     * Resolves {@code setting} against {@code serverRoot}; null when it escapes the root.
     * Beyond the lexical containment check, the server root and the existing target (or its
     * nearest existing parent when the target is absent) are compared via {@code toRealPath()},
     * the link itself is refused, and every existing component below the root must resolve to
     * its expected real location (a symlink/junction component redirecting anywhere — even to
     * another place inside the root — is refused fail-closed).
     */
    public static Path resolveWithinRoot(String setting, Path serverRoot) {
        if (setting == null || setting.isBlank() || serverRoot == null) {
            return null;
        }
        Path base;
        Path raw;
        Path resolved;
        try {
            base = serverRoot.toAbsolutePath().normalize();
            raw = Path.of(setting.trim());
            resolved = raw.isAbsolute() ? raw.normalize() : base.resolve(raw).normalize();
        } catch (InvalidPathException ex) {
            // Syntactically invalid path string: fail closed (null) instead of throwing.
            // resolve() maps the Path.of pre-check to SECRET_PATH_INVALID.
            return null;
        }
        if (!resolved.startsWith(base)) {
            return null;
        }
        if (Files.isSymbolicLink(resolved)) {
            return null;
        }
        Path baseReal;
        try {
            baseReal = base.toRealPath();
        } catch (IOException | RuntimeException ex) {
            // A missing server root cannot contain an existing secret file; keep the lexical
            // path so the caller reports the file as missing. An existing but unreadable root
            // fails closed.
            return Files.exists(base) ? null : resolved;
        }
        Path rel = base.relativize(resolved);
        Path cur = base;
        for (Path name : rel) {
            cur = cur.resolve(name);
            if (Files.isSymbolicLink(cur)) {
                return null;
            }
            if (Files.exists(cur)) {
                Path curReal;
                try {
                    curReal = cur.toRealPath();
                } catch (IOException | RuntimeException ex) {
                    return null;
                }
                Path expected = baseReal.resolve(base.relativize(cur));
                if (!curReal.equals(expected)
                        && !curReal.toString().equalsIgnoreCase(expected.toString())) {
                    return null;
                }
            }
        }
        Path existing = resolved;
        List<Path> suffix = new ArrayList<>();
        while (existing != null && !Files.exists(existing)) {
            Path fileName = existing.getFileName();
            if (fileName == null) {
                break;
            }
            suffix.add(0, fileName);
            existing = existing.getParent();
        }
        if (existing == null) {
            return null;
        }
        Path existingReal;
        try {
            existingReal = existing.toRealPath();
        } catch (IOException | RuntimeException ex) {
            return null;
        }
        if (!existingReal.startsWith(baseReal)) {
            return null;
        }
        Path result = existingReal;
        for (Path part : suffix) {
            result = result.resolve(part);
        }
        return result;
    }

    private static Decision fromFile(Path file, boolean production, boolean allowDevSecret) {
        try {
            if (!Files.isRegularFile(file)) {
                return Decision.fail("SECRET_FILE_MISSING");
            }
            if (Files.size(file) > MAX_SECRET_FILE_BYTES) {
                return Decision.fail("SECRET_TOO_LONG");
            }
            String text = Files.readString(file, StandardCharsets.UTF_8);
            return accept(firstLine(text), allowDevSecret, production);
        } catch (IOException | RuntimeException ex) {
            return Decision.fail("SECRET_UNREADABLE");
        }
    }

    public static Decision accept(String secret, boolean allowDevSecret, boolean production) {
        if (secret == null || secret.isBlank()) {
            return Decision.fail("EMPTY_SECRET");
        }
        // Placeholder/dev detection is case-insensitive (mirroring prod-preflight-check.ps1).
        // Detection uses a trimmed, lower-cased copy only; the accepted secret itself is
        // returned verbatim, so a case variant of the dev secret can never be used as the
        // canonical dev secret (its HMAC would differ from the peer's).
        String lowered = secret.trim().toLowerCase(java.util.Locale.ROOT);
        if (lowered.contains(RESUPPLY_PLACEHOLDER.toLowerCase(java.util.Locale.ROOT))) {
            return Decision.fail("UNRESUPPLIED_PLACEHOLDER");
        }
        if (!printableAscii(secret)) {
            return Decision.fail("SECRET_CHARS");
        }
        if (DEV_SECRET.equals(secret)) {
            if (production || !allowDevSecret) {
                return Decision.fail("DEV_SECRET_REFUSED");
            }
            return Decision.ready(DEV_SECRET, true);
        }
        if (lowered.equals(DEV_SECRET)) {
            return Decision.fail("DEV_SECRET_REFUSED");
        }
        if (isKnownPlaceholder(lowered)) {
            return Decision.fail("PLACEHOLDER_SECRET");
        }
        if (production && secret.length() < MIN_PRODUCTION_LENGTH) {
            return Decision.fail("SECRET_TOO_SHORT");
        }
        return Decision.ready(secret, false);
    }

    /**
     * Known placeholder values, mirroring {@code Test-IsPlaceholderValue} /
     * {@code Get-SecretCode} in prod-preflight-check.ps1: {@code change-me} /
     * {@code changeme} / {@code change_me} / {@code replace-me} anywhere, a
     * {@code paste_} / {@code your_} / {@code your-} prefix, the {@code todo} /
     * {@code example} / {@code fugu-daily-dev-secret} markers. Input must already be
     * trimmed and lower-cased.
     */
    private static boolean isKnownPlaceholder(String lowered) {
        if (lowered.equals("fugu-daily-dev-secret")
                || lowered.equals("todo")
                || lowered.equals("example")
                || lowered.equals("replace-me")) {
            return true;
        }
        if (lowered.contains("change-me")
                || lowered.contains("changeme")
                || lowered.contains("change_me")
                || lowered.contains("replace-me")
                || lowered.contains("replace_me")) {
            return true;
        }
        return lowered.startsWith("paste_")
                || lowered.startsWith("your_")
                || lowered.startsWith("your-");
    }

    /** First line with BOM stripped and CR/LF cut, trimmed (mirrors {@code MediaSecret}). */
    public static String firstLine(String text) {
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

    private static boolean printableAscii(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c > 0x7E) {
                return false;
            }
        }
        return true;
    }
}
