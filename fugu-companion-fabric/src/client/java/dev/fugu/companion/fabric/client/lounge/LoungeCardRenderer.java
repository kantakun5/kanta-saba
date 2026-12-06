package dev.fugu.companion.fabric.client.lounge;

import dev.fugu.companion.client.lounge.LoungeCardLayoutMath.Rect;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.McGuiChrome;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * Pure {@link GuiGraphicsExtractor} procedural card, chip stack, and mahogany-felt table renderer
 * adhering strictly to the non-neon {@code MINECRAFT-UI-DESIGN-SYSTEM.md} v2 pub-lounge aesthetic
 * with 1.0x crisp text.
 */
public final class LoungeCardRenderer {
    // Warm pub-lounge mahogany & brushed brass tokens
    public static final int MAHOGANY_DARK = 0xFF3E2414;
    public static final int MAHOGANY_MID = 0xFF5C361E;
    public static final int MAHOGANY_LIGHT = 0xFF7B4A2B;
    public static final int MAHOGANY_OUTLINE = 0xFF231309;
    public static final int BRASS_TRIM = 0xFFC9A44C;
    public static final int BRASS_DARK = 0xFF8C6E2E;
    public static final int IVORY_TEXT = 0xFFF6F1E3;
    public static final int IVORY_MUTED = 0xFFD9CFBA;
    public static final int LOUNGE_WELL_BG = 0xFF231D19;
    public static final int LOUNGE_WELL_SHADOW = 0xFF140F0C;
    public static final int LOUNGE_WELL_LIGHT = 0xFF6E5744;
    public static final int SAGE_EMERALD = 0xFF6DD48C;
    public static final int UNO_YELLOW_INK = 0xFF7A4E00;
    public static final int UNO_YELLOW_BUTTON = 0xFF8C5F08;

    // Card stock & highlight tokens
    public static final int CARD_IVORY = 0xFFFBF7EE;
    public static final int CARD_IVORY_INNER = 0xFFF2EBDC;
    public static final int CARD_BORDER = 0xFF2B2620;
    public static final int CARD_RED = 0xFFB91C1C;
    public static final int CARD_INK = 0xFF1F2937;
    public static final int CARD_GLOW_GOLD = 0xFFE8B93F;
    public static final int CARD_SELECT_EMERALD = 0xFF38B06E;
    public static final int CARD_ROYAL_FRAME = 0xFFC9A44C;

    // UNO satin matte colors (non-neon)
    public static final int UNO_WHITE_BORDER = 0xFFFAF8F2;
    public static final int UNO_RED = 0xFFC82828;
    public static final int UNO_BLUE = 0xFF1E5AA8;
    public static final int UNO_GREEN = 0xFF1E824C;
    public static final int UNO_YELLOW = 0xFFD49617;
    public static final int UNO_WILD = 0xFF23232A;

    // Card backs
    public static final int TRUMP_BACK_NAVY = 0xFF1B3358;
    public static final int TRUMP_BACK_DEEP = 0xFF12233E;
    public static final int UNO_BACK_BLACK = 0xFF1E1C22;

    // Clay poker chip colors
    public static final int CHIP_CRIMSON = 0xFFB52D2D;
    public static final int CHIP_BLUE = 0xFF265A9E;
    public static final int CHIP_EMERALD = 0xFF227A4B;
    public static final int CHIP_GOLD = 0xFFC9982E;
    public static final int CHIP_OBSIDIAN = 0xFF2B2A30;

    private LoungeCardRenderer() {}

    public enum CardKind {
        BACK,
        TRUMP,
        JOKER_RED,
        JOKER_BLACK,
        UNO
    }

    public record ParsedCard(
            CardKind kind,
            String rankText,
            String suitText,
            int accentColor,
            boolean royal,
            boolean wild) {
        public boolean isBack() {
            return kind == CardKind.BACK;
        }

        public boolean isUno() {
            return kind == CardKind.UNO;
        }

        public boolean isJoker() {
            return kind == CardKind.JOKER_RED || kind == CardKind.JOKER_BLACK;
        }
    }

    public record FeltPalette(int main, int deep, int weave, int line, String labelJp) {}

    public record ChipLayer(int fillColor, int count) {}

