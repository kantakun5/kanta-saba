package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.client.combat.SkillIconCatalog;
import dev.fugu.companion.client.combat.SkillIconCatalog.IconCell;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

/**
 * Renders 16x16 pixel-art skill, job crest, dodge, ult crown, debuff, and target icons from the
 * {@code combat_skill_icons.png} (256x128, 16x8) atlas.
 */
public final class CombatSkillIcons {
    public static final Identifier ATLAS_TEX =
            Identifier.fromNamespaceAndPath("fugu-companion", "textures/gui/combat_skill_icons.png");
    public static final int ATLAS_W = SkillIconCatalog.ATLAS_W;
    public static final int ATLAS_H = SkillIconCatalog.ATLAS_H;
    public static final int TILE_SIZE = SkillIconCatalog.TILE_SIZE;

    private CombatSkillIcons() {}

    public static void drawCell(GuiGraphicsExtractor g, IconCell cell, int x, int y, int size) {
        drawCell(g, cell, x, y, size, 1.0f);
    }

    public static void drawCell(
            GuiGraphicsExtractor g, IconCell cell, int x, int y, int size, float opacity) {
        int argb = opacity >= 0.999f ? 0xFFFFFFFF : CombatHudLayout.applyOpacity(0xFFFFFFFF, opacity);
        drawCellTinted(g, cell, x, y, size, argb);
    }

    public static void drawCellTinted(
            GuiGraphicsExtractor g, IconCell cell, int x, int y, int size, int argb) {
        if (g == null || cell == null || size <= 0) {
            return;
        }
        g.blit(
                RenderPipelines.GUI_TEXTURED,
                ATLAS_TEX,
                x,
                y,
                (float) cell.uPx(),
                (float) cell.vPx(),
                size,
                size,
                TILE_SIZE,
                TILE_SIZE,
                ATLAS_W,
                ATLAS_H,
                argb);
    }

    public static void drawSkill(
            GuiGraphicsExtractor g,
            String skillId,
            String jobId,
            int slotIndex,
            int x,
            int y,
            int size) {
        drawSkill(g, skillId, jobId, slotIndex, x, y, size, 1.0f);
    }

    public static void drawSkill(
            GuiGraphicsExtractor g,
            String skillId,
            String jobId,
            int slotIndex,
            int x,
            int y,
            int size,
            float opacity) {
        drawCell(g, resolveSkillCell(skillId, jobId, "", slotIndex), x, y, size, opacity);
    }

    public static void drawSkill(
            GuiGraphicsExtractor g,
            String skillId,
            String jobId,
            String element,
            int slotIndex,
            int x,
            int y,
            int size,
            float opacity) {
        drawCell(g, resolveSkillCell(skillId, jobId, element, slotIndex), x, y, size, opacity);
    }

    public static void drawSkill(
            GuiGraphicsExtractor g,
            String skillId,
            String jobId,
            String element,
            int x,
            int y,
            int size,
            float opacity) {
        drawCell(g, resolveSkillCell(skillId, jobId, element, -1), x, y, size, opacity);
    }

    public static void drawSkillTinted(
            GuiGraphicsExtractor g,
            String skillId,
            String jobId,
            String element,
            int slotIndex,
            int x,
            int y,
            int size,
            int argb) {
        drawCellTinted(g, resolveSkillCell(skillId, jobId, element, slotIndex), x, y, size, argb);
    }

    public static void drawJobCrest(
            GuiGraphicsExtractor g, String jobId, int x, int y, int size) {
        drawJobCrest(g, jobId, x, y, size, 1.0f);
    }

    public static void drawJobCrest(
            GuiGraphicsExtractor g, String jobId, int x, int y, int size, float opacity) {
        drawCell(g, SkillIconCatalog.iconForJob(jobId), x, y, size, opacity);
    }

    public static void drawDodge(GuiGraphicsExtractor g, int x, int y, int size) {
        drawDodge(g, x, y, size, 1.0f);
    }

    public static void drawDodge(GuiGraphicsExtractor g, int x, int y, int size, float opacity) {
        drawCell(g, SkillIconCatalog.iconForDodge(), x, y, size, opacity);
    }

    public static void drawDodgeTinted(GuiGraphicsExtractor g, int x, int y, int size, int argb) {
        drawCellTinted(g, SkillIconCatalog.iconForDodge(), x, y, size, argb);
    }

    public static void drawDebuff(
            GuiGraphicsExtractor g, String debuffCode, int x, int y, int size) {
        drawDebuff(g, debuffCode, x, y, size, 1.0f);
    }

    public static void drawDebuff(
            GuiGraphicsExtractor g, String debuffCode, int x, int y, int size, float opacity) {
        drawCell(g, SkillIconCatalog.iconForDebuff(debuffCode), x, y, size, opacity);
    }

    public static void drawUltCrown(GuiGraphicsExtractor g, int x, int y, int size) {
        drawUltCrown(g, x, y, size, 1.0f);
    }

    public static void drawUltCrown(
            GuiGraphicsExtractor g, int x, int y, int size, float opacity) {
        drawCell(g, SkillIconCatalog.iconForUltCrown(), x, y, size, opacity);
    }

    public static void drawBossSkull(GuiGraphicsExtractor g, int x, int y, int size) {
        drawBossSkull(g, x, y, size, 1.0f);
    }

    public static void drawBossSkull(
            GuiGraphicsExtractor g, int x, int y, int size, float opacity) {
        drawCell(g, SkillIconCatalog.iconForBoss(), x, y, size, opacity);
    }

    public static void drawTargetReticle(GuiGraphicsExtractor g, int x, int y, int size) {
        drawTargetReticle(g, x, y, size, 1.0f);
    }

    public static void drawTargetReticle(
            GuiGraphicsExtractor g, int x, int y, int size, float opacity) {
        drawCell(g, SkillIconCatalog.iconForTargetReticle(), x, y, size, opacity);
    }

    private static IconCell resolveSkillCell(
            String skillId, String jobId, String element, int slotIndex) {
        if ((skillId == null || skillId.isBlank()) && slotIndex == 5 && jobId != null && !jobId.isBlank()) {
            return SkillIconCatalog.iconForSkill(
                    jobId.trim().toLowerCase(Locale.ROOT) + "_ult", jobId, element);
        }
        return SkillIconCatalog.iconForSkill(skillId, jobId, element);
    }
}
