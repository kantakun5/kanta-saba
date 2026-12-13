package dev.fugu.map.core.protocol;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * FMT1 v1 tile codec (Paper -&gt; Companion, {@code fugu:map_tile_s2c}).
 * Header: magic(4) version(1) worldGen(8) chunkCount(4), then zlib payload.
 * Decompressed payload per chunk: chunkX, chunkZ, chunkRev, surface palette,
 * cave palette, 256 surface palette indices, 256 surface elevation bytes,
 * and (only when a cave palette is present) 256 cave indices + 256 cave elevations.
 * Decompression is capped at {@link #MAX_INFLATED_BYTES} (zip-bomb guard).
 */
public final class MapTileCodec {
    private MapTileCodec() {
    }

    public static final int MAX_INFLATED_BYTES = 64 * 1024;
    public static final int CELLS_PER_CHUNK = 256;

    public record ChunkTile(int chunkX, int chunkZ, long chunkRev, int[] paletteArgb, byte[] surfaceIndices,
            byte[] surfaceElevations, int[] cavePaletteArgb, byte[] caveIndices, byte[] caveElevations) {
        public ChunkTile {
            Objects.requireNonNull(paletteArgb, "paletteArgb");
            Objects.requireNonNull(surfaceIndices, "surfaceIndices");
            Objects.requireNonNull(surfaceElevations, "surfaceElevations");
            Objects.requireNonNull(cavePaletteArgb, "cavePaletteArgb");
            Objects.requireNonNull(caveIndices, "caveIndices");
            Objects.requireNonNull(caveElevations, "caveElevations");
            paletteArgb = paletteArgb.clone();
            surfaceIndices = surfaceIndices.clone();
            surfaceElevations = surfaceElevations.clone();
            cavePaletteArgb = cavePaletteArgb.clone();
            caveIndices = caveIndices.clone();
            caveElevations = caveElevations.clone();
            validate(chunkRev, paletteArgb, surfaceIndices, surfaceElevations, cavePaletteArgb, caveIndices,
                    caveElevations);
        }

        @Override
        public int[] paletteArgb() {
            return paletteArgb.clone();
        }

        @Override
        public byte[] surfaceIndices() {
            return surfaceIndices.clone();
        }

        @Override
        public byte[] surfaceElevations() {
            return surfaceElevations.clone();
        }

        @Override
        public int[] cavePaletteArgb() {
            return cavePaletteArgb.clone();
        }

        @Override
        public byte[] caveIndices() {
            return caveIndices.clone();
        }

        @Override
        public byte[] caveElevations() {
            return caveElevations.clone();
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof ChunkTile other)) {
                return false;
            }
            return chunkX == other.chunkX && chunkZ == other.chunkZ && chunkRev == other.chunkRev
                    && Arrays.equals(paletteArgb, other.paletteArgb)
                    && Arrays.equals(surfaceIndices, other.surfaceIndices)
                    && Arrays.equals(surfaceElevations, other.surfaceElevations)
                    && Arrays.equals(cavePaletteArgb, other.cavePaletteArgb)
                    && Arrays.equals(caveIndices, other.caveIndices)
                    && Arrays.equals(caveElevations, other.caveElevations);
        }

        @Override
        public int hashCode() {
            int h = Objects.hash(chunkX, chunkZ, chunkRev);
            h = 31 * h + Arrays.hashCode(paletteArgb);
            h = 31 * h + Arrays.hashCode(surfaceIndices);
            h = 31 * h + Arrays.hashCode(surfaceElevations);
            h = 31 * h + Arrays.hashCode(cavePaletteArgb);
            h = 31 * h + Arrays.hashCode(caveIndices);
            h = 31 * h + Arrays.hashCode(caveElevations);
            return h;
        }

        @Override
        public String toString() {
            return "ChunkTile[chunkX=" + chunkX + ", chunkZ=" + chunkZ + ", chunkRev=" + chunkRev + "]";
        }
    }

    public record Frame(long worldGen, List<ChunkTile> chunks) {
        public Frame {
            Objects.requireNonNull(chunks, "chunks");
            chunks = List.copyOf(chunks);
            if (worldGen < 0) {
                throw new IllegalArgumentException("worldGen must be >= 0: " + worldGen);
            }
            if (chunks.size() > MapProtocolConstants.MAX_TILES_PER_FRAME) {
                throw new IllegalArgumentException("chunks per frame exceed "
                        + MapProtocolConstants.MAX_TILES_PER_FRAME + ": " + chunks.size());
            }
        }
    }

    private static void validate(long chunkRev, int[] palette, byte[] surfaceIndices, byte[] surfaceElevations,
            int[] cavePalette, byte[] caveIndices, byte[] caveElevations) {
        if (chunkRev < 0) {
            throw new IllegalArgumentException("chunkRev must be >= 0: " + chunkRev);
        }
        if (palette.length < 1 || palette.length > 256) {
            throw new IllegalArgumentException("surface palette size out of range 1..256: " + palette.length);
        }
        if (surfaceIndices.length != CELLS_PER_CHUNK) {
            throw new IllegalArgumentException("surfaceIndices must be 256 bytes: " + surfaceIndices.length);
        }
        if (surfaceElevations.length != CELLS_PER_CHUNK) {
            throw new IllegalArgumentException("surfaceElevations must be 256 bytes: " + surfaceElevations.length);
        }
        for (byte b : surfaceIndices) {
            if ((b & 0xFF) >= palette.length) {
                throw new IllegalArgumentException("surface palette index out of range: " + (b & 0xFF));
            }
        }
        if (cavePalette.length > 256) {
            throw new IllegalArgumentException("cave palette size out of range 0..256: " + cavePalette.length);
        }
        boolean cavePresent = cavePalette.length > 0;
        if (cavePresent) {
            if (caveIndices.length != CELLS_PER_CHUNK || caveElevations.length != CELLS_PER_CHUNK) {
                throw new IllegalArgumentException("cave layer must have 256 indices and 256 elevations");
            }
            for (byte b : caveIndices) {
                if ((b & 0xFF) >= cavePalette.length) {
                    throw new IllegalArgumentException("cave palette index out of range: " + (b & 0xFF));
                }
            }
        } else if (caveIndices.length != 0 || caveElevations.length != 0) {
            throw new IllegalArgumentException("cave indices/elevations must be empty when cave palette is empty");
        }
    }

    public static byte[] encode(Frame frame) {
        Objects.requireNonNull(frame, "frame");
        byte[] inflated;
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            DataOutputStream dos = new DataOutputStream(baos);
            for (ChunkTile c : frame.chunks()) {
                dos.writeInt(c.chunkX());
                dos.writeInt(c.chunkZ());
                dos.writeLong(c.chunkRev());
                dos.writeInt(c.paletteArgb().length);
                for (int argb : c.paletteArgb()) {
                    dos.writeInt(argb);
                }
                dos.writeInt(c.cavePaletteArgb().length);
                for (int argb : c.cavePaletteArgb()) {
                    dos.writeInt(argb);
                }
                dos.write(c.surfaceIndices());
                dos.write(c.surfaceElevations());
                if (c.cavePaletteArgb().length > 0) {
                    dos.write(c.caveIndices());
                    dos.write(c.caveElevations());
                }
            }
            dos.flush();
            inflated = baos.toByteArray();
        } catch (IOException e) {
            throw new IllegalArgumentException("FMT1 payload encode failed", e);
        }
        if (inflated.length > MAX_INFLATED_BYTES) {
            throw new IllegalArgumentException("FMT1 inflated payload exceeds zip-bomb cap: " + inflated.length);
        }
        byte[] compressed = deflate(inflated);
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            DataOutputStream dos = new DataOutputStream(baos);
            dos.writeInt(MapProtocolConstants.MAGIC_FMT1);
            dos.writeByte(MapProtocolConstants.VERSION_1);
            dos.writeLong(frame.worldGen());
            dos.writeInt(frame.chunks().size());
            dos.write(compressed);
            dos.flush();
            byte[] out = baos.toByteArray();
            MapProtocolConstants.requireFrameWithinLimit(out, MapProtocolConstants.MAX_FMT1_BYTES, "FMT1");
            return out;
        } catch (IOException e) {
            throw new IllegalArgumentException("FMT1 encode failed", e);
        }
    }

    public static Frame decode(byte[] raw) {
        ByteBuffer buf = MapProtocolConstants.wrapChecked(raw, MapProtocolConstants.MAGIC_FMT1,
                MapProtocolConstants.MAX_FMT1_BYTES, "FMT1");
        long worldGen = MapProtocolConstants.readLong(buf, "FMT1 worldGen");
        int count = MapProtocolConstants.readInt(buf, "FMT1 chunkCount");
        if (worldGen < 0) {
            throw new IllegalArgumentException("FMT1 worldGen must be >= 0: " + worldGen);
        }
        if (count < 0 || count > MapProtocolConstants.MAX_TILES_PER_FRAME) {
            throw new IllegalArgumentException("FMT1 chunkCount out of range 0.."
                    + MapProtocolConstants.MAX_TILES_PER_FRAME + ": " + count);
        }
        byte[] compressed = MapProtocolConstants.readBytes(buf, buf.remaining(), "FMT1 compressed payload");
        byte[] inflated = inflateCapped(compressed, MAX_INFLATED_BYTES);
        ByteBuffer payload = ByteBuffer.wrap(inflated);
        List<ChunkTile> chunks = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            MapProtocolConstants.requireRemaining(payload, 4 + 4 + 8 + 4 + 4, "FMT1 chunk header");
            int chunkX = payload.getInt();
            int chunkZ = payload.getInt();
            long chunkRev = payload.getLong();
            int paletteSize = payload.getInt();
            if (paletteSize < 1 || paletteSize > 256) {
                throw new IllegalArgumentException("FMT1 surface palette size out of range: " + paletteSize);
            }
            int[] palette = new int[paletteSize];
            for (int j = 0; j < paletteSize; j++) {
                palette[j] = MapProtocolConstants.readInt(payload, "FMT1 palette entry");
            }
            int caveSize = MapProtocolConstants.readInt(payload, "FMT1 cave palette size");
            if (caveSize < 0 || caveSize > 256) {
                throw new IllegalArgumentException("FMT1 cave palette size out of range: " + caveSize);
            }
            int[] cavePalette = new int[caveSize];
            for (int j = 0; j < caveSize; j++) {
                cavePalette[j] = MapProtocolConstants.readInt(payload, "FMT1 cave palette entry");
            }
            byte[] surfaceIndices = MapProtocolConstants.readBytes(payload, CELLS_PER_CHUNK, "FMT1 surface indices");
            byte[] surfaceElevations = MapProtocolConstants.readBytes(payload, CELLS_PER_CHUNK,
                    "FMT1 surface elevations");
            byte[] caveIndices = new byte[0];
            byte[] caveElevations = new byte[0];
            if (caveSize > 0) {
                caveIndices = MapProtocolConstants.readBytes(payload, CELLS_PER_CHUNK, "FMT1 cave indices");
                caveElevations = MapProtocolConstants.readBytes(payload, CELLS_PER_CHUNK, "FMT1 cave elevations");
            }
            chunks.add(new ChunkTile(chunkX, chunkZ, chunkRev, palette, surfaceIndices, surfaceElevations,
                    cavePalette, caveIndices, caveElevations));
        }
        MapProtocolConstants.requireExhausted(payload, "FMT1 inflated payload");
        return new Frame(worldGen, chunks);
    }

    private static byte[] deflate(byte[] data) {
        Deflater deflater = new Deflater(Deflater.BEST_SPEED);
        try {
            deflater.setInput(data);
            deflater.finish();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] tmp = new byte[4096];
            while (!deflater.finished()) {
                int n = deflater.deflate(tmp);
                if (n <= 0) {
                    break;
                }
                baos.write(tmp, 0, n);
            }
            return baos.toByteArray();
        } finally {
            deflater.end();
        }
    }

    static byte[] inflateCapped(byte[] compressed, int cap) {
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(compressed);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] tmp = new byte[4096];
            while (!inflater.finished()) {
                int n;
                try {
                    n = inflater.inflate(tmp);
                } catch (java.util.zip.DataFormatException e) {
                    throw new IllegalArgumentException("FMT1 zlib payload corrupt", e);
                }
                if (n == 0) {
                    if (inflater.needsInput() && !inflater.finished()) {
                        throw new IllegalArgumentException("FMT1 zlib payload truncated");
                    }
                    if (inflater.needsDictionary()) {
                        throw new IllegalArgumentException("FMT1 zlib payload requires dictionary");
                    }
                    if (!inflater.finished()) {
                        throw new IllegalArgumentException("FMT1 zlib payload incomplete");
                    }
                }
                baos.write(tmp, 0, n);
                if (baos.size() > cap) {
                    throw new IllegalArgumentException("FMT1 inflated payload exceeds zip-bomb cap " + cap);
                }
            }
            if (inflater.getRemaining() != 0) {
                throw new IllegalArgumentException("FMT1 zlib payload has trailing bytes: " + inflater.getRemaining());
            }
            return baos.toByteArray();
        } finally {
            inflater.end();
        }
    }
}
