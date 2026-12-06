package dev.fugu.media.gateway;

import java.util.List;

/**
 * Strict single-range HTTP {@code Range} and {@code If-Range} parser (JB-06).
 *
 * <p>Supports ONLY {@code bytes=start-end}, {@code bytes=start-}, and {@code bytes=-suffix}.
 * Clamps every response span to {@code maxChunkBytes} (default 2 MiB) so no single response
 * can pin a streaming worker indefinitely, and never falls back to an unbounded 200 on
 * {@code If-Range} mismatch.
 */
public final class HttpRangeParser {
    public static final long DEFAULT_MAX_CHUNK_BYTES = 2L * 1024L * 1024L;

    public enum Kind {
        FULL,
        PARTIAL,
        BAD_REQUEST,
        RANGE_NOT_SATISFIABLE,
        PRECONDITION_FAILED
    }

    public record ByteRange(long start, long end, long totalSize) {
        public long contentLength() {
            return end - start + 1L;
        }

        public String contentRangeHeader() {
            return "bytes " + start + "-" + end + "/" + totalSize;
        }
    }

    public record Result(
            Kind kind, ByteRange range, String errorCode, String contentRangeHeader) {
        static Result full(ByteRange range) {
            return new Result(Kind.FULL, range, null, null);
        }

        static Result partial(ByteRange range) {
            return new Result(Kind.PARTIAL, range, null, range.contentRangeHeader());
        }

        static Result badRequest(String code) {
            return new Result(Kind.BAD_REQUEST, null, code, null);
        }

        static Result unsatisfiable(long fileSize) {
            long safeSize = Math.max(0L, fileSize);
            return new Result(
                    Kind.RANGE_NOT_SATISFIABLE,
                    null,
                    "RANGE_NOT_SATISFIABLE",
                    "bytes */" + safeSize);
        }

        static Result preconditionFailed() {
            return new Result(Kind.PRECONDITION_FAILED, null, "PRECONDITION_FAILED", null);
        }
    }

    private HttpRangeParser() {}

    public static Result parse(
            List<String> rangeHeaders,
            List<String> ifRangeHeaders,
            String expectedEtag,
            long fileSize) {
        return parse(rangeHeaders, ifRangeHeaders, expectedEtag, fileSize, DEFAULT_MAX_CHUNK_BYTES);
    }

    public static Result parse(
            List<String> rangeHeaders,
            List<String> ifRangeHeaders,
            String expectedEtag,
            long fileSize,
            long maxChunkBytes) {
        if (maxChunkBytes <= 0L) {
            throw new IllegalArgumentException("maxChunkBytes must be positive");
        }
        if (ifRangeHeaders != null && !ifRangeHeaders.isEmpty()) {
            if (ifRangeHeaders.size() > 1) {
                return Result.preconditionFailed();
            }
            String supplied = ifRangeHeaders.get(0);
            if (supplied == null
                    || expectedEtag == null
                    || !supplied.trim().equals(expectedEtag)) {
                return Result.preconditionFailed();
            }
        }
        if (rangeHeaders == null || rangeHeaders.isEmpty()) {
            if (fileSize <= 0L) {
                return Result.unsatisfiable(0L);
            }
            if (fileSize <= maxChunkBytes) {
                return Result.full(new ByteRange(0L, fileSize - 1L, fileSize));
            }
            return Result.partial(new ByteRange(0L, maxChunkBytes - 1L, fileSize));
        }
        if (rangeHeaders.size() > 1) {
            return Result.badRequest("MULTIPLE_RANGE_HEADERS");
        }
        String raw = rangeHeaders.get(0);
        if (raw == null) {
            return Result.badRequest("BAD_RANGE");
        }
        String trimmed = raw.trim();
        if (trimmed.length() < 7 || !trimmed.regionMatches(true, 0, "bytes=", 0, 6)) {
            return Result.badRequest("BAD_RANGE_UNIT");
        }
        String spec = trimmed.substring(6).trim();
        if (spec.isEmpty()) {
            return Result.badRequest("BAD_RANGE");
        }
        if (spec.indexOf(',') >= 0) {
            return Result.badRequest("MULTI_RANGE_UNSUPPORTED");
        }
        int dash = spec.indexOf('-');
        if (dash < 0 || spec.indexOf('-', dash + 1) >= 0) {
            return Result.badRequest("BAD_RANGE");
        }
        String left = spec.substring(0, dash);
        String right = spec.substring(dash + 1);
        if (left.isEmpty() && right.isEmpty()) {
            return Result.badRequest("BAD_RANGE");
        }
        if (left.isEmpty()) {
            long suffix = parseNonNegativeLong(right);
            if (suffix < 0L) {
                return Result.badRequest("BAD_RANGE");
            }
            if (fileSize <= 0L) {
                return Result.unsatisfiable(0L);
            }
            if (suffix == 0L) {
                return Result.unsatisfiable(fileSize);
            }
            long clampedSuffix = Math.min(suffix, maxChunkBytes);
            long start = clampedSuffix >= fileSize ? 0L : fileSize - clampedSuffix;
            long end = fileSize - 1L;
            return Result.partial(new ByteRange(start, end, fileSize));
        }
        if (right.isEmpty()) {
            long start = parseNonNegativeLong(left);
            if (start < 0L) {
                return Result.badRequest("BAD_RANGE");
            }
            if (fileSize <= 0L) {
                return Result.unsatisfiable(0L);
            }
            if (start >= fileSize) {
                return Result.unsatisfiable(fileSize);
            }
            long end = Math.min(fileSize - 1L, safeAdd(start, maxChunkBytes - 1L));
            return Result.partial(new ByteRange(start, end, fileSize));
        }
        long start = parseNonNegativeLong(left);
        long requestedEnd = parseNonNegativeLong(right);
        if (start < 0L || requestedEnd < 0L) {
            return Result.badRequest("BAD_RANGE");
        }
        if (fileSize <= 0L) {
            return Result.unsatisfiable(0L);
        }
        if (start > requestedEnd || start >= fileSize) {
            return Result.unsatisfiable(fileSize);
        }
        long cappedEnd = Math.min(requestedEnd, fileSize - 1L);
        long end = Math.min(cappedEnd, safeAdd(start, maxChunkBytes - 1L));
        return Result.partial(new ByteRange(start, end, fileSize));
    }

    private static long parseNonNegativeLong(String digits) {
        if (digits.isEmpty()) {
            return -1L;
        }
        for (int i = 0; i < digits.length(); i++) {
            char c = digits.charAt(i);
            if (c < '0' || c > '9') {
                return -1L;
            }
        }
        try {
            return Long.parseLong(digits);
        } catch (NumberFormatException ex) {
            return -1L;
        }
    }

    private static long safeAdd(long a, long b) {
        if (b > Long.MAX_VALUE - a) {
            return Long.MAX_VALUE;
        }
        return a + b;
    }
}
