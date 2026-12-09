package dev.fugu.raid;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Manages Fugu Raid lobby parties, invites, tier preferences, ready toggles, and quit cleanup.
 */
public final class RaidLobbyService {
    public enum ActionOutcome {
        SUCCESS,
        ALREADY_IN_PARTY,
        NOT_IN_PARTY,
        NOT_LEADER,
        PARTY_FULL,
        INVITE_NOT_FOUND,
        CANNOT_TARGET_SELF,
        TARGET_ALREADY_IN_PARTY,
        TARGET_NOT_IN_PARTY,
        INVALID_INPUT
    }

    public record PendingInvite(
            UUID leaderId,
            String leaderName,
            RaidTier tier,
            int memberCount,
            int maxMembers,
            long expiresInSeconds) {}

    private final LongSupplier nanoClock;
    private final Map<UUID, RaidParty> partyByMember = new ConcurrentHashMap<>();
    private final Map<UUID, RaidTier> soloPreferredTier = new ConcurrentHashMap<>();
    private volatile Consumer<UUID> guiRefreshHook;
    private final CopyOnWriteArrayList<Consumer<UUID>> extraGuiRefreshHooks =
            new CopyOnWriteArrayList<>();

    public RaidLobbyService() {
        this(System::nanoTime);
    }

    public RaidLobbyService(LongSupplier nanoClock) {
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
    }

    public void bindGuiRefreshHook(Consumer<UUID> guiRefreshHook) {
        this.guiRefreshHook = guiRefreshHook;
    }

    public void addGuiRefreshHook(Consumer<UUID> guiRefreshHook) {
        if (guiRefreshHook != null) {
            extraGuiRefreshHooks.addIfAbsent(guiRefreshHook);
        }
    }

    public RaidParty partyOf(UUID playerId) {
        return playerId == null ? null : partyByMember.get(playerId);
    }

    public RaidTier preferredTier(UUID playerId) {
        if (playerId == null) {
            return RaidTier.TIER_1;
        }
        RaidParty party = partyByMember.get(playerId);
        if (party != null) {
            return party.selectedTier();
        }
        return soloPreferredTier.getOrDefault(playerId, RaidTier.TIER_1);
    }

    public ActionOutcome createParty(UUID leaderId) {
        if (leaderId == null) {
            return ActionOutcome.INVALID_INPUT;
        }
        if (partyByMember.containsKey(leaderId)) {
            return ActionOutcome.ALREADY_IN_PARTY;
        }
        RaidTier initial = soloPreferredTier.getOrDefault(leaderId, RaidTier.TIER_1);
        RaidParty party = new RaidParty(UUID.randomUUID(), leaderId, initial);
        RaidParty existing = partyByMember.putIfAbsent(leaderId, party);
        if (existing != null) {
            return ActionOutcome.ALREADY_IN_PARTY;
        }
        notifyRefresh(party.members());
        return ActionOutcome.SUCCESS;
    }

    public RaidParty getOrCreateSoloParty(UUID playerId) {
        if (playerId == null) {
            return null;
        }
        RaidParty existing = partyByMember.get(playerId);
        if (existing != null) {
            return existing;
        }
        createParty(playerId);
        return partyByMember.get(playerId);
    }

    public ActionOutcome invitePlayer(UUID leaderId, UUID targetId) {
        if (leaderId == null || targetId == null) {
            return ActionOutcome.INVALID_INPUT;
        }
        if (leaderId.equals(targetId)) {
            return ActionOutcome.CANNOT_TARGET_SELF;
        }
        RaidParty party = partyByMember.get(leaderId);
        if (party == null) {
            return ActionOutcome.NOT_IN_PARTY;
        }
        if (!party.isLeader(leaderId)) {
            return ActionOutcome.NOT_LEADER;
        }
        if (partyByMember.containsKey(targetId)) {
            return ActionOutcome.TARGET_ALREADY_IN_PARTY;
        }
        if (party.isFull()) {
            return ActionOutcome.PARTY_FULL;
        }
        if (!party.invite(targetId, nanoClock.getAsLong())) {
            return ActionOutcome.PARTY_FULL;
        }
        notifyRefresh(List.of(leaderId, targetId));
        return ActionOutcome.SUCCESS;
    }

    public boolean isInvited(UUID leaderId, UUID targetId) {
        if (leaderId == null || targetId == null) {
            return false;
        }
        RaidParty party = partyByMember.get(leaderId);
        if (party == null || !party.isLeader(leaderId)) {
            return false;
        }
        return party.hasValidInvite(targetId, nanoClock.getAsLong());
    }

    public List<PendingInvite> incomingInvitesFor(UUID targetId) {
        if (targetId == null) {
            return List.of();
        }
        long now = nanoClock.getAsLong();
        Set<RaidParty> uniqueParties = new LinkedHashSet<>(partyByMember.values());
        List<PendingInvite> out = new ArrayList<>();
        for (RaidParty party : uniqueParties) {
            if (!party.isFull()
                    && !party.isMember(targetId)
                    && party.hasValidInvite(targetId, now)) {
                UUID leaderId = party.leader();
                long remSec = party.remainingInviteSeconds(targetId, now);
                out.add(
                        new PendingInvite(
                                leaderId,
                                resolvePlayerName(leaderId),
                                party.selectedTier(),
                                party.memberCount(),
                                RaidParty.MAX_MEMBERS,
                                remSec));
            }
        }
        return List.copyOf(out);
    }

