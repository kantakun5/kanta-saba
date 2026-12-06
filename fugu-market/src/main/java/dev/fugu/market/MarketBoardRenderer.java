package dev.fugu.market;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.Polygon;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Pure-Java2D renderer for wall-mounted real-time market boards across all 5 sizes
 * (1x1, 2x2, 4x4, 6x2, 2x6).
 * Follows MINECRAFT-UI-DESIGN-SYSTEM.md v2 (non-neon stone bezel, spruce header,
 * dark slate chart well, parchment cards, crisp binary Japanese font for map quantization).
 */
public final class MarketBoardRenderer {
    private static final ZoneId JST = ZoneId.of("Asia/Tokyo");
    private static final DateTimeFormatter CLOCK_FMT = DateTimeFormatter.ofPattern("MM/dd HH:mm").withZone(JST);
    private static final DateTimeFormatter TIME_HM = DateTimeFormatter.ofPattern("HH:mm").withZone(JST);
    private static final DateTimeFormatter TIME_MD = DateTimeFormatter.ofPattern("MM/dd").withZone(JST);

    // Minecraft-native non-neon stone + spruce + slate + parchment palette
    static final Color BORDER_DARK = new Color(0x1E, 0x1E, 0x1E);
    static final Color STONE_BG = new Color(0xC6, 0xC6, 0xC6);
    static final Color STONE_LIGHT = new Color(0xEF, 0xEF, 0xEF);
    static final Color STONE_SHADOW = new Color(0x5A, 0x5A, 0x5A);
    static final Color WELL_STONE = new Color(0x9E, 0x9B, 0x95);

    static final Color WOOD_BG = new Color(0x4E, 0x37, 0x24);
    static final Color WOOD_DARK = new Color(0x2D, 0x1D, 0x10);
    static final Color WOOD_TEXT = new Color(0xF6, 0xF0, 0xE2);
    static final Color WOOD_MUTED = new Color(0xD8, 0xCA, 0xB0);

    static final Color PARCHMENT_BG = new Color(0xEC, 0xE4, 0xD0);
    static final Color PARCHMENT_SEL = new Color(0xF8, 0xF3, 0xE2);
    static final Color PARCHMENT_BORDER = new Color(0x8D, 0x7E, 0x65);
    static final Color ROW_BG = new Color(0xD8, 0xD4, 0xCB);
    static final Color INK_DARK = new Color(0x1E, 0x17, 0x10);
    static final Color INK_MUTED = new Color(0x3B, 0x30, 0x24);

    static final Color CHART_BG = new Color(0x18, 0x1D, 0x22);
    static final Color CHART_GRID = new Color(0x32, 0x3A, 0x44);
    static final Color CHART_BORDER = new Color(0x45, 0x4E, 0x59);
    static final Color CHART_AXIS = new Color(0xCE, 0xD7, 0xE0);
    static final Color CHART_VOL = new Color(0x3C, 0x4E, 0x62);
    static final Color LINE_FILL = new Color(0x2A, 0x3A, 0x30);

    static final Color UP_BRIGHT = new Color(0x4C, 0xC3, 0x48);
    static final Color DOWN_BRIGHT = new Color(0xE0, 0x52, 0x52);
    static final Color GOLD_BRIGHT = new Color(0xE6, 0xBA, 0x38);
    static final Color FX_BRIGHT = new Color(0x52, 0x9E, 0xE6);

    static final Color UP_INK = new Color(0x1C, 0x74, 0x28);
    static final Color DOWN_INK = new Color(0xB4, 0x24, 0x24);
    static final Color GOLD_INK = new Color(0x8A, 0x5E, 0x00);
    static final Color FX_INK = new Color(0x1E, 0x56, 0x8E);

    static final Color REGIME_BULL = new Color(0x2A, 0x7A, 0x36);
    static final Color REGIME_NORMAL = new Color(0x5E, 0x55, 0x4A);
    static final Color REGIME_BEAR = new Color(0xA6, 0x32, 0x32);

    private static final String FONT_FAMILY = resolveJapaneseFontFamily();

    private MarketBoardRenderer() {}

    public record InstrumentView(
            String id,
            String name,
            String sectorLabel,
            boolean fx,
            long unitMinor,
            int changeBps,
            boolean halted,
            String officialToken,
            String officialDate,
            String creditLabel) {
        public String priceText() {
            return unitMinor > 0L ? formatCoins(unitMinor) : "更新待";
        }

        public String changeText() {
            if (halted) {
                return "停止";
            }
            double pct = changeBps / 100.0;
            if (changeBps > 0) {
                return String.format(Locale.ROOT, "+%.1f%%", pct);
            }
            if (changeBps < 0) {
                return String.format(Locale.ROOT, "%.1f%%", pct);
            }
            return "0.0%";
        }
    }

    public record CandleView(
            long bucketStartMs,
            long openMinor,
            long highMinor,
            long lowMinor,
            long closeMinor,
            long volumeMinor) {}

    public record NewsView(
            String category,
            String categoryLabel,
            String timeText,
            String headline,
            String detail,
            int deltaBps) {}

    public record RenderSnapshot(
            long nowMs,
            MarketRegime regime,
            List<InstrumentView> instruments,
            String featuredId,
            String timeframe,
            String chartStyle,
            boolean autoCycle,
            List<CandleView> candles,
            List<NewsView> news,
            String featuredTopHolder,
            String earningsBanner) {
        public RenderSnapshot(
                long nowMs,
                MarketRegime regime,
                List<InstrumentView> instruments,
                String featuredId,
                String timeframe,
                String chartStyle,
                boolean autoCycle,
                List<CandleView> candles,
                List<NewsView> news) {
            this(nowMs, regime, instruments, featuredId, timeframe, chartStyle, autoCycle, candles, news, "", "");
        }

        public RenderSnapshot {
            regime = regime == null ? MarketRegime.NORMAL : regime;
            instruments = instruments == null ? List.of() : List.copyOf(instruments);
            featuredId = featuredId == null ? "" : featuredId;
            timeframe = MarketBoardGeometry.normalizeTimeframe(timeframe);
            chartStyle = MarketBoardGeometry.normalizeChartStyle(chartStyle);
            candles = candles == null ? List.of() : List.copyOf(candles);
            news = news == null ? List.of() : List.copyOf(news);
            featuredTopHolder = featuredTopHolder == null ? "" : featuredTopHolder.trim();
            earningsBanner = earningsBanner == null ? "" : earningsBanner.trim();
        }

        public InstrumentView featured() {
            for (InstrumentView v : instruments) {
                if (v.id().equalsIgnoreCase(featuredId)) {
                    return v;
                }
            }
            return instruments.isEmpty() ? null : instruments.get(0);
        }
    }

