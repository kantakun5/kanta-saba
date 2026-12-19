package dev.fugu.qol;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * Minimal strict pure-Java NBT reader/writer (no Bukkit types).
 *
 * <p>Used for Stage A static verification: GZIP {@code .dat} files, region/entity chunk payloads
 * (after decompression) and {@code bags.yml} item-bytes. The reader validates tag ids, list
 * element types, lengths and nesting depth instead of silently skipping malformed data.
 */
final class PureJavaNbt {

    static final int TAG_END = 0;
    static final int TAG_BYTE = 1;
    static final int TAG_SHORT = 2;
    static final int TAG_INT = 3;
    static final int TAG_LONG = 4;
    static final int TAG_FLOAT = 5;
    static final int TAG_DOUBLE = 6;
    static final int TAG_BYTE_ARRAY = 7;
    static final int TAG_STRING = 8;
    static final int TAG_LIST = 9;
    static final int TAG_COMPOUND = 10;
    static final int TAG_INT_ARRAY = 11;
    static final int TAG_LONG_ARRAY = 12;

    private static final int MAX_DEPTH = 512;
    private static final int MAX_ELEMENTS = 1_000_000;

    private PureJavaNbt() {}

    /** One named (or list-element) NBT tag. Values: Byte/Short/Integer/Long/Float/Double/byte[]/String/ListTag/Map/int[]/long[]. */
    static final class Tag {
        private final int type;
        private final String name;
        private final Object value;

        private Tag(int type, String name, Object value) {
            this.type = type;
            this.name = name == null ? "" : name;
            this.value = value;
        }

        static Tag end(String name) {
            return new Tag(TAG_END, name, null);
        }

        static Tag ofByte(String name, byte v) {
            return new Tag(TAG_BYTE, name, v);
        }

        static Tag ofShort(String name, short v) {
            return new Tag(TAG_SHORT, name, v);
        }

        static Tag ofInt(String name, int v) {
            return new Tag(TAG_INT, name, v);
        }

        static Tag ofLong(String name, long v) {
            return new Tag(TAG_LONG, name, v);
        }

        static Tag ofFloat(String name, float v) {
            return new Tag(TAG_FLOAT, name, v);
        }

        static Tag ofDouble(String name, double v) {
            return new Tag(TAG_DOUBLE, name, v);
        }

        static Tag ofByteArray(String name, byte[] v) {
            return new Tag(TAG_BYTE_ARRAY, name, v == null ? new byte[0] : v.clone());
        }

        static Tag ofString(String name, String v) {
            return new Tag(TAG_STRING, name, v == null ? "" : v);
        }

        static Tag ofList(String name, int elementType, List<Tag> elements) {
            return new Tag(TAG_LIST, name, new ListValue(elementType, elements == null ? List.of() : List.copyOf(elements)));
        }

        static Tag ofCompound(String name, Map<String, Tag> children) {
            Map<String, Tag> copy = new LinkedHashMap<>();
            if (children != null) {
                copy.putAll(children);
            }
            return new Tag(TAG_COMPOUND, name, copy);
        }

        static Tag ofIntArray(String name, int[] v) {
            return new Tag(TAG_INT_ARRAY, name, v == null ? new int[0] : v.clone());
        }

        static Tag ofLongArray(String name, long[] v) {
            return new Tag(TAG_LONG_ARRAY, name, v == null ? new long[0] : v.clone());
        }

        int type() {
            return type;
        }

        String name() {
            return name;
        }

        Object value() {
            return value;
        }

        boolean isCompound() {
            return type == TAG_COMPOUND;
        }

        @SuppressWarnings("unchecked")
        Map<String, Tag> compound() {
            return type == TAG_COMPOUND ? (Map<String, Tag>) value : Map.of();
        }

        Tag child(String key) {
            return compound().get(key);
        }

        boolean hasChild(String key) {
            return compound().containsKey(key);
        }

        ListValue list() {
            return type == TAG_LIST ? (ListValue) value : null;
        }

        int intValue(int fallback) {
            return value instanceof Number n ? n.intValue() : fallback;
        }

        long longValue(long fallback) {
            return value instanceof Number n ? n.longValue() : fallback;
        }

        float floatValue(float fallback) {
            return value instanceof Number n ? n.floatValue() : fallback;
        }

