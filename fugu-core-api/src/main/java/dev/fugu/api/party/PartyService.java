package dev.fugu.api.party;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Generic party SPI (pure Java, no Bukkit/Paper types).
 *
 * <p>A party holds at most {@link #MAX_PARTY_SIZE} members. Invites expire after
 * {@link #INVITE_TTL_MS}. Implementations must return immutable snapshots and register change
 * notifications through {@link PartyChangeListener}.
 */
public interface PartyService {
    int MAX_PARTY_SIZE = 8;
    long INVITE_TTL_MS = 60_000L;

    record PartyMember(UUID playerUuid, String lastKnownName, long joinedAtMs) {
        public PartyMember {
            Objects.requireNonNull(playerUuid, "playerUuid");
            Objects.requireNonNull(lastKnownName, "lastKnownName");
            if (joinedAtMs < 0) {
                throw new IllegalArgumentException("joinedAtMs must be >= 0: " + joinedAtMs);
            }
        }
    }

    record PartySnapshot(
            UUID partyId, UUID leaderUuid, List<PartyMember> members, long createdAtMs) {
        public PartySnapshot {
            Objects.requireNonNull(partyId, "partyId");
            Objects.requireNonNull(leaderUuid, "leaderUuid");
            members = List.copyOf(Objects.requireNonNull(members, "members"));
            if (members.size() > MAX_PARTY_SIZE) {
                throw new IllegalArgumentException(
                        "members size must be <= " + MAX_PARTY_SIZE + ": " + members.size());
            }
            Set<UUID> seen = new HashSet<>();
            for (PartyMember member : members) {
                if (!seen.add(member.playerUuid())) {
                    throw new IllegalArgumentException(
                            "duplicate member uuid: " + member.playerUuid());
                }
            }
            if (!members.isEmpty() && !seen.contains(leaderUuid)) {
                throw new IllegalArgumentException(
                        "leaderUuid must be a member when members is non-empty: " + leaderUuid);
            }
            if (createdAtMs < 0) {
                throw new IllegalArgumentException("createdAtMs must be >= 0: " + createdAtMs);
            }
        }

        public boolean hasMember(UUID playerUuid) {
            Objects.requireNonNull(playerUuid, "playerUuid");
            for (PartyMember member : members) {
                if (member.playerUuid().equals(playerUuid)) {
                    return true;
                }
            }
            return false;
        }
    }

    record PartyInvite(
            UUID partyId,
            UUID inviterUuid,
            UUID targetUuid,
            long createdAtMs,
            long expiresAtMs) {
        public PartyInvite {
            Objects.requireNonNull(partyId, "partyId");
            Objects.requireNonNull(inviterUuid, "inviterUuid");
            Objects.requireNonNull(targetUuid, "targetUuid");
            if (createdAtMs < 0) {
                throw new IllegalArgumentException("createdAtMs must be >= 0: " + createdAtMs);
            }
            if (expiresAtMs < createdAtMs) {
                throw new IllegalArgumentException(
                        "expiresAtMs must be >= createdAtMs: " + expiresAtMs + " < " + createdAtMs);
            }
        }

        /** An invite is expired once {@code nowMs} reaches {@code expiresAtMs}. */
        public boolean isExpiredAt(long nowMs) {
            return nowMs >= expiresAtMs;
        }
    }

    enum PartyActionStatus {
        OK,
        NOT_IN_PARTY,
        ALREADY_IN_PARTY,
        NOT_LEADER,
        PARTY_FULL,
        TARGET_ALREADY_IN_PARTY,
        INVITE_NOT_FOUND,
        INVITE_EXPIRED,
        TARGET_NOT_MEMBER,
        INVALID_ARGUMENT
    }

    record PartyActionResult(
            PartyActionStatus status, Optional<PartySnapshot> snapshot, String message) {
        public PartyActionResult {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(snapshot, "snapshot");
            Objects.requireNonNull(message, "message");
        }

        public static PartyActionResult ok(PartySnapshot snapshot, String message) {
            return new PartyActionResult(
                    PartyActionStatus.OK,
                    Optional.of(Objects.requireNonNull(snapshot, "snapshot")),
                    message);
        }

        public static PartyActionResult ok(String message) {
            return new PartyActionResult(PartyActionStatus.OK, Optional.empty(), message);
        }

        public static PartyActionResult fail(PartyActionStatus status, String message) {
            Objects.requireNonNull(status, "status");
            if (status == PartyActionStatus.OK) {
                throw new IllegalArgumentException("fail status must not be OK");
            }
            return new PartyActionResult(status, Optional.empty(), message);
        }
    }

    @FunctionalInterface
    interface PartyChangeListener {
        void onPartyMembershipChanged(UUID partyId, Set<UUID> affectedPlayers);
    }

    Optional<PartySnapshot> findPartyByMember(UUID playerUuid);

    Optional<PartySnapshot> findPartyById(UUID partyId);

    boolean areInSameParty(UUID a, UUID b);

    /** Immutable set of member uuids; empty when the player is in no party. */
    Set<UUID> memberUuidsOf(UUID playerUuid);

    PartyActionResult createParty(UUID leaderUuid, String leaderName);

    PartyActionResult invite(UUID inviterUuid, UUID targetUuid, long nowMs);

    PartyActionResult acceptInvite(
            UUID targetUuid, String targetName, Optional<UUID> inviterFilter, long nowMs);

    PartyActionResult leave(UUID memberUuid);

    PartyActionResult kick(UUID leaderUuid, UUID targetUuid);

    PartyActionResult transferLeader(UUID leaderUuid, UUID newLeaderUuid);

    PartyActionResult disband(UUID leaderUuid);

    void addListener(PartyChangeListener listener);

    void removeListener(PartyChangeListener listener);
}