    public static BufferedImage render(MarketBoardSize size, RenderSnapshot snap) {
        Objects.requireNonNull(size, "size");
        Objects.requireNonNull(snap, "snap");
        BufferedImage img = new BufferedImage(size.pixelWidth(), size.pixelHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        try {
            // Binary crisp pixels quantize far more cleanly on Minecraft's 240-color MapPalette
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
            g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_OFF);
            switch (size) {
                case SIZE_1X1 -> render1x1(g, snap);
                case SIZE_2X2 -> render2x2(g, snap);
                case SIZE_4X4 -> render4x4(g, snap);
                case SIZE_6X2 -> render6x2(g, snap);
                case SIZE_2X6 -> render2x6(g, snap);
            }
        } finally {
            g.dispose();
        }
        return img;
    }

    // ======================== 1x1 (128x128) ========================

    private static void render1x1(Graphics2D g, RenderSnapshot snap) {
        int w = 128;
        int h = 128;
        drawStoneBezel(g, 0, 0, w, h, 3);
        InstrumentView sel = snap.featured();
        if (sel == null) {
            drawCenteredEmpty(g, 4, 4, w - 8, h - 8);
            return;
        }

        // Spruce wood header (y=3..22)
        drawWoodHeader(g, 3, 3, w - 6, 19);
        g.setFont(font(11, true));
        g.setColor(WOOD_TEXT);
        drawTextEllipsis(g, sel.name(), 6, 16, 68);
        g.setFont(font(9, false));
        g.setColor(sel.fx() ? FX_BRIGHT : GOLD_BRIGHT);
        drawRightText(g, sel.id(), w - 6, 15);

        int chartY;
        if (sel.fx()) {
            // FX compliance parchment plate (y=23..79): official rate, play price, source, disclaimer
            drawParchmentBox(g, 3, 23, w - 6, 56);
            g.setColor(FX_INK);
            g.fillRect(4, 24, 2, 54);

            g.setFont(font(9, true));
            g.setColor(FX_INK);
            String off = sel.officialToken().isBlank() ? "公表待" : "公表 " + sel.officialToken();
            drawTextEllipsis(g, off, 8, 34, 72);
            g.setFont(font(8, false));
            g.setColor(INK_MUTED);
            drawRightText(g, "出所:" + shortCredit(sel.creditLabel()), w - 6, 34);

            g.setColor(PARCHMENT_BORDER);
            g.drawLine(7, 38, w - 7, 38);

            g.setFont(font(10, true));
            g.setColor(INK_DARK);
            drawTextEllipsis(g, "遊び用 " + sel.priceText(), 8, 51, 78);
            g.setFont(font(9, true));
            g.setColor(changeColorLight(sel));
            drawRightText(g, sel.changeText(), w - 6, 51);

            g.setFont(font(8, false));
            g.setColor(FX_INK);
            String dateLine = sel.officialDate().isBlank() ? "実為替公表値を参照" : "観測日 " + sel.officialDate();
            drawTextEllipsis(g, dateLine, 8, 63, w - 14);

            g.setFont(font(8, false));
            g.setColor(INK_MUTED);
            drawTextEllipsis(g, "現実の為替取引ではありません", 8, 74, w - 13);
            chartY = 81;
        } else {
            // Fiction stock parchment plate (y=23..63)
            drawParchmentBox(g, 3, 23, w - 6, 40);
            g.setFont(font(14, true));
            g.setColor(INK_DARK);
            drawTextEllipsis(g, sel.priceText(), 6, 40, 74);
            g.setFont(font(10, true));
            g.setColor(changeColorLight(sel));
            drawRightText(g, sel.changeText(), w - 6, 39);

            g.setFont(font(9, false));
            g.setColor(INK_MUTED);
            drawTextEllipsis(g, "架空 · " + sel.sectorLabel() + " · " + regimeShort(snap.regime()), 6, 56, w - 12);
            chartY = 65;
        }

        // Mini dark chart well
        int chartH = h - chartY - 3;
        drawChartArea(g, 3, chartY, w - 6, chartH, sel, snap.candles(), snap.timeframe(), snap.chartStyle(), true);
    }

    // ======================== 2x2 (256x256) ========================

