package dev.fugu.jukebox.core.security;

import java.util.List;

/**
 * Strict single-range HTTP Range header parser (RFC 9110 / JB-06).
 * Supports bytes=start-end, bytes=start-, bytes=-suffix.
 * Rejects overflow, negative numbers, suffix==0, start>=size, empty file, multi-range,
 * and multiple Range headers; clamps response span to maxChunkBytes (default 2 MiB).
 */
public final class RangeParser {
    public static final long DEFAULT_MAX_CHUNK_BYTES = 2L * 1024L * 1024L; // 2 MiB
    private static final String BYTES_PREFIX = "bytes=";

    public enum Status {
        NO_RANGE,
        VALID,
        INVALID,
        UNSATISFIABLE
    }

    public record ParseResult(
            Status status,
            long start,
            long end,
            long contentLength,
            long totalSize,
            String contentRangeHeader
    ) {
        public static ParseResult noRange(long totalSize) {
            return new ParseResult(Status.NO_RANGE, 0L, Math.max(0L, totalSize - 1L), totalSize, totalSize, "");
        }

        public static ParseResult invalid(long totalSize) {
            return new ParseResult(Status.INVALID, -1L, -1L, 0L, totalSize, "");
        }

        public static ParseResult unsatisfiable(long totalSize) {
            return new ParseResult(
                    Status.UNSATISFIABLE,
                    -1L,
                    -1L,
                    0L,
                    totalSize,
                    "bytes */" + Math.max(0L, totalSize)
            );
        }

        public static ParseResult valid(long start, long end, long totalSize) {
            long len = (end - start) + 1L;
            String header = "bytes " + start + "-" + end + "/" + totalSize;
            return new ParseResult(Status.VALID, start, end, len, totalSize, header);
        }
    }

    private RangeParser() {
    }

    public static ParseResult parse(String singleRangeHeader, long fileSize) {
        return parse(singleRangeHeader, fileSize, DEFAULT_MAX_CHUNK_BYTES);
    }

    public static ParseResult parse(String singleRangeHeader, long fileSize, long maxChunkBytes) {
        if (singleRangeHeader == null) {
            return parse(List.of(), fileSize, maxChunkBytes);
        }
        return parse(List.of(singleRangeHeader), fileSize, maxChunkBytes);
    }

    public static ParseResult parse(List<String> rangeHeaders, long fileSize) {
        return parse(rangeHeaders, fileSize, DEFAULT_MAX_CHUNK_BYTES);
    }

    public static ParseResult parse(List<String> rangeHeaders, long fileSize, long maxChunkBytes) {
        if (fileSize < 0L || maxChunkBytes <= 0L) {
            return ParseResult.invalid(Math.max(0L, fileSize));
        }
        if (rangeHeaders == null || rangeHeaders.isEmpty()) {
            return ParseResult.noRange(fileSize);
        }
        if (rangeHeaders.size() > 1) {
            return ParseResult.invalid(fileSize);
        }
        String raw = rangeHeaders.get(0);
        if (raw == null || raw.isBlank()) {
            return ParseResult.invalid(fileSize);
        }
        String header = raw.trim();
        if (header.length() <= BYTES_PREFIX.length()
                || !header.regionMatches(true, 0, BYTES_PREFIX, 0, BYTES_PREFIX.length())) {
            return ParseResult.invalid(fileSize);
        }
        String spec = header.substring(BYTES_PREFIX.length());
        if (spec.indexOf(',') >= 0) {
            // Reject multi-range requests
            return ParseResult.invalid(fileSize);
        }
        int dash = spec.indexOf('-');
        if (dash < 0 || dash != spec.lastIndexOf('-')) {
            return ParseResult.invalid(fileSize);
        }
        String left = spec.substring(0, dash);
        String right = spec.substring(dash + 1);
        if (left.isEmpty() && right.isEmpty()) {
            return ParseResult.invalid(fileSize);
        }
        if (!isAsciiDigitsOrEmpty(left) || !isAsciiDigitsOrEmpty(right)) {
            return ParseResult.invalid(fileSize);
        }

        long start;
        long end;

        if (left.isEmpty()) {
            // Suffix range: bytes=-suffix (JB-35: ALWAYS return the actual tail of the file)
            Long suffix = parseNonNegativeLong(right);
            if (suffix == null) {
                return ParseResult.invalid(fileSize);
            }
            if (suffix == 0L || fileSize == 0L) {
                return ParseResult.unsatisfiable(fileSize);
            }
            long effectiveSuffix = Math.min(suffix, maxChunkBytes);
            start = effectiveSuffix >= fileSize ? 0L : (fileSize - effectiveSuffix);
            end = fileSize - 1L;
            return ParseResult.valid(start, end, fileSize);
        } else if (right.isEmpty()) {
            // Open-ended range: bytes=start-
            Long parsedStart = parseNonNegativeLong(left);
            if (parsedStart == null) {
                return ParseResult.invalid(fileSize);
            }
            if (fileSize == 0L || parsedStart >= fileSize) {
                return ParseResult.unsatisfiable(fileSize);
            }
            start = parsedStart;
            end = fileSize - 1L;
        } else {
            // Closed range: bytes=start-end
            Long parsedStart = parseNonNegativeLong(left);
            Long parsedEnd = parseNonNegativeLong(right);
            if (parsedStart == null || parsedEnd == null) {
                return ParseResult.invalid(fileSize);
            }
            if (parsedEnd < parsedStart) {
                return ParseResult.invalid(fileSize);
            }
            if (fileSize == 0L || parsedStart >= fileSize) {
                return ParseResult.unsatisfiable(fileSize);
            }
            start = parsedStart;
            end = Math.min(parsedEnd, fileSize - 1L);
        }

        // Clamp span to maxChunkBytes
        long maxEnd = (start > Long.MAX_VALUE - (maxChunkBytes - 1L))
                ? end
                : Math.min(end, start + maxChunkBytes - 1L);
        end = maxEnd;
        return ParseResult.valid(start, end, fileSize);
    }

    private static boolean isAsciiDigitsOrEmpty(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private static Long parseNonNegativeLong(String digits) {
        if (digits.isEmpty() || digits.length() > 19) {
            return null;
        }
        try {
            long v = Long.parseLong(digits);
            return v >= 0L ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
