package dev.fugu.mob.koma;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.random.RandomGenerator;

/** Pure-Java deterministic/probabilistic rules for Koma Battle selection and weighted elimination. */
public final class KomaBattleRules {
    /** Fixed offline UUID for the OP-only {@code /loot demo ... rival} sparring top. */
    public static final UUID DEMO_RIVAL_UUID =
            UUID.nameUUIDFromBytes("fugu:koma:demo-rival".getBytes(StandardCharsets.UTF_8));

    private KomaBattleRules() {}

    /**
     * Assigns any unconfirmed participant without a valid choice to an available entry,
     * prioritizing empty (unoccupied) entries first so solo wins happen whenever possible.
     */
    public static Map<UUID, String> assignUnselected(
            List<UUID> unconfirmedParticipants,
            Map<UUID, String> currentChoices,
            Set<String> confirmedEntryIds,
            List<KomaEntry> allEntries) {
        Map<UUID, String> result = new LinkedHashMap<>();
        if (allEntries == null || allEntries.isEmpty() || unconfirmedParticipants == null) {
            return result;
        }
        Set<String> confirmed = confirmedEntryIds == null ? Set.of() : confirmedEntryIds;
        List<KomaEntry> available = new ArrayList<>();
        Set<String> validIds = new HashSet<>();
        for (KomaEntry entry : allEntries) {
            if (entry != null && !confirmed.contains(entry.id())) {
                available.add(entry);
                validIds.add(entry.id());
            }
        }
        if (available.isEmpty()) {
            return result;
        }

        Set<String> occupied = new HashSet<>();
        if (currentChoices != null) {
            for (UUID playerId : unconfirmedParticipants) {
                String chosen = currentChoices.get(playerId);
                if (chosen != null && validIds.contains(chosen)) {
                    result.put(playerId, chosen);
                    occupied.add(chosen);
                }
            }
        }

        for (UUID playerId : unconfirmedParticipants) {
            if (result.containsKey(playerId)) {
                continue;
            }
            String picked = null;
            for (KomaEntry candidate : available) {
                if (!occupied.contains(candidate.id())) {
                    picked = candidate.id();
                    break;
                }
            }
            if (picked == null) {
                picked = available.get(0).id();
            }
            result.put(playerId, picked);
            occupied.add(picked);
        }
        return result;
    }

    /**
     * Rolls weighted elimination order for 2+ contenders. The LAST UUID in the returned list is the
     * winner; earlier UUIDs are eliminated in order.
     */
    public static List<UUID> rollEliminationOrder(
            List<KomaParticipant> contenders, RandomGenerator rng) {
        if (contenders == null || contenders.isEmpty()) {
            return List.of();
        }
        if (contenders.size() == 1) {
            return List.of(contenders.get(0).playerId());
        }
        List<KomaParticipant> pool = new ArrayList<>(contenders);
        double totalWeight = 0.0;
        for (KomaParticipant p : pool) {
            totalWeight += Math.max(0.1, p.weight());
        }
        double roll = rng.nextDouble() * totalWeight;
        double cursor = 0.0;
        int winnerIndex = pool.size() - 1;
        for (int i = 0; i < pool.size(); i++) {
            cursor += Math.max(0.1, pool.get(i).weight());
            if (roll < cursor) {
                winnerIndex = i;
                break;
            }
        }
        KomaParticipant winner = pool.remove(winnerIndex);

        // Shuffle remaining losers for dramatic elimination sequence
        for (int i = pool.size() - 1; i > 0; i--) {
            int swap = rng.nextInt(i + 1);
            KomaParticipant tmp = pool.get(i);
            pool.set(i, pool.get(swap));
            pool.set(swap, tmp);
        }

        List<UUID> order = new ArrayList<>(contenders.size());
        for (KomaParticipant loser : pool) {
            order.add(loser.playerId());
        }
        order.add(winner.playerId());
        return List.copyOf(order);
    }

    /** Multiplayer reward quality bonus percent (+10% / +20% / +35%). */
    public static int multiBonusPercent(int participantCount) {
        if (participantCount >= 4) {
            return 35;
        }
        if (participantCount == 3) {
            return 20;
        }
        if (participantCount == 2) {
            return 10;
        }
        return 0;
    }

    /** Maximum number of GRAND treasure slots on a board (capped at 2). */
    public static int maxGrandSlots(int participantCount, boolean soloDraft) {
        if (soloDraft || participantCount <= 1) {
            return 1;
        }
        return Math.min(2, participantCount >= 3 ? 2 : 1);
    }

    /** Total board entry count (3 for solo draft, otherwise participant count). */
    public static int totalEntryCount(int participantCount, boolean soloDraft) {
        if (soloDraft && participantCount <= 1) {
            return 3;
        }
        return Math.max(1, participantCount);
    }

    /** Formats an ASCII/Unicode countdown bar for GUI lore. */
    public static String progressBar(int remainingSeconds, int totalSeconds) {
        int safeTotal = Math.max(1, totalSeconds);
        int clamped = Math.max(0, Math.min(safeTotal, remainingSeconds));
        int filled = (int) Math.round((clamped * 10.0) / safeTotal);
        StringBuilder sb = new StringBuilder("§a");
        for (int i = 0; i < 10; i++) {
            if (i == filled) {
                sb.append("§8");
            }
            sb.append(i < filled ? "■" : "□");
        }
        return sb.toString();
    }
}
