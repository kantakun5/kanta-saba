package dev.fugu.companion.client.market;

import dev.fugu.companion.client.common.EquipmentRejectReason;
import dev.fugu.companion.client.market.MarketSnapshot.BoardCatalogRow;
import dev.fugu.companion.client.market.MarketSnapshot.CandleBar;
import dev.fugu.companion.client.market.MarketSnapshot.DividendSummary;
import dev.fugu.companion.client.market.MarketSnapshot.HoldingRow;
import dev.fugu.companion.client.market.MarketSnapshot.InstrumentRow;
import dev.fugu.companion.client.market.MarketSnapshot.NewsRow;
import dev.fugu.companion.client.market.MarketSnapshot.PendingRow;
import dev.fugu.companion.client.market.MarketSnapshot.TradeRow;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Binary framing and zero-dependency JSON codec for {@code fugu:market_s2c} ({@code FMK1} v1),
 * {@code fugu:market_c2s} ({@code FMA1} v1), and {@code fugu:market_toast_s2c} ({@code FMN1} v1).
 */
public final class MarketProtocolCodec {
    public static final String S2C_CHANNEL = "fugu:market_s2c";
    public static final String C2S_CHANNEL = "fugu:market_c2s";
    public static final String TOAST_S2C_CHANNEL = "fugu:market_toast_s2c";

    public static final int MAGIC_S2C = 0x464D4B31; // FMK1
    public static final int MAGIC_C2S = 0x464D4131; // FMA1
    public static final int MAGIC_TOAST_S2C = 0x464D4E31; // FMN1
    public static final int PROTOCOL_VERSION = 1;
    public static final int HEADER_BYTES = 5;

    public static final int MAX_S2C_BYTES = 262_144;
    public static final int MAX_C2S_BYTES = 4_096;
    public static final int MAX_TOAST_S2C_BYTES = 8_192;

    /** B-238 equipment wire contract version (design §6.1); mirrors the server {@code MarketWireCodec}. */
    public static final int EQUIPMENT_CONTRACT_VERSION =
            EquipmentRejectReason.EQUIPMENT_CONTRACT_VERSION;

    /** Strict root-version guard: only exactly {@code 2} enables board purchase paths. */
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

    private MarketProtocolCodec() {}

    public static byte[] encodeSnapshotS2C(MarketSnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        return frame(MAGIC_S2C, toJson(snapshot), MAX_S2C_BYTES, "market_s2c");
    }

    public static MarketSnapshot decodeSnapshotS2C(byte[] payload) {
        Map<?, ?> root = unframeObject(payload, MAGIC_S2C, MAX_S2C_BYTES, "market_s2c");
        return toSnapshot(root);
    }

    public static byte[] encodeActionC2S(MarketAction action) {
        if (action == null || !action.isValid()) {
            throw new IllegalArgumentException("invalid market_c2s action: " + action);
        }
        return frame(MAGIC_C2S, toJson(action), MAX_C2S_BYTES, "market_c2s");
    }

    public static MarketAction decodeActionC2S(byte[] payload) {
        Map<?, ?> root = unframeObject(payload, MAGIC_C2S, MAX_C2S_BYTES, "market_c2s");
        // B-238 Gate 3: SELECT_BOARD_INSTRUMENT uses the contract keys action/instrument;
        // accept them as aliases of the legacy type/instrumentId fields on decode.
        String decodedType = firstNonEmpty(asString(root.get("type")), asString(root.get("action")));
        String decodedInstrument =
                firstNonEmpty(asString(root.get("instrumentId")), asString(root.get("instrument")));
        String decodedOptionArg = asString(root.get("optionArg"));
        if (MarketAction.TYPE_SELECT_BOARD_INSTRUMENT.equalsIgnoreCase(decodedType)
                && decodedOptionArg.isEmpty()) {
            decodedOptionArg = decodedInstrument;
        }
        MarketAction action =
                new MarketAction(
                        decodedType,
                        decodedInstrument,
                        asString(root.get("arg")),
                        asLong(root.get("amountCoins"), 0L),
                        asLong(root.get("generation"), 0L),
                        asInt(root.get("contractVersion"), 0),
                        decodedOptionArg,
                        asString(root.get("itemKey")),
                        asString(root.get("quoteId")),
                        asString(root.get("orderOpId")),
                        asLong(root.get("expectedPriceMinor"), 0L),
                        asLong(root.get("catalogGeneration"), 0L),
                        asLong(root.get("viewEpoch"), 0L));
        if (!action.isValid()) {
            throw new IllegalArgumentException("invalid market_c2s action: " + action);
        }
        return action;
    }

