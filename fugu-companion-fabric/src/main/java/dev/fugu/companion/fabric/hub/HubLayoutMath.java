package dev.fugu.companion.fabric.hub;

/**
 * Pure-Java responsive geometry calculator for {@code HubMenuScreen}.
 * Computes a persistent 2-pane layout ({@code iw >= 420}) and narrow 1-pane fallback ({@code iw < 420}),
 * guaranteeing zero overlap and full containment across {@code 320x200} .. {@code 1920x1080}.
 */
public final class HubLayoutMath {
    private HubLayoutMath() {}

    public record Rect(int x, int y, int w, int h) {
        public int right() {
            return x + w;
        }

        public int bottom() {
            return y + h;
        }

        public boolean contains(double px, double py) {
            return w > 0 && h > 0 && px >= x && px < right() && py >= y && py < bottom();
        }

        public boolean intersects(Rect other) {
            if (other == null || w <= 0 || h <= 0 || other.w <= 0 || other.h <= 0) {
                return false;
            }
            return x < other.right() && right() > other.x && y < other.bottom() && bottom() > other.y;
        }

        public boolean containedWithin(Rect outer) {
            return outer != null
                    && x >= outer.x
                    && y >= outer.y
                    && right() <= outer.right()
                    && bottom() <= outer.bottom();
        }
    }

    public record Layout(
            int screenWidth,
            int screenHeight,
            boolean twoPane,
            Rect frame,
            Rect header,
            Rect tabBar,
            Rect searchBar,
            Rect listPane,
            Rect inspectorPane,
            Rect inspectorHeader,
            Rect inspectorContent,
            Rect inspectorFooter,
            int columns,
            int cardWidth,
            int cardHeight,
            int cardGapX,
            int cardGapY,
            int scrollbarWidth) {

        private static final int LIST_INNER_PAD = 4;
        private static final int INSPECTOR_GAP = 2;
        private static final int INSPECTOR_INPUT_HEIGHT = 20;

        public int contentHeight(int itemCount) {
            if (itemCount <= 0) {
                return 0;
            }
            int rows = (itemCount + columns - 1) / columns;
            return rows * cardHeight + Math.max(0, rows - 1) * cardGapY;
        }

        public int maxScroll(int itemCount) {
            return Math.max(0, contentHeight(itemCount) - Math.max(1, listPane.h() - LIST_INNER_PAD * 2));
        }

        public Rect cardRect(int index, int scrollY) {
            int col = index % columns;
            int row = index / columns;
            int cx = listPane.x() + LIST_INNER_PAD + col * (cardWidth + cardGapX);
            int cy = listPane.y() + LIST_INNER_PAD + row * (cardHeight + cardGapY) - scrollY;
            return new Rect(cx, cy, cardWidth, cardHeight);
        }

        public Rect scrollbarRect() {
            return new Rect(
                    listPane.right() - scrollbarWidth - 2,
                    listPane.y() + 2,
                    scrollbarWidth,
                    Math.max(1, listPane.h() - 4));
        }

        public Rect inspectorScrollbarRect() {
            return new Rect(
                    inspectorContent.right() - scrollbarWidth - 2,
                    inspectorContent.y() + 2,
                    scrollbarWidth,
                    Math.max(1, inspectorContent.h() - 4));
        }

        public int inspectorMaxScroll(int contentHeight) {
            return inspectorMaxScroll(contentHeight, false, 0);
        }

        public Rect inspectorFooterRect(int actionCount) {
            int footerH =
                    actionCount > 4
                            ? (inspectorPane.h() < 130 ? 38 : 52)
                            : (inspectorPane.h() < 130 ? 26 : 32);
            int maxAllowed =
                    Math.max(16, inspectorPane.h() - inspectorHeader.h() - INSPECTOR_GAP * 2);
            int clampedH = Math.min(footerH, maxAllowed);
            return new Rect(
                    inspectorPane.x(),
                    inspectorPane.bottom() - clampedH,
                    inspectorPane.w(),
                    clampedH);
        }

        public Rect inspectorInputRect(boolean hasInput, int actionCount) {
            Rect footer = inspectorFooterRect(actionCount);
            if (!hasInput) {
                return new Rect(inspectorPane.x(), footer.y(), 0, 0);
            }
            int inputY = footer.y() - INSPECTOR_GAP - INSPECTOR_INPUT_HEIGHT;
            return new Rect(inspectorPane.x(), inputY, inspectorPane.w(), INSPECTOR_INPUT_HEIGHT);
        }

        public Rect inspectorContentRect(boolean hasInput, int actionCount) {
            Rect footer = inspectorFooterRect(actionCount);
            int contentTop = inspectorHeader.bottom() + INSPECTOR_GAP;
            int contentBottomLimit =
                    hasInput
                            ? inspectorInputRect(true, actionCount).y() - INSPECTOR_GAP
                            : footer.y() - INSPECTOR_GAP;
            int contentH = Math.max(1, contentBottomLimit - contentTop);
            return new Rect(inspectorPane.x(), contentTop, inspectorPane.w(), contentH);
        }

        public Rect inspectorScrollbarRect(boolean hasInput, int actionCount) {
            Rect content = inspectorContentRect(hasInput, actionCount);
            int padY = Math.min(2, Math.max(0, (content.h() - 1) / 2));
            return new Rect(
                    content.right() - scrollbarWidth - 2,
                    content.y() + padY,
                    scrollbarWidth,
                    Math.max(1, content.h() - padY * 2));
        }

        public int inspectorMaxScroll(int contentHeight, boolean hasInput, int actionCount) {
            if (contentHeight <= 0) {
                return 0;
            }
            Rect content = inspectorContentRect(hasInput, actionCount);
            return Math.max(0, contentHeight - Math.max(1, content.h() - 8));
        }

        public Rect tabRect(int index, int tabCount) {
            if (tabCount <= 0 || index < 0 || index >= tabCount) {
                return new Rect(tabBar.x(), tabBar.y(), 0, tabBar.h());
            }
            int gap = tabBar.w() < 360 ? 2 : 3;
            int totalGap = gap * Math.max(0, tabCount - 1);
            int baseW = Math.max(16, (tabBar.w() - totalGap) / tabCount);
            int extra = Math.max(0, (tabBar.w() - totalGap) - baseW * tabCount);
            int tx = tabBar.x();
            for (int i = 0; i < index; i++) {
                tx += baseW + (i < extra ? 1 : 0) + gap;
            }
            int tw = baseW + (index < extra ? 1 : 0);
            int rightClamp = Math.min(tabBar.right(), tx + tw);
            return new Rect(tx, tabBar.y(), Math.max(0, rightClamp - tx), tabBar.h());
        }
    }

