package dev.fugu.qol;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Small builders for pure-Java NBT fixtures shared by the Wave 1a tests. */
final class NbtFixtures {

    private NbtFixtures() {}

    static PureJavaNbt.Tag compound(String name, PureJavaNbt.Tag... children) {
        Map<String, PureJavaNbt.Tag> map = new LinkedHashMap<>();
        for (PureJavaNbt.Tag child : children) {
            map.put(child.name(), child);
        }
        return PureJavaNbt.Tag.ofCompound(name, map);
    }

    static PureJavaNbt.Tag list(String name, int elementType, List<PureJavaNbt.Tag> elements) {
        return PureJavaNbt.Tag.ofList(name, elementType, elements);
    }

    static PureJavaNbt.Tag item(int slot, String id, int count) {
        return item(slot, id, count, null);
    }

    static PureJavaNbt.Tag item(int slot, String id, int count, Integer damageOrNull) {
        java.util.List<PureJavaNbt.Tag> children = new java.util.ArrayList<>();
        children.add(PureJavaNbt.Tag.ofByte("Slot", (byte) slot));
        children.add(PureJavaNbt.Tag.ofString("id", id));
        children.add(PureJavaNbt.Tag.ofInt("count", count));
        if (damageOrNull != null) {
            children.add(
                    PureJavaNbt.Tag.ofCompound(
                            "components",
                            Map.of("minecraft:damage", PureJavaNbt.Tag.ofInt("minecraft:damage", damageOrNull))));
        }
        Map<String, PureJavaNbt.Tag> map = new LinkedHashMap<>();
        for (PureJavaNbt.Tag child : children) {
            map.put(child.name(), child);
        }
        return PureJavaNbt.Tag.ofCompound("", map);
    }

    static PureJavaNbt.Tag paletteEntry(String name) {
        return compound("", PureJavaNbt.Tag.ofString("Name", name));
    }

    /** 64-bit non-cross-boundary packing (Minecraft {@code block_states.data} = TAG_Long_Array). */
    static long[] packIndices(int[] indices, int bits) {
        int perLong = 64 / bits;
        int longs = (indices.length + perLong - 1) / perLong;
        long[] data = new long[longs];
        long mask = (1L << bits) - 1L;
        for (int i = 0; i < indices.length; i++) {
            data[i / perLong] |= (indices[i] & mask) << ((i % perLong) * bits);
        }
        return data;
    }
}