    public static FeltPalette feltPalette(String feltTheme) {
        String norm = feltTheme == null ? "" : feltTheme.trim().toUpperCase(Locale.ROOT);
        return switch (norm) {
            case "NAVY", "ROYAL_NAVY", "BLUE" ->
                    new FeltPalette(0xFF1D3557, 0xFF14253D, 0xFF24426B, 0xFFD4C59B, "ロイヤル紺");
            case "WINE", "RED", "BURGUNDY" ->
                    new FeltPalette(0xFF631D2B, 0xFF47131E, 0xFF752536, 0xFFE3D3B3, "ワインレッド");
            default -> new FeltPalette(0xFF1E5B3A, 0xFF16442B, 0xFF256D46, 0xFFD8BE7A, "クラシック緑");
        };
    }

    public static ParsedCard parseCard(String rawCode) {
        if (rawCode == null || rawCode.isBlank()) {
            return new ParsedCard(CardKind.BACK, "", "", TRUMP_BACK_NAVY, false, false);
        }
        String code = rawCode.trim().toUpperCase(Locale.ROOT);
        if ("BACK".equals(code)) {
            return new ParsedCard(CardKind.BACK, "", "", TRUMP_BACK_NAVY, false, false);
        }
        if ("JR".equals(code)) {
            return new ParsedCard(CardKind.JOKER_RED, "JK", "★", CARD_RED, true, false);
        }
        if ("JB".equals(code)) {
            return new ParsedCard(CardKind.JOKER_BLACK, "JK", "☆", CARD_INK, true, false);
        }
        if (code.startsWith("U:") && code.length() >= 4) {
            char c = code.charAt(2);
            String val = code.substring(3);
            int bg = unoColorArgb(String.valueOf(c));
            String sym = unoSymbol(val);
            boolean isWild = c == 'W' || "WD".equals(val) || "W4".equals(val);
            return new ParsedCard(CardKind.UNO, sym, "", bg, false, isWild);
        }
        if (code.length() >= 2) {
            char suitCh = code.charAt(0);
            String rankRaw = code.substring(1);
            String suitSym = suitSymbol(suitCh);
            if (!suitSym.isEmpty()) {
                String rank = "T".equals(rankRaw) ? "10" : rankRaw;
                int ink = (suitCh == 'H' || suitCh == 'D') ? CARD_RED : CARD_INK;
                boolean royal =
                        "J".equals(rank) || "Q".equals(rank) || "K".equals(rank) || "A".equals(rank);
                return new ParsedCard(CardKind.TRUMP, rank, suitSym, ink, royal, false);
            }
        }
        return new ParsedCard(CardKind.BACK, "", "", TRUMP_BACK_NAVY, false, false);
    }

    public static String suitSymbol(char suitCode) {
        return switch (Character.toUpperCase(suitCode)) {
            case 'S' -> "♠";
            case 'H' -> "♥";
            case 'D' -> "♦";
            case 'C' -> "♣";
            default -> "";
        };
    }

    public static String unoSymbol(String valueCode) {
        if (valueCode == null) {
            return "?";
        }
        return switch (valueCode.trim().toUpperCase(Locale.ROOT)) {
            case "SK" -> "⊘";
            case "RV" -> "⇄";
            case "D2" -> "+2";
            case "WD" -> "W";
            case "W4" -> "+4";
            default -> valueCode.trim().toUpperCase(Locale.ROOT);
        };
    }

    public static int unoColorArgb(String color) {
        if (color == null || color.isBlank()) {
            return UNO_WILD;
        }
        return switch (color.trim().toUpperCase(Locale.ROOT)) {
            case "R", "RED" -> UNO_RED;
            case "B", "BLUE" -> UNO_BLUE;
            case "G", "GREEN" -> UNO_GREEN;
            case "Y", "YELLOW" -> UNO_YELLOW;
            default -> UNO_WILD;
        };
    }

    public static String unoColorNameJp(String color) {
        if (color == null || color.isBlank()) {
            return "ワイルド";
        }
        return switch (color.trim().toUpperCase(Locale.ROOT)) {
            case "R", "RED" -> "赤";
            case "B", "BLUE" -> "青";
            case "G", "GREEN" -> "緑";
            case "Y", "YELLOW" -> "黄";
            default -> "ワイルド";
        };
    }

    public static String formatCardLabelJp(String rawCode) {
        if (rawCode == null || rawCode.isBlank()) {
            return "";
        }
        String code = rawCode.trim().toUpperCase(Locale.ROOT);
        if (code.startsWith("U:") && code.length() >= 4) {
            String colorJp = unoColorNameJp(String.valueOf(code.charAt(2)));
            String val = code.substring(3);
            return switch (val) {
                case "WD" -> "ワイルド";
                case "W4" -> "ワイルド+4";
                case "SK" -> colorJp + "スキップ";
                case "RV" -> colorJp + "リバース";
                case "D2" -> colorJp + "+2";
                default -> colorJp + val;
            };
        }
        ParsedCard card = parseCard(code);
        return switch (card.kind()) {
            case JOKER_RED -> "JOKER(赤)";
            case JOKER_BLACK -> "JOKER(黒)";
            case TRUMP -> card.suitText() + card.rankText();
            default -> rawCode;
        };
    }

