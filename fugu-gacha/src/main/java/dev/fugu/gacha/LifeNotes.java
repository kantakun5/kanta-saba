package dev.fugu.gacha;

import dev.fugu.api.summary.LifeKind;
import dev.fugu.api.summary.PlayerLifeLog;
import java.util.UUID;
import org.bukkit.Bukkit;

/** Reports ticket and rare-pull lines. Swallows failures so the pull still finishes. */
final class LifeNotes {
    private LifeNotes() {}

    static boolean rareTicket(GachaTicketItems.Rarity rarity) {
        if (rarity == null) {
            return false;
        }
        return switch (rarity) {
            case RARE, EPIC, ULTIMATE, LEGENDARY, GODLIKE, MORIMORI, GOKUJO -> true;
            default -> false;
        };
    }

    /**
     * B-279 D-7 (PL235): effective classification including the upside roll (same rule as
     * {@code GachaPullService.classifyOutcomeTier} 3370-3372): an UNCOMMON upside lands in the
     * RARE tier and counts as a rare pull. Lower rarities' upsides stay below RARE.
     */
    static boolean rareTicket(GachaTicketItems.Rarity rarity, boolean upside) {
        if (rarity == null) {
            return false;
        }
        return rareTicket(rarity)
                || (upside && rarity == GachaTicketItems.Rarity.UNCOMMON);
    }

    static void ticket(UUID playerId, String playerName, GachaTicketItems.Rarity rarity) {
        boolean rare = rareTicket(rarity);
        record(playerId, LifeKind.TICKET, name(playerName) + (rare ? "がレアチケットを手に入れた" : "がチケットを手に入れた"));
    }

    static void rarePull(UUID playerId, String playerName) {
        record(playerId, LifeKind.GACHA_RARE, name(playerName) + "がガチャでレアを引いた");
    }

    private static String name(String playerName) {
        if (playerName == null || playerName.isBlank()) {
            return "誰か";
        }
        return playerName.strip();
    }

    private static void record(UUID playerId, LifeKind kind, String detail) {
        try {
            if (playerId == null || kind == null) {
                return;
            }
            PlayerLifeLog log = Bukkit.getServicesManager().load(PlayerLifeLog.class);
            if (log == null) {
                return;
            }
            log.record(playerId, kind, detail, System.currentTimeMillis());
        } catch (Throwable ex) {
            // summary must not stop the gacha
        }
    }
}