    public static byte[] encodeToastS2C(MarketToast toast) {
        if (toast == null) {
            throw new IllegalArgumentException("toast must not be null");
        }
        return frame(MAGIC_TOAST_S2C, toJson(toast), MAX_TOAST_S2C_BYTES, "market_toast_s2c");
    }

    public static MarketToast decodeToastS2C(byte[] payload) {
        Map<?, ?> root = unframeObject(payload, MAGIC_TOAST_S2C, MAX_TOAST_S2C_BYTES, "market_toast_s2c");
        return new MarketToast(
                asLong(root.get("id"), 0L),
                asString(root.get("category")),
                asString(root.get("categoryLabel")),
                asString(root.get("instrumentId")),
                asString(root.get("iconMaterial")),
                asString(root.get("severity")),
                asString(root.get("headline")),
                asString(root.get("detail")),
                asInt(root.get("deltaBps"), 0),
                asLong(root.get("createdAtMs"), 0L));
    }

    private static byte[] frame(int magic, String json, int maxBytes, String label) {
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        if (HEADER_BYTES + utf8.length > maxBytes) {
            throw new IllegalArgumentException(
                    label + " payload exceeds " + maxBytes + " bytes: " + (HEADER_BYTES + utf8.length));
        }
        ByteBuffer buf = ByteBuffer.allocate(HEADER_BYTES + utf8.length);
        buf.putInt(magic);
        buf.put((byte) PROTOCOL_VERSION);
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
        int version = Byte.toUnsignedInt(buf.get());
        if (version != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("unsupported " + label + " version: " + version);
        }
        String json = decodeUtf8Strict(payload, HEADER_BYTES, payload.length - HEADER_BYTES);
        Object parsed = new JsonParser(json).parseRoot();
        if (!(parsed instanceof Map<?, ?> rawMap)) {
            throw new IllegalArgumentException(label + " root JSON must be an object");
        }
        return rawMap;
    }

    private static String toJson(MarketAction a) {
        // Field order (and the BUY_BOARD-only equipment tail) mirrors the server encoder exactly.
        StringBuilder sb = new StringBuilder(160);
        sb.append('{');
        appendField(sb, "type", a.type(), true);
        appendField(sb, "instrumentId", a.instrumentId(), false);
        appendField(sb, "arg", a.arg(), false);
        appendField(sb, "amountCoins", a.amountCoins(), false);
        appendField(sb, "generation", a.generation(), false);
        if (MarketAction.TYPE_SELECT_BOARD_INSTRUMENT.equals(a.type())) {
            // Gate 3 contract (server Group B): {"action":"SELECT_BOARD_INSTRUMENT","instrument":"<symbol or empty>"}
            // The legacy type/instrumentId fields above carry the same values for older decoders.
            String symbol = a.boardInstrumentSelection();
            appendField(sb, "action", a.type(), false);
            appendField(sb, "instrument", symbol, false);
            appendField(sb, "optionArg", symbol, false);
        }
        if (MarketAction.TYPE_BUY_BOARD.equals(a.type())) {
            appendField(sb, "contractVersion", a.contractVersion(), false);
            appendField(sb, "optionArg", a.optionArg(), false);
            appendField(sb, "itemKey", a.itemKey(), false);
            appendField(sb, "quoteId", a.quoteId(), false);
            appendField(sb, "orderOpId", a.orderOpId(), false);
            appendField(sb, "expectedPriceMinor", a.expectedPriceMinor(), false);
            appendField(sb, "catalogGeneration", a.catalogGeneration(), false);
            appendField(sb, "viewEpoch", a.viewEpoch(), false);
        }
        sb.append('}');
        return sb.toString();
    }

    private static String toJson(MarketToast t) {
        StringBuilder sb = new StringBuilder(256);
        sb.append('{');
        appendField(sb, "id", t.id(), true);
        appendField(sb, "category", t.category(), false);
        appendField(sb, "categoryLabel", t.categoryLabel(), false);
        appendField(sb, "instrumentId", t.instrumentId(), false);
        appendField(sb, "iconMaterial", t.iconMaterial(), false);
        appendField(sb, "severity", t.severity(), false);
        appendField(sb, "headline", t.headline(), false);
        appendField(sb, "detail", t.detail(), false);
        appendField(sb, "deltaBps", t.deltaBps(), false);
        appendField(sb, "createdAtMs", t.createdAtMs(), false);
        sb.append('}');
        return sb.toString();
    }

