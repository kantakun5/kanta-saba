package dev.fugu.companion.client.cooking;

import dev.fugu.companion.client.common.EquipmentRejectReason;
import dev.fugu.companion.client.cooking.CookingSnapshot.AiDex;
import dev.fugu.companion.client.cooking.CookingSnapshot.AiDexItem;
import dev.fugu.companion.client.cooking.CookingSnapshot.ChefConsult;
import dev.fugu.companion.client.cooking.CookingSnapshot.ChefJournal;
import dev.fugu.companion.client.cooking.CookingSnapshot.ClassicDex;
import dev.fugu.companion.client.cooking.CookingSnapshot.ClassicItem;
import dev.fugu.companion.client.cooking.CookingSnapshot.ConsultIngredient;
import dev.fugu.companion.client.cooking.CookingSnapshot.CustomArt;
import dev.fugu.companion.client.cooking.CookingSnapshot.DailyRequest;
import dev.fugu.companion.client.cooking.CookingSnapshot.DailySpecial;
import dev.fugu.companion.client.cooking.CookingSnapshot.Guide;
import dev.fugu.companion.client.cooking.CookingSnapshot.GuideEntry;
import dev.fugu.companion.client.cooking.CookingSnapshot.FeastEntry;
import dev.fugu.companion.client.cooking.CookingSnapshot.JournalMilestone;
import dev.fugu.companion.client.cooking.CookingSnapshot.PlayerState;
import dev.fugu.companion.client.cooking.CookingSnapshot.Settings;
import dev.fugu.companion.client.cooking.CookingSnapshot.Shop;
import dev.fugu.companion.client.cooking.CookingSnapshot.ShopItem;
import dev.fugu.companion.client.cooking.CookingSnapshot.StationEntry;
import dev.fugu.companion.client.cooking.CookingSnapshot.Studio;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Binary framing and zero-dependency JSON codec for {@code fugu:cooking_s2c} ({@code FGCS} v1)
 * and {@code fugu:cooking_c2s} ({@code FGCC} v1).
 *
 * <p>Frame: {@code [4B magic][4B version][4B utf8Len][utf8 JSON]} with strict length equality
 * (trailing bytes are rejected). Field names follow design §2.2 / §2.3 exactly.
 */
public final class CookingProtocolCodec {
    public static final String S2C_CHANNEL = "fugu:cooking_s2c";
    public static final String C2S_CHANNEL = "fugu:cooking_c2s";

    public static final int MAGIC_S2C = 0x46474353; // FGCS
    public static final int MAGIC_C2S = 0x46474343; // FGCC
    public static final int VERSION = 1;
    public static final int PROTOCOL_VERSION = VERSION;
    public static final int HEADER_BYTES = 12;

    public static final int MAX_S2C_BYTES = 131_072;
    public static final int MAX_C2S_BYTES = 28_672;
    public static final int MAX_PNG_CHUNK_RAW_BYTES = 16_384;
    public static final int MAX_PNG_TOTAL_BYTES = 65_536;
    public static final int MAX_REQUEST_VISUAL_KEYS = 16;

    /**
     * B-238 equipment wire contract version (design §6.1): emitted at the S2C snapshot root as
     * {@code equipmentContractVersion} and required verbatim ({@code == 2}) on utensil C2S
     * actions. Mirrors the server {@code CookingWireCodec}.
     */
    public static final int EQUIPMENT_CONTRACT_VERSION =
            EquipmentRejectReason.EQUIPMENT_CONTRACT_VERSION;

    public static final String EQUIPMENT_STABLE_KEY_PREFIX = "EQ:fugu-cooking:";

    /** Strict root-version guard: only exactly {@code 2} enables utensil purchase paths. */
    public static boolean isStrictEquipmentContractVersion(long version) {
        return EquipmentRejectReason.isStrictEquipmentContractVersion(version);
    }

    /** An equipment element is purchasable only with a non-blank durable quote id. */
    public static boolean hasUsableQuoteId(String quoteId) {
        return EquipmentRejectReason.hasUsableQuoteId(quoteId);
    }

    /** Both halves of the strict equipment guard (root version == 2 and element quote id). */
    public static boolean isUsableEquipmentQuote(int contractVersion, String quoteId) {
        return EquipmentRejectReason.isUsableEquipmentQuote(contractVersion, quoteId);
    }

    /** True when {@code stableKey} denotes one of the five cooking utensils. */
    public static boolean isEquipmentStableKey(String stableKey) {
        return CookingAction.isEquipmentStableKey(stableKey);
    }

    public static final String KIND_SNAPSHOT = "SNAPSHOT";
    public static final String KIND_VISUAL_DATA = "VISUAL_DATA";
    public static final String KIND_VISUAL_DELETE = "VISUAL_DELETE";

    private CookingProtocolCodec() {}

    /** Decoded S2C packet union. */
    public sealed interface S2cPacket
            permits CookingProtocolCodec.SnapshotPacket,
                    CookingProtocolCodec.VisualDataPacket,
                    CookingProtocolCodec.VisualDeletePacket {}

    public record SnapshotPacket(CookingSnapshot snapshot) implements S2cPacket {
        public SnapshotPacket {
            if (snapshot == null) {
                throw new IllegalArgumentException("snapshot must not be null");
            }
        }
    }

    public record VisualDataPacket(CookingVisualData visual) implements S2cPacket {
        public VisualDataPacket {
            if (visual == null) {
                throw new IllegalArgumentException("visual must not be null");
            }
        }
    }

    public record VisualDeletePacket(CookingVisualDelete deletion) implements S2cPacket {
        public VisualDeletePacket {
            if (deletion == null) {
                throw new IllegalArgumentException("deletion must not be null");
            }
        }
    }

    // ------------------------------------------------------------------ S2C

    public static byte[] encodeS2C(S2cPacket packet) {
        if (packet == null) {
            throw new IllegalArgumentException("packet must not be null");
        }
        if (packet instanceof SnapshotPacket sp) {
            return encodeSnapshotS2C(sp.snapshot());
        }
        if (packet instanceof VisualDataPacket vp) {
            return encodeVisualDataS2C(vp.visual());
        }
        if (packet instanceof VisualDeletePacket dp) {
            return encodeVisualDeleteS2C(dp.deletion());
        }
        throw new IllegalArgumentException("unknown S2C packet: " + packet);
    }

    public static byte[] encodeSnapshotS2C(CookingSnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        return frame(MAGIC_S2C, toJson(snapshot), MAX_S2C_BYTES, "cooking_s2c");
    }

    public static byte[] encodeVisualDataS2C(CookingVisualData visual) {
        if (visual == null) {
            throw new IllegalArgumentException("visual must not be null");
        }
        return frame(MAGIC_S2C, toVisualJson(visual), MAX_S2C_BYTES, "cooking_s2c");
    }

    public static byte[] encodeVisualDeleteS2C(CookingVisualDelete deletion) {
        if (deletion == null) {
            throw new IllegalArgumentException("deletion must not be null");
        }
        return frame(MAGIC_S2C, toDeleteJson(deletion), MAX_S2C_BYTES, "cooking_s2c");
    }