    private static void render2x2(Graphics2D g, RenderSnapshot snap) {
        int w = 256;
        int h = 256;
        drawStoneBezel(g, 0, 0, w, h, 4);
        InstrumentView sel = snap.featured();
        if (sel == null) {
            drawCenteredEmpty(g, 5, 5, w - 10, h - 10);
            return;
        }

        // Header (y=4..30)
        drawWoodHeader(g, 4, 4, w - 8, 26);
        g.setFont(font(12, true));
        g.setColor(WOOD_TEXT);
        drawTextEllipsis(g, sel.name() + " (" + sel.id() + ")", 8, 21, 134);
        drawRegimeBadge(g, w - 42, 8, 34, 17, snap.regime());

        // Price strip (y=32..56 or 32..80 if FX)
        int y = 32;
        if (sel.fx()) {
            drawParchmentBox(g, 4, y, w - 8, 44);
            g.setFont(font(13, true));
            g.setColor(INK_DARK);
            drawTextEllipsis(g, "遊び用 " + sel.priceText(), 9, y + 15, 132);
            g.setFont(font(11, true));
            g.setColor(changeColorLight(sel));
            drawRightText(g, sel.changeText(), w - 9, y + 15);
            g.setFont(font(10, false));
            g.setColor(FX_INK);
            String off = "公表値: " + (sel.officialToken().isBlank() ? "更新待" : sel.officialToken())
                    + (sel.officialDate().isBlank() ? "" : " (" + sel.officialDate() + ")");
            drawTextEllipsis(g, off, 9, y + 29, w - 18);
            g.setFont(font(9, false));
            g.setColor(INK_MUTED);
            drawTextEllipsis(g, sel.creditLabel() + " | 現実の為替取引ではありません", 9, y + 40, w - 18);
            y += 46;
        } else {
            drawParchmentBox(g, 4, y, w - 8, 24);
            g.setFont(font(14, true));
            g.setColor(INK_DARK);
            drawTextEllipsis(g, sel.priceText(), 9, y + 17, 108);
            g.setFont(font(12, true));
            g.setColor(changeColorLight(sel));
            drawTextEllipsis(g, sel.changeText(), 108, y + 17, 56);
            g.setFont(font(10, false));
            g.setColor(INK_MUTED);
            drawRightText(g, sel.sectorLabel() + " / " + snap.timeframe(), w - 9, y + 16);
            y += 26;
        }

        // Main Chart Well (y..188)
        int chartBottom = 188;
        drawChartArea(g, 4, y, w - 8, chartBottom - y, sel, snap.candles(), snap.timeframe(), snap.chartStyle(), false);

        // Bottom Parchment Strip (y=191..251): Top 2 Movers + Latest NEWS
        int botY = 191;
        drawParchmentBox(g, 4, botY, w - 8, h - botY - 4);
        InstrumentView topUp = findExtreme(snap.instruments(), true);
        InstrumentView topDown = findExtreme(snap.instruments(), false);
        g.setFont(font(10, true));
        g.setColor(UP_INK);
        if (topUp != null) {
            drawTextEllipsis(g, "▲ " + topUp.name() + " " + topUp.changeText(), 9, botY + 14, 118);
        }
        g.setColor(DOWN_INK);
        if (topDown != null) {
            drawTextEllipsis(g, "▼ " + topDown.name() + " " + topDown.changeText(), 132, botY + 14, 115);
        }
        g.setColor(PARCHMENT_BORDER);
        g.drawLine(8, botY + 20, w - 9, botY + 20);
        NewsView latest = snap.news().isEmpty() ? null : snap.news().get(0);
        if (latest != null) {
            g.setFont(font(9, true));
            g.setColor(newsCategoryColorLight(latest.category(), latest.deltaBps()));
            drawTextEllipsis(g, "[" + latest.categoryLabel() + "] " + latest.timeText(), 9, botY + 33, w - 18);
            g.setFont(font(10, false));
            g.setColor(INK_DARK);
            drawTextEllipsis(g, latest.headline(), 9, botY + 49, w - 18);
        } else {
            g.setFont(font(10, false));
            g.setColor(INK_MUTED);
            drawTextEllipsis(g, "右クリックで /kabu 取引画面を開く", 9, botY + 42, w - 18);
        }
    }

    // ======================== 4x4 (512x512) ========================

    private static void render4x4(Graphics2D g, RenderSnapshot snap) {
        int w = 512;
        int h = 512;
        drawStoneBezel(g, 0, 0, w, h, 5);
        InstrumentView sel = snap.featured();

        // Top Spruce Header (y=5..37)
        drawWoodHeader(g, 5, 5, w - 10, 32);
        g.setFont(font(15, true));
        g.setColor(WOOD_TEXT);
        g.drawString("ふぐ証券 リアルタイムボード", 12, 26);
        drawRegimeBadge(g, 248, 11, 66, 20, snap.regime());
        g.setFont(font(11, false));
        g.setColor(WOOD_MUTED);
        String modeTag = snap.autoCycle() ? "自動巡回" : (sel == null ? "" : "固定:" + sel.id());
        drawRightText(g, modeTag + "  |  " + CLOCK_FMT.format(Instant.ofEpochMilli(snap.nowMs())) + " JST", w - 12, 25);

        // Left Pane: All 11 Instruments (x=5..211, y=41..413)
        int leftX = 5;
        int leftW = 206;
        int bodyY = 41;
        int bodyH = 372;
        drawWellFrame(g, leftX, bodyY, leftW, bodyH);
        g.setColor(WOOD_BG);
        g.fillRect(leftX + 1, bodyY + 1, leftW - 2, 19);
        g.setFont(font(11, true));
        g.setColor(WOOD_TEXT);
        g.drawString("全11銘柄 (株8 / 為替3)", leftX + 7, bodyY + 14);

        int rowY = bodyY + 22;
        int rowH = 30;
        for (int i = 0; i < snap.instruments().size() && i < 11; i++) {
            InstrumentView inst = snap.instruments().get(i);
            boolean selected = sel != null && sel.id().equals(inst.id());
            drawInstrumentRow(g, leftX + 3, rowY, leftW - 6, rowH, inst, selected, false);
            rowY += rowH + 2;
        }

        // Right Pane: Featured Chart (x=216..507, y=41..413)
        int rightX = 216;
        int rightW = w - rightX - 5;
        if (sel != null) {
            int cy = bodyY;
            // Featured header card
            drawParchmentBox(g, rightX, cy, rightW, 38);
            g.setFont(font(14, true));
            g.setColor(INK_DARK);
            drawTextEllipsis(g, sel.name() + " (" + sel.id() + ")", rightX + 8, cy + 17, 174);
            g.setFont(font(14, true));
            g.setColor(INK_DARK);
            drawRightText(g, sel.priceText(), rightX + rightW - 8, cy + 17);
            g.setFont(font(10, false));
            g.setColor(INK_MUTED);
            String meta = (sel.fx() ? "実為替 日足 (1d)" : "業種: " + sel.sectorLabel() + " / 足: " + snap.timeframe())
                    + " / " + ("line".equals(snap.chartStyle()) ? "折れ線" : "ローソク足");
            drawTextEllipsis(g, meta, rightX + 8, cy + 32, 210);
            g.setFont(font(11, true));
            g.setColor(changeColorLight(sel));
            drawRightText(g, sel.changeText(), rightX + rightW - 8, cy + 32);
            cy += 41;

            if (sel.fx()) {
                drawFxComplianceBox(g, rightX, cy, rightW, 46, sel);
                cy += 49;
            } else if (!snap.featuredTopHolder().isBlank() || !snap.earningsBanner().isBlank()) {
                drawStockSpotlightBar(g, rightX, cy, rightW, 22, snap.featuredTopHolder(), snap.earningsBanner());
                cy += 25;
            }

            int chartH = (bodyY + bodyH) - cy;
            drawChartArea(g, rightX, cy, rightW, chartH, sel, snap.candles(), snap.timeframe(), snap.chartStyle(), false);
        }

        // Bottom NEWS Strip (y=418..506, h=88)
        int newsY = 418;
        int newsH = h - newsY - 5;
        drawWellFrame(g, 5, newsY, w - 10, newsH);
        g.setColor(WOOD_BG);
        g.fillRect(6, newsY + 1, w - 12, 18);
        g.setFont(font(11, true));
        g.setColor(WOOD_TEXT);
        g.drawString("市場NEWS速報", 12, newsY + 14);
        g.setFont(font(10, false));
        g.setColor(WOOD_MUTED);
        drawRightText(g, "右クリック: /kabu 開く  |  Shift+右: 銘柄切替", w - 12, newsY + 14);

        int ny = newsY + 21;
        if (snap.news().isEmpty()) {
            g.setFont(font(11, false));
            g.setColor(INK_DARK);
            g.drawString("まだ市場NEWSはありません", 14, ny + 18);
        } else {
            for (int i = 0; i < Math.min(3, snap.news().size()); i++) {
                NewsView n = snap.news().get(i);
                drawNewsLineCard(g, 8, ny, w - 16, 20, n);
                ny += 22;
            }
        }
    }

