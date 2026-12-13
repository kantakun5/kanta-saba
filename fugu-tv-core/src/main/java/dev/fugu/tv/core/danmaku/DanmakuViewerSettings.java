package dev.fugu.tv.core.danmaku;

/** Per-viewer danmaku display settings with validated bounds. */
public record DanmakuViewerSettings(
        boolean enabled,
        int opacityPercent,
        int fontScalePercent,
        int maxLanes,
        boolean showUe,
        boolean showShita) {

    public DanmakuViewerSettings {
        if (opacityPercent < 20 || opacityPercent > 100) {
            throw new IllegalArgumentException("opacityPercent must be in 20..100");
        }
        if (fontScalePercent < 50 || fontScalePercent > 200) {
            throw new IllegalArgumentException("fontScalePercent must be in 50..200");
        }
        if (maxLanes < 1 || maxLanes > 12) {
            throw new IllegalArgumentException("maxLanes must be in 1..12");
        }
    }

    public static DanmakuViewerSettings defaults() {
        return new DanmakuViewerSettings(true, 100, 100, 12, true, true);
    }

    public DanmakuViewerSettings withOpacityPercent(int newOpacityPercent) {
        return new DanmakuViewerSettings(enabled, newOpacityPercent, fontScalePercent, maxLanes, showUe, showShita);
    }

    public DanmakuViewerSettings withEnabled(boolean newEnabled) {
        return new DanmakuViewerSettings(newEnabled, opacityPercent, fontScalePercent, maxLanes, showUe, showShita);
    }

    public DanmakuViewerSettings withFontScalePercent(int newFontScalePercent) {
        return new DanmakuViewerSettings(enabled, opacityPercent, newFontScalePercent, maxLanes, showUe, showShita);
    }

    public DanmakuViewerSettings withMaxLanes(int newMaxLanes) {
        return new DanmakuViewerSettings(enabled, opacityPercent, fontScalePercent, newMaxLanes, showUe, showShita);
    }
}