    public static S2cPacket decodeS2C(byte[] payload) {
        Map<?, ?> root = unframeObject(payload, MAGIC_S2C, MAX_S2C_BYTES, "cooking_s2c");
        String kind = asString(root.get("kind")).trim().toUpperCase(Locale.ROOT);
        return switch (kind) {
            case KIND_SNAPSHOT -> new SnapshotPacket(toSnapshot(root));
            case KIND_VISUAL_DATA -> new VisualDataPacket(toVisualData(root));
            case KIND_VISUAL_DELETE -> new VisualDeletePacket(toVisualDelete(root));
            default -> throw new IllegalArgumentException("unknown cooking_s2c kind: " + kind);
        };
    }

    public static CookingSnapshot decodeSnapshotS2C(byte[] payload) {
        S2cPacket packet = decodeS2C(payload);
        if (packet instanceof SnapshotPacket sp) {
            return sp.snapshot();
        }
        throw new IllegalArgumentException("expected SNAPSHOT packet, got: " + packet);
    }

    public static CookingVisualData decodeVisualDataS2C(byte[] payload) {
        S2cPacket packet = decodeS2C(payload);
        if (packet instanceof VisualDataPacket vp) {
            return vp.visual();
        }
        throw new IllegalArgumentException("expected VISUAL_DATA packet, got: " + packet);
    }

    public static CookingVisualDelete decodeVisualDeleteS2C(byte[] payload) {
        S2cPacket packet = decodeS2C(payload);
        if (packet instanceof VisualDeletePacket dp) {
            return dp.deletion();
        }
        throw new IllegalArgumentException("expected VISUAL_DELETE packet, got: " + packet);
    }

    // ------------------------------------------------------------------ C2S

    public static byte[] encodeActionC2S(CookingAction action) {
        if (action == null || !action.isValid()) {
            throw new IllegalArgumentException("invalid cooking_c2s action: " + action);
        }
        return frame(MAGIC_C2S, toJson(action), MAX_C2S_BYTES, "cooking_c2s");
    }

    /** Alias for {@link #encodeActionC2S(CookingAction)}. */
    public static byte[] encodeC2S(CookingAction action) {
        return encodeActionC2S(action);
    }

    public static CookingAction decodeActionC2S(byte[] payload) {
        Map<?, ?> root = unframeObject(payload, MAGIC_C2S, MAX_C2S_BYTES, "cooking_c2s");
        CookingAction action =
                new CookingAction(
                        asString(root.get("action")),
                        asLong(root.get("generation"), 0L),
                        asInt(root.get("protocolVersion"), 0),
                        asString(root.get("tab")),
                        asString(root.get("category")),
                        asInt(root.get("page"), 0),
                        asString(root.get("milestoneId")),
                        asString(root.get("selectedComboHash")),
                        asString(root.get("comboHash")),
                        asString(root.get("visualKey")),
                        asString(root.get("vessel")),
                        asBoolean(root.get("reroll"), false),
                        asBoolean(root.get("applyToHeldItem"), false),
                        asString(root.get("uploadId")),
                        asString(root.get("name")),
                        asInt(root.get("totalBytes"), 0),
                        asInt(root.get("totalChunks"), 0),
                        asInt(root.get("chunkIndex"), 0),
                        asString(root.get("dataBase64")),
                        asString(root.get("sku")),
                        asString(root.get("traderId")),
                        asStringList(root.get("visualKeys")),
                        asInt(root.get("contractVersion"), 0),
                        asString(root.get("itemKey")),
                        asString(root.get("quoteId")),
                        asString(root.get("orderOpId")),
                        asLong(root.get("expectedPriceMinor"), 0L),
                        asLong(root.get("catalogGeneration"), 0L),
                        asLong(root.get("viewEpoch"), 0L));
        if (!action.isValid()) {
            throw new IllegalArgumentException("invalid cooking_c2s action: " + action);
        }
        return action;
    }

    /** Alias for {@link #decodeActionC2S(byte[])}. */
    public static CookingAction decodeC2S(byte[] payload) {
        return decodeActionC2S(payload);
    }

    // ------------------------------------------------------------------ framing

    private static byte[] frame(int magic, String json, int maxBytes, String label) {
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        int total = HEADER_BYTES + utf8.length;
        if (total > maxBytes) {
            throw new IllegalArgumentException(label + " payload exceeds " + maxBytes + " bytes: " + total);
        }
        ByteBuffer buf = ByteBuffer.allocate(total);
        buf.putInt(magic);
        buf.putInt(VERSION);
        buf.putInt(utf8.length);
        buf.put(utf8);
        return buf.array();
    }

    private static Map<?, ?> unframeObject(byte[] payload, int expectedMagic, int maxBytes, String label) {
        if (payload == null || payload.length <= HEADER_BYTES || payload.length > maxBytes) {
            throw new IllegalArgumentException(
                    label + " payload length out of range: " + (payload == null ? -1 : payload.length));
        }
        ByteBuffer buf = ByteBuffer.wrap(payload);
        int magic = buf.getInt();
        if (magic != expectedMagic) {
            throw new IllegalArgumentException("unexpected " + label + " magic: 0x" + Integer.toHexString(magic));
        }
        int version = buf.getInt();
        if (version != VERSION) {
            throw new IllegalArgumentException("unsupported " + label + " version: " + version);
        }
        int utf8Len = buf.getInt();
        if (utf8Len < 0 || utf8Len != payload.length - HEADER_BYTES) {
            throw new IllegalArgumentException(
                    label + " utf8Len mismatch: declared=" + utf8Len + " actual=" + (payload.length - HEADER_BYTES));
        }
        String json = decodeUtf8Strict(payload, HEADER_BYTES, utf8Len);
        Object parsed = new JsonParser(json).parseRoot();
        if (!(parsed instanceof Map<?, ?> rawMap)) {
            throw new IllegalArgumentException(label + " root JSON must be an object");
        }
        return rawMap;
    }

    // ------------------------------------------------------------------ JSON writing: S2C

    private static String toJson(CookingSnapshot s) {
        StringBuilder sb = new StringBuilder(4096);
        sb.append('{');
        appendField(sb, "kind", KIND_SNAPSHOT, true);
        appendField(sb, "equipmentContractVersion", s.equipmentContractVersion(), false);
        appendField(sb, "open", s.open(), false);
        appendField(sb, "generation", s.generation(), false);
        appendField(sb, "tab", s.tab(), false);
        appendField(sb, "notice", s.notice(), false);
        appendField(sb, "noticeTone", s.noticeTone(), false);
        sb.append(",\"player\":");
        appendPlayer(sb, s.player());
        sb.append(",\"dailySpecial\":");
        appendDailySpecial(sb, s.dailySpecial());
        sb.append(",\"classicDex\":");
        appendClassicDex(sb, s.classicDex());
        sb.append(",\"chefJournal\":");
        appendChefJournal(sb, s.chefJournal());
        sb.append(",\"aiDex\":");
        appendAiDex(sb, s.aiDex());
        sb.append(",\"chefConsult\":");
        appendChefConsult(sb, s.chefConsult());
        sb.append(",\"studio\":");
        appendStudio(sb, s.studio());
        sb.append(",\"shop\":");
        appendShop(sb, s.shop());
        sb.append(",\"settings\":");
        appendSettings(sb, s.settings());
        sb.append(",\"guide\":");
        appendGuide(sb, s.guide());
        // Only "settings" is emitted (the stationsAndSettings alias used to duplicate the
        // whole object); decoders still accept the alias for backward compatibility.
        sb.append('}');
        return sb.toString();
    }