    public static String furnitureTitleJp(String furnitureType) {
        String t = furnitureType == null ? "" : furnitureType.trim().toUpperCase(Locale.ROOT);
        return switch (t) {
            case "BILLIARDS" -> "ビリヤード台 ラウンジ";
            case "DARTS" -> "ダーツボード ラウンジ";
            case "POKER_TABLE" -> "ポーカーテーブル ラウンジ";
            case "ROULETTE_TABLE", "ROULETTE" -> "ルーレットテーブル";
            case "CARD_TABLE" -> "カードテーブル ラウンジ";
            default -> "ラウンジ テーブル";
        };
    }

    public static String gameLabelJp(String gameKey) {
        String g = gameKey == null ? "" : gameKey.trim().toUpperCase(Locale.ROOT);
        return switch (g) {
            case "EIGHT_BALL", "8BALL" -> "8ボール";
            case "NINE_BALL", "9BALL" -> "9ボール";
            case "PRACTICE" -> "フリー練習";
            case "X01_501_DO", "501_DO", "501DO" -> "501 DO";
            case "X01_501", "501" -> "501";
            case "X01_301", "301" -> "301";
            case "COUNT_UP" -> "カウントアップ";
            case "CRICKET" -> "クリケット";
            case "UNO" -> "UNO";
            case "DAIFUGO" -> "大富豪";
            case "OLD_MAID" -> "ババ抜き";
            case "SEVENS" -> "7並べ";
            case "SPEED" -> "スピード";
            case "POKER", "TEXAS_HOLDEM" -> "テキサスホールデム";
            case "ROULETTE_REAL" -> "ルーレット(本番)";
            case "ROULETTE_PRACTICE" -> "ルーレット(練習)";
            case "ROULETTE" -> "ヨーロピアン・ルーレット";
            default -> g.isEmpty() ? "ゲーム" : g;
        };
    }

    public static String formatCoinsFromMinor(long minor) {
        long whole = minor / 100L;
        long frac = Math.abs(minor % 100L);
        NumberFormat fmt = NumberFormat.getIntegerInstance(Locale.US);
        String wholeStr = (minor < 0L && whole == 0L) ? "-0" : fmt.format(whole);
        if (frac == 0L) {
            return wholeStr + "C";
        }
        return wholeStr + "." + String.format(Locale.ROOT, "%02d", frac) + "C";
    }

    public static String formatChips(long chips) {
        return NumberFormat.getIntegerInstance(Locale.US).format(Math.max(0L, chips));
    }

    public static String formatChipsCompact(long chips) {
        long v = Math.max(0L, chips);
        if (v >= 1_000_000L) {
            return String.format(Locale.ROOT, "%.1fM", v / 1_000_000.0);
        }
        if (v >= 10_000L) {
            return String.format(Locale.ROOT, "%.1fK", v / 1_000.0);
        }
        return formatChips(v);
    }

    public static List<ChipLayer> chipBreakdown(long chips) {
        long remaining = Math.max(0L, chips);
        if (remaining == 0L) {
            return List.of();
        }
        List<ChipLayer> layers = new ArrayList<>();
        long[] denoms = {10_000L, 1_000L, 500L, 100L, 1L};
        int[] colors = {CHIP_OBSIDIAN, CHIP_GOLD, CHIP_EMERALD, CHIP_BLUE, CHIP_CRIMSON};
        for (int i = 0; i < denoms.length; i++) {
            int count = (int) Math.min(4L, remaining / denoms[i]);
            if (count > 0) {
                layers.add(new ChipLayer(colors[i], count));
                remaining -= count * denoms[i];
            }
            if (layers.size() >= 4) {
                break;
            }
        }
        if (layers.isEmpty()) {
            layers.add(new ChipLayer(CHIP_CRIMSON, 1));
        }
        return List.copyOf(layers);
    }

