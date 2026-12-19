package dev.fugu.companion.client.boss;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure-Java layout calculator for the MC UI v2 stone-panel {@code /hunt} lobby screen.
 *
 * <p>Guarantees non-overlapping regions fully contained inside the viewport across resolutions
 * from 427x240 (1280x720 @ GUI Scale 3) through 640x360 (GUI Scale 2) and larger.
 */
public final class HuntLobbyLayoutMath {
    public static final int MAX_PANEL_WIDTH = 480;
    public static final int MAX_PANEL_HEIGHT = 284;
    public static final int MIN_OUTER_MARGIN_X = 6;
    public static final int MIN_OUTER_MARGIN_Y = 6;
    public static final int INNER_PAD_X = 8;
    public static final int INNER_PAD_Y = 6;
    public static final int VERTICAL_GAP = 4;
    public static final int CARD_GAP = 4;
    public static final int BUTTON_GAP = 4;

    private HuntLobbyLayoutMath() {}

    public record Rect(int x, int y, int width, int height) {
        public static final Rect EMPTY = new Rect(0, 0, 0, 0);

        public int right() {
            return x + width;
        }

        public int bottom() {
            return y + height;
        }

        public boolean isEmpty() {
            return width <= 0 || height <= 0;
        }

        public boolean contains(double mx, double my) {
            return width > 0 && height > 0 && mx >= x && mx < right() && my >= y && my < bottom();
        }

        public boolean intersects(Rect other) {
            if (other == null || isEmpty() || other.isEmpty()) {
                return false;
            }
            return x < other.right()
                    && right() > other.x
                    && y < other.bottom()
                    && bottom() > other.y;
        }
    }

    public record LobbyLayout(
            Rect panel,
            Rect header,
            Rect statusBar,
            List<Rect> bossCards,
            Rect detailWell,
            Rect btnBack,
            Rect btnJoin,
            Rect btnStart,
            Rect btnVote,
            Rect btnLeave,
            Rect btnStop) {
        public LobbyLayout {
            bossCards = bossCards == null ? List.of() : List.copyOf(bossCards);
        }
    }

    public static LobbyLayout compute(
            int screenWidth, int screenHeight, int bossCount, boolean isAdmin) {
        int safeW = Math.max(1, screenWidth);
        int safeH = Math.max(1, screenHeight);

        int marginX = safeW >= 300 ? MIN_OUTER_MARGIN_X : Math.max(0, (safeW - 200) / 2);
        int marginY = safeH >= 200 ? MIN_OUTER_MARGIN_Y : Math.max(0, (safeH - 160) / 2);

        int panelW = Math.min(MAX_PANEL_WIDTH, Math.max(1, safeW - marginX * 2));
        int panelH = Math.min(MAX_PANEL_HEIGHT, Math.max(1, safeH - marginY * 2));
        int panelX = (safeW - panelW) / 2;
        int panelY = (safeH - panelH) / 2;
        Rect panel = new Rect(panelX, panelY, panelW, panelH);

        int padX = Math.min(INNER_PAD_X, Math.max(2, panelW / 32));
        int padY = Math.min(INNER_PAD_Y, Math.max(2, panelH / 36));
        int innerX = panelX + padX;
        int innerY = panelY + padY;
        int innerW = Math.max(1, panelW - padX * 2);
        int innerH = Math.max(1, panelH - padY * 2);

        int gap = VERTICAL_GAP;
        // 1.0f font (9px) tiers: full spec heights on roomy panels (640x360 => panel 480x284,
        // detail 110px), compact-but-1.0f-readable heights on small panels (427x240).
        int headerH;
        int statusH;
        int cardH;
        int btnH;
        if (panelH >= 268) {
            headerH = 22;
            statusH = 26;
            cardH = 76;
            btnH = 22;
        } else if (panelH >= 240) {
            headerH = 22;
            statusH = 26;
            cardH = 68;
            btnH = 22;
        } else {
            headerH = 20;
            statusH = 24;
            cardH = 60;
            btnH = 20;
        }

        int fixedTotal = headerH + statusH + cardH + btnH + gap * 4;
        int detailH = innerH - fixedTotal;
        if (detailH < 64) {
            int deficit = 64 - detailH;
            int shrinkCard = Math.min(deficit, Math.max(0, cardH - 56));
            cardH -= shrinkCard;
            deficit -= shrinkCard;
            int shrinkStatus = Math.min(deficit, Math.max(0, statusH - 22));
            statusH -= shrinkStatus;
            deficit -= shrinkStatus;
            int shrinkHeader = Math.min(deficit, Math.max(0, headerH - 18));
            headerH -= shrinkHeader;
            deficit -= shrinkHeader;
            int shrinkBtn = Math.min(deficit, Math.max(0, btnH - 18));
            btnH -= shrinkBtn;
            detailH = innerH - (headerH + statusH + cardH + btnH + gap * 4);
        }
        if (detailH < 40) {
            int deficit = 40 - detailH;
            int shrinkCard = Math.min(deficit, Math.max(0, cardH - 44));
            cardH -= shrinkCard;
            deficit -= shrinkCard;
            int shrinkStatus = Math.min(deficit, Math.max(0, statusH - 18));
            statusH -= shrinkStatus;
            deficit -= shrinkStatus;
            int shrinkHeader = Math.min(deficit, Math.max(0, headerH - 16));
            headerH -= shrinkHeader;
            deficit -= shrinkHeader;
            int shrinkBtn = Math.min(deficit, Math.max(0, btnH - 16));
            btnH -= shrinkBtn;
            detailH = Math.max(1, innerH - (headerH + statusH + cardH + btnH + gap * 4));
        }

        int cursorY = innerY;
        Rect header = new Rect(innerX, cursorY, innerW, headerH);
        cursorY = header.bottom() + gap;

        Rect statusBar = new Rect(innerX, cursorY, innerW, statusH);
        cursorY = statusBar.bottom() + gap;

        List<Rect> bossCards = computeBossCards(innerX, cursorY, innerW, cardH, bossCount);
        cursorY += cardH + gap;

        Rect detailWell = new Rect(innerX, cursorY, innerW, detailH);
        cursorY = detailWell.bottom() + gap;

        int btnY = cursorY;
        Rect[] buttons = computeButtons(innerX, btnY, innerW, btnH, isAdmin);

        return new LobbyLayout(
                panel,
                header,
                statusBar,
                bossCards,
                detailWell,
                buttons[0],
                buttons[1],
                buttons[2],
                buttons[3],
                buttons[4],
                buttons[5]);
    }