        byte byteValue(byte fallback) {
            return value instanceof Number n ? n.byteValue() : fallback;
        }

        String stringValue(String fallback) {
            return value instanceof String s ? s : fallback;
        }

        int[] intArray() {
            return value instanceof int[] a ? a.clone() : new int[0];
        }

        long[] longArray() {
            return value instanceof long[] a ? a.clone() : new long[0];
        }

        byte[] byteArray() {
            return value instanceof byte[] a ? a.clone() : new byte[0];
        }

        @Override
        public String toString() {
            return "Tag[type=" + type + ",name=" + name + "]";
        }
    }

    record ListValue(int elementType, List<Tag> elements) {}

    static Tag parseGzip(byte[] gzipped) throws IOException {
        if (gzipped == null || gzipped.length == 0) {
            throw new IOException("empty NBT input");
        }
        byte[] raw;
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(gzipped))) {
            raw = in.readAllBytes();
        }
        return parse(raw);
    }

    static Tag parse(byte[] rawNbt) throws IOException {
        if (rawNbt == null || rawNbt.length == 0) {
            throw new IOException("empty NBT input");
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(rawNbt))) {
            Tag root = readNamed(in, 0);
            if (root.type != TAG_COMPOUND) {
                throw new IOException("NBT root is not a compound (type=" + root.type + ")");
            }
            if (in.available() != 0) {
                throw new IOException("NBT trailing bytes after root tag: " + in.available());
            }
            return root;
        }
    }

    private static Tag readNamed(DataInputStream in, int depth) throws IOException {
        int type = in.readUnsignedByte();
        if (type == TAG_END) {
            return Tag.end("");
        }
        String name = in.readUTF();
        return new Tag(type, name, readPayload(in, type, depth));
    }

    private static Object readPayload(DataInputStream in, int type, int depth) throws IOException {
        if (depth > MAX_DEPTH) {
            throw new IOException("NBT nesting too deep");
        }
        return switch (type) {
            case TAG_BYTE -> in.readByte();
            case TAG_SHORT -> in.readShort();
            case TAG_INT -> in.readInt();
            case TAG_LONG -> in.readLong();
            case TAG_FLOAT -> in.readFloat();
            case TAG_DOUBLE -> in.readDouble();
            case TAG_BYTE_ARRAY -> {
                int len = in.readInt();
                if (len < 0 || len > MAX_ELEMENTS * 64) {
                    throw new IOException("NBT byte-array length out of range: " + len);
                }
                byte[] data = new byte[len];
                in.readFully(data);
                yield data;
            }
            case TAG_STRING -> in.readUTF();
            case TAG_LIST -> {
                int elemType = in.readUnsignedByte();
                int len = in.readInt();
                if (len < 0 || len > MAX_ELEMENTS) {
                    throw new IOException("NBT list length out of range: " + len);
                }
                if (len > 0 && (elemType < TAG_BYTE || elemType > TAG_LONG_ARRAY)) {
                    throw new IOException("NBT list element type invalid: " + elemType);
                }
                List<Tag> elements = new ArrayList<>(Math.min(len, 4096));
                for (int i = 0; i < len; i++) {
                    elements.add(new Tag(elemType, "", readPayload(in, elemType, depth + 1)));
                }
                yield new ListValue(elemType, List.copyOf(elements));
            }
            case TAG_COMPOUND -> {
                Map<String, Tag> children = new LinkedHashMap<>();
                while (true) {
                    int childType = in.readUnsignedByte();
                    if (childType == TAG_END) {
                        break;
                    }
                    String childName = in.readUTF();
                    if (children.containsKey(childName)) {
                        throw new IOException("NBT duplicate compound key: " + childName);
                    }
                    children.put(childName, new Tag(childType, childName, readPayload(in, childType, depth + 1)));
                }
                yield children;
            }
            case TAG_INT_ARRAY -> {
                int len = in.readInt();
                if (len < 0 || len > MAX_ELEMENTS) {
                    throw new IOException("NBT int-array length out of range: " + len);
                }
                int[] data = new int[len];
                for (int i = 0; i < len; i++) {
                    data[i] = in.readInt();
                }
                yield data;
            }
            case TAG_LONG_ARRAY -> {
                int len = in.readInt();
                if (len < 0 || len > MAX_ELEMENTS) {
                    throw new IOException("NBT long-array length out of range: " + len);
                }
                long[] data = new long[len];
                for (int i = 0; i < len; i++) {
                    data[i] = in.readLong();
                }
                yield data;
            }
            default -> throw new IOException("unknown NBT tag type: " + type);
        };
    }

    /** Serializes a named root tag. Used by unit-test fixtures and canonical fingerprints. */
    static void writeNamed(DataOutputStream out, Tag tag) throws IOException {
        out.writeByte(tag.type);
        if (tag.type == TAG_END) {
            return;
        }
        out.writeUTF(tag.name);
        writePayload(out, tag);
    }

    static void writePayload(DataOutputStream out, Tag tag) throws IOException {
        switch (tag.type) {
            case TAG_END -> {
                // nothing
            }
            case TAG_BYTE -> out.writeByte(tag.byteValue((byte) 0));
            case TAG_SHORT -> out.writeShort(((Number) tag.value).shortValue());
            case TAG_INT -> out.writeInt(tag.intValue(0));
            case TAG_LONG -> out.writeLong(tag.longValue(0L));
            case TAG_FLOAT -> out.writeFloat(tag.floatValue(0f));
            case TAG_DOUBLE -> out.writeDouble(((Number) tag.value).doubleValue());
            case TAG_BYTE_ARRAY -> {
                byte[] data = tag.byteArray();
                out.writeInt(data.length);
                out.write(data);
            }
            case TAG_STRING -> out.writeUTF(tag.stringValue(""));
            case TAG_LIST -> {
                ListValue list = tag.list();
                out.writeByte(list.elementType());
                out.writeInt(list.elements().size());
                for (Tag element : list.elements()) {
                    writePayload(out, element);
                }
            }
            case TAG_COMPOUND -> {
                for (Tag child : tag.compound().values()) {
                    writeNamed(out, child);
                }
                out.writeByte(TAG_END);
            }
            case TAG_INT_ARRAY -> {
                int[] data = tag.intArray();
                out.writeInt(data.length);
                for (int v : data) {
                    out.writeInt(v);
                }
            }
            case TAG_LONG_ARRAY -> {
                long[] data = (long[]) tag.value;
                out.writeInt(data.length);
                for (long v : data) {
                    out.writeLong(v);
                }
            }
            default -> throw new IOException("cannot write NBT tag type: " + tag.type);
        }
    }

    static byte[] toBytes(Tag root) throws IOException {
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(buffer)) {
            writeNamed(out, root);
        }
        return buffer.toByteArray();
    }

    static byte[] gzip(Tag root) throws IOException {
        byte[] raw = toBytes(root);
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        try (java.util.zip.GZIPOutputStream gz = new java.util.zip.GZIPOutputStream(buffer)) {
            gz.write(raw);
        }
        return buffer.toByteArray();
    }

    static boolean tagEquals(Tag a, Tag b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null || a.type != b.type) {
            return false;
        }
        return switch (a.type) {
            case TAG_BYTE_ARRAY -> Arrays.equals((byte[]) a.value, (byte[]) b.value);
            case TAG_INT_ARRAY -> Arrays.equals((int[]) a.value, (int[]) b.value);
            case TAG_LONG_ARRAY -> Arrays.equals((long[]) a.value, (long[]) b.value);
            case TAG_LIST -> {
                ListValue x = a.list();
                ListValue y = b.list();
                if (x.elementType() != y.elementType() || x.elements().size() != y.elements().size()) {
                    yield false;
                }
                boolean same = true;
                for (int i = 0; i < x.elements().size(); i++) {
                    if (!tagEquals(x.elements().get(i), y.elements().get(i))) {
                        same = false;
                        break;
                    }
                }
                yield same;
            }
            case TAG_COMPOUND -> {
                Map<String, Tag> x = a.compound();
                Map<String, Tag> y = b.compound();
                if (!x.keySet().equals(y.keySet())) {
                    yield false;
                }
                boolean same = true;
                for (String key : x.keySet()) {
                    if (!tagEquals(x.get(key), y.get(key))) {
                        same = false;
                        break;
                    }
                }
                yield same;
            }
            default -> java.util.Objects.equals(a.value, b.value);
        };
    }

    static String utf8(byte[] bytes) {
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