    public static void drawTableSurface(
            GuiGraphicsExtractor g, Rect tableRect, String feltTheme, boolean isPokerOval) {
        if (tableRect == null || tableRect.isEmpty()) {
            return;
        }
        int x = tableRect.x();
        int y = tableRect.y();
        int w = tableRect.w();
        int h = tableRect.h();
        FeltPalette pal = feltPalette(feltTheme);

        // Outer dark mahogany frame with wood bevel and dark oak texture
        g.fill(x, y, x + w, y + h, MAHOGANY_DARK);
        if (w > 8 && h > 8) {
            McGuiChrome.drawTiledBlock(
                    g, McGuiChrome.DARK_OAK_PLANKS_TEX, x + 2, y + 2, w - 4, h - 4, 16, 0x998C5E3C);
        }
        g.outline(x, y, w, h, MAHOGANY_OUTLINE);
        if (w >= 6 && h >= 6) {
            g.fill(x + 1, y + 1, x + w - 2, y + 2, MAHOGANY_LIGHT);
            g.fill(x + 1, y + 2, x + 2, y + h - 2, MAHOGANY_LIGHT);
            g.fill(x + 2, y + h - 2, x + w - 1, y + h - 1, MAHOGANY_OUTLINE);
            g.fill(x + w - 2, y + 2, x + w - 1, y + h - 2, MAHOGANY_OUTLINE);
        }

        int inset = Math.min(6, Math.max(3, Math.min(w, h) / 18));
        int fx = x + inset;
        int fy = y + inset;
        int fw = Math.max(8, w - inset * 2);
        int fh = Math.max(8, h - inset * 2);

        // Brushed brass inner trim
        g.outline(fx - 1, fy - 1, fw + 2, fh + 2, BRASS_TRIM);

        // Rich woven felt interior
        g.fillGradient(fx, fy, fx + fw, fy + fh, pal.main(), pal.deep());
        for (int wy = fy + 2; wy < fy + fh - 1; wy += 6) {
            int offset = ((wy - fy) / 6) % 2 == 0 ? 2 : 5;
            for (int wx = fx + offset; wx < fx + fw - 1; wx += 8) {
                g.fill(wx, wy, wx + 1, wy + 1, pal.weave());
            }
        }

        if (isPokerOval && fw >= 64 && fh >= 44) {
            // Oval betting line & 6 subtle brass seat markers
            int padX = Math.max(12, fw / 11);
            int padY = Math.max(10, fh / 7);
            int lx0 = fx + padX;
            int ly0 = fy + padY;
            int lw = Math.max(20, fw - padX * 2);
            int lh = Math.max(16, fh - padY * 2);
            drawRoundedRectOutline(g, lx0, ly0, lw, lh, Math.min(14, lh / 3), withAlpha(pal.line(), 160));
            if (lw > 10 && lh > 10) {
                drawRoundedRectOutline(
                        g, lx0 + 2, ly0 + 2, lw - 4, lh - 4, Math.min(12, (lh - 4) / 3), withAlpha(pal.line(), 75));
            }
            // 6 subtle brass seat markers (cup-holder / rail studs)
            int[] studXs = {
                x + w / 6, x + w / 2, x + (w * 5) / 6, x + w / 6, x + w / 2, x + (w * 5) / 6
            };
            int[] studYs = {y + 2, y + 2, y + 2, y + h - 4, y + h - 4, y + h - 4};
            for (int i = 0; i < 6; i++) {
                g.fill(studXs[i] - 2, studYs[i], studXs[i] + 2, studYs[i] + 2, BRASS_TRIM);
                g.fill(studXs[i] - 1, studYs[i], studXs[i] + 1, studYs[i] + 1, IVORY_TEXT);
            }
        }
    }

    public static void drawCard(
            GuiGraphicsExtractor g,
            Font font,
            int x,
            int y,
            int w,
            int h,
            String rawCode,
            boolean playableGlow,
            boolean selected,
            boolean dimmed,
            boolean unoStyleBack) {
        drawCard(
                g,
                font,
                x,
                y,
                w,
                h,
                rawCode,
                playableGlow,
                selected,
                dimmed,
                unoStyleBack,
                true);
    }

