package dev.fugu.companion.client.gacha;

import java.util.Locale;
import java.util.Set;

/**
 * Client-to-server action payload for {@code fugu:gacha_c2s} ({@code FGK1} v1).
 * The first three components are the legacy core; the trailing B-248 tail is always sent by the
 * new client (see {@code GachaNetworking}) and defaults on the legacy path. Validation mirrors
 * server {@code dev.fugu.gacha.GachaWireCodec.GachaAction} byte-for-byte.
 */
public record GachaAction(
        String type,
        String rarity,
        int count,
        String clientCaps,
        long screenGen,
        String requestId,
        String expectedSessionId,
        long expectedSessionVersion,
        long expectedCostMinor) {
    public static final Set<String> VALID_ACTION_TYPES =
            Set.of(
                    "OPEN",
                    "SELECT_RARITY",
                    "PULL_COIN",
                    "OPEN_TICKET",
                    "OPEN_MULTI",
                    "BUY_TICKET",
                    "CONFIRM_SESSION",
                    "CLAIM",
                    "RESUME",
                    "CLASSIC",
                    "CLOSE",
                    "REROLL_ITEM",
                    "REROLL_ENCHANT",
                    "REROLL_LEVEL",
                    "REROLL_FULL");

    /** Durable operations that require a fresh UUID {@code requestId} per press (7 groups). */
    public static final Set<String> DURABLE_ACTION_TYPES =
            Set.of(
                    "PULL_COIN",
                    "OPEN_TICKET",
                    "OPEN_MULTI",
                    "BUY_TICKET",
                    "CONFIRM_SESSION",
                    "CLAIM",
                    "REROLL_ITEM",
                    "REROLL_ENCHANT",
                    "REROLL_LEVEL",
                    "REROLL_FULL");

    public GachaAction {
        type = type == null ? "" : type.trim().toUpperCase(Locale.ROOT);
        rarity = rarity == null ? "" : rarity.trim().toUpperCase(Locale.ROOT);
        clientCaps = safeStr(clientCaps, GachaProtocolCodec.MAX_CLIENT_CAPS_CHARS);
        requestId = safeStr(requestId, GachaSnapshot.MAX_REQUEST_ID_CHARS);
        expectedSessionId = safeStr(expectedSessionId, 128);
    }

    /** Legacy 3-component constructor with old-client tail defaults. */
    public GachaAction(String type, String rarity, int count) {
        this(type, rarity, count, "", 0L, "", "", -1L, -1L);
    }

    /** Copy with the B-248 tail replaced (new-client sends always carry {@code clientCaps}). */
    public GachaAction withTail(
            String caps,
            long gen,
            String reqId,
            String sessionId,
            long sessionVersion,
            long costMinor) {
        return new GachaAction(type, rarity, count, caps, gen, reqId, sessionId, sessionVersion,
                costMinor);
    }

    public boolean isNewClient() {
        return GachaProtocolCodec.hasClientCap(clientCaps, GachaProtocolCodec.CLIENT_CAP_REROLL_V1);
    }

    public boolean hasClientCap(String cap) {
        return GachaProtocolCodec.hasClientCap(clientCaps, cap);
    }

    public boolean isDurable() {
        return DURABLE_ACTION_TYPES.contains(type);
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
        if (!requestId.isEmpty() && !GachaProtocolCodec.isValidRequestId(requestId)) {
            return false;
        }
        if (!expectedSessionId.isEmpty() && expectedSessionVersion < 0L) {
            return false;
        }
        return switch (type) {
            case "SELECT_RARITY" -> !rarity.isEmpty();
            case "OPEN_MULTI" -> count <= GachaSnapshot.MAX_BATCH_COUNT;
            case "BUY_TICKET" -> count == 0 || count <= GachaSnapshot.DEFAULT_DAILY_CAP;
            case "CONFIRM_SESSION" -> !expectedSessionId.isEmpty() && expectedSessionVersion >= 0L;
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

    public static GachaAction confirmSession(String sessionId, long sessionVersion) {
        return new GachaAction("CONFIRM_SESSION", "", 0, "", 0L, "", sessionId, sessionVersion, -1L);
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

    private static String safeStr(String value, int maxChars) {
        if (value == null) {
            return "";
        }
        return value.length() > maxChars ? value.substring(0, maxChars) : value;
    }
}