    private static void appendPlayer(StringBuilder sb, PlayerState p) {
        sb.append('{');
        appendField(sb, "rankLevel", p.rankLevel(), true);
        appendField(sb, "rankTitle", p.rankTitle(), false);
        appendField(sb, "xp", p.xp(), false);
        appendField(sb, "nextRankXp", p.nextRankXp(), false);
        appendField(sb, "balanceMinor", p.balanceMinor(), false);
        appendField(sb, "currencyScale", p.currencyScale(), false);
        appendField(sb, "minigameEnabled", p.minigameEnabled(), false);
        appendField(sb, "isOp", p.isOp(), false);
        appendField(sb, "foodTraderUnlocked", p.foodTraderUnlocked(), false);
        appendField(sb, "foodTraderGateEnabled", p.foodTraderGateEnabled(), false);
        appendField(sb, "activeTitle", p.activeTitle(), false);
        sb.append('}');
    }

    private static void appendDailySpecial(StringBuilder sb, DailySpecial d) {
        sb.append('{');
        appendField(sb, "dishId", d.dishId(), true);
        appendField(sb, "dishName", d.dishName(), false);
        appendField(sb, "station", d.station(), false);
        appendField(sb, "starsHint", d.starsHint(), false);
        appendField(sb, "completedToday", d.completedToday(), false);
        sb.append('}');
    }

    private static void appendClassicDex(StringBuilder sb, ClassicDex d) {
        sb.append('{');
        appendField(sb, "totalCount", d.totalCount(), true);
        appendField(sb, "discoveredCount", d.discoveredCount(), false);
        appendField(sb, "threeStarCount", d.threeStarCount(), false);
        appendField(sb, "categoryFilter", d.categoryFilter(), false);
        appendField(sb, "page", d.page(), false);
        appendField(sb, "totalPages", d.totalPages(), false);
        sb.append(",\"items\":[");
        for (int i = 0; i < d.items().size(); i++) {
            if (i > 0) sb.append(',');
            appendClassicItem(sb, d.items().get(i));
        }
        sb.append("]}");
    }

    private static void appendClassicItem(StringBuilder sb, ClassicItem e) {
        sb.append('{');
        appendField(sb, "dishId", e.dishId(), true);
        appendField(sb, "name", e.name(), false);
        appendField(sb, "category", e.category(), false);
        appendField(sb, "station", e.station(), false);
        appendField(sb, "stationName", e.stationName(), false);
        appendField(sb, "materialId", e.materialId(), false);
        appendField(sb, "modelId", e.modelId(), false);
        appendField(sb, "discovered", e.discovered(), false);
        appendField(sb, "bestStars", e.bestStars(), false);
        appendField(sb, "cookCount", e.cookCount(), false);
        appendStringArray(sb, "ingredients", e.ingredients(), false);
        appendField(sb, "buffsSummary", e.buffsSummary(), false);
        appendField(sb, "preferredFishHint", e.preferredFishHint(), false);
        appendStringArray(sb, "ingredientSources", e.ingredientSources(), false);
        sb.append('}');
    }

    private static void appendChefJournal(StringBuilder sb, ChefJournal j) {
        sb.append("{\"milestones\":[");
        for (int i = 0; i < j.milestones().size(); i++) {
            if (i > 0) sb.append(',');
            JournalMilestone m = j.milestones().get(i);
            sb.append('{');
            appendField(sb, "id", m.id(), true);
            appendField(sb, "axis", m.axis(), false);
            appendField(sb, "title", m.title(), false);
            appendField(sb, "description", m.description(), false);
            appendField(sb, "progress", m.progress(), false);
            appendField(sb, "target", m.target(), false);
            appendField(sb, "completed", m.completed(), false);
            appendField(sb, "claimed", m.claimed(), false);
            appendField(sb, "rewardLabel", m.rewardLabel(), false);
            appendField(sb, "titleReward", m.titleReward(), false);
            appendField(sb, "equipped", m.equipped(), false);
            sb.append('}');
        }
        sb.append("]}");
    }

    private static void appendAiDex(StringBuilder sb, AiDex d) {
        sb.append('{');
        appendField(sb, "page", d.page(), true);
        appendField(sb, "totalPages", d.totalPages(), false);
        appendField(sb, "totalCount", d.totalCount(), false);
        appendField(sb, "selectedComboHash", d.selectedComboHash(), false);
        sb.append(",\"items\":[");
        for (int i = 0; i < d.items().size(); i++) {
            if (i > 0) sb.append(',');
            appendAiItem(sb, d.items().get(i));
        }
        sb.append("]}");
    }

    private static void appendAiItem(StringBuilder sb, AiDexItem e) {
        sb.append('{');
        appendField(sb, "comboHash", e.comboHash(), true);
        appendField(sb, "dishName", e.dishName(), false);
        appendField(sb, "station", e.station(), false);
        appendField(sb, "stationName", e.stationName(), false);
        appendField(sb, "vessel", e.vessel(), false);
        appendField(sb, "synergy", e.synergy(), false);
        appendField(sb, "bizarre", e.bizarre(), false);
        appendField(sb, "comment", e.comment(), false);
        appendField(sb, "buffsSummary", e.buffsSummary(), false);
        appendStringArray(sb, "ingredients", e.ingredients(), false);
        appendField(sb, "discovererUuid", e.discovererUuid(), false);
        appendField(sb, "discovererName", e.discovererName(), false);
        appendField(sb, "timesCooked", e.timesCooked(), false);
        appendField(sb, "visualKey", e.visualKey(), false);
        appendField(sb, "canEditVisual", e.canEditVisual(), false);
        appendField(sb, "rerollUsed", e.rerollUsed(), false);
        appendField(sb, "canFreeReroll", e.canFreeReroll(), false);
        sb.append('}');
    }

    private static void appendChefConsult(StringBuilder sb, ChefConsult c) {
        sb.append('{');
        sb.append("\"inventoryIngredients\":[");
        for (int i = 0; i < c.inventoryIngredients().size(); i++) {
            if (i > 0) sb.append(',');
            ConsultIngredient g = c.inventoryIngredients().get(i);
            sb.append('{');
            appendField(sb, "token", g.token(), true);
            appendField(sb, "name", g.name(), false);
            appendField(sb, "count", g.count(), false);
            appendField(sb, "isFish", g.isFish(), false);
            sb.append('}');
        }
        sb.append(']');
        appendField(sb, "adviceText", c.adviceText(), false);
        appendField(sb, "suggestedDishName", c.suggestedDishName(), false);
        appendStringArray(sb, "suggestedIngredients", c.suggestedIngredients(), false);
        appendField(sb, "aiRemainingToday", c.aiRemainingToday(), false);
        appendField(sb, "aiCooldownSec", c.aiCooldownSec(), false);
        appendField(sb, "loading", c.loading(), false);
        sb.append('}');
    }