    public static void drawCard(
            GuiGraphicsExtractor g,
            Font font,
            int x,
            int y,
            int w,
            int h,
            String rawCode,
            boolean playableGlow,
            boolean selected,
            boolean dimmed,
            boolean unoStyleBack,
            boolean drawBottomRightCorner) {
        if (w < 6 || h < 8) {
            return;
        }
        // Drop shadow
        g.fill(x + 2, y + 2, x + w + 2, y + h + 2, 0x55000000);

        if (selected) {
            g.outline(x - 2, y - 2, w + 4, h + 4, CARD_SELECT_EMERALD);
            g.outline(x - 1, y - 1, w + 2, h + 2, CARD_SELECT_EMERALD);
        } else if (playableGlow) {
            g.outline(x - 2, y - 2, w + 4, h + 4, CARD_GLOW_GOLD);
            g.outline(x - 1, y - 1, w + 2, h + 2, CARD_GLOW_GOLD);
        }

        ParsedCard card = parseCard(rawCode);
        switch (card.kind()) {
            case BACK -> drawCardBack(g, font, x, y, w, h, unoStyleBack);
            case UNO -> drawUnoCard(g, font, x, y, w, h, card);
            case JOKER_RED, JOKER_BLACK, TRUMP ->
                    drawPlayingCard(g, font, x, y, w, h, card, drawBottomRightCorner);
        }

        if (dimmed && !selected && !playableGlow) {
            g.fill(x, y, x + w, y + h, 0x52181410);
        }
    }

    private static void drawCardBack(
            GuiGraphicsExtractor g, Font font, int x, int y, int w, int h, boolean unoStyle) {
        if (unoStyle) {
            g.fill(x, y, x + w, y + h, UNO_WHITE_BORDER);
            g.outline(x, y, w, h, CARD_BORDER);
            g.fill(x + 2, y + 2, x + w - 2, y + h - 2, UNO_BACK_BLACK);
            int rx = Math.max(3, (w - 6) / 2);
            int ry = Math.max(4, (h - 8) / 2);
            fillOval(g, x + w / 2, y + h / 2, rx, ry, UNO_RED);
            if (w >= 24 && h >= 28) {
                g.centeredText(font, "UNO", x + w / 2, y + h / 2 - 4, CARD_GLOW_GOLD);
            }
            return;
        }
        g.fill(x, y, x + w, y + h, CARD_IVORY);
        g.outline(x, y, w, h, CARD_BORDER);
        g.fill(x + 2, y + 2, x + w - 2, y + h - 2, TRUMP_BACK_NAVY);
        if (w >= 12 && h >= 14) {
            g.outline(x + 3, y + 3, w - 6, h - 6, withAlpha(BRASS_TRIM, 190));
            int cx = x + w / 2;
            int cy = y + h / 2;
            g.fill(cx - 2, cy - 2, cx + 2, cy + 2, TRUMP_BACK_DEEP);
            g.fill(cx - 1, cy - 3, cx + 1, cy + 3, BRASS_TRIM);
            g.fill(cx - 3, cy - 1, cx + 3, cy + 1, BRASS_TRIM);
        }
    }

    private static void drawPlayingCard(
            GuiGraphicsExtractor g,
            Font font,
            int x,
            int y,
            int w,
            int h,
            ParsedCard card,
            boolean drawBottomRightCorner) {
        g.fill(x, y, x + w, y + h, CARD_IVORY);
        g.outline(x, y, w, h, CARD_BORDER);
        if (w >= 10 && h >= 12) {
            g.fill(x + 1, y + 1, x + w - 1, y + 2, 0xFFFFFFFF);
            g.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, CARD_IVORY_INNER);
        }

        if (card.isJoker()) {
            if (w >= 16 && h >= 22) {
                int cutW = w >= 18 ? font.width("JK") + 2 : 0;
                int cutH = w >= 18 ? 9 : 0;
                drawNotchedInnerFrame(g, x + 2, y + 2, w - 4, h - 4, cutW, cutH, 0, 0, CARD_ROYAL_FRAME);
            }
            int cx = x + w / 2;
            int cy = y + h / 2;
            // Crown pixel art
            g.fill(cx - 4, cy - 1, cx + 4, cy + 2, CARD_GLOW_GOLD);
            g.fill(cx - 4, cy - 4, cx - 2, cy - 1, CARD_GLOW_GOLD);
            g.fill(cx - 1, cy - 5, cx + 1, cy - 1, card.accentColor());
            g.fill(cx + 2, cy - 4, cx + 4, cy - 1, CARD_GLOW_GOLD);
            if (w >= 18) {
                g.text(font, "JK", x + 2, y + 2, card.accentColor(), false);
            }
            if (h >= 28) {
                centeredTextNoShadow(g, font, card.suitText(), cx, cy + 3, card.accentColor());
            }
            return;
        }