    public static Layout compute(int width, int height) {
        int sw = Math.max(320, width);
        int sh = Math.max(200, height);

        int marginX = sw <= 360 ? 4 : Math.max(10, Math.min(24, sw / 24));
        int marginY = sh <= 240 ? 4 : Math.max(8, Math.min(16, sh / 20));

        int fw = Math.min(760, sw - 2 * marginX);
        int fh = Math.min(440, sh - 2 * marginY);
        int fx = (sw - fw) / 2;
        int fy = (sh - fh) / 2;
        Rect frame = new Rect(fx, fy, fw, fh);

        int pad = (sw <= 360 || sh <= 240) ? 4 : 8;
        int gap = fh < 240 ? 2 : 4;
        int ix = fx + pad;
        int iw = Math.max(1, fw - 2 * pad);

        int headerH = fh < 240 ? 28 : 34;
        int tabH = fh < 240 ? 22 : 24;
        int searchH = fh < 240 ? 18 : 20;

        int curY = fy + pad;
        Rect header = new Rect(ix, curY, iw, headerH);
        curY += headerH + gap;

        Rect tabBar = new Rect(ix, curY, iw, tabH);
        curY += tabH + gap;

        Rect searchBar = new Rect(ix, curY, iw, searchH);
        curY += searchH + gap;

        int bodyY = curY;
        int bodyH = Math.max(40, fy + fh - pad - bodyY);

        boolean twoPane = iw >= 420;
        Rect listPane;
        Rect inspectorPane;
        if (twoPane) {
            int paneGap = 8;
            int listW = Math.max(176, Math.min(256, (int) Math.round(iw * 0.41)));
            listPane = new Rect(ix, bodyY, listW, bodyH);
            inspectorPane = new Rect(ix + listW + paneGap, bodyY, Math.max(120, iw - listW - paneGap), bodyH);
        } else {
            listPane = new Rect(ix, bodyY, iw, bodyH);
            inspectorPane = new Rect(ix, bodyY, iw, bodyH);
        }

        int inspHeaderH = inspectorPane.h() < 130 ? 28 : 34;
        int inspFooterH = inspectorPane.h() < 130 ? 26 : 32;
        int inspGap = 2;
        Rect inspectorHeader = new Rect(inspectorPane.x(), inspectorPane.y(), inspectorPane.w(), inspHeaderH);
        Rect inspectorFooter =
                new Rect(
                        inspectorPane.x(),
                        inspectorPane.bottom() - inspFooterH,
                        inspectorPane.w(),
                        inspFooterH);
        int inspContentY = inspectorHeader.bottom() + inspGap;
        int inspContentH = Math.max(1, inspectorFooter.y() - inspGap - inspContentY);
        Rect inspectorContent =
                new Rect(inspectorPane.x(), inspContentY, inspectorPane.w(), inspContentH);

        int columns = 1;
        int scrollbarW = 6;
        int cardGapX = 0;
        int cardGapY = 4;
        int cardW = Math.max(20, listPane.w() - scrollbarW - 13);
        int cardH = Math.min(Math.max(24, bodyH - 8), bodyH < 120 ? 30 : 35);

        return new Layout(
                sw,
                sh,
                twoPane,
                frame,
                header,
                tabBar,
                searchBar,
                listPane,
                inspectorPane,
                inspectorHeader,
                inspectorContent,
                inspectorFooter,
                columns,
                cardW,
                cardH,
                cardGapX,
                cardGapY,
                scrollbarW);
    }

    /**
     * Distributes footer action button widths so all buttons and gaps fit within {@code availW}
     * without overflowing the right edge.
     */
    public static int[] distributeFooterButtonWidths(int[] preferred, int availW, int gap) {
        if (preferred == null || preferred.length == 0) {
            return new int[0];
        }
        int count = preferred.length;
        int[] out = new int[count];
        int safeGap = Math.max(0, gap);
        int budget = Math.max(0, availW - safeGap * Math.max(0, count - 1));
        if (budget <= 0) {
            return out;
        }
        long totalDesired = 0;
        for (int i = 0; i < count; i++) {
            int p = Math.max(0, preferred[i]);
            out[i] = p;
            totalDesired += p;
        }
        if (totalDesired <= budget) {
            return out;
        }
        int allocated = 0;
        for (int i = 0; i < count; i++) {
            int p = out[i];
            int scaled = totalDesired > 0 ? (int) ((long) p * budget / totalDesired) : 0;
            out[i] = scaled;
            allocated += scaled;
        }
        int remainder = budget - allocated;
        int idx = 0;
        int guard = count * 2;
        while (remainder > 0 && guard-- > 0) {
            if (preferred[idx] > 0) {
                out[idx]++;
                remainder--;
            }
            idx = (idx + 1) % count;
        }
        return out;
    }
}