    // ======================== 6x2 (768x256) Wide Ticker ========================

    private static void render6x2(Graphics2D g, RenderSnapshot snap) {
        int w = 768;
        int h = 256;
        drawStoneBezel(g, 0, 0, w, h, 4);
        InstrumentView sel = snap.featured();

        // Top Spruce Header (y=4..30)
        drawWoodHeader(g, 4, 4, w - 8, 26);
        g.setFont(font(14, true));
        g.setColor(WOOD_TEXT);
        g.drawString("ふぐ証券 ライブボード", 10, 22);
        drawRegimeBadge(g, 178, 8, 62, 18, snap.regime());

        NewsView latest = snap.news().isEmpty() ? null : snap.news().get(0);
        if (latest != null) {
            g.setFont(font(11, false));
            g.setColor(GOLD_BRIGHT);
            String newsStr = "[" + latest.categoryLabel() + "] " + latest.headline();
            drawTextEllipsis(g, newsStr, 248, 21, 370);
        }
        g.setFont(font(10, false));
        g.setColor(WOOD_MUTED);
        drawRightText(g, CLOCK_FMT.format(Instant.ofEpochMilli(snap.nowMs())) + " JST", w - 10, 21);

        // Left Pane: Featured Chart (x=4..304, w=300, y=33..251, h=218)
        int lx = 4;
        int lw = 300;
        int bodyY = 33;
        int bodyH = h - bodyY - 4;
        if (sel != null) {
            int cy = bodyY;
            drawParchmentBox(g, lx, cy, lw, 26);
            g.setFont(font(12, true));
            g.setColor(INK_DARK);
            drawTextEllipsis(g, sel.name() + " (" + sel.id() + ")", lx + 7, cy + 17, 148);
            g.setFont(font(11, true));
            String chg6 = sel.changeText();
            int chg6W = g.getFontMetrics().stringWidth(chg6);
            g.setColor(changeColorLight(sel));
            drawRightText(g, chg6, lx + lw - 7, cy + 17);
            g.setFont(font(12, true));
            g.setColor(INK_DARK);
            drawRightText(g, sel.priceText(), lx + lw - 12 - chg6W, cy + 17);
            cy += 28;

            if (sel.fx()) {
                drawFxComplianceBoxCompact(g, lx, cy, lw, 30, sel);
                cy += 32;
            }
            drawChartArea(g, lx, cy, lw, (bodyY + bodyH) - cy, sel, snap.candles(), snap.timeframe(), snap.chartStyle(), false);
        }

        // Right Pane: 2-Column 11-Instrument Live Grid + 12th Info Cell (x=309..764, w=455)
        int rx = 309;
        int rw = w - rx - 4;
        drawWellFrame(g, rx, bodyY, rw, bodyH);
        int colGap = 4;
        int colW = (rw - 8 - colGap) / 2;
        int rowH = 33;
        int rowGap = 2;
        for (int i = 0; i < 12; i++) {
            int col = i / 6;
            int row = i % 6;
            int cx = rx + 4 + col * (colW + colGap);
            int cy = bodyY + 4 + row * (rowH + rowGap);
            if (i < snap.instruments().size()) {
                InstrumentView inst = snap.instruments().get(i);
                boolean selected = sel != null && sel.id().equals(inst.id());
                drawInstrumentRow(g, cx, cy, colW, rowH, inst, selected, true);
            } else {
                // 12th slot: Quick Info / Earnings & Top-Holder / Controls Card
                drawParchmentBox(g, cx, cy, colW, rowH);
                g.setFont(font(10, true));
                g.setColor(GOLD_INK);
                String line1 = !snap.earningsBanner().isBlank() && (sel == null || !sel.fx())
                        ? "★ " + snap.earningsBanner()
                        : "日次配当 毎日02:00 / 右クリックで /kabu";
                drawTextEllipsis(g, line1, cx + 6, cy + 13, colW - 12);
                g.setFont(font(9, false));
                g.setColor(INK_MUTED);
                String line2;
                if (!snap.featuredTopHolder().isBlank() && (sel == null || !sel.fx())) {
                    line2 = "筆頭株主: " + snap.featuredTopHolder() + " · /kabu perk";
                } else {
                    line2 = snap.autoCycle() ? "自動巡回中 · Shift+右で銘柄固定" : "銘柄固定中 · Shift+右で切替";
                }
                drawTextEllipsis(g, line2, cx + 6, cy + 26, colW - 12);
            }
        }
    }

    // ======================== 2x6 (256x768) Vertical Tower ========================