        String rank = card.rankText();
        String suit = card.suitText();
        int ink = card.accentColor();
        boolean showBottomRight = drawBottomRightCorner && w >= 26 && h >= 32;
        if (card.royal() && w >= 18 && h >= 24) {
            int cornerW = (w >= 18 && h >= 22) ? Math.max(font.width(rank), font.width(suit)) + 1 : 0;
            int cornerH = (w >= 18 && h >= 22) ? (h >= 26 ? 16 : 8) : 0;
            int brW = showBottomRight ? font.width(rank) + 1 : 0;
            int brH = showBottomRight ? 7 : 0;
            drawNotchedInnerFrame(
                    g, x + 3, y + 3, w - 6, h - 6, cornerW, cornerH, brW, brH, withAlpha(CARD_ROYAL_FRAME, 175));
        }

        // Top-left crisp 1.0x rank + suit
        if (w >= 18 && h >= 22) {
            g.text(font, rank, x + 2, y + 2, ink, false);
            if (h >= 26) {
                g.text(font, suit, x + 2, y + 10, ink, false);
            }
        } else {
            centeredTextNoShadow(g, font, rank, x + w / 2, y + 2, ink);
        }

        // Center bold emblem
        if (w >= 20 && h >= 24) {
            int cx = x + w / 2;
            int cy = y + h / 2 - 2;
            if (card.royal() && w >= 24) {
                g.fill(cx - 3, cy - 1, cx + 3, cy + 6, withAlpha(CARD_ROYAL_FRAME, 50));
            }
            centeredTextNoShadow(g, font, suit, cx, cy, ink);
        }

