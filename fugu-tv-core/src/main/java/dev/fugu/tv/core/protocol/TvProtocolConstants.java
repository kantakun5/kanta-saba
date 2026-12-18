package dev.fugu.tv.core.protocol;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Wire constants for Fugu TV plugin messages. Every frame starts with an 8-byte
 * header: {@code [0..3]=Magic, [4]=Version(2), [5]=Direction, [6]=Flags(0), [7]=Reserved(0)}.
 * Direction {@code 0x01} is server-to-client and {@code 0x02} is client-to-server.
 * Wave 2A raises {@link #VERSION} to {@code 2}: any other header version
 * ({@code 1}/{@code 0}/{@code 3} included) is rejected with {@code IOException}
 * at the decode entry points. The Treasury magics {@code FTA1}/{@code FTR1} and
 * the retired {@code FTS1} are not TV magics.
 * Magic byte arrays are never exposed mutably: the backing arrays are private and
 * every accessor returns a defensive copy.
 */
public final class TvProtocolConstants {
    public static final int VERSION = 2;
    public static final int HEADER_BYTES = 8;
    public static final byte DIRECTION_S2C = 0x01;
    public static final byte DIRECTION_C2S = 0x02;
    public static final byte FLAGS = 0x00;
    public static final byte RESERVED = 0x00;

    private static final byte[] STATE_MAGIC_BYTES = "FTV1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] QUEUE_MAGIC_BYTES = "FTQ1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] HOME_MAGIC_BYTES = "FTH1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] CLOCK_MAGIC_BYTES = "FTK1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ACTION_MAGIC_BYTES = "FTC1".getBytes(StandardCharsets.US_ASCII);

    public static final String STATE_MAGIC_STRING = "FTV1";
    public static final String QUEUE_MAGIC_STRING = "FTQ1";
    public static final String HOME_MAGIC_STRING = "FTH1";
    public static final String CLOCK_MAGIC_STRING = "FTK1";
    public static final String ACTION_MAGIC_STRING = "FTC1";

    public static final String STATE_CHANNEL = "fugu:tv_state_s2c";
    public static final String QUEUE_CHANNEL = "fugu:tv_queue_s2c";
    public static final String HOME_CHANNEL = "fugu:tv_home_s2c";
    public static final String CLOCK_S2C_CHANNEL = "fugu:tv_clock_s2c";
    public static final String CLOCK_C2S_CHANNEL = "fugu:tv_clock_c2s";
    public static final String ACTION_CHANNEL = "fugu:tv_action_c2s";
    public static final String ACTION_S2C_CHANNEL = "fugu:tv_action_s2c";

    public static final int MAX_STATE_BYTES = 28_672;
    public static final int MAX_QUEUE_BYTES = 28_672;
    public static final int MAX_HOME_BYTES = 28_672;
    public static final int MAX_CLOCK_BYTES = 4_096;
    public static final int MAX_ACTION_BYTES = 16_384;
    public static final int MAX_ACTION_RESULT_BYTES = 4_096;

    public static final int MAX_QUEUE_ITEMS_PER_PAGE = 50;
    public static final int MAX_HOME_ITEMS_PER_PAGE = 20;

    private TvProtocolConstants() {
    }

    public static byte[] stateMagic() {
        return STATE_MAGIC_BYTES.clone();
    }

    public static byte[] queueMagic() {
        return QUEUE_MAGIC_BYTES.clone();
    }

    public static byte[] homeMagic() {
        return HOME_MAGIC_BYTES.clone();
    }

    public static byte[] clockMagic() {
        return CLOCK_MAGIC_BYTES.clone();
    }

    public static byte[] actionMagic() {
        return ACTION_MAGIC_BYTES.clone();
    }

    /** Returns a defensive copy of the given magic bytes (or an empty array for null). */
    public static byte[] copyOfMagic(byte[] magic) {
        return magic == null ? new byte[0] : Arrays.copyOf(magic, magic.length);
    }

    /** True when {@code raw[offset..offset+expected.length)} equals {@code expected} exactly. */
    public static boolean matchesMagic(byte[] raw, int offset, byte[] expected) {
        if (raw == null || expected == null || offset < 0 || offset + expected.length > raw.length) {
            return false;
        }
        for (int i = 0; i < expected.length; i++) {
            if (raw[offset + i] != expected[i]) {
                return false;
            }
        }
        return true;
    }

    /** Throwing variant of {@link #matchesMagic(byte[], int, byte[])}. */
    public static void verifyMagic(byte[] raw, int offset, byte[] expected) {
        if (!matchesMagic(raw, offset, expected)) {
            throw new IllegalArgumentException("Magic mismatch at offset " + offset);
        }
    }

    public static byte[] magicForChannel(String channel) {
        if (channel == null) {
            throw new IllegalArgumentException("channel must not be null");
        }
        return switch (channel) {
            case STATE_CHANNEL -> STATE_MAGIC_BYTES.clone();
            case QUEUE_CHANNEL -> QUEUE_MAGIC_BYTES.clone();
            case HOME_CHANNEL -> HOME_MAGIC_BYTES.clone();
            case CLOCK_S2C_CHANNEL, CLOCK_C2S_CHANNEL -> CLOCK_MAGIC_BYTES.clone();
            case ACTION_CHANNEL, ACTION_S2C_CHANNEL -> ACTION_MAGIC_BYTES.clone();
            default -> throw new IllegalArgumentException("Unknown TV channel: " + channel);
        };
    }
}
