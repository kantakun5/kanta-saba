package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudLayout.ScreenRect;
import dev.fugu.companion.client.combat.CombatStateSnapshot;
import dev.fugu.companion.client.combat.CombatStateSnapshot.SkillSlotState;
import dev.fugu.companion.client.combat.CombatStateSnapshot.TargetSnapshot;
import dev.fugu.companion.client.combat.SkillIconCatalog;
import dev.fugu.companion.client.combat.SkillIconCatalog.IconCell;
import dev.fugu.companion.fabric.client.CombatHudOverlay.CooldownTransition;
import dev.fugu.companion.fabric.client.CombatHudOverlay.RectBounds;
import dev.fugu.companion.fabric.client.CombatHudOverlay.ReticleGeometry;
import dev.fugu.companion.fabric.client.CombatMenuScreen.RightPaneLayout;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

final class CombatB241PhaseB2dHudTest {
    private static final String ATLAS_RESOURCE =
            "assets/fugu-companion/textures/gui/combat_skill_icons.png";

    @Test
    void atlasLoadsWithExactDimensionsAndEveryMappedTileHasCrispDistinctPixels() throws Exception {
        BufferedImage atlas;
        try (InputStream in =
                CombatB241PhaseB2dHudTest.class.getClassLoader().getResourceAsStream(ATLAS_RESOURCE)) {
            assertNotNull(in, "Missing atlas resource: " + ATLAS_RESOURCE);
            atlas = ImageIO.read(in);
        }
        assertNotNull(atlas, "Failed to decode atlas PNG");
        assertEquals(SkillIconCatalog.ATLAS_W, atlas.getWidth());
        assertEquals(SkillIconCatalog.ATLAS_H, atlas.getHeight());
        assertTrue(atlas.getColorModel().hasAlpha(), "Atlas PNG must have an alpha channel");

        List<IconCell> allMapped = new ArrayList<>();
        for (String skillId : SkillIconCatalog.allSkillIds()) {
            allMapped.add(SkillIconCatalog.iconForSkill(skillId, "", ""));
        }
        List<String> jobs = List.of("warrior", "assassin", "hunter", "mage", "priest", "necromancer");
        for (String job : jobs) {
            allMapped.add(SkillIconCatalog.iconForJob(job));
        }
        allMapped.add(SkillIconCatalog.iconForDodge());
        allMapped.add(SkillIconCatalog.iconForHeavy());
        allMapped.add(SkillIconCatalog.iconForUltCrown());
        for (String elem : List.of("fire", "ice", "lightning", "holy", "poison", "shadow", "wind")) {
            allMapped.add(SkillIconCatalog.iconForElement(elem));
        }
        for (String debuff : SkillIconCatalog.allDebuffCodes()) {
            allMapped.add(SkillIconCatalog.iconForDebuff(debuff));
        }
        allMapped.add(SkillIconCatalog.iconForBoss());
        allMapped.add(SkillIconCatalog.iconForTargetReticle());

        Set<String> globalHashes = new HashSet<>();
        for (IconCell cell : allMapped) {
            int opaqueCount = countOpaquePixels(atlas, cell);
            assertTrue(
                    opaqueCount >= 24,
                    "Atlas tile index " + cell.index() + " has too few opaque pixels: " + opaqueCount);
            String hash = tilePixelHash(atlas, cell);
            assertTrue(
                    globalHashes.add(hash),
                    "Duplicate pixel hash detected at tile index " + cell.index());
        }

        // Verify each job's 8 skills explicitly have 8 distinct pixel hashes
        for (String job : jobs) {
            Set<String> jobHashes = new HashSet<>();
            for (String skillId : SkillIconCatalog.allSkillIds()) {
                if (skillId.startsWith(job + "_")) {
                    IconCell cell = SkillIconCatalog.iconForSkill(skillId, job, "");
                    assertTrue(
                            jobHashes.add(tilePixelHash(atlas, cell)),
                            "Duplicate skill tile hash within job " + job + " for " + skillId);
                }
            }
            assertEquals(8, jobHashes.size(), "Expected 8 distinct skill tiles for job " + job);
        }
    }

