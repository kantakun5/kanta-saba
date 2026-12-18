package dev.fugu.companion.fabric.client.quickaction;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure layout math for {@code PlayerQuickActionScreen} (B-239 §3-6):
 * a compact stone floating panel centered on screen with a wood header,
 * a face slot, five stacked action buttons and a one-line footer.
 */
public final class QuickActionLayoutMath {

    public static final int BUTTON_COUNT = 5;
    public static final int PANEL_W = 196;
    public static final int PANEL_H = 168;
    public static final int PAD = 6;
    public static final int HEADER_H = 20;
    public static final int DESCRIPTION_H = 12;
    public static final int BUTTON_H = 20;
    public static final int BUTTON_GAP = 3;
    public static final int FOOTER_H = 12;
    public static final int FACE_SIZE = 14;

    public record Rect(int x, int y, int width, int height) {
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
            return !isEmpty() && mx >= x && mx < right() && my >= y && my < bottom();
        }

        public boolean intersects(Rect other) {
            return other != null
                    && !isEmpty()
                    && !other.isEmpty()
                    && x < other.right()
                    && right() > other.x()
                    && y < other.bottom()
                    && bottom() > other.y();
        }
    }

    public record Layout(Rect panel, Rect header, Rect face, List<Rect> buttons, Rect footer) {
        public Layout {
            buttons = buttons == null ? List.of() : List.copyOf(buttons);
        }

        public Rect button(int index) {
            return buttons.get(Math.max(0, Math.min(buttons.size() - 1, index)));
        }
    }

    private QuickActionLayoutMath() {}

    public static Rect computePanel(int screenW, int screenH) {
        int sw = Math.max(1, screenW);
        int sh = Math.max(1, screenH);
        int w = Math.min(PANEL_W, Math.max(80, sw - 12));
        int h = Math.min(PANEL_H, Math.max(80, sh - 12));
        int x = Math.max(0, (sw - w) / 2);
        int y = Math.max(0, (sh - h) / 2);
        return new Rect(x, y, w, h);
    }

    public static Layout compute(int screenW, int screenH) {
        Rect panel = computePanel(screenW, screenH);
        int innerX = panel.x() + PAD;
        int innerW = Math.max(20, panel.width() - PAD * 2);
        Rect header = new Rect(innerX, panel.y() + PAD, innerW, HEADER_H);
        Rect face = new Rect(header.x() + 3, header.y() + (HEADER_H - FACE_SIZE) / 2, FACE_SIZE, FACE_SIZE);

        int buttonsY = header.bottom() + 3 + DESCRIPTION_H + 2;
        int footerY = panel.bottom() - PAD - FOOTER_H;
        List<Rect> buttons = new ArrayList<>(BUTTON_COUNT);
        int availableH = Math.max(0, footerY - 2 - buttonsY);
        int naturalH = BUTTON_COUNT * BUTTON_H + (BUTTON_COUNT - 1) * BUTTON_GAP;
        if (availableH >= naturalH) {
            for (int i = 0; i < BUTTON_COUNT; i++) {
                int by = buttonsY + i * (BUTTON_H + BUTTON_GAP);
                buttons.add(new Rect(innerX, by, innerW, BUTTON_H));
            }
        } else {
            // Tiny heights: distribute the available span evenly so buttons shrink
            // proportionally instead of piling up / overlapping at the footer.
            int step = BUTTON_COUNT == 0 ? 0 : availableH / BUTTON_COUNT;
            for (int i = 0; i < BUTTON_COUNT; i++) {
                int by = buttonsY + i * step;
                int bh = Math.min(step, BUTTON_H);
                buttons.add(new Rect(innerX, by, innerW, bh));
            }
        }
        Rect footer = new Rect(innerX, footerY, innerW, FOOTER_H);
        return new Layout(panel, header, face, buttons, footer);
    }

    /** Vertical span reserved below the header for the one-line description. */
    public static Rect descriptionRect(Layout layout) {
        Rect header = layout.header();
        return new Rect(
                header.x(),
                header.bottom() + 3,
                header.width(),
                DESCRIPTION_H);
    }
}
