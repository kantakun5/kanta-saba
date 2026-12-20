package dev.fugu.companion.client.combat;

/** Pure layout math, clamping, snapping, and opacity helpers for the Combat HUD layout editor. */
public final class CombatHudLayout {
    public static final float MIN_SCALE = 0.50f;
    public static final float MAX_SCALE = 1.30f;
    public static final float SCALE_STEP = 0.05f;
    public static final float MIN_OPACITY = 0.20f;
    public static final float MAX_OPACITY = 1.00f;
    public static final float OPACITY_STEP = 0.10f;
    public static final int SAFE_MARGIN_PX = 4;
    public static final float CENTER_SNAP_THRESHOLD = 0.02f;

    private static final float DEFAULT_SCALE = 0.85f;
    private static final float DEFAULT_OPACITY = 0.92f;
    private static final float DEFAULT_RATIO = 0.50f;

    private CombatHudLayout() {}

    public enum HudPart {
        SKILL_BAR("skillBar", "スキルバー", 0.85f, 0.92f, 0.50f, 0.775f),
        HINT_PANEL("hintPanel", "操作ガイド", 0.85f, 0.92f, 0.01f, 0.99f),
        DUMMY_PANEL("dummyPanel", "かかしDPS", 0.90f, 0.92f, 0.99f, 0.18f),
        JUKEBOX_HUD("jukeboxHud", "再生バー", 1.00f, 1.00f, 0.01f, 0.50f),
        RAID_HUD("raidHud", "レイドHUD", 1.00f, 1.00f, 1.00f, 0.00f),
        RAID_BANNER("raidBanner", "レイドボス", 1.00f, 1.00f, 0.50f, 0.09f),
        PET_HUD("petHud", "ペットHUD", 1.00f, 1.00f, 0.004f, 0.014f),
        TARGET_BAR("targetBar", "ターゲットHP", 1.00f, 0.92f, 0.50f, 0.075f),
        MINIMAP_HUD("minimapHud", "ミニマップ", 1.00f, 0.95f, 0.992f, 0.014f),
        MAP_NAV_HUD("mapNavHud", "マップ案内", 1.00f, 0.95f, 0.50f, 0.015f),
        LIFE_HUD("lifeHud", "生活HUD", 0.85f, 0.92f, 0.01f, 0.99f);

        private final String key;
        private final String displayName;
        private final HudPartConfig defaultConfig;

        HudPart(
                String key,
                String displayName,
                float scale,
                float opacity,
                float xRatio,
                float yRatio) {
            this.key = key;
            this.displayName = displayName;
            this.defaultConfig = new HudPartConfig(scale, opacity, xRatio, yRatio);
        }

        public String key() {
            return key;
        }

        public String displayName() {
            return displayName;
        }

        public HudPartConfig defaultConfig() {
            return defaultConfig;
        }
    }

    public record HudPartConfig(float scale, float opacity, float xRatio, float yRatio) {
        public HudPartConfig {
            scale = clampScale(scale);
            opacity = clampOpacity(opacity);
            xRatio = clampRatio(xRatio);
            yRatio = clampRatio(yRatio);
        }

        public HudPartConfig withScale(float scale) {
            return new HudPartConfig(scale, opacity, xRatio, yRatio);
        }

        public HudPartConfig withOpacity(float opacity) {
            return new HudPartConfig(scale, opacity, xRatio, yRatio);
        }

        public HudPartConfig withPosition(float xRatio, float yRatio) {
            return new HudPartConfig(scale, opacity, xRatio, yRatio);
        }

        public int scalePercent() {
            return Math.round(scale * 100f);
        }

        public int opacityPercent() {
            return Math.round(opacity * 100f);
        }
    }

    public record ScreenRect(int x, int y, int width, int height) {
        public boolean contains(double mx, double my) {
            return mx >= x && mx <= x + width && my >= y && my <= y + height;
        }

        public int right() { return x + width; }

        public int bottom() { return y + height; }

        public boolean isEmpty() { return width <= 0 || height <= 0; }

        public boolean intersects(ScreenRect other) {
            return other != null && !isEmpty() && !other.isEmpty() && x < other.right() && right() > other.x() && y < other.bottom() && bottom() > other.y();
        }
    }

