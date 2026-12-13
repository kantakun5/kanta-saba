package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatStateSnapshot;
import dev.fugu.companion.client.combat.CombatStateSnapshot.SkillSlotState;
import dev.fugu.companion.client.combat.CombatStateSnapshot.TargetSnapshot;
import dev.fugu.companion.client.combat.SkillIconCatalog;
import dev.fugu.companion.client.combat.SkillIconCatalog.IconCell;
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
