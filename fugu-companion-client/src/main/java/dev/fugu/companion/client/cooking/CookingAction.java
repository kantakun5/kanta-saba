package dev.fugu.companion.client.cooking;

import dev.fugu.companion.client.common.EquipmentRejectReason;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Client-to-server cooking action sent over {@code fugu:cooking_c2s} ({@code FGCC} v1).
 * Field names mirror design §2.3 exactly. Irrelevant fields stay at their defaults and are
 * omitted on the wire by {@link CookingProtocolCodec}.
 */
public record CookingAction(
        String action,
        long generation,
        int protocolVersion,
        String tab,
        String category,
        int page,
        String milestoneId,
        String selectedComboHash,
        String comboHash,
        String visualKey,
        String vessel,
        boolean reroll,
        boolean applyToHeldItem,
        String uploadId,
        String name,
        int totalBytes,
        int totalChunks,
        int chunkIndex,
        String dataBase64,
        String sku,
        String traderId,
        List<String> visualKeys,
        int contractVersion,
        String itemKey,
        String quoteId,
        String orderOpId,
        long expectedPriceMinor,
        long catalogGeneration,
        long viewEpoch) {

    public static final String HELLO = "HELLO";
    public static final String OPEN = "OPEN";
    public static final String CLOSE = "CLOSE";
    public static final String SELECT_TAB = "SELECT_TAB";
    public static final String CLASSIC_FILTER = "CLASSIC_FILTER";
    public static final String CLAIM_JOURNAL = "CLAIM_JOURNAL";
    public static final String AI_DEX_PAGE = "AI_DEX_PAGE";
    public static final String CHEF_CONSULT = "CHEF_CONSULT";
    public static final String STUDIO_SELECT = "STUDIO_SELECT";
    public static final String STUDIO_GENERATE_AI = "STUDIO_GENERATE_AI";
    public static final String STUDIO_SET_VESSEL = "STUDIO_SET_VESSEL";
    public static final String STUDIO_APPLY_CUSTOM = "STUDIO_APPLY_CUSTOM";
    public static final String STUDIO_VOXELIZE_PNG = "STUDIO_VOXELIZE_PNG";
    public static final String STUDIO_DELETE_ART = "STUDIO_DELETE_ART";
    public static final String UPLOAD_PNG_BEGIN = "UPLOAD_PNG_BEGIN";
    public static final String UPLOAD_PNG_CHUNK = "UPLOAD_PNG_CHUNK";
    public static final String UPLOAD_PNG_COMMIT = "UPLOAD_PNG_COMMIT";
    public static final String SHOP_BUY = "SHOP_BUY";
    public static final String OPEN_TRADER_SHOP = "OPEN_TRADER_SHOP";
    public static final String TOGGLE_MINIGAME = "TOGGLE_MINIGAME";
    public static final String OPEN_CLASSIC_CHEST = "OPEN_CLASSIC_CHEST";
    public static final String REQUEST_VISUAL = "REQUEST_VISUAL";

    public static final Set<String> VALID_ACTIONS =
            Set.of(
                    HELLO, OPEN, CLOSE, SELECT_TAB, CLASSIC_FILTER, CLAIM_JOURNAL, AI_DEX_PAGE,
                    CHEF_CONSULT, STUDIO_SELECT, STUDIO_GENERATE_AI, STUDIO_SET_VESSEL,
                    STUDIO_APPLY_CUSTOM, STUDIO_VOXELIZE_PNG, STUDIO_DELETE_ART, UPLOAD_PNG_BEGIN,
                    UPLOAD_PNG_CHUNK, UPLOAD_PNG_COMMIT, SHOP_BUY, OPEN_TRADER_SHOP,
                    TOGGLE_MINIGAME, OPEN_CLASSIC_CHEST, REQUEST_VISUAL);

    public static final int MAX_UPLOAD_TOTAL_BYTES = 65_536;
    public static final int MAX_UPLOAD_CHUNKS = 4;
    public static final int MAX_CHUNK_RAW_BYTES = 16_384;
    public static final int MAX_REQUEST_VISUAL_KEYS = 16;

    public CookingAction {
        action = action == null ? "" : action.trim().toUpperCase(Locale.ROOT);
        generation = Math.max(0L, generation);
        if (HELLO.equals(action) && protocolVersion <= 0) {
            protocolVersion = 1;
        }
        protocolVersion = Math.max(0, protocolVersion);
        tab = normalizeTab(tab);
        category = safeTrim(category);
        page = Math.max(0, page);
        milestoneId = safeTrim(milestoneId);
        selectedComboHash = safeTrim(selectedComboHash);
        comboHash = safeTrim(comboHash);
        visualKey = safeTrim(visualKey);
        vessel = vessel == null ? "" : vessel.trim().toLowerCase(Locale.ROOT);
        uploadId = safeTrim(uploadId);
        name = name == null ? "" : name;
        totalBytes = Math.max(0, totalBytes);
        totalChunks = Math.max(0, totalChunks);
        chunkIndex = Math.max(0, chunkIndex);
        dataBase64 = safeTrim(dataBase64);
        sku = safeTrim(sku);
        traderId = safeTrim(traderId).toLowerCase(Locale.ROOT);
        visualKeys = copyKeys(visualKeys);
        itemKey = safeTrim(itemKey);
        quoteId = safeTrim(quoteId);
        orderOpId = safeTrim(orderOpId);
        expectedPriceMinor = Math.max(0L, expectedPriceMinor);
        catalogGeneration = Math.max(0L, catalogGeneration);
        viewEpoch = Math.max(0L, viewEpoch);
    }

    /** Legacy (pre-B-238) construction: no equipment contract binding. */
    public CookingAction(
            String action,
            long generation,
            int protocolVersion,
            String tab,
            String category,
            int page,
            String milestoneId,
            String selectedComboHash,
            String comboHash,
            String visualKey,
            String vessel,
            boolean reroll,
            boolean applyToHeldItem,
            String uploadId,
            String name,
            int totalBytes,
            int totalChunks,
            int chunkIndex,
            String dataBase64,
            String sku,
            String traderId,
            List<String> visualKeys) {
        this(
                action,
                generation,
                protocolVersion,
                tab,
                category,
                page,
                milestoneId,
                selectedComboHash,
                comboHash,
                visualKey,
                vessel,
                reroll,
                applyToHeldItem,
                uploadId,
                name,
                totalBytes,
                totalChunks,
                chunkIndex,
                dataBase64,
                sku,
                traderId,
                visualKeys,
                0,
                "",
                "",
                "",
                0L,
                0L,
                0L);
    }

    /** True for a strict v2 utensil equipment purchase carried by {@code SHOP_BUY}. */
    public boolean isStrictEquipmentPurchase() {
        return SHOP_BUY.equals(action)
                && EquipmentRejectReason.isStrictEquipmentContractVersion(contractVersion)
                && isEquipmentStableKey(itemKey)
                && EquipmentRejectReason.hasUsableQuoteId(quoteId)
                && !orderOpId.isBlank()
                && expectedPriceMinor > 0L;
    }

    /** True when {@code stableKey} denotes one of the five cooking utensils. */
    public static boolean isEquipmentStableKey(String stableKey) {
        if (stableKey == null || !stableKey.startsWith("EQ:fugu-cooking:")) {
            return false;
        }
        String id = stableKey.substring("EQ:fugu-cooking:".length());
        return "iron_skillet".equals(id)
                || "cutting_board".equals(id)
                || "stone_oven".equals(id)
                || "cafe_counter".equals(id)
                || "smoker_hearth".equals(id);
    }

    /** Convenience constructor for simple generation-less actions. */
    public CookingAction(String action, long generation) {
        this(action, generation, 0, "", "", 0, "", "", "", "", "", false, false, "", "", 0, 0, 0, "", "", "", List.of());
    }

    /** {@link #action()} alias in the terminal-action style used elsewhere in this module. */
    public String type() {
        return action;
    }

    public boolean isValid() {
        if (action == null || !VALID_ACTIONS.contains(action) || generation < 0L) {
            return false;
        }
        if (tab.length() > 32
                || category.length() > 128
                || milestoneId.length() > 256
                || selectedComboHash.length() > 256
                || comboHash.length() > 256
                || visualKey.length() > 256
                || vessel.length() > 32
                || uploadId.length() > 128
                || name.length() > 128
                || sku.length() > 128
                || traderId.length() > 64
                || itemKey.length() > 128
                || quoteId.length() > 128
                || orderOpId.length() > 128) {
            return false;
        }
        if (contractVersion < 0 || expectedPriceMinor < 0L || catalogGeneration < 0L || viewEpoch < 0L) {
            return false;
        }
        return switch (action) {
            case HELLO -> protocolVersion == 1;
            case OPEN -> tab.isEmpty() || CookingSnapshot.VALID_TABS.contains(tab);
            case CLOSE, CHEF_CONSULT, TOGGLE_MINIGAME, OPEN_CLASSIC_CHEST -> true;
            case SELECT_TAB -> CookingSnapshot.VALID_TABS.contains(tab);
            case CLASSIC_FILTER -> page >= 0;
            case CLAIM_JOURNAL -> !milestoneId.isEmpty();
            case AI_DEX_PAGE -> page >= 0;
            case STUDIO_SELECT -> !comboHash.isEmpty() || !visualKey.isEmpty();
            case STUDIO_GENERATE_AI -> !comboHash.isEmpty() && (vessel.isEmpty() || isVessel(vessel));
            case STUDIO_SET_VESSEL -> !visualKey.isEmpty() && isVessel(vessel);
            case STUDIO_APPLY_CUSTOM -> !visualKey.isEmpty();
            case STUDIO_VOXELIZE_PNG -> !visualKey.isEmpty() && (vessel.isEmpty() || isVessel(vessel));
            case STUDIO_DELETE_ART -> !visualKey.isEmpty();
            case UPLOAD_PNG_BEGIN ->
                !uploadId.isEmpty()
                        && totalBytes >= 1
                        && totalBytes <= MAX_UPLOAD_TOTAL_BYTES
                        && totalChunks >= 1
                        && totalChunks <= MAX_UPLOAD_CHUNKS
                        && totalBytes <= (long) totalChunks * MAX_CHUNK_RAW_BYTES
                        && (long) (totalChunks - 1) * MAX_CHUNK_RAW_BYTES < totalBytes
                        && (vessel.isEmpty() || isVessel(vessel));
            case UPLOAD_PNG_CHUNK ->
                !uploadId.isEmpty()
                        && chunkIndex >= 0
                        && chunkIndex < MAX_UPLOAD_CHUNKS
                        && chunkDecodedLengthOk();
            case UPLOAD_PNG_COMMIT -> !uploadId.isEmpty();
            case SHOP_BUY -> !sku.isEmpty();
            case OPEN_TRADER_SHOP -> true;
            case REQUEST_VISUAL ->
                !visualKeys.isEmpty() && visualKeys.size() <= MAX_REQUEST_VISUAL_KEYS
                        && visualKeys.stream().allMatch(k -> !k.isBlank() && k.length() <= 256);
            default -> false;
        };
    }

    private boolean chunkDecodedLengthOk() {
        if (dataBase64 == null || dataBase64.isEmpty()) {
            return false;
        }
        try {
            byte[] raw = Base64.getDecoder().decode(dataBase64);
            return raw.length >= 1 && raw.length <= MAX_CHUNK_RAW_BYTES;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    static boolean isVessel(String v) {
        return switch (v) {
            case "board", "plate", "ramen", "skillet", "donabe", "cauldron", "parfait", "none" -> true;
            default -> false;
        };
    }

    private static String normalizeTab(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        return raw.trim().toLowerCase(Locale.ROOT);
    }

    private static String safeTrim(String s) {
        return s == null ? "" : s.trim();
    }

    private static List<String> copyKeys(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        return raw.stream().filter(Objects::nonNull).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    private static CookingAction base(String action, long generation) {
        return new CookingAction(
                action, Math.max(0L, generation), 0, "", "", 0, "", "", "", "", "", false, false, "", "", 0, 0, 0, "", "", "", List.of());
    }

    private CookingAction withTab(String newTab) {
        return new CookingAction(action, generation, protocolVersion, newTab, category, page, milestoneId,
                selectedComboHash, comboHash, visualKey, vessel, reroll, applyToHeldItem, uploadId, name,
                totalBytes, totalChunks, chunkIndex, dataBase64, sku, traderId, visualKeys);
    }

    public static CookingAction hello() {
        return new CookingAction(HELLO, 0L, 1, "", "", 0, "", "", "", "", "", false, false, "", "", 0, 0, 0, "", "", "", List.of());
    }

    public static CookingAction hello(int protocolVersion) {
        return new CookingAction(HELLO, 0L, protocolVersion, "", "", 0, "", "", "", "", "", false, false, "", "", 0, 0, 0, "", "", "", List.of());
    }

    public static CookingAction open() {
        return open("", 0L);
    }

    public static CookingAction open(String tab) {
        return open(tab, 0L);
    }

    public static CookingAction open(String tab, long generation) {
        return base(OPEN, generation).withTab(tab);
    }

    public static CookingAction close() {
        return base(CLOSE, 0L);
    }

    public static CookingAction close(long generation) {
        return base(CLOSE, generation);
    }

    public static CookingAction selectTab(String tab, long generation) {
        return base(SELECT_TAB, generation).withTab(tab);
    }

    public static CookingAction selectTab(String tab) {
        return selectTab(tab, 0L);
    }

    public static CookingAction classicFilter(String category, int page, long generation) {
        CookingAction b = base(CLASSIC_FILTER, generation);
        return new CookingAction(b.action(), b.generation(), 0, "", category, page, "", "", "", "", "", false, false, "", "", 0, 0, 0, "", "", "", List.of());
    }

    public static CookingAction classicFilter(String category, int page) {
        return classicFilter(category, page, 0L);
    }

    public static CookingAction claimJournal(String milestoneId, long generation) {
        return new CookingAction(CLAIM_JOURNAL, Math.max(0L, generation), 0, "", "", 0, milestoneId, "", "", "", "", false, false, "", "", 0, 0, 0, "", "", "", List.of());
    }

    public static CookingAction claimJournal(String milestoneId) {
        return claimJournal(milestoneId, 0L);
    }

    public static CookingAction aiDexPage(int page, String selectedComboHash, long generation) {
        return new CookingAction(AI_DEX_PAGE, Math.max(0L, generation), 0, "", "", page, "", selectedComboHash, "", "", "", false, false, "", "", 0, 0, 0, "", "", "", List.of());
    }

    public static CookingAction aiDexPage(int page, long generation) {
        return aiDexPage(page, "", generation);
    }

    public static CookingAction aiDexPage(int page) {
        return aiDexPage(page, "", 0L);
    }

    public static CookingAction chefConsult(long generation) {
        return base(CHEF_CONSULT, generation);
    }

    public static CookingAction chefConsult() {
        return chefConsult(0L);
    }

    public static CookingAction studioSelect(String comboHash, String visualKey, long generation) {
        return new CookingAction(STUDIO_SELECT, Math.max(0L, generation), 0, "", "", 0, "", "", comboHash, visualKey, "", false, false, "", "", 0, 0, 0, "", "", "", List.of());
    }

    public static CookingAction studioSelect(String comboHash, long generation) {
        return studioSelect(comboHash, "", generation);
    }

    public static CookingAction studioGenerateAi(String comboHash, String vessel, boolean reroll, long generation) {
        return new CookingAction(STUDIO_GENERATE_AI, Math.max(0L, generation), 0, "", "", 0, "", "", comboHash, "", vessel, reroll, false, "", "", 0, 0, 0, "", "", "", List.of());
    }

    public static CookingAction studioGenerateAi(String comboHash, long generation) {
        return studioGenerateAi(comboHash, "", false, generation);
    }

    public static CookingAction studioSetVessel(String visualKey, String vessel, long generation) {
        return new CookingAction(STUDIO_SET_VESSEL, Math.max(0L, generation), 0, "", "", 0, "", "", "", visualKey, vessel, false, false, "", "", 0, 0, 0, "", "", "", List.of());
    }

    public static CookingAction studioApplyCustom(String visualKey, String comboHash, boolean applyToHeldItem, long generation) {
        return new CookingAction(STUDIO_APPLY_CUSTOM, Math.max(0L, generation), 0, "", "", 0, "", "", comboHash, visualKey, "", false, applyToHeldItem, "", "", 0, 0, 0, "", "", "", List.of());
    }

    public static CookingAction studioApplyCustom(String visualKey, long generation) {
        return studioApplyCustom(visualKey, "", false, generation);
    }

    public static CookingAction studioVoxelizePng(String visualKey, String vessel, long generation) {
        return new CookingAction(STUDIO_VOXELIZE_PNG, Math.max(0L, generation), 0, "", "", 0, "", "", "", visualKey, vessel, false, false, "", "", 0, 0, 0, "", "", "", List.of());
    }

    public static CookingAction studioVoxelizePng(String visualKey, long generation) {
        return studioVoxelizePng(visualKey, "", generation);
    }

    public static CookingAction studioDeleteArt(String visualKey, long generation) {
        return new CookingAction(STUDIO_DELETE_ART, Math.max(0L, generation), 0, "", "", 0, "", "", "", visualKey, "", false, false, "", "", 0, 0, 0, "", "", "", List.of());
    }

    public static CookingAction studioDeleteArt(String visualKey) {
        return studioDeleteArt(visualKey, 0L);
    }

    public static CookingAction uploadPngBegin(
            String uploadId, String name, int totalBytes, int totalChunks, String vessel, boolean applyToHeldItem, String comboHash) {
        return new CookingAction(UPLOAD_PNG_BEGIN, 0L, 0, "", "", 0, "", "", comboHash, "", vessel, false, applyToHeldItem, uploadId, name, totalBytes, totalChunks, 0, "", "", "", List.of());
    }

    public static CookingAction uploadPngBegin(String uploadId, String name, int totalBytes, int totalChunks) {
        return uploadPngBegin(uploadId, name, totalBytes, totalChunks, "", false, "");
    }

    public static CookingAction uploadPngChunk(String uploadId, int chunkIndex, String dataBase64) {
        return new CookingAction(UPLOAD_PNG_CHUNK, 0L, 0, "", "", 0, "", "", "", "", "", false, false, uploadId, "", 0, 0, chunkIndex, dataBase64, "", "", List.of());
    }

    public static CookingAction uploadPngChunk(String uploadId, int chunkIndex, byte[] rawChunk) {
        String encoded = rawChunk == null ? "" : Base64.getEncoder().encodeToString(rawChunk);
        return uploadPngChunk(uploadId, chunkIndex, encoded);
    }

    public static CookingAction uploadPngCommit(String uploadId) {
        return new CookingAction(UPLOAD_PNG_COMMIT, 0L, 0, "", "", 0, "", "", "", "", "", false, false, uploadId, "", 0, 0, 0, "", "", "", List.of());
    }

    public static CookingAction shopBuy(String sku, long generation) {
        return new CookingAction(SHOP_BUY, Math.max(0L, generation), 0, "", "", 0, "", "", "", "", "", false, false, "", "", 0, 0, 0, "", sku, "", List.of());
    }

    public static CookingAction shopBuy(String sku) {
        return shopBuy(sku, 0L);
    }

    /**
     * Strict v2 utensil equipment purchase. The server surface is {@code SHOP_BUY} carrying {@code
     * sku="utensil:<id>"} plus the equipment binding (design §6.1 Cooking C2S column); legacy
     * {@code SHOP_BUY} without the binding is rejected server-side at zero charge.
     */
    public static CookingAction buyUtensilEquipment(
            String sku,
            long generation,
            String itemKey,
            String quoteId,
            String orderOpId,
            long expectedPriceMinor,
            long catalogGeneration,
            long viewEpoch) {
        return new CookingAction(
                SHOP_BUY,
                Math.max(0L, generation),
                0,
                "",
                "",
                0,
                "",
                "",
                "",
                "",
                "",
                false,
                false,
                "",
                "",
                0,
                0,
                0,
                "",
                sku,
                "",
                List.of(),
                EquipmentRejectReason.EQUIPMENT_CONTRACT_VERSION,
                itemKey,
                quoteId,
                orderOpId,
                expectedPriceMinor,
                catalogGeneration,
                viewEpoch);
    }

    public static CookingAction openTraderShop(String traderId, long generation) {
        String trader = traderId == null || traderId.isBlank() ? "food" : traderId;
        return new CookingAction(OPEN_TRADER_SHOP, Math.max(0L, generation), 0, "", "", 0, "", "", "", "", "", false, false, "", "", 0, 0, 0, "", "", trader, List.of());
    }

    public static CookingAction openTraderShop(long generation) {
        return openTraderShop("food", generation);
    }

    public static CookingAction toggleMinigame(long generation) {
        return base(TOGGLE_MINIGAME, generation);
    }

    public static CookingAction toggleMinigame() {
        return toggleMinigame(0L);
    }

    public static CookingAction openClassicChest(long generation) {
        return base(OPEN_CLASSIC_CHEST, generation);
    }

    public static CookingAction openClassicChest() {
        return openClassicChest(0L);
    }

    public static CookingAction requestVisual(List<String> visualKeys) {
        return new CookingAction(REQUEST_VISUAL, 0L, 0, "", "", 0, "", "", "", "", "", false, false, "", "", 0, 0, 0, "", "", "", visualKeys);
    }

    public static CookingAction requestVisual(String... visualKeys) {
        return requestVisual(visualKeys == null ? List.of() : List.of(visualKeys));
    }
}
