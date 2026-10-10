package dev.fugu.rpg;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Chest slots for ATK01–11. Layout is a tree, not a circle. */
public final class AttackTreeGuiLayout {
    public static final int INFO = 4;
    public static final int CLOSE = 53;

    private static final Map<String, Integer> SLOTS = new LinkedHashMap<>();

    static {
        SLOTS.put("ATK01", 13);
        SLOTS.put("ATK02", 22);
        SLOTS.put("ATK03", 31);
        SLOTS.put("ATK08", 30);
        SLOTS.put("ATK04", 32);
        SLOTS.put("ATK10", 38);
        SLOTS.put("ATK09", 39);
        SLOTS.put("ATK11", 40);
        SLOTS.put("ATK05", 41);
        SLOTS.put("ATK06", 42);
        SLOTS.put("ATK07", 43);
    }

    private AttackTreeGuiLayout() {}

    public static Map<String, Integer> slots() {
        return Map.copyOf(SLOTS);
    }

    public static int slot(String nodeId) {
        Integer slot = SLOTS.get(nodeId);
        if (slot == null) {
            throw new IllegalArgumentException(nodeId);
        }
        return slot;
    }

    public static Set<String> nodeIds() {
        return Set.copyOf(SLOTS.keySet());
    }
}
