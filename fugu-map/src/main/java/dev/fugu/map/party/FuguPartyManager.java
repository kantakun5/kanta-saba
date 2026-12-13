package dev.fugu.map.party;

import dev.fugu.api.party.PartyService;
import dev.fugu.map.core.party.PartyRulesEngine;
import dev.fugu.map.db.MapDatabase;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Paper-side generic party service (B-242b section 2.2): delegates all rules to
 * {@link PartyRulesEngine} (max 8 members, 60s invites, leader-leave delegation,
 * offline members retained) and persists every membership change to {@link MapDatabase}.
 * Parties are restored from the database at construction.
 *
 * <p>Member display names are persisted through {@code player_profiles} (the
 * {@code party_members} table has no name column by design), falling back to the UUID
 * string for members without a profile row.
 */
public final class FuguPartyManager implements PartyService {
    private final MapDatabase database;
    private final PartyRulesEngine engine;
    private final Set<UUID> knownPartyIds = ConcurrentHashMap.newKeySet();
    private final List<PartyChangeListener> listeners = new ArrayList<>();

    public FuguPartyManager(MapDatabase database) {
        this.database = Objects.requireNonNull(database, "database");
        this.engine = new PartyRulesEngine();
        restoreFromDatabase();
        engine.addListener(
                (partyId, affected) -> {
                    List<PartyChangeListener> copy;
                    synchronized (listeners) {
                        copy = List.copyOf(listeners);
                    }
                    for (PartyChangeListener listener : copy) {
                        try {
                            listener.onPartyMembershipChanged(partyId, affected);
                        } catch (RuntimeException ignored) {
                            // Listener failures must never corrupt membership state.
                        }
                    }
                });
    }

    /** Restores every persisted party into the rules engine (leader first, then members by join time). */
    private void restoreFromDatabase() {
        for (PartyService.PartySnapshot snapshot : database.loadAllParties()) {
            // Restore verbatim: original joinedAtMs/lastKnownName per member, online=false
            // until the member actually rejoins, so leader-leave delegation after a restart
            // still picks the originally oldest member.
            List<PartyRulesEngine.PartyMember> restoredMembers = snapshot.members().stream()
                    .map(m -> new PartyRulesEngine.PartyMember(
                            m.playerUuid(), m.lastKnownName(), m.joinedAtMs(), false))
                    .toList();
            try {
                engine.restoreParty(new PartyRulesEngine.PartySnapshot(
                        snapshot.partyId(), snapshot.leaderUuid(), restoredMembers, snapshot.createdAtMs()));
                knownPartyIds.add(snapshot.partyId());
            } catch (IllegalArgumentException corruptSnapshot) {
                // Defensive: a snapshot rejected by restoreParty (duplicate member, oversize)
                // must not abort startup recovery of the remaining parties.
            }
        }
    }

    // ---- PartyService queries ----

