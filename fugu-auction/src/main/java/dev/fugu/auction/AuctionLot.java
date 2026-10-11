package dev.fugu.auction;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** One in-progress listing. Terminal lots are deleted from yaml. */
public final class AuctionLot {
    public enum Phase {
        ANNOUNCE,
        BIDDING,
        SETTLING,
        SETTLED,
        CANCELLED
    }

    public static final class Hold {
        public int seq;
        public UUID playerId;
        public String playerName = "";
        public long amountMinor;
        public long taxMinor;
        public long netMinor;
        public String netHoldId;
        public String taxHoldId;
        public long atMs;
        public boolean rehold;

        public String netReleaseStep() {
            return (rehold ? "release-rehold-net-" : "release-net-") + seq;
        }

        public String taxReleaseStep() {
            return (rehold ? "release-rehold-tax-" : "release-tax-") + seq;
        }

        public boolean hasNetHold() {
            return netHoldId != null && !netHoldId.isBlank();
        }
    }

    public UUID id;
    public UUID sellerId;
    public String sellerName = "";
    public byte[] itemBytes = new byte[0];
    public String itemLabel = "";
    public long minMinor;
    public Phase phase = Phase.ANNOUNCE;
    public long announceEndsAtMs;
    public long bidEndsAtMs;
    public long controlEpoch;
    public final LinkedHashSet<UUID> participants = new LinkedHashSet<>();
    public final Map<UUID, Long> lastAcceptedAtMs = new LinkedHashMap<>();
    public int nextSeq = 1;
    public Hold standing;
    public final List<Hold> stale = new ArrayList<>();
    public boolean sinkDone;
    public boolean captureDone;
    public boolean itemDelivered;
    public String sinkOperationId = "";
    public String captureOperationId = "";
    /** Treasury share of this lot's tax must be burned, not paid again. */
    public boolean taxFallback;
    public long settledTreasuryMinor;
    public long settledBurnMinor;
    public boolean settledTreasuryFallback;

    public boolean participant(UUID playerId) {
        return playerId != null && participants.contains(playerId);
    }

    public boolean seller(UUID playerId) {
        return playerId != null && playerId.equals(sellerId);
    }

    /** Announce-window logout keeps a pressed join. Holds stay after bidding starts. */
    public void noteLogout(UUID playerId) {
        if (playerId == null) {
            return;
        }
    }

    public long currentHighMinor() {
        return standing == null ? 0L : standing.amountMinor;
    }

    public long lastAccepted(UUID playerId) {
        Long at = lastAcceptedAtMs.get(playerId);
        return at == null ? 0L : at;
    }
}