    private static void render2x6(Graphics2D g, RenderSnapshot snap) {
        int w = 256;
        int h = 768;
        drawStoneBezel(g, 0, 0, w, h, 4);
        InstrumentView sel = snap.featured();

        // Header (y=4..32)
        drawWoodHeader(g, 4, 4, w - 8, 28);
        g.setFont(font(13, true));
        g.setColor(WOOD_TEXT);
        g.drawString("ふぐ証券ボード", 9, 22);
        drawRegimeBadge(g, 118, 9, 54, 18, snap.regime());
        g.setFont(font(10, false));
        g.setColor(WOOD_MUTED);
        drawRightText(g, TIME_HM.format(Instant.ofEpochMilli(snap.nowMs())), w - 9, 22);

        // Top Featured Chart (y=35..248)
        int cy = 35;
        if (sel != null) {
            drawParchmentBox(g, 4, cy, w - 8, 26);
            g.setFont(font(11, true));
            String chg26 = sel.changeText();
            int chg26W = g.getFontMetrics().stringWidth(chg26);
            g.setColor(changeColorLight(sel));
            drawRightText(g, chg26, w - 9, cy + 17);
            g.setFont(font(12, true));
            String price26 = sel.priceText();
            int price26W = g.getFontMetrics().stringWidth(price26);
            g.setColor(INK_DARK);
            drawRightText(g, price26, w - 14 - chg26W, cy + 17);
            int titleMaxW = Math.max(60, w - 26 - chg26W - price26W);
            g.setFont(font(12, true));
            g.setColor(INK_DARK);
            drawTextEllipsis(g, sel.name() + " (" + sel.id() + ")", 9, cy + 17, titleMaxW);
            cy += 28;
            if (sel.fx()) {
                drawFxComplianceBoxCompact(g, 4, cy, w - 8, 30, sel);
                cy += 32;
            }
            drawChartArea(g, 4, cy, w - 8, 248 - cy, sel, snap.candles(), snap.timeframe(), snap.chartStyle(), false);
        }

        // Middle All 11 Instruments Tower (y=252..646)
        int listY = 252;
        int listH = 394;
        drawWellFrame(g, 4, listY, w - 8, listH);
        g.setColor(WOOD_BG);
        g.fillRect(5, listY + 1, w - 10, 18);
        g.setFont(font(11, true));
        g.setColor(WOOD_TEXT);
        g.drawString("全11銘柄 リアルタイム相場", 10, listY + 14);
        int ry = listY + 21;
        int rowH = 32;
        for (int i = 0; i < snap.instruments().size() && i < 11; i++) {
            InstrumentView inst = snap.instruments().get(i);
            boolean selected = sel != null && sel.id().equals(inst.id());
            drawInstrumentRow(g, 7, ry, w - 14, rowH, inst, selected, true);
            ry += rowH + 2;
        }

        // Bottom NEWS Cards (y=650..763)
        int newsY = 650;
        int newsH = h - newsY - 4;
        drawWellFrame(g, 4, newsY, w - 8, newsH);
        g.setColor(WOOD_BG);
        g.fillRect(5, newsY + 1, w - 10, 18);
        g.setFont(font(11, true));
        g.setColor(WOOD_TEXT);
        g.drawString("最新 市場NEWS", 10, newsY + 14);
        int ny = newsY + 21;
        if (snap.news().isEmpty()) {
            g.setFont(font(10, false));
            g.setColor(INK_DARK);
            g.drawString("まだ市場NEWSはありません", 10, ny + 18);
        } else {
            for (int i = 0; i < Math.min(3, snap.news().size()); i++) {
                NewsView n = snap.news().get(i);
                drawParchmentBox(g, 7, ny, w - 14, 28);
                g.setColor(newsCategoryColorLight(n.category(), n.deltaBps()));
                g.fillRect(8, ny + 1, 3, 26);
                g.setFont(font(9, true));
                drawTextEllipsis(g, "[" + n.categoryLabel() + "] " + n.timeText(), 14, ny + 11, w - 26);
                g.setFont(font(10, false));
                g.setColor(INK_DARK);
                drawTextEllipsis(g, n.headline(), 14, ny + 24, w - 26);
                ny += 30;
            }
        }
    }

    // ======================== Shared Building Blocks ========================

    private static void drawInstrumentRow(
            Graphics2D g, int x, int y, int w, int h, InstrumentView inst, boolean selected, boolean showFxOfficial) {
        g.setColor(selected ? PARCHMENT_SEL : ROW_BG);
        g.fillRect(x, y, w, h);
        g.setColor(selected ? GOLD_INK : STONE_SHADOW);
        g.drawRect(x, y, w - 1, h - 1);
        if (selected) {
            g.setColor(GOLD_BRIGHT);
            g.fillRect(x + 1, y + 1, 3, h - 2);
        } else if (inst.fx()) {
            g.setColor(FX_INK);
            g.fillRect(x + 1, y + 1, 2, h - 2);
        }

        String priceStr = inst.priceText();
        String chgStr = inst.changeText();
        g.setFont(font(11, true));
        int priceW = g.getFontMetrics().stringWidth(priceStr);
        g.setFont(font(10, true));
        int chgW = g.getFontMetrics().stringWidth(chgStr);
        int rightColW = Math.max(priceW, chgW) + 8;
        int nameMaxW = Math.max(36, w - rightColW - 10);

        g.setFont(font(11, true));
        g.setColor(INK_DARK);
        drawTextEllipsis(g, inst.name(), x + 6, y + 13, nameMaxW);

        g.setFont(font(9, false));
        g.setColor(inst.fx() ? FX_INK : INK_MUTED);
        String sub;
        if (inst.fx()) {
            sub = showFxOfficial && !inst.officialToken().isBlank()
                    ? inst.id() + " 公表" + inst.officialToken()
                    : inst.id() + " (実為替)";
        } else {
            sub = inst.sectorLabel();
        }
        drawTextEllipsis(g, sub, x + 6, y + h - 5, nameMaxW);

        g.setFont(font(11, true));
        g.setColor(GOLD_INK);
        drawRightText(g, priceStr, x + w - 5, y + 13);

        g.setFont(font(10, true));
        g.setColor(changeColorLight(inst));
        drawRightText(g, chgStr, x + w - 5, y + h - 5);
    }

    private static void drawFxComplianceBox(Graphics2D g, int x, int y, int w, int h, InstrumentView fx) {
        drawParchmentBox(g, x, y, w, h);
        g.setColor(FX_INK);
        g.fillRect(x + 1, y + 1, 3, h - 2);
        g.setFont(font(10, true));
        g.setColor(FX_INK);
        String off = "公表値: " + (fx.officialToken().isBlank() ? "更新待" : fx.officialToken())
                + (fx.officialDate().isBlank() ? "" : " (観測日 " + fx.officialDate() + ")");
        drawTextEllipsis(g, off, x + 8, y + 13, w - 14);
        g.setFont(font(10, true));
        g.setColor(INK_DARK);
        drawTextEllipsis(g, "遊び用価格: " + fx.priceText(), x + 8, y + 27, w - 14);
        g.setFont(font(9, false));
        g.setColor(INK_MUTED);
        drawTextEllipsis(g, fx.creditLabel() + " | 現実の為替取引ではありません", x + 8, y + 40, w - 14);
    }

