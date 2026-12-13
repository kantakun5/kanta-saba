package dev.fugu.companion.client.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
}