    @Test
    void hudLayoutScreenOrdersContainAllHudPartsIncludingTargetBar() {
        Set<HudPart> expected = EnumSet.allOf(HudPart.class);
        Set<HudPart> drawSet = EnumSet.noneOf(HudPart.class);
        for (HudPart part : CombatHudLayoutScreen.DRAW_ORDER) {
            assertTrue(drawSet.add(part), "Duplicate in DRAW_ORDER: " + part);
            assertFalse(
                    CombatHudLayoutScreen.compactPartName(part).isBlank(),
                    "Blank compactPartName for " + part);
        }
        assertEquals(expected, drawSet);
        assertTrue(drawSet.contains(HudPart.TARGET_BAR));

        Set<HudPart> hitSet = EnumSet.noneOf(HudPart.class);
        for (HudPart part : CombatHudLayoutScreen.HIT_ORDER) {
            assertTrue(hitSet.add(part), "Duplicate in HIT_ORDER: " + part);
        }
        assertEquals(expected, hitSet);
    }

    @Test
    void combatMenuRightPaneFitsWithoutOverlapInCompactAndNormalHeights() {
        for (int[] dims : new int[][] {
                {427, 240}, {427, 268}, {480, 270}, {480, 293}, {480, 294}, {640, 240}, {640, 360}, {1280, 720}
        }) {
            int w = dims[0];
            int h = dims[1];
            RightPaneLayout layout = CombatMenuScreen.computeRightPaneLayout(w, h);
            assertTrue(layout.startY() > 26, "Top row overlaps header bar at " + w + "x" + h);
            assertTrue(
                    layout.bottomY() <= h - 4,
                    "Bottom row exceeds screen margin at " + w + "x" + h + ": bottomY=" + layout.bottomY());
            assertTrue(layout.rightX() > 0 && layout.rightX() + layout.rightW() <= w - 8);
            assertTrue(layout.halfW() >= 65, "halfW too narrow at " + w + "x" + h + ": " + layout.halfW());
            int[] ys = layout.rowY();
            assertEquals(14, ys.length);
            for (int i = 0; i < ys.length; i++) {
                assertTrue(
                        ys[i] >= 0 && ys[i] + layout.rowH() <= h - 4,
                        "Row " + i + " out of vertical bounds at " + w + "x" + h);
            }
            for (int i = 0; i < ys.length - 1; i++) {
                assertTrue(
                        ys[i] + layout.rowH() <= ys[i + 1],
                        "Row " + i + " overlaps row " + (i + 1) + " at " + w + "x" + h);
            }
        }
    }

    @Test
    void hudOverlayDimensionsAndPreviewSnapshotsAreValid() {
        int[] skillBase = CombatHudOverlay.measureSkillBarBase();
        assertTrue(skillBase[0] >= 270 && skillBase[1] >= 54);
        int[] targetBase = CombatHudOverlay.measureTargetBarBase();
        assertEquals(CombatHudOverlay.TARGET_BAR_BASE_W, targetBase[0]);
        assertEquals(CombatHudOverlay.TARGET_BAR_BASE_H, targetBase[1]);

        TargetSnapshot previewTarget = CombatHudOverlay.previewTarget();
        assertTrue(previewTarget.active());
        assertFalse(previewTarget.name().isBlank());
        assertFalse(previewTarget.debuffs().isEmpty());

        CombatStateSnapshot previewSnap = CombatHudOverlay.previewSnapshot();
        assertEquals(6, previewSnap.slots().size());
        for (SkillSlotState slot : previewSnap.slots()) {
            assertTrue(
                    SkillIconCatalog.allSkillIds().contains(slot.id()),
                    "Preview skill id should map to a real icon: " + slot.id());
        }
        assertEquals(CombatSkillIcons.ATLAS_TEX.getNamespace(), "fugu-companion");
        Set<Integer> headerColors = new HashSet<>();
        for (String job : List.of("warrior", "assassin", "hunter", "mage", "priest", "necromancer")) {
            int color = CombatHudOverlay.jobHeaderTextColor(job);
            assertEquals(0xFF000000, color & 0xFF000000);
            assertTrue(headerColors.add(color), "Distinct header color for " + job);
        }
    }

