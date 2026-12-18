package dev.fugu.companion.client.fishing;

import dev.fugu.companion.client.common.EquipmentRejectReason;
import java.util.Locale;
import java.util.Set;

/**
 * Client-to-server fishing terminal action sent over {@code fugu:fishing_c2s} ({@code FFA1} v1).
 *
 * <p>B-238 (design §6.1): equipment kits (aquarium/gyotaku) carry the strict v2 binding ({@code
 * contractVersion=2}, {@code itemKey}, {@code quoteId}, {@code orderOpId}, {@code
 * expectedPriceMinor}, {@code catalogGeneration}, {@code viewEpoch}) mirroring the server {@code
 * FishingWireCodec.FishingAction} field-for-field. Bait purchases ({@code equipment=false}) keep
 * the legacy {@code BUY_ITEM} shape.
 */
public record FishingAction(
        String type,
        String arg,
        long generation,
        int contractVersion,
        String itemKey,
        String quoteId,
        String orderOpId,
        long expectedPriceMinor,
        long catalogGeneration,
        long viewEpoch) {

    public static final int MAX_ARG_CHARS = 128;

    public static final String SELECT_TAB = "SELECT_TAB";
    public static final String SELECT_FISH = "SELECT_FISH";
    public static final String SET_FILTER = "SET_FILTER";
    public static final String SELL_SLOT = "SELL_SLOT";
    public static final String SELL_ALL = "SELL_ALL";
    public static final String BUY_ITEM = "BUY_ITEM";
    /** B-238 strict equipment purchase (common {@code TraderEquipmentService} commit). */
    public static final String BUY_EQUIPMENT = "BUY_EQUIPMENT";
    public static final String CLAIM_MILESTONE = "CLAIM_MILESTONE";
    public static final String VOTE_TOURNEY = "VOTE_TOURNEY";
    public static final String TOGGLE_MINIGAME = "TOGGLE_MINIGAME";
    public static final String OPEN_CLASSIC = "OPEN_CLASSIC";
    public static final String CLOSE = "CLOSE";
    public static final String REFRESH = "REFRESH";

    private static final Set<String> VALID_TYPES =
            Set.of(
                    SELECT_TAB,
                    SELECT_FISH,
                    SET_FILTER,
                    SELL_SLOT,
                    SELL_ALL,
                    BUY_ITEM,
                    BUY_EQUIPMENT,
                    CLAIM_MILESTONE,
                    VOTE_TOURNEY,
                    TOGGLE_MINIGAME,
                    OPEN_CLASSIC,
                    CLOSE,
                    REFRESH);

    public FishingAction {
        type = type == null ? "" : type.trim().toUpperCase(Locale.ROOT);
        String normalizedArg = arg == null ? "" : arg.trim();
        if (SELECT_TAB.equals(type)
                || SET_FILTER.equals(type)
                || TOGGLE_MINIGAME.equals(type)) {
            normalizedArg = normalizedArg.toUpperCase(Locale.ROOT);
        }
        arg = normalizedArg;
        itemKey = itemKey == null ? "" : itemKey.trim();
        quoteId = quoteId == null ? "" : quoteId.trim();
        orderOpId = orderOpId == null ? "" : orderOpId.trim();
    }

    /** Legacy (pre-B-238) construction: no equipment contract binding. */
    public FishingAction(String type, String arg, long generation) {
        this(type, arg, generation, 0, "", "", "", 0L, 0L, 0L);
    }

    /** Strict v2 equipment request shape (design §6.1 C2S column). */
    public boolean isStrictEquipmentPurchase() {
        return (BUY_ITEM.equals(type) || BUY_EQUIPMENT.equals(type))
                && EquipmentRejectReason.isStrictEquipmentContractVersion(contractVersion)
                && isEquipmentStableKey(itemKey)
                && EquipmentRejectReason.hasUsableQuoteId(quoteId)
                && !orderOpId.isBlank()
                && expectedPriceMinor > 0L;
    }

    /** True when the action attempts an equipment purchase in any contract framing. */
    public boolean isEquipmentPurchaseAttempt() {
        return (BUY_ITEM.equals(type) || BUY_EQUIPMENT.equals(type))
                && (isEquipmentItemId(arg)
                        || isEquipmentStableKey(itemKey)
                        || contractVersion != 0
                        || !quoteId.isBlank());
    }

    /** True when {@code stableKey} denotes one of the two fishing equipment kits. */
    public static boolean isEquipmentStableKey(String stableKey) {
        if (stableKey == null || !stableKey.startsWith("EQ:fugu-fishing:")) {
            return false;
        }
        String id = stableKey.substring("EQ:fugu-fishing:".length());
        return "aquarium".equals(id) || "gyotaku".equals(id);
    }

    /** True when an item id or stable key denotes one of the two fishing equipment kits. */
    public static boolean isEquipmentItemId(String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return false;
        }
        String norm = itemId.trim().toLowerCase(Locale.ROOT);
        String lowerPrefix = "EQ:fugu-fishing:";
        if (norm.startsWith(lowerPrefix)) {
            norm = norm.substring(lowerPrefix.length());
        }
        return "aquarium".equals(norm) || "gyotaku".equals(norm);
    }

    public boolean isValid() {
        if (type == null || arg == null || !VALID_TYPES.contains(type)) {
            return false;
        }
        if (arg.length() > MAX_ARG_CHARS || generation < 0L) {
            return false;
        }
        if (itemKey.length() > MAX_ARG_CHARS
                || quoteId.length() > 128
                || orderOpId.length() > 128) {
            return false;
        }
        if (contractVersion < 0
                || expectedPriceMinor < 0L
                || catalogGeneration < 0L
                || viewEpoch < 0L) {
            return false;
        }
        return switch (type) {
            case SELECT_TAB -> FishingSnapshot.VALID_TABS.contains(arg);
            case SET_FILTER -> FishingSnapshot.VALID_FILTERS.contains(arg);
            case SELECT_FISH, BUY_ITEM -> !arg.isEmpty();
            case SELL_SLOT, CLAIM_MILESTONE -> isNonNegativeInt(arg);
            case TOGGLE_MINIGAME -> arg.isEmpty() || "ON".equals(arg) || "OFF".equals(arg);
            default -> true;
        };
    }

    private static boolean isNonNegativeInt(String value) {
        if (value.isEmpty()) {
            return false;
        }
        try {
            return Integer.parseInt(value) >= 0;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    public static FishingAction selectTab(String tab) {
        return selectTab(tab, 0L);
    }

    public static FishingAction selectTab(String tab, long generation) {
        return new FishingAction(SELECT_TAB, tab, Math.max(0L, generation), 0, "", "", "", 0L, 0L, 0L);
    }

    public static FishingAction selectFish(String fishId) {
        return selectFish(fishId, 0L);
    }

    public static FishingAction selectFish(String fishId, long generation) {
        return new FishingAction(SELECT_FISH, fishId, Math.max(0L, generation), 0, "", "", "", 0L, 0L, 0L);
    }

    public static FishingAction setFilter(String filter) {
        return setFilter(filter, 0L);
    }

    public static FishingAction setFilter(String filter, long generation) {
        return new FishingAction(SET_FILTER, filter, Math.max(0L, generation), 0, "", "", "", 0L, 0L, 0L);
    }

    public static FishingAction sellSlot(int slot) {
        return sellSlot(slot, 0L);
    }

    public static FishingAction sellSlot(int slot, long generation) {
        return new FishingAction(SELL_SLOT, Integer.toString(slot), Math.max(0L, generation), 0, "", "", "", 0L, 0L, 0L);
    }

    public static FishingAction sellAll() {
        return sellAll(0L);
    }

    public static FishingAction sellAll(long generation) {
        return new FishingAction(SELL_ALL, "", Math.max(0L, generation), 0, "", "", "", 0L, 0L, 0L);
    }

    public static FishingAction buyItem(String itemId) {
        return buyItem(itemId, 0L);
    }

    public static FishingAction buyItem(String itemId, long generation) {
        return new FishingAction(BUY_ITEM, itemId, Math.max(0L, generation), 0, "", "", "", 0L, 0L, 0L);
    }

    /** Strict v2 equipment purchase for an aquarium/gyotaku kit row. */
    public static FishingAction buyEquipment(
            String itemId,
            long generation,
            String itemKey,
            String quoteId,
            String orderOpId,
            long expectedPriceMinor,
            long catalogGeneration,
            long viewEpoch) {
        return new FishingAction(
                BUY_EQUIPMENT,
                itemId,
                Math.max(0L, generation),
                EquipmentRejectReason.EQUIPMENT_CONTRACT_VERSION,
                itemKey,
                quoteId,
                orderOpId,
                expectedPriceMinor,
                catalogGeneration,
                viewEpoch);
    }

    public static FishingAction claimMilestone(int count) {
        return claimMilestone(count, 0L);
    }

    public static FishingAction claimMilestone(int count, long generation) {
        return new FishingAction(CLAIM_MILESTONE, Integer.toString(count), Math.max(0L, generation), 0, "", "", "", 0L, 0L, 0L);
    }

    public static FishingAction voteTourney() {
        return voteTourney(0L);
    }

    public static FishingAction voteTourney(long generation) {
        return new FishingAction(VOTE_TOURNEY, "", Math.max(0L, generation), 0, "", "", "", 0L, 0L, 0L);
    }

    public static FishingAction voteTourney(String mode, long generation) {
        return new FishingAction(VOTE_TOURNEY, mode, Math.max(0L, generation), 0, "", "", "", 0L, 0L, 0L);
    }

    public static FishingAction toggleMinigame() {
        return toggleMinigame(0L);
    }

    public static FishingAction toggleMinigame(long generation) {
        return new FishingAction(TOGGLE_MINIGAME, "", Math.max(0L, generation), 0, "", "", "", 0L, 0L, 0L);
    }

    public static FishingAction toggleMinigame(boolean enabled) {
        return toggleMinigame(enabled, 0L);
    }

    public static FishingAction toggleMinigame(boolean enabled, long generation) {
        return new FishingAction(
                TOGGLE_MINIGAME, enabled ? "ON" : "OFF", Math.max(0L, generation), 0, "", "", "", 0L, 0L, 0L);
    }

    public static FishingAction openClassic() {
        return openClassic(0L);
    }

    public static FishingAction openClassic(long generation) {
        return new FishingAction(OPEN_CLASSIC, "", Math.max(0L, generation), 0, "", "", "", 0L, 0L, 0L);
    }

    public static FishingAction close() {
        return close(0L);
    }

    public static FishingAction close(long generation) {
        return new FishingAction(CLOSE, "", Math.max(0L, generation), 0, "", "", "", 0L, 0L, 0L);
    }

    public static FishingAction refresh() {
        return refresh(0L);
    }

    public static FishingAction refresh(long generation) {
        return new FishingAction(REFRESH, "", Math.max(0L, generation), 0, "", "", "", 0L, 0L, 0L);
    }
}
