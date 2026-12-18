package dev.fugu.companion.client.market;

import dev.fugu.companion.client.common.EquipmentRejectReason;
import java.util.List;
import java.util.Locale;

/** Immutable market terminal snapshot pushed from Paper {@code FuguMarket} over {@code fugu:market_s2c}. */
public record MarketSnapshot(
        boolean open,
        String tab,
        String selectedId,
        String timeframe,
        String regime,
        String regimeLabel,
        long balanceMinor,
        int currencyScale,
        long profitCapMinor,
        long baseUnitMinor,
        int feeBps,
        boolean newsNotifyEnabled,
        String notice,
        long serverTimeMs,
        List<InstrumentRow> instruments,
        List<CandleBar> candles,
        List<HoldingRow> holdings,
        List<PendingRow> pendings,
        List<TradeRow> trades,
        List<NewsRow> news,
        DividendSummary dividend,
        int equipmentContractVersion,
        List<BoardCatalogRow> boardCatalog) {

    public static final String TAB_CHART = "CHART";
    public static final String TAB_PORTFOLIO = "PORTFOLIO";
    public static final String TAB_ORDERS = "ORDERS";
    public static final String TAB_NEWS = "NEWS";
    /** B-238 fifth tab「ボード」(board equipment catalog). Existing four tab labels are unchanged. */
    public static final String TAB_BOARD = "BOARD";

    public static final String TF_10M = "10m";
    public static final String TF_1H = "1h";
    public static final String TF_1D = "1d";

    public static final MarketSnapshot EMPTY =
            new MarketSnapshot(
                    false,
                    TAB_CHART,
                    "FUGU",
                    TF_10M,
                    "NORMAL",
                    "通常",
                    0L,
                    2,
                    0L,
                    10_000L,
                    100,
                    false,
                    "",
                    0L,
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    DividendSummary.EMPTY);

    public MarketSnapshot {
        tab = normalizeTab(tab);
        selectedId = safe(selectedId);
        timeframe = normalizeTimeframe(timeframe);
        regime = safe(regime).isEmpty() ? "NORMAL" : regime.trim().toUpperCase(Locale.ROOT);
        regimeLabel = safe(regimeLabel).isEmpty() ? "通常" : regimeLabel;
        currencyScale = Math.max(0, Math.min(4, currencyScale));
        baseUnitMinor = Math.max(1L, baseUnitMinor);
        feeBps = Math.max(0, feeBps);
        notice = safe(notice);
        instruments = instruments == null ? List.of() : List.copyOf(instruments);
        candles = candles == null ? List.of() : List.copyOf(candles);
        holdings = holdings == null ? List.of() : List.copyOf(holdings);
        pendings = pendings == null ? List.of() : List.copyOf(pendings);
        trades = trades == null ? List.of() : List.copyOf(trades);
        news = news == null ? List.of() : List.copyOf(news);
        dividend = dividend == null ? DividendSummary.EMPTY : dividend;
        boardCatalog = boardCatalog == null ? List.of() : List.copyOf(boardCatalog);
    }

    /** Legacy construction without the B-238 equipment fields (version 0, no board rows). */
    public MarketSnapshot(
            boolean open,
            String tab,
            String selectedId,
            String timeframe,
            String regime,
            String regimeLabel,
            long balanceMinor,
            int currencyScale,
            long profitCapMinor,
            long baseUnitMinor,
            int feeBps,
            boolean newsNotifyEnabled,
            String notice,
            long serverTimeMs,
            List<InstrumentRow> instruments,
            List<CandleBar> candles,
            List<HoldingRow> holdings,
            List<PendingRow> pendings,
            List<TradeRow> trades,
            List<NewsRow> news,
            DividendSummary dividend) {
        this(
                open,
                tab,
                selectedId,
                timeframe,
                regime,
                regimeLabel,
                balanceMinor,
                currencyScale,
                profitCapMinor,
                baseUnitMinor,
                feeBps,
                newsNotifyEnabled,
                notice,
                serverTimeMs,
                instruments,
                candles,
                holdings,
                pendings,
                trades,
                news,
                dividend,
                0,
                List.of());
    }

    /** Strict B-238 guard: only {@code equipmentContractVersion == 2} enables board buys. */
    public boolean hasStrictEquipmentContract() {
        return EquipmentRejectReason.isStrictEquipmentContractVersion(equipmentContractVersion);
    }

    /** Finds the board catalog row for a size token (e.g. {@code "2x2"}), or {@code null}. */
    public BoardCatalogRow boardRowForSize(String size) {
        if (size == null || boardCatalog.isEmpty()) {
            return null;
        }
        for (BoardCatalogRow row : boardCatalog) {
            if (size.equalsIgnoreCase(row.size())) {
                return row;
            }
        }
        return null;
    }

    public InstrumentRow selectedInstrument() {
        if (instruments.isEmpty()) {
            return null;
        }
        if (!selectedId.isEmpty()) {
            for (InstrumentRow row : instruments) {
                if (selectedId.equalsIgnoreCase(row.id())) {
                    return row;
                }
            }
        }
        return instruments.get(0);
    }

    public static String normalizeTab(String raw) {
        if (raw == null || raw.isBlank()) {
            return TAB_CHART;
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case TAB_PORTFOLIO -> TAB_PORTFOLIO;
            case TAB_ORDERS -> TAB_ORDERS;
            case TAB_NEWS -> TAB_NEWS;
            case TAB_BOARD -> TAB_BOARD;
            default -> TAB_CHART;
        };
    }

    public static String normalizeTimeframe(String raw) {
        if (raw == null || raw.isBlank()) {
            return TF_10M;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case TF_1H -> TF_1H;
            case TF_1D -> TF_1D;
            default -> TF_10M;
        };
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    public record InstrumentRow(
            String id,
            String name,
            String iconMaterial,
            String kind,
            String sector,
            boolean fx,
            long unitMinor,
            long dayOpenUnitMinor,
            int changeBps,
            String changeText,
            String officialToken,
            String officialDate,
            String creditLine,
            boolean halted,
            String statusNote,
            long heldCostMinor,
            long heldValueMinor,
            long heldPnlMinor,
            long generation) {
        public InstrumentRow {
            id = safe(id);
            name = safe(name);
            iconMaterial = safe(iconMaterial);
            kind = safe(kind);
            sector = safe(sector);
            changeText = safe(changeText);
            officialToken = safe(officialToken);
            officialDate = safe(officialDate);
            creditLine = safe(creditLine);
            statusNote = safe(statusNote);
        }
    }

    public record CandleBar(
            long bucketStartMs,
            String label,
            long openUnitMinor,
            long highUnitMinor,
            long lowUnitMinor,
            long closeUnitMinor,
            long volumeMinor,
            String officialToken) {
        public CandleBar {
            label = safe(label);
            officialToken = safe(officialToken);
            volumeMinor = Math.max(0L, volumeMinor);
        }
    }

    public record HoldingRow(
            String instrumentId,
            String name,
            String iconMaterial,
            boolean fx,
            long costMinor,
            long valueMinor,
            long pnlMinor,
            int pnlBps,
            long estimatedDailyDividendMinor,
            boolean dividendEligible,
            int remainingHoldHours) {
        public HoldingRow {
            instrumentId = safe(instrumentId);
            name = safe(name);
            iconMaterial = safe(iconMaterial);
            remainingHoldHours = Math.max(0, remainingHoldHours);
        }
    }

    public record PendingRow(
            String orderId,
            String shortId,
            String category,
            String instrumentId,
            String name,
            String sideLabel,
            long amountMinor,
            long targetUnitMinor,
            String conditionLabel,
            long deadlineMs,
            String deadlineText,
            boolean cancellable) {
        public PendingRow {
            orderId = safe(orderId);
            shortId = safe(shortId);
            category = safe(category);
            instrumentId = safe(instrumentId);
            name = safe(name);
            sideLabel = safe(sideLabel);
            conditionLabel = safe(conditionLabel);
            deadlineText = safe(deadlineText);
        }
    }

    public record TradeRow(
            long id,
            String instrumentId,
            String name,
            String sideLabel,
            long amountMinor,
            long feeMinor,
            long profitMinor,
            String timeText) {
        public TradeRow {
            instrumentId = safe(instrumentId);
            name = safe(name);
            sideLabel = safe(sideLabel);
            timeText = safe(timeText);
        }
    }

    public record NewsRow(
            long id,
            String category,
            String categoryLabel,
            String instrumentId,
            String severity,
            String headline,
            String detail,
            int deltaBps,
            String timeText,
            long createdAtMs) {
        public NewsRow {
            category = safe(category);
            categoryLabel = safe(categoryLabel);
            instrumentId = safe(instrumentId);
            severity = safe(severity);
            headline = safe(headline);
            detail = safe(detail);
            timeText = safe(timeText);
        }
    }

    /**
     * One row of the fifth「ボード」tab catalog (B-238 design §6.1), mirroring the server {@code
     * MarketWireCodec.BoardCatalogRow} field-for-field. {@code itemKey} encodes the size; {@code
     * selectedInstrumentId}/{@code optionArg} is the normalized instrument ({@code ""} =
     * auto-cycle). A non-empty {@code quoteId} plus the strict root version is required before
     * the client may enable the purchase button.
     */
    public record BoardCatalogRow(
            String size,
            String selectedInstrumentId,
            String itemKey,
            String optionArg,
            long priceMinor,
            long expectedPriceMinor,
            String quoteId,
            long catalogGeneration,
            long providerRegEpoch,
            long viewEpoch,
            boolean unlocked,
            boolean eligible,
            String reason,
            String traderLocationHint) {
        public BoardCatalogRow {
            size = safe(size);
            selectedInstrumentId = safe(selectedInstrumentId);
            itemKey = safe(itemKey);
            optionArg = safe(optionArg);
            quoteId = safe(quoteId);
            reason = safe(reason);
            traderLocationHint = safe(traderLocationHint);
        }

        /** Minimal design §6.1 row construction (size/option derived by the caller). */
        public BoardCatalogRow(
                String selectedInstrumentId,
                String itemKey,
                String quoteId,
                long expectedPriceMinor,
                long catalogGeneration,
                long providerRegEpoch,
                long viewEpoch) {
            this(
                    "",
                    selectedInstrumentId,
                    itemKey,
                    selectedInstrumentId,
                    expectedPriceMinor,
                    expectedPriceMinor,
                    quoteId,
                    catalogGeneration,
                    providerRegEpoch,
                    viewEpoch,
                    false,
                    false,
                    "",
                    "");
        }

        public BoardCatalogRow withQuote(
                String newQuoteId,
                long newCatalogGeneration,
                long newProviderRegEpoch,
                long newViewEpoch) {
            return new BoardCatalogRow(
                    size,
                    selectedInstrumentId,
                    itemKey,
                    optionArg,
                    priceMinor,
                    expectedPriceMinor,
                    newQuoteId,
                    newCatalogGeneration,
                    newProviderRegEpoch,
                    newViewEpoch,
                    unlocked,
                    eligible,
                    reason,
                    traderLocationHint);
        }

        /** True only when the strict root version and this row's quote id both allow buying. */
        public boolean hasUsableEquipmentQuote(int contractVersion) {
            return EquipmentRejectReason.isUsableEquipmentQuote(contractVersion, quoteId);
        }

        /** Player-facing reject reason for this row, or {@code null} when purchasable. */
        public EquipmentRejectReason resolveRejectReason(int contractVersion) {
            if (!EquipmentRejectReason.isStrictEquipmentContractVersion(contractVersion)) {
                return EquipmentRejectReason.SERVER_CONTRACT_UNSUPPORTED;
            }
            EquipmentRejectReason parsed = EquipmentRejectReason.parseOrNull(reason);
            if (parsed != null) {
                return parsed;
            }
            if (!unlocked) {
                return EquipmentRejectReason.TRADER_LOCKED;
            }
            if (!EquipmentRejectReason.hasUsableQuoteId(quoteId)) {
                return EquipmentRejectReason.QUOTE_REQUIRED_OR_EXPIRED;
            }
            return null;
        }
    }

    public record DividendSummary(
            boolean enabled,
            int yieldBps,
            int minHoldHours,
            long dailyCapMinor,
            long nextEstimatedMinor,
            int eligibleCount,
            int pendingHoldCount) {
        public static final DividendSummary EMPTY =
                new DividendSummary(true, 10, 12, 50_000L, 0L, 0, 0);
    }
}
