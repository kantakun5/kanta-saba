package dev.fugu.companion.client.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPartConfig;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CombatClientSettingsTest {
    @TempDir
    Path tempDir;

    @Test
    void writesDefaultsAndPersistsClampedChanges() throws Exception {
        CombatClientSettings settings = new CombatClientSettings();
        settings.ensureLoaded(tempDir);

        Path props = tempDir.resolve("config").resolve("fugu-companion").resolve("combat.properties");
        assertTrue(Files.isRegularFile(props));
        assertEquals(0, settings.lifeFov());
        assertEquals(90, settings.combatFov());
        assertTrue(settings.rememberCombatPerspective());
        assertEquals(CombatClientSettings.Perspective.THIRD_PERSON_BACK, settings.lastCombatPerspective());
        assertEquals(CombatClientSettings.ShoulderSide.RIGHT, settings.shoulderSide());
        assertEquals(2.6, settings.shoulderDistance(), 1e-6);
        assertEquals(0.68, settings.shoulderOffset(), 1e-6);
        assertEquals(0.22, settings.shoulderHeight(), 1e-6);
        assertEquals("", settings.motionDir());
        assertEquals(CombatClientSettings.HintMode.FULL, settings.hintMode());
        assertTrue(settings.autoSwitchPerspective());
        assertTrue(settings.showInventoryStatsOverlay());
        assertEquals(CombatClientSettings.VfxDensity.CLEAN, settings.vfxDensity());
        assertTrue(settings.showVirtualOffhand());
        assertTrue(settings.showDamagePopups());
        assertTrue(settings.showRangeTelegraphs());
        assertTrue(settings.showJobAuras());
        assertTrue(settings.showReticleHud());
        assertTrue(settings.cdReadyAudio());
        assertTrue(settings.peerVfxDimming());

        settings.setLifeFov(30); // clamped to 50
        assertEquals(50, settings.lifeFov());
        settings.setCombatFov(140); // clamped to 120
        assertEquals(120, settings.combatFov());
        settings.setLifeFov(-5); // 0 = vanilla
        assertEquals(0, settings.lifeFov());

        settings.setLastCombatPerspective(CombatClientSettings.Perspective.FIRST_PERSON);
        settings.toggleShoulderSide();
        settings.setShoulderDistance(9.0); // clamped to 4.5
        assertEquals(4.0, settings.stepShoulderDistance(-0.5), 1e-6);
        assertEquals(4.5, settings.stepShoulderDistance(2.0), 1e-6);
        settings.setShoulderOffset(0.1); // clamped to 0.3
        assertEquals(0.3, settings.shoulderOffset(), 1e-6);
        settings.setShoulderOffset(2.5); // clamped to 1.2
        assertEquals(1.2, settings.shoulderOffset(), 1e-6);
        settings.setShoulderHeight(-1.0); // clamped to 0.0
        assertEquals(0.0, settings.shoulderHeight(), 1e-6);
        settings.setShoulderHeight(1.5); // clamped to 0.6
        assertEquals(0.6, settings.shoulderHeight(), 1e-6);
        settings.setMotionDir("C:\\テスト\\motions");
        settings.cycleHintMode();
        settings.toggleRememberCombatPerspective();
        settings.setAutoSwitchPerspective(false);
        assertFalse(settings.toggleInventoryStatsOverlay());
        assertEquals(CombatClientSettings.VfxDensity.FULL, settings.cycleVfxDensity());
        assertEquals(CombatClientSettings.VfxDensity.LOW, settings.cycleVfxDensity());
        assertEquals(CombatClientSettings.VfxDensity.CLEAN, settings.cycleVfxDensity());
        settings.setVfxDensity(CombatClientSettings.VfxDensity.LOW);
        assertFalse(settings.toggleShowVirtualOffhand());
        assertFalse(settings.toggleShowDamagePopups());
        assertFalse(settings.toggleShowRangeTelegraphs());
        assertFalse(settings.toggleShowJobAuras());
        assertFalse(settings.toggleShowReticleHud());
        assertFalse(settings.toggleCdReadyAudio());
        assertFalse(settings.togglePeerVfxDimming());

        CombatClientSettings reloaded = new CombatClientSettings();
        reloaded.ensureLoaded(tempDir);
        assertEquals(0, reloaded.lifeFov());
        assertEquals(120, reloaded.combatFov());
        assertFalse(reloaded.rememberCombatPerspective());
        assertEquals(CombatClientSettings.Perspective.FIRST_PERSON, reloaded.lastCombatPerspective());
        assertEquals(CombatClientSettings.ShoulderSide.LEFT, reloaded.shoulderSide());
        assertEquals(4.5, reloaded.shoulderDistance(), 1e-6);
        assertEquals(1.2, reloaded.shoulderOffset(), 1e-6);
        assertEquals(0.6, reloaded.shoulderHeight(), 1e-6);
        assertEquals("C:\\テスト\\motions", reloaded.motionDir());
        assertEquals(CombatClientSettings.HintMode.COMPACT, reloaded.hintMode());
        assertFalse(reloaded.autoSwitchPerspective());
        assertFalse(reloaded.showInventoryStatsOverlay());
        assertTrue(reloaded.toggleInventoryStatsOverlay());
        assertTrue(reloaded.showInventoryStatsOverlay());
        assertEquals(CombatClientSettings.VfxDensity.LOW, reloaded.vfxDensity());
        assertFalse(reloaded.showVirtualOffhand());
        assertTrue(reloaded.toggleShowVirtualOffhand());
        assertFalse(reloaded.showDamagePopups());
        assertTrue(reloaded.toggleShowDamagePopups());
        assertFalse(reloaded.showRangeTelegraphs());
        assertTrue(reloaded.toggleShowRangeTelegraphs());
        assertFalse(reloaded.showJobAuras());
        assertTrue(reloaded.toggleShowJobAuras());
        assertFalse(reloaded.showReticleHud());
        assertTrue(reloaded.toggleShowReticleHud());
        assertFalse(reloaded.cdReadyAudio());
        assertTrue(reloaded.toggleCdReadyAudio());
        assertFalse(reloaded.peerVfxDimming());
        assertTrue(reloaded.togglePeerVfxDimming());
        reloaded.setVfxDensity(CombatClientSettings.VfxDensity.FULL);

        CombatClientSettings reloadedOn = new CombatClientSettings();
        reloadedOn.ensureLoaded(tempDir);
        assertTrue(reloadedOn.showInventoryStatsOverlay());
        assertEquals(CombatClientSettings.VfxDensity.FULL, reloadedOn.vfxDensity());
        assertTrue(reloadedOn.showVirtualOffhand());
        assertTrue(reloadedOn.showDamagePopups());
        assertTrue(reloadedOn.showRangeTelegraphs());
        assertTrue(reloadedOn.showJobAuras());
        assertTrue(reloadedOn.showReticleHud());
        assertTrue(reloadedOn.cdReadyAudio());
        assertTrue(reloadedOn.peerVfxDimming());
    }

    @Test
    void handlesInvalidConfigValuesGracefully() throws Exception {
        Path cfg = tempDir.resolve("combat.properties");
        Files.writeString(
                cfg,
                "lifeFov=abc\ncombatFov=10\nlastCombatPerspective=NOPE\nhintMode=BAD\nvfxDensity=INVALID\nshowVirtualOffhand=maybe\nshowDamagePopups=invalid\nshowRangeTelegraphs=nope\nshowJobAuras=???\nshowReticleHud=err\ncdReadyAudio=bad\npeerVfxDimming=wat\nshoulderDistance=NaN\nshoulderOffset=bad\nshoulderHeight=Infinity\nshowInventoryStatsOverlay=not_bool\n",
                StandardCharsets.UTF_8);
        CombatClientSettings settings = new CombatClientSettings();
        settings.loadFromFile(cfg);
        assertEquals(0, settings.lifeFov());
        assertEquals(50, settings.combatFov());
        assertEquals(CombatClientSettings.Perspective.THIRD_PERSON_BACK, settings.lastCombatPerspective());
        assertEquals(CombatClientSettings.HintMode.FULL, settings.hintMode());
        assertEquals(2.6, settings.shoulderDistance(), 1e-6);
        assertEquals(0.68, settings.shoulderOffset(), 1e-6);
        assertEquals(0.22, settings.shoulderHeight(), 1e-6);
        assertEquals("", settings.motionDir());
        assertTrue(settings.showInventoryStatsOverlay());
        assertEquals(CombatClientSettings.VfxDensity.CLEAN, settings.vfxDensity());
        assertTrue(settings.showVirtualOffhand());
        assertTrue(settings.showDamagePopups());
        assertTrue(settings.showRangeTelegraphs());
        assertTrue(settings.showJobAuras());
        assertTrue(settings.showReticleHud());
        assertTrue(settings.cdReadyAudio());
        assertTrue(settings.peerVfxDimming());
    }

    @Test
    void legacyTenPartFileKeepsExistingValuesAndDefaultsLifeHudThenSavesElevenParts() throws Exception {
        Path legacy = tempDir.resolve("legacy-ten-parts.properties");
        // A pre-B-245c file: only the original 10 parts, each with distinctive values.
        Files.writeString(
                legacy,
                String.join(
                        "\n",
                        "lifeFov=70",
                        "combatFov=95",
                        "hudSkillBarScale=1.10",
                        "hudSkillBarOpacity=0.80",
                        "hudSkillBarX=0.40",
                        "hudSkillBarY=0.70",
                        "hudHintScale=0.90",
                        "hudHintOpacity=0.70",
                        "hudHintX=0.05",
                        "hudHintY=0.90",
                        "hudDummyScale=0.95",
                        "hudDummyOpacity=0.85",
                        "hudDummyX=0.90",
                        "hudDummyY=0.25",
                        "hudJukeboxScale=1.05",
                        "hudJukeboxOpacity=0.90",
                        "hudJukeboxX=0.02",
                        "hudJukeboxY=0.40",
                        "hudRaidHudScale=0.85",
                        "hudRaidHudOpacity=0.75",
                        "hudRaidHudX=0.95",
                        "hudRaidHudY=0.05",
                        "hudRaidBannerScale=1.15",
                        "hudRaidBannerOpacity=0.85",
                        "hudRaidBannerX=0.45",
                        "hudRaidBannerY=0.12",
                        "hudPetScale=0.80",
                        "hudPetOpacity=0.65",
                        "hudPetX=0.10",
                        "hudPetY=0.20",
                        "hudTargetBarScale=1.05",
                        "hudTargetBarOpacity=0.88",
                        "hudTargetBarX=0.55",
                        "hudTargetBarY=0.08",
                        "hudMinimapScale=0.90",
                        "hudMinimapOpacity=0.80",
                        "hudMinimapX=0.90",
                        "hudMinimapY=0.05",
                        "hudMapNavScale=1.00",
                        "hudMapNavOpacity=0.90",
                        "hudMapNavX=0.50",
                        "hudMapNavY=0.02",
                        ""),
                StandardCharsets.UTF_8);

        CombatClientSettings migrated = new CombatClientSettings();
        migrated.loadFromFile(legacy);

        // Existing 10 parts keep their stored values verbatim.
        assertEquals(new HudPartConfig(1.10f, 0.80f, 0.40f, 0.70f), migrated.hudLayout(HudPart.SKILL_BAR));
        assertEquals(new HudPartConfig(0.90f, 0.70f, 0.05f, 0.90f), migrated.hudLayout(HudPart.HINT_PANEL));
        assertEquals(new HudPartConfig(0.95f, 0.85f, 0.90f, 0.25f), migrated.hudLayout(HudPart.DUMMY_PANEL));
        assertEquals(new HudPartConfig(1.05f, 0.90f, 0.02f, 0.40f), migrated.hudLayout(HudPart.JUKEBOX_HUD));
        assertEquals(new HudPartConfig(0.85f, 0.75f, 0.95f, 0.05f), migrated.hudLayout(HudPart.RAID_HUD));
        assertEquals(new HudPartConfig(1.15f, 0.85f, 0.45f, 0.12f), migrated.hudLayout(HudPart.RAID_BANNER));
        assertEquals(new HudPartConfig(0.80f, 0.65f, 0.10f, 0.20f), migrated.hudLayout(HudPart.PET_HUD));
        assertEquals(new HudPartConfig(1.05f, 0.88f, 0.55f, 0.08f), migrated.hudLayout(HudPart.TARGET_BAR));
        assertEquals(new HudPartConfig(0.90f, 0.80f, 0.90f, 0.05f), migrated.hudLayout(HudPart.MINIMAP_HUD));
        assertEquals(new HudPartConfig(1.00f, 0.90f, 0.50f, 0.02f), migrated.hudLayout(HudPart.MAP_NAV_HUD));
        // Only the missing 11th part falls back to its default.
        assertEquals(HudPart.LIFE_HUD.defaultConfig(), migrated.hudLayout(HudPart.LIFE_HUD));

        // Saving after migration writes all 11 parts (hudLifeHud* keys appear).
        migrated.flush();
        String saved = Files.readString(legacy, StandardCharsets.UTF_8);
        assertTrue(saved.contains("hudLifeHudScale=0.85"), saved);
        assertTrue(saved.contains("hudLifeHudOpacity=0.92"), saved);
        assertTrue(saved.contains("hudLifeHudX=0.01"), saved);
        assertTrue(saved.contains("hudLifeHudY=0.99"), saved);
        assertTrue(saved.contains("hudSkillBarScale=1.1"), saved);
        assertTrue(saved.contains("hudMapNavScale=1.0"), saved);

        CombatClientSettings reloaded = new CombatClientSettings();
        reloaded.loadFromFile(legacy);
        assertEquals(new HudPartConfig(1.10f, 0.80f, 0.40f, 0.70f), reloaded.hudLayout(HudPart.SKILL_BAR));
        assertEquals(HudPart.LIFE_HUD.defaultConfig(), reloaded.hudLayout(HudPart.LIFE_HUD));
    }

    @Test
    void lifeHudRoundTripsAndResetsIndividuallyAndWithAllParts() throws Exception {
        Path cfg = tempDir.resolve("life-hud-roundtrip.properties");
        CombatClientSettings settings = new CombatClientSettings();
        settings.loadFromFile(cfg);
        assertEquals(HudPart.LIFE_HUD.defaultConfig(), settings.hudLayout(HudPart.LIFE_HUD));

        settings.setHudLayout(HudPart.LIFE_HUD, new HudPartConfig(0.70f, 0.60f, 0.20f, 0.85f));
        settings.setHudLayout(HudPart.SKILL_BAR, new HudPartConfig(1.20f, 0.95f, 0.50f, 0.80f));

        CombatClientSettings reloaded = new CombatClientSettings();
        reloaded.loadFromFile(cfg);
        assertEquals(new HudPartConfig(0.70f, 0.60f, 0.20f, 0.85f), reloaded.hudLayout(HudPart.LIFE_HUD));

        reloaded.resetHudPart(HudPart.LIFE_HUD);
        assertEquals(HudPart.LIFE_HUD.defaultConfig(), reloaded.hudLayout(HudPart.LIFE_HUD));
        assertEquals(new HudPartConfig(1.20f, 0.95f, 0.50f, 0.80f), reloaded.hudLayout(HudPart.SKILL_BAR));

        reloaded.setHudLayout(HudPart.LIFE_HUD, new HudPartConfig(0.70f, 0.60f, 0.20f, 0.85f));
        reloaded.resetAllHudLayouts();
        for (HudPart part : HudPart.values()) {
            assertEquals(part.defaultConfig(), reloaded.hudLayout(part), part.key());
        }

        CombatClientSettings afterReset = new CombatClientSettings();
        afterReset.loadFromFile(cfg);
        assertEquals(HudPart.LIFE_HUD.defaultConfig(), afterReset.hudLayout(HudPart.LIFE_HUD));
        assertEquals(HudPart.SKILL_BAR.defaultConfig(), afterReset.hudLayout(HudPart.SKILL_BAR));
    }
}