    private static List<Rect> computeBossCards(
            int innerX, int rowY, int innerW, int cardH, int bossCount) {
        if (bossCount <= 0) {
            return List.of();
        }
        int gap = CARD_GAP;
        int totalGaps = gap * Math.max(0, bossCount - 1);
        int usableW = Math.max(bossCount, innerW - totalGaps);
        int baseCardW = usableW / bossCount;
        int extra = usableW - baseCardW * bossCount;

        List<Rect> cards = new ArrayList<>(bossCount);
        int cursorX = innerX;
        for (int i = 0; i < bossCount; i++) {
            int w = baseCardW + (i < extra ? 1 : 0);
            cards.add(new Rect(cursorX, rowY, w, cardH));
            cursorX += w + gap;
        }
        return List.copyOf(cards);
    }

    private static Rect[] computeButtons(
            int innerX, int rowY, int innerW, int btnH, boolean isAdmin) {
        int[] weights =
                isAdmin
                        ? new int[] {12, 19, 21, 16, 16, 16}
                        : new int[] {14, 22, 24, 20, 20};
        int count = weights.length;
        int gap = BUTTON_GAP;
        int totalGaps = gap * (count - 1);
        int usableW = Math.max(count, innerW - totalGaps);
        int totalWeight = 0;
        for (int w : weights) {
            totalWeight += w;
        }

        Rect[] result = new Rect[6];
        int cursorX = innerX;
        int innerRight = innerX + innerW;
        for (int i = 0; i < count; i++) {
            int w =
                    (i == count - 1)
                            ? Math.max(1, innerRight - cursorX)
                            : Math.max(1, (usableW * weights[i]) / totalWeight);
            result[i] = new Rect(cursorX, rowY, w, btnH);
            cursorX = result[i].right() + gap;
        }
        if (!isAdmin) {
            result[5] = Rect.EMPTY;
        }
        return result;
    }