        // Bottom-right rank when card is roomy and not overlapped
        if (showBottomRight) {
            int rw = font.width(rank);
            g.text(font, rank, x + w - 2 - rw, y + h - 10, ink, false);
        }
    }

    private static void drawNotchedInnerFrame(
            GuiGraphicsExtractor g,
            int fx,
            int fy,
            int fw,
            int fh,
            int cutLeftW,
            int cutTopH,
            int cutRightW,
            int cutBottomH,
            int argb) {
        if (fw <= 2 || fh <= 2) {
            return;
        }
        int fx2 = fx + fw - 1;
        int fy2 = fy + fh - 1;
        int topStart = fx + Math.max(0, cutLeftW);
        if (topStart <= fx2) {
            g.fill(topStart, fy, fx2 + 1, fy + 1, argb);
        }
        int leftStart = fy + Math.max(0, cutTopH);
        if (leftStart <= fy2) {
            g.fill(fx, leftStart, fx + 1, fy2 + 1, argb);
        }
        int botEnd = fx2 - Math.max(0, cutRightW);
        if (fx <= botEnd) {
            g.fill(fx, fy2, botEnd + 1, fy2 + 1, argb);
        }
        int rightEnd = fy2 - Math.max(0, cutBottomH);
        if (fy <= rightEnd) {
            g.fill(fx2, fy, fx2 + 1, rightEnd + 1, argb);
        }
    }

    public static int unoCenterInk(ParsedCard card) {
        if (card == null || card.wild()) {
            return IVORY_TEXT;
        }
        return card.accentColor() == UNO_YELLOW ? UNO_YELLOW_INK : card.accentColor();
    }

    public static void drawWarmInsetWell(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        if (w <= 0 || h <= 0) {
            return;
        }
        if (w < 3 || h < 3) {
            g.fill(x, y, x + w, y + h, LOUNGE_WELL_BG);
            return;
        }
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, LOUNGE_WELL_BG);
        g.fill(x, y, x + w - 1, y + 1, LOUNGE_WELL_SHADOW);
        g.fill(x, y + 1, x + 1, y + h - 1, LOUNGE_WELL_SHADOW);
        g.fill(x + 1, y + h - 1, x + w, y + h, LOUNGE_WELL_LIGHT);
        g.fill(x + w - 1, y + 1, x + w, y + h - 1, LOUNGE_WELL_LIGHT);
        g.fill(x + w - 1, y, x + w, y + 1, LOUNGE_WELL_BG);
        g.fill(x, y + h - 1, x + 1, y + h, LOUNGE_WELL_BG);
    }

    private static void drawUnoCard(
            GuiGraphicsExtractor g, Font font, int x, int y, int w, int h, ParsedCard card) {
        g.fill(x, y, x + w, y + h, UNO_WHITE_BORDER);
        g.outline(x, y, w, h, CARD_BORDER);
        if (w < 8 || h < 10) {
            g.fill(x + 1, y + 1, x + w - 1, y + h - 1, card.accentColor());
            return;
        }
        g.fill(x + 2, y + 2, x + w - 2, y + h - 2, card.accentColor());

        int cx = x + w / 2;
        int cy = y + h / 2;
        if (card.wild()) {
            int rx = Math.max(4, (w - 8) / 2);
            int ry = Math.max(5, (h - 10) / 2);
            g.fill(cx - rx, cy - ry, cx, cy, UNO_RED);
            g.fill(cx, cy - ry, cx + rx, cy, UNO_BLUE);
            g.fill(cx - rx, cy, cx, cy + ry, UNO_YELLOW);
            g.fill(cx, cy, cx + rx, cy + ry, UNO_GREEN);
        } else {
            int rx = Math.max(4, (w - 8) / 2);
            int ry = Math.max(5, (h - 10) / 2);
            fillOval(g, cx, cy, rx, ry, CARD_IVORY);
        }

        // Center symbol at crisp 1.0x scale
        String sym = card.rankText();
        int symColor = unoCenterInk(card);
        if (card.wild()) {
            g.centeredText(font, sym, cx, cy - 4, symColor);
        } else {
            centeredTextNoShadow(g, font, sym, cx, cy - 4, symColor);
        }

        // Top-left corner symbol on larger cards
        if (w >= 26 && h >= 32) {
            boolean yellow = !card.wild() && card.accentColor() == UNO_YELLOW;
            g.text(font, sym, x + 3, y + 3, yellow ? CARD_INK : IVORY_TEXT, !yellow);
        }
    }

    public static void drawChipStack(GuiGraphicsExtractor g, Font font, int x, int y, long chips) {
        drawChipStackCapped(g, font, x, y, chips, Integer.MIN_VALUE, Integer.MAX_VALUE);
    }

    public static void drawChipStackCapped(
            GuiGraphicsExtractor g,
            Font font,
            int x,
            int y,
            long chips,
            int minTopY,
            int maxRightX) {
        List<ChipLayer> layers = chipBreakdown(chips);
        if (layers.isEmpty()) {
            return;
        }
        if (x + 12 <= maxRightX) {
            int curY = y;
            for (ChipLayer layer : layers) {
                for (int c = 0; c < layer.count(); c++) {
                    if (curY < minTopY) {
                        break;
                    }
                    g.fill(x, curY, x + 12, curY + 3, layer.fillColor());
                    g.fill(x + 2, curY, x + 4, curY + 2, IVORY_TEXT);
                    g.fill(x + 8, curY, x + 10, curY + 2, IVORY_TEXT);
                    g.fill(x, curY + 2, x + 12, curY + 3, 0x55000000);
                    curY -= 2;
                }
                if (curY < minTopY) {
                    break;
                }
            }
        }
        if (font != null) {
            String txt = formatChipsCompact(chips);
            int bx = x + 14;
            int availW = maxRightX - bx;
            if (availW >= 14) {
                String shown = trim(font, txt, Math.max(6, availW - 6));
                int tw = Math.min(availW, font.width(shown) + 6);
                int by = Math.max(minTopY, y - 4);
                g.fill(bx, by, bx + tw, by + 11, McUiPalette.COUNTER_BG);
                g.outline(bx, by, tw, 11, BRASS_TRIM);
                g.text(font, shown, bx + 3, by + 2, IVORY_TEXT, true);
            }
        }
    }

    public static void drawMahoganyButton(
            GuiGraphicsExtractor g,
            Font font,
            Rect r,
            String label,
            boolean hovered,
            boolean enabled,
            boolean active,
            int accentBg) {
        if (r == null || r.isEmpty()) {
            return;
        }
        int bg;
        int outline;
        int textCol;
        if (!enabled) {
            bg = McUiPalette.DISABLED_BTN_BG;
            outline = McUiPalette.DISABLED_BTN_OUTLINE;
            textCol = McUiPalette.DISABLED_BTN_TEXT;
        } else if (active) {
            bg = hovered ? 0xFF7D4B28 : (accentBg != 0 ? accentBg : MAHOGANY_MID);
            outline = CARD_GLOW_GOLD;
            textCol = IVORY_TEXT;
        } else {
            bg = hovered ? 0xFF6B4124 : (accentBg != 0 ? accentBg : MAHOGANY_DARK);
            outline = hovered ? BRASS_TRIM : MAHOGANY_OUTLINE;
            textCol = IVORY_TEXT;
        }
        g.fill(r.x(), r.y(), r.right(), r.bottom(), bg);
        g.outline(r.x(), r.y(), r.w(), r.h(), outline);
        if (enabled && r.w() >= 4 && r.h() >= 4) {
            g.fill(r.x() + 1, r.y() + 1, r.right() - 1, r.y() + 2, withAlpha(IVORY_TEXT, 36));
        }
        String shown = trim(font, label, Math.max(8, r.w() - 6));
        int ty = r.y() + Math.max(2, (r.h() - 8) / 2);
        if (enabled) {
            g.centeredText(font, shown, r.x() + r.w() / 2, ty, textCol);
        } else {
            g.text(font, shown, r.x() + Math.max(2, (r.w() - font.width(shown)) / 2), ty, textCol, false);
        }
    }

    public static void drawStoneTabButton(
            GuiGraphicsExtractor g, Font font, Rect r, String label, boolean selected, boolean hovered) {
        if (r == null || r.isEmpty()) {
            return;
        }
        if (selected) {
            g.fill(r.x(), r.y(), r.right(), r.bottom(), MAHOGANY_MID);
            g.outline(r.x(), r.y(), r.w(), r.h(), BRASS_TRIM);
            g.fill(r.x() + 1, r.y() + 1, r.right() - 1, r.y() + 3, CARD_GLOW_GOLD);
            String shown = trim(font, label, Math.max(8, r.w() - 6));
            g.centeredText(font, shown, r.x() + r.w() / 2, r.y() + Math.max(2, (r.h() - 8) / 2), IVORY_TEXT);
        } else {
            int bg = hovered ? McUiPalette.CREATIVE_TAB_HOVER : McUiPalette.CREATIVE_TAB_INACTIVE;
            g.fill(r.x(), r.y(), r.right(), r.bottom(), bg);
            g.outline(r.x(), r.y(), r.w(), r.h(), McUiPalette.CARD_OUTLINE);
            String shown = trim(font, label, Math.max(8, r.w() - 6));
            int tx = r.x() + Math.max(2, (r.w() - font.width(shown)) / 2);
            int ty = r.y() + Math.max(2, (r.h() - 8) / 2);
            g.text(font, shown, tx, ty, McUiPalette.TEXT_PRIMARY, false);
        }
    }

    public static void fillOval(GuiGraphicsExtractor g, int cx, int cy, int rx, int ry, int argb) {
        if (rx <= 0 || ry <= 0) {
            return;
        }
        for (int dy = -ry; dy <= ry; dy++) {
            double norm = (double) dy / ry;
            int dx = (int) Math.floor(rx * Math.sqrt(Math.max(0.0, 1.0 - norm * norm)));
            g.fill(cx - dx, cy + dy, cx + dx + 1, cy + dy + 1, argb);
        }
    }

    private static void drawRoundedRectOutline(
            GuiGraphicsExtractor g, int x, int y, int w, int h, int r, int argb) {
        if (w <= 2 || h <= 2) {
            return;
        }
        int cr = Math.max(0, Math.min(r, Math.min(w, h) / 2));
        g.fill(x + cr, y, x + w - cr, y + 1, argb);
        g.fill(x + cr, y + h - 1, x + w - cr, y + h, argb);
        g.fill(x, y + cr, x + 1, y + h - cr, argb);
        g.fill(x + w - 1, y + cr, x + w, y + h - cr, argb);
        for (int i = 0; i <= cr; i++) {
            int dy = cr - (int) Math.round(Math.sqrt(Math.max(0.0, cr * cr - i * i)));
            g.fill(x + cr - i, y + dy, x + cr - i + 1, y + dy + 1, argb);
            g.fill(x + w - 1 - cr + i, y + dy, x + w - cr + i, y + dy + 1, argb);
            g.fill(x + cr - i, y + h - 1 - dy, x + cr - i + 1, y + h - dy, argb);
            g.fill(x + w - 1 - cr + i, y + h - 1 - dy, x + w - cr + i, y + h - dy, argb);
        }
    }

    public static void centeredTextNoShadow(
            GuiGraphicsExtractor g, Font font, String text, int cx, int y, int color) {
        if (text == null || text.isEmpty()) {
            return;
        }
        g.text(font, text, cx - font.width(text) / 2, y, color, false);
    }

    public static String trim(Font font, String text, int maxPx) {
        if (text == null || text.isEmpty() || maxPx <= 4) {
            return "";
        }
        if (font.width(text) <= maxPx) {
            return text;
        }
        String ell = "…";
        int limit = maxPx - font.width(ell);
        if (limit <= 0) {
            return ell;
        }
        return font.plainSubstrByWidth(text, limit, false) + ell;
    }

    public static int withAlpha(int argb, int alpha) {
        return ((Math.max(0, Math.min(255, alpha)) & 0xFF) << 24) | (argb & 0x00FFFFFF);
    }
}
