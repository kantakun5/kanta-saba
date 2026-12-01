package dev.fugu.raid;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;

/** Pure-Java waiting-queue, return-location, evacuation, and supersede state machine. */
public final class RaidBuildLifecycle<L> {
    private final Map<UUID, PendingTeleport> pending = new LinkedHashMap<>();
    private final Map<UUID, L> returnLocations = new HashMap<>();

    public synchronized void enqueue(
            UUID uuid, Long requestedSeed, boolean evacuatedFromRaid) {
        Objects.requireNonNull(uuid, "uuid");
        PendingTeleport existing = pending.get(uuid);
        if (existing == null) {
            pending.put(uuid, new PendingTeleport(uuid, requestedSeed, evacuatedFromRaid));
            return;
        }
        boolean mergedEvacuated = existing.evacuatedFromRaid() || evacuatedFromRaid;
        Long mergedSeed =
                mergedEvacuated
                        ? null
                        : (requestedSeed != null ? requestedSeed : existing.requestedSeed());
        pending.put(uuid, new PendingTeleport(uuid, mergedSeed, mergedEvacuated));
    }

    public synchronized boolean isWaiting(UUID uuid) {
        return uuid != null && pending.containsKey(uuid);
    }

    public synchronized int waitingCount() {
        return pending.size();
    }

    public synchronized PendingTeleport cancelWait(UUID uuid) {
        if (uuid == null) {
            return null;
        }
        return pending.remove(uuid);
    }

    public synchronized List<PendingTeleport> onSupersede(long newSeed) {
        List<PendingTeleport> dropped = new ArrayList<>();
        Iterator<Map.Entry<UUID, PendingTeleport>> iterator = pending.entrySet().iterator();
        while (iterator.hasNext()) {
            PendingTeleport entry = iterator.next().getValue();
            boolean keep =
                    entry.requestedSeed() == null
                            || entry.evacuatedFromRaid()
                            || entry.requestedSeed().equals(newSeed);
            if (!keep) {
                dropped.add(entry);
                iterator.remove();
            }
        }
        return List.copyOf(dropped);
    }

    public synchronized List<PendingTeleport> drainAll() {
        if (pending.isEmpty()) {
            return List.of();
        }
        List<PendingTeleport> snapshot = List.copyOf(pending.values());
        pending.clear();
        return snapshot;
    }

    public synchronized List<PendingTeleport> snapshot() {
        return List.copyOf(pending.values());
    }

    public synchronized L saveReturnIfAbsent(UUID uuid, L location) {
        Objects.requireNonNull(uuid, "uuid");
        Objects.requireNonNull(location, "location");
        return returnLocations.putIfAbsent(uuid, location);
    }

    public synchronized L getReturn(UUID uuid) {
        return uuid == null ? null : returnLocations.get(uuid);
    }

    public synchronized L removeReturn(UUID uuid) {
        return uuid == null ? null : returnLocations.remove(uuid);
    }

    public synchronized boolean removeReturnIfMatches(UUID uuid, L expected) {
        return uuid != null && expected != null && returnLocations.remove(uuid, expected);
    }

    public synchronized void clearReturns() {
        returnLocations.clear();
    }

    public synchronized EvacuationResult evacuateInRaidPlayers(
            List<UUID> inRaidPlayers, Predicate<UUID> teleportOut) {
        Objects.requireNonNull(inRaidPlayers, "inRaidPlayers");
        Objects.requireNonNull(teleportOut, "teleportOut");
        List<UUID> evacuated = new ArrayList<>();
        for (UUID uuid : inRaidPlayers) {
            if (uuid == null) {
                continue;
            }
            if (!teleportOut.test(uuid)) {
                return new EvacuationResult(false, evacuated, uuid);
            }
            enqueue(uuid, null, true);
            evacuated.add(uuid);
        }
        return new EvacuationResult(true, evacuated, null);
    }

    public synchronized boolean onLateJoinDuringPlacing(
            UUID uuid, Predicate<UUID> teleportOut) {
        Objects.requireNonNull(uuid, "uuid");
        Objects.requireNonNull(teleportOut, "teleportOut");
        if (!teleportOut.test(uuid)) {
            return false;
        }
        enqueue(uuid, null, true);
        return true;
    }

    public synchronized L onRespawnDuringPlacing(UUID uuid) {
        Objects.requireNonNull(uuid, "uuid");
        enqueue(uuid, null, true);
        return returnLocations.get(uuid);
    }

    public synchronized PendingTeleport onPlayerQuit(UUID uuid) {
        PendingTeleport removed = cancelWait(uuid);
        if (removed != null && removed.evacuatedFromRaid()) {
            returnLocations.remove(uuid);
        }
        return removed;
    }

    public synchronized LeaveResult<L> onLeave(UUID uuid, boolean inRaid) {
        Objects.requireNonNull(uuid, "uuid");
        PendingTeleport cancelledWait = cancelWait(uuid);
        if (!inRaid) {
            if (cancelledWait != null && cancelledWait.evacuatedFromRaid()) {
                returnLocations.remove(uuid);
            }
            return new LeaveResult<>(false, cancelledWait != null, null);
        }
        L back = returnLocations.remove(uuid);
        return new LeaveResult<>(true, cancelledWait != null, back);
    }

    public synchronized List<PendingTeleport> onBuildFailed() {
        List<PendingTeleport> drained = drainAll();
        for (PendingTeleport entry : drained) {
            if (entry.evacuatedFromRaid()) {
                returnLocations.remove(entry.uuid());
            }
        }
        return drained;
    }

    public record PendingTeleport(UUID uuid, Long requestedSeed, boolean evacuatedFromRaid) {
        public PendingTeleport {
            Objects.requireNonNull(uuid, "uuid");
        }
    }

    public record EvacuationResult(
            boolean allSucceeded, List<UUID> evacuatedUuids, UUID failedUuid) {
        public EvacuationResult {
            evacuatedUuids = List.copyOf(evacuatedUuids);
        }
    }

    public record LeaveResult<L>(boolean wasInRaid, boolean cancelledWait, L returnLocation) {}
}
