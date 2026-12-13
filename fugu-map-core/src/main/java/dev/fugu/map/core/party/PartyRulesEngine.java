package dev.fugu.map.core.party;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Pure generic-party rules (B-242a section 3.4): max 8 members, 60s invite TTL,
 * leader-leave auto-delegation to the oldest member (joinedAtMs asc, UUID asc on ties),
 * last-member-leave disbands, offline members are retained (and kickable by the leader),
 * joining a second party while already in one is refused, and simultaneous invites are
 * resolved by an explicit inviter filter or by the newest valid invite.
 * All mutating operations are synchronized; snapshots are immutable.
 */
public final class PartyRulesEngine {
    public static final int MAX_PARTY_SIZE = 8;
    public static final long INVITE_TTL_MS = 60_000L;

    public record PartyMember(UUID playerUuid, String lastKnownName, long joinedAtMs, boolean online) {
        public PartyMember {
            Objects.requireNonNull(playerUuid, "playerUuid");
            Objects.requireNonNull(lastKnownName, "lastKnownName");
        }

        public PartyMember withOnline(boolean online) {
            return new PartyMember(playerUuid, lastKnownName, joinedAtMs, online);
        }

        public PartyMember withName(String name) {
            Objects.requireNonNull(name, "name");
            return new PartyMember(playerUuid, name, joinedAtMs, online);
        }
    }

    public record PartySnapshot(UUID partyId, UUID leaderUuid, List<PartyMember> members, long createdAtMs) {
        public PartySnapshot {
            Objects.requireNonNull(partyId, "partyId");
            Objects.requireNonNull(leaderUuid, "leaderUuid");
            members = List.copyOf(Objects.requireNonNull(members, "members"));
        }
    }

    public record PartyInvite(UUID partyId, UUID inviterUuid, UUID targetUuid, long createdAtMs, long expiresAtMs) {
        public PartyInvite {
            Objects.requireNonNull(partyId, "partyId");
            Objects.requireNonNull(inviterUuid, "inviterUuid");
            Objects.requireNonNull(targetUuid, "targetUuid");
            if (expiresAtMs < createdAtMs) {
                throw new IllegalArgumentException("expiresAtMs must be >= createdAtMs");
            }
        }

        public boolean isValidAt(long nowMs) {
            return nowMs >= createdAtMs && nowMs < expiresAtMs;
        }
    }

    public enum PartyActionStatus {
        OK,
        NOT_IN_PARTY,
        ALREADY_IN_PARTY,
        NOT_LEADER,
        PARTY_FULL,
        TARGET_ALREADY_IN_PARTY,
        INVITE_NOT_FOUND,
        INVITE_EXPIRED,
        TARGET_NOT_MEMBER,
        INVALID_ARGUMENT,
        PARTY_NOT_FOUND
    }

    public record PartyActionResult(PartyActionStatus status, Optional<PartySnapshot> snapshot, String message) {
        public PartyActionResult {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(snapshot, "snapshot");
            Objects.requireNonNull(message, "message");
        }

        public boolean ok() {
            return status == PartyActionStatus.OK;
        }
    }

    public interface PartyChangeListener {
        void onPartyMembershipChanged(UUID partyId, Set<UUID> affectedPlayers);
    }

    private static final class PartyState {
        final UUID partyId;
        UUID leaderUuid;
        final long createdAtMs;
        // LinkedHashMap keeps insertion order; snapshots sort explicitly by joinedAtMs/UUID.
        final Map<UUID, PartyMember> members = new LinkedHashMap<>();

        PartyState(UUID partyId, UUID leaderUuid, long createdAtMs) {
            this.partyId = partyId;
            this.leaderUuid = leaderUuid;
            this.createdAtMs = createdAtMs;
        }
    }

    private final Map<UUID, PartyState> partiesById = new LinkedHashMap<>();
    private final Map<UUID, UUID> partyIdByMember = new LinkedHashMap<>();
    private final List<PartyInvite> invites = new ArrayList<>();
    private final List<PartyChangeListener> listeners = new ArrayList<>();

    public PartyRulesEngine() {
    }

    // ---- queries ----