    public record ViewportFitRect(ScreenRect rect, float effectiveScale) {}

    public record DragResult(float xRatio, float yRatio, boolean snappedX, boolean snappedY) {}

    public static ScreenRect computeRect(
            int screenW, int screenH, int baseW, int baseH, HudPartConfig cfg) {
        HudPartConfig safeCfg = cfg != null ? cfg : HudPart.SKILL_BAR.defaultConfig();
        int safeScreenW = Math.max(0, screenW);
        int safeScreenH = Math.max(0, screenH);
        int scaledW = Math.max(1, Math.round(Math.max(0, baseW) * safeCfg.scale()));
        int scaledH = Math.max(1, Math.round(Math.max(0, baseH) * safeCfg.scale()));
        int availW = Math.max(0, safeScreenW - SAFE_MARGIN_PX * 2 - scaledW);
        int availH = Math.max(0, safeScreenH - SAFE_MARGIN_PX * 2 - scaledH);
        int rawX = SAFE_MARGIN_PX + Math.round(availW * safeCfg.xRatio());
        int rawY = SAFE_MARGIN_PX + Math.round(availH * safeCfg.yRatio());
        int x = Math.max(0, Math.min(Math.max(0, safeScreenW - scaledW), rawX));
        int y = Math.max(0, Math.min(Math.max(0, safeScreenH - scaledH), rawY));
        return new ScreenRect(x, y, scaledW, scaledH);
    }

    public static float effectiveScaleForViewport(int screenW, int screenH, int baseW, int baseH, float desiredScale) {
        float s = clampScale(desiredScale);
        int maxW = Math.max(1, screenW - SAFE_MARGIN_PX * 2);
        int maxH = Math.max(1, screenH - SAFE_MARGIN_PX * 2);
        if (baseW > 0 && Math.round(baseW * s) > maxW) s = Math.min(s, maxW / (float) baseW);
        if (baseH > 0 && Math.round(baseH * s) > maxH) s = Math.min(s, maxH / (float) baseH);
        return Math.max(0.20f, s);
    }

    public static ViewportFitRect computeViewportFitRect(int screenW, int screenH, int baseW, int baseH, HudPartConfig cfg) {
        HudPartConfig safeCfg = cfg != null ? cfg : HudPart.SKILL_BAR.defaultConfig();
        int safeScreenW = Math.max(0, screenW);
        int safeScreenH = Math.max(0, screenH);
        float effectiveScale = effectiveScaleForViewport(screenW, screenH, baseW, baseH, safeCfg.scale());
        int scaledW = Math.max(1, Math.round(Math.max(0, baseW) * effectiveScale));
        int scaledH = Math.max(1, Math.round(Math.max(0, baseH) * effectiveScale));
        int maxW = Math.max(1, safeScreenW - SAFE_MARGIN_PX * 2);
        int maxH = Math.max(1, safeScreenH - SAFE_MARGIN_PX * 2);
        if (baseW > 0 && screenW > SAFE_MARGIN_PX * 2) scaledW = Math.min(maxW, scaledW);
        if (baseH > 0 && screenH > SAFE_MARGIN_PX * 2) scaledH = Math.min(maxH, scaledH);
        int availW = Math.max(0, safeScreenW - SAFE_MARGIN_PX * 2 - scaledW);
        int availH = Math.max(0, safeScreenH - SAFE_MARGIN_PX * 2 - scaledH);
        int rawX = SAFE_MARGIN_PX + Math.round(availW * safeCfg.xRatio());
        int rawY = SAFE_MARGIN_PX + Math.round(availH * safeCfg.yRatio());
        int x = Math.max(0, Math.min(Math.max(0, safeScreenW - scaledW), rawX));
        int y = Math.max(0, Math.min(Math.max(0, safeScreenH - scaledH), rawY));
        return new ViewportFitRect(new ScreenRect(x, y, scaledW, scaledH), effectiveScale);
    }