    /**
     * Display-only compaction of one lobby status fragment (pure Java, font-agnostic).
     * Strips long English ids, drops the redundant {@code 状態:} label (the header badge
     * already shows 待機中/戦闘中), shortens arena/participant wording and the selected
     * boss name (prefix before {@code ・} dropped, matching the boss cards) so the joined
     * first status line fits the bar at unscaled 1.0f even at 427x240. Wire text and
     * numbers are untouched; the screen keeps the raw lines for its hover tooltip.
     */
    public static String compactStatusLine(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        s = s.replaceAll("\\([A-Za-z0-9_:\\-./ ]+\\)", " ");
        s = s.replaceAll("[A-Za-z][A-Za-z0-9_]*:[A-Za-z0-9_./\\-]+", " ");
        s = s.replace("選択中のボス: ", "選択中: ");
        s = s.replace("選択中ボス: ", "選択中: ");
        s = s.replace("現在のボス", "ボス");
        s = s.replace("目安の仮想HP", "目安HP");
        s = s.replace("パーティ目安HP", "目安HP(4人)");
        if (s.startsWith("状態: ")) {
            s = s.substring("状態: ".length());
        } else if (s.startsWith("状態：")) {
            s = s.substring("状態：".length());
        }
        if (s.startsWith("アリーナ ")) {
            String rest = s.substring("アリーナ ".length()).trim();
            s =
                    rest.contains("専用コロシアム") || rest.contains("自動生成")
                            ? "専用アリーナ"
                            : "アリーナ";
        }
        s = s.replace("（アリーナ参加者）", "");
        s = s.replace("アリーナ参加者 ", "参加者");
        s = s.replace("アリーナ参加者", "参加者");
        if (s.startsWith("選択中: ")) {
            String name = s.substring("選択中: ".length()).trim();
            int dot = name.indexOf('・');
            if (dot >= 0 && dot + 1 < name.length()) {
                name = name.substring(dot + 1);
            }
            s = "選択中: " + name;
        }
        s = s.replaceAll(" {2,}", " ").trim();
        s = s.replaceAll("(?<!:) ([0-9])", "$1");
        return s.trim();
    }

    /**
     * Display-only short form of one boss move-guide line, used by the screen only when
     * the original line does not fit its column at 1.0f (the full original stays on the
     * hover tooltip). Ashvald lines have hand-written short forms preserving every move
     * name and core mechanic. Other bosses keep the {@code ・名前: 対処} countermeasure
     * tail when the line carries one; otherwise the line is returned unchanged.
     */
    public static String compactGuideLine(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        switch (s) {
            case "・灰燼の大振り / 地引き突進: 溜めディレイ二連薙ぎと14m突進斬り上げ":
                return "・灰燼の大振り／地引き突進: 二連斬りと14m突進";
            case "・偽装硬直 / 灰の落雷: 片膝の罠から360°逆襲＆同一座標の時間差二次爆発":
                return "・偽装硬直／灰の落雷: 360°反撃と時間差の再爆発";
            case "・溶鉄覚醒〔55%〕: 大剣を突き立て無敵点火、第2形態へ移行":
                return "・溶鉄覚醒〔55%〕: 第2形態への移行中は無敵";
            case "・天墜滅砕 / 処刑三連〔第2形態〕: 急降下→外周衝撃波＆超ディレイ三連＋溶鉄裂波":
                return "・天墜滅砕／処刑三連: 外周の衝撃波と遅い三撃目";
            default:
                break;
        }
        // 弱点行（B-275）: 一般形の圧縮は括弧前＝元素名を捨ててしまうため、元素名を
        // 必ず残す短縮形へ明示的に変換する（例: ・弱点: 雷（蓄積×2）/ ・弱点: 自然）。
        if (s.startsWith("・弱点: ")) {
            String rest = s.substring("・弱点: ".length()).trim();
            int openParen = rest.indexOf('（');
            String element = (openParen >= 0 ? rest.substring(0, openParen) : rest).trim();
            if (!element.isEmpty()) {
                if (rest.contains("表示のみ")) {
                    return "・弱点: " + element;
                }
                if (rest.contains("蓄積")) {
                    return "・弱点: " + element + "（蓄積×2）";
                }
                return "・弱点: " + element;
            }
        }
        int colon = s.indexOf(": ");
        if (s.startsWith("・") && colon > 1 && s.endsWith("）")) {
            int open = s.indexOf('（', colon);
            if (open > colon) {
                String advice = s.substring(open + 1, s.length() - 1).replace(" / ", "・").trim();
                if (!advice.isEmpty()) {
                    return s.substring(0, colon) + ": " + advice;
                }
            }
        }
        return s;
    }

    /**
     * Conservative unscaled-1.0f width estimate in px for compaction budgets (fullwidth
     * glyphs 8px, printable ASCII 6px, space 4px). The screen always measures with the
     * real font; this estimate only guards the pure-Java layout budgets in tests.
     */
    public static int estimateTextWidthPx(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int width = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == ' ') {
                width += 4;
            } else if (cp < 128 || cp < 0x2000) {
                width += 6;
            } else {
                width += 8;
            }
        }
        return width;
    }
}