    private static void appendStudio(StringBuilder sb, Studio st) {
        sb.append('{');
        appendField(sb, "targetVisualKey", st.targetVisualKey(), true);
        appendField(sb, "targetComboHash", st.targetComboHash(), false);
        appendField(sb, "targetDishName", st.targetDishName(), false);
        appendField(sb, "targetKind", st.targetKind(), false);
        appendField(sb, "canEditTarget", st.canEditTarget(), false);
        appendField(sb, "vessel", st.vessel(), false);
        appendField(sb, "vesselColor", st.vesselColor(), false);
        appendField(sb, "vesselRimColor", st.vesselRimColor(), false);
        appendField(sb, "fillColor", st.fillColor(), false);
        appendField(sb, "aiVisualEnabled", st.aiVisualEnabled(), false);
        appendField(sb, "visualRemainingToday", st.visualRemainingToday(), false);
        appendField(sb, "visualDailyLimit", st.visualDailyLimit(), false);
        appendField(sb, "visualCooldownSec", st.visualCooldownSec(), false);
        appendField(sb, "freeRerollAvailable", st.freeRerollAvailable(), false);
        appendField(sb, "generationInFlight", st.generationInFlight(), false);
        sb.append(",\"myCustomArts\":[");
        for (int i = 0; i < st.myCustomArts().size(); i++) {
            if (i > 0) sb.append(',');
            CustomArt a = st.myCustomArts().get(i);
            sb.append('{');
            appendField(sb, "visualKey", a.visualKey(), true);
            appendField(sb, "name", a.name(), false);
            appendField(sb, "width", a.width(), false);
            appendField(sb, "height", a.height(), false);
            appendField(sb, "vessel", a.vessel(), false);
            appendField(sb, "hasVoxel", a.hasVoxel(), false);
            appendField(sb, "revision", a.revision(), false);
            appendField(sb, "createdAtMs", a.createdAtMs(), false);
            sb.append('}');
        }
        sb.append(']');
        appendField(sb, "maxCustomArts", st.maxCustomArts(), false);
        sb.append('}');
    }

    private static void appendShop(StringBuilder sb, Shop sh) {
        sb.append('{');
        appendField(sb, "foodTraderUnlocked", sh.foodTraderUnlocked(), true);
        appendField(sb, "foodTraderHint", sh.foodTraderHint(), false);
        sb.append(",\"items\":[");
        for (int i = 0; i < sh.items().size(); i++) {
            if (i > 0) sb.append(',');
            ShopItem e = sh.items().get(i);
            sb.append('{');
            appendField(sb, "sku", e.sku(), true);
            appendField(sb, "kind", e.kind(), false);
            appendField(sb, "name", e.name(), false);
            appendField(sb, "description", e.description(), false);
            appendField(sb, "priceCoins", e.priceCoins(), false);
            appendField(sb, "priceMinor", e.priceMinor(), false);
            appendField(sb, "materialId", e.materialId(), false);
            appendField(sb, "modelId", e.modelId(), false);
            appendField(sb, "lockedByTrader", e.lockedByTrader(), false);
            appendField(sb, "ownedPlacedCount", e.ownedPlacedCount(), false);
            appendField(sb, "maxPlacedCount", e.maxPlacedCount(), false);
            appendField(sb, "equipment", e.equipment(), false);
            appendField(sb, "itemKey", e.itemKey(), false);
            appendField(sb, "unlocked", e.unlocked(), false);
            appendField(sb, "quoteId", e.quoteId(), false);
            appendField(sb, "expectedPriceMinor", e.expectedPriceMinor(), false);
            appendField(sb, "catalogGeneration", e.catalogGeneration(), false);
            appendField(sb, "providerRegEpoch", e.providerRegEpoch(), false);
            appendField(sb, "viewEpoch", e.viewEpoch(), false);
            appendField(sb, "traderLocationHint", e.traderLocationHint(), false);
            appendField(sb, "lockedReason", e.lockedReason(), false);
            sb.append('}');
        }
        sb.append("],\"dailyRequest\":");
        appendDailyRequest(sb, sh.dailyRequest());
        sb.append('}');
    }

    private static void appendDailyRequest(StringBuilder sb, DailyRequest d) {
        DailyRequest safe = d == null ? DailyRequest.EMPTY : d;
        sb.append('{');
        appendField(sb, "dayKey", safe.dayKey(), true);
        appendField(sb, "ingredientId", safe.ingredientId(), false);
        appendField(sb, "ingredientName", safe.ingredientName(), false);
        appendField(sb, "requiredCount", safe.requiredCount(), false);
        appendField(sb, "heldCount", safe.heldCount(), false);
        appendField(sb, "completed", safe.completed(), false);
        appendField(sb, "rewardCoins", safe.rewardCoins(), false);
        appendField(sb, "rewardSeedCount", safe.rewardSeedCount(), false);
        appendField(sb, "sourceText", safe.sourceText(), false);
        appendField(sb, "modelId", safe.modelId(), false);
        appendField(sb, "statusText", safe.statusText(), false);
        sb.append('}');
    }

    private static void appendGuide(StringBuilder sb, Guide guide) {
        Guide safe = guide == null ? Guide.EMPTY : guide;
        sb.append('{');
        appendField(sb, "count", safe.count(), true);
        sb.append(",\"entries\":[");
        for (int i = 0; i < safe.entries().size(); i++) {
            if (i > 0) sb.append(',');
            GuideEntry e = safe.entries().get(i);
            sb.append('{');
            appendField(sb, "kind", e.kind(), true);
            appendField(sb, "id", e.id(), false);
            appendField(sb, "name", e.name(), false);
            appendField(sb, "sourceText", e.sourceText(), false);
            appendField(sb, "modelId", e.modelId(), false);
            appendField(sb, "materialId", e.materialId(), false);
            sb.append('}');
        }
        sb.append("]}");
    }

    private static void appendSettings(StringBuilder sb, Settings s) {
        sb.append('{');
        appendField(sb, "minigameEnabled", s.minigameEnabled(), true);
        appendField(sb, "maxFeasts", s.maxFeasts(), false);
        sb.append(",\"feasts\":[");
        for (int i = 0; i < s.feasts().size(); i++) {
            if (i > 0) sb.append(',');
            FeastEntry f = s.feasts().get(i);
            sb.append('{');
            appendField(sb, "id", f.id(), true);
            appendField(sb, "dishName", f.dishName(), false);
            appendField(sb, "stars", f.stars(), false);
            appendField(sb, "servingsLeft", f.servingsLeft(), false);
            appendField(sb, "maxServings", f.maxServings(), false);
            appendField(sb, "world", f.world(), false);
            appendField(sb, "x", f.x(), false);
            appendField(sb, "y", f.y(), false);
            appendField(sb, "z", f.z(), false);
            appendField(sb, "visualKey", f.visualKey(), false);
            sb.append('}');
        }
        sb.append(']');
        appendField(sb, "maxStationsPerType", s.maxStationsPerType(), false);
        sb.append(",\"stations\":[");
        for (int i = 0; i < s.stations().size(); i++) {
            if (i > 0) sb.append(',');
            StationEntry st = s.stations().get(i);
            sb.append('{');
            appendField(sb, "id", st.id(), true);
            appendField(sb, "type", st.type(), false);
            appendField(sb, "typeName", st.typeName(), false);
            appendField(sb, "world", st.world(), false);
            appendField(sb, "x", st.x(), false);
            appendField(sb, "y", st.y(), false);
            appendField(sb, "z", st.z(), false);
            appendField(sb, "busy", st.busy(), false);
            appendField(sb, "statusText", st.statusText(), false);
            sb.append('}');
        }
        sb.append("]}");
    }

