package dev.fugu.tv.core.protocol;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Set;

/**
 * B-280 TV interaction contract (right-click looking at a TV).
 *
 * <p>C2S payload is exactly {@code "interact"} (UTF-8, at most 16 bytes).
 * S2C payload is {@code "OK <tvId>"} or {@code "ERR <CODE>"} (ASCII, at most
 * 80 bytes). This contract is independent of the seven FTV1/FTQ1/FTH1/FTK1/FTC1
 * channels, which are untouched.</p>
 */
public final class TvInteractionProtocol {

    public static final String C2S_CHANNEL = "fugu:tv_interact_c2s";
    public static final String S2C_CHANNEL = "fugu:tv_interact_s2c";

    public static final String ERROR_NO_TV = "NO_TV";
    public static final String ERROR_OUT_OF_RANGE = "OUT_OF_RANGE";
    public static final String ERROR_TV_NOT_ACTIVE = "TV_NOT_ACTIVE";
    public static final String ERROR_PERMISSION_DENIED = "PERMISSION_DENIED";
    public static final String ERROR_NOT_READY = "NOT_READY";
    public static final String ERROR_BAD_REQUEST = "BAD_REQUEST";

    public static final int MAX_C2S_BYTES = 16;
    public static final int MAX_S2C_BYTES = 80;
    public static final int MAX_TV_ID_LENGTH = 64;

    private static final byte[] INTERACT_BYTES = "interact".getBytes(StandardCharsets.US_ASCII);
    private static final Set<String> ERROR_CODES = Set.of(
            ERROR_NO_TV, ERROR_OUT_OF_RANGE, ERROR_TV_NOT_ACTIVE,
            ERROR_PERMISSION_DENIED, ERROR_NOT_READY, ERROR_BAD_REQUEST);

    public record Response(boolean ok, String tvIdOrEmpty, String errorCodeOrEmpty) {
        public Response {
            if (ok) {
                if (tvIdOrEmpty == null || tvIdOrEmpty.isEmpty()
                        || errorCodeOrEmpty == null || !errorCodeOrEmpty.isEmpty()) {
                    throw new IllegalArgumentException("OK response requires tvId and empty error");
                }
            } else {
                if (tvIdOrEmpty == null || !tvIdOrEmpty.isEmpty()
                        || errorCodeOrEmpty == null || errorCodeOrEmpty.isEmpty()) {
                    throw new IllegalArgumentException("ERR response requires error code and empty tvId");
                }
            }
        }
    }

    private TvInteractionProtocol() {
    }

    public static byte[] encodeInteractRequest() {
        return Arrays.copyOf(INTERACT_BYTES, INTERACT_BYTES.length);
    }

    /** Strict exact match: only the 8 ASCII bytes of {@code interact} are accepted. */
    public static boolean isInteractRequest(byte[] raw) {
        if (raw == null || raw.length == 0 || raw.length > MAX_C2S_BYTES) {
            return false;
        }
        return Arrays.equals(raw, INTERACT_BYTES);
    }

    public static byte[] encodeOk(String tvId) {
        if (!isValidTvId(tvId)) {
            throw new IllegalArgumentException("invalid tvId");
        }
        byte[] out = ("OK " + tvId).getBytes(StandardCharsets.US_ASCII);
        if (out.length > MAX_S2C_BYTES) {
            throw new IllegalArgumentException("response too long");
        }
        return out;
    }

    public static byte[] encodeError(String errorCode) {
        if (!isValidErrorCode(errorCode)) {
            throw new IllegalArgumentException("invalid error code");
        }
        byte[] out = ("ERR " + errorCode).getBytes(StandardCharsets.US_ASCII);
        if (out.length > MAX_S2C_BYTES) {
            throw new IllegalArgumentException("response too long");
        }
        return out;
    }

    /**
     * Decodes an S2C response. Any malformed input (null, oversized, non-ASCII,
     * control characters, extra/missing tokens or spaces, invalid tvId or
     * unknown error code) throws {@link IllegalArgumentException}.
     */
    public static Response decodeResponse(byte[] raw) {
        if (raw == null || raw.length == 0 || raw.length > MAX_S2C_BYTES) {
            throw new IllegalArgumentException("invalid response length");
        }
        for (byte b : raw) {
            int v = b & 0xFF;
            // ASCII only; space is the sole separator, everything below it
            // (control chars) and DEL / non-ASCII bytes are rejected.
            if (v < 0x20 || v > 0x7E) {
                throw new IllegalArgumentException("non-ASCII or control character in response");
            }
        }
        String text = new String(raw, StandardCharsets.US_ASCII);
        if (text.startsWith("OK ")) {
            String tvId = text.substring(3);
            if (!isValidTvId(tvId)) {
                throw new IllegalArgumentException("invalid tvId in OK response");
            }
            return new Response(true, tvId, "");
        }
        if (text.startsWith("ERR ")) {
            String code = text.substring(4);
            if (!isValidErrorCode(code)) {
                throw new IllegalArgumentException("invalid error code in ERR response");
            }
            return new Response(false, "", code);
        }
        throw new IllegalArgumentException("malformed response");
    }

    /** tvId is {@code [A-Za-z0-9-]{1,64}} exactly; null/empty/other characters are rejected. */
    public static boolean isValidTvId(String tvId) {
        if (tvId == null || tvId.isEmpty() || tvId.length() > MAX_TV_ID_LENGTH) {
            return false;
        }
        for (int i = 0; i < tvId.length(); i++) {
            char c = tvId.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '-';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    public static boolean isValidErrorCode(String errorCode) {
        return errorCode != null && ERROR_CODES.contains(errorCode);
    }
}