    public synchronized Optional<PartySnapshot> findPartyByMember(UUID playerUuid) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        UUID partyId = partyIdByMember.get(playerUuid);
        return partyId == null ? Optional.empty() : findPartyById(partyId);
    }

    public synchronized Optional<PartySnapshot> findPartyById(UUID partyId) {
        Objects.requireNonNull(partyId, "partyId");
        PartyState state = partiesById.get(partyId);
        return state == null ? Optional.empty() : Optional.of(snapshot(state));
    }

    public synchronized boolean areInSameParty(UUID a, UUID b) {
        Objects.requireNonNull(a, "a");
        Objects.requireNonNull(b, "b");
        UUID pa = partyIdByMember.get(a);
        return pa != null && pa.equals(partyIdByMember.get(b));
    }

    public synchronized Set<UUID> memberUuidsOf(UUID playerUuid) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        UUID partyId = partyIdByMember.get(playerUuid);
        if (partyId == null) {
            return Set.of();
        }
        PartyState state = partiesById.get(partyId);
        return state == null ? Set.of() : Set.copyOf(state.members.keySet());
    }

    public synchronized List<PartyInvite> invitesFor(UUID targetUuid, long nowMs) {
        Objects.requireNonNull(targetUuid, "targetUuid");
        List<PartyInvite> out = new ArrayList<>();
        for (PartyInvite invite : invites) {
            if (invite.targetUuid().equals(targetUuid) && invite.isValidAt(nowMs)
                    && partiesById.containsKey(invite.partyId())) {
                out.add(invite);
            }
        }
        return List.copyOf(out);
    }

    public synchronized int purgeExpiredInvites(long nowMs) {
        int before = invites.size();
        invites.removeIf(invite -> !invite.isValidAt(nowMs));
        return before - invites.size();
    }

    public boolean setOnline(UUID playerUuid, boolean online) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        synchronized (this) {
            UUID partyId = partyIdByMember.get(playerUuid);
            if (partyId == null) {
                return false;
            }
            PartyState state = partiesById.get(partyId);
            if (state == null) {
                return false;
            }
            PartyMember member = state.members.get(playerUuid);
            if (member == null) {
                return false;
            }
            state.members.put(playerUuid, member.withOnline(online));
            return true;
        }
    }

    // ---- mutations ----

    /**
     * Restores a persisted party snapshot verbatim (startup recovery, B-242b):
     * member {@code joinedAtMs} / {@code lastKnownName} / {@code online} are kept
     * exactly as persisted, so later leader-leave delegation still picks the
     * originally oldest member. No listener is notified for the restoration.
     */
    public synchronized PartySnapshot restoreParty(PartySnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        if (snapshot.members().isEmpty()) {
            throw new IllegalArgumentException("snapshot members must not be empty");
        }
        if (snapshot.members().size() > MAX_PARTY_SIZE) {
            throw new IllegalArgumentException("snapshot members exceed max party size ("
                    + MAX_PARTY_SIZE + "): " + snapshot.members().size());
        }
        if (partiesById.containsKey(snapshot.partyId())) {
            throw new IllegalArgumentException("party id already exists: " + snapshot.partyId());
        }
        Set<UUID> seen = new HashSet<>();
        boolean leaderPresent = false;
        for (PartyMember member : snapshot.members()) {
            if (!seen.add(member.playerUuid())) {
                throw new IllegalArgumentException("duplicate member uuid in snapshot: " + member.playerUuid());
            }
            if (partyIdByMember.containsKey(member.playerUuid())) {
                throw new IllegalArgumentException("member already belongs to a party: " + member.playerUuid());
            }
            if (member.playerUuid().equals(snapshot.leaderUuid())) {
                leaderPresent = true;
            }
        }
        if (!leaderPresent) {
            throw new IllegalArgumentException("leader uuid not in snapshot members: " + snapshot.leaderUuid());
        }
        PartyState state = new PartyState(snapshot.partyId(), snapshot.leaderUuid(), snapshot.createdAtMs());
        for (PartyMember member : snapshot.members()) {
            state.members.put(member.playerUuid(), member);
            partyIdByMember.put(member.playerUuid(), snapshot.partyId());
        }
        partiesById.put(snapshot.partyId(), state);
        return snapshot(state);
    }

    public PartyActionResult createParty(UUID leaderUuid, String leaderName) {
        return createParty(leaderUuid, leaderName, System.currentTimeMillis());
    }

    public synchronized PartyActionResult createParty(UUID leaderUuid, String leaderName, long nowMs) {
        return createParty(UUID.randomUUID(), leaderUuid, leaderName, nowMs);
    }

    public synchronized PartyActionResult createParty(UUID partyId, UUID leaderUuid, String leaderName, long nowMs) {
        Objects.requireNonNull(partyId, "partyId");
        Objects.requireNonNull(leaderUuid, "leaderUuid");
        Objects.requireNonNull(leaderName, "leaderName");
        if (partyIdByMember.containsKey(leaderUuid)) {
            return result(PartyActionStatus.ALREADY_IN_PARTY, "leader already belongs to a party: " + leaderUuid);
        }
        if (partiesById.containsKey(partyId)) {
            return result(PartyActionStatus.INVALID_ARGUMENT, "party id already exists: " + partyId);
        }
        PartyState state = new PartyState(partyId, leaderUuid, nowMs);
        state.members.put(leaderUuid, new PartyMember(leaderUuid, leaderName, nowMs, true));
        partiesById.put(partyId, state);
        partyIdByMember.put(leaderUuid, partyId);
        notifyChanged(partyId, Set.of(leaderUuid));
        return result(PartyActionStatus.OK, snapshot(state), "party created");
    }

    public PartyActionResult invite(UUID inviterUuid, UUID targetUuid) {
        return invite(inviterUuid, targetUuid, System.currentTimeMillis());
    }

    public synchronized PartyActionResult invite(UUID inviterUuid, UUID targetUuid, long nowMs) {
        Objects.requireNonNull(inviterUuid, "inviterUuid");
        Objects.requireNonNull(targetUuid, "targetUuid");
        if (inviterUuid.equals(targetUuid)) {
            return result(PartyActionStatus.INVALID_ARGUMENT, "cannot invite yourself");
        }
        UUID partyId = partyIdByMember.get(inviterUuid);
        if (partyId == null) {
            return result(PartyActionStatus.NOT_IN_PARTY, "inviter is not in a party: " + inviterUuid);
        }
        PartyState state = partiesById.get(partyId);
        if (state == null) {
            return result(PartyActionStatus.PARTY_NOT_FOUND, "party not found: " + partyId);
        }
        if (!state.leaderUuid.equals(inviterUuid)) {
            return result(PartyActionStatus.NOT_LEADER, "only the party leader may invite");
        }
        if (partyIdByMember.containsKey(targetUuid)) {
            return result(PartyActionStatus.TARGET_ALREADY_IN_PARTY, "target already belongs to a party: " + targetUuid);
        }
        if (state.members.size() >= MAX_PARTY_SIZE) {
            return result(PartyActionStatus.PARTY_FULL, "party is full (max " + MAX_PARTY_SIZE + ")");
        }
        // Refresh: a repeated invite from the same party replaces the previous one.
        invites.removeIf(i -> i.partyId().equals(partyId) && i.targetUuid().equals(targetUuid)
                && i.inviterUuid().equals(inviterUuid));
        PartyInvite invite = new PartyInvite(partyId, inviterUuid, targetUuid, nowMs, nowMs + INVITE_TTL_MS);
        invites.add(invite);
        return result(PartyActionStatus.OK, snapshot(state), "invite created, expires at " + invite.expiresAtMs());
    }

    public PartyActionResult acceptInvite(UUID targetUuid, String targetName, Optional<UUID> inviterFilter) {
        return acceptInvite(targetUuid, targetName, inviterFilter, System.currentTimeMillis());
    }

    public synchronized PartyActionResult acceptInvite(UUID targetUuid, String targetName,
            Optional<UUID> inviterFilter, long nowMs) {
        Objects.requireNonNull(targetUuid, "targetUuid");
        Objects.requireNonNull(targetName, "targetName");
        Objects.requireNonNull(inviterFilter, "inviterFilter");
        if (partyIdByMember.containsKey(targetUuid)) {
            return result(PartyActionStatus.ALREADY_IN_PARTY, "target already belongs to a party: " + targetUuid);
        }
        List<PartyInvite> candidates = new ArrayList<>();
        for (PartyInvite invite : invites) {
            if (invite.targetUuid().equals(targetUuid)
                    && inviterFilter.map(f -> f.equals(invite.inviterUuid())).orElse(true)) {
                candidates.add(invite);
            }
        }
        if (candidates.isEmpty()) {
            return result(PartyActionStatus.INVITE_NOT_FOUND, "no invite found for target: " + targetUuid);
        }
        // Newest first; deterministic tie-break by inviter UUID then party UUID (ascending).
        candidates.sort(Comparator.comparingLong(PartyInvite::createdAtMs).reversed()
                .thenComparing(PartyInvite::inviterUuid)
                .thenComparing(PartyInvite::partyId));
        PartyInvite chosen = null;
        boolean sawExpired = false;
        for (PartyInvite candidate : candidates) {
            if (candidate.isValidAt(nowMs) && partiesById.containsKey(candidate.partyId())) {
                chosen = candidate;
                break;
            }
            if (!candidate.isValidAt(nowMs)) {
                sawExpired = true;
            }
        }
        if (chosen == null) {
            // Drop expired candidates so a retry cannot resurrect them.
            invites.removeAll(candidates.stream().filter(i -> !i.isValidAt(nowMs)).toList());
            invites.removeIf(i -> i.targetUuid().equals(targetUuid) && !partiesById.containsKey(i.partyId()));
            return result(sawExpired ? PartyActionStatus.INVITE_EXPIRED : PartyActionStatus.INVITE_NOT_FOUND,
                    sawExpired ? "invite expired" : "invite party no longer exists");
        }
        PartyState state = partiesById.get(chosen.partyId());
        if (state.members.size() >= MAX_PARTY_SIZE) {
            return result(PartyActionStatus.PARTY_FULL, "party is full (max " + MAX_PARTY_SIZE + ")");
        }
        Set<UUID> beforeMembers = new HashSet<>(state.members.keySet());
        invites.removeIf(i -> i.targetUuid().equals(targetUuid));
        state.members.put(targetUuid, new PartyMember(targetUuid, targetName, nowMs, true));
        partyIdByMember.put(targetUuid, chosen.partyId());
        notifyChanged(chosen.partyId(), unionOf(beforeMembers, state.members.keySet()));
        return result(PartyActionStatus.OK, snapshot(state), "invite accepted");
    }

    public synchronized PartyActionResult leave(UUID memberUuid) {
        Objects.requireNonNull(memberUuid, "memberUuid");
        UUID partyId = partyIdByMember.get(memberUuid);
        if (partyId == null) {
            return result(PartyActionStatus.NOT_IN_PARTY, "player is not in a party: " + memberUuid);
        }
        PartyState state = partiesById.get(partyId);
        if (state == null) {
            partyIdByMember.remove(memberUuid);
            return result(PartyActionStatus.PARTY_NOT_FOUND, "party not found: " + partyId);
        }
        boolean wasLeader = state.leaderUuid.equals(memberUuid);
        Set<UUID> beforeMembers = new HashSet<>(state.members.keySet());
        state.members.remove(memberUuid);
        partyIdByMember.remove(memberUuid);
        if (state.members.isEmpty()) {
            partiesById.remove(partyId);
            invites.removeIf(i -> i.partyId().equals(partyId));
            notifyChanged(partyId, unionOf(beforeMembers, state.members.keySet()));
            return result(PartyActionStatus.OK, "party disbanded: last member left");
        }
        if (wasLeader) {
            PartyMember successor = state.members.values().stream()
                    .min(Comparator.comparingLong(PartyMember::joinedAtMs)
                            .thenComparing(PartyMember::playerUuid))
                    .orElseThrow();
            state.leaderUuid = successor.playerUuid();
        }
        notifyChanged(partyId, unionOf(beforeMembers, state.members.keySet()));
        return result(PartyActionStatus.OK, snapshot(state), "left party");
    }

    public synchronized PartyActionResult kick(UUID leaderUuid, UUID targetUuid) {
        Objects.requireNonNull(leaderUuid, "leaderUuid");
        Objects.requireNonNull(targetUuid, "targetUuid");
        if (leaderUuid.equals(targetUuid)) {
            return result(PartyActionStatus.INVALID_ARGUMENT, "leader cannot kick themselves (use leave)");
        }
        UUID partyId = partyIdByMember.get(leaderUuid);
        if (partyId == null) {
            return result(PartyActionStatus.NOT_IN_PARTY, "leader is not in a party: " + leaderUuid);
        }
        PartyState state = partiesById.get(partyId);
        if (state == null) {
            return result(PartyActionStatus.PARTY_NOT_FOUND, "party not found: " + partyId);
        }
        if (!state.leaderUuid.equals(leaderUuid)) {
            return result(PartyActionStatus.NOT_LEADER, "only the party leader may kick");
        }
        if (!state.members.containsKey(targetUuid) || !partyId.equals(partyIdByMember.get(targetUuid))) {
            return result(PartyActionStatus.TARGET_NOT_MEMBER, "target is not a member of this party: " + targetUuid);
        }
        Set<UUID> beforeMembers = new HashSet<>(state.members.keySet());
        state.members.remove(targetUuid);
        partyIdByMember.remove(targetUuid);
        invites.removeIf(i -> i.targetUuid().equals(targetUuid) && i.partyId().equals(partyId));
        notifyChanged(partyId, unionOf(beforeMembers, state.members.keySet()));
        return result(PartyActionStatus.OK, snapshot(state), "member kicked");
    }

    public synchronized PartyActionResult transferLeader(UUID leaderUuid, UUID newLeaderUuid) {
        Objects.requireNonNull(leaderUuid, "leaderUuid");
        Objects.requireNonNull(newLeaderUuid, "newLeaderUuid");
        if (leaderUuid.equals(newLeaderUuid)) {
            return result(PartyActionStatus.INVALID_ARGUMENT, "already the leader");
        }
        UUID partyId = partyIdByMember.get(leaderUuid);
        if (partyId == null) {
            return result(PartyActionStatus.NOT_IN_PARTY, "leader is not in a party: " + leaderUuid);
        }
        PartyState state = partiesById.get(partyId);
        if (state == null) {
            return result(PartyActionStatus.PARTY_NOT_FOUND, "party not found: " + partyId);
        }
        if (!state.leaderUuid.equals(leaderUuid)) {
            return result(PartyActionStatus.NOT_LEADER, "only the party leader may transfer leadership");
        }
        if (!state.members.containsKey(newLeaderUuid) || !partyId.equals(partyIdByMember.get(newLeaderUuid))) {
            return result(PartyActionStatus.TARGET_NOT_MEMBER, "target is not a member of this party: " + newLeaderUuid);
        }
        Set<UUID> beforeMembers = new HashSet<>(state.members.keySet());
        state.leaderUuid = newLeaderUuid;
        notifyChanged(partyId, unionOf(beforeMembers, state.members.keySet()));
        return result(PartyActionStatus.OK, snapshot(state), "leadership transferred");
    }

    public synchronized PartyActionResult disband(UUID leaderUuid) {
        Objects.requireNonNull(leaderUuid, "leaderUuid");
        UUID partyId = partyIdByMember.get(leaderUuid);
        if (partyId == null) {
            return result(PartyActionStatus.NOT_IN_PARTY, "leader is not in a party: " + leaderUuid);
        }
        PartyState state = partiesById.get(partyId);
        if (state == null) {
            return result(PartyActionStatus.PARTY_NOT_FOUND, "party not found: " + partyId);
        }
        if (!state.leaderUuid.equals(leaderUuid)) {
            return result(PartyActionStatus.NOT_LEADER, "only the party leader may disband");
        }
        Set<UUID> affected = Set.copyOf(state.members.keySet());
        for (UUID member : state.members.keySet()) {
            partyIdByMember.remove(member);
        }
        partiesById.remove(partyId);
        invites.removeIf(i -> i.partyId().equals(partyId));
        notifyChanged(partyId, affected);
        return result(PartyActionStatus.OK, "party disbanded");
    }

    public void addListener(PartyChangeListener listener) {
        Objects.requireNonNull(listener, "listener");
        synchronized (this) {
            if (!listeners.contains(listener)) {
                listeners.add(listener);
            }
        }
    }

    public void removeListener(PartyChangeListener listener) {
        Objects.requireNonNull(listener, "listener");
        synchronized (this) {
            listeners.remove(listener);
        }
    }

    private PartySnapshot snapshot(PartyState state) {
        List<PartyMember> members = state.members.values().stream()
                .sorted(Comparator.comparingLong(PartyMember::joinedAtMs)
                        .thenComparing(PartyMember::playerUuid))
                .toList();
        return new PartySnapshot(state.partyId, state.leaderUuid, members, state.createdAtMs);
    }

    private PartyActionResult result(PartyActionStatus status, String message) {
        return new PartyActionResult(status, Optional.empty(), message);
    }

    private PartyActionResult result(PartyActionStatus status, PartySnapshot snapshot, String message) {
        return new PartyActionResult(status, Optional.of(snapshot), message);
    }

    /** Union of membership before and after a mutation: everyone whose view may change is notified. */
    private static Set<UUID> unionOf(Set<UUID> before, Set<UUID> after) {
        Set<UUID> union = new HashSet<>(before);
        union.addAll(after);
        return union;
    }

    private void notifyChanged(UUID partyId, Set<UUID> affected) {
        if (listeners.isEmpty()) {
            return;
        }
        Set<UUID> copy = Set.copyOf(affected);
        for (PartyChangeListener listener : List.copyOf(listeners)) {
            try {
                listener.onPartyMembershipChanged(partyId, copy);
            } catch (RuntimeException ignored) {
                // Listener failures must never corrupt membership state.
            }
        }
    }
}