    @Test
    void combatMenuRow12SplitFitsWithoutOverlapAcrossResolutions() {
        for (int[] dims : new int[][] {
                {427, 240}, {480, 270}, {480, 293}, {480, 294}, {640, 360}, {1280, 720}
        }) {
            int w = dims[0];
            int h = dims[1];
            RightPaneLayout layout = CombatMenuScreen.computeRightPaneLayout(w, h);
            int leftX1 = layout.rightX();
            int leftX2 = leftX1 + layout.halfW();
            int rightX1 = layout.rightX() + layout.halfW() + 4;
            int rightX2 = rightX1 + layout.halfW();
            int row12Y = layout.rowY()[12];
            assertTrue(leftX2 <= rightX1, "Row 12 left/right overlap at " + w + "x" + h);
            assertEquals(4, rightX1 - leftX2, "Row 12 gap must be 4px at " + w + "x" + h);
            assertTrue(
                    rightX2 <= layout.rightX() + layout.rightW(),
                    "Row 12 right button exceeds right pane at " + w + "x" + h);
            assertTrue(row12Y + layout.rowH() <= layout.rowY()[13]);
            assertTrue(row12Y + layout.rowH() <= h - 4);
        }
    }

    @Test
    void peripheralReticleLeavesCrosshairUnobstructedAndAvoidsDefaultSkillBar() {
        int[] skillBase = CombatHudOverlay.measureSkillBarBase();
        for (int[] dims : new int[][] {
                {427, 240}, {480, 270}, {480, 293}, {480, 294}, {640, 360}, {1280, 720}
        }) {
            int sw = dims[0];
            int sh = dims[1];
            ScreenRect skillBar =
                    CombatHudLayout.computeRect(
                            sw, sh, skillBase[0], skillBase[1], HudPart.SKILL_BAR.defaultConfig());
            for (float scale : new float[] {1.0f, 1.32f}) {
                for (boolean reduceMotion : new boolean[] {false, true}) {
                    ReticleGeometry geom =
                            CombatHudOverlay.computeReticleGeometry(sw, sh, scale, reduceMotion);
                    RectBounds crosshair = geom.crosshairBox();
                    assertEquals(9, crosshair.x2() - crosshair.x1());
                    assertEquals(9, crosshair.y2() - crosshair.y1());
                    assertFalse(crosshair.overlaps(skillBar), "Crosshair overlaps skill bar at " + sw + "x" + sh);

                    for (int i = 0; i < geom.markerTicks().length; i++) {
                        RectBounds tick = geom.markerTicks()[i];
                        assertFalse(
                                tick.overlaps(crosshair),
                                "Hit marker tick " + i + " overlaps 9x9 crosshair at " + sw + "x" + sh);
                        assertFalse(
                                tick.overlaps(skillBar),
                                "Hit marker tick " + i + " overlaps default skill bar at " + sw + "x" + sh);
                    }
                    assertFalse(
                            geom.comboArcBounds().overlaps(crosshair),
                            "Combo arc overlaps 9x9 crosshair at " + sw + "x" + sh);
                    assertTrue(
                            geom.comboArcBounds().y1() >= crosshair.y2(),
                            "Combo arc should sit below crosshair at " + sw + "x" + sh);
                    assertFalse(
                            geom.comboArcBounds().overlaps(skillBar),
                            "Combo arc overlaps default skill bar at " + sw + "x" + sh);
                    assertFalse(
                            geom.justDodgePipBounds().overlaps(crosshair),
                            "Just-dodge pip overlaps 9x9 crosshair at " + sw + "x" + sh);
                    assertTrue(
                            geom.justDodgePipBounds().y2() <= crosshair.y1(),
                            "Just-dodge pip should sit above crosshair at " + sw + "x" + sh);
                    assertFalse(
                            geom.justDodgePipBounds().overlaps(skillBar),
                            "Just-dodge pip overlaps default skill bar at " + sw + "x" + sh);
                }
            }
        }
    }