    private static String toVisualJson(CookingVisualData v) {
        StringBuilder sb = new StringBuilder(1024);
        sb.append('{');
        appendField(sb, "kind", KIND_VISUAL_DATA, true);
        appendField(sb, "visualKey", v.visualKey(), false);
        appendField(sb, "revision", v.revision(), false);
        appendField(sb, "source", v.source(), false);
        appendField(sb, "ownerUuid", v.ownerUuid(), false);
        appendField(sb, "dishName", v.dishName(), false);
        appendField(sb, "pngBase64", v.pngBase64(), false);
        appendField(sb, "pngWidth", v.pngWidth(), false);
        appendField(sb, "pngHeight", v.pngHeight(), false);
        appendField(sb, "vessel", v.vessel(), false);
        appendField(sb, "vesselColor", v.vesselColor(), false);
        appendField(sb, "vesselRimColor", v.vesselRimColor(), false);
        appendField(sb, "fillColor", v.fillColor(), false);
        appendField(sb, "voxelJson", v.voxelJson(), false);
        sb.append('}');
        return sb.toString();
    }

    private static String toDeleteJson(CookingVisualDelete d) {
        StringBuilder sb = new StringBuilder(256);
        sb.append('{');
        appendField(sb, "kind", KIND_VISUAL_DELETE, true);
        appendField(sb, "visualKey", d.visualKey(), false);
        appendField(sb, "revision", d.revision(), false);
        appendField(sb, "reason", d.reason(), false);
        sb.append('}');
        return sb.toString();
    }

    // ------------------------------------------------------------------ JSON writing: C2S

    private static String toJson(CookingAction a) {
        StringBuilder sb = new StringBuilder(512);
        sb.append('{');
        appendField(sb, "action", a.action(), true);
        boolean first = false;
        switch (a.action()) {
            case CookingAction.HELLO -> {
                appendField(sb, "protocolVersion", a.protocolVersion(), first);
            }
            case CookingAction.OPEN -> {
                if (!a.tab().isEmpty()) appendField(sb, "tab", a.tab(), false);
                appendField(sb, "generation", a.generation(), false);
            }
            case CookingAction.SELECT_TAB -> {
                appendField(sb, "tab", a.tab(), first);
                appendField(sb, "generation", a.generation(), false);
            }
            case CookingAction.CLASSIC_FILTER -> {
                appendField(sb, "category", a.category(), first);
                appendField(sb, "page", a.page(), false);
                appendField(sb, "generation", a.generation(), false);
            }
            case CookingAction.CLAIM_JOURNAL -> {
                appendField(sb, "milestoneId", a.milestoneId(), first);
                appendField(sb, "generation", a.generation(), false);
            }
            case CookingAction.AI_DEX_PAGE -> {
                appendField(sb, "page", a.page(), first);
                if (!a.selectedComboHash().isEmpty()) {
                    appendField(sb, "selectedComboHash", a.selectedComboHash(), false);
                }
                appendField(sb, "generation", a.generation(), false);
            }
            case CookingAction.STUDIO_SELECT -> {
                if (!a.comboHash().isEmpty()) appendField(sb, "comboHash", a.comboHash(), false);
                if (!a.visualKey().isEmpty()) appendField(sb, "visualKey", a.visualKey(), false);
                appendField(sb, "generation", a.generation(), false);
            }
            case CookingAction.STUDIO_GENERATE_AI -> {
                appendField(sb, "comboHash", a.comboHash(), first);
                if (!a.vessel().isEmpty()) appendField(sb, "vessel", a.vessel(), false);
                appendField(sb, "reroll", a.reroll(), false);
                appendField(sb, "generation", a.generation(), false);
            }
            case CookingAction.STUDIO_SET_VESSEL -> {
                appendField(sb, "visualKey", a.visualKey(), first);
                appendField(sb, "vessel", a.vessel(), false);
                appendField(sb, "generation", a.generation(), false);
            }
            case CookingAction.STUDIO_APPLY_CUSTOM -> {
                appendField(sb, "visualKey", a.visualKey(), first);
                if (!a.comboHash().isEmpty()) appendField(sb, "comboHash", a.comboHash(), false);
                appendField(sb, "applyToHeldItem", a.applyToHeldItem(), false);
                appendField(sb, "generation", a.generation(), false);
            }
            case CookingAction.STUDIO_VOXELIZE_PNG -> {
                appendField(sb, "visualKey", a.visualKey(), first);
                if (!a.vessel().isEmpty()) appendField(sb, "vessel", a.vessel(), false);
                appendField(sb, "generation", a.generation(), false);
            }
            case CookingAction.STUDIO_DELETE_ART -> {
                appendField(sb, "visualKey", a.visualKey(), first);
                appendField(sb, "generation", a.generation(), false);
            }
            case CookingAction.UPLOAD_PNG_BEGIN -> {
                appendField(sb, "uploadId", a.uploadId(), first);
                appendField(sb, "name", a.name(), false);
                appendField(sb, "totalBytes", a.totalBytes(), false);
                appendField(sb, "totalChunks", a.totalChunks(), false);
                if (!a.vessel().isEmpty()) appendField(sb, "vessel", a.vessel(), false);
                appendField(sb, "applyToHeldItem", a.applyToHeldItem(), false);
                if (!a.comboHash().isEmpty()) appendField(sb, "comboHash", a.comboHash(), false);
            }
            case CookingAction.UPLOAD_PNG_CHUNK -> {
                appendField(sb, "uploadId", a.uploadId(), first);
                appendField(sb, "chunkIndex", a.chunkIndex(), false);
                appendField(sb, "dataBase64", a.dataBase64(), false);
            }
            case CookingAction.UPLOAD_PNG_COMMIT -> appendField(sb, "uploadId", a.uploadId(), first);
            case CookingAction.SHOP_BUY -> {
                appendField(sb, "sku", a.sku(), first);
                appendField(sb, "generation", a.generation(), false);
                // B-238 utensil equipment binding (server reads these keys on SHOP_BUY).
                if (a.contractVersion() != 0 || !a.quoteId().isEmpty()) {
                    appendField(sb, "contractVersion", a.contractVersion(), false);
                    appendField(sb, "itemKey", a.itemKey(), false);
                    appendField(sb, "quoteId", a.quoteId(), false);
                    appendField(sb, "orderOpId", a.orderOpId(), false);
                    appendField(sb, "expectedPriceMinor", a.expectedPriceMinor(), false);
                    appendField(sb, "catalogGeneration", a.catalogGeneration(), false);
                    appendField(sb, "viewEpoch", a.viewEpoch(), false);
                }
            }
            case CookingAction.OPEN_TRADER_SHOP -> {
                appendField(sb, "traderId", a.traderId().isEmpty() ? "food" : a.traderId(), first);
                appendField(sb, "generation", a.generation(), false);
            }
            case CookingAction.REQUEST_VISUAL -> appendStringArray(sb, "visualKeys", a.visualKeys(), first);
            default -> appendField(sb, "generation", a.generation(), first);
        }
        sb.append('}');
        return sb.toString();
    }

    // ------------------------------------------------------------------ JSON reading: S2C

