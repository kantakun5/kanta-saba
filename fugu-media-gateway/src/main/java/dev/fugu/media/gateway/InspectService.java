package dev.fugu.media.gateway;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

/** Allowlist MIME via magic bytes; no full decode on purpose for S9-0. */
public final class InspectService {
    public static final int DEFAULT_MAX_BYTES = 2 * 1024 * 1024;

    public record Result(boolean ok, String code, String detail) {
        static Result ok(String detail) {
            return new Result(true, "OK", detail);
        }

        static Result reject(String code, String detail) {
            return new Result(false, code, detail);
        }
    }

    private final int maxBytes;

    public InspectService(int maxBytes) {
        this.maxBytes = maxBytes;
    }

    public Result inspect(byte[] body, String declaredContentType) {
        if (body == null || body.length == 0) {
            return Result.reject("EMPTY", "empty body");
        }
        if (body.length > maxBytes) {
            return Result.reject("OVERSIZED", "bytes=" + body.length + " max=" + maxBytes);
        }
        Optional<String> magic = detectImageMime(body);
        if (magic.isEmpty()) {
            return Result.reject("BAD_MAGIC", "not an allowlisted image");
        }
        if (declaredContentType != null && !declaredContentType.isBlank()) {
            String declared = declaredContentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
            if (!declared.equals("application/octet-stream") && !declared.equals(magic.get())) {
                return Result.reject(
                        "MIME_MISMATCH", "declared=" + declared + " magic=" + magic.get());
            }
        }
        return Result.ok(magic.get() + " bytes=" + body.length);
    }

    static Optional<String> detectImageMime(byte[] body) {
        if (body.length >= 8
                && body[0] == (byte) 0x89
                && body[1] == 0x50
                && body[2] == 0x4E
                && body[3] == 0x47) {
            return Optional.of("image/png");
        }
        if (body.length >= 3 && body[0] == (byte) 0xFF && body[1] == (byte) 0xD8 && body[2] == (byte) 0xFF) {
            return Optional.of("image/jpeg");
        }
        if (body.length >= 6
                && body[0] == 'G'
                && body[1] == 'I'
                && body[2] == 'F'
                && body[3] == '8'
                && (body[4] == '7' || body[4] == '9')
                && body[5] == 'a') {
            return Optional.of("image/gif");
        }
        if (body.length >= 12
                && body[0] == 'R'
                && body[1] == 'I'
                && body[2] == 'F'
                && body[3] == 'F'
                && body[8] == 'W'
                && body[9] == 'E'
                && body[10] == 'B'
                && body[11] == 'P') {
            return Optional.of("image/webp");
        }
        // MZ executable — explicit reject path for fixtures
        if (body.length >= 2 && body[0] == 'M' && body[1] == 'Z') {
            return Optional.empty();
        }
        return Optional.empty();
    }

    /** Minimal 1x1 PNG for fixtures. */
    public static byte[] tinyPng() {
        return new byte[] {
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44,
            0x52, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x08, 0x02, 0x00, 0x00, 0x00, (byte) 0x90,
            0x77, 0x53, (byte) 0xDE, 0x00, 0x00, 0x00, 0x0C, 0x49, 0x44, 0x41, 0x54, 0x08, (byte) 0xD7, 0x63,
            (byte) 0xF8, (byte) 0xCF, (byte) 0xC0, 0x00, 0x00, 0x00, 0x03, 0x00, 0x01, 0x00, 0x05, (byte) 0xFE,
            (byte) 0xD4, (byte) 0xEF, 0x00, 0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, (byte) 0xAE, 0x42, 0x60,
            (byte) 0x82
        };
    }

    public static byte[] fakeExe() {
        byte[] mz = new byte[64];
        mz[0] = 'M';
        mz[1] = 'Z';
        Arrays.fill(mz, 2, mz.length, (byte) 0);
        return mz;
    }
}
