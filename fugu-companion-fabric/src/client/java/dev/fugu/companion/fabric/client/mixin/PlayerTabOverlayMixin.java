package dev.fugu.companion.fabric.client.mixin;

import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.jukebox.JukeboxClientMod;
import dev.fugu.jukebox.core.model.ListeningEntry;
import java.util.UUID;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.PlayerTabOverlay;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Draws a Minecraft dark-stone chip (0xCC26262A + #555555 1px frame) with an 8x8 mini album cover
 * and an animated 8-bar non-neon warm mini-visualizer next to listening players in the TAB list.
 */
@Mixin(PlayerTabOverlay.class)
public abstract class PlayerTabOverlayMixin {
    private static final int CHIP_BG = 0xCC26262A;
    private static final int CHIP_BORDER = McUiPalette.PANEL_BEVEL_DARK;

    @Inject(method = "extractPingIcon", at = @At("TAIL"))
    private void fugu$extractJukeboxListeningChip(
            GuiGraphicsExtractor graphics, int slotWidth, int x, int y, PlayerInfo playerInfo, CallbackInfo ci) {
        if (graphics == null || playerInfo == null || playerInfo.getProfile() == null) {
            return;
        }
        UUID uuid = playerInfo.getProfile().id();
        if (uuid == null) {
            return;
        }
        ListeningEntry entry = JukeboxClientMod.state().tabEntry(uuid);
        if (entry == null) {
            return;
        }
        // Ping icon is drawn at [x + slotWidth - 11, x + slotWidth - 1]; place chip cleanly to its left with 6px gap
        int chipW = 28;
        int chipH = 8;
        int chipX = x + slotWidth - 17 - chipW;
        if (chipX < x + 12) {
            return;
        }
        // Minecraft dark-stone chip backdrop + 1px border
        graphics.fill(chipX - 1, y, chipX + chipW, y + chipH, CHIP_BG);
        graphics.outline(chipX - 1, y, chipW + 1, chipH, CHIP_BORDER);

        // 8x8 mini cover art (requests per-self COVER_TOKEN automatically if uncached; zero tokens in TAB_ROSTER)
        Identifier coverTex = JukeboxClientMod.coverCache().getOrLoad(entry.coverHash());
        if (coverTex != null) {
            graphics.blit(
                    RenderPipelines.GUI_TEXTURED,
                    coverTex,
                    chipX,
                    y,
                    0f,
                    0f,
                    8,
                    8,
                    8,
                    8,
                    8,
                    8);
        } else {
            graphics.fill(chipX, y, chipX + 8, y + 8, McUiPalette.STAGE_BG_BOTTOM);
            graphics.fill(chipX + 2, y + 2, chipX + 6, y + 6, McUiPalette.CREATIVE_TAB_GOLD);
        }

        // 8-bar non-neon warm animated mini-visualizer (own = warm oak gold #E0A838, others/sync = villager green #4CC348)
        byte[] bands = entry.miniBands8();
        int vizX = chipX + 10;
        double phase = (System.currentTimeMillis() % 1_000L) / 1_000.0 * Math.PI * 2.0;
        int barColor = entry.ownSession() ? McUiPalette.CREATIVE_TAB_GOLD : McUiPalette.BAR_GOOD;
        for (int i = 0; i < ListeningEntry.MINI_BAND_COUNT; i++) {
            float raw = (bands[i] & 0xFF) / 255.0f;
            float anim = raw > 0.02f ? Math.min(1.0f, Math.max(0.15f, raw * (0.85f + 0.25f * (float) Math.sin(phase + i * 0.8)))) : 0.12f;
            int barH = Math.max(1, Math.min(7, Math.round(anim * 7.0f)));
            int bx = vizX + i * 2;
            graphics.fill(bx, y + 8 - barH, bx + 1, y + 8, barColor);
        }
    }
}