    private static CookingSnapshot toSnapshot(Map<?, ?> root) {
        PlayerState player = root.get("player") instanceof Map<?, ?> m ? toPlayer(m) : PlayerState.EMPTY;
        DailySpecial daily = root.get("dailySpecial") instanceof Map<?, ?> m ? toDaily(m) : DailySpecial.EMPTY;
        ClassicDex classic = root.get("classicDex") instanceof Map<?, ?> m ? toClassicDex(m) : ClassicDex.EMPTY;
        ChefJournal journal = root.get("chefJournal") instanceof Map<?, ?> m ? toJournal(m) : ChefJournal.EMPTY;
        AiDex aiDex = root.get("aiDex") instanceof Map<?, ?> m ? toAiDex(m) : AiDex.EMPTY;
        ChefConsult consult = root.get("chefConsult") instanceof Map<?, ?> m ? toConsult(m) : ChefConsult.EMPTY;
        Studio studio = root.get("studio") instanceof Map<?, ?> m ? toStudio(m) : Studio.EMPTY;
        Shop shop = root.get("shop") instanceof Map<?, ?> m ? toShop(m) : Shop.EMPTY;
        Object settingsRaw = root.get("settings") != null ? root.get("settings") : root.get("stationsAndSettings");
        Settings settings = settingsRaw instanceof Map<?, ?> m ? toSettings(m) : Settings.EMPTY;
        Guide guide = toGuide(root);
        return new CookingSnapshot(
                asBoolean(root.get("open"), false),
                asLong(root.get("generation"), 0L),
                asString(root.get("tab")),
                asString(root.get("notice")),
                asString(root.get("noticeTone")),
                player,
                daily,
                classic,
                journal,
                aiDex,
                consult,
                studio,
                shop,
                settings,
                asInt(root.get("equipmentContractVersion"), 0),
                guide);
    }

    private static PlayerState toPlayer(Map<?, ?> m) {
        return new PlayerState(
                asInt(m.get("rankLevel"), 1),
                asString(m.get("rankTitle")),
                asLong(m.get("xp"), 0L),
                asLong(m.get("nextRankXp"), 0L),
                asLong(m.get("balanceMinor"), 0L),
                asInt(m.get("currencyScale"), 2),
                asBoolean(m.get("minigameEnabled"), true),
                asBoolean(m.get("isOp"), false),
                asBoolean(m.get("foodTraderUnlocked"), false),
                asBoolean(m.get("foodTraderGateEnabled"), false),
                asString(m.get("activeTitle")));
    }

    private static DailySpecial toDaily(Map<?, ?> m) {
        return new DailySpecial(
                asString(m.get("dishId")),
                asString(m.get("dishName")),
                asString(m.get("station")),
                asInt(m.get("starsHint"), 0),
                asBoolean(m.get("completedToday"), false));
    }

    private static ClassicDex toClassicDex(Map<?, ?> m) {
        return new ClassicDex(
                asInt(m.get("totalCount"), 40),
                asInt(m.get("discoveredCount"), 0),
                asInt(m.get("threeStarCount"), 0),
                asString(m.get("categoryFilter")),
                asInt(m.get("page"), 0),
                asInt(m.get("totalPages"), 0),
                decodeList(m.get("items"), CookingProtocolCodec::toClassicItem));
    }

    private static ClassicItem toClassicItem(Map<?, ?> m) {
        return new ClassicItem(
                asString(m.get("dishId")),
                asString(m.get("name")),
                asString(m.get("category")),
                asString(m.get("station")),
                asString(m.get("stationName")),
                asString(m.get("materialId")),
                asString(m.get("modelId")),
                asBoolean(m.get("discovered"), false),
                asInt(m.get("bestStars"), 0),
                asInt(m.get("cookCount"), 0),
                asStringList(m.get("ingredients")),
                asString(m.get("buffsSummary")),
                asString(m.get("preferredFishHint")),
                // Preserving positions keeps index alignment with ingredients even
                // when an entry is blank/non-string; a missing field yields empty.
                asAlignedStringList(m.get("ingredientSources")));
    }

    private static ChefJournal toJournal(Map<?, ?> m) {
        return new ChefJournal(decodeList(m.get("milestones"), CookingProtocolCodec::toJournalMilestone));
    }

    private static JournalMilestone toJournalMilestone(Map<?, ?> m) {
        return new JournalMilestone(
                asString(m.get("id")),
                asString(m.get("axis")),
                asString(m.get("title")),
                asString(m.get("description")),
                asInt(m.get("progress"), 0),
                asInt(m.get("target"), 0),
                asBoolean(m.get("completed"), false),
                asBoolean(m.get("claimed"), false),
                asString(m.get("rewardLabel")),
                asString(m.get("titleReward")),
                asBoolean(m.get("equipped"), false));
    }

    private static AiDex toAiDex(Map<?, ?> m) {
        return new AiDex(
                asInt(m.get("page"), 0),
                asInt(m.get("totalPages"), 0),
                asInt(m.get("totalCount"), 0),
                asString(m.get("selectedComboHash")),
                decodeList(m.get("items"), CookingProtocolCodec::toAiItem));
    }

    private static AiDexItem toAiItem(Map<?, ?> m) {
        return new AiDexItem(
                asString(m.get("comboHash")),
                asString(m.get("dishName")),
                asString(m.get("station")),
                asString(m.get("stationName")),
                asString(m.get("vessel")),
                asInt(m.get("synergy"), 0),
                asBoolean(m.get("bizarre"), false),
                asString(m.get("comment")),
                asString(m.get("buffsSummary")),
                asStringList(m.get("ingredients")),
                asString(m.get("discovererUuid")),
                asString(m.get("discovererName")),
                asInt(m.get("timesCooked"), 0),
                asString(m.get("visualKey")),
                asBoolean(m.get("canEditVisual"), false),
                asBoolean(m.get("rerollUsed"), false),
                asBoolean(m.get("canFreeReroll"), false));
    }

    private static ChefConsult toConsult(Map<?, ?> m) {
        return new ChefConsult(
                decodeList(m.get("inventoryIngredients"), CookingProtocolCodec::toConsultIngredient),
                asString(m.get("adviceText")),
                asString(m.get("suggestedDishName")),
                asStringList(m.get("suggestedIngredients")),
                asInt(m.get("aiRemainingToday"), 0),
                asInt(m.get("aiCooldownSec"), 0),
                asBoolean(m.get("loading"), false));
    }

    private static ConsultIngredient toConsultIngredient(Map<?, ?> m) {
        return new ConsultIngredient(
                asString(m.get("token")), asString(m.get("name")), asInt(m.get("count"), 0), asBoolean(m.get("isFish"), false));
    }

    private static Studio toStudio(Map<?, ?> m) {
        return new Studio(
                asString(m.get("targetVisualKey")),
                asString(m.get("targetComboHash")),
                asString(m.get("targetDishName")),
                asString(m.get("targetKind")),
                asBoolean(m.get("canEditTarget"), false),
                asString(m.get("vessel")),
                asString(m.get("vesselColor")),
                asString(m.get("vesselRimColor")),
                asString(m.get("fillColor")),
                asBoolean(m.get("aiVisualEnabled"), true),
                asInt(m.get("visualRemainingToday"), 0),
                asInt(m.get("visualDailyLimit"), 10),
                asInt(m.get("visualCooldownSec"), 0),
                asBoolean(m.get("freeRerollAvailable"), false),
                asBoolean(m.get("generationInFlight"), false),
                decodeList(m.get("myCustomArts"), CookingProtocolCodec::toCustomArt),
                asInt(m.get("maxCustomArts"), 30));
    }

    private static CustomArt toCustomArt(Map<?, ?> m) {
        return new CustomArt(
                asString(m.get("visualKey")),
                asString(m.get("name")),
                asInt(m.get("width"), 0),
                asInt(m.get("height"), 0),
                asString(m.get("vessel")),
                asBoolean(m.get("hasVoxel"), false),
                asInt(m.get("revision"), 0),
                asLong(m.get("createdAtMs"), 0L));
    }

