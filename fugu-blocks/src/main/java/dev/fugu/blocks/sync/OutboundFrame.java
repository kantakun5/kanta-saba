package dev.fugu.blocks.sync;

import dev.fugu.contracts.blocks.BlockWireMessages;
import dev.fugu.contracts.blocks.BlockWireMessagesV2;
import java.util.Objects;

/**
 * A logical outbound chunk frame plus the {@link SentFrameRecord} the server bound to it.
 * One logical snapshot image (however many wire parts) is exactly one record/seq.
 * The plugin lane encodes and sends these; this layer decides what may be sent, to whom,
 * and in which sync state.
 */
public sealed interface OutboundFrame permits
        OutboundFrame.SnapshotPart,
        OutboundFrame.LegacySnapshot,
        OutboundFrame.ExtendedDelta,
        OutboundFrame.LegacyDelta {

    SentFrameRecord record();

    ChunkKey chunkKey();

    long seq();

    long chunkGen();

    /** One {@code FBC1 chunk_snapshot_part} wire part of a split full image. */
    record SnapshotPart(BlockWireMessagesV2.ChunkSnapshotPartMessage message, SentFrameRecord record)
            implements OutboundFrame {
        public SnapshotPart {
            Objects.requireNonNull(message, "message");
            Objects.requireNonNull(record, "record");
        }

        @Override
        public ChunkKey chunkKey() {
            return new ChunkKey(message.worldKey(), message.chunkX(), message.chunkZ());
        }

        @Override
        public long seq() {
            return message.seq();
        }

        @Override
        public long chunkGen() {
            return message.chunkGen();
        }
    }

    /** Legacy single {@code FBC1 chunk_snapshot} (v1_chunk_split not negotiated). */
    record LegacySnapshot(BlockWireMessages.ChunkSnapshotMessage message, SentFrameRecord record)
            implements OutboundFrame {
        public LegacySnapshot {
            Objects.requireNonNull(message, "message");
            Objects.requireNonNull(record, "record");
        }

        @Override
        public ChunkKey chunkKey() {
            return new ChunkKey(message.worldKey(), message.chunkX(), message.chunkZ());
        }

        @Override
        public long seq() {
            return message.seq();
        }

        @Override
        public long chunkGen() {
            return message.chunkGen();
        }
    }

    /** Extended {@code FBD1 chunk_delta} (v1_chunk_split negotiated). */
    record ExtendedDelta(BlockWireMessagesV2.ExtendedChunkDeltaMessage message, SentFrameRecord record)
            implements OutboundFrame {
        public ExtendedDelta {
            Objects.requireNonNull(message, "message");
            Objects.requireNonNull(record, "record");
        }

        @Override
        public ChunkKey chunkKey() {
            return new ChunkKey(message.worldKey(), message.chunkX(), message.chunkZ());
        }

        @Override
        public long seq() {
            return message.seq();
        }

        @Override
        public long chunkGen() {
            return message.chunkGen();
        }
    }

    /** Legacy {@code FBD1 chunk_delta} (v1_chunk_split not negotiated). */
    record LegacyDelta(BlockWireMessages.ChunkDeltaMessage message, SentFrameRecord record)
            implements OutboundFrame {
        public LegacyDelta {
            Objects.requireNonNull(message, "message");
            Objects.requireNonNull(record, "record");
        }

        @Override
        public ChunkKey chunkKey() {
            return new ChunkKey(message.worldKey(), message.chunkX(), message.chunkZ());
        }

        @Override
        public long seq() {
            return message.seq();
        }

        @Override
        public long chunkGen() {
            return message.chunkGen();
        }
    }
}
