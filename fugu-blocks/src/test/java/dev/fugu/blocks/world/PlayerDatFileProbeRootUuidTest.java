package dev.fugu.blocks.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.blocks.model.PlayerDatProbeState;
import dev.fugu.blocks.plugin.PlayerDatFileProbe;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * S2R3-1 P2-8: owner evidence in {@link PlayerDatFileProbe} counts only from the
 * root compound's own lineage tags — a direct-root {@code UUID} (string / byte[16] /
 * int[4]) or the direct-root {@code UUIDMost}/{@code UUIDLeast} long pair. A matching
 * UUID buried in a nested child compound (e.g. {@code Inventory}) must never match.
 */
class PlayerDatFileProbeRootUuidTest {
    @TempDir
    Path tempDir;

    private static final String UUID_TEXT = "123e4567-e89b-42d3-a456-426614174000";
    private static final UUID ACTOR = UUID.fromString(UUID_TEXT);

    // ------------------------------------------------------------ NBT builders

    private interface NbtBytes {
        void write(DataOutputStream out) throws IOException;
    }

    private static byte[] nbt(NbtBytes writer) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try {
            writer.write(new DataOutputStream(baos));
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
        return baos.toByteArray();
    }

    private static byte[] tagString(String name, String value) {
        return nbt(out -> {
            out.writeByte(8);
            out.writeUTF(name);
            out.writeUTF(value);
        });
    }

    private static byte[] tagLong(String name, long value) {
        return nbt(out -> {
            out.writeByte(4);
            out.writeUTF(name);
            out.writeLong(value);
        });
    }

    private static byte[] tagByteArray(String name, byte[] value) {
        return nbt(out -> {
            out.writeByte(7);
            out.writeUTF(name);
            out.writeInt(value.length);
            out.write(value);
        });
    }

    private static byte[] tagIntArray(String name, int[] value) {
        return nbt(out -> {
            out.writeByte(11);
            out.writeUTF(name);
            out.writeInt(value.length);
            for (int element : value) {
                out.writeInt(element);
            }
        });
    }

    private static byte[] tagCompound(String name, byte[]... entries) {
        return nbt(out -> {
            out.writeByte(10);
            out.writeUTF(name);
            for (byte[] entry : entries) {
                out.write(entry);
            }
            out.writeByte(0);
        });
    }

    private static byte[] rootCompound(byte[]... entries) {
        return tagCompound("", entries);
    }

    private static byte[] uuidBytes(UUID uuid) {
        byte[] bytes = new byte[16];
        long most = uuid.getMostSignificantBits();
        long least = uuid.getLeastSignificantBits();
        for (int i = 0; i < 8; i++) {
            bytes[i] = (byte) (most >>> (56 - 8 * i));
            bytes[8 + i] = (byte) (least >>> (56 - 8 * i));
        }
        return bytes;
    }

    private static int[] uuidInts(UUID uuid) {
        long most = uuid.getMostSignificantBits();
        long least = uuid.getLeastSignificantBits();
        return new int[] {
            (int) (most >> 32), (int) most, (int) (least >> 32), (int) least
        };
    }

    private void writeGzipped(Path world, byte[] decompressed) throws Exception {
        Path dir = world.resolve("playerdata");
        Files.createDirectories(dir);
        Path file = dir.resolve(UUID_TEXT + ".dat");
        try (var gz = new GZIPOutputStream(Files.newOutputStream(file))) {
            gz.write(decompressed);
        }
    }

    private PlayerDatFileProbe.Probe probeIn(String subdir, byte[] root) throws Exception {
        Path world = tempDir.resolve(subdir);
        writeGzipped(world, root);
        return new PlayerDatFileProbe().probe(world, UUID_TEXT);
    }

    // ------------------------------------------------------------------ tests

    @Test
    void nestedOnlyUuidNeverMatchesOwner() throws Exception {
        // UUID string only inside a nested child compound; root has no lineage tags.
        var nestedString = probeIn("nested-string", rootCompound(
                tagCompound("Inventory", tagString("UUID", UUID_TEXT)),
                tagString("CustomText", "unrelated")));
        assertFalse(nestedString.ownerMatched(),
                "nested Inventory UUID must not count as owner evidence");
        assertEquals(PlayerDatProbeState.OWNER_MISMATCH, nestedString.state());

        // UUIDMost/UUIDLeast long pair only inside a nested child compound.
        var nestedPair = probeIn("nested-pair", rootCompound(
                tagCompound("Inventory",
                        tagLong("UUIDMost", ACTOR.getMostSignificantBits()),
                        tagLong("UUIDLeast", ACTOR.getLeastSignificantBits()))));
        assertFalse(nestedPair.ownerMatched(),
                "nested UUIDMost/UUIDLeast pair must not count as owner evidence");
        assertEquals(PlayerDatProbeState.OWNER_MISMATCH, nestedPair.state());

        // int[4] and byte[16] UUID shapes only inside a nested child compound.
        var nestedArrays = probeIn("nested-arrays", rootCompound(
                tagCompound("Inventory",
                        tagIntArray("UUID", uuidInts(ACTOR)),
                        tagByteArray("OtherBytes", uuidBytes(ACTOR)))));
        assertFalse(nestedArrays.ownerMatched(),
                "nested UUID arrays must not count as owner evidence");
        assertEquals(PlayerDatProbeState.OWNER_MISMATCH, nestedArrays.state());
    }

    @Test
    void rootUuidMostLeastPairMatchesOwner() throws Exception {
        var probe = probeIn("root-pair", rootCompound(
                tagLong("UUIDMost", ACTOR.getMostSignificantBits()),
                tagLong("UUIDLeast", ACTOR.getLeastSignificantBits())));
        assertTrue(probe.ownerMatched());
        assertEquals(PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, probe.state());
    }

    @Test
    void rootUuidIntArrayAndByteArrayMatchOwner() throws Exception {
        var intArray = probeIn("root-int-array", rootCompound(
                tagIntArray("UUID", uuidInts(ACTOR))));
        assertTrue(intArray.ownerMatched(), "direct-root UUID int[4] is lineage evidence");

        var byteArray = probeIn("root-byte-array", rootCompound(
                tagByteArray("UUID", uuidBytes(ACTOR))));
        assertTrue(byteArray.ownerMatched(), "direct-root UUID byte[16] is lineage evidence");
    }
}
