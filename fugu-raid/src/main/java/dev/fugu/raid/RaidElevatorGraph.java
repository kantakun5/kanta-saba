package dev.fugu.raid;

import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Pure-Java directed routing graph for multi-floor elevator daylight detectors. */
public final class RaidElevatorGraph {
    private final Map<BlockKey, FloorTarget> upLinks = new ConcurrentHashMap<>();
    private final Map<BlockKey, FloorTarget> downLinks = new ConcurrentHashMap<>();

    public void link(BlockKey lowerKey, int lowerFloor, BlockKey upperKey, int upperFloor) {
        Objects.requireNonNull(lowerKey, "lowerKey");
        Objects.requireNonNull(upperKey, "upperKey");
        if (lowerFloor < 0 || upperFloor <= lowerFloor) {
            throw new IllegalArgumentException(
                    "Invalid elevator floor link: " + lowerFloor + " -> " + upperFloor);
        }
        upLinks.put(
                lowerKey, new FloorTarget(upperKey.x(), upperKey.y(), upperKey.z(), upperFloor));
        downLinks.put(
                upperKey, new FloorTarget(lowerKey.x(), lowerKey.y(), lowerKey.z(), lowerFloor));
    }

    public void link(RaidElevatorLinkSpec spec) {
        Objects.requireNonNull(spec, "spec");
        link(
                new BlockKey(spec.lowerX(), spec.lowerY(), spec.lowerZ()),
                spec.lowerFloor(),
                new BlockKey(spec.upperX(), spec.upperY(), spec.upperZ()),
                spec.upperFloor());
    }

    public FloorTarget resolve(BlockKey current, boolean up) {
        if (current == null) {
            return null;
        }
        return up ? upLinks.get(current) : downLinks.get(current);
    }

    public boolean hasUp(BlockKey key) {
        return key != null && upLinks.containsKey(key);
    }

    public boolean hasDown(BlockKey key) {
        return key != null && downLinks.containsKey(key);
    }

    public void clear() {
        upLinks.clear();
        downLinks.clear();
    }

    public int sensorCount() {
        Set<BlockKey> sensors = new HashSet<>(upLinks.keySet());
        sensors.addAll(downLinks.keySet());
        return sensors.size();
    }

    public int linkCount() {
        return upLinks.size();
    }

    public record BlockKey(int x, int y, int z) {}

    public record FloorTarget(int x, int y, int z, int targetFloor) {}
}