    private static String toJson(MarketSnapshot s) {
        StringBuilder sb = new StringBuilder(4096);
        sb.append('{');
        appendField(sb, "open", s.open(), true);
        appendField(sb, "equipmentContractVersion", s.equipmentContractVersion(), false);
        appendField(sb, "tab", s.tab(), false);
        appendField(sb, "selectedId", s.selectedId(), false);
        appendField(sb, "timeframe", s.timeframe(), false);
        appendField(sb, "regime", s.regime(), false);
        appendField(sb, "regimeLabel", s.regimeLabel(), false);
        appendField(sb, "balanceMinor", s.balanceMinor(), false);
        appendField(sb, "currencyScale", s.currencyScale(), false);
        appendField(sb, "profitCapMinor", s.profitCapMinor(), false);
        appendField(sb, "baseUnitMinor", s.baseUnitMinor(), false);
        appendField(sb, "feeBps", s.feeBps(), false);
        appendField(sb, "newsNotifyEnabled", s.newsNotifyEnabled(), false);
        appendField(sb, "notice", s.notice(), false);
        appendField(sb, "serverTimeMs", s.serverTimeMs(), false);

        sb.append(",\"instruments\":[");
        for (int i = 0; i < s.instruments().size(); i++) {
            if (i > 0) sb.append(',');
            appendInstrument(sb, s.instruments().get(i));
        }
        sb.append("],\"candles\":[");
        for (int i = 0; i < s.candles().size(); i++) {
            if (i > 0) sb.append(',');
            appendCandle(sb, s.candles().get(i));
        }
        sb.append("],\"holdings\":[");
        for (int i = 0; i < s.holdings().size(); i++) {
            if (i > 0) sb.append(',');
            appendHolding(sb, s.holdings().get(i));
        }
        sb.append("],\"pendings\":[");
        for (int i = 0; i < s.pendings().size(); i++) {
            if (i > 0) sb.append(',');
            appendPending(sb, s.pendings().get(i));
        }
        sb.append("],\"trades\":[");
        for (int i = 0; i < s.trades().size(); i++) {
            if (i > 0) sb.append(',');
            appendTrade(sb, s.trades().get(i));
        }
        sb.append("],\"news\":[");
        for (int i = 0; i < s.news().size(); i++) {
            if (i > 0) sb.append(',');
            appendNews(sb, s.news().get(i));
        }
        sb.append("],\"dividend\":");
        appendDividend(sb, s.dividend());
        sb.append(",\"boardCatalog\":[");
        for (int i = 0; i < s.boardCatalog().size(); i++) {
            if (i > 0) sb.append(',');
            appendBoardCatalogRow(sb, s.boardCatalog().get(i));
        }
        sb.append("]}");
        return sb.toString();
    }

    private static void appendBoardCatalogRow(StringBuilder sb, BoardCatalogRow r) {
        sb.append('{');
        appendField(sb, "size", r.size(), true);
        appendField(sb, "selectedInstrumentId", r.selectedInstrumentId(), false);
        appendField(sb, "itemKey", r.itemKey(), false);
        appendField(sb, "optionArg", r.optionArg(), false);
        appendField(sb, "priceMinor", r.priceMinor(), false);
        appendField(sb, "expectedPriceMinor", r.expectedPriceMinor(), false);
        appendField(sb, "quoteId", r.quoteId(), false);
        appendField(sb, "catalogGeneration", r.catalogGeneration(), false);
        appendField(sb, "providerRegEpoch", r.providerRegEpoch(), false);
        appendField(sb, "viewEpoch", r.viewEpoch(), false);
        appendField(sb, "unlocked", r.unlocked(), false);
        appendField(sb, "eligible", r.eligible(), false);
        appendField(sb, "reason", r.reason(), false);
        appendField(sb, "traderLocationHint", r.traderLocationHint(), false);
        sb.append('}');
    }