    @Override
    public synchronized Optional<PartyService.PartySnapshot> findPartyByMember(UUID playerUuid) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        return engine.findPartyByMember(playerUuid).map(FuguPartyManager::convert);
    }

    @Override
    public synchronized Optional<PartyService.PartySnapshot> findPartyById(UUID partyId) {
        Objects.requireNonNull(partyId, "partyId");
        return engine.findPartyById(partyId).map(FuguPartyManager::convert);
    }

    @Override
    public synchronized boolean areInSameParty(UUID a, UUID b) {
        return engine.areInSameParty(a, b);
    }

    @Override
    public synchronized Set<UUID> memberUuidsOf(UUID playerUuid) {
        return engine.memberUuidsOf(playerUuid);
    }

    /** Currently valid invites addressed to the player (used for command completion). */
    public synchronized List<PartyService.PartyInvite> invitesFor(UUID targetUuid, long nowMs) {
        Objects.requireNonNull(targetUuid, "targetUuid");
        return engine.invitesFor(targetUuid, nowMs).stream()
                .map(invite -> new PartyService.PartyInvite(
                        invite.partyId(),
                        invite.inviterUuid(),
                        invite.targetUuid(),
                        invite.createdAtMs(),
                        invite.expiresAtMs()))
                .toList();
    }

    /** Internal rules engine, visible to same-package coordination and tests. */
    PartyRulesEngine rulesEngine() {
        return engine;
    }

    /** All currently known parties as immutable snapshots, ordered by creation time. */
    public synchronized List<PartyService.PartySnapshot> allParties() {
        List<PartyService.PartySnapshot> out = new ArrayList<>();
        for (UUID partyId : knownPartyIds) {
            engine.findPartyById(partyId).ifPresent(core -> out.add(convert(core)));
        }
        out.sort(Comparator.comparingLong(PartyService.PartySnapshot::createdAtMs)
                .thenComparing(PartyService.PartySnapshot::partyId));
        return List.copyOf(out);
    }

    // ---- PartyService mutations (engine first, then persist on success) ----

    @Override
    public synchronized PartyActionResult createParty(UUID leaderUuid, String leaderName) {
        Objects.requireNonNull(leaderUuid, "leaderUuid");
        Objects.requireNonNull(leaderName, "leaderName");
        UUID partyId = UUID.randomUUID();
        long nowMs = System.currentTimeMillis();
        var core = engine.createParty(partyId, leaderUuid, leaderName, nowMs);
        if (core.ok()) {
            knownPartyIds.add(partyId);
            database.createPartyAtomic(partyId, leaderUuid, leaderName, nowMs);
        }
        return convert(core);
    }

    @Override
    public synchronized PartyActionResult invite(UUID inviterUuid, UUID targetUuid, long nowMs) {
        // Invites are short-lived (60s) and intentionally not persisted.
        return convert(engine.invite(inviterUuid, targetUuid, nowMs));
    }

    @Override
    public synchronized PartyActionResult acceptInvite(
            UUID targetUuid, String targetName, Optional<UUID> inviterFilter, long nowMs) {
        Objects.requireNonNull(targetUuid, "targetUuid");
        Objects.requireNonNull(targetName, "targetName");
        Objects.requireNonNull(inviterFilter, "inviterFilter");
        var core = engine.acceptInvite(targetUuid, targetName, inviterFilter, nowMs);
        if (core.ok() && core.snapshot().isPresent()) {
            var snapshot = core.snapshot().get();
            long joinedAtMs = snapshot.members().stream()
                    .filter(m -> m.playerUuid().equals(targetUuid))
                    .mapToLong(PartyRulesEngine.PartyMember::joinedAtMs)
                    .findFirst()
                    .orElse(nowMs);
            knownPartyIds.add(snapshot.partyId());
            database.addPartyMemberAtomic(snapshot.partyId(), targetUuid, targetName, joinedAtMs);
        }
        return convert(core);
    }

    @Override
    public synchronized PartyActionResult leave(UUID memberUuid) {
        Objects.requireNonNull(memberUuid, "memberUuid");
        Optional<UUID> partyIdBefore =
                engine.findPartyByMember(memberUuid).map(PartyRulesEngine.PartySnapshot::partyId);
        var core = engine.leave(memberUuid);
        if (core.ok() && partyIdBefore.isPresent()) {
            UUID partyId = partyIdBefore.get();
            var after = engine.findPartyById(partyId);
            if (after.isEmpty()) {
                // Last member left: delete the party atomically (pins cascade via FK).
                database.removePartyMemberAtomic(partyId, memberUuid, null);
                knownPartyIds.remove(partyId);
            } else {
                database.removePartyMemberAtomic(partyId, memberUuid, after.get().leaderUuid());
            }
        }
        return convert(core);
    }

    @Override
    public synchronized PartyActionResult kick(UUID leaderUuid, UUID targetUuid) {
        Objects.requireNonNull(leaderUuid, "leaderUuid");
        Objects.requireNonNull(targetUuid, "targetUuid");
        Optional<UUID> partyIdBefore =
                engine.findPartyByMember(leaderUuid).map(PartyRulesEngine.PartySnapshot::partyId);
        var core = engine.kick(leaderUuid, targetUuid);
        if (core.ok() && partyIdBefore.isPresent() && core.snapshot().isPresent()) {
            // Works for offline members too: membership is DB-backed, not session-backed.
            // Leadership is unchanged by a kick; pass the current leader through so the
            // member removal and leader row stay consistent in one transaction.
            database.removePartyMemberAtomic(
                    partyIdBefore.get(), targetUuid, core.snapshot().get().leaderUuid());
        }
        return convert(core);
    }

    @Override
    public synchronized PartyActionResult transferLeader(UUID leaderUuid, UUID newLeaderUuid) {
        Objects.requireNonNull(leaderUuid, "leaderUuid");
        Objects.requireNonNull(newLeaderUuid, "newLeaderUuid");
        Optional<UUID> partyIdBefore =
                engine.findPartyByMember(leaderUuid).map(PartyRulesEngine.PartySnapshot::partyId);
        var core = engine.transferLeader(leaderUuid, newLeaderUuid);
        if (core.ok() && partyIdBefore.isPresent()) {
            database.updatePartyLeader(partyIdBefore.get(), newLeaderUuid);
        }
        return convert(core);
    }

    @Override
    public synchronized PartyActionResult disband(UUID leaderUuid) {
        Objects.requireNonNull(leaderUuid, "leaderUuid");
        Optional<UUID> partyIdBefore =
                engine.findPartyByMember(leaderUuid).map(PartyRulesEngine.PartySnapshot::partyId);
        var core = engine.disband(leaderUuid);
        if (core.ok() && partyIdBefore.isPresent()) {
            // FK ON DELETE CASCADE removes members and party pins together with the party.
            database.deleteParty(partyIdBefore.get());
            knownPartyIds.remove(partyIdBefore.get());
        }
        return convert(core);
    }

    @Override
    public void addListener(PartyChangeListener listener) {
        Objects.requireNonNull(listener, "listener");
        synchronized (listeners) {
            if (!listeners.contains(listener)) {
                listeners.add(listener);
            }
        }
    }

    @Override
    public void removeListener(PartyChangeListener listener) {
        Objects.requireNonNull(listener, "listener");
        synchronized (listeners) {
            listeners.remove(listener);
        }
    }

    /** Marks a member online/offline in the in-memory rules (offline members stay in the party). */
    public synchronized boolean setOnline(UUID playerUuid, boolean online) {
        return engine.setOnline(playerUuid, online);
    }

    // ---- helpers ----

    private static PartyService.PartySnapshot convert(PartyRulesEngine.PartySnapshot core) {
        List<PartyService.PartyMember> members = core.members().stream()
                .map(m -> new PartyService.PartyMember(m.playerUuid(), m.lastKnownName(), m.joinedAtMs()))
                .toList();
        return new PartyService.PartySnapshot(core.partyId(), core.leaderUuid(), members, core.createdAtMs());
    }

    private static PartyActionResult convert(PartyRulesEngine.PartyActionResult core) {
        if (core.ok()) {
            return core.snapshot().isPresent()
                    ? PartyActionResult.ok(convert(core.snapshot().get()), core.message())
                    : PartyActionResult.ok(core.message());
        }
        PartyActionStatus status;
        try {
            status = PartyActionStatus.valueOf(core.status().name());
        } catch (IllegalArgumentException e) {
            // Core-only statuses (e.g. PARTY_NOT_FOUND) collapse to INVALID_ARGUMENT on the SPI.
            status = PartyActionStatus.INVALID_ARGUMENT;
        }
        return PartyActionResult.fail(status, core.message());
    }
}