    @Test
    void cooldownReadyAndDebuffPopInTransitionsWorkDeterministically() {
        CombatHudOverlay.resetAnimationStateForTests();

        // 0 -> 0 does not trigger ready flash
        CooldownTransition zeroToZero = CombatHudOverlay.recordCooldownTransition(0, 0L, 1000L);
        assertFalse(zeroToZero.justBecameReady());
        assertEquals(Long.MAX_VALUE, zeroToZero.readyElapsedMs());

        // >0 -> 0 triggers 260ms ready flash
        CooldownTransition onCd = CombatHudOverlay.recordCooldownTransition(0, 1500L, 1100L);
        assertFalse(onCd.justBecameReady());
        CooldownTransition readyNow = CombatHudOverlay.recordCooldownTransition(0, 0L, 2600L);
        assertTrue(readyNow.justBecameReady());
        assertEquals(0L, readyNow.readyElapsedMs());

        CooldownTransition withinFlash = CombatHudOverlay.recordCooldownTransition(0, 0L, 2750L);
        assertFalse(withinFlash.justBecameReady());
        assertEquals(150L, withinFlash.readyElapsedMs());
        assertTrue(withinFlash.readyElapsedMs() <= CombatHudOverlay.CD_READY_FLASH_MS);

        CooldownTransition afterFlash = CombatHudOverlay.recordCooldownTransition(0, 0L, 2861L);
        assertFalse(afterFlash.justBecameReady());
        assertTrue(afterFlash.readyElapsedMs() > CombatHudOverlay.CD_READY_FLASH_MS);

        // 80ms ready audio anti-spam debounce
        assertTrue(CombatHudOverlay.tryConsumeCdReadyAudioDebounce(3000L));
        assertFalse(CombatHudOverlay.tryConsumeCdReadyAudioDebounce(3050L));
        assertTrue(CombatHudOverlay.tryConsumeCdReadyAudioDebounce(3080L));

        // Target debuff pop-in (240ms TTL) + reset on deactivation / target change
        Map<String, Long> t0 =
                CombatHudOverlay.updateTargetDebuffPopIns("dummy|200|false", true, List.of("BURN"), 5000L);
        assertEquals(0L, t0.get("BURN"));

        Map<String, Long> t1 =
                CombatHudOverlay.updateTargetDebuffPopIns(
                        "dummy|200|false", true, List.of("BURN", "MARK"), 5120L);
        assertEquals(120L, t1.get("BURN"));
        assertEquals(0L, t1.get("MARK"));

        Map<String, Long> t2 =
                CombatHudOverlay.updateTargetDebuffPopIns(
                        "dummy|200|false", true, List.of("BURN", "MARK"), 5250L);
        assertTrue(t2.get("BURN") > CombatHudOverlay.DEBUFF_POP_TTL_MS);
        assertEquals(130L, t2.get("MARK"));
        assertTrue(t2.get("MARK") <= CombatHudOverlay.DEBUFF_POP_TTL_MS);

        // Deactivate resets debuff memory so re-acquiring same target pops in fresh
        assertTrue(
                CombatHudOverlay.updateTargetDebuffPopIns("dummy|200|false", false, List.of(), 5300L)
                        .isEmpty());
        Map<String, Long> t3 =
                CombatHudOverlay.updateTargetDebuffPopIns("dummy|200|false", true, List.of("BURN"), 5400L);
        assertEquals(0L, t3.get("BURN"));

        // Target key change resets debuff memory
        Map<String, Long> t4 =
                CombatHudOverlay.updateTargetDebuffPopIns("boss|1000|true", true, List.of("BURN"), 5500L);
        assertEquals(0L, t4.get("BURN"));
    }

    @Test
    void resetSessionStatePreventsFalseCooldownReadyAndResetsAudioDebounce() {
        CombatHudOverlay.resetSessionState();

        CooldownTransition seed = CombatHudOverlay.recordCooldownTransition(0, "warrior", "warrior_cleave", 0L, 1000L);
        assertFalse(seed.justBecameReady());
        CooldownTransition cooling = CombatHudOverlay.recordCooldownTransition(0, "warrior", "warrior_cleave", 1800L, 1100L);
        assertFalse(cooling.justBecameReady());

        assertTrue(CombatHudOverlay.tryConsumeCdReadyAudioDebounce(1150L));
        assertFalse(CombatHudOverlay.tryConsumeCdReadyAudioDebounce(1180L));

        // Simulate exiting combat mode / disconnect / level change
        CombatHudOverlay.resetSessionState();

        // Re-entering with ready skill must seed cleanly and never false-fire ready flash
        CooldownTransition reenter = CombatHudOverlay.recordCooldownTransition(0, "warrior", "warrior_cleave", 0L, 1190L);
        assertFalse(reenter.justBecameReady());
        assertEquals(Long.MAX_VALUE, reenter.readyElapsedMs());
        assertEquals(Long.MAX_VALUE, reenter.castElapsedMs());

        // Ready audio debounce should also have been reset
        assertTrue(CombatHudOverlay.tryConsumeCdReadyAudioDebounce(1190L));
    }