    private static void appendInstrument(StringBuilder sb, InstrumentRow r) {
        sb.append('{');
        appendField(sb, "id", r.id(), true);
        appendField(sb, "name", r.name(), false);
        appendField(sb, "iconMaterial", r.iconMaterial(), false);
        appendField(sb, "kind", r.kind(), false);
        appendField(sb, "sector", r.sector(), false);
        appendField(sb, "fx", r.fx(), false);
        appendField(sb, "unitMinor", r.unitMinor(), false);
        appendField(sb, "dayOpenUnitMinor", r.dayOpenUnitMinor(), false);
        appendField(sb, "changeBps", r.changeBps(), false);
        appendField(sb, "changeText", r.changeText(), false);
        appendField(sb, "officialToken", r.officialToken(), false);
        appendField(sb, "officialDate", r.officialDate(), false);
        appendField(sb, "creditLine", r.creditLine(), false);
        appendField(sb, "halted", r.halted(), false);
        appendField(sb, "statusNote", r.statusNote(), false);
        appendField(sb, "heldCostMinor", r.heldCostMinor(), false);
        appendField(sb, "heldValueMinor", r.heldValueMinor(), false);
        appendField(sb, "heldPnlMinor", r.heldPnlMinor(), false);
        appendField(sb, "generation", r.generation(), false);
        sb.append('}');
    }

    private static void appendCandle(StringBuilder sb, CandleBar c) {
        sb.append('{');
        appendField(sb, "bucketStartMs", c.bucketStartMs(), true);
        appendField(sb, "label", c.label(), false);
        appendField(sb, "openUnitMinor", c.openUnitMinor(), false);
        appendField(sb, "highUnitMinor", c.highUnitMinor(), false);
        appendField(sb, "lowUnitMinor", c.lowUnitMinor(), false);
        appendField(sb, "closeUnitMinor", c.closeUnitMinor(), false);
        appendField(sb, "volumeMinor", c.volumeMinor(), false);
        appendField(sb, "officialToken", c.officialToken(), false);
        sb.append('}');
    }

    private static void appendHolding(StringBuilder sb, HoldingRow h) {
        sb.append('{');
        appendField(sb, "instrumentId", h.instrumentId(), true);
        appendField(sb, "name", h.name(), false);
        appendField(sb, "iconMaterial", h.iconMaterial(), false);
        appendField(sb, "fx", h.fx(), false);
        appendField(sb, "costMinor", h.costMinor(), false);
        appendField(sb, "valueMinor", h.valueMinor(), false);
        appendField(sb, "pnlMinor", h.pnlMinor(), false);
        appendField(sb, "pnlBps", h.pnlBps(), false);
        appendField(sb, "estimatedDailyDividendMinor", h.estimatedDailyDividendMinor(), false);
        appendField(sb, "dividendEligible", h.dividendEligible(), false);
        appendField(sb, "remainingHoldHours", h.remainingHoldHours(), false);
        sb.append('}');
    }

    private static void appendPending(StringBuilder sb, PendingRow p) {
        sb.append('{');
        appendField(sb, "orderId", p.orderId(), true);
        appendField(sb, "shortId", p.shortId(), false);
        appendField(sb, "category", p.category(), false);
        appendField(sb, "instrumentId", p.instrumentId(), false);
        appendField(sb, "name", p.name(), false);
        appendField(sb, "sideLabel", p.sideLabel(), false);
        appendField(sb, "amountMinor", p.amountMinor(), false);
        appendField(sb, "targetUnitMinor", p.targetUnitMinor(), false);
        appendField(sb, "conditionLabel", p.conditionLabel(), false);
        appendField(sb, "deadlineMs", p.deadlineMs(), false);
        appendField(sb, "deadlineText", p.deadlineText(), false);
        appendField(sb, "cancellable", p.cancellable(), false);
        sb.append('}');
    }

    private static void appendTrade(StringBuilder sb, TradeRow t) {
        sb.append('{');
        appendField(sb, "id", t.id(), true);
        appendField(sb, "instrumentId", t.instrumentId(), false);
        appendField(sb, "name", t.name(), false);
        appendField(sb, "sideLabel", t.sideLabel(), false);
        appendField(sb, "amountMinor", t.amountMinor(), false);
        appendField(sb, "feeMinor", t.feeMinor(), false);
        appendField(sb, "profitMinor", t.profitMinor(), false);
        appendField(sb, "timeText", t.timeText(), false);
        sb.append('}');
    }

