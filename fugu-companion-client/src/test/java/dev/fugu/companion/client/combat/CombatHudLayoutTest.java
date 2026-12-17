package dev.fugu.companion.client.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatHudLayout.DragResult;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPartConfig;
import dev.fugu.companion.client.combat.CombatHudLayout.ScreenRect;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CombatHudLayoutTest {
    @TempDir
    Path tempDir;

    @Test
    void defaultConfigsAndMetadataMatchSpec() {
        HudPartConfig skill = HudPart.SKILL_BAR.defaultConfig();
        assertEquals("skillBar", HudPart.SKILL_BAR.key());
        assertEquals("スキルバー", HudPart.SKILL_BAR.displayName());
        assertEquals(0.85f, skill.scale(), 1e-6f);
        assertEquals(0.92f, skill.opacity(), 1e-6f);
        assertEquals(0.50f, skill.xRatio(), 1e-6f);
        assertEquals(0.775f, skill.yRatio(), 1e-6f);
        assertEquals(85, skill.scalePercent());
        assertEquals(92, skill.opacityPercent());

        HudPartConfig hint = HudPart.HINT_PANEL.defaultConfig();
        assertEquals("hintPanel", HudPart.HINT_PANEL.key());
        assertEquals("操作ガイド", HudPart.HINT_PANEL.displayName());
        assertEquals(0.85f, hint.scale(), 1e-6f);
        assertEquals(0.92f, hint.opacity(), 1e-6f);
        assertEquals(0.01f, hint.xRatio(), 1e-6f);
        assertEquals(0.99f, hint.yRatio(), 1e-6f);

        HudPartConfig dummy = HudPart.DUMMY_PANEL.defaultConfig();
        assertEquals("dummyPanel", HudPart.DUMMY_PANEL.key());
        assertEquals("かかしDPS", HudPart.DUMMY_PANEL.displayName());
        assertEquals(0.90f, dummy.scale(), 1e-6f);
        assertEquals(0.92f, dummy.opacity(), 1e-6f);
        assertEquals(0.99f, dummy.xRatio(), 1e-6f);
        assertEquals(0.18f, dummy.yRatio(), 1e-6f);

        HudPartConfig jukebox = HudPart.JUKEBOX_HUD.defaultConfig();
        assertEquals("jukeboxHud", HudPart.JUKEBOX_HUD.key());
        assertEquals("再生バー", HudPart.JUKEBOX_HUD.displayName());
        assertEquals(1.00f, jukebox.scale(), 1e-6f);
        assertEquals(1.00f, jukebox.opacity(), 1e-6f);
        assertEquals(0.01f, jukebox.xRatio(), 1e-6f);
        assertEquals(0.50f, jukebox.yRatio(), 1e-6f);

        HudPartConfig raidHud = HudPart.RAID_HUD.defaultConfig();
        assertEquals("raidHud", HudPart.RAID_HUD.key());
        assertEquals("レイドHUD", HudPart.RAID_HUD.displayName());
        assertEquals(1.00f, raidHud.scale(), 1e-6f);
        assertEquals(1.00f, raidHud.opacity(), 1e-6f);
        assertEquals(1.00f, raidHud.xRatio(), 1e-6f);
        assertEquals(0.00f, raidHud.yRatio(), 1e-6f);
        assertEquals(100, raidHud.scalePercent());
        assertEquals(100, raidHud.opacityPercent());

        HudPartConfig raidBanner = HudPart.RAID_BANNER.defaultConfig();
        assertEquals("raidBanner", HudPart.RAID_BANNER.key());
        assertEquals("レイドボス", HudPart.RAID_BANNER.displayName());
        assertEquals(1.00f, raidBanner.scale(), 1e-6f);
        assertEquals(1.00f, raidBanner.opacity(), 1e-6f);
        assertEquals(0.50f, raidBanner.xRatio(), 1e-6f);
        assertEquals(0.09f, raidBanner.yRatio(), 1e-6f);

        HudPartConfig pet = HudPart.PET_HUD.defaultConfig();
        assertEquals("petHud", HudPart.PET_HUD.key());
        assertEquals("ペットHUD", HudPart.PET_HUD.displayName());
        assertEquals(1.00f, pet.scale(), 1e-6f);
        assertEquals(1.00f, pet.opacity(), 1e-6f);
        assertEquals(0.004f, pet.xRatio(), 1e-6f);
        assertEquals(0.014f, pet.yRatio(), 1e-6f);

        HudPartConfig targetBar = HudPart.TARGET_BAR.defaultConfig();
        assertEquals("targetBar", HudPart.TARGET_BAR.key());
        assertEquals("ターゲットHP", HudPart.TARGET_BAR.displayName());
        assertEquals(1.00f, targetBar.scale(), 1e-6f);
        assertEquals(0.92f, targetBar.opacity(), 1e-6f);
        assertEquals(0.50f, targetBar.xRatio(), 1e-6f);
        assertEquals(0.075f, targetBar.yRatio(), 1e-6f);

        HudPartConfig minimap = HudPart.MINIMAP_HUD.defaultConfig();
        assertEquals("minimapHud", HudPart.MINIMAP_HUD.key());
        assertEquals("ミニマップ", HudPart.MINIMAP_HUD.displayName());
        assertEquals(1.00f, minimap.scale(), 1e-6f);
        assertEquals(0.95f, minimap.opacity(), 1e-6f);
        assertEquals(0.992f, minimap.xRatio(), 1e-6f);
        assertEquals(0.014f, minimap.yRatio(), 1e-6f);
        assertEquals(100, minimap.scalePercent());
        assertEquals(95, minimap.opacityPercent());

        HudPartConfig mapNav = HudPart.MAP_NAV_HUD.defaultConfig();
        assertEquals("mapNavHud", HudPart.MAP_NAV_HUD.key());
        assertEquals("マップ案内", HudPart.MAP_NAV_HUD.displayName());
        assertEquals(1.00f, mapNav.scale(), 1e-6f);
        assertEquals(0.95f, mapNav.opacity(), 1e-6f);
        assertEquals(0.50f, mapNav.xRatio(), 1e-6f);
        assertEquals(0.015f, mapNav.yRatio(), 1e-6f);

        HudPartConfig lifeHud = HudPart.LIFE_HUD.defaultConfig();
        assertEquals("lifeHud", HudPart.LIFE_HUD.key());
        assertEquals("生活HUD", HudPart.LIFE_HUD.displayName());
        assertEquals(0.85f, lifeHud.scale(), 1e-6f);
        assertEquals(0.92f, lifeHud.opacity(), 1e-6f);
        assertEquals(0.01f, lifeHud.xRatio(), 1e-6f);
        assertEquals(0.99f, lifeHud.yRatio(), 1e-6f);
        assertEquals(85, lifeHud.scalePercent());
        assertEquals(92, lifeHud.opacityPercent());

        assertEquals(11, HudPart.values().length);
        assertEquals(9, HudPart.MAP_NAV_HUD.ordinal());
        assertEquals(10, HudPart.LIFE_HUD.ordinal());
    }

    @Test
    void allElevenHudPartsHaveBoundedDefaultsAndStayInBoundsAt640x360() {
        assertEquals(11, HudPart.values().length);
        for (HudPart part : HudPart.values()) {
            HudPartConfig cfg = part.defaultConfig();
            assertTrue(cfg.scale() >= CombatHudLayout.MIN_SCALE && cfg.scale() <= CombatHudLayout.MAX_SCALE, part.key());
            assertTrue(cfg.opacity() >= CombatHudLayout.MIN_OPACITY && cfg.opacity() <= CombatHudLayout.MAX_OPACITY, part.key());
            assertTrue(cfg.xRatio() >= 0.0f && cfg.xRatio() <= 1.0f, part.key());
            assertTrue(cfg.yRatio() >= 0.0f && cfg.yRatio() <= 1.0f, part.key());

            ScreenRect rect = CombatHudLayout.computeRect(640, 360, 120, 40, cfg);
            assertTrue(rect.x() >= 0 && rect.x() + rect.width() <= 640, part.key() + " x out of bounds: " + rect);
            assertTrue(rect.y() >= 0 && rect.y() + rect.height() <= 360, part.key() + " y out of bounds: " + rect);
            assertEquals(Math.max(1, Math.round(120 * cfg.scale())), rect.width());
            assertEquals(Math.max(1, Math.round(40 * cfg.scale())), rect.height());
        }

        // Minimap defaults anchor to the top-right, map-nav to the top-center.
        ScreenRect minimapRect =
                CombatHudLayout.computeRect(640, 360, 120, 40, HudPart.MINIMAP_HUD.defaultConfig());
        assertTrue(minimapRect.x() > 640 - 120 - 16, "minimap should hug the right edge: " + minimapRect);
        assertTrue(minimapRect.y() <= 24, "minimap should hug the top edge: " + minimapRect);

        ScreenRect mapNavRect =
                CombatHudLayout.computeRect(640, 360, 216, 33, HudPart.MAP_NAV_HUD.defaultConfig());
        assertEquals((640 - 216) / 2, mapNavRect.x());
        assertTrue(mapNavRect.y() <= 24, "map nav should sit near the top: " + mapNavRect);
    }

    @Test
    void clampsBoundsAndHandlesNonFiniteValues() {
        HudPartConfig low = new HudPartConfig(0.10f, 0.0f, -0.5f, -1.0f);
        assertEquals(CombatHudLayout.MIN_SCALE, low.scale(), 1e-6f);
        assertEquals(CombatHudLayout.MIN_OPACITY, low.opacity(), 1e-6f);
        assertEquals(0.0f, low.xRatio(), 1e-6f);
        assertEquals(0.0f, low.yRatio(), 1e-6f);

        HudPartConfig high = new HudPartConfig(2.50f, 1.50f, 2.0f, 1.5f);
        assertEquals(CombatHudLayout.MAX_SCALE, high.scale(), 1e-6f);
        assertEquals(CombatHudLayout.MAX_OPACITY, high.opacity(), 1e-6f);
        assertEquals(1.0f, high.xRatio(), 1e-6f);
        assertEquals(1.0f, high.yRatio(), 1e-6f);

        HudPartConfig nonFinite = new HudPartConfig(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN);
        assertEquals(0.85f, nonFinite.scale(), 1e-6f);
        assertEquals(0.92f, nonFinite.opacity(), 1e-6f);
        assertEquals(0.50f, nonFinite.xRatio(), 1e-6f);
        assertEquals(0.50f, nonFinite.yRatio(), 1e-6f);

        assertEquals(0.90f, CombatHudLayout.stepScale(0.85f, 0.05f), 1e-6f);
        assertEquals(0.50f, CombatHudLayout.stepScale(0.52f, -0.05f), 1e-6f);
        assertEquals(1.30f, CombatHudLayout.stepScale(1.28f, 0.05f), 1e-6f);
        assertEquals(0.82f, CombatHudLayout.stepOpacity(0.92f, -0.10f), 1e-6f);
        assertEquals(0.20f, CombatHudLayout.stepOpacity(0.25f, -0.10f), 1e-6f);
        assertEquals(1.00f, CombatHudLayout.stepOpacity(0.95f, 0.10f), 1e-6f);
    }

    @Test
    void computeRectPlacesAtEdgesCenterAndRespectsSmallWindowBounds() {
        HudPartConfig leftTop = new HudPartConfig(1.00f, 1.00f, 0.0f, 0.0f);
        ScreenRect r0 = CombatHudLayout.computeRect(800, 600, 100, 40, leftTop);
        assertEquals(new ScreenRect(4, 4, 100, 40), r0);
        assertTrue(r0.contains(4, 4));
        assertTrue(r0.contains(104, 44));
        assertFalse(r0.contains(3, 4));
        assertFalse(r0.contains(105, 44));

        HudPartConfig centered = new HudPartConfig(1.00f, 1.00f, 0.5f, 0.5f);
        ScreenRect rHalf = CombatHudLayout.computeRect(800, 600, 100, 40, centered);
        assertEquals(new ScreenRect(350, 280, 100, 40), rHalf);

        HudPartConfig rightBottom = new HudPartConfig(1.00f, 1.00f, 1.0f, 1.0f);
        ScreenRect r1 = CombatHudLayout.computeRect(800, 600, 100, 40, rightBottom);
        assertEquals(new ScreenRect(696, 556, 100, 40), r1);

        // Window smaller than scaled element + margins stays safely clamped
        ScreenRect tiny = CombatHudLayout.computeRect(80, 30, 100, 40, rightBottom);
        assertEquals(new ScreenRect(0, 0, 100, 40), tiny);

        ScreenRect tight = CombatHudLayout.computeRect(104, 44, 100, 40, rightBottom);
        assertEquals(new ScreenRect(4, 4, 100, 40), tight);
    }

    @Test
    void positionFromTopLeftInvertsComputeRectAndAppliesCenterSnap() {
        HudPartConfig cfg = new HudPartConfig(1.00f, 1.00f, 0.25f, 0.75f);
        ScreenRect rect = CombatHudLayout.computeRect(800, 600, 100, 40, cfg);
        DragResult inverse = CombatHudLayout.positionFromTopLeft(800, 600, rect.width(), rect.height(), rect.x(), rect.y(), true);
        assertEquals(0.25f, inverse.xRatio(), 1e-4f);
        assertEquals(0.75f, inverse.yRatio(), 1e-4f);
        assertFalse(inverse.snappedX());
        assertFalse(inverse.snappedY());

        // Near center (availW = 692, 0.51 -> 4 + 352.92) snaps when enabled
        double nearCenterX = 4 + 692 * 0.515;
        double nearCenterY = 4 + 552 * 0.485;
        DragResult snapped = CombatHudLayout.positionFromTopLeft(800, 600, 100, 40, nearCenterX, nearCenterY, true);
        assertEquals(0.50f, snapped.xRatio(), 1e-6f);
        assertEquals(0.50f, snapped.yRatio(), 1e-6f);
        assertTrue(snapped.snappedX());
        assertTrue(snapped.snappedY());

        // Disabled snap preserves exact ratio
        DragResult unsnapped = CombatHudLayout.positionFromTopLeft(800, 600, 100, 40, nearCenterX, nearCenterY, false);
        assertEquals(0.515f, unsnapped.xRatio(), 1e-3f);
        assertEquals(0.485f, unsnapped.yRatio(), 1e-3f);
        assertFalse(unsnapped.snappedX());
        assertFalse(unsnapped.snappedY());
    }

    @Test
    void nudgePositionMovesByPixelsWithoutSnapping() {
        HudPartConfig start = new HudPartConfig(1.00f, 1.00f, 0.50f, 0.50f);
        ScreenRect before = CombatHudLayout.computeRect(800, 600, 100, 40, start);
        HudPartConfig nudged = CombatHudLayout.nudgePosition(800, 600, 100, 40, start, 3, -5);
        ScreenRect after = CombatHudLayout.computeRect(800, 600, 100, 40, nudged);
        assertEquals(before.x() + 3, after.x());
        assertEquals(before.y() - 5, after.y());

        // Nudging past left edge clamps cleanly to 0.0f
        HudPartConfig clamped = CombatHudLayout.nudgePosition(800, 600, 100, 40, new HudPartConfig(1.0f, 1.0f, 0.0f, 0.0f), -10, -10);
        assertEquals(0.0f, clamped.xRatio(), 1e-6f);
        assertEquals(0.0f, clamped.yRatio(), 1e-6f);
    }

    @Test
    void applyOpacityPreservesZeroAlphaAndEnforcesMcFontFloor() {
        assertEquals(0x00123456, CombatHudLayout.applyOpacity(0x00123456, 0.50f));
        assertEquals(0xFFFFFFFF, CombatHudLayout.applyOpacity(0xFFFFFFFF, 1.00f));
        assertEquals(0x33FFFFFF, CombatHudLayout.applyOpacity(0xFFFFFFFF, 0.20f));

        // Alpha=5 * 0.20 = 1, must clamp to >= 8 so Minecraft Font renders with transparency instead of opaque 255
        int lowAlpha = CombatHudLayout.applyOpacity(0x05ABCDEF, 0.20f);
        assertEquals(8, (lowAlpha >>> 24) & 0xFF);
        assertEquals(0xABCDEF, lowAlpha & 0x00FFFFFF);
    }

    @Test
    void settingsRoundTripAndLegacyFallback() throws Exception {
        CombatClientSettings settings = new CombatClientSettings();
        settings.ensureLoaded(tempDir);

        assertEquals(HudPart.SKILL_BAR.defaultConfig(), settings.hudLayout(HudPart.SKILL_BAR));
        assertEquals(HudPart.HINT_PANEL.defaultConfig(), settings.hudLayout(HudPart.HINT_PANEL));
        assertEquals(HudPart.DUMMY_PANEL.defaultConfig(), settings.hudLayout(HudPart.DUMMY_PANEL));
        assertEquals(HudPart.RAID_HUD.defaultConfig(), settings.hudLayout(HudPart.RAID_HUD));
        assertEquals(HudPart.RAID_BANNER.defaultConfig(), settings.hudLayout(HudPart.RAID_BANNER));
        assertEquals(HudPart.PET_HUD.defaultConfig(), settings.hudLayout(HudPart.PET_HUD));
        assertEquals(HudPart.TARGET_BAR.defaultConfig(), settings.hudLayout(HudPart.TARGET_BAR));
        assertEquals(HudPart.MINIMAP_HUD.defaultConfig(), settings.hudLayout(HudPart.MINIMAP_HUD));
        assertEquals(HudPart.MAP_NAV_HUD.defaultConfig(), settings.hudLayout(HudPart.MAP_NAV_HUD));
        assertEquals(HudPart.LIFE_HUD.defaultConfig(), settings.hudLayout(HudPart.LIFE_HUD));

        settings.stepHudScale(HudPart.SKILL_BAR, CombatHudLayout.SCALE_STEP);
        settings.stepHudOpacity(HudPart.SKILL_BAR, -CombatHudLayout.OPACITY_STEP);
        settings.setHudPosition(HudPart.HINT_PANEL, 0.25f, 0.75f);
        settings.alignHudX(HudPart.DUMMY_PANEL, 0.50f);
        settings.setHudLayout(HudPart.RAID_HUD, new HudPartConfig(0.85f, 0.70f, 0.90f, 0.12f));
        settings.setHudLayout(HudPart.RAID_BANNER, new HudPartConfig(1.10f, 0.80f, 0.45f, 0.15f));
        settings.setHudLayout(HudPart.PET_HUD, new HudPartConfig(0.80f, 0.70f, 0.90f, 0.30f));
        settings.setHudLayout(HudPart.TARGET_BAR, new HudPartConfig(1.15f, 0.85f, 0.48f, 0.06f));
        settings.setHudLayout(HudPart.MINIMAP_HUD, new HudPartConfig(0.90f, 0.85f, 0.85f, 0.10f));
        settings.setHudLayout(HudPart.MAP_NAV_HUD, new HudPartConfig(1.10f, 0.90f, 0.45f, 0.05f));
        settings.setHudLayout(HudPart.LIFE_HUD, new HudPartConfig(1.00f, 0.80f, 0.05f, 0.95f));

        CombatClientSettings reloaded = new CombatClientSettings();
        reloaded.ensureLoaded(tempDir);
        assertEquals(0.90f, reloaded.hudLayout(HudPart.SKILL_BAR).scale(), 1e-6f);
        assertEquals(0.82f, reloaded.hudLayout(HudPart.SKILL_BAR).opacity(), 1e-6f);
        assertEquals(0.25f, reloaded.hudLayout(HudPart.HINT_PANEL).xRatio(), 1e-6f);
        assertEquals(0.75f, reloaded.hudLayout(HudPart.HINT_PANEL).yRatio(), 1e-6f);
        assertEquals(0.50f, reloaded.hudLayout(HudPart.DUMMY_PANEL).xRatio(), 1e-6f);
        assertEquals(0.18f, reloaded.hudLayout(HudPart.DUMMY_PANEL).yRatio(), 1e-6f);
        assertEquals(new HudPartConfig(0.85f, 0.70f, 0.90f, 0.12f), reloaded.hudLayout(HudPart.RAID_HUD));
        assertEquals(new HudPartConfig(1.10f, 0.80f, 0.45f, 0.15f), reloaded.hudLayout(HudPart.RAID_BANNER));
        assertEquals(new HudPartConfig(0.80f, 0.70f, 0.90f, 0.30f), reloaded.hudLayout(HudPart.PET_HUD));
        assertEquals(new HudPartConfig(1.15f, 0.85f, 0.48f, 0.06f), reloaded.hudLayout(HudPart.TARGET_BAR));
        assertEquals(new HudPartConfig(0.90f, 0.85f, 0.85f, 0.10f), reloaded.hudLayout(HudPart.MINIMAP_HUD));
        assertEquals(new HudPartConfig(1.10f, 0.90f, 0.45f, 0.05f), reloaded.hudLayout(HudPart.MAP_NAV_HUD));
        assertEquals(new HudPartConfig(1.00f, 0.80f, 0.05f, 0.95f), reloaded.hudLayout(HudPart.LIFE_HUD));

        reloaded.resetHudPart(HudPart.SKILL_BAR);
        reloaded.resetHudPart(HudPart.RAID_HUD);
        assertEquals(HudPart.SKILL_BAR.defaultConfig(), reloaded.hudLayout(HudPart.SKILL_BAR));
        assertEquals(HudPart.RAID_HUD.defaultConfig(), reloaded.hudLayout(HudPart.RAID_HUD));
        reloaded.resetAllHudLayouts();
        assertEquals(HudPart.HINT_PANEL.defaultConfig(), reloaded.hudLayout(HudPart.HINT_PANEL));
        assertEquals(HudPart.DUMMY_PANEL.defaultConfig(), reloaded.hudLayout(HudPart.DUMMY_PANEL));
        assertEquals(HudPart.RAID_BANNER.defaultConfig(), reloaded.hudLayout(HudPart.RAID_BANNER));
        assertEquals(HudPart.PET_HUD.defaultConfig(), reloaded.hudLayout(HudPart.PET_HUD));
        assertEquals(HudPart.TARGET_BAR.defaultConfig(), reloaded.hudLayout(HudPart.TARGET_BAR));
        assertEquals(HudPart.MINIMAP_HUD.defaultConfig(), reloaded.hudLayout(HudPart.MINIMAP_HUD));
        assertEquals(HudPart.MAP_NAV_HUD.defaultConfig(), reloaded.hudLayout(HudPart.MAP_NAV_HUD));
        assertEquals(HudPart.LIFE_HUD.defaultConfig(), reloaded.hudLayout(HudPart.LIFE_HUD));

        // Legacy combat.properties without any hud* keys
        Path legacyFile = tempDir.resolve("legacy-combat.properties");
        Files.writeString(
                legacyFile,
                "lifeFov=75\ncombatFov=105\nhintMode=COMPACT\n",
                StandardCharsets.UTF_8);
        CombatClientSettings legacy = new CombatClientSettings();
        legacy.loadFromFile(legacyFile);
        assertEquals(75, legacy.lifeFov());
        assertEquals(105, legacy.combatFov());
        assertEquals(CombatClientSettings.HintMode.COMPACT, legacy.hintMode());
        assertEquals(HudPart.SKILL_BAR.defaultConfig(), legacy.hudLayout(HudPart.SKILL_BAR));
        assertEquals(HudPart.HINT_PANEL.defaultConfig(), legacy.hudLayout(HudPart.HINT_PANEL));
        assertEquals(HudPart.DUMMY_PANEL.defaultConfig(), legacy.hudLayout(HudPart.DUMMY_PANEL));
        assertEquals(HudPart.JUKEBOX_HUD.defaultConfig(), legacy.hudLayout(HudPart.JUKEBOX_HUD));
        assertEquals(HudPart.RAID_HUD.defaultConfig(), legacy.hudLayout(HudPart.RAID_HUD));
        assertEquals(HudPart.RAID_BANNER.defaultConfig(), legacy.hudLayout(HudPart.RAID_BANNER));
        assertEquals(HudPart.PET_HUD.defaultConfig(), legacy.hudLayout(HudPart.PET_HUD));
        assertEquals(HudPart.TARGET_BAR.defaultConfig(), legacy.hudLayout(HudPart.TARGET_BAR));
        assertEquals(HudPart.MINIMAP_HUD.defaultConfig(), legacy.hudLayout(HudPart.MINIMAP_HUD));
        assertEquals(HudPart.MAP_NAV_HUD.defaultConfig(), legacy.hudLayout(HudPart.MAP_NAV_HUD));
        assertEquals(HudPart.LIFE_HUD.defaultConfig(), legacy.hudLayout(HudPart.LIFE_HUD));
        assertEquals(dev.fugu.companion.client.jukebox.JukeboxHudStyle.STONE_FULL, legacy.jukeboxHudStyle());
        assertTrue(legacy.jukeboxHudShowCover());
        assertTrue(legacy.jukeboxHudShowVisualizer());
        assertFalse(legacy.jukeboxHudCustomPosition());
    }

    @Test
    void computeRectPlacesRaidHudTopRightAndRaidBannerTopCenter() {
        ScreenRect raidHudRect =
                CombatHudLayout.computeRect(1280, 720, 136, 178, HudPart.RAID_HUD.defaultConfig());
        assertEquals(1280 - CombatHudLayout.SAFE_MARGIN_PX - 136, raidHudRect.x());
        assertEquals(CombatHudLayout.SAFE_MARGIN_PX, raidHudRect.y());
        assertEquals(136, raidHudRect.width());
        assertEquals(178, raidHudRect.height());

        ScreenRect raidBannerRect =
                CombatHudLayout.computeRect(1280, 720, 216, 33, HudPart.RAID_BANNER.defaultConfig());
        assertEquals((1280 - 216) / 2, raidBannerRect.x());
        assertTrue(raidBannerRect.y() >= 24);
        assertTrue(raidBannerRect.x() + raidBannerRect.width() < raidHudRect.x());

        ScreenRect targetBarRect =
                CombatHudLayout.computeRect(1280, 720, 192, 34, HudPart.TARGET_BAR.defaultConfig());
        assertEquals((1280 - 192) / 2, targetBarRect.x());
        assertEquals(55, targetBarRect.y());
        assertTrue(targetBarRect.y() >= 36);
    }

    @Test
    void jukeboxHudCustomizationsRoundTripAndResetCleanly() {
        Path jukeboxProps = tempDir.resolve("jukebox-hud-combat.properties");
        CombatClientSettings settings = new CombatClientSettings();
        settings.loadFromFile(jukeboxProps);

        assertEquals(dev.fugu.companion.client.jukebox.JukeboxHudStyle.STONE_FULL, settings.jukeboxHudStyle());
        assertTrue(settings.jukeboxHudShowCover());
        assertTrue(settings.jukeboxHudShowVisualizer());
        assertFalse(settings.jukeboxHudCustomPosition());

        assertEquals(dev.fugu.companion.client.jukebox.JukeboxHudStyle.WOOD_JUKEBOX, settings.cycleJukeboxHudStyle());
        assertFalse(settings.toggleJukeboxHudShowCover());
        assertFalse(settings.toggleJukeboxHudShowVisualizer());
        settings.stepHudScale(HudPart.JUKEBOX_HUD, CombatHudLayout.SCALE_STEP);
        assertFalse(settings.jukeboxHudCustomPosition(), "scaling alone should not force customPosition");
        settings.setHudPosition(HudPart.JUKEBOX_HUD, 0.30f, 0.40f);
        assertTrue(settings.jukeboxHudCustomPosition(), "positioning JUKEBOX_HUD enables customPosition");

        CombatClientSettings reloaded = new CombatClientSettings();
        reloaded.loadFromFile(jukeboxProps);
        assertEquals(dev.fugu.companion.client.jukebox.JukeboxHudStyle.WOOD_JUKEBOX, reloaded.jukeboxHudStyle());
        assertFalse(reloaded.jukeboxHudShowCover());
        assertFalse(reloaded.jukeboxHudShowVisualizer());
        assertTrue(reloaded.jukeboxHudCustomPosition());
        assertEquals(1.05f, reloaded.hudLayout(HudPart.JUKEBOX_HUD).scale(), 1e-6f);
        assertEquals(0.30f, reloaded.hudLayout(HudPart.JUKEBOX_HUD).xRatio(), 1e-6f);

        reloaded.resetHudPart(HudPart.JUKEBOX_HUD);
        assertEquals(HudPart.JUKEBOX_HUD.defaultConfig(), reloaded.hudLayout(HudPart.JUKEBOX_HUD));
        assertEquals(dev.fugu.companion.client.jukebox.JukeboxHudStyle.STONE_FULL, reloaded.jukeboxHudStyle());
        assertTrue(reloaded.jukeboxHudShowCover());
        assertTrue(reloaded.jukeboxHudShowVisualizer());
        assertFalse(reloaded.jukeboxHudCustomPosition());

        reloaded.setJukeboxHudStyle(dev.fugu.companion.client.jukebox.JukeboxHudStyle.SLIM_SEEK);
        reloaded.alignHudX(HudPart.JUKEBOX_HUD, 0.50f);
        assertTrue(reloaded.jukeboxHudCustomPosition());
        reloaded.resetAllHudLayouts();
        assertEquals(dev.fugu.companion.client.jukebox.JukeboxHudStyle.STONE_FULL, reloaded.jukeboxHudStyle());
        assertFalse(reloaded.jukeboxHudCustomPosition());
    }

    @Test
    void transientPositionUpdatesInMemoryOnlyUntilFlushed() {
        Path propsFile = tempDir.resolve("transient-combat.properties");
        CombatClientSettings settings = new CombatClientSettings();
        settings.loadFromFile(propsFile);

        HudPartConfig transientCfg = settings.setHudPositionTransient(HudPart.SKILL_BAR, 0.15f, 0.35f);
        assertEquals(0.15f, transientCfg.xRatio(), 1e-6f); 
        assertEquals(0.35f, transientCfg.yRatio(), 1e-6f);
        assertEquals(0.15f, settings.hudLayout(HudPart.SKILL_BAR).xRatio(), 1e-6f);
        assertEquals(0.35f, settings.hudLayout(HudPart.SKILL_BAR).yRatio(), 1e-6f);

        CombatClientSettings beforeFlush = new CombatClientSettings();
        beforeFlush.loadFromFile(propsFile);
        assertEquals(HudPart.SKILL_BAR.defaultConfig(), beforeFlush.hudLayout(HudPart.SKILL_BAR));

        settings.flush();
        CombatClientSettings afterFlush = new CombatClientSettings();
        afterFlush.loadFromFile(propsFile);
        assertEquals(0.15f, afterFlush.hudLayout(HudPart.SKILL_BAR).xRatio(), 1e-6f);
        assertEquals(0.35f, afterFlush.hudLayout(HudPart.SKILL_BAR).yRatio(), 1e-6f);
    }

    @Test
    void skillBarDefaultLayoutRemainsBoundedAndClearOfBottomAcrossResolutions() {
        int[][] resolutions = {{320, 180}, {427, 240}, {480, 270}, {640, 360}, {1280, 720}};
        HudPartConfig skillCfg = HudPart.SKILL_BAR.defaultConfig();
        for (int[] res : resolutions) {
            int w = res[0];
            int h = res[1];
            ScreenRect r = CombatHudLayout.computeRect(w, h, 278, 56, skillCfg);
            assertTrue(r.x() >= 0 && r.x() + r.width() <= w, "x out of bounds at " + w + "x" + h);
            assertTrue(r.y() >= 0 && r.y() + r.height() <= h, "y out of bounds at " + w + "x" + h);
            assertTrue(
                    r.y() + r.height() <= h - Math.round(h * 0.14f),
                    "Skill bar sits too close to bottom vanilla bars at " + w + "x" + h + ": " + r);
        }
    }
}