    private static void drawFxComplianceBoxCompact(Graphics2D g, int x, int y, int w, int h, InstrumentView fx) {
        drawParchmentBox(g, x, y, w, h);
        g.setColor(FX_INK);
        g.fillRect(x + 1, y + 1, 3, h - 2);
        g.setFont(font(9, true));
        String playPart = "遊び用 " + fx.priceText();
        int playW = g.getFontMetrics().stringWidth(playPart);
        g.setColor(INK_DARK);
        drawRightText(g, playPart, x + w - 6, y + 12);
        g.setColor(FX_INK);
        String off = "公表 " + (fx.officialToken().isBlank() ? "更新待" : fx.officialToken())
                + (fx.officialDate().isBlank() ? "" : " (" + fx.officialDate() + ")");
        drawTextEllipsis(g, off, x + 7, y + 12, Math.max(50, w - 18 - playW));
        g.setFont(font(9, false));
        g.setColor(INK_MUTED);
        drawTextEllipsis(g, fx.creditLabel() + " | 現実の為替取引ではありません", x + 7, y + 25, w - 12);
    }

    private static void drawNewsLineCard(Graphics2D g, int x, int y, int w, int h, NewsView n) {
        drawParchmentBox(g, x, y, w, h);
        g.setColor(newsCategoryColorLight(n.category(), n.deltaBps()));
        g.fillRect(x + 1, y + 1, 3, h - 2);
        g.setFont(font(10, true));
        String prefix = "[" + n.categoryLabel() + "] " + n.timeText() + " ";
        int pw = g.getFontMetrics().stringWidth(prefix);
        g.drawString(prefix, x + 7, y + 14);
        g.setFont(font(10, false));
        g.setColor(INK_DARK);
        String body = n.detail().isBlank() ? n.headline() : n.headline() + " — " + n.detail();
        drawTextEllipsis(g, body, x + 7 + pw, y + 14, Math.max(40, w - 14 - pw));
    }

    private static void drawChartArea(
            Graphics2D g,
            int x,
            int y,
            int w,
            int h,
            InstrumentView sel,
            List<CandleView> rawCandles,
            String timeframe,
            String chartStyle,
            boolean compact1x1) {
        g.setColor(CHART_BG);
        g.fillRect(x, y, w, h);
        g.setColor(CHART_BORDER);
        g.drawRect(x, y, w - 1, h - 1);

        if (rawCandles.isEmpty()) {
            g.setFont(font(compact1x1 ? 9 : 11, false));
            g.setColor(CHART_AXIS);
            String msg = "チャートデータ収集中...";
            int mw = g.getFontMetrics().stringWidth(msg);
            g.drawString(msg, x + Math.max(4, (w - mw) / 2), y + h / 2 + 4);
            return;
        }

        int maxBars = compact1x1 ? 16 : Math.max(12, Math.min(44, (w - 46) / 6));
        List<CandleView> candles =
                rawCandles.size() > maxBars
                        ? rawCandles.subList(rawCandles.size() - maxBars, rawCandles.size())
                        : rawCandles;

        long minVal = Long.MAX_VALUE;
        long maxVal = Long.MIN_VALUE;
        long maxVol = 0L;
        for (CandleView c : candles) {
            long lo = Math.min(Math.min(c.openMinor(), c.closeMinor()), c.lowMinor());
            long hi = Math.max(Math.max(c.openMinor(), c.closeMinor()), c.highMinor());
            if (lo < minVal) {
                minVal = lo;
            }
            if (hi > maxVal) {
                maxVal = hi;
            }
            if (c.volumeMinor() > maxVol) {
                maxVol = c.volumeMinor();
            }
        }
        if (minVal == maxVal) {
            long pad = Math.max(50L, Math.abs(minVal) / 50L);
            minVal = Math.max(1L, minVal - pad);
            maxVal = maxVal + pad;
        } else {
            long pad = Math.max(10L, (maxVal - minVal) / 12L);
            minVal = Math.max(1L, minVal - pad);
            maxVal = maxVal + pad;
        }

        int topHeaderH = compact1x1 ? 5 : 18;
        int axisRightW = compact1x1 ? 30 : 44;
        int axisBottomH = compact1x1 ? 10 : 15;
        int plotX = x + 4;
        int plotY = y + topHeaderH + 3;
        int plotW = Math.max(24, w - axisRightW - 8);
        int plotH = Math.max(18, h - topHeaderH - axisBottomH - 7);
        int volH = (!compact1x1 && maxVol > 0L && plotH >= 60) ? Math.min(20, plotH / 5) : 0;
        int pricePlotH = plotH - volH;

        // OHLC mini header on non-1x1 charts
        if (!compact1x1) {
            CandleView last = candles.get(candles.size() - 1);
            g.setFont(font(9, false));
            g.setColor(CHART_AXIS);
            String ohlc = "始" + formatCompact(last.openMinor())
                    + " 高" + formatCompact(last.highMinor())
                    + " 安" + formatCompact(last.lowMinor())
                    + " 終" + formatCompact(last.closeMinor());
            drawTextEllipsis(g, ohlc, x + 5, y + 11, w - 58);
            g.setColor(GOLD_BRIGHT);
            String badge = (sel.fx() ? "1d" : timeframe) + " " + ("line".equals(chartStyle) ? "折れ線" : "足");
            drawRightText(g, badge, x + w - 5, y + 11);
        }

        // Horizontal gridlines & Y-axis labels
        int gridRows = compact1x1 ? 2 : 3;
        g.setFont(font(9, false));
        for (int i = 0; i <= gridRows; i++) {
            int gy = plotY + (pricePlotH * i) / gridRows;
            g.setColor(CHART_GRID);
            g.drawLine(plotX, gy, plotX + plotW, gy);
            if (!compact1x1 || i == 0 || i == gridRows) {
                long val = maxVal - ((maxVal - minVal) * i) / gridRows;
                g.setColor(CHART_AXIS);
                drawRightText(g, formatCompact(val), x + w - 3, Math.min(y + h - axisBottomH, gy + 4));
            }
        }

        int n = candles.size();
        boolean lineMode = "line".equals(chartStyle);

        // Volume bars
        if (volH > 0 && maxVol > 0L) {
            int volBaseY = plotY + plotH;
            for (int i = 0; i < n; i++) {
                long v = candles.get(i).volumeMinor();
                if (v <= 0L) {
                    continue;
                }
                int vh = Math.max(1, (int) Math.round((v * (double) (volH - 2)) / maxVol));
                int cx = barCenterX(plotX, plotW, i, n);
                int bw = Math.max(1, (plotW / Math.max(1, n)) - 2);
                g.setColor(CHART_VOL);
                g.fillRect(cx - bw / 2, volBaseY - vh, Math.max(1, bw), vh);
            }
        }

        if (lineMode || n == 1) {
            int[] xs = new int[n];
            int[] ys = new int[n];
            for (int i = 0; i < n; i++) {
                xs[i] = barCenterX(plotX, plotW, i, n);
                ys[i] = priceToY(candles.get(i).closeMinor(), minVal, maxVal, plotY, pricePlotH);
            }
            if (n >= 2) {
                Polygon area = new Polygon();
                area.addPoint(xs[0], plotY + pricePlotH);
                for (int i = 0; i < n; i++) {
                    area.addPoint(xs[i], ys[i]);
                }
                area.addPoint(xs[n - 1], plotY + pricePlotH);
                g.setColor(LINE_FILL);
                g.fillPolygon(area);

                Color lineCol = sel.fx() ? FX_BRIGHT : (sel.changeBps() < 0 ? DOWN_BRIGHT : GOLD_BRIGHT);
                g.setColor(lineCol);
                g.setStroke(new BasicStroke(compact1x1 ? 1.5f : 2.0f));
                for (int i = 1; i < n; i++) {
                    g.drawLine(xs[i - 1], ys[i - 1], xs[i], ys[i]);
                }
                g.setStroke(new BasicStroke(1.0f));
            } else {
                g.setColor(GOLD_BRIGHT);
                g.fillRect(xs[0] - 2, ys[0] - 2, 4, 4);
            }
        } else {
            int step = Math.max(2, plotW / n);
            int bodyW = Math.max(2, Math.min(10, step - 2));
            for (int i = 0; i < n; i++) {
                CandleView c = candles.get(i);
                int cx = barCenterX(plotX, plotW, i, n);
                int yH = priceToY(c.highMinor(), minVal, maxVal, plotY, pricePlotH);
                int yL = priceToY(c.lowMinor(), minVal, maxVal, plotY, pricePlotH);
                int yO = priceToY(c.openMinor(), minVal, maxVal, plotY, pricePlotH);
                int yC = priceToY(c.closeMinor(), minVal, maxVal, plotY, pricePlotH);
                boolean up = c.closeMinor() >= c.openMinor();
                Color col = up ? UP_BRIGHT : DOWN_BRIGHT;
                g.setColor(col);
                g.drawLine(cx, yH, cx, yL);
                int top = Math.min(yO, yC);
                int bh = Math.max(1, Math.abs(yC - yO));
                g.fillRect(cx - bodyW / 2, top, bodyW, bh);
            }
        }

        // Bottom X-axis time/date labels
        g.setFont(font(9, false));
        g.setColor(CHART_AXIS);
        int labelY = y + h - 3;
        if (compact1x1) {
            String foot = sel.fx() ? "非現実為替" : formatBucketLabel(candles.get(0).bucketStartMs(), sel.fx() || "1d".equals(timeframe));
            g.drawString(foot, plotX, labelY);
            drawRightText(g, formatBucketLabel(candles.get(n - 1).bucketStartMs(), sel.fx() || "1d".equals(timeframe)), plotX + plotW, labelY);
        } else {
            boolean dateFmt = sel.fx() || "1d".equals(timeframe);
            String firstLbl = formatBucketLabel(candles.get(0).bucketStartMs(), dateFmt);
            String lastLbl = formatBucketLabel(candles.get(n - 1).bucketStartMs(), dateFmt);
            g.drawString(firstLbl, plotX, labelY);
            if (n >= 5) {
                String midLbl = formatBucketLabel(candles.get(n / 2).bucketStartMs(), dateFmt);
                int mw = g.getFontMetrics().stringWidth(midLbl);
                g.drawString(midLbl, plotX + (plotW - mw) / 2, labelY);
            }
            drawRightText(g, lastLbl, plotX + plotW, labelY);
        }
    }