    private static Shop toShop(Map<?, ?> m) {
        DailyRequest daily =
                m.get("dailyRequest") instanceof Map<?, ?> dm ? toDailyRequest(dm) : DailyRequest.EMPTY;
        return new Shop(
                asBoolean(m.get("foodTraderUnlocked"), false),
                asString(m.get("foodTraderHint")),
                decodeList(m.get("items"), CookingProtocolCodec::toShopItem),
                daily);
    }

    private static DailyRequest toDailyRequest(Map<?, ?> m) {
        return new DailyRequest(
                asString(m.get("dayKey")),
                asString(m.get("ingredientId")),
                asString(m.get("ingredientName")),
                asInt(m.get("requiredCount"), 0),
                asInt(m.get("heldCount"), 0),
                asBoolean(m.get("completed"), false),
                asLong(m.get("rewardCoins"), 0L),
                asInt(m.get("rewardSeedCount"), 0),
                asString(m.get("sourceText")),
                asString(m.get("modelId")),
                asString(m.get("statusText")));
    }

    private static Guide toGuide(Map<?, ?> root) {
        if (root.get("guide") instanceof Map<?, ?> m) {
            List<GuideEntry> entries = decodeList(m.get("entries"), CookingProtocolCodec::toGuideEntry);
            int count = asInt(m.get("count"), entries.size());
            return new Guide(entries, count);
        }
        // Fallback: some server builds nest the guide under shop.guideEntries.
        if (root.get("shop") instanceof Map<?, ?> shopMap
                && shopMap.get("guideEntries") instanceof List<?> raw) {
            List<GuideEntry> entries = decodeList(raw, CookingProtocolCodec::toGuideEntry);
            return new Guide(entries, entries.size());
        }
        if (root.get("shop") instanceof Map<?, ?> shopMap
                && shopMap.get("guide") instanceof Map<?, ?> gm) {
            List<GuideEntry> entries = decodeList(gm.get("entries"), CookingProtocolCodec::toGuideEntry);
            return new Guide(entries, asInt(gm.get("count"), entries.size()));
        }
        return Guide.EMPTY;
    }

    private static GuideEntry toGuideEntry(Map<?, ?> m) {
        return new GuideEntry(
                asString(m.get("kind")),
                asString(m.get("id")),
                asString(m.get("name")),
                asString(m.get("sourceText")),
                asString(m.get("modelId")),
                asString(m.get("materialId")));
    }

    private static ShopItem toShopItem(Map<?, ?> m) {
        return new ShopItem(
                asString(m.get("sku")),
                asString(m.get("kind")),
                asString(m.get("name")),
                asString(m.get("description")),
                asLong(m.get("priceCoins"), 0L),
                asLong(m.get("priceMinor"), 0L),
                asString(m.get("materialId")),
                asString(m.get("modelId")),
                asBoolean(m.get("lockedByTrader"), false),
                asInt(m.get("ownedPlacedCount"), 0),
                asInt(m.get("maxPlacedCount"), 0),
                asBoolean(m.get("equipment"), false),
                asString(m.get("itemKey")),
                asBoolean(m.get("unlocked"), true),
                asString(m.get("quoteId")),
                asLong(m.get("expectedPriceMinor"), 0L),
                asLong(m.get("catalogGeneration"), 0L),
                asLong(m.get("providerRegEpoch"), 0L),
                asLong(m.get("viewEpoch"), 0L),
                asString(m.get("traderLocationHint")),
                asString(m.get("lockedReason")));
    }

    private static Settings toSettings(Map<?, ?> m) {
        return new Settings(
                asBoolean(m.get("minigameEnabled"), true),
                asInt(m.get("maxFeasts"), 0),
                decodeList(m.get("feasts"), CookingProtocolCodec::toFeast),
                asInt(m.get("maxStationsPerType"), 0),
                decodeList(m.get("stations"), CookingProtocolCodec::toStation));
    }

    private static FeastEntry toFeast(Map<?, ?> m) {
        return new FeastEntry(
                asString(m.get("id")),
                asString(m.get("dishName")),
                asInt(m.get("stars"), 0),
                asInt(m.get("servingsLeft"), 0),
                asInt(m.get("maxServings"), 0),
                asString(m.get("world")),
                asInt(m.get("x"), 0),
                asInt(m.get("y"), 0),
                asInt(m.get("z"), 0),
                asString(m.get("visualKey")));
    }

    private static StationEntry toStation(Map<?, ?> m) {
        return new StationEntry(
                asString(m.get("id")),
                asString(m.get("type")),
                asString(m.get("typeName")),
                asString(m.get("world")),
                asInt(m.get("x"), 0),
                asInt(m.get("y"), 0),
                asInt(m.get("z"), 0),
                asBoolean(m.get("busy"), false),
                asString(m.get("statusText")));
    }

    private static CookingVisualData toVisualData(Map<?, ?> m) {
        return new CookingVisualData(
                asString(m.get("visualKey")),
                asInt(m.get("revision"), 0),
                asString(m.get("source")),
                asString(m.get("ownerUuid")),
                asString(m.get("dishName")),
                asString(m.get("pngBase64")),
                asInt(m.get("pngWidth"), 0),
                asInt(m.get("pngHeight"), 0),
                asString(m.get("vessel")),
                asString(m.get("vesselColor")),
                asString(m.get("vesselRimColor")),
                asString(m.get("fillColor")),
                asString(m.get("voxelJson")));
    }

    private static CookingVisualDelete toVisualDelete(Map<?, ?> m) {
        return new CookingVisualDelete(
                asString(m.get("visualKey")), asInt(m.get("revision"), 0), asString(m.get("reason")));
    }

    @FunctionalInterface
    private interface MapMapper<T> {
        T map(Map<?, ?> map);
    }

