package dev.fugu.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.market.MarketBoardRenderer.CandleView;
import dev.fugu.market.MarketBoardRenderer.InstrumentView;
import dev.fugu.market.MarketBoardRenderer.NewsView;
import dev.fugu.market.MarketBoardRenderer.RenderSnapshot;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class MarketBoardRendererTest {
    private static final long BASE_NOW = 1_796_518_800_000L; // 2026-12-06 10:00 JST

    @Test
    void rendersAndQuantizesAllFiveSizesForFictionAndFx() throws IOException {
        RenderSnapshot fuguCandle = sampleSnapshot("FUGU", "10m", "candle", false);
        RenderSnapshot fuguLine = sampleSnapshot("FUGU", "1h", "line", true);
        RenderSnapshot usdJpy = sampleSnapshot("USDJPY", "1d", "candle", false);
        RenderSnapshot eurUsd = sampleSnapshot("EURUSD", "1d", "line", false);

        boolean export = Boolean.getBoolean("fugu.market.exportBoardPreviews") || "1".equals(System.getenv("FUGU_EXPORT_BOARD_PREVIEWS"));
        Path exportDir = Path.of("..", "docs", "audits", "2026-12-06-B-166-evidence-shots").normalize();
        if (export) {
            Files.createDirectories(exportDir);
        }

        verifyAndMaybeExport(MarketBoardSize.SIZE_1X1, fuguCandle, export ? exportDir.resolve("preview-1x1-fugu.png") : null);
        verifyAndMaybeExport(MarketBoardSize.SIZE_1X1, usdJpy, export ? exportDir.resolve("preview-1x1-usdjpy.png") : null);
        verifyAndMaybeExport(MarketBoardSize.SIZE_2X2, fuguCandle, export ? exportDir.resolve("preview-2x2-fugu-candle.png") : null);
        verifyAndMaybeExport(MarketBoardSize.SIZE_2X2, fuguLine, export ? exportDir.resolve("preview-2x2-fugu-line.png") : null);
        verifyAndMaybeExport(MarketBoardSize.SIZE_4X4, fuguCandle, export ? exportDir.resolve("preview-4x4-fugu.png") : null);
        verifyAndMaybeExport(MarketBoardSize.SIZE_4X4, usdJpy, export ? exportDir.resolve("preview-4x4-usdjpy.png") : null);
        verifyAndMaybeExport(MarketBoardSize.SIZE_6X2, fuguCandle, export ? exportDir.resolve("preview-6x2-fugu.png") : null);
        verifyAndMaybeExport(MarketBoardSize.SIZE_2X6, eurUsd, export ? exportDir.resolve("preview-2x6-eurusd.png") : null);
    }

    @Test
    void rendersB179SpotlightTopHolderAndEarningsBannerCleanly() throws IOException {
        RenderSnapshot base = sampleSnapshot("FUGU", "10m", "candle", false);
        List<NewsView> earningsNews = new ArrayList<>();
        earningsNews.add(new NewsView("EARNINGS", "決算", "10:00", "ふぐ水産がまもなく決算発表（強気観測）", "業績好調の兆し / あと 3 tick", 0));
        earningsNews.addAll(base.news());
        RenderSnapshot spotlight = new RenderSnapshot(
                base.nowMs(),
                base.regime(),
                base.instruments(),
                base.featuredId(),
                base.timeframe(),
                base.chartStyle(),
                base.autoCycle(),
                base.candles(),
                earningsNews,
                "SteveInvestor",
                "決算予告: ふぐ水産 (強気観測)");

        boolean export = Boolean.getBoolean("fugu.market.exportB179Previews") || "1".equals(System.getenv("FUGU_EXPORT_B179_PREVIEWS"));
        Path exportDir = Path.of("..", "docs", "audits", "2026-12-06-B-179-evidence-shots").normalize();
        if (export) {
            Files.createDirectories(exportDir);
        }
        verifyAndMaybeExport(MarketBoardSize.SIZE_4X4, spotlight, export ? exportDir.resolve("preview-4x4-spotlight.png") : null);
        verifyAndMaybeExport(MarketBoardSize.SIZE_6X2, spotlight, export ? exportDir.resolve("preview-6x2-spotlight.png") : null);
    }

    private static void verifyAndMaybeExport(MarketBoardSize size, RenderSnapshot snap, Path outPath) throws IOException {
        BufferedImage raw = MarketBoardRenderer.render(size, snap);
        assertEquals(size.pixelWidth(), raw.getWidth());
        assertEquals(size.pixelHeight(), raw.getHeight());

        byte[][] tiles = MarketMapPalette.quantizeTiles(raw, size.width(), size.height());
        assertEquals(size.tileCount(), tiles.length);
        Set<Byte> uniqueColors = new HashSet<>();
        for (byte[] tile : tiles) {
            assertEquals(MarketBoardSize.TILE_PIXELS * MarketBoardSize.TILE_PIXELS, tile.length);
            for (byte b : tile) {
                uniqueColors.add(b);
            }
        }
        assertTrue(uniqueColors.size() >= 8, "board " + size + " must have rich non-blank quantized content");

        BufferedImage quantized = MarketMapPalette.reconstructPreview(tiles, size.width(), size.height());
        assertEquals(size.pixelWidth(), quantized.getWidth());
        assertEquals(size.pixelHeight(), quantized.getHeight());
        if (outPath != null) {
            ImageIO.write(quantized, "PNG", outPath.toFile());
        }
    }

    private static RenderSnapshot sampleSnapshot(String featuredId, String tf, String style, boolean autoCycle) {
        List<InstrumentView> instruments = List.of(
                new InstrumentView("USDJPY", "ドル円", "為替", true, 10_320L, 145, false, "154.82", "2026-12-05", MarketTexts.creditBoj()),
                new InstrumentView("EURJPY", "ユーロ円", "為替", true, 9_880L, -62, false, "164.15", "2026-12-05", MarketTexts.creditEcb()),
                new InstrumentView("FUGU", "ふぐ水産", "食料・水産", false, 11_850L, 420, false, "", "", MarketTexts.fiction()),
                new InstrumentView("SAKURA", "さくら鉄道", "交通・運輸", false, 10_640L, 185, false, "", "", MarketTexts.fiction()),
                new InstrumentView("NEON", "ねおん電機", "資源・電機", false, 9_420L, -230, false, "", "", MarketTexts.fiction()),
                new InstrumentView("MOCHI", "もち農場", "食料・水産", false, 10_120L, 45, false, "", "", MarketTexts.fiction()),
                new InstrumentView("YAMA", "やま鉱山", "資源・電機", false, 12_450L, 610, false, "", "", MarketTexts.fiction()),
                new InstrumentView("TSUKI", "つき醸造", "醸造・観測", false, 9_750L, -110, false, "", "", MarketTexts.fiction()),
                new InstrumentView("KAZE", "かぜ運輸", "交通・運輸", false, 10_890L, 260, false, "", "", MarketTexts.fiction()),
                new InstrumentView("HOSHI", "ほし観測", "醸造・観測", false, 8_960L, -340, false, "", "", MarketTexts.fiction()),
                new InstrumentView("EURUSD", "ユーロドル", "為替", true, 10_180L, 95, false, "1.0642", "2026-12-05", MarketTexts.creditEcb()));

        long targetClose = 11_850L;
        boolean isFxFeatured = false;
        for (InstrumentView v : instruments) {
            if (v.id().equalsIgnoreCase(featuredId)) {
                targetClose = v.unitMinor();
                isFxFeatured = v.fx();
                break;
            }
        }
        List<CandleView> candles = new ArrayList<>();
        long step = "1d".equals(tf) ? 86_400_000L : ("1h".equals(tf) ? 3_600_000L : 600_000L);
        int[] offsets = isFxFeatured
                ? new int[] {
                    -220, -195, -210, -175, -160, -180, -140, -155,
                    -120, -105, -115, -90, -75, -85, -60, -70,
                    -45, -35, -48, -25, -30, -15, -20, 0
                }
                : new int[] {
                    -1850, -1730, -1810, -1600, -1440, -1530, -1270, -1360,
                    -1230, -1070, -1160, -940, -800, -870, -610, -670,
                    -430, -290, -370, -160, -240, -70, -130, 0
                };
        long prev = targetClose + offsets[0] - (isFxFeatured ? 15L : 50L);
        for (int i = 0; i < offsets.length; i++) {
            long c = targetClose + offsets[i];
            long o = prev;
            long wickPad = isFxFeatured ? 22L : 90L;
            long hi = Math.max(o, c) + wickPad + (i % 3) * (isFxFeatured ? 8L : 40L);
            long lo = Math.min(o, c) - wickPad - (i % 2) * (isFxFeatured ? 7L : 35L);
            long vol = isFxFeatured ? 0L : (40_000L + (i % 5) * 28_000L);
            candles.add(new CandleView(BASE_NOW - (offsets.length - 1 - i) * step, o, hi, lo, c, vol));
            prev = c;
        }

        List<NewsView> news = List.of(
                new NewsView("MOVE", "急騰", "09:50", "ふぐ水産が +4.2% 上昇、漁獲需要が追い風", "出来高増加", 420),
                new NewsView("REGIME", "相場", "09:30", "相場局面が「好況」へ移行しました", "全銘柄に追い風", 0),
                new NewsView("FX", "為替", "09:00", "ドル円の新規公表値を反映（154.82）", "出所: 日本銀行", 145),
                new NewsView("MOVE", "急落", "08:40", "ほし観測が -3.4% 下落、利確売り優勢", "様子見ムード", -340));

        return new RenderSnapshot(
                BASE_NOW,
                MarketRegime.BULL,
                instruments,
                featuredId,
                tf,
                style,
                autoCycle,
                candles,
                news);
    }
}