    public static DragResult positionFromTopLeft(
            int screenW,
            int screenH,
            int scaledW,
            int scaledH,
            double topLeftX,
            double topLeftY,
            boolean enableCenterSnap) {
        int availW = availableSpan(screenW, scaledW);
        int availH = availableSpan(screenH, scaledH);
        boolean hasX = availW > 0 && Double.isFinite(topLeftX);
        boolean hasY = availH > 0 && Double.isFinite(topLeftY);
        float xRatio = hasX ? clampRatio((float) ((topLeftX - SAFE_MARGIN_PX) / availW)) : DEFAULT_RATIO;
        float yRatio = hasY ? clampRatio((float) ((topLeftY - SAFE_MARGIN_PX) / availH)) : DEFAULT_RATIO;
        boolean snappedX = enableCenterSnap && hasX && Math.abs(xRatio - 0.50f) <= CENTER_SNAP_THRESHOLD;
        boolean snappedY = enableCenterSnap && hasY && Math.abs(yRatio - 0.50f) <= CENTER_SNAP_THRESHOLD;
        if (snappedX) {
            xRatio = 0.50f;
        }
        if (snappedY) {
            yRatio = 0.50f;
        }
        return new DragResult(xRatio, yRatio, snappedX, snappedY);
    }

    public static HudPartConfig nudgePosition(
            int screenW,
            int screenH,
            int scaledW,
            int scaledH,
            HudPartConfig current,
            int dxPx,
            int dyPx) {
        HudPartConfig safeCfg = current != null ? current : HudPart.SKILL_BAR.defaultConfig();
        int availW = availableSpan(screenW, scaledW);
        int availH = availableSpan(screenH, scaledH);
        float nextX = safeCfg.xRatio();
        float nextY = safeCfg.yRatio();
        if (dxPx != 0 && availW > 0) {
            double targetX = SAFE_MARGIN_PX + Math.round(availW * safeCfg.xRatio()) + (double) dxPx;
            nextX = positionFromTopLeft(screenW, screenH, scaledW, scaledH, targetX, SAFE_MARGIN_PX, false)
                    .xRatio();
        }
        if (dyPx != 0 && availH > 0) {
            double targetY = SAFE_MARGIN_PX + Math.round(availH * safeCfg.yRatio()) + (double) dyPx;
            nextY = positionFromTopLeft(screenW, screenH, scaledW, scaledH, SAFE_MARGIN_PX, targetY, false)
                    .yRatio();
        }
        return safeCfg.withPosition(nextX, nextY);
    }

    public static int applyOpacity(int argb, float opacity) {
        int alpha = (argb >>> 24) & 0xFF;
        if (alpha == 0) {
            return argb & 0x00FFFFFF;
        }
        float clampedOpacity = clampOpacity(opacity);
        int scaledAlpha = Math.max(8, Math.min(255, Math.round(alpha * clampedOpacity)));
        return (scaledAlpha << 24) | (argb & 0x00FFFFFF);
    }

    public static float stepScale(float current, float delta) {
        float base = clampScale(current);
        if (!Float.isFinite(delta)) {
            return clampScale(roundTwoDecimals(base));
        }
        return clampScale(roundTwoDecimals(clampScale(base + delta)));
    }

    public static float stepOpacity(float current, float delta) {
        float base = clampOpacity(current);
        if (!Float.isFinite(delta)) {
            return clampOpacity(roundTwoDecimals(base));
        }
        return clampOpacity(roundTwoDecimals(clampOpacity(base + delta)));
    }

    public static float clampScale(float value) {
        if (!Float.isFinite(value)) {
            return DEFAULT_SCALE;
        }
        return Math.max(MIN_SCALE, Math.min(MAX_SCALE, value));
    }

    public static float clampOpacity(float value) {
        if (!Float.isFinite(value)) {
            return DEFAULT_OPACITY;
        }
        return Math.max(MIN_OPACITY, Math.min(MAX_OPACITY, value));
    }

    public static float clampRatio(float value) {
        if (!Float.isFinite(value)) {
            return DEFAULT_RATIO;
        }
        float clamped = Math.max(0.0f, Math.min(1.0f, value));
        return clamped == 0.0f ? 0.0f : clamped;
    }

    private static int availableSpan(int screenDim, int scaledDim) {
        return Math.max(0, Math.max(0, screenDim) - SAFE_MARGIN_PX * 2 - Math.max(1, scaledDim));
    }

    private static float roundTwoDecimals(float value) {
        return Math.round(value * 100.0f) / 100.0f;
    }
}