    private static void appendNews(StringBuilder sb, NewsRow n) {
        sb.append('{');
        appendField(sb, "id", n.id(), true);
        appendField(sb, "category", n.category(), false);
        appendField(sb, "categoryLabel", n.categoryLabel(), false);
        appendField(sb, "instrumentId", n.instrumentId(), false);
        appendField(sb, "severity", n.severity(), false);
        appendField(sb, "headline", n.headline(), false);
        appendField(sb, "detail", n.detail(), false);
        appendField(sb, "deltaBps", n.deltaBps(), false);
        appendField(sb, "timeText", n.timeText(), false);
        appendField(sb, "createdAtMs", n.createdAtMs(), false);
        sb.append('}');
    }

    private static void appendDividend(StringBuilder sb, DividendSummary d) {
        sb.append('{');
        appendField(sb, "enabled", d.enabled(), true);
        appendField(sb, "yieldBps", d.yieldBps(), false);
        appendField(sb, "minHoldHours", d.minHoldHours(), false);
        appendField(sb, "dailyCapMinor", d.dailyCapMinor(), false);
        appendField(sb, "nextEstimatedMinor", d.nextEstimatedMinor(), false);
        appendField(sb, "eligibleCount", d.eligibleCount(), false);
        appendField(sb, "pendingHoldCount", d.pendingHoldCount(), false);
        sb.append('}');
    }

