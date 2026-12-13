package dev.fugu.contracts.blocks;

/** The five Block Studio wire channels. Frame byte caps include the 5-byte header. */
public enum BlockWireChannel {
    STUDIO_S2C("fugu:block_studio_s2c", 0x46425331, 65_536, Direction.S2C),
    STUDIO_C2S("fugu:block_studio_c2s", 0x46424131, 8_192, Direction.C2S),
    META_S2C("fugu:block_meta_s2c", 0x46424D31, 65_536, Direction.S2C),
    CHUNK_S2C("fugu:block_chunk_s2c", 0x46424331, 65_536, Direction.S2C),
    DELTA_S2C("fugu:block_delta_s2c", 0x46424431, 4_096, Direction.S2C);

    public enum Direction {
        S2C,
        C2S
    }

    private final String channelId;
    private final int magic;
    private final int maxBytes;
    private final Direction direction;

    BlockWireChannel(String channelId, int magic, int maxBytes, Direction direction) {
        this.channelId = channelId;
        this.magic = magic;
        this.maxBytes = maxBytes;
        this.direction = direction;
    }

    public String channelId() {
        return channelId;
    }

    /** Big-endian ASCII magic, e.g. STUDIO_S2C = 'F','B','S','1' = 0x46425331. */
    public int magic() {
        return magic;
    }

    public int maxBytes() {
        return maxBytes;
    }

    public Direction direction() {
        return direction;
    }

    public static BlockWireChannel fromChannelId(String channelId) {
        if (channelId == null) {
            throw new IllegalArgumentException("channelId must not be null");
        }
        for (BlockWireChannel channel : values()) {
            if (channel.channelId.equals(channelId)) {
                return channel;
            }
        }
        throw new IllegalArgumentException("unknown block wire channel: " + channelId);
    }

    public static BlockWireChannel fromMagic(int magic) {
        for (BlockWireChannel channel : values()) {
            if (channel.magic == magic) {
                return channel;
            }
        }
        throw new IllegalArgumentException("unknown block wire magic: " + Integer.toHexString(magic));
    }
}
