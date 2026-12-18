package dev.fugu.media.gateway;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

/**
 * Allowlist MIME via magic bytes; no full decode on purpose for S9-0. B-261 adds Ogg/Opus voice
 * acceptance on top of the image allowlist: images keep their existing judgement, while an {@code
 * OggS} stream is parsed by {@link VoiceOggParser} and bounded by the voice size/duration limits.
 */
public final class InspectService {
    public static final int DEFAULT_MAX_BYTES = 2 * 1024 * 1024;
    /** Voice assets are at most 512 KiB (30 s of Opus is roughly 120 KiB at 32 kbps). */
    public static final int MAX_VOICE_BYTES = 512 * 1024;
    /** 30 s recording limit plus container padding slack; longer voices are rejected. */
    public static final long MAX_VOICE_DURATION_MS = 30_500L;
    public static final String VOICE_MIME = "audio/ogg";

    public record Result(
            boolean ok, String code, String detail, String mime, long durationMs, String waveformBase64) {
        /** Previous 3-component shape; kept for source compatibility. */
        public Result(boolean ok, String code, String detail) {
            this(ok, code, detail, null, 0L, null);
        }

        static Result ok(String detail) {
            return new Result(true, "OK", detail, null, 0L, null);
        }

        static Result ok(String detail, String mime, long durationMs, String waveformBase64) {
            return new Result(true, "OK", detail, mime, durationMs, waveformBase64);
        }

        static Result reject(String code, String detail) {
            return new Result(false, code, detail, null, 0L, null);
        }

        static Result reject(String code, String detail, String mime, long durationMs) {
            return new Result(false, code, detail, mime, durationMs, null);
        }

        /** Detected MIME (voice or image), falling back to the leading {@code detail} token. */
        public String effectiveMime() {
            if (mime != null) {
                return mime;
            }
            return detail == null ? null : detail.split(" ", 2)[0];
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
        // Voice first so a >512 KiB Ogg reports VOICE_OVERSIZED rather than the generic cap;
        // every other body keeps the legacy order (generic size cap before magic judgement).
        if (isOggS(body)) {
            return inspectVoice(body, declaredContentType);
        }
        if (body.length > maxBytes) {
            return Result.reject("OVERSIZED", "bytes=" + body.length + " max=" + maxBytes);
        }
        Optional<String> magic = detectImageMime(body);
        if (magic.isPresent()) {
            String declared = normalizeDeclared(declaredContentType);
            if (declared != null
                    && !declared.equals("application/octet-stream")
                    && !declared.equals(magic.get())) {
                return Result.reject(
                        "MIME_MISMATCH", "declared=" + declared + " magic=" + magic.get());
            }
            return Result.ok(magic.get() + " bytes=" + body.length, magic.get(), 0L, null);
        }
        return Result.reject("BAD_MAGIC", "not an allowlisted image");
    }

    private Result inspectVoice(byte[] body, String declaredContentType) {
        // The 512 KiB voice cap is definitive on size alone (and also covers bodies truncated
        // by the caller's maxBody+1 read), so it takes precedence over structural parsing.
        if (body.length > MAX_VOICE_BYTES) {
            return Result.reject(
                    "VOICE_OVERSIZED",
                    "bytes=" + body.length + " max=" + MAX_VOICE_BYTES,
                    VOICE_MIME,
                    0L);
        }
        Optional<VoiceOggParser.Info> parsed = VoiceOggParser.parse(body);
        if (parsed.isEmpty()) {
            return Result.reject("BAD_MAGIC", "not a valid Ogg/Opus stream", VOICE_MIME, 0L);
        }
        VoiceOggParser.Info info = parsed.get();
        if (info.durationMs() > MAX_VOICE_DURATION_MS) {
            return Result.reject(
                    "VOICE_TOO_LONG",
                    "durationMs=" + info.durationMs() + " max=" + MAX_VOICE_DURATION_MS,
                    VOICE_MIME,
                    info.durationMs());
        }
        if (body.length > maxBytes) {
            return Result.reject("OVERSIZED", "bytes=" + body.length + " max=" + maxBytes);
        }
        String declared = normalizeDeclared(declaredContentType);
        if (declared != null
                && !declared.equals("application/octet-stream")
                && !declared.equals(VOICE_MIME)) {
            return Result.reject(
                    "MIME_MISMATCH", "declared=" + declared + " magic=" + VOICE_MIME);
        }
        return Result.ok(
                VOICE_MIME + " bytes=" + body.length + " durationMs=" + info.durationMs(),
                VOICE_MIME,
                info.durationMs(),
                info.waveformBase64());
    }

    private static String normalizeDeclared(String declaredContentType) {
        if (declaredContentType == null || declaredContentType.isBlank()) {
            return null;
        }
        return declaredContentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
    }

    static boolean isOggS(byte[] body) {
        return body.length >= 4
                && body[0] == 'O'
                && body[1] == 'g'
                && body[2] == 'g'
                && body[3] == 'S';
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
