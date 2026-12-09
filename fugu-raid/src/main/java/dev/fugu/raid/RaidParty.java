package dev.fugu.raid;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Pure-Java party model (up to 4 members) for Fugu Raid lobby & simultaneous entry. */
public final class RaidParty {
    public static final int MAX_MEMBERS = 4;
    public static final long INVITE_TTL_NANOS = 60_000_000_000L;

    private final UUID partyId;
    private UUID leader;
    private RaidTier selectedTier;
    private final LinkedHashMap<UUID, Boolean> members = new LinkedHashMap<>();
    private final Map<UUID, Long> pendingInvites = new LinkedHashMap<>();

    public RaidParty(UUID leader) {
        this(UUID.randomUUID(), leader, RaidTier.TIER_1);
    }

    public RaidParty(UUID partyId, UUID leader, RaidTier initialTier) {
        this.partyId = Objects.requireNonNull(partyId, "partyId");
        this.leader = Objects.requireNonNull(leader, "leader");
        this.selectedTier = initialTier == null ? RaidTier.TIER_1 : initialTier;
        this.members.put(leader, Boolean.TRUE);
    }

    public synchronized UUID partyId() {
        return partyId;
    }

    public synchronized UUID leader() {
        return leader;
    }

    public synchronized boolean isLeader(UUID uuid) {
        return uuid != null && leader.equals(uuid);
    }

    public synchronized List<UUID> members() {
        return List.copyOf(members.keySet());
    }

    public synchronized int memberCount() {
        return members.size();
    }

    public synchronized boolean isMember(UUID uuid) {
        return uuid != null && members.containsKey(uuid);
    }

    public synchronized boolean isFull() {
        return members.size() >= MAX_MEMBERS;
    }

    public synchronized RaidTier selectedTier() {
        return selectedTier;
    }

    public synchronized boolean setSelectedTier(UUID requester, RaidTier tier) {
        if (tier == null || !isLeader(requester)) {
            return false;
        }
        if (this.selectedTier == tier) {
            return true;
        }
        this.selectedTier = tier;
        for (Map.Entry<UUID, Boolean> entry : members.entrySet()) {
            entry.setValue(entry.getKey().equals(leader));
        }
        return true;
    }

    public synchronized boolean isReady(UUID uuid) {
        return uuid != null && Boolean.TRUE.equals(members.get(uuid));
    }

    public synchronized boolean toggleReady(UUID uuid) {
        if (uuid == null || !members.containsKey(uuid)) {
            return false;
        }
        boolean next = !Boolean.TRUE.equals(members.get(uuid));
        members.put(uuid, next);
        return true;
    }

    public synchronized boolean setReady(UUID uuid, boolean ready) {
        if (uuid == null || !members.containsKey(uuid)) {
            return false;
        }
        members.put(uuid, ready);
        return true;
    }

    public synchronized boolean isAllReady() {
        if (members.isEmpty()) {
            return false;
        }
        for (Boolean ready : members.values()) {
            if (!Boolean.TRUE.equals(ready)) {
                return false;
            }
        }
        return true;
    }

    public synchronized Map<UUID, Boolean> readySnapshot() {
        return Map.copyOf(members);
    }

    public synchronized boolean invite(UUID target, long nowNanos) {
        if (target == null || members.containsKey(target) || isFull()) {
            return false;
        }
        pruneExpiredInvites(nowNanos);
        pendingInvites.put(target, nowNanos + INVITE_TTL_NANOS);
        return true;
    }

    public synchronized boolean hasValidInvite(UUID target, long nowNanos) {
        if (target == null) {
            return false;
        }
        pruneExpiredInvites(nowNanos);
        Long expiry = pendingInvites.get(target);
        return expiry != null && nowNanos <= expiry;
    }

    public synchronized long remainingInviteSeconds(UUID target, long nowNanos) {
        if (target == null) {
            return 0L;
        }
        pruneExpiredInvites(nowNanos);
        Long expiry = pendingInvites.get(target);
        if (expiry == null || nowNanos > expiry) {
            return 0L;
        }
        long remainingNanos = expiry - nowNanos;
        if (remainingNanos <= 0L) {
            return 0L;
        }
        return (remainingNanos + 999_999_999L) / 1_000_000_000L;
    }

    public synchronized boolean acceptInvite(UUID target, long nowNanos) {
        if (!hasValidInvite(target, nowNanos) || isFull() || members.containsKey(target)) {
            return false;
        }
        pendingInvites.remove(target);
        members.put(target, Boolean.FALSE);
        return true;
    }

    public synchronized void clearInvite(UUID target) {
        if (target != null) {
            pendingInvites.remove(target);
        }
    }

    /**
     * Removes {@code target} from this party. If the leader leaves and other members remain, the
     * oldest remaining member is promoted to leader.
     *
     * @return {@code true} if the party still has members; {@code false} if disbanded.
     */
    public synchronized boolean removeMember(UUID target) {
        if (target == null) {
            return !members.isEmpty();
        }
        pendingInvites.remove(target);
        if (members.remove(target) == null) {
            return !members.isEmpty();
        }
        if (members.isEmpty()) {
            return false;
        }
        if (leader.equals(target)) {
            List<UUID> remaining = new ArrayList<>(members.keySet());
            leader = remaining.get(0);
            members.put(leader, Boolean.TRUE);
        }
        return true;
    }

    private void pruneExpiredInvites(long nowNanos) {
        pendingInvites.entrySet().removeIf(entry -> nowNanos > entry.getValue());
    }
}
