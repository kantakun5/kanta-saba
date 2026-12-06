package dev.fugu.companion.client.gacha;

import java.util.Locale;
import java.util.Set;

/**
 * Client-to-server action payload for {@code fugu:gacha_c2s} ({@code FGK1} v1).
 * Validation rules mirror server {@code dev.fugu.gacha.GachaWireCodec.GachaAction} byte-for-byte.
 */
public record GachaAction(String type, String rarity, int count) {
    public static final Set<String> VALID_ACTION_TYPES =
            Set.of(
                    "OPEN",
                    "SELECT_RARITY",
                    "PULL_COIN",
                    "OPEN_TICKET",
                    "OPEN_MULTI",
                    "BUY_TICKET",
                    "CLAIM",
                    "RESUME",
                    "CLASSIC",
                    "CLOSE",
                    "REROLL_ITEM",
                    "REROLL_ENCHANT",
                    "REROLL_LEVEL",
                    "REROLL_FULL");

    public GachaAction {
        type = type == null ? "" : type.trim().toUpperCase(Locale.ROOT);
        rarity = rarity == null ? "" : rarity.trim().toUpperCase(Locale.ROOT);
    }

    public boolean isValid() {
        if (!VALID_ACTION_TYPES.contains(type)) {
            return false;
        }
        if (rarity.length() > GachaSnapshot.MAX_RARITY_CHARS) {
            return false;
        }
        if (count < 0 || count > 64) {
            return false;
        }
        return switch (type) {
            case "SELECT_RARITY" -> !rarity.isEmpty();
            case "OPEN_MULTI" -> count <= GachaSnapshot.MAX_BATCH_COUNT;
            case "BUY_TICKET" -> count == 0 || count <= GachaSnapshot.DEFAULT_DAILY_CAP;
            default -> true;
        };
    }

    public static GachaAction open(String rarity) {
        return new GachaAction("OPEN", rarity, 0);
    }

    public static GachaAction selectRarity(String rarity) {
        return new GachaAction("SELECT_RARITY", rarity, 0);
    }

    public static GachaAction pullCoin() {
        return new GachaAction("PULL_COIN", "", 0);
    }

    public static GachaAction openTicket(String rarity) {
        return new GachaAction("OPEN_TICKET", rarity, 1);
    }

    public static GachaAction openMulti(String rarity, int count) {
        return new GachaAction("OPEN_MULTI", rarity, count);
    }

    public static GachaAction buyTicket(int count) {
        return new GachaAction("BUY_TICKET", "", count);
    }

    public static GachaAction claim() {
        return new GachaAction("CLAIM", "", 0);
    }

    public static GachaAction resume() {
        return new GachaAction("RESUME", "", 0);
    }

    public static GachaAction classic() {
        return new GachaAction("CLASSIC", "", 0);
    }

    public static GachaAction close() {
        return new GachaAction("CLOSE", "", 0);
    }

    public static GachaAction reroll(String mode) {
        if (mode == null || mode.isBlank()) {
            return new GachaAction("", "", 0);
        }
        String norm = mode.trim().toUpperCase(Locale.ROOT);
        String actionType =
                switch (norm) {
                    case "ITEM", "REROLL_ITEM" -> "REROLL_ITEM";
                    case "ENCHANT", "REROLL_ENCHANT" -> "REROLL_ENCHANT";
                    case "LEVEL", "REROLL_LEVEL" -> "REROLL_LEVEL";
                    case "FULL", "REROLL_FULL" -> "REROLL_FULL";
                    default -> "";
                };
        return new GachaAction(actionType, "", 0);
    }
}