    private static int barCenterX(int plotX, int plotW, int index, int count) {
        if (count <= 1) {
            return plotX + plotW / 2;
        }
        return plotX + 3 + (int) Math.round((index * (double) (plotW - 6)) / (count - 1));
    }

    private static int priceToY(long val, long minVal, long maxVal, int plotY, int plotH) {
        double norm = (val - minVal) / (double) Math.max(1L, maxVal - minVal);
        norm = Math.max(0.0, Math.min(1.0, norm));
        return plotY + (int) Math.round((1.0 - norm) * (plotH - 2)) + 1;
    }

    private static String formatBucketLabel(long epochMs, boolean dateMode) {
        if (epochMs <= 0L) {
            return "--";
        }
        return (dateMode ? TIME_MD : TIME_HM).format(Instant.ofEpochMilli(epochMs));
    }

    private static void drawStoneBezel(Graphics2D g, int x, int y, int w, int h, int pad) {
        g.setColor(STONE_BG);
        g.fillRect(x, y, w, h);
        g.setColor(BORDER_DARK);
        g.drawRect(x, y, w - 1, h - 1);
        g.setColor(STONE_LIGHT);
        g.fillRect(x + 1, y + 1, w - 2, Math.max(1, pad - 2));
        g.fillRect(x + 1, y + 1, Math.max(1, pad - 2), h - 2);
        g.setColor(STONE_SHADOW);
        g.fillRect(x + 1, y + h - Math.max(2, pad - 1), w - 2, Math.max(1, pad - 2));
        g.fillRect(x + w - Math.max(2, pad - 1), y + 1, Math.max(1, pad - 2), h - 2);
    }

    private static void drawWoodHeader(Graphics2D g, int x, int y, int w, int h) {
        g.setColor(WOOD_BG);
        g.fillRect(x, y, w, h);
        g.setColor(WOOD_DARK);
        g.drawRect(x, y, w - 1, h - 1);
        g.setColor(new Color(0x63, 0x48, 0x31));
        g.drawLine(x + 1, y + 1, x + w - 2, y + 1);
    }

    private static void drawParchmentBox(Graphics2D g, int x, int y, int w, int h) {
        g.setColor(PARCHMENT_BG);
        g.fillRect(x, y, w, h);
        g.setColor(PARCHMENT_BORDER);
        g.drawRect(x, y, w - 1, h - 1);
    }

    private static void drawWellFrame(Graphics2D g, int x, int y, int w, int h) {
        g.setColor(WELL_STONE);
        g.fillRect(x, y, w, h);
        g.setColor(STONE_SHADOW);
        g.drawRect(x, y, w - 1, h - 1);
    }

