package dev.fugu.companion.client.lounge;

/**
 * Size guard applied to received lounge payloads <em>before</em> any {@code byte[]} allocation
 * ({@code LoungeNetworking.readRemainder}).
 *
 * <p>The unified inbound cap mirrors the largest codec limit ({@link
 * LoungeProtocolCodec#MAX_PACKET_BYTES} = 256 KiB; roulette snapshots additionally enforce their
 * own smaller cap during decode). Oversized or negative sizes are rejected without allocating,
 * so a hostile or corrupt peer cannot force a huge allocation on the client.
 */
public final class LoungePayloadGuard {
    public static final int MAX_PAYLOAD_BYTES = LoungeProtocolCodec.MAX_PACKET_BYTES;

    private LoungePayloadGuard() {}

    /** @return {@code true} only when {@code readableBytes} can be allocated safely */
    public static boolean isAcceptableSize(int readableBytes) {
        return readableBytes >= 0 && readableBytes <= MAX_PAYLOAD_BYTES;
    }

    /** @return {@code readableBytes} when acceptable, otherwise {@code 0} (empty payload) */
    public static int acceptableSizeOrZero(int readableBytes) {
        return isAcceptableSize(readableBytes) ? readableBytes : 0;
    }

    /**
     * Copies {@code src} only when its length is acceptable; oversized or {@code null} input
     * yields an empty array and is never copied.
     */
    public static byte[] copyIfAcceptable(byte[] src) {
        if (src == null || !isAcceptableSize(src.length)) {
            return new byte[0];
        }
        return src.clone();
    }
}