    @Test
    void jobSwitchAndSkillSwapPreventFalseReadyFlashWhileSameSkillStillFires() {
        CombatHudOverlay.resetSessionState();

        CombatHudOverlay.recordCooldownTransition(0, "warrior", "warrior_cleave", 0L, 1000L);
        CombatHudOverlay.recordCooldownTransition(0, "warrior", "warrior_cleave", 2000L, 1100L);
        CombatHudOverlay.recordCooldownTransition(1, "warrior", "warrior_slam", 0L, 1000L);
        CombatHudOverlay.recordCooldownTransition(1, "warrior", "warrior_slam", 3000L, 1100L);

        // Per-slot skill swap within same job from cooling skill to ready skill must not false-fire
        CooldownTransition skillSwap = CombatHudOverlay.recordCooldownTransition(0, "warrior", "warrior_whirlwind", 0L, 1200L);
        assertFalse(skillSwap.justBecameReady());
        assertEquals(Long.MAX_VALUE, skillSwap.readyElapsedMs());
        assertEquals(Long.MAX_VALUE, skillSwap.castElapsedMs());

        // Unchanged slot 1 still fires normally when its cooldown reaches zero
        CooldownTransition slot1Ready = CombatHudOverlay.recordCooldownTransition(1, "warrior", "warrior_slam", 0L, 4100L);
        assertTrue(slot1Ready.justBecameReady());
        assertEquals(0L, slot1Ready.readyElapsedMs());

        // Job switch from cooling skill to ready skill must not false-fire
        CombatHudOverlay.recordCooldownTransition(0, "warrior", "warrior_whirlwind", 2200L, 4200L);
        CooldownTransition jobSwitch = CombatHudOverlay.recordCooldownTransition(0, "mage", "mage_fireball", 0L, 4300L);
        assertFalse(jobSwitch.justBecameReady());
        assertEquals(Long.MAX_VALUE, jobSwitch.readyElapsedMs());
        assertEquals(Long.MAX_VALUE, jobSwitch.castElapsedMs());
    }

    @Test
    void targetDebuffPopInOutlineClearsHpBarBottomBorderAndFitsInsidePanel() {
        int hpBottomBorderY = CombatHudOverlay.TARGET_BAR_HP_Y + CombatHudOverlay.TARGET_BAR_HP_H - 1;
        int liftedChipY = CombatHudOverlay.targetDebuffChipY(50L, false);
        int liftedOutlineTopY = liftedChipY - 1;
        assertTrue(
                liftedOutlineTopY > hpBottomBorderY,
                "Pop-in outline top (y=" + liftedOutlineTopY + ") must stay strictly below HP bar bottom border (y=" + hpBottomBorderY + ")");

        int restingChipY = CombatHudOverlay.targetDebuffChipY(150L, false);
        int restingOutlineBottomY = (restingChipY - 1) + CombatHudOverlay.TARGET_DEBUFF_POP_OUTLINE_H - 1;
        int panelBottomBorderY = CombatHudOverlay.TARGET_BAR_BASE_H - 1;
        assertTrue(
                restingOutlineBottomY < panelBottomBorderY,
                "Debuff chip outline bottom (y=" + restingOutlineBottomY + ") must stay strictly inside panel bottom border (y=" + panelBottomBorderY + ")");
    }

    private static int countOpaquePixels(BufferedImage atlas, IconCell cell) {
        int count = 0;
        for (int dy = 0; dy < SkillIconCatalog.TILE_SIZE; dy++) {
            for (int dx = 0; dx < SkillIconCatalog.TILE_SIZE; dx++) {
                int argb = atlas.getRGB(cell.uPx() + dx, cell.vPx() + dy);
                if (((argb >>> 24) & 0xFF) > 0) {
                    count++;
                }
            }
        }
        return count;
    }

    private static String tilePixelHash(BufferedImage atlas, IconCell cell) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        ByteBuffer buf = ByteBuffer.allocate(SkillIconCatalog.TILE_SIZE * SkillIconCatalog.TILE_SIZE * 4);
        for (int dy = 0; dy < SkillIconCatalog.TILE_SIZE; dy++) {
            for (int dx = 0; dx < SkillIconCatalog.TILE_SIZE; dx++) {
                buf.putInt(atlas.getRGB(cell.uPx() + dx, cell.vPx() + dy));
            }
        }
        return HexFormat.of().formatHex(md.digest(buf.array()));
    }
}