    private static void drawRegimeBadge(Graphics2D g, int x, int y, int w, int h, MarketRegime regime) {
        Color bg = switch (regime) {
            case BULL -> REGIME_BULL;
            case BEAR -> REGIME_BEAR;
            default -> REGIME_NORMAL;
        };
        g.setColor(bg);
        g.fillRect(x, y, w, h);
        g.setColor(WOOD_DARK);
        g.drawRect(x, y, w - 1, h - 1);
        String lbl = w >= 54 ? "相場:" + regimeShort(regime) : regimeShort(regime);
        g.setFont(font(10, true));
        g.setColor(WOOD_TEXT);
        int tw = g.getFontMetrics().stringWidth(lbl);
        g.drawString(lbl, x + Math.max(2, (w - tw) / 2), y + h - 4);
    }

    private static void drawCenteredEmpty(Graphics2D g, int x, int y, int w, int h) {
        g.setColor(CHART_BG);
        g.fillRect(x, y, w, h);
        g.setFont(font(11, false));
        g.setColor(CHART_AXIS);
        String msg = "相場データ準備中";
        int mw = g.getFontMetrics().stringWidth(msg);
        g.drawString(msg, x + Math.max(4, (w - mw) / 2), y + h / 2 + 4);
    }

    private static Color changeColorLight(InstrumentView inst) {
        if (inst.halted()) {
            return DOWN_INK;
        }
        if (inst.changeBps() > 0) {
            return UP_INK;
        }
        if (inst.changeBps() < 0) {
            return DOWN_INK;
        }
        return INK_MUTED;
    }

    private static void drawStockSpotlightBar(
            Graphics2D g, int x, int y, int w, int h, String topHolder, String earningsBanner) {
        drawParchmentBox(g, x, y, w, h);
        g.setColor(GOLD_INK);
        g.fillRect(x + 1, y + 1, 3, h - 2);
        boolean hasHolder = topHolder != null && !topHolder.isBlank();
        boolean hasEarn = earningsBanner != null && !earningsBanner.isBlank();
        int baseline = y + 15;
        if (hasHolder && hasEarn) {
            g.setFont(font(10, true));
            g.setColor(GOLD_INK);
            drawTextEllipsis(g, "筆頭: " + topHolder, x + 8, baseline, 118);
            g.setFont(font(10, false));
            g.setColor(INK_DARK);
            drawTextEllipsis(g, "★ " + earningsBanner, x + 130, baseline, w - 136);
        } else if (hasHolder) {
            g.setFont(font(10, true));
            g.setColor(GOLD_INK);
            drawTextEllipsis(g, "筆頭株主: " + topHolder, x + 8, baseline, w - 98);
            g.setFont(font(9, false));
            g.setColor(INK_MUTED);
            drawRightText(g, "/kabu perk 優待", x + w - 8, baseline);
        } else if (hasEarn) {
            g.setFont(font(10, true));
            g.setColor(GOLD_INK);
            drawTextEllipsis(g, "★ " + earningsBanner, x + 8, baseline, w - 16);
        }
    }

    private static Color newsCategoryColorLight(String cat, int deltaBps) {
        if (cat == null) {
            return GOLD_INK;
        }
        return switch (cat.toUpperCase(Locale.ROOT)) {
            case "FX" -> FX_INK;
            case "DIVIDEND" -> UP_INK;
            case "EARNINGS" -> GOLD_INK;
            case "BAND_HALT", "FX_HALT" -> DOWN_INK;
            case "MOVE" -> deltaBps >= 0 ? UP_INK : DOWN_INK;
            default -> GOLD_INK;
        };
    }

    private static InstrumentView findExtreme(List<InstrumentView> list, boolean highest) {
        InstrumentView best = null;
        for (InstrumentView v : list) {
            if (v.fx()) {
                continue;
            }
            if (best == null
                    || (highest && v.changeBps() > best.changeBps())
                    || (!highest && v.changeBps() < best.changeBps())) {
                best = v;
            }
        }
        return best;
    }

    private static String regimeShort(MarketRegime regime) {
        return switch (regime) {
            case BULL -> "好況";
            case BEAR -> "不況";
            default -> "平常";
        };
    }

    private static String shortCredit(String credit) {
        if (credit == null) {
            return "";
        }
        if (credit.contains("日本銀行")) {
            return "日銀";
        }
        if (credit.contains("ECB")) {
            return "ECB";
        }
        return credit;
    }

    static String formatCoins(long minor) {
        long abs = Math.abs(minor);
        long whole = abs / 100L;
        long frac = abs % 100L;
        String sign = minor < 0L ? "-" : "";
        if (frac == 0L) {
            return sign + String.format(Locale.US, "¥%,d", whole);
        }
        return sign + String.format(Locale.US, "¥%,d.%02d", whole, frac);
    }

    static String formatCompact(long minor) {
        long whole = minor / 100L;
        long frac = Math.abs(minor % 100L);
        if (Math.abs(whole) >= 1000L || frac == 0L) {
            return String.format(Locale.US, "%,d", whole);
        }
        return String.format(Locale.US, "%,d.%02d", whole, frac);
    }

    private static void drawRightText(Graphics2D g, String text, int rightX, int baselineY) {
        if (text == null || text.isEmpty()) {
            return;
        }
        int tw = g.getFontMetrics().stringWidth(text);
        g.drawString(text, rightX - tw, baselineY);
    }

    private static void drawTextEllipsis(Graphics2D g, String text, int x, int baselineY, int maxWidth) {
        if (text == null || text.isEmpty() || maxWidth <= 8) {
            return;
        }
        FontMetrics fm = g.getFontMetrics();
        if (fm.stringWidth(text) <= maxWidth) {
            g.drawString(text, x, baselineY);
            return;
        }
        String ell = "…";
        int ellW = fm.stringWidth(ell);
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (fm.stringWidth(sb.toString() + ch) + ellW > maxWidth) {
                break;
            }
            sb.append(ch);
        }
        g.drawString(sb.append(ell).toString(), x, baselineY);
    }

    private static Font font(int size, boolean bold) {
        return new Font(FONT_FAMILY, bold ? Font.BOLD : Font.PLAIN, size);
    }

    private static String resolveJapaneseFontFamily() {
        try {
            String[] avail = GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames(Locale.ROOT);
            Set<String> set = Set.of(avail);
            for (String candidate : List.of("Meiryo", "Yu Gothic UI", "Yu Gothic", "MS Gothic", "BIZ UDGothic", "Noto Sans CJK JP")) {
                if (set.contains(candidate)) {
                    return candidate;
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
        }
        return Font.SANS_SERIF;
    }
}