    public ActionOutcome joinParty(UUID joinerId, UUID leaderId) {
        if (joinerId == null || leaderId == null) {
            return ActionOutcome.INVALID_INPUT;
        }
        if (joinerId.equals(leaderId)) {
            return ActionOutcome.CANNOT_TARGET_SELF;
        }
        if (partyByMember.containsKey(joinerId)) {
            return ActionOutcome.ALREADY_IN_PARTY;
        }
        RaidParty party = partyByMember.get(leaderId);
        if (party == null || !party.isLeader(leaderId)) {
            return ActionOutcome.NOT_IN_PARTY;
        }
        if (party.isFull()) {
            return ActionOutcome.PARTY_FULL;
        }
        if (!party.acceptInvite(joinerId, nanoClock.getAsLong())) {
            return ActionOutcome.INVITE_NOT_FOUND;
        }
        partyByMember.put(joinerId, party);
        notifyRefresh(party.members());
        return ActionOutcome.SUCCESS;
    }

    public ActionOutcome leaveParty(UUID memberId) {
        if (memberId == null) {
            return ActionOutcome.INVALID_INPUT;
        }
        RaidParty party = partyByMember.remove(memberId);
        if (party == null) {
            return ActionOutcome.NOT_IN_PARTY;
        }
        List<UUID> before = party.members();
        boolean alive = party.removeMember(memberId);
        if (!alive) {
            for (UUID id : before) {
                partyByMember.remove(id, party);
            }
        }
        Set<UUID> toRefresh = new LinkedHashSet<>(before);
        toRefresh.add(memberId);
        notifyRefresh(toRefresh);
        return ActionOutcome.SUCCESS;
    }

    public ActionOutcome kickMember(UUID leaderId, UUID targetId) {
        if (leaderId == null || targetId == null) {
            return ActionOutcome.INVALID_INPUT;
        }
        if (leaderId.equals(targetId)) {
            return ActionOutcome.CANNOT_TARGET_SELF;
        }
        RaidParty party = partyByMember.get(leaderId);
        if (party == null) {
            return ActionOutcome.NOT_IN_PARTY;
        }
        if (!party.isLeader(leaderId)) {
            return ActionOutcome.NOT_LEADER;
        }
        if (!party.isMember(targetId)) {
            return ActionOutcome.TARGET_NOT_IN_PARTY;
        }
        partyByMember.remove(targetId, party);
        party.removeMember(targetId);
        List<UUID> toRefresh = new ArrayList<>(party.members());
        toRefresh.add(targetId);
        notifyRefresh(toRefresh);
        return ActionOutcome.SUCCESS;
    }

    public ActionOutcome toggleReady(UUID memberId) {
        if (memberId == null) {
            return ActionOutcome.INVALID_INPUT;
        }
        RaidParty party = partyByMember.get(memberId);
        if (party == null) {
            return ActionOutcome.NOT_IN_PARTY;
        }
        party.toggleReady(memberId);
        notifyRefresh(party.members());
        return ActionOutcome.SUCCESS;
    }

    public ActionOutcome selectTier(UUID requesterId, RaidTier tier) {
        if (requesterId == null || tier == null) {
            return ActionOutcome.INVALID_INPUT;
        }
        RaidParty party = partyByMember.get(requesterId);
        if (party == null) {
            soloPreferredTier.put(requesterId, tier);
            notifyRefresh(List.of(requesterId));
            return ActionOutcome.SUCCESS;
        }
        if (!party.isLeader(requesterId)) {
            return ActionOutcome.NOT_LEADER;
        }
        party.setSelectedTier(requesterId, tier);
        soloPreferredTier.put(requesterId, tier);
        notifyRefresh(party.members());
        return ActionOutcome.SUCCESS;
    }

    public void onPlayerQuit(UUID uuid) {
        if (uuid == null) {
            return;
        }
        soloPreferredTier.remove(uuid);
        leaveParty(uuid);
    }

    public void clear() {
        partyByMember.clear();
        soloPreferredTier.clear();
    }

    public int activePartyCount() {
        return (int) partyByMember.values().stream().distinct().count();
    }

    private void notifyRefresh(Iterable<UUID> targets) {
        if (targets == null) {
            return;
        }
        Consumer<UUID> primary = guiRefreshHook;
        for (UUID id : targets) {
            if (id == null) {
                continue;
            }
            if (primary != null) {
                primary.accept(id);
            }
            for (Consumer<UUID> extra : extraGuiRefreshHooks) {
                extra.accept(id);
            }
        }
    }

    public static String resolvePlayerName(UUID uuid) {
        if (uuid == null) {
            return "Unknown";
        }
        if (Bukkit.getServer() != null) {
            Player online = Bukkit.getPlayer(uuid);
            if (online != null) {
                return online.getName();
            }
            org.bukkit.OfflinePlayer offlinePlayer = Bukkit.getOfflinePlayer(uuid);
            String offline = offlinePlayer != null ? offlinePlayer.getName() : null;
            if (offline != null && !offline.isBlank()) {
                return offline;
            }
        }
        return uuid.toString().substring(0, 8);
    }
}