    private static <T> List<T> decodeList(Object rawList, MapMapper<T> mapper) {
        if (!(rawList instanceof List<?> list) || list.isEmpty()) {
            return List.of();
        }
        List<T> out = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof Map<?, ?> m) {
                out.add(mapper.map(m));
            }
        }
        return out;
    }

    private static List<String> asStringList(Object raw) {
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof String s) {
                out.add(s);
            }
        }
        return out;
    }

    /** Like {@link #asStringList} but keeps positions (non-strings become "") for paired lists. */
    private static List<String> asAlignedStringList(Object raw) {
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>(list.size());
        for (Object item : list) {
            out.add(item instanceof String s ? s : "");
        }
        return out;
    }

    // ------------------------------------------------------------------ JSON primitives

    private static void appendField(StringBuilder sb, String key, String value, boolean first) {
        appendKey(sb, key, first);
        appendJsonString(sb, value);
    }

    private static void appendField(StringBuilder sb, String key, int value, boolean first) {
        appendKey(sb, key, first);
        sb.append(value);
    }

    private static void appendField(StringBuilder sb, String key, long value, boolean first) {
        appendKey(sb, key, first);
        sb.append(value);
    }

    private static void appendField(StringBuilder sb, String key, boolean value, boolean first) {
        appendKey(sb, key, first);
        sb.append(value);
    }

    private static void appendStringArray(StringBuilder sb, String key, List<String> values, boolean first) {
        appendKey(sb, key, first);
        sb.append('[');
        List<String> safe = values == null ? List.of() : values;
        for (int i = 0; i < safe.size(); i++) {
            if (i > 0) sb.append(',');
            appendJsonString(sb, safe.get(i));
        }
        sb.append(']');
    }

    private static void appendKey(StringBuilder sb, String key, boolean first) {
        if (!first) sb.append(',');
        appendJsonString(sb, key);
        sb.append(':');
    }

    private static void appendJsonString(StringBuilder sb, String value) {
        String s = value == null ? "" : value;
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    private static String decodeUtf8Strict(byte[] bytes, int offset, int length) {
        try {
            CharBuffer decoded =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes, offset, length));
            return decoded.toString();
        } catch (CharacterCodingException ex) {
            throw new IllegalArgumentException("invalid UTF-8 payload", ex);
        }
    }

    private static String asString(Object value) {
        return value instanceof String s ? s : "";
    }

    private static int asInt(Object value, int fallback) {
        if (value == null) {
            return fallback;
        }
        if (value instanceof Long l) {
            if (l < Integer.MIN_VALUE || l > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("integer out of range: " + l);
            }
            return l.intValue();
        }
        if (value instanceof Integer i) {
            return i;
        }
        if (value instanceof Double d) {
            if (!Double.isFinite(d) || d != Math.rint(d) || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("expected integer, got: " + d);
            }
            return (int) d.doubleValue();
        }
        throw new IllegalArgumentException("expected integer, got: " + value);
    }

    private static long asLong(Object value, long fallback) {
        if (value == null) {
            return fallback;
        }
        if (value instanceof Long l) {
            return l;
        }
        if (value instanceof Integer i) {
            return i.longValue();
        }
        if (value instanceof Double d && Double.isFinite(d) && d == Math.rint(d)) {
            return (long) d.doubleValue();
        }
        throw new IllegalArgumentException("expected integer long, got: " + value);
    }

    private static boolean asBoolean(Object value, boolean fallback) {
        return value instanceof Boolean b ? b : fallback;
    }

    private static final class JsonParser {
        private static final int MAX_DEPTH = 32;
        private final String src;
        private int pos;

        JsonParser(String src) {
            this.src = src;
        }

        Object parseRoot() {
            skipWhitespace();
            Object val = parseValue(0);
            skipWhitespace();
            if (pos != src.length()) {
                throw new IllegalArgumentException("unexpected trailing JSON content at " + pos);
            }
            return val;
        }

        private Object parseValue(int depth) {
            if (depth > MAX_DEPTH) {
                throw new IllegalArgumentException("JSON nesting depth exceeds " + MAX_DEPTH);
            }
            skipWhitespace();
            if (pos >= src.length()) {
                throw new IllegalArgumentException("unexpected end of JSON");
            }
            char c = src.charAt(pos);
            return switch (c) {
                case '{' -> parseObject(depth + 1);
                case '[' -> parseArray(depth + 1);
                case '"' -> parseString();
                case 't' -> parseLiteral("true", Boolean.TRUE);
                case 'f' -> parseLiteral("false", Boolean.FALSE);
                case 'n' -> parseLiteral("null", null);
                default -> {
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        yield parseNumber();
                    }
                    throw new IllegalArgumentException("unexpected JSON char '" + c + "' at " + pos);
                }
            };
        }

        private Map<String, Object> parseObject(int depth) {
            pos++;
            Map<String, Object> map = new LinkedHashMap<>();
            skipWhitespace();
            if (peek('}')) {
                pos++;
                return map;
            }
            while (true) {
                skipWhitespace();
                if (!peek('"')) {
                    throw new IllegalArgumentException("expected string key at " + pos);
                }
                String key = parseString();
                skipWhitespace();
                expect(':');
                Object value = parseValue(depth);
                map.put(key, value);
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                if (peek('}')) {
                    pos++;
                    return map;
                }
                throw new IllegalArgumentException("expected ',' or '}' at " + pos);
            }
        }

        private List<Object> parseArray(int depth) {
            pos++;
            List<Object> list = new ArrayList<>();
            skipWhitespace();
            if (peek(']')) {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue(depth));
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                if (peek(']')) {
                    pos++;
                    return list;
                }
                throw new IllegalArgumentException("expected ',' or ']' at " + pos);
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (pos < src.length()) {
                char c = src.charAt(pos++);
                if (c == '"') {
                    return out.toString();
                }
                if (c == '\\') {
                    if (pos >= src.length()) {
                        throw new IllegalArgumentException("unterminated escape sequence");
                    }
                    char esc = src.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> out.append(esc);
                        case 'b' -> out.append('\b');
                        case 'f' -> out.append('\f');
                        case 'n' -> out.append('\n');
                        case 'r' -> out.append('\r');
                        case 't' -> out.append('\t');
                        case 'u' -> {
                            if (pos + 4 > src.length()) {
                                throw new IllegalArgumentException("incomplete \\u escape at " + pos);
                            }
                            String hex = src.substring(pos, pos + 4);
                            pos += 4;
                            for (int h = 0; h < 4; h++) {
                                char hc = hex.charAt(h);
                                boolean isHex =
                                        (hc >= '0' && hc <= '9')
                                                || (hc >= 'a' && hc <= 'f')
                                                || (hc >= 'A' && hc <= 'F');
                                if (!isHex) {
                                    throw new IllegalArgumentException("invalid \\u escape: " + hex);
                                }
                            }
                            out.append((char) Integer.parseInt(hex, 16));
                        }
                        default -> throw new IllegalArgumentException("invalid JSON escape: \\" + esc);
                    }
                } else if (c < 0x20) {
                    throw new IllegalArgumentException("unescaped control character in JSON string");
                } else {
                    out.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated JSON string");
        }

        private Number parseNumber() {
            int start = pos;
            if (peek('-')) pos++;
            if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                throw new IllegalArgumentException("invalid number at " + start);
            }
            if (src.charAt(pos) == '0') {
                pos++;
            } else {
                while (pos < src.length() && isDigit(src.charAt(pos))) pos++;
            }
            boolean isFloat = false;
            if (peek('.')) {
                isFloat = true;
                pos++;
                if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                    throw new IllegalArgumentException("invalid fraction at " + pos);
                }
                while (pos < src.length() && isDigit(src.charAt(pos))) pos++;
            }
            if (peek('e') || peek('E')) {
                isFloat = true;
                pos++;
                if (peek('+') || peek('-')) pos++;
                if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                    throw new IllegalArgumentException("invalid exponent at " + pos);
                }
                while (pos < src.length() && isDigit(src.charAt(pos))) pos++;
            }
            String raw = src.substring(start, pos);
            try {
                if (isFloat) {
                    return Double.parseDouble(raw);
                }
                return Long.parseLong(raw);
            } catch (NumberFormatException ex) {
                try {
                    return Double.parseDouble(raw);
                } catch (NumberFormatException ex2) {
                    throw new IllegalArgumentException("invalid number: " + raw, ex2);
                }
            }
        }

        private Object parseLiteral(String expected, Object result) {
            if (!src.startsWith(expected, pos)) {
                throw new IllegalArgumentException("unexpected token at " + pos);
            }
            pos += expected.length();
            return result;
        }

        private void skipWhitespace() {
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private boolean peek(char ch) {
            return pos < src.length() && src.charAt(pos) == ch;
        }

        private void expect(char ch) {
            if (pos >= src.length() || src.charAt(pos) != ch) {
                throw new IllegalArgumentException("expected '" + ch + "' at " + pos);
            }
            pos++;
        }

        private static boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }
    }
}