    private static MarketSnapshot toSnapshot(Map<?, ?> root) {
        List<InstrumentRow> instruments = new ArrayList<>();
        if (root.get("instruments") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    instruments.add(toInstrument(m));
                }
            }
        }
        List<CandleBar> candles = new ArrayList<>();
        if (root.get("candles") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    candles.add(toCandle(m));
                }
            }
        }
        List<HoldingRow> holdings = new ArrayList<>();
        if (root.get("holdings") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    holdings.add(toHolding(m));
                }
            }
        }
        List<PendingRow> pendings = new ArrayList<>();
        if (root.get("pendings") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    pendings.add(toPending(m));
                }
            }
        }
        List<TradeRow> trades = new ArrayList<>();
        if (root.get("trades") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    trades.add(toTrade(m));
                }
            }
        }
        List<NewsRow> news = new ArrayList<>();
        if (root.get("news") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    news.add(toNews(m));
                }
            }
        }
        DividendSummary dividend =
                root.get("dividend") instanceof Map<?, ?> dm ? toDividend(dm) : DividendSummary.EMPTY;
        List<BoardCatalogRow> boardCatalog = new ArrayList<>();
        if (root.get("boardCatalog") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    boardCatalog.add(toBoardCatalogRow(m));
                }
            }
        }
        return new MarketSnapshot(
                asBoolean(root.get("open"), false),
                asString(root.get("tab")),
                asString(root.get("selectedId")),
                asString(root.get("timeframe")),
                asString(root.get("regime")),
                asString(root.get("regimeLabel")),
                asLong(root.get("balanceMinor"), 0L),
                asInt(root.get("currencyScale"), 2),
                asLong(root.get("profitCapMinor"), 0L),
                asLong(root.get("baseUnitMinor"), 10_000L),
                asInt(root.get("feeBps"), 100),
                asBoolean(root.get("newsNotifyEnabled"), false),
                asString(root.get("notice")),
                asLong(root.get("serverTimeMs"), 0L),
                instruments,
                candles,
                holdings,
                pendings,
                trades,
                news,
                dividend,
                asInt(root.get("equipmentContractVersion"), 0),
                boardCatalog);
    }

    private static BoardCatalogRow toBoardCatalogRow(Map<?, ?> m) {
        return new BoardCatalogRow(
                asString(m.get("size")),
                asString(m.get("selectedInstrumentId")),
                asString(m.get("itemKey")),
                asString(m.get("optionArg")),
                asLong(m.get("priceMinor"), 0L),
                asLong(m.get("expectedPriceMinor"), 0L),
                asString(m.get("quoteId")),
                asLong(m.get("catalogGeneration"), 0L),
                asLong(m.get("providerRegEpoch"), 0L),
                asLong(m.get("viewEpoch"), 0L),
                asBoolean(m.get("unlocked"), false),
                asBoolean(m.get("eligible"), false),
                asString(m.get("reason")),
                asString(m.get("traderLocationHint")));
    }

    private static InstrumentRow toInstrument(Map<?, ?> m) {
        return new InstrumentRow(
                asString(m.get("id")),
                asString(m.get("name")),
                asString(m.get("iconMaterial")),
                asString(m.get("kind")),
                asString(m.get("sector")),
                asBoolean(m.get("fx"), false),
                asLong(m.get("unitMinor"), 0L),
                asLong(m.get("dayOpenUnitMinor"), 0L),
                asInt(m.get("changeBps"), 0),
                asString(m.get("changeText")),
                asString(m.get("officialToken")),
                asString(m.get("officialDate")),
                asString(m.get("creditLine")),
                asBoolean(m.get("halted"), false),
                asString(m.get("statusNote")),
                asLong(m.get("heldCostMinor"), 0L),
                asLong(m.get("heldValueMinor"), 0L),
                asLong(m.get("heldPnlMinor"), 0L),
                asLong(m.get("generation"), 0L));
    }

    private static CandleBar toCandle(Map<?, ?> m) {
        return new CandleBar(
                asLong(m.get("bucketStartMs"), 0L),
                asString(m.get("label")),
                asLong(m.get("openUnitMinor"), 0L),
                asLong(m.get("highUnitMinor"), 0L),
                asLong(m.get("lowUnitMinor"), 0L),
                asLong(m.get("closeUnitMinor"), 0L),
                asLong(m.get("volumeMinor"), 0L),
                asString(m.get("officialToken")));
    }

    private static HoldingRow toHolding(Map<?, ?> m) {
        return new HoldingRow(
                asString(m.get("instrumentId")),
                asString(m.get("name")),
                asString(m.get("iconMaterial")),
                asBoolean(m.get("fx"), false),
                asLong(m.get("costMinor"), 0L),
                asLong(m.get("valueMinor"), 0L),
                asLong(m.get("pnlMinor"), 0L),
                asInt(m.get("pnlBps"), 0),
                asLong(m.get("estimatedDailyDividendMinor"), 0L),
                asBoolean(m.get("dividendEligible"), false),
                asInt(m.get("remainingHoldHours"), 0));
    }

    private static PendingRow toPending(Map<?, ?> m) {
        return new PendingRow(
                asString(m.get("orderId")),
                asString(m.get("shortId")),
                asString(m.get("category")),
                asString(m.get("instrumentId")),
                asString(m.get("name")),
                asString(m.get("sideLabel")),
                asLong(m.get("amountMinor"), 0L),
                asLong(m.get("targetUnitMinor"), 0L),
                asString(m.get("conditionLabel")),
                asLong(m.get("deadlineMs"), 0L),
                asString(m.get("deadlineText")),
                asBoolean(m.get("cancellable"), false));
    }

    private static TradeRow toTrade(Map<?, ?> m) {
        return new TradeRow(
                asLong(m.get("id"), 0L),
                asString(m.get("instrumentId")),
                asString(m.get("name")),
                asString(m.get("sideLabel")),
                asLong(m.get("amountMinor"), 0L),
                asLong(m.get("feeMinor"), 0L),
                asLong(m.get("profitMinor"), 0L),
                asString(m.get("timeText")));
    }

    private static NewsRow toNews(Map<?, ?> m) {
        return new NewsRow(
                asLong(m.get("id"), 0L),
                asString(m.get("category")),
                asString(m.get("categoryLabel")),
                asString(m.get("instrumentId")),
                asString(m.get("severity")),
                asString(m.get("headline")),
                asString(m.get("detail")),
                asInt(m.get("deltaBps"), 0),
                asString(m.get("timeText")),
                asLong(m.get("createdAtMs"), 0L));
    }

    private static DividendSummary toDividend(Map<?, ?> m) {
        return new DividendSummary(
                asBoolean(m.get("enabled"), true),
                asInt(m.get("yieldBps"), 10),
                asInt(m.get("minHoldHours"), 12),
                asLong(m.get("dailyCapMinor"), 50_000L),
                asLong(m.get("nextEstimatedMinor"), 0L),
                asInt(m.get("eligibleCount"), 0),
                asInt(m.get("pendingHoldCount"), 0));
    }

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
                        sb.append(String.format("\\u%04x", (int) c));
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

    private static String firstNonEmpty(String first, String second) {
        return first != null && !first.isEmpty() ? first : (second == null ? "" : second);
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
                                boolean isHex = (hc >= '0' && hc <= '9') || (hc >= 'a' && hc <= 'f') || (hc >= 'A' && hc <= 'F');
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
